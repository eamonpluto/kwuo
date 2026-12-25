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
import dev.kwuo.session.AnsiCleaner
import dev.kwuo.session.BlockStatus
import dev.kwuo.session.CommandBlock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream

/**
 * Foreground service owning Kwuo session state, command execution, interactive stdin,
 * wake lock, and atomic persistence (SPEC §4.4, §6.2, §6.3, §7).
 */
data class SessionTab(
    val id: String,
    val title: String,
    val cwd: String,
    val blocks: List<CommandBlock>,
    val runningCommand: String? = null,
)

class SessionService : Service() {

    inner class LocalBinder : Binder() {
        val service: SessionService get() = this@SessionService
    }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var store: SessionStore
    lateinit var bootstrapManager: BootstrapManager
        private set
    private var wakeLock: PowerManager.WakeLock? = null

    private var activeProcess: Process? = null
    private var activePty: TermuxPtyProcess? = null
    private var activeStdin: OutputStream? = null
    @Volatile
    private var ptyNativeAvailable: Boolean? = null

    private var sessionCounter = 1
    private val tabMap = LinkedHashMap<String, SessionTab>()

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

    override fun onCreate() {
        super.onCreate()
        store = SessionStore(applicationContext)
        bootstrapManager = BootstrapManager(applicationContext)
        val restored = store.load()
        val firstTab = SessionTab(
            id = "s-1",
            title = "Shell 1",
            cwd = restored.cwd,
            blocks = restored.blocks,
        )
        tabMap[firstTab.id] = firstTab
        _sessions.value = tabMap.values.toList()
        _activeSessionId.value = firstTab.id
        _cwd.value = restored.cwd
        _blocks.value = restored.blocks
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Session active"))
    }

    fun newSession() {
        saveActiveIntoTab()
        sessionCounter += 1
        val id = "s-$sessionCounter"
        val defaultCwd = _cwd.value.ifBlank { filesDir.absolutePath }
        val tab = SessionTab(
            id = id,
            title = "Shell $sessionCounter",
            cwd = defaultCwd,
            blocks = listOf(
                CommandBlock(
                    id = "welcome-$id",
                    command = "kwuo",
                    cwd = defaultCwd,
                    output = "New session started in $defaultCwd.",
                    status = BlockStatus.SUCCEEDED,
                    exitCode = 0,
                )
            ),
        )
        tabMap[id] = tab
        _activeSessionId.value = id
        _cwd.value = tab.cwd
        _blocks.value = tab.blocks
        _runningCommand.value = tab.runningCommand
        _sessions.value = tabMap.values.toList()
    }

    fun switchSession(id: String) {
        if (id == _activeSessionId.value || !tabMap.containsKey(id)) return
        saveActiveIntoTab()
        val target = tabMap[id] ?: return
        _activeSessionId.value = id
        _cwd.value = target.cwd
        _blocks.value = target.blocks
        _runningCommand.value = target.runningCommand
        _sessions.value = tabMap.values.toList()
    }

    fun closeSession(id: String) {
        if (tabMap.size <= 1) return
        tabMap.remove(id)
        if (_activeSessionId.value == id) {
            val next = tabMap.values.first()
            _activeSessionId.value = next.id
            _cwd.value = next.cwd
            _blocks.value = next.blocks
            _runningCommand.value = next.runningCommand
        }
        _sessions.value = tabMap.values.toList()
    }

    fun setAltScreen(active: Boolean) {
        _altScreenActive.value = active
    }

    fun appendSummaryBlock(summary: String) {
        val id = "sum-${System.currentTimeMillis()}"
        _blocks.value = _blocks.value + CommandBlock(
            id = id,
            command = "full terminal",
            cwd = _cwd.value.ifBlank { filesDir.absolutePath },
            output = summary,
            status = BlockStatus.SUCCEEDED,
            exitCode = 0,
        )
        saveActiveIntoTab()
        persist()
    }

