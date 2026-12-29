package dev.kwuo.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kwuo.catalog.CatalogAction
import dev.kwuo.catalog.DefaultCatalog
import dev.kwuo.catalog.KeywordSearch
import dev.kwuo.catalog.SmartMatchClient
import dev.kwuo.session.AnsiParser
import dev.kwuo.session.BlockStatus
import dev.kwuo.session.CommandBlock
import dev.kwuo.session.ExitCodeExplainer
import dev.kwuo.session.MarkdownExporter
import dev.kwuo.session.PromptDetector
import dev.kwuo.session.RiskAssessment
import dev.kwuo.session.RiskChecker
import dev.kwuo.session.TabCompleter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

class MainActivity : ComponentActivity() {

    private var sessionService by mutableStateOf<SessionService?>(null)
    private var isBound = false
    private lateinit var prefs: KwuoPrefs

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            sessionService = (binder as SessionService.LocalBinder).service
            isBound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            sessionService = null
            isBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = KwuoPrefs(this)

        val serviceIntent = Intent(this, SessionService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }

        val fallbackCwd = filesDir.absolutePath
        setContent {
            var themeId by remember { mutableStateOf(prefs.getTheme()) }
            var smartMatch by remember { mutableStateOf(prefs.isSmartMatchEnabled()) }
            var showSmartMatchConsent by remember { mutableStateOf(false) }
            var autoAltScreen by remember { mutableStateOf(prefs.isAutoAltScreenEnabled()) }
            var manualFullScreen by remember { mutableStateOf(false) }
            val palette = KwuoThemes.byId(themeId)

            if (showSmartMatchConsent) {
                AlertDialog(
                    onDismissRequest = { showSmartMatchConsent = false },
                    title = { Text("Enable Smart match?") },
                    text = {
                        Text(
                            "When Smart match is on, the words you type in Ask mode are sent to " +
                                "our server and TypeSafe (Jev) to pick a matching catalog action. " +
                                "Nothing runs automatically.",
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                prefs.setSmartMatchConsent(true)
                                prefs.setSmartMatchEnabled(true)
                                smartMatch = true
                                showSmartMatchConsent = false
                            },
                        ) {
                            Text("Enable")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showSmartMatchConsent = false }) {
                            Text("Cancel")
                        }
                    },
                )
            }

            MaterialTheme(colorScheme = KwuoThemes.toColorScheme(palette)) {
                val svc = sessionService
                val cwdFlow = remember(svc) { svc?.cwd ?: MutableStateFlow(fallbackCwd) }
                val blocksFlow = remember(svc) { svc?.blocks ?: MutableStateFlow(emptyList()) }
                val runningFlow = remember(svc) { svc?.runningCommand ?: MutableStateFlow(null) }
                val wakeFlow = remember(svc) { svc?.wakeLockHeld ?: MutableStateFlow(false) }
                val sessionsFlow = remember(svc) { svc?.sessions ?: MutableStateFlow(emptyList()) }
                val activeIdFlow = remember(svc) { svc?.activeSessionId ?: MutableStateFlow("s-1") }
                val echoFlow = remember(svc) { svc?.isEchoEnabled ?: MutableStateFlow(true) }
                val altScreenFlow = remember(svc) { svc?.altScreenActive ?: MutableStateFlow(false) }

                val cwd by cwdFlow.collectAsState()
                val blocks by blocksFlow.collectAsState()
                val runningCommand by runningFlow.collectAsState()
                val wakeLockHeld by wakeFlow.collectAsState()
                val sessions by sessionsFlow.collectAsState()
                val activeSessionId by activeIdFlow.collectAsState()
                val isEchoEnabled by echoFlow.collectAsState()
                val altScreenActive by altScreenFlow.collectAsState()

                val bootstrapMgr = remember(svc) { svc?.bootstrapManager ?: BootstrapManager(this) }
                var showSftp by remember { mutableStateOf(false) }
                val showFullTerminal = manualFullScreen || (autoAltScreen && altScreenActive)

                if (showSftp && svc != null) {
                    SftpScreen(
                        manager = svc.sftpManager,
                        onClose = { showSftp = false },
                        onInsertInChat = { quoted ->
                            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("kwuo-path", quoted))
                        },
                        onOpenTermCommand = { cmd ->
                            showSftp = false
                            svc.sendStdin(cmd, echoOff = false)
                        },
                    )
                } else if (showFullTerminal) {
                    val sharedSession = remember(svc, activeSessionId) {
                        svc?.getOrCreateActiveTerminalSession()
                    }
                    val tabTitle = sessions.firstOrNull { it.id == activeSessionId }?.title ?: "Full Terminal"
                    FullScreenTerminal(
                        palette = palette,
                        session = sharedSession,
                        sessionTitle = tabTitle,
                        onDetach = { svc?.restoreActiveHeadlessClient() },
                        onExit = { summary ->
                            manualFullScreen = false
                            svc?.setAltScreen(false)
                            svc?.restoreActiveHeadlessClient()
                            svc?.appendSummaryBlock(summary)
                        },
                    )
                } else {
                    KwuoScreen(
                        palette = palette,
                        cwd = cwd.ifBlank { fallbackCwd },
                        blocks = blocks,
                        sessions = sessions,
                        activeSessionId = activeSessionId,
                        runningCommand = runningCommand,
                        wakeLockHeld = wakeLockHeld,
                        isEchoEnabled = isEchoEnabled,
                        smartMatchEnabled = smartMatch,
                        autoAltScreenEnabled = autoAltScreen,
                        bootstrapManager = bootstrapMgr,
                        onThemeChange = {
                            themeId = it
                            prefs.setTheme(it)
                        },
                        onSmartMatchChange = { enabled ->
                            if (enabled && !prefs.hasSmartMatchConsent()) {
                                showSmartMatchConsent = true
                            } else {
                                smartMatch = enabled
                                prefs.setSmartMatchEnabled(enabled)
                            }
                        },
                        onAutoAltScreenChange = {
                            autoAltScreen = it
                            prefs.setAutoAltScreenEnabled(it)
                        },
                        onNewSession = { svc?.newSession() },
                        onSwitchSession = { svc?.switchSession(it) },
                        onCloseSession = { svc?.closeSession(it) },
                        onOpenFullTerminal = { manualFullScreen = true },
                        onRunCommand = { svc?.executeCommand(it) },
                        onSendStdin = { text, echoOff -> svc?.sendStdin(text, echoOff) },
                        onSendEof = { svc?.sendEof() },
                        onStopRunning = { svc?.stopRunning() },
                        onTogglePin = { svc?.togglePin(it) },
                        onToggleCollapse = { svc?.toggleCollapse(it) },
                        onToggleWakeLock = { svc?.toggleWakeLock() },
                        onClearHistory = { svc?.clearHistory() },
                        onSearchFts = { query -> svc?.searchHistoryFts(query) ?: emptyList() },
                        onListBin = { svc?.listBin() ?: emptyList() },
                        onRestoreBin = { svc?.restoreFromBin(it) ?: false },
                        onChatTerminalResize = { cols, rows -> svc?.updateChatSize(cols, rows) },
                        onOpenSftp = { profile ->
                            if (profile != null) {
                                svc?.sftpManager?.connectAndOpenTab(profile)
                            }
                            showSftp = true
                        },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        bindService(Intent(this, SessionService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    override fun onStop() {
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW || level >= TRIM_MEMORY_UI_HIDDEN) {
            AnsiCompose.clearCache()
        }
    }
}

enum class ComposerMode { ASK, CMD }

@Composable
fun KwuoScreen(
    palette: KwuoPalette,
    cwd: String,
    blocks: List<CommandBlock>,
    sessions: List<SessionTab>,
    activeSessionId: String,
    runningCommand: String?,
    wakeLockHeld: Boolean,
    isEchoEnabled: Boolean,
    smartMatchEnabled: Boolean,
    autoAltScreenEnabled: Boolean,
    bootstrapManager: BootstrapManager,
    onThemeChange: (KwuoThemeId) -> Unit,
    onSmartMatchChange: (Boolean) -> Unit,
    onAutoAltScreenChange: (Boolean) -> Unit,
    onNewSession: () -> Unit,
    onSwitchSession: (String) -> Unit,
    onCloseSession: (String) -> Unit,
    onOpenFullTerminal: () -> Unit,
    onRunCommand: (String) -> Unit,
    onSendStdin: (String, Boolean) -> Unit,
    onSendEof: () -> Unit,
    onStopRunning: () -> Unit,
    onTogglePin: (String) -> Unit,
    onToggleCollapse: (String) -> Unit,
    onToggleWakeLock: () -> Unit,
    onClearHistory: () -> Unit,
    onSearchFts: suspend (String) -> List<CommandBlock>,
    onListBin: () -> List<File>,
    onRestoreBin: (File) -> Boolean,
    onChatTerminalResize: (Int, Int) -> Unit = { _, _ -> },
    onOpenSftp: (dev.kwuo.sftp.model.ConnectionProfile?) -> Unit = {},
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var mode by remember { mutableStateOf(ComposerMode.ASK) }
    var input by remember { mutableStateOf("") }
    var echoOff by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var ftsResults by remember { mutableStateOf<List<CommandBlock>?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var showBin by remember { mutableStateOf(false) }
    var binItems by remember { mutableStateOf<List<File>>(emptyList()) }
    var pendingRisk by remember { mutableStateOf<Pair<String, RiskAssessment>?>(null) }

    // History ↑/↓ navigation state (reset when active session changes)
    var historyCursor by remember(activeSessionId) { mutableIntStateOf(-1) }
    var draftBeforeHistory by remember(activeSessionId) { mutableStateOf("") }

    // Tab completion candidate chips
    var tabCandidates by remember { mutableStateOf<List<String>>(emptyList()) }

    // Smart follow-tail & floating "↓ New output" pill
    var hasUnseenOutput by remember { mutableStateOf(false) }
    val isNearBottom by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val total = layout.totalItemsCount
            if (total == 0) true
            else {
                val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= total - 2
            }
        }
    }

    var bootstrapInstalled by remember { mutableStateOf(bootstrapManager.isInstalled()) }
    var bootstrapBusy by remember { mutableStateOf(false) }
    var bootstrapStatus by remember { mutableStateOf<String?>(null) }
    var dismissBootstrapCard by remember { mutableStateOf(false) }
    var showRestartPrompt by remember { mutableStateOf(false) }

    val commandHistory = remember(blocks) {
        blocks.asSequence()
            .map { it.command.trim() }
            .filter { it.isNotEmpty() && it != "kwuo" && it != "full terminal" && it != "session" }
            .distinct()
            .toList()
    }

    val lastPlainOutputForEcho = remember(blocks) {
        AnsiParser.parse(blocks.lastOrNull()?.output.orEmpty()).text
    }
    LaunchedEffect(isEchoEnabled, runningCommand, lastPlainOutputForEcho) {
        if (runningCommand == null) {
            echoOff = false
        } else {
            val prompt = PromptDetector.detect(lastPlainOutputForEcho)
            echoOff = when {
                prompt?.kind == PromptDetector.Kind.SECRET -> true
                !isEchoEnabled && !PromptDetector.isLikelyRemoteSshEchoOff(runningCommand, isEchoEnabled, prompt) -> true
                isEchoEnabled -> false
                else -> false
            }
        }
    }

    // Room FTS4 search when query is non-blank (falls back gracefully to in-memory filter)
    LaunchedEffect(searchQuery, activeSessionId) {
        if (searchQuery.isBlank()) {
            ftsResults = null
        } else {
            val res = onSearchFts(searchQuery)
            ftsResults = if (res.isNotEmpty()) res else null
        }
    }

    val zipPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        bootstrapBusy = true
        bootstrapStatus = "Copying zip..."
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val temp = File(context.cacheDir, "bootstrap-picked.zip")
                try {
                    context.contentResolver.openInputStream(uri)?.use { inputStream ->
                        temp.outputStream().use { outStream -> inputStream.copyTo(outStream) }
                    } ?: error("Could not open selected zip")
                    bootstrapManager.installFromZip(temp) { msg ->
                        bootstrapStatus = msg
                    }
                } catch (e: Throwable) {
                    Result.failure(e)
                } finally {
                    if (temp.exists()) temp.delete()
                }
            }
            bootstrapBusy = false
            result.onSuccess {
                bootstrapInstalled = bootstrapManager.isInstalled()
                bootstrapStatus = "Installed."
                showRestartPrompt = true
                Toast.makeText(context, "Bootstrap installed", Toast.LENGTH_SHORT).show()
            }.onFailure { e ->
                bootstrapStatus = e.message ?: "Install failed"
            }
        }
    }

    val visibleBlocks = remember(blocks, searchQuery, ftsResults) {
        when {
            searchQuery.isBlank() -> blocks
            ftsResults != null -> ftsResults!!
            else -> {
                val q = searchQuery.lowercase()
                blocks.filter {
                    it.command.lowercase().contains(q) ||
                        AnsiParser.parse(it.output).text.lowercase().contains(q)
                }
            }
        }
    }

    val pinnedBlocks = remember(blocks) { blocks.filter { it.isPinned } }

    // Smart auto-scroll when near bottom; otherwise show floating "↓ New output" pill.
    val lastBlockOutputLen = blocks.lastOrNull()?.output?.length ?: 0
    LaunchedEffect(visibleBlocks.size, lastBlockOutputLen) {
        if (visibleBlocks.isNotEmpty() && searchQuery.isBlank()) {
            if (isNearBottom) {
                hasUnseenOutput = false
                listState.animateScrollToItem(visibleBlocks.lastIndex)
            } else {
                hasUnseenOutput = true
            }
        }
    }
    LaunchedEffect(isNearBottom) {
        if (isNearBottom) hasUnseenOutput = false
    }

    val lastOutput = remember(visibleBlocks) {
        AnsiParser.parse(visibleBlocks.lastOrNull()?.output.orEmpty()).text
    }
    val detectedPrompt = remember(runningCommand, lastOutput) {
        if (runningCommand != null) PromptDetector.detect(lastOutput) else null
    }

    // Subtle haptic feedback when an interactive prompt appears.
    LaunchedEffect(detectedPrompt?.kind, detectedPrompt?.message) {
        if (detectedPrompt != null) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    // Subtle haptic feedback when a command newly transitions to FAILED (skip initial history).
    val seenFailedIds = remember(activeSessionId) { mutableStateOf<Set<String>?>(null) }
    val currentFailedIds = remember(blocks) {
        blocks.asSequence().filter { it.status == BlockStatus.FAILED }.map { it.id }.toSet()
    }
    LaunchedEffect(currentFailedIds, activeSessionId) {
        val prev = seenFailedIds.value
        if (prev != null && (currentFailedIds - prev).isNotEmpty()) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        seenFailedIds.value = currentFailedIds
    }

    fun copyText(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
    }

    fun shareText(text: String, title: String = "Share output") {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(send, title))
    }

    fun exportMarkdown() {
        val tabTitle = sessions.firstOrNull { it.id == activeSessionId }?.title ?: "Kwuo Session"
        val md = MarkdownExporter.exportSession(tabTitle, cwd, blocks)
        shareText(md, "Export session as Markdown")
    }

    fun navigateHistory(older: Boolean) {
        if (commandHistory.isEmpty()) return
        if (older) {
            if (historyCursor == -1) {
                draftBeforeHistory = input
                historyCursor = commandHistory.lastIndex
            } else if (historyCursor > 0) {
                historyCursor -= 1
            }
            input = commandHistory[historyCursor]
        } else {
            if (historyCursor == -1) return
            if (historyCursor < commandHistory.lastIndex) {
                historyCursor += 1
                input = commandHistory[historyCursor]
            } else {
                historyCursor = -1
                input = draftBeforeHistory
            }
        }
    }

    fun triggerTabComplete() {
        if (runningCommand != null) {
            onSendStdin("\t", echoOff)
            return
        }
        val extraCmds = (DefaultCatalog.actions.mapNotNull {
            it.command.trim().split(Regex("\\s+")).firstOrNull()
        } + listOf(
            "ls", "cd", "pwd", "cat", "echo", "grep", "find", "mkdir", "rm", "cp", "mv",
            "git", "python", "python3", "node", "npm", "pkg", "apt", "ssh", "scp", "curl",
            "wget", "tar", "chmod", "chown", "ps", "top", "htop", "vim", "nano", "less", "tmux",
        )).distinct()
        val res = TabCompleter.complete(input, cwd, extraCmds)
        input = res.updatedInput
        tabCandidates = if (res.candidates.size > 1) res.candidates else emptyList()
    }

    fun submitInput() {
        val raw = input
        tabCandidates = emptyList()
        historyCursor = -1
        draftBeforeHistory = ""
        if (runningCommand != null) {
            onSendStdin(raw, echoOff)
            input = ""
            return
        }
        val cmd = raw.trim()
        if (cmd.isEmpty()) return
        val risk = RiskChecker.check(cmd)
        if (risk.warn) {
            pendingRisk = cmd to risk
        } else {
            onRunCommand(cmd)
            input = ""
        }
    }

    val appContext = LocalContext.current
    val smartMatchClient = remember(appContext) {
        SmartMatchClient(installId = KwuoPrefs(appContext).getOrCreateInstallId())
    }
    var smartMatchAction by remember { mutableStateOf<CatalogAction?>(null) }
    var userTouchedSuggestions by remember(input) { mutableStateOf(false) }

    LaunchedEffect(input, mode, runningCommand, smartMatchEnabled) {
        if (!smartMatchEnabled || runningCommand != null || mode != ComposerMode.ASK || input.isBlank()) {
            smartMatchAction = null
            return@LaunchedEffect
        }
        smartMatchAction = null
        delay(350)
        val matched = withTimeoutOrNull(2_000L) {
            withContext(Dispatchers.IO) {
                smartMatchClient.match(input, DefaultCatalog.actions)
            }
        }
        if (!userTouchedSuggestions) {
            smartMatchAction = matched
        }
    }

    val catalogMatches: List<CatalogAction> = remember(input, mode, runningCommand, smartMatchAction) {
        if (runningCommand == null && mode == ComposerMode.ASK && input.isNotBlank()) {
            val offline = KeywordSearch.search(input, DefaultCatalog.actions, limit = 4)
            val smart = smartMatchAction
            if (smart != null) {
                (listOf(smart) + offline.filterNot { it.id == smart.id }).take(4)
            } else {
                offline
            }
        } else {
            emptyList()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .imePadding()
            .systemBarsPadding(),
    ) {
        // Flat, borderless header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                // Uses exact geometry from design/kwuo-logo.svg; wordmark adapts to light/dark themes.
                val wordmarkColor = if (palette.isLight) Color(0xFF1D1B38) else Color(0xFFEEEDFA)
                Box(modifier = Modifier.height(26.dp).aspectRatio(1400f / 512f)) {
                    Image(
                        painter = painterResource(R.drawable.kwuo_logo_mark),
                        contentDescription = "Kwuo",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Image(
                        painter = painterResource(R.drawable.kwuo_logo_wordmark),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        colorFilter = ColorFilter.tint(wordmarkColor),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            HeaderIconAction(R.drawable.ic_header_files, "Files (SFTP)", palette) { onOpenSftp(null) }
            Spacer(Modifier.width(6.dp))
            HeaderIconAction(R.drawable.ic_header_term, "Full terminal", palette) { onOpenFullTerminal() }
            Spacer(Modifier.width(6.dp))
            HeaderIconAction(R.drawable.ic_header_search, "Search history", palette) {
                showSearch = !showSearch
                if (!showSearch) searchQuery = ""
            }
            Spacer(Modifier.width(6.dp))
            HeaderIconAction(R.drawable.ic_header_bin, "Bin", palette) {
                binItems = onListBin()
                showBin = true
            }
            Spacer(Modifier.width(6.dp))
            HeaderIconAction(R.drawable.ic_header_settings, "Settings", palette) { showSettings = true }
        }

        // Session windows / tabs strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            sessions.forEach { tab ->
                val isActive = tab.id == activeSessionId
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isActive) palette.surfaceAlt else palette.surface)
                        .clickable { onSwitchSession(tab.id) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (tab.runningCommand != null || tab.altScreenActive) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (tab.altScreenActive) palette.accent else palette.warning),
                        )
                    }
                    Text(
                        text = tab.title,
                        color = if (isActive) palette.textPrimary else palette.textMuted,
                        fontSize = 11.sp,
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    if (sessions.size > 1) {
                        Text(
                            text = "×",
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .clickable { onCloseSession(tab.id) }
                                .semantics { contentDescription = "Close ${tab.title}" },
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.surface)
                    .clickable { onNewSession() }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text("+", color = palette.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        // First-run bootstrap install prompt
        if (!bootstrapInstalled && !dismissBootstrapCard) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.surface)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Install Kwuo userland",
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    if (!bootstrapBusy) {
                        Text(
                            text = "Dismiss",
                            color = palette.textMuted,
                            fontSize = 11.sp,
                            modifier = Modifier.clickable { dismissBootstrapCard = true },
                        )
                    }
                }
                Text(
                    text = bootstrapStatus
                        ?: "Download bootstrap-aarch64.zip for bash, apt, pkg, git, tmux, openssh, and nodejs-lts — or pick a local zip.",
                    color = palette.textMuted,
                    fontSize = 12.sp,
                )
                if (!bootstrapBusy) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.userBubble)
                                .clickable {
                                    bootstrapBusy = true
                                    bootstrapStatus = "Starting download..."
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            bootstrapManager.downloadAndInstallFromUrl { msg ->
                                                bootstrapStatus = msg
                                            }
                                        }
                                        bootstrapBusy = false
                                        res.onSuccess {
                                            bootstrapInstalled = bootstrapManager.isInstalled()
                                            bootstrapStatus = "Installed."
                                            showRestartPrompt = true
                                            Toast.makeText(context, "Bootstrap ready", Toast.LENGTH_SHORT).show()
                                        }.onFailure { e ->
                                            bootstrapStatus = e.message ?: "Download failed"
                                        }
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text("Download", color = palette.userBubbleText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.surfaceAlt)
                                .clickable { zipPicker.launch(arrayOf("application/zip", "*/*")) }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text("Pick zip", color = palette.textPrimary, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Optional inline thread search
        if (showSearch) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceAlt)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (searchQuery.isEmpty()) {
                    Text("Search history and output…", color = palette.textMuted, fontSize = 13.sp)
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(color = palette.textPrimary, fontSize = 13.sp),
                    cursorBrush = SolidColor(palette.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // Pinned blocks strip
        if (pinnedBlocks.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                pinnedBlocks.forEach { pinned ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.surfaceAlt)
                            .clickable { onTogglePin(pinned.id) }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = "Pinned · ${pinned.command}",
                            color = palette.accent,
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // Running job banner
        if (runningCommand != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceAlt)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(palette.warning),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Running: $runningCommand",
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val sshProfile = remember(runningCommand) {
                    dev.kwuo.sftp.config.SshCommandParser.parse(runningCommand)
                }
                if (sshProfile != null) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onOpenSftp(sshProfile) },
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_header_files),
                            contentDescription = "Open SFTP files for SSH session",
                            colorFilter = ColorFilter.tint(palette.accent),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onStopRunning() },
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_stop),
                        contentDescription = "Stop running command",
                        colorFilter = ColorFilter.tint(palette.danger),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        // Thread with dynamic PTY sizing and floating "↓ New output" pill when scrolled up
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            val glyphWidthPx = remember(density, textMeasurer) {
                val measured = textMeasurer.measure(
                    text = "M",
                    style = TextStyle(fontFamily = KwuoMonoFont, fontSize = 12.sp),
                )
                measured.size.width.toFloat().coerceAtLeast(1f)
            }
            val innerWidthPx = with(density) { (maxWidth - 56.dp).toPx().coerceAtLeast(0f) } // 16dp list + 12dp card padding each side
            val innerHeightPx = with(density) { maxHeight.toPx().coerceAtLeast(0f) }
            val lineHeightPx = with(density) { 17.sp.toPx().coerceAtLeast(1f) }
            val measuredCols = (innerWidthPx / glyphWidthPx).toInt()
                .coerceIn(SessionService.MIN_CHAT_COLUMNS, SessionService.MAX_CHAT_COLUMNS)
            val measuredRows = (innerHeightPx / lineHeightPx).toInt()
                .coerceIn(SessionService.MIN_CHAT_ROWS, SessionService.MAX_CHAT_ROWS)

            LaunchedEffect(measuredCols, measuredRows) {
                onChatTerminalResize(measuredCols, measuredRows)
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 10.dp),
            ) {
                if (visibleBlocks.isEmpty() && searchQuery.isBlank()) {
                    item(key = "onboarding") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.surface)
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Ready when you are",
                                color = palette.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Try a safe starter command or switch to Ask to search the offline catalog.",
                                color = palette.textMuted,
                                fontSize = 12.sp,
                            )
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                SmallPill("ls -la", palette.accent, palette.surfaceAlt) {
                                    onRunCommand("ls -la")
                                }
                                SmallPill("python --version", palette.accent, palette.surfaceAlt) {
                                    onRunCommand("python --version")
                                }
                                SmallPill("pkg search", palette.accent, palette.surfaceAlt) {
                                    input = "pkg search "
                                    mode = ComposerMode.CMD
                                }
                            }
                        }
                    }
                }
                itemsIndexed(visibleBlocks, key = { _, b -> b.id }) { idx, block ->
                    val prevCwd = if (idx > 0) visibleBlocks[idx - 1].cwd else ""
                    val showCwdDivider = block.cwd.isNotBlank() && block.cwd != prevCwd && idx > 0
                    val plainOutput = remember(block.output) { AnsiParser.parse(block.output).text }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (showCwdDivider) {
                            Text(
                                text = "cwd · ${block.cwd}",
                                color = palette.textMuted,
                                fontSize = 10.sp,
                                fontFamily = KwuoMonoFont,
                                modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                            )
                        }
                        CommandBlockItem(
                            block = block,
                            palette = palette,
                            onCopy = { copyText(block.command, plainOutput.ifBlank { block.command }) },
                            onRunAgain = { onRunCommand(block.command) },
                            onEdit = {
                                input = block.command
                                mode = ComposerMode.CMD
                            },
                            onShare = { shareText("$ ${block.command}\n$plainOutput") },
                            onOpenInTerminal = onOpenFullTerminal,
                            onTogglePin = { onTogglePin(block.id) },
                            onToggleCollapse = { onToggleCollapse(block.id) },
                        )
                    }
                }
            }

            if (hasUnseenOutput && !isNearBottom) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(palette.userBubble)
                        .clickable {
                            hasUnseenOutput = false
                            if (visibleBlocks.isNotEmpty()) {
                                scope.launch {
                                    listState.animateScrollToItem(visibleBlocks.lastIndex)
                                }
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                        .semantics { contentDescription = "Scroll to new output" },
                ) {
                    Text(
                        text = "↓ New output",
                        color = palette.userBubbleText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // High-contrast interactive prompt card (SSH yes/no, y/N, password, continue)
        detectedPrompt?.let { prompt ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.warning.copy(alpha = 0.16f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = when (prompt.kind) {
                        PromptDetector.Kind.YES_NO_WORD -> "Confirmation required"
                        PromptDetector.Kind.Y_N -> "Confirm action"
                        PromptDetector.Kind.SECRET -> "Secret input required (never saved)"
                        PromptDetector.Kind.CONTINUE -> "Waiting to continue"
                    },
                    color = palette.warning,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = prompt.message,
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    fontFamily = KwuoMonoFont,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                when (prompt.kind) {
                    PromptDetector.Kind.YES_NO_WORD -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmallPill("Yes", palette.userBubbleText, palette.success) { onSendStdin("yes", false) }
                            SmallPill("No", palette.danger, palette.surface) { onSendStdin("no", false) }
                        }
                    }
                    PromptDetector.Kind.Y_N -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmallPill("Yes (y)", palette.userBubbleText, palette.success) { onSendStdin("y", false) }
                            SmallPill("No (n)", palette.danger, palette.surface) { onSendStdin("n", false) }
                            if (prompt.defaultYes != null) {
                                SmallPill(
                                    if (prompt.defaultYes == true) "Enter (Yes)" else "Enter (No)",
                                    palette.textPrimary,
                                    palette.surface,
                                ) { onSendStdin("", false) }
                            }
                        }
                    }
                    PromptDetector.Kind.CONTINUE -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmallPill("Continue (Enter)", palette.userBubbleText, palette.userBubble) {
                                onSendStdin("", false)
                            }
                        }
                    }
                    PromptDetector.Kind.SECRET -> {
                        // Composer handles hidden input; banner keeps it unmistakable.
                    }
                }
            }
        }

        // Ask-mode catalog suggestions (keyword results shown immediately; Smart Match never reorders once touched)
        if (catalogMatches.isNotEmpty()) {
            val suggestionScrollState = rememberScrollState()
            LaunchedEffect(suggestionScrollState.isScrollInProgress) {
                if (suggestionScrollState.isScrollInProgress) {
                    userTouchedSuggestions = true
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(suggestionScrollState)
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                catalogMatches.forEach { action ->
                    SmallPill(action.label, palette.textPrimary, palette.surfaceAlt) {
                        userTouchedSuggestions = true
                        input = action.command
                        mode = ComposerMode.CMD
                    }
                }
            }
        }

        // Tab-completion candidate chips when multiple matches exist
        if (tabCandidates.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                tabCandidates.forEach { candidate ->
                    SmallPill(candidate, palette.accent, palette.surfaceAlt) {
                        val lastSpace = input.lastIndexOf(' ')
                        val prefix = if (lastSpace >= 0) input.substring(0, lastSpace + 1) else ""
                        input = prefix + candidate
                        tabCandidates = emptyList()
                    }
                }
            }
        }

        // Quick keys row (with history ↑/↓ and smart Tab-complete trigger)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (runningCommand != null) {
                SmallPill("Ctrl-C", palette.danger, palette.surface) { onStopRunning() }
                SmallPill("Ctrl-D", palette.textPrimary, palette.surface) { onSendEof() }
                SmallPill(
                    if (echoOff) "Hidden ON" else "Hidden",
                    if (echoOff) palette.warning else palette.textMuted,
                    palette.surface,
                ) { echoOff = !echoOff }
            } else {
                SmallPill("↑", palette.textPrimary, palette.surface) { navigateHistory(older = true) }
                SmallPill("↓", palette.textPrimary, palette.surface) { navigateHistory(older = false) }
            }
            SmallPill("Tab", palette.accent, palette.surface) { triggerTabComplete() }
            listOf("Esc", "|", "/", "~", "-la").forEach { key ->
                SmallPill(key, palette.textMuted, palette.surface) {
                    when (key) {
                        "Esc" -> {
                            input = ""
                            tabCandidates = emptyList()
                            historyCursor = -1
                        }
                        else -> input += key
                    }
                }
            }
        }

        // Borderless composer bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.surface)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (runningCommand == null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.surfaceAlt)
                        .clickable {
                            mode = if (mode == ComposerMode.ASK) ComposerMode.CMD else ComposerMode.ASK
                        }
                        .padding(horizontal = 11.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = if (mode == ComposerMode.ASK) "Ask" else "⌘",
                        color = palette.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            val isSecretInput = runningCommand != null && echoOff
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceAlt)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (input.isEmpty()) {
                    Text(
                        text = when {
                            isSecretInput -> "Hidden input (never saved)…"
                            runningCommand != null -> "Reply to $runningCommand…"
                            mode == ComposerMode.ASK -> "Ask what you want to do…"
                            else -> "Type a shell command…"
                        },
                        color = palette.textMuted,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = isSecretInput,
                    maxLines = if (isSecretInput) 1 else 6,
                    textStyle = TextStyle(
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        fontFamily = if (mode == ComposerMode.CMD && runningCommand == null) {
                            KwuoMonoFont
                        } else {
                            FontFamily.Default
                        },
                    ),
                    cursorBrush = SolidColor(palette.accent),
                    visualTransformation = if (isSecretInput) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrect = false,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 120.dp),
                )
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (input.isNotBlank()) palette.userBubble else palette.surfaceAlt)
                    .clickable(enabled = input.isNotBlank()) { submitInput() }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Text(
                    text = if (runningCommand != null) "Send" else "Run",
                    color = if (input.isNotBlank()) palette.userBubbleText else palette.textMuted,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }

    // Prompt to restart after bootstrap extraction so the new userland environment is active
    if (showRestartPrompt) {
        AlertDialog(
            onDismissRequest = { showRestartPrompt = false },
            containerColor = palette.surface,
            title = { Text("Userland ready", color = palette.textPrimary, fontSize = 17.sp) },
            text = {
                Text(
                    "Restart Kwuo to activate the newly extracted bash, apt, and pkg environment?",
                    color = palette.textMuted,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRestartPrompt = false
                        val restart = Intent(context, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        }
                        context.startActivity(restart)
                        Runtime.getRuntime().exit(0)
                    }
                ) {
                    Text("Restart now", color = palette.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestartPrompt = false }) {
                    Text("Later", color = palette.textMuted)
                }
            },
        )
    }

    // Destructive command dialog
    pendingRisk?.let { (cmd, assessment) ->
        AlertDialog(
            onDismissRequest = { pendingRisk = null },
            containerColor = palette.surface,
            title = { Text("Potentially destructive", color = palette.danger, fontSize = 17.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        cmd,
                        color = palette.textPrimary,
                        fontFamily = KwuoMonoFont,
                        fontSize = 13.sp,
                    )
                    assessment.reasons.forEach { reason ->
                        Text("• $reason", color = palette.textMuted, fontSize = 13.sp)
                    }
                    Text(
                        "Safety net only — Kwuo cannot see inside scripts or aliases.",
                        color = palette.textMuted,
                        fontSize = 11.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRisk = null
                        onRunCommand(cmd)
                        input = ""
                    }
                ) {
                    Text("Run anyway", color = palette.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRisk = null }) {
                    Text("Cancel", color = palette.textMuted)
                }
            },
        )
    }

    // Settings dialog with theme selection
    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            containerColor = palette.surface,
            title = { Text("Settings", color = palette.textPrimary, fontSize = 18.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Theme", color = palette.textMuted, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            KwuoThemeId.entries.forEach { id ->
                                val selected = id == palette.id
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (selected) palette.userBubble else palette.surfaceAlt)
                                        .clickable { onThemeChange(id) }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = id.label,
                                        color = if (selected) palette.userBubbleText else palette.textPrimary,
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Wake lock", color = palette.textPrimary, fontSize = 14.sp)
                            Text("Keep CPU awake for long jobs", color = palette.textMuted, fontSize = 11.sp)
                        }
                        Switch(checked = wakeLockHeld, onCheckedChange = { onToggleWakeLock() })
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Smart match (opt-in)", color = palette.textPrimary, fontSize = 14.sp)
                            Text("Only chooses catalog IDs; never invents commands", color = palette.textMuted, fontSize = 11.sp)
                        }
                        Switch(checked = smartMatchEnabled, onCheckedChange = onSmartMatchChange)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-switch to Full Terminal", color = palette.textPrimary, fontSize = 14.sp)
                            Text("Open Term automatically for full-screen TUIs", color = palette.textMuted, fontSize = 11.sp)
                        }
                        Switch(checked = autoAltScreenEnabled, onCheckedChange = onAutoAltScreenChange)
                    }

                    Text(
                        text = "Export session as Markdown",
                        color = palette.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                showSettings = false
                                exportMarkdown()
                            }
                            .padding(vertical = 4.dp),
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Userland bootstrap", color = palette.textPrimary, fontSize = 14.sp)
                        Text(
                            bootstrapStatus
                                ?: "Refreshes filesDir/usr from the latest release while preserving \$HOME.",
                            color = palette.textMuted,
                            fontSize = 11.sp,
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.surfaceAlt)
                                .clickable(enabled = !bootstrapBusy) {
                                    bootstrapBusy = true
                                    bootstrapStatus = "Repairing userland..."
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            bootstrapManager.downloadAndInstallFromUrl { msg ->
                                                bootstrapStatus = msg
                                            }
                                        }
                                        bootstrapBusy = false
                                        res.onSuccess {
                                            bootstrapInstalled = bootstrapManager.isInstalled()
                                            bootstrapStatus = "Repaired. \$HOME preserved."
                                            showSettings = false
                                            showRestartPrompt = true
                                            Toast.makeText(context, "Userland repaired", Toast.LENGTH_SHORT).show()
                                        }.onFailure { e ->
                                            bootstrapStatus = e.message ?: "Repair failed"
                                        }
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = if (bootstrapBusy) "Repairing…" else "Repair bootstrap",
                                color = if (bootstrapBusy) palette.textMuted else palette.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    Text(
                        text = "Clear unpinned history",
                        color = palette.danger,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                onClearHistory()
                                showSettings = false
                            }
                            .padding(vertical = 4.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showSettings = false }) {
                    Text("Done", color = palette.accent)
                }
            },
        )
    }

    // Bin dialog
    if (showBin) {
        AlertDialog(
            onDismissRequest = { showBin = false },
            containerColor = palette.surface,
            title = { Text("Bin", color = palette.textPrimary, fontSize = 18.sp) },
            text = {
                if (binItems.isEmpty()) {
                    Text("Your Bin (~/.kwuo/bin) is empty.", color = palette.textMuted, fontSize = 13.sp)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        binItems.forEach { file ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.surfaceAlt)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = file.name,
                                    color = palette.textPrimary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Restore",
                                    color = palette.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clickable {
                                            if (onRestoreBin(file)) {
                                                binItems = onListBin()
                                                Toast.makeText(context, "Restored ${file.name}", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                        .padding(start = 8.dp),
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBin = false }) {
                    Text("Close", color = palette.accent)
                }
            },
        )
    }
}

@Composable
private fun HeaderIconAction(
    @androidx.annotation.DrawableRes iconRes: Int,
    contentDescription: String,
    palette: KwuoPalette,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(palette.surface)
            .clickable { onClick() },
    ) {
        Image(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            colorFilter = ColorFilter.tint(palette.textMuted),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun SmallPill(
    label: String,
    textColor: androidx.compose.ui.graphics.Color,
    bgColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(text = label, color = textColor, fontSize = 12.sp, fontFamily = KwuoMonoFont)
    }
}

@Composable
private fun CommandBlockItem(
    block: CommandBlock,
    palette: KwuoPalette,
    onCopy: () -> Unit,
    onRunAgain: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onOpenInTerminal: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleCollapse: () -> Unit,
) {
    val lines = remember(block.output) { block.output.lines() }
    val isLong = lines.size > 40
    val displayOutput = remember(block.output, block.isCollapsed) {
        if (block.isCollapsed && isLong) {
            (lines.take(5) + listOf("… ${lines.size - 20} lines hidden …") + lines.takeLast(15))
                .joinToString("\n")
        } else {
            block.output
        }
    }
    val annotatedOutput = remember(displayOutput, palette) {
        AnsiCompose.toAnnotatedString(displayOutput, palette)
    }
    val exitExplanation = remember(block.exitCode, block.command) {
        ExitCodeExplainer.explain(block.exitCode, block.command)
    }
    var showExplainer by remember(block.id, block.exitCode) {
        mutableStateOf(block.exitCode in listOf(126, 127, 137, 139, 255))
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        // Right-aligned flat command bubble
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp, 14.dp, 4.dp, 14.dp))
                    .background(palette.userBubble)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    text = block.command,
                    color = palette.userBubbleText,
                    fontFamily = KwuoMonoFont,
                    fontSize = 13.sp,
                )
            }
        }

        // Left-aligned flat, borderless output card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp, 14.dp, 14.dp, 14.dp))
                .background(palette.surface)
                .padding(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val statusColor = when (block.status) {
                    BlockStatus.SUCCEEDED -> palette.success
                    BlockStatus.FAILED -> palette.danger
                    BlockStatus.RUNNING -> palette.warning
                    else -> palette.textMuted
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = when (block.status) {
                            BlockStatus.RUNNING -> "Running…"
                            BlockStatus.SUCCEEDED -> if (block.isPinned) "Done · Pinned" else "Done"
                            BlockStatus.FAILED -> "Failed (exit ${block.exitCode ?: "?"})"
                            BlockStatus.STOPPED -> "Stopped"
                            BlockStatus.LIVE -> "Live session"
                        },
                        color = statusColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    if (isLong) {
                        Text(
                            text = if (block.isCollapsed) "Expand" else "Collapse",
                            color = palette.accent,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .clickable { onToggleCollapse() }
                                .padding(horizontal = 4.dp),
                        )
                    }
                }

                if (annotatedOutput.text.isNotEmpty()) {
                    Text(
                        text = annotatedOutput,
                        color = palette.textPrimary,
                        fontFamily = KwuoMonoFont,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }

                // Structured exit-code explainer card
                if (showExplainer && exitExplanation != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (exitExplanation.code == 137) palette.warning.copy(alpha = 0.14f)
                                else palette.surfaceAlt
                            )
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Exit ${exitExplanation.code} · ${exitExplanation.title}",
                            color = if (exitExplanation.code == 137) palette.warning else palette.textPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = exitExplanation.detail,
                            color = palette.textMuted,
                            fontSize = 11.sp,
                        )
                        exitExplanation.suggestion?.let { tip ->
                            Text(
                                text = tip,
                                color = palette.accent,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }

                // Quiet action bar
                if (block.status != BlockStatus.RUNNING) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        BlockAction("Copy", palette, onCopy)
                        BlockAction("Run again", palette, onRunAgain)
                        BlockAction("Edit", palette, onEdit)
                        BlockAction("Share", palette, onShare)
                        BlockAction("Term", palette, onOpenInTerminal)
                        if (exitExplanation != null) {
                            BlockAction(if (showExplainer) "Hide hint" else "Explain", palette) {
                                showExplainer = !showExplainer
                            }
                        }
                        BlockAction(if (block.isPinned) "Unpin" else "Pin", palette, onTogglePin)
                    }
                }
            }
        }
    }
}

@Composable
private fun BlockAction(label: String, palette: KwuoPalette, onClick: () -> Unit) {
    Text(
        text = label,
        color = palette.textMuted,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clickable { onClick() }
            .padding(vertical = 2.dp),
    )
}
