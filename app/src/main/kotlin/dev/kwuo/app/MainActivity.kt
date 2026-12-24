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
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kwuo.catalog.CatalogAction
import dev.kwuo.catalog.DefaultCatalog
import dev.kwuo.catalog.KeywordSearch
import dev.kwuo.session.BlockStatus
import dev.kwuo.session.CommandBlock
import dev.kwuo.session.RiskAssessment
import dev.kwuo.session.RiskChecker
import kotlinx.coroutines.flow.MutableStateFlow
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
            val palette = KwuoThemes.byId(themeId)

            MaterialTheme(colorScheme = KwuoThemes.toColorScheme(palette)) {
                val svc = sessionService
                val cwdFlow = remember(svc) { svc?.cwd ?: MutableStateFlow(fallbackCwd) }
                val blocksFlow = remember(svc) { svc?.blocks ?: MutableStateFlow(emptyList()) }
                val runningFlow = remember(svc) { svc?.runningCommand ?: MutableStateFlow(null) }
                val wakeFlow = remember(svc) { svc?.wakeLockHeld ?: MutableStateFlow(false) }

                val cwd by cwdFlow.collectAsState()
                val blocks by blocksFlow.collectAsState()
                val runningCommand by runningFlow.collectAsState()
                val wakeLockHeld by wakeFlow.collectAsState()

                KwuoScreen(
                    palette = palette,
                    cwd = cwd.ifBlank { fallbackCwd },
                    blocks = blocks,
                    runningCommand = runningCommand,
                    wakeLockHeld = wakeLockHeld,
                    smartMatchEnabled = smartMatch,
                    onThemeChange = {
                        themeId = it
                        prefs.setTheme(it)
                    },
                    onSmartMatchChange = {
                        smartMatch = it
                        prefs.setSmartMatchEnabled(it)
                    },
                    onRunCommand = { svc?.executeCommand(it) },
                    onSendStdin = { text, echoOff -> svc?.sendStdin(text, echoOff) },
                    onSendEof = { svc?.sendEof() },
                    onStopRunning = { svc?.stopRunning() },
                    onTogglePin = { svc?.togglePin(it) },
                    onToggleCollapse = { svc?.toggleCollapse(it) },
                    onToggleWakeLock = { svc?.toggleWakeLock() },
                    onClearHistory = { svc?.clearHistory() },
                    onListBin = { svc?.listBin() ?: emptyList() },
                    onRestoreBin = { svc?.restoreFromBin(it) ?: false },
                )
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
}

enum class ComposerMode { ASK, CMD }

