package dev.kwuo.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.termux.terminal.TerminalColors
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

/**
 * Full-screen TerminalView mode backed by Apache-2.0 Termux TerminalView/TerminalSession.
 *
 * Key fixes over v1:
 * - Wires onTextChanged() -> terminalView.onScreenUpdated() so output renders immediately.
 * - Wires clipboard copy/paste, bell haptics, live title updates, and pinch-to-zoom.
 * - Applies KwuoPalette colors (bg/fg/cursor/ANSI 16-color scheme) to TerminalView.
 * - Provides a touch extra-keys bar with latching Ctrl, Alt, and Shift modifiers.
 * - Scales font size in sp (persisted in KwuoPrefs) instead of hardcoded px.
 */
@Composable
fun FullScreenTerminal(
    palette: KwuoPalette,
    cwd: String,
    bootstrapManager: BootstrapManager,
    onExit: (String) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { KwuoPrefs(context) }
    val shell = remember { bootstrapManager.preferredShell() }
    val envArray = remember {
        val env = System.getenv().toMutableMap()
        bootstrapManager.applyEnvironment(env)
        env.entries.map { "${it.key}=${it.value}" }.toTypedArray()
    }

    var title by remember { mutableStateOf("Full Terminal") }
    var fontSizeSp by remember { mutableFloatStateOf(prefs.getTerminalFontSizeSp()) }
    var ctrlLatched by remember { mutableStateOf(false) }
    var altLatched by remember { mutableStateOf(false) }
    var shiftLatched by remember { mutableStateOf(false) }
    var terminalViewRef by remember { mutableStateOf<TerminalView?>(null) }

    val colorScheme = remember(palette) { buildTerminalColorScheme(palette) }

    val sessionClient = remember {
        object : TerminalSessionClient {
            override fun onTextChanged(changedSession: TerminalSession) {
                terminalViewRef?.post { terminalViewRef?.onScreenUpdated() }
            }

            override fun onTitleChanged(changedSession: TerminalSession) {
                val t = changedSession.title?.trim().orEmpty()
                if (t.isNotEmpty()) title = t
            }

            override fun onSessionFinished(finishedSession: TerminalSession) {
                onExit("Session exited (code ${finishedSession.exitStatus}).")
            }

            override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
                if (text.isNullOrEmpty()) return
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Kwuo terminal", text))
                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
            }

            override fun onPasteTextFromClipboard(session: TerminalSession?) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val pasteText = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                if (!pasteText.isNullOrEmpty()) {
                    session?.write(pasteText)
                }
            }

            override fun onBell(session: TerminalSession) {
                terminalViewRef?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }

            override fun onColorsChanged(session: TerminalSession) {
                terminalViewRef?.post { terminalViewRef?.onScreenUpdated() }
            }

            override fun onTerminalCursorStateChange(state: Boolean) {
                terminalViewRef?.post { terminalViewRef?.setTerminalCursorBlinkerState(state, true) }
            }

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
    }

    val hasNativePty = remember {
        try {
            System.loadLibrary("termux")
            true
        } catch (_: Throwable) {
            false
        }
    }

    val session = remember(hasNativePty) {
        if (!hasNativePty) null
        else try {
            TerminalSession(shell, cwd, arrayOf(shell, "-l"), envArray, 4000, sessionClient)
        } catch (_: Throwable) {
            null
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { session?.finishIfRunning() }
        }
    }

    fun spToPx(sp: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        sp,
        context.resources.displayMetrics,
    ).toInt().coerceAtLeast(16)

    fun sendRaw(seq: String) {
        session?.write(seq)
        if (ctrlLatched) ctrlLatched = false
        if (altLatched) altLatched = false
        if (shiftLatched) shiftLatched = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .imePadding()
            .systemBarsPadding(),
    ) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.surface)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.surfaceAlt)
                    .clickable {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (!text.isNullOrEmpty()) {
                            session?.write(text)
                        } else {
                            Toast.makeText(context, "Clipboard empty", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .semantics { contentDescription = "Paste from clipboard" },
            ) {
                Text("Paste", color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.surfaceAlt)
                    .clickable { onExit("Returned from full terminal.") }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .semantics { contentDescription = "Return to chat view" },
            ) {
                Text("Chat", color = palette.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        if (session == null) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Native PTY (libtermux.so) is not loaded on this device.",
                    color = palette.textMuted,
                    fontSize = 13.sp,
                )
            }
        } else {
            AndroidView(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(palette.background),
                factory = { ctx ->
                    TerminalView(ctx, null).apply {
                        setBackgroundColor(palette.background.toArgb())
                        setTextSize(spToPx(fontSizeSp))
                        isFocusable = true
                        isFocusableInTouchMode = true
                        attachSession(session)
                        applyThemeColors(session, colorScheme)
                        terminalViewRef = this
                        setTerminalViewClient(object : TerminalViewClient {
                            override fun onScale(scale: Float): Float {
                                val next = (fontSizeSp * scale).coerceIn(8f, 32f)
                                fontSizeSp = next
                                prefs.setTerminalFontSizeSp(next)
                                setTextSize(spToPx(next))
                                return 1.0f
                            }

                            override fun onSingleTapUp(e: MotionEvent?) {
                                requestFocus()
                            }

                            override fun shouldBackButtonBeMappedToEscape(): Boolean = false
                            override fun shouldEnforceCharBasedInput(): Boolean = false
                            override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
                            override fun isTerminalViewSelected(): Boolean = true
                            override fun copyModeChanged(copyMode: Boolean) {}

                            override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TerminalSession?): Boolean {
                                if (keyCode == KeyEvent.KEYCODE_ENTER && e?.hasNoModifiers() == true) {
                                    return false
                                }
                                return false
                            }

                            override fun onKeyUp(keyCode: Int, e: KeyEvent?): Boolean = false
                            override fun onLongPress(event: MotionEvent?): Boolean = false

                            override fun readControlKey(): Boolean = ctrlLatched.also { if (it) ctrlLatched = false }
                            override fun readAltKey(): Boolean = altLatched.also { if (it) altLatched = false }
                            override fun readShiftKey(): Boolean = shiftLatched.also { if (it) shiftLatched = false }
                            override fun readFnKey(): Boolean = false

                            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean {
                                return false
                            }

                            override fun onEmulatorSet() {
                                applyThemeColors(session, colorScheme)
                                onScreenUpdated()
                                requestFocus()
                            }

                            override fun logError(tag: String?, message: String?) {}
                            override fun logWarn(tag: String?, message: String?) {}
                            override fun logInfo(tag: String?, message: String?) {}
                            override fun logDebug(tag: String?, message: String?) {}
                            override fun logVerbose(tag: String?, message: String?) {}
                            override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
                            override fun logStackTrace(tag: String?, e: Exception?) {}
                        })
                        post {
                            requestFocus()
                            onScreenUpdated()
                        }
                    }
                },
                update = { view ->
                    view.setBackgroundColor(palette.background.toArgb())
                    view.setTextSize(spToPx(fontSizeSp))
                    applyThemeColors(session, colorScheme)
                    view.onScreenUpdated()
                },
            )

            // Extra-keys toolbar matching Termux ergonomics
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surface)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ExtraKeyChip("Esc", palette) { sendRaw("\u001b") }
                ExtraKeyChip("Ctrl", palette, active = ctrlLatched) { ctrlLatched = !ctrlLatched }
                ExtraKeyChip("Alt", palette, active = altLatched) { altLatched = !altLatched }
                ExtraKeyChip("Shift", palette, active = shiftLatched) { shiftLatched = !shiftLatched }
                ExtraKeyChip("Tab", palette) { sendRaw(if (shiftLatched) "\u001b[Z" else "\t") }
                ExtraKeyChip("←", palette) { sendRaw("\u001b[D") }
                ExtraKeyChip("↓", palette) { sendRaw("\u001b[B") }
                ExtraKeyChip("↑", palette) { sendRaw("\u001b[A") }
                ExtraKeyChip("→", palette) { sendRaw("\u001b[C") }
                ExtraKeyChip("Home", palette) { sendRaw("\u001b[H") }
                ExtraKeyChip("End", palette) { sendRaw("\u001b[F") }
                ExtraKeyChip("PgUp", palette) { sendRaw("\u001b[5~") }
                ExtraKeyChip("PgDn", palette) { sendRaw("\u001b[6~") }
                ExtraKeyChip("^C", palette, tintDanger = true) { sendRaw("\u0003") }
                ExtraKeyChip("^D", palette) { sendRaw("\u0004") }
                ExtraKeyChip("/", palette) { sendRaw("/") }
                ExtraKeyChip("-", palette) { sendRaw("-") }
                ExtraKeyChip("|", palette) { sendRaw("|") }
                ExtraKeyChip("~", palette) { sendRaw("~") }
            }
        }
    }
}

