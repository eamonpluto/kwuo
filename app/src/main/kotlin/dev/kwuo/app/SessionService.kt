package dev.kwuo.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import dev.kwuo.session.BlockAssembler
import dev.kwuo.session.BlockStatus
import dev.kwuo.session.CommandBlock
import dev.kwuo.session.MarkSplitter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.security.SecureRandom

/**
 * UI snapshot for a single session tab strip item.
 */
data class SessionTab(
    val id: String,
    val title: String,
    val cwd: String,
    val blocks: List<CommandBlock>,
    val runningCommand: String? = null,
    val altScreenActive: Boolean = false,
)

/**
 * Foreground service owning per-tab persistent [TerminalSession] runtimes,
 * MarkSplitter/BlockAssembler integration, interactive stdin, wake lock,
 * and Room/FTS4 persistence (SPEC v2.0 §3.1, §3.6).
 */
class SessionService : Service() {

    inner class LocalBinder : Binder() {
        val service: SessionService get() = this@SessionService
    }

    /**
     * Per-tab isolated runtime owning one persistent TerminalSession, MarkSplitter,
     * and BlockAssembler shared directly between Chat and Full Terminal views.
     */
    inner class SessionRuntime(
        val id: String,
        var title: String,
        initialCwd: String,
        initialBlocks: List<CommandBlock>,
    ) {
        val nonce: String = generateNonce()
        val markSplitter = MarkSplitter(nonce)
        val assembler = BlockAssembler(
            initialCwd = initialCwd,
            idFactory = { idx -> "m-${System.currentTimeMillis()}-$idx" },
        )

        var cwd: String = initialCwd
        val historyBlocks = initialBlocks.toMutableList()
        var runningCommand: String? = null
        var isEchoEnabled: Boolean = true
        var altScreenActive: Boolean = false
        var terminalTitle: String = title

        // Shared persistent TerminalSession (null only if libtermux.so is unavailable)
        var terminalSession: TerminalSession? = null
        private var lastMergedAssemblerCount: Int = 0
        private var activeBlockId: String? = null
        private var pendingCommandHint: String? = null
        private var useMarkProtocol: Boolean = false
        private val rawCapture = StringBuilder()

        // Non-native fallback process (used only when libtermux.so cannot load)
        var fallbackProcess: Process? = null
        var fallbackStdin: OutputStream? = null

        val headlessClient: TerminalSessionClient = object : TerminalSessionClient {
            override fun onTextChanged(changedSession: TerminalSession) {
                val emu = changedSession.emulator
                val nextAlt = emu?.isAlternateBufferActive ?: false
                if (nextAlt != altScreenActive) {
                    altScreenActive = nextAlt
                    if (id == _activeSessionId.value) {
                        _altScreenActive.value = nextAlt
                    }
                    syncTabsFlow()
                }
                val nextEcho = changedSession.isPtyEchoEnabled
                if (nextEcho != isEchoEnabled) {
                    isEchoEnabled = nextEcho
                    if (id == _activeSessionId.value) {
                        _isEchoEnabled.value = nextEcho
                    }
                }
            }

            override fun onTitleChanged(changedSession: TerminalSession) {
                val t = changedSession.title?.trim().orEmpty()
                if (t.isNotEmpty()) {
                    terminalTitle = t
                }
            }

            override fun onSessionFinished(finishedSession: TerminalSession) {
                val code = finishedSession.exitStatus
                runningCommand = null
                altScreenActive = false
                if (id == _activeSessionId.value) {
                    _runningCommand.value = null
                    _altScreenActive.value = false
                }
                appendInternalBlock(
                    command = "session",
                    output = "Shell exited (code $code). Run a command to start a new shell.",
                    status = if (code == 0) BlockStatus.SUCCEEDED else BlockStatus.STOPPED,
                    exitCode = code,
                )
                terminalSession = null
                syncTabsFlow()
                persistTab(this@SessionRuntime)
            }

            override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {}
            override fun onPasteTextFromClipboard(session: TerminalSession?) {}
            override fun onBell(session: TerminalSession) {}
            override fun onColorsChanged(session: TerminalSession) {}
            override fun onTerminalCursorStateChange(state: Boolean) {}
            override fun setTerminalShellPid(session: TerminalSession, pid: Int) {}
            override fun getTerminalCursorStyle(): Int = 0
            override fun logError(tag: String?, message: String?) {}
            override fun logWarn(tag: String?, message: String?) {}
            override fun logInfo(tag: String?, message: String?) {}
            override fun logDebug(tag: String?, message: String?) {}
            override fun logVerbose(tag: String?, message: String?) {}
            override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
            override fun logStackTrace(tag: String?, e: Exception?) {}
            override fun hasLogLevelDebug(): Boolean = false
            override fun hasLogLevelVerbose(): Boolean = false
        }

        fun ensureTerminalSession(): TerminalSession? {
            val existing = terminalSession
            if (existing != null && existing.isRunning) {
                return existing
            }
            if (ptyNativeAvailable == false) return null

            return try {
                val shell = bootstrapManager.preferredShell()
                val isBash = shell.endsWith("/bash")
                val env = System.getenv().toMutableMap()
                bootstrapManager.applyEnvironment(env)
                useMarkProtocol = isBash
                val args: Array<String> = if (isBash) {
                    val rcFile = bootstrapManager.ensureKwuoBashScript()
                    env["KWUO_NONCE"] = nonce
                    arrayOf(shell, "--rcfile", rcFile.absolutePath, "-i")
                } else {
                    arrayOf(shell, "-i")
                }
                val envArray = env.entries.map { "${it.key}=${it.value}" }.toTypedArray()
                val session = TerminalSession(
                    shell,
                    cwd.ifBlank { filesDir.absolutePath },
                    args,
                    envArray,
                    4000,
                    headlessClient,
                )
                session.setRawOutputFilter { buffer, length ->
                    onRawPtyBytes(buffer, length)
                }
                // Initialize emulator eagerly using the measured Chat mode size before FullScreenTerminal opens.
                session.ensureEmulatorInitialized(chatColumns, chatRows)
                ptyNativeAvailable = true
                terminalSession = session
                lastMergedAssemblerCount = assembler.blocks().size
                session
            } catch (_: LinkageError) {
                ptyNativeAvailable = false
                null
            } catch (_: Throwable) {
                null
            }
        }

        /**
         * Splits trusted OSC 133/7777 marks out BEFORE bytes reach TerminalEmulator.
         */
        private fun onRawPtyBytes(buffer: ByteArray, length: Int): ByteArray {
            val chunk = buffer.copyOf(length)
            val events = markSplitter.feed(chunk)
            val passthrough = ByteArrayOutputStream(length)
            var stateChanged = false
            var markSeen = false

            val inAltScreen = altScreenActive || (terminalSession?.emulator?.isAlternateBufferActive == true)
            for (event in events) {
                when (event) {
                    is MarkSplitter.Event.Output -> {
                        passthrough.write(event.bytes)
                        if (inAltScreen) continue
                        if (useMarkProtocol) {
                            assembler.onEvent(event)
                            if (assembler.state == BlockAssembler.State.RUNNING) {
                                stateChanged = true
                            }
                        } else if (activeBlockId != null) {
                            val text = event.bytes.toString(Charsets.UTF_8)
                            rawCapture.append(text)
                            trimRingBuffer(rawCapture)
                            stateChanged = true
                        }
                    }
                    is MarkSplitter.Event.Mark -> {
                        markSeen = true
                        val prevState = assembler.state
                        val prevCwd = assembler.cwd
                        assembler.onEvent(event)
                        if (assembler.cwd != prevCwd && assembler.cwd.isNotBlank()) {
                            cwd = assembler.cwd
                            stateChanged = true
                        }
                        if (prevState != assembler.state) {
                            stateChanged = true
                        }
                    }
                }
            }

            if (useMarkProtocol && (stateChanged || markSeen)) {
                syncFromAssembler()
            } else if (!useMarkProtocol && stateChanged) {
                val targetId = activeBlockId
                if (targetId != null) {
                    val snapshot = rawCapture.toString()
                    updateBlock(targetId) { it.copy(output = snapshot) }
                }
            }

            // Refresh echo state on the active tab after PTY output arrives.
            terminalSession?.let { s ->
                val echo = s.isPtyEchoEnabled
                if (echo != isEchoEnabled) {
                    isEchoEnabled = echo
                    if (id == _activeSessionId.value) {
                        _isEchoEnabled.value = echo
                    }
                }
            }

            return passthrough.toByteArray()
        }

        private fun syncFromAssembler() {
            // Update active running block from assembler
            val active = assembler.activeBlock()
            if (active != null) {
                val cmdLabel = pendingCommandHint?.takeIf { it.isNotBlank() }
                    ?: active.command.takeIf { it != "(running)" }
                    ?: runningCommand
                    ?: "(running)"
                val boundedOutput = boundOutput(active.output)
                runningCommand = cmdLabel
                val currentId = activeBlockId
                if (currentId != null) {
                    updateBlock(currentId) {
                        it.copy(
                            command = cmdLabel,
                            cwd = cwd,
                            output = boundedOutput,
                            status = BlockStatus.RUNNING,
                        )
                    }
                } else {
                    val newId = "b-${System.currentTimeMillis()}"
                    activeBlockId = newId
                    historyBlocks += CommandBlock(
                        id = newId,
                        command = cmdLabel,
                        cwd = cwd,
                        output = boundedOutput,
                        status = BlockStatus.RUNNING,
                    )
                }
                if (id == _activeSessionId.value) {
                    _cwd.value = cwd
                    _blocks.value = historyBlocks.toList()
                    _runningCommand.value = runningCommand
                }
                syncTabsFlow()
            }

            // Finalize any newly completed blocks emitted by OSC 133;D
            val completed = assembler.blocks()
            if (completed.size > lastMergedAssemblerCount) {
                for (i in lastMergedAssemblerCount until completed.size) {
                    val done = completed[i]
                    val finalOutput = boundOutput(done.output).trimEnd()
                    val cmdLabel = pendingCommandHint?.takeIf { it.isNotBlank() }
                        ?: done.command.takeIf { it != "(command)" }
                        ?: "(command)"
                    val autoCollapse = done.status == BlockStatus.SUCCEEDED && finalOutput.lines().size > 40
                    val targetId = activeBlockId
                    if (targetId != null) {
                        updateBlock(targetId) {
                            it.copy(
                                command = cmdLabel,
                                cwd = cwd,
                                output = finalOutput,
                                status = done.status,
                                exitCode = done.exitCode,
                                isCollapsed = autoCollapse,
                            )
                        }
                        activeBlockId = null
                    } else {
                        historyBlocks += done.copy(
                            command = cmdLabel,
                            cwd = cwd,
                            output = finalOutput,
                            isCollapsed = autoCollapse,
                        )
                    }
                    pendingCommandHint = null
                }
                lastMergedAssemblerCount = completed.size
                runningCommand = null
                if (id == _activeSessionId.value) {
                    _cwd.value = cwd
                    _blocks.value = historyBlocks.toList()
                    _runningCommand.value = null
                }
                syncTabsFlow()
                persistTab(this)
                updateNotification("Session active")
            }
        }

        fun restoreHeadlessClient() {
            terminalSession?.updateTerminalSessionClient(headlessClient)
        }

        fun executeInPersistentSession(cmd: String): Boolean {
            val session = ensureTerminalSession() ?: return false
            val blockId = "b-${System.currentTimeMillis()}"
            activeBlockId = blockId
            pendingCommandHint = cmd
            runningCommand = cmd
            rawCapture.setLength(0)
            historyBlocks += CommandBlock(
                id = blockId,
                command = cmd,
                cwd = cwd,
                output = "",
                status = BlockStatus.RUNNING,
            )
            if (id == _activeSessionId.value) {
                _blocks.value = historyBlocks.toList()
                _runningCommand.value = cmd
            }
            syncTabsFlow()
            persistTab(this)
            updateNotification("Running: $cmd")

            session.write("$cmd\n")
            return true
        }

        fun sendRawStdin(text: String, echoOff: Boolean) {
            val session = terminalSession
            if (session != null && session.isRunning) {
                session.write("$text\n")
            } else {
                val stream = fallbackStdin ?: return
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        stream.write("$text\n".toByteArray(Charsets.UTF_8))
                        stream.flush()
                    }
                }
            }
            // Never persist or append hidden (echo-off) input.
            if (!echoOff && text.isNotEmpty()) {
                val runningId = historyBlocks.lastOrNull { it.status == BlockStatus.RUNNING }?.id
                if (runningId != null) {
                    updateBlock(runningId) { it.copy(output = it.output + "\n> $text\n") }
                    if (id == _activeSessionId.value) {
                        _blocks.value = historyBlocks.toList()
                    }
                }
            }
        }

        fun sendEof() {
            val session = terminalSession
            if (session != null && session.isRunning) {
                session.write(byteArrayOf(4), 0, 1) // Ctrl-D
                return
            }
            val stream = fallbackStdin ?: return
            scope.launch(Dispatchers.IO) {
                runCatching { stream.close() }
            }
        }

        private var lastInterruptMs: Long = 0L

        fun interruptRunning() {
            val session = terminalSession
            if (session != null && session.isRunning) {
                val now = System.currentTimeMillis()
                val cmdHead = runningCommand?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.substringAfterLast('/')
                if (cmdHead == "ssh" && now - lastInterruptMs < 3000L) {
                    // SSH puts the PTY in raw mode, so Ctrl-C is forwarded remotely.
                    // Send OpenSSH's escape sequence (~.) to disconnect while keeping the local shell alive.
                    lastInterruptMs = 0L
                    val escape = "\r~.\r".toByteArray(Charsets.US_ASCII)
                    session.write(escape, 0, escape.size)
                } else if (cmdHead == "sftp" && now - lastInterruptMs < 3000L) {
                    // OpenSSH sftp ignores Ctrl-C and just prints another sftp> prompt.
                    // Send "bye" to cleanly disconnect while keeping the local shell alive.
                    lastInterruptMs = 0L
                    val quit = "bye\n".toByteArray(Charsets.US_ASCII)
                    session.write(quit, 0, quit.size)
                } else {
                    lastInterruptMs = now
                    // Send Ctrl-C (ETX) to PTY line discipline first, preserving the persistent shell.
                    session.write(byteArrayOf(3), 0, 1)
                }
                return
            }
            fallbackProcess?.destroy()
            fallbackProcess = null
            fallbackStdin = null
            runningCommand = null
            activeBlockId = null
            if (id == _activeSessionId.value) {
                _runningCommand.value = null
            }
            syncTabsFlow()
            updateNotification("Session active")
        }

        fun destroy() {
            runCatching { terminalSession?.finishIfRunning() }
            terminalSession = null
            runCatching { fallbackProcess?.destroy() }
            fallbackProcess = null
            fallbackStdin = null
        }

        fun appendInternalBlock(
            command: String,
            output: String,
            status: BlockStatus,
            exitCode: Int?,
        ) {
            historyBlocks += CommandBlock(
                id = "sys-${System.currentTimeMillis()}-${historyBlocks.size}",
                command = command,
                cwd = cwd,
                output = output,
                status = status,
                exitCode = exitCode,
            )
            if (id == _activeSessionId.value) {
                _blocks.value = historyBlocks.toList()
            }
            syncTabsFlow()
        }

        fun updateBlock(blockId: String, transform: (CommandBlock) -> CommandBlock) {
            val idx = historyBlocks.indexOfFirst { it.id == blockId }
            if (idx >= 0) {
                historyBlocks[idx] = transform(historyBlocks[idx])
                if (id == _activeSessionId.value) {
                    _blocks.value = historyBlocks.toList()
                }
            }
        }

        fun toTab(): SessionTab = SessionTab(
            id = id,
            title = title,
            cwd = cwd,
            blocks = historyBlocks.toList(),
            runningCommand = runningCommand,
            altScreenActive = altScreenActive,
        )
    }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var store: SessionStore
    lateinit var bootstrapManager: BootstrapManager
        private set
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var ptyNativeAvailable: Boolean? = null

    @Volatile
    private var chatColumns: Int = 80

    @Volatile
    private var chatRows: Int = 24

    private var sessionCounter = 1
    private val runtimes = LinkedHashMap<String, SessionRuntime>()

    private val _sessions = MutableStateFlow<List<SessionTab>>(emptyList())
    val sessions: StateFlow<List<SessionTab>> = _sessions.asStateFlow()

    private val _activeSessionId = MutableStateFlow("s-1")
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    private val _cwd = MutableStateFlow("")
    val cwd: StateFlow<String> = _cwd.asStateFlow()

    private val _blocks = MutableStateFlow<List<CommandBlock>>(emptyList())
    val blocks: StateFlow<List<CommandBlock>> = _blocks.asStateFlow()

    private val _runningCommand = MutableStateFlow<String?>(null)
    val runningCommand: StateFlow<String?> = _runningCommand.asStateFlow()

    private val _wakeLockHeld = MutableStateFlow(false)
    val wakeLockHeld: StateFlow<Boolean> = _wakeLockHeld.asStateFlow()

    private val _isEchoEnabled = MutableStateFlow(true)
    val isEchoEnabled: StateFlow<Boolean> = _isEchoEnabled.asStateFlow()

    private val _altScreenActive = MutableStateFlow(false)
    val altScreenActive: StateFlow<Boolean> = _altScreenActive.asStateFlow()
    lateinit var sftpManager: SftpManager
        private set

    @Volatile
    private var lastNotificationText: String = "Session active"

    override fun onCreate() {
        super.onCreate()
        store = SessionStore(applicationContext)
        bootstrapManager = BootstrapManager(applicationContext)
        sftpManager = SftpManager(applicationContext)

        // Probe native PTY availability once.
        ptyNativeAvailable = try {
            System.loadLibrary("termux")
            true
        } catch (_: Throwable) {
            false
        }

        // Initialize foreground notification and a lightweight default tab immediately so
        // onCreate() never blocks or accesses Room on the main thread.
        val initialCwd = filesDir.absolutePath
        val placeholder = SessionRuntime(
            id = "s-1",
            title = "Shell 1",
            initialCwd = initialCwd,
            initialBlocks = emptyList(),
        )
        runtimes[placeholder.id] = placeholder
        _activeSessionId.value = placeholder.id
        emitActiveState(placeholder)
        syncTabsFlow()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification(lastNotificationText))

        // Push per-transfer progress and cancel action into the foreground notification.
        scope.launch {
            var lastKey = ""
            sftpManager.transferQueue.tasks.collect { tasks ->
                val active = tasks.filter {
                    it.state == dev.kwuo.sftp.model.TransferState.RUNNING ||
                        it.state == dev.kwuo.sftp.model.TransferState.QUEUED ||
                        it.state == dev.kwuo.sftp.model.TransferState.AWAITING_CONFLICT
                }
                if (active.isEmpty()) {
                    if (lastKey.isNotEmpty()) {
                        lastKey = ""
                        updateNotification(lastNotificationText)
                    }
                    return@collect
                }
                val primary = active.firstOrNull {
                    it.state == dev.kwuo.sftp.model.TransferState.RUNNING
                } ?: active.first()
                val pct = primary.progressFraction?.let { (it * 100f).toInt().coerceIn(0, 100) } ?: -1
                val key = "${primary.id}:${primary.state}:$pct:${active.size}"
                if (key == lastKey) return@collect
                lastKey = key
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIFICATION_ID, buildTransferNotification(primary, active.size, pct))
            }
        }

        scope.launch {
            val restoredSessions = withContext(Dispatchers.IO) {
                store.loadAllSessions()
            }
            if (restoredSessions.isEmpty()) return@launch

            val activeHasLiveWork = activeRuntime()?.let { rt ->
                rt.historyBlocks.isNotEmpty() || rt.runningCommand != null || rt.terminalSession != null
            } ?: false
            if (activeHasLiveWork) return@launch

            runtimes.clear()
            for (ps in restoredSessions) {
                val runtime = SessionRuntime(
                    id = ps.id,
                    title = ps.title,
                    initialCwd = ps.cwd,
                    initialBlocks = ps.blocks,
                )
                runtimes[runtime.id] = runtime
                val num = ps.id.removePrefix("s-").toIntOrNull()
                if (num != null && num > sessionCounter) sessionCounter = num
            }

            val first = runtimes.values.first()
            _activeSessionId.value = first.id
            emitActiveState(first)
            syncTabsFlow()
        }
    }

    fun activeRuntime(): SessionRuntime? = runtimes[_activeSessionId.value]

    fun getOrCreateActiveTerminalSession(): TerminalSession? =
        activeRuntime()?.ensureTerminalSession()

    fun restoreActiveHeadlessClient() {
        activeRuntime()?.restoreHeadlessClient()
    }

    /**
     * Resizes the active tab's PTY in Chat mode based on measured card width / glyph width.
     * Skipped while alt-screen is active so FullScreenTerminal keeps control of dimensions.
     */
    fun updateChatSize(columns: Int, rows: Int) {
        val clampedCols = columns.coerceIn(MIN_CHAT_COLUMNS, MAX_CHAT_COLUMNS)
        val clampedRows = rows.coerceIn(MIN_CHAT_ROWS, MAX_CHAT_ROWS)
        if (clampedCols == chatColumns && clampedRows == chatRows) return
        chatColumns = clampedCols
        chatRows = clampedRows
        val rt = activeRuntime() ?: return
        if (rt.altScreenActive) return
        val session = rt.terminalSession ?: return
        if (session.isRunning) {
            runCatching { session.updateSize(clampedCols, clampedRows, 0, 0) }
        }
    }

    fun newSession() {
        sessionCounter += 1
        val id = "s-$sessionCounter"
        val defaultCwd = _cwd.value.ifBlank { filesDir.absolutePath }
        val welcome = listOf(
            CommandBlock(
                id = "welcome-$id",
                command = "kwuo",
                cwd = defaultCwd,
                output = "New session started in $defaultCwd.",
                status = BlockStatus.SUCCEEDED,
                exitCode = 0,
            )
        )
        val runtime = SessionRuntime(
            id = id,
            title = "Shell $sessionCounter",
            initialCwd = defaultCwd,
            initialBlocks = welcome,
        )
        runtimes[id] = runtime
        _activeSessionId.value = id
        emitActiveState(runtime)
        syncTabsFlow()
        persistTab(runtime)
    }

    fun switchSession(id: String) {
        if (id == _activeSessionId.value) return
        val target = runtimes[id] ?: return
        _activeSessionId.value = id
        emitActiveState(target)
        syncTabsFlow()
    }

    fun closeSession(id: String) {
        if (runtimes.size <= 1) return
        val removed = runtimes.remove(id) ?: return
        removed.destroy()
        scope.launch(Dispatchers.IO) { store.deleteSession(id) }
        if (_activeSessionId.value == id) {
            val next = runtimes.values.first()
            _activeSessionId.value = next.id
            emitActiveState(next)
        }
        syncTabsFlow()
    }

    fun setAltScreen(active: Boolean) {
        val rt = activeRuntime() ?: return
        rt.altScreenActive = active
        _altScreenActive.value = active
        syncTabsFlow()
    }

    fun appendSummaryBlock(summary: String) {
        val rt = activeRuntime() ?: return
        rt.appendInternalBlock(
            command = "full terminal",
            output = summary,
            status = BlockStatus.SUCCEEDED,
            exitCode = 0,
        )
        persistTab(rt)
    }

    private fun emitActiveState(rt: SessionRuntime) {
        _cwd.value = rt.cwd
        _blocks.value = rt.historyBlocks.toList()
        _runningCommand.value = rt.runningCommand
        _isEchoEnabled.value = rt.isEchoEnabled
        _altScreenActive.value = rt.altScreenActive
    }

    private fun syncTabsFlow() {
        _sessions.value = runtimes.values.map { it.toTab() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_EXIT -> {
                runtimes.values.forEach { rt ->
                    persistTab(rt)
                    rt.destroy()
                }
                wakeLock?.let { if (it.isHeld) it.release() }
                _wakeLockHeld.value = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CANCEL_TRANSFER -> {
                val transferId = intent.getStringExtra(EXTRA_TRANSFER_ID)
                if (!transferId.isNullOrBlank() && ::sftpManager.isInitialized) {
                    sftpManager.transferQueue.cancel(transferId)
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    fun executeCommand(rawCmd: String) {
        val cmd = rawCmd.trim()
        if (cmd.isEmpty()) return
        val rt = activeRuntime() ?: return

        // Prefer the unified persistent TerminalSession per tab when native PTY is loaded.
        if (ptyNativeAvailable != false && rt.executeInPersistentSession(cmd)) {
            return
        }

        // Fallback one-shot ProcessBuilder (only when libtermux.so is unavailable).
        executeFallbackCommand(rt, cmd)
    }

    private fun executeFallbackCommand(rt: SessionRuntime, cmd: String) {
        if (cmd == "cd" || cmd.startsWith("cd ")) {
            val target = cmd.removePrefix("cd").trim().ifEmpty { filesDir.absolutePath }
            val resolved = if (target.startsWith("/")) File(target) else File(rt.cwd, target)
            if (resolved.exists() && resolved.isDirectory) {
                val canonical = resolved.canonicalPath
                rt.cwd = canonical
                rt.appendInternalBlock(cmd, "", BlockStatus.SUCCEEDED, 0)
                if (rt.id == _activeSessionId.value) _cwd.value = canonical
            } else {
                rt.appendInternalBlock(cmd, "cd: no such directory: $target", BlockStatus.FAILED, 1)
            }
            persistTab(rt)
            return
        }

        val id = "b-${System.currentTimeMillis()}"
        val currentCwd = rt.cwd.ifBlank { filesDir.absolutePath }
        rt.historyBlocks += CommandBlock(
            id = id,
            command = cmd,
            cwd = currentCwd,
            output = "",
            status = BlockStatus.RUNNING,
        )
        rt.runningCommand = cmd
        if (rt.id == _activeSessionId.value) {
            _blocks.value = rt.historyBlocks.toList()
            _runningCommand.value = cmd
        }
        syncTabsFlow()
        persistTab(rt)
        updateNotification("Running: $cmd")

        scope.launch {
            val outputBuilder = StringBuilder()
            val exitCode = withContext(Dispatchers.IO) {
                try {
                    val pb = ProcessBuilder(bootstrapManager.preferredShell(), "-c", cmd)
                        .directory(File(currentCwd))
                        .redirectErrorStream(true)
                    bootstrapManager.applyEnvironment(pb.environment())
                    val proc = pb.start()
                    rt.fallbackProcess = proc
                    rt.fallbackStdin = proc.outputStream
                    val buf = CharArray(2048)
                    val reader = proc.inputStream.bufferedReader()
                    while (true) {
                        val n = reader.read(buf)
                        if (n <= 0) break
                        outputBuilder.append(buf, 0, n)
                        trimRingBuffer(outputBuilder)
                        val snapshot = outputBuilder.toString()
                        withContext(Dispatchers.Main.immediate) {
                            rt.updateBlock(id) { it.copy(output = snapshot) }
                        }
                    }
                    proc.waitFor()
                } catch (e: Throwable) {
                    outputBuilder.append(e.message ?: "Failed to execute command")
                    127
                } finally {
                    rt.fallbackProcess = null
                    rt.fallbackStdin = null
                }
            }
            val finalOutput = outputBuilder.toString().trimEnd()
            val status = when (exitCode) {
                0 -> BlockStatus.SUCCEEDED
                130, 143 -> BlockStatus.STOPPED
                else -> BlockStatus.FAILED
            }
            val autoCollapse = status == BlockStatus.SUCCEEDED && finalOutput.lines().size > 40
            rt.updateBlock(id) {
                it.copy(
                    output = finalOutput,
                    status = status,
                    exitCode = exitCode,
                    isCollapsed = autoCollapse,
                )
            }
            rt.runningCommand = null
            if (rt.id == _activeSessionId.value) {
                _runningCommand.value = null
            }
            syncTabsFlow()
            persistTab(rt)
            updateNotification("Session active")
        }
    }

    /**
     * Sends text to the active tab's persistent PTY or fallback stdin.
     * Hidden (echo-off) input is never stored or logged.
     */
    fun sendStdin(text: String, echoOff: Boolean = false) {
        activeRuntime()?.sendRawStdin(text, echoOff)
    }

    fun sendEof() {
        activeRuntime()?.sendEof()
    }

    fun stopRunning() {
        activeRuntime()?.interruptRunning()
    }

    fun togglePin(id: String) {
        val rt = activeRuntime() ?: return
        rt.updateBlock(id) { it.copy(isPinned = !it.isPinned) }
        syncTabsFlow()
        persistTab(rt)
    }

    fun toggleCollapse(id: String) {
        val rt = activeRuntime() ?: return
        rt.updateBlock(id) { it.copy(isCollapsed = !it.isCollapsed) }
        syncTabsFlow()
        persistTab(rt)
    }

    fun clearHistory() {
        val rt = activeRuntime() ?: return
        val kept = rt.historyBlocks.filter { it.isPinned || it.status == BlockStatus.RUNNING }
        rt.historyBlocks.clear()
        rt.historyBlocks.addAll(kept)
        _blocks.value = rt.historyBlocks.toList()
        syncTabsFlow()
        scope.launch(Dispatchers.IO) { store.clearUnpinned(rt.id) }
    }

    suspend fun searchHistoryFts(query: String): List<CommandBlock> {
        val sid = _activeSessionId.value
        return withContext(Dispatchers.IO) {
            store.searchBlocks(sid, query)
        }
    }

    fun listBin(): List<File> {
        val binDir = File(filesDir, ".kwuo/bin")
        if (!binDir.exists()) return emptyList()
        return binDir.listFiles()?.toList()?.sortedBy { it.name } ?: emptyList()
    }

    fun restoreFromBin(item: File): Boolean {
        val target = File(_cwd.value.ifBlank { filesDir.absolutePath }, item.name)
        return runCatching { item.renameTo(target) }.getOrDefault(false)
    }

    fun toggleWakeLock() {
        val pm = getSystemService(PowerManager::class.java)
        val wl = wakeLock ?: pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "kwuo:session",
        ).also { wakeLock = it }
        if (wl.isHeld) {
            wl.release()
            _wakeLockHeld.value = false
        } else {
            wl.acquire(4 * 60 * 60 * 1000L) // 4h cap
            _wakeLockHeld.value = true
        }
    }

    private fun persistTab(rt: SessionRuntime) {
        val sortOrder = runtimes.keys.indexOf(rt.id).coerceAtLeast(0)
        val snapshotCwd = rt.cwd
        val snapshotBlocks = rt.historyBlocks.toList()
        val snapshotTitle = rt.title
        val snapshotId = rt.id
        scope.launch(Dispatchers.IO) {
            store.saveSession(snapshotId, snapshotTitle, snapshotCwd, snapshotBlocks, sortOrder)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Kwuo sessions",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps Kwuo shell sessions alive in the background"
            }
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val exitIntent = Intent(this, SessionService::class.java).apply {
            action = ACTION_EXIT
        }
        val exitPendingIntent = PendingIntent.getService(
            this,
            1,
            exitIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Kwuo")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Exit", exitPendingIntent)
            .build()
    }

    private fun buildTransferNotification(
        task: dev.kwuo.sftp.model.TransferTask,
        activeCount: Int,
        percent: Int,
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = Intent(this, SessionService::class.java).apply {
            action = ACTION_CANCEL_TRANSFER
            putExtra(EXTRA_TRANSFER_ID, task.id)
        }
        val cancelPendingIntent = PendingIntent.getService(
            this,
            2,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val exitIntent = Intent(this, SessionService::class.java).apply {
            action = ACTION_EXIT
        }
        val exitPendingIntent = PendingIntent.getService(
            this,
            1,
            exitIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val verb = when (task.state) {
            dev.kwuo.sftp.model.TransferState.AWAITING_CONFLICT -> "Conflict: "
            dev.kwuo.sftp.model.TransferState.QUEUED -> "Queued: "
            else -> when (task.direction) {
                dev.kwuo.sftp.model.TransferDirection.UPLOAD -> "Uploading "
                dev.kwuo.sftp.model.TransferDirection.DOWNLOAD -> "Downloading "
                else -> "Transferring "
            }
        }
        val extra = if (activeCount > 1) " (+${activeCount - 1} more)" else ""
        val pctText = if (percent >= 0) " · $percent%" else ""
        val text = "$verb${task.fileName}$pctText$extra"
        val indeterminate = percent < 0 || task.state == dev.kwuo.sftp.model.TransferState.QUEUED
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Kwuo")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_upload)
            .setContentIntent(openPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent.coerceIn(0, 100), indeterminate)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Exit", exitPendingIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        lastNotificationText = text
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW || level >= TRIM_MEMORY_UI_HIDDEN) {
            AnsiCompose.clearCache()
        }
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        if (::sftpManager.isInitialized) {
            sftpManager.closeAll()
        }
        runtimes.values.forEach { rt ->
            persistTab(rt)
            rt.destroy()
        }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "kwuo_session_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_EXIT = "dev.kwuo.app.ACTION_EXIT"
        const val ACTION_CANCEL_TRANSFER = "dev.kwuo.app.ACTION_CANCEL_TRANSFER"
        const val EXTRA_TRANSFER_ID = "dev.kwuo.app.EXTRA_TRANSFER_ID"
        const val MIN_CHAT_COLUMNS = 40
        const val MAX_CHAT_COLUMNS = 200
        const val MIN_CHAT_ROWS = 12
        const val MAX_CHAT_ROWS = 120
        private const val MAX_RING_CHARS = 256 * 1024

        private val rng = SecureRandom()

        private fun generateNonce(): String {
            val bytes = ByteArray(12)
            rng.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        private fun trimRingBuffer(sb: StringBuilder) {
            if (sb.length > MAX_RING_CHARS) {
                val drop = sb.length - MAX_RING_CHARS
                sb.delete(0, drop)
            }
        }

        private fun boundOutput(text: String): String =
            if (text.length > MAX_RING_CHARS) text.takeLast(MAX_RING_CHARS) else text
    }
}
