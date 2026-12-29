package dev.kwuo.app

import android.graphics.Color as AndroidColor
import android.util.LruCache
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
 * Shared ANSI theme mapping used by both Chat cards (AnsiParser -> AnnotatedString)
 * and Full-Screen TerminalView (TerminalColors).
 *
 * Includes a bounded [LruCache] cleared from `onTrimMemory` under memory pressure.
 */
object AnsiCompose {

    private const val MAX_CACHE_ENTRIES = 128

    private val annotatedCache = LruCache<String, AnnotatedString>(MAX_CACHE_ENTRIES)

    fun clearCache() {
        annotatedCache.evictAll()
    }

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

    private fun resolveColor(
        rgb: Int?,
        index: Int?,
        ansiInts: IntArray,
    ): Color? = when {
        rgb != null -> Color(0xFF000000L or (rgb.toLong() and 0xFFFFFFL))
        index != null && index in ansiInts.indices -> Color(ansiInts[index])
        index != null -> AnsiParser.xterm256ToRgb(index)?.let {
            Color(0xFF000000L or (it.toLong() and 0xFFFFFFL))
        }
        else -> null
    }

    fun toAnnotatedString(raw: String, palette: KwuoPalette): AnnotatedString {
        if (raw.isEmpty()) return AnnotatedString("")
        val cacheable = raw.length <= 16_384
        val cacheKey = if (cacheable) "${palette.id.name}:${raw.hashCode()}:${raw.length}:$raw" else null
        if (cacheKey != null) {
            annotatedCache.get(cacheKey)?.let { return it }
        }

        val parsed = AnsiParser.parse(raw)
        val result = if (parsed.spans.isEmpty()) {
            AnnotatedString(parsed.text)
        } else {
            val ansiInts = ansiPaletteHex(palette.isLight)
            buildAnnotatedString {
                append(parsed.text)
                for (span in parsed.spans) {
                    val s = span.style
                    val rawFg = resolveColor(s.fgRgb, s.fgColorIndex, ansiInts)
                    val rawBg = resolveColor(s.bgRgb, s.bgColorIndex, ansiInts)

                    val (baseFg, resolvedBg) = if (s.inverse) {
                        (rawBg ?: palette.surface) to (rawFg ?: palette.textPrimary)
                    } else {
                        (rawFg ?: palette.textPrimary) to rawBg
                    }
                    val resolvedFg = if (resolvedBg != null) {
                        ensureLegibleOnBackground(baseFg, resolvedBg)
                    } else {
                        baseFg
                    }
                    val finalFg = if (s.dim) resolvedFg.copy(alpha = 0.65f) else resolvedFg
                    addStyle(
                        style = SpanStyle(
                            color = finalFg,
                            background = resolvedBg ?: Color.Unspecified,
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

        if (cacheKey != null) {
            annotatedCache.put(cacheKey, result)
        }
        return result
    }

    private fun ensureLegibleOnBackground(fg: Color, bg: Color): Color {
        if (contrastRatio(fg, bg) >= 3.5f) return fg
        val onDark = Color.White
        val onLight = Color(0xFF111827)
        return if (contrastRatio(onDark, bg) >= contrastRatio(onLight, bg)) onDark else onLight
    }

    private fun contrastRatio(a: Color, b: Color): Float {
        val l1 = relativeLuminance(a)
        val l2 = relativeLuminance(b)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    private fun relativeLuminance(c: Color): Float =
        0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue
}
