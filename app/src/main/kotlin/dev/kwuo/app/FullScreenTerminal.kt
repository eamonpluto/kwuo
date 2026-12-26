package dev.kwuo.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.termux.terminal.TerminalColors
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

/**
 * Full-screen TerminalView mode sharing the active tab's single persistent [TerminalSession].
 *
 * Switching between Chat and Full Terminal is a pure UI view swap:
 * - Never spawns a second shell.
 * - Never calls finishIfRunning() on dispose.
 * - Restores the service's headless TerminalSessionClient when returning to Chat.
 */
@Composable
fun FullScreenTerminal(
    palette: KwuoPalette,
    session: TerminalSession?,
    sessionTitle: String = "Full Terminal",
    onDetach: () -> Unit,
    onExit: (String) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { KwuoPrefs(context) }

    var title by remember(sessionTitle) { mutableStateOf(sessionTitle.ifBlank { "Full Terminal" }) }
    var fontSizeSp by remember { mutableFloatStateOf(prefs.getTerminalFontSizeSp()) }
    var ctrlLatched by remember { mutableStateOf(false) }
    var altLatched by remember { mutableStateOf(false) }
    var shiftLatched by remember { mutableStateOf(false) }
    var terminalViewRef by remember { mutableStateOf<TerminalView?>(null) }

    val colorScheme = remember(palette) { AnsiCompose.buildTerminalColorScheme(palette) }

    val viewSessionClient = remember(session, context) {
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

            override fun onCopyTextToClipboard(s: TerminalSession, text: String?) {
                if (text.isNullOrEmpty()) return
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Kwuo terminal", text))
                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
            }

            override fun onPasteTextFromClipboard(s: TerminalSession?) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val pasteText = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                if (!pasteText.isNullOrEmpty()) {
                    s?.write(pasteText)
                }
            }

            override fun onBell(s: TerminalSession) {
                terminalViewRef?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }

            override fun onColorsChanged(s: TerminalSession) {
                terminalViewRef?.post { terminalViewRef?.onScreenUpdated() }
            }

            override fun onTerminalCursorStateChange(state: Boolean) {
                terminalViewRef?.post { terminalViewRef?.setTerminalCursorBlinkerState(state, true) }
            }

            override fun setTerminalShellPid(s: TerminalSession, pid: Int) {}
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

    // Bind the UI client while FullScreenTerminal is visible; restore headless client on dispose.
    // Intentionally never kills or restarts the underlying TerminalSession.
    DisposableEffect(session, viewSessionClient) {
        session?.updateTerminalSessionClient(viewSessionClient)
        onDispose {
            onDetach()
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
                        val tv = terminalViewRef ?: return@clickable
                        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                        val imeVisible = ViewCompat.getRootWindowInsets(tv)
                            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                        if (imeVisible) {
                            imm.hideSoftInputFromWindow(tv.windowToken, 0)
                        } else {
                            tv.requestFocus()
                            imm.showSoftInput(tv, InputMethodManager.SHOW_IMPLICIT)
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 5.dp)
                    .semantics { contentDescription = "Toggle keyboard" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_keyboard),
                    contentDescription = null,
                    tint = palette.textPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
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
                    .clickable { onExit("Returned to chat (session still running).") }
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
                        ResourcesCompat.getFont(ctx, R.font.dejavu_sans_mono)?.let { tf ->
                            setTypeface(tf)
                        }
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

                            override fun onKeyDown(keyCode: Int, e: KeyEvent?, s: TerminalSession?): Boolean {
                                // Volume keys act as one-shot Ctrl (down) and Alt (up) modifiers.
                                if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                                    ctrlLatched = !ctrlLatched
                                    return true
                                }
                                if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                                    altLatched = !altLatched
                                    return true
                                }
                                // Hardware keyboard Ctrl+Shift+C / Ctrl+Shift+V clipboard shortcuts.
                                if (e != null && e.isCtrlPressed && e.isShiftPressed) {
                                    when (keyCode) {
                                        KeyEvent.KEYCODE_C -> {
                                            val tv = terminalViewRef
                                            val selected = tv?.selectedText?.takeIf { it.isNotEmpty() }
                                                ?: tv?.storedSelectedText?.takeIf { it.isNotEmpty() }
                                            if (!selected.isNullOrEmpty()) {
                                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                cm.setPrimaryClip(ClipData.newPlainText("Kwuo terminal", selected))
                                                tv?.unsetStoredSelectedText()
                                                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                                            }
                                            return true
                                        }
                                        KeyEvent.KEYCODE_V -> {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            val pasteText = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                                            if (!pasteText.isNullOrEmpty()) {
                                                s?.write(pasteText)
                                            }
                                            return true
                                        }
                                    }
                                }
                                return false
                            }

                            override fun onKeyUp(keyCode: Int, e: KeyEvent?): Boolean = false
                            override fun onLongPress(event: MotionEvent?): Boolean = false

                            override fun readControlKey(): Boolean = ctrlLatched.also { if (it) ctrlLatched = false }
                            override fun readAltKey(): Boolean = altLatched.also { if (it) altLatched = false }
                            override fun readShiftKey(): Boolean = shiftLatched.also { if (it) shiftLatched = false }
                            override fun readFnKey(): Boolean = false

                            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, s: TerminalSession?): Boolean {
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
                    view.attachSession(session)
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
    val bg = if (active) palette.userBubble else palette.surfaceAlt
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
            fontFamily = KwuoMonoFont,
            fontWeight = FontWeight.Medium,
        )
    }
}

private fun applyThemeColors(session: TerminalSession?, scheme: TerminalColors) {
    val emulator = session?.emulator ?: return
    System.arraycopy(scheme.mCurrentColors, 0, emulator.mColors.mCurrentColors, 0, TextStyle.NUM_INDEXED_COLORS)
}