@Composable
fun KwuoScreen(
    palette: KwuoPalette,
    cwd: String,
    blocks: List<CommandBlock>,
    runningCommand: String?,
    wakeLockHeld: Boolean,
    smartMatchEnabled: Boolean,
    onThemeChange: (KwuoThemeId) -> Unit,
    onSmartMatchChange: (Boolean) -> Unit,
    onRunCommand: (String) -> Unit,
    onSendStdin: (String, Boolean) -> Unit,
    onSendEof: () -> Unit,
    onStopRunning: () -> Unit,
    onTogglePin: (String) -> Unit,
    onToggleCollapse: (String) -> Unit,
    onToggleWakeLock: () -> Unit,
    onClearHistory: () -> Unit,
    onListBin: () -> List<File>,
    onRestoreBin: (File) -> Boolean,
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()

    var mode by remember { mutableStateOf(ComposerMode.ASK) }
    var input by remember { mutableStateOf("") }
    var echoOff by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var showBin by remember { mutableStateOf(false) }
    var binItems by remember { mutableStateOf<List<File>>(emptyList()) }
    var pendingRisk by remember { mutableStateOf<Pair<String, RiskAssessment>?>(null) }

    val visibleBlocks = remember(blocks, searchQuery) {
        if (searchQuery.isBlank()) blocks
        else {
            val q = searchQuery.lowercase()
            blocks.filter {
                it.command.lowercase().contains(q) || it.output.lowercase().contains(q)
            }
        }
    }

    val pinnedBlocks = remember(blocks) { blocks.filter { it.isPinned } }

    LaunchedEffect(visibleBlocks.size) {
        if (visibleBlocks.isNotEmpty() && searchQuery.isBlank()) {
            listState.animateScrollToItem(visibleBlocks.lastIndex)
        }
    }

    val lastOutput = visibleBlocks.lastOrNull()?.output.orEmpty()
    val showYesNoPrompt = runningCommand != null &&
        Regex("""\[[yY]/[nN]\]\s*$""").containsMatchIn(lastOutput.trimEnd())

    fun copyText(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
    }

    fun shareText(text: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(send, "Share output"))
    }

    fun submitInput() {
        val raw = input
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

    val catalogMatches: List<CatalogAction> = remember(input, mode, runningCommand) {
        if (runningCommand == null && mode == ComposerMode.ASK && input.isNotBlank()) {
            KeywordSearch.search(input, DefaultCatalog.actions, limit = 4)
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
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "kwuo",
                    color = palette.textPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = cwd,
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HeaderIconAction("Search", palette) {
                showSearch = !showSearch
                if (!showSearch) searchQuery = ""
            }
            Spacer(Modifier.width(8.dp))
            HeaderIconAction("Bin", palette) {
                binItems = onListBin()
                showBin = true
            }
            Spacer(Modifier.width(8.dp))
            HeaderIconAction("Settings", palette) { showSettings = true }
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
                Text(
                    text = "Stop",
                    color = palette.danger,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onStopRunning() }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        // Thread
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 10.dp),
        ) {
            items(visibleBlocks, key = { it.id }) { block ->
                CommandBlockItem(
                    block = block,
                    palette = palette,
                    onCopy = { copyText(block.command, block.output.ifBlank { block.command }) },
                    onRunAgain = { onRunCommand(block.command) },
                    onEdit = {
                        input = block.command
                        mode = ComposerMode.CMD
                    },
                    onShare = { shareText("$ ${block.command}\n${block.output}") },
                    onTogglePin = { onTogglePin(block.id) },
                    onToggleCollapse = { onToggleCollapse(block.id) },
                )
            }
        }

        // [y/N] quick prompt buttons when detected
        if (showYesNoPrompt) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SmallPill("Yes", palette.success, palette.surfaceAlt) { onSendStdin("y", false) }
                SmallPill("No", palette.danger, palette.surfaceAlt) { onSendStdin("n", false) }
            }
        }

        // Offline Ask-mode catalog suggestions
        if (catalogMatches.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                catalogMatches.forEach { action ->
                    SmallPill(action.label, palette.textPrimary, palette.surfaceAlt) {
                        input = action.command
                        mode = ComposerMode.CMD
                    }
                }
            }
        }

        // Quick keys row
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
            }
            listOf("Tab", "Esc", "|", "/", "~", "-la").forEach { key ->
                SmallPill(key, palette.textMuted, palette.surface) {
                    when (key) {
                        "Tab" -> input += "\t"
                        "Esc" -> input = ""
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
            verticalAlignment = Alignment.CenterVertically,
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
                            runningCommand != null && echoOff -> "Hidden input (never saved)…"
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
                    singleLine = true,
                    textStyle = TextStyle(
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        fontFamily = if (mode == ComposerMode.CMD && runningCommand == null) {
                            FontFamily.Monospace
                        } else {
                            FontFamily.Default
                        },
                    ),
                    cursorBrush = SolidColor(palette.accent),
                    visualTransformation = if (runningCommand != null && echoOff) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrect = false,
                    ),
                    modifier = Modifier.fillMaxWidth(),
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
                        fontFamily = FontFamily.Monospace,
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

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Userland bootstrap", color = palette.textPrimary, fontSize = 14.sp)
                        Text(
                            "App ID: dev.kwuo.app (API 28 Route A). Custom-prefix aarch64 package repo not bundled in this build.",
                            color = palette.textMuted,
                            fontSize = 11.sp,
                        )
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
private fun HeaderIconAction(label: String, palette: KwuoPalette, onClick: () -> Unit) {
    Text(
        text = label,
        color = palette.textMuted,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(palette.surface)
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 5.dp),
    )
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
        Text(text = label, color = textColor, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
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
                    fontFamily = FontFamily.Monospace,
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

                if (displayOutput.isNotEmpty()) {
                    Text(
                        text = displayOutput,
                        color = palette.textPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }

                // Structured guidance cards
                if (block.exitCode == 137) {
                    Text(
                        text = "Stopped by Android (signal 9). Enable Wake lock in Settings, or on Android 14+ turn on 'Disable child process restrictions' in Developer Options.",
                        color = palette.warning,
                        fontSize = 11.sp,
                    )
                } else if (block.exitCode == 127) {
                    Text(
                        text = "Command not found. Check spelling or install the package once the custom userland bootstrap is available.",
                        color = palette.textMuted,
                        fontSize = 11.sp,
                    )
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