@Composable
private fun ExtraKeyChip(
    label: String,
    palette: KwuoPalette,
    active: Boolean = false,
    tintDanger: Boolean = false,
    onClick: () -> Unit,
) {
    val bg = when {
        active -> palette.userBubble
        else -> palette.surfaceAlt
    }
    val fg = when {
        active -> palette.userBubbleText
        tintDanger -> palette.danger
        else -> palette.textPrimary
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 7.dp)
            .semantics { contentDescription = "Key $label" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
        )
    }
}

private fun applyThemeColors(session: TerminalSession?, scheme: TerminalColors) {
    val emulator = session?.emulator ?: return
    System.arraycopy(scheme.mCurrentColors, 0, emulator.mColors.mCurrentColors, 0, TerminalColors.NUM_INDEXED_COLORS)
}

private fun buildTerminalColorScheme(palette: KwuoPalette): TerminalColors {
    val colors = TerminalColors()
    val fg = palette.textPrimary.toArgb()
    val bg = palette.background.toArgb()
    val cursor = palette.accent.toArgb()

    colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND] = fg
    colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND] = bg
    colors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] = cursor

    // 16 ANSI colors tuned for legibility on dark and light themes.
    val ansi = if (palette.isLight) {
        intArrayOf(
            Color.parseColor("#24292F"), // black
            Color.parseColor("#CF222E"), // red
            Color.parseColor("#116329"), // green
            Color.parseColor("#4D2D00"), // yellow
            Color.parseColor("#0969DA"), // blue
            Color.parseColor("#8250DF"), // magenta
            Color.parseColor("#1B7C83"), // cyan
            Color.parseColor("#6E7781"), // white
            Color.parseColor("#57606A"), // bright black
            Color.parseColor("#A40E26"), // bright red
            Color.parseColor("#1A7F37"), // bright green
            Color.parseColor("#633C01"), // bright yellow
            Color.parseColor("#218BFF"), // bright blue
            Color.parseColor("#A475F9"), // bright magenta
            Color.parseColor("#3192AA"), // bright cyan
            Color.parseColor("#8C959F"), // bright white
        )
    } else {
        intArrayOf(
            Color.parseColor("#484F58"), // black
            Color.parseColor("#FF7B72"), // red
            Color.parseColor("#3FB950"), // green
            Color.parseColor("#D29922"), // yellow
            Color.parseColor("#58A6FF"), // blue
            Color.parseColor("#BC8CFF"), // magenta
            Color.parseColor("#39C5CF"), // cyan
            Color.parseColor("#B1BAC4"), // white
            Color.parseColor("#6E7681"), // bright black
            Color.parseColor("#FFA198"), // bright red
            Color.parseColor("#56D364"), // bright green
            Color.parseColor("#E3B341"), // bright yellow
            Color.parseColor("#79C0FF"), // bright blue
            Color.parseColor("#D2A8FF"), // bright magenta
            Color.parseColor("#56D4DD"), // bright cyan
            Color.parseColor("#F0F6FC"), // bright white
        )
    }
    for (i in ansi.indices) {
        colors.mCurrentColors[i] = ansi[i]
    }
    return colors
}