    private fun saveActiveIntoTab() {
        val activeId = _activeSessionId.value
        val existing = tabMap[activeId] ?: return
        tabMap[activeId] = existing.copy(
            cwd = _cwd.value,
            blocks = _blocks.value,
            runningCommand = _runningCommand.value,
        )
        _sessions.value = tabMap.values.toList()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_EXIT) {
            stopRunning()
            persist()
            wakeLock?.let { if (it.isHeld) it.release() }
            _wakeLockHeld.value = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    fun executeCommand(rawCmd: String) {
        val cmd = rawCmd.trim()
        if (cmd.isEmpty()) return

        // Handle simple `cd` directly so the session cwd stays updated.
        if (cmd == "cd" || cmd.startsWith("cd ")) {
            val target = cmd.removePrefix("cd").trim().ifEmpty { filesDir.absolutePath }
            val resolved = if (target.startsWith("/")) File(target) else File(_cwd.value, target)
            val id = "b-${System.currentTimeMillis()}"
            if (resolved.exists() && resolved.isDirectory) {
                val canonical = resolved.canonicalPath
                _cwd.value = canonical
                _blocks.value = _blocks.value + CommandBlock(
                    id = id,
                    command = cmd,
                    cwd = canonical,
                    output = "",
                    status = BlockStatus.SUCCEEDED,
                    exitCode = 0,
                )
            } else {
                _blocks.value = _blocks.value + CommandBlock(
                    id = id,
                    command = cmd,
                    cwd = _cwd.value,
                    output = "cd: no such directory: $target",
                    status = BlockStatus.FAILED,
                    exitCode = 1,
                )
            }
            persist()
            return
        }

        val id = "b-${System.currentTimeMillis()}"
        val currentCwd = _cwd.value.ifBlank { filesDir.absolutePath }
        val newBlock = CommandBlock(
            id = id,
            command = cmd,
            cwd = currentCwd,
            output = "",
            status = BlockStatus.RUNNING,
        )
        _blocks.value = _blocks.value + newBlock
        _runningCommand.value = cmd
        persist()
        updateNotification("Running: $cmd")

        scope.launch {
            val outputBuilder = StringBuilder()
            val exitCode = withContext(Dispatchers.IO) {
                try {
                    val shell = bootstrapManager.preferredShell()
                    val env = System.getenv().toMutableMap()
                    bootstrapManager.applyEnvironment(env)
                    if (ptyNativeAvailable != false) {
                        val pty = TermuxPtyProcess(
                            cmd = shell,
                            cwd = currentCwd,
                            args = arrayOf(shell, "-c", cmd),
                            env = env,
                            scope = scope,
                        )
                        ptyNativeAvailable = true
                        activePty = pty
                        val collector = launch {
                            pty.output.collect { bytes ->
                                val chunk = String(bytes, Charsets.UTF_8)
                                if (chunk.contains("\u001b[?1049h")) {
                                    _altScreenActive.value = true
                                } else if (chunk.contains("\u001b[?1049l")) {
                                    _altScreenActive.value = false
                                }
                                _isEchoEnabled.value = pty.isEchoEnabled()
                                outputBuilder.append(chunk)
                                val snapshot = AnsiCleaner.clean(outputBuilder.toString())
                                withContext(Dispatchers.Main.immediate) {
                                    _blocks.value = _blocks.value.map {
                                        if (it.id == id) it.copy(output = snapshot) else it
                                    }
                                }
                            }
                        }
                        val code = pty.exit.await()
                        collector.cancel()
                        code
                    } else {
                        throw UnsatisfiedLinkError("libtermux.so unavailable")
                    }
                } catch (_: LinkageError) {
                    ptyNativeAvailable = false
                    try {
                        val pb = ProcessBuilder(bootstrapManager.preferredShell(), "-c", cmd)
                            .directory(File(currentCwd))
                            .redirectErrorStream(true)
                        bootstrapManager.applyEnvironment(pb.environment())
                        val proc = pb.start()
                        activeProcess = proc
                        activeStdin = proc.outputStream
                        val buf = CharArray(2048)
                        val reader = proc.inputStream.bufferedReader()
                        while (true) {
                            val n = reader.read(buf)
                            if (n <= 0) break
                            val chunk = String(buf, 0, n)
                            outputBuilder.append(chunk)
                            val snapshot = AnsiCleaner.clean(outputBuilder.toString())
                            withContext(Dispatchers.Main.immediate) {
                                _blocks.value = _blocks.value.map {
                                    if (it.id == id) it.copy(output = snapshot) else it
                                }
                            }
                        }
                        proc.waitFor()
                    } catch (e: Throwable) {
                        outputBuilder.append(e.message ?: "Failed to execute command")
                        127
                    }
                } catch (e: Throwable) {
                    outputBuilder.append(e.message ?: "Failed to execute command")
                    127
                } finally {
                    activePty?.closeQuietly()
                    activePty = null
                    activeProcess = null
                    activeStdin = null
                }
            }
            val finalOutput = AnsiCleaner.clean(outputBuilder.toString()).trimEnd()
            val status = when (exitCode) {
                0 -> BlockStatus.SUCCEEDED
                130, 143 -> BlockStatus.STOPPED
                else -> BlockStatus.FAILED
            }
            val autoCollapse = status == BlockStatus.SUCCEEDED && finalOutput.lines().size > 40
            _blocks.value = _blocks.value.map {
                if (it.id == id) {
                    it.copy(
                        output = finalOutput,
                        status = status,
                        exitCode = exitCode,
                        isCollapsed = autoCollapse,
                    )
                } else it
            }
            _runningCommand.value = null
            persist()
            updateNotification("Session active")
        }
    }

    /**
     * Sends text to the currently running command's stdin.
     * Hidden (echo-off) input is never stored or logged.
     */
    fun sendStdin(text: String, echoOff: Boolean = false) {
        val pty = activePty
        if (pty != null) {
            scope.launch {
                pty.write((text + "\n").toByteArray(Charsets.UTF_8))
            }
        } else {
            val stream = activeStdin ?: return
            scope.launch(Dispatchers.IO) {
                runCatching {
                    stream.write((text + "\n").toByteArray(Charsets.UTF_8))
                    stream.flush()
                }
            }
        }
        // Intentionally never persist or append echoOff input.
        if (!echoOff && text.isNotEmpty()) {
            val runningId = _blocks.value.lastOrNull { it.status == BlockStatus.RUNNING }?.id
            if (runningId != null) {
                _blocks.value = _blocks.value.map {
                    if (it.id == runningId) it.copy(output = it.output + "\n> $text\n") else it
                }
            }
        }
    }

    fun sendEof() {
        val pty = activePty
        if (pty != null) {
            scope.launch { pty.write(byteArrayOf(4)) } // Ctrl-D
            return
        }
        val stream = activeStdin ?: return
        scope.launch(Dispatchers.IO) {
            runCatching { stream.close() }
        }
    }

    fun stopRunning() {
        activePty?.let { pty ->
            pty.signal(2) // SIGINT to foreground process group
            pty.closeQuietly()
        }
        activePty = null
        activeProcess?.destroy()
        activeProcess = null
        activeStdin = null
        _runningCommand.value = null
        updateNotification("Session active")
    }

    fun togglePin(id: String) {
        _blocks.value = _blocks.value.map {
            if (it.id == id) it.copy(isPinned = !it.isPinned) else it
        }
        persist()
    }

    fun toggleCollapse(id: String) {
        _blocks.value = _blocks.value.map {
            if (it.id == id) it.copy(isCollapsed = !it.isCollapsed) else it
        }
        persist()
    }

    fun clearHistory() {
        _blocks.value = _blocks.value.filter { it.isPinned || it.status == BlockStatus.RUNNING }
        persist()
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

    private fun persist() {
        val snapshotCwd = _cwd.value
        val snapshotBlocks = _blocks.value
        scope.launch(Dispatchers.IO) {
            store.save(snapshotCwd, snapshotBlocks)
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

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        persist()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "kwuo_session_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_EXIT = "dev.kwuo.app.ACTION_EXIT"
    }
}
