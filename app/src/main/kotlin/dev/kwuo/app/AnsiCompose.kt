package dev.kwuo.app

import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.termux.terminal.TerminalColors
import com.termux.terminal.TextStyle
import dev.kwuo.session.AnsiParser

/**
 * Shared 16-color ANSI theme mapping used by both Chat cards (AnsiParser -> AnnotatedString)
 * and Full-Screen TerminalView (TerminalColors).
 */
object AnsiCompose {

    fun ansiPaletteHex(isLight: Boolean): IntArray = if (isLight) {
        intArrayOf(
            AndroidColor.parseColor("#24292F"), // black
            AndroidColor.parseColor("#CF222E"), // red
            AndroidColor.parseColor("#116329"), // green
            AndroidColor.parseColor("#4D2D00"), // yellow
            AndroidColor.parseColor("#0969DA"), // blue
            AndroidColor.parseColor("#8250DF"), // magenta
            AndroidColor.parseColor("#1B7C83"), // cyan
            AndroidColor.parseColor("#6E7781"), // white
            AndroidColor.parseColor("#57606A"), // bright black
            AndroidColor.parseColor("#A40E26"), // bright red
            AndroidColor.parseColor("#1A7F37"), // bright green
            AndroidColor.parseColor("#633C01"), // bright yellow
            AndroidColor.parseColor("#218BFF"), // bright blue
            AndroidColor.parseColor("#A475F9"), // bright magenta
            AndroidColor.parseColor("#3192AA"), // bright cyan
            AndroidColor.parseColor("#8C959F"), // bright white
        )
    } else {
        intArrayOf(
            AndroidColor.parseColor("#484F58"), // black
            AndroidColor.parseColor("#FF7B72"), // red
            AndroidColor.parseColor("#3FB950"), // green
            AndroidColor.parseColor("#D29922"), // yellow
            AndroidColor.parseColor("#58A6FF"), // blue
            AndroidColor.parseColor("#BC8CFF"), // magenta
            AndroidColor.parseColor("#39C5CF"), // cyan
            AndroidColor.parseColor("#B1BAC4"), // white
            AndroidColor.parseColor("#6E7681"), // bright black
            AndroidColor.parseColor("#FFA198"), // bright red
            AndroidColor.parseColor("#56D364"), // bright green
            AndroidColor.parseColor("#E3B341"), // bright yellow
            AndroidColor.parseColor("#79C0FF"), // bright blue
            AndroidColor.parseColor("#D2A8FF"), // bright magenta
            AndroidColor.parseColor("#56D4DD"), // bright cyan
            AndroidColor.parseColor("#F0F6FC"), // bright white
        )
    }

    fun buildTerminalColorScheme(palette: KwuoPalette): TerminalColors {
        val colors = TerminalColors()
        colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND] = palette.textPrimary.toArgb()
        colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND] = palette.background.toArgb()
        colors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] = palette.accent.toArgb()
        val ansi = ansiPaletteHex(palette.isLight)
        for (i in ansi.indices) {
            colors.mCurrentColors[i] = ansi[i]
        }
        return colors
    }

    fun toAnnotatedString(raw: String, palette: KwuoPalette): AnnotatedString {
        val parsed = AnsiParser.parse(raw)
        if (parsed.spans.isEmpty()) {
            return AnnotatedString(parsed.text)
        }
        val ansiInts = ansiPaletteHex(palette.isLight)
        return buildAnnotatedString {
            append(parsed.text)
            for (span in parsed.spans) {
                val s = span.style
                val baseColor = s.fgColorIndex?.let { idx ->
                    if (idx in ansiInts.indices) Color(ansiInts[idx]) else palette.textPrimary
                } ?: palette.textPrimary
                val finalColor = if (s.dim) baseColor.copy(alpha = 0.65f) else baseColor
                addStyle(
                    style = SpanStyle(
                        color = finalColor,
                        fontWeight = if (s.bold) FontWeight.Bold else null,
                        fontStyle = if (s.italic) FontStyle.Italic else null,
                        textDecoration = if (s.underline) TextDecoration.Underline else null,
                    ),
                    start = span.start.coerceIn(0, parsed.text.length),
                    end = span.end.coerceIn(0, parsed.text.length),
                )
            }
        }
    }
}
