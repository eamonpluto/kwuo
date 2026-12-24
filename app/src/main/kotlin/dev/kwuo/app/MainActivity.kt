package dev.kwuo.app

import android.os.Bundle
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val BgDark = Color(0xFF0E1116)
private val CardDark = Color(0xFF171B22)
private val BubbleUser = Color(0xFF1F6FEB)
private val TextPrimary = Color(0xFFE6EDF3)
private val TextMuted = Color(0xFF8B949E)
private val DangerRed = Color(0xFFF85149)
private val SuccessGreen = Color(0xFF3FB950)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val homeDir = filesDir.absolutePath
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
                KwuoScreen(initialCwd = homeDir)
            }
        }
    }
}

enum class ComposerMode { ASK, CMD }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KwuoScreen(initialCwd: String) {
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(ComposerMode.ASK) }
    var input by remember { mutableStateOf("") }
    var cwd by remember { mutableStateOf(initialCwd) }
    var blocks by remember {
        mutableStateOf(
            listOf(
                CommandBlock(
                    id = "welcome",
                    command = "kwuo",
                    cwd = initialCwd,
                    output = "Welcome to Kwuo. Ask in plain words or switch to ⌘ for shell commands.",
                    status = BlockStatus.SUCCEEDED,
                    exitCode = 0,
                )
            )
        )
    }
    var pendingRisk by remember { mutableStateOf<Pair<String, RiskAssessment>?>(null) }

    fun executeCommand(cmd: String) {
        val id = "b-${System.currentTimeMillis()}"
        blocks = blocks + CommandBlock(
            id = id,
            command = cmd,
            cwd = cwd,
            output = "",
            status = BlockStatus.RUNNING,
        )
        scope.launch {
            val (exitCode, output) = withContext(Dispatchers.IO) {
                runCatching {
                    val proc = ProcessBuilder("/system/bin/sh", "-c", cmd)
                        .directory(File(cwd))
                        .redirectErrorStream(true)
                        .start()
                    val text = proc.inputStream.bufferedReader().readText()
                    val code = proc.waitFor()
                    code to text.trimEnd()
                }.getOrElse { e ->
                    127 to (e.message ?: "Failed to execute command")
                }
            }
            val status = when (exitCode) {
                0 -> BlockStatus.SUCCEEDED
                130, 143 -> BlockStatus.STOPPED
                else -> BlockStatus.FAILED
            }
            blocks = blocks.map {
                if (it.id == id) it.copy(output = output, status = status, exitCode = exitCode) else it
            }
        }
    }

    fun submitCommand(raw: String) {
        val cmd = raw.trim()
        if (cmd.isEmpty()) return
        val risk = RiskChecker.check(cmd)
        if (risk.warn) {
            pendingRisk = cmd to risk
        } else {
            executeCommand(cmd)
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

            // Offline Ask-mode catalog suggestions (never auto-run)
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

            // Quick keys row (SPEC §6.2)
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

            // Composer row with [ ⌘ | Ask ] toggle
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
                        executeCommand(cmd)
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
        // Right-aligned command bubble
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

        // Left-aligned output card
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
