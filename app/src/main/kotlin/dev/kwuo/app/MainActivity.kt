package dev.kwuo.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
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

private val BgDark = Color(0xFF0E1116)
private val CardDark = Color(0xFF171B22)
private val BubbleUser = Color(0xFF1F6FEB)
private val TextPrimary = Color(0xFFE6EDF3)
private val TextMuted = Color(0xFF8B949E)
private val DangerRed = Color(0xFFF85149)
private val SuccessGreen = Color(0xFF3FB950)

class MainActivity : ComponentActivity() {

    private var sessionService by mutableStateOf<SessionService?>(null)
    private var isBound = false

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
        val serviceIntent = Intent(this, SessionService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }

        val fallbackCwd = filesDir.absolutePath
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = BgDark,
                    surface = CardDark,
                    primary = BubbleUser,
                    onBackground = TextPrimary,
                    onSurface = TextPrimary,
                )
            ) {
                val svc = sessionService
                val cwdFlow = remember(svc) { svc?.cwd ?: MutableStateFlow(fallbackCwd) }
                val blocksFlow = remember(svc) { svc?.blocks ?: MutableStateFlow(emptyList()) }
                val cwd by cwdFlow.collectAsState()
                val blocks by blocksFlow.collectAsState()

                KwuoScreen(
                    cwd = cwd.ifBlank { fallbackCwd },
                    blocks = blocks,
                    onRunCommand = { cmd -> svc?.executeCommand(cmd) },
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KwuoScreen(
    cwd: String,
    blocks: List<CommandBlock>,
    onRunCommand: (String) -> Unit,
) {
    var mode by remember { mutableStateOf(ComposerMode.ASK) }
    var input by remember { mutableStateOf("") }
    var pendingRisk by remember { mutableStateOf<Pair<String, RiskAssessment>?>(null) }

    fun submitCommand(raw: String) {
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

    val catalogMatches: List<CatalogAction> = remember(input, mode) {
        if (mode == ComposerMode.ASK && input.isNotBlank()) {
            KeywordSearch.search(input, DefaultCatalog.actions, limit = 4)
        } else {
            emptyList()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("kwuo", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(cwd, fontSize = 11.sp, color = TextMuted, maxLines = 1)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = BgDark,
                    titleContentColor = TextPrimary,
                )
            )
        },
        containerColor = BgDark,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
            ) {
                items(blocks, key = { it.id }) { block ->
                    CommandBlockItem(block)
                }
            }

            if (catalogMatches.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    catalogMatches.forEach { action ->
                        SuggestionChip(
                            onClick = {
                                input = action.command
                                mode = ComposerMode.CMD
                            },
                            label = { Text(action.label, fontSize = 12.sp) },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf("Tab", "Esc", "Ctrl-C", "↑", "↓", "|", "/").forEach { key ->
                    AssistChip(
                        onClick = {
                            if (key == "|" || key == "/") input += key
                        },
                        label = { Text(key, fontSize = 12.sp, fontFamily = FontFamily.Monospace) },
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CardDark)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = {
                        mode = if (mode == ComposerMode.ASK) ComposerMode.CMD else ComposerMode.ASK
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(if (mode == ComposerMode.ASK) "Ask" else "⌘", fontWeight = FontWeight.Bold)
                }

                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            if (mode == ComposerMode.ASK) "Ask what you want to do…" else "Type a shell command…",
                            color = TextMuted,
                            fontSize = 14.sp,
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrect = false,
                    ),
                )

                Button(
                    onClick = { submitCommand(input) },
                    enabled = input.isNotBlank(),
                ) {
                    Text("Run")
                }
            }
        }
    }

    pendingRisk?.let { (cmd, assessment) ->
        AlertDialog(
            onDismissRequest = { pendingRisk = null },
            title = { Text("Potentially destructive command", color = DangerRed) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(cmd, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    assessment.reasons.forEach { reason ->
                        Text("• $reason", fontSize = 13.sp)
                    }
                    Text(
                        "Safety net only — Kwuo cannot see inside scripts or aliases.",
                        fontSize = 11.sp,
                        color = TextMuted,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingRisk = null
                        onRunCommand(cmd)
                        input = ""
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed),
                ) {
                    Text("Run anyway")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRisk = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun CommandBlockItem(block: CommandBlock) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Surface(
                color = BubbleUser,
                shape = RoundedCornerShape(14.dp, 14.dp, 4.dp, 14.dp),
            ) {
                Text(
                    text = block.command,
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        Surface(
            color = CardDark,
            shape = RoundedCornerShape(4.dp, 14.dp, 14.dp, 14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                val statusColor = when (block.status) {
                    BlockStatus.SUCCEEDED -> SuccessGreen
                    BlockStatus.FAILED -> DangerRed
                    BlockStatus.RUNNING -> Color(0xFFD29922)
                    else -> TextMuted
                }
                Text(
                    text = when (block.status) {
                        BlockStatus.RUNNING -> "Running…"
                        BlockStatus.SUCCEEDED -> "Done"
                        BlockStatus.FAILED -> "Failed (exit ${block.exitCode ?: "?"})"
                        BlockStatus.STOPPED -> "Stopped"
                        BlockStatus.LIVE -> "Live session"
                    },
                    color = statusColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (block.output.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = block.output,
                        color = TextPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}
