package dev.kwuo.session

/**
 * Lightweight SGR (ANSI color/style) parser that converts raw terminal output into
 * plain text plus styled [Span] ranges, while collapsing carriage-return (\r) overwrites
 * per line for smooth progress bar rendering in Chat cards.
 */
object AnsiParser {

    data class Style(
        val fgColorIndex: Int? = null, // 0..15 theme palette, 16..255 xterm-256
        val fgRgb: Int? = null,        // 0xRRGGBB for TrueColor (38;2;R;G;B)
        val bgColorIndex: Int? = null, // 0..15 theme palette, 16..255 xterm-256
        val bgRgb: Int? = null,        // 0xRRGGBB for TrueColor (48;2;R;G;B)
        val bold: Boolean = false,
        val dim: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val inverse: Boolean = false,
    ) {
        val isPlain: Boolean
            get() = fgColorIndex == null && fgRgb == null &&
                bgColorIndex == null && bgRgb == null &&
                !bold && !dim && !italic && !underline && !inverse
    }

    data class Span(
        val start: Int,
        val end: Int,
        val style: Style,
    )

    data class ParsedText(
        val text: String,
        val spans: List<Span>,
    )

    private val OSC_REGEX = Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)")
    private val ESC_CHARSET_REGEX = Regex("\u001B[()*+#%].")
    private val ESC_TWO_BYTE_REGEX = Regex("\u001B[@-Z\\\\-_78=>]")
    private val CSI_REGEX = Regex("\u001B\\[([0-?]*)([ -/]*)([@-~])")
    private val CUBE_LEVELS = intArrayOf(0, 95, 135, 175, 215, 255)

    /**
     * Converts xterm-256 color indices 16..255 to 0xRRGGBB.
     * Returns null for 0..15 so callers can map standard/bright colors using the active theme.
     */
    fun xterm256ToRgb(index: Int): Int? = when (index) {
        in 16..231 -> {
            val offset = index - 16
            val r = CUBE_LEVELS[offset / 36]
            val g = CUBE_LEVELS[(offset % 36) / 6]
            val b = CUBE_LEVELS[offset % 6]
            (r shl 16) or (g shl 8) or b
        }
        in 232..255 -> {
            val gray = 8 + (index - 232) * 10
            (gray shl 16) or (gray shl 8) or gray
        }
        else -> null
    }

    fun parse(raw: String): ParsedText {
        if (raw.isEmpty()) return ParsedText("", emptyList())

        // Strip non-CSI control sequences and normalize CRLF to LF first.
        val normalized = raw
            .replace(OSC_REGEX, "")
            .replace(ESC_CHARSET_REGEX, "")
            .replace(ESC_TWO_BYTE_REGEX, "")
            .replace("\r\n", "\n")

        // Process line-by-line so `\r` overwrites only the active line.
        val out = StringBuilder()
        val spans = mutableListOf<Span>()
        var currentStyle = Style()

        val lines = normalized.split('\n')
        for ((lineIdx, rawLine) in lines.withIndex()) {
            val activeLine = if (rawLine.contains('\r')) {
                // Keep the last non-empty overwrite segment.
                rawLine.split('\r').lastOrNull { it.isNotEmpty() } ?: ""
            } else {
                rawLine
            }

            var cursor = 0
            for (match in CSI_REGEX.findAll(activeLine)) {
                val before = activeLine.substring(cursor, match.range.first)
                if (before.isNotEmpty()) {
                    val start = out.length
                    out.append(before)
                    if (!currentStyle.isPlain) {
                        spans += Span(start, out.length, currentStyle)
                    }
                }
                val finalByte = match.groupValues[3]
                if (finalByte == "m") {
                    currentStyle = applySgr(currentStyle, match.groupValues[1])
                }
                // Non-SGR CSI sequences (cursor moves, erase, etc.) are intentionally omitted.
                cursor = match.range.last + 1
            }

            if (cursor < activeLine.length) {
                val tail = activeLine.substring(cursor)
                val start = out.length
                out.append(tail)
                if (!currentStyle.isPlain) {
                    spans += Span(start, out.length, currentStyle)
                }
            }

            if (lineIdx < lines.lastIndex) {
                out.append('\n')
            }
        }

        return ParsedText(out.toString(), spans)
    }

    private fun applySgr(base: Style, paramsStr: String): Style {
        if (paramsStr.isEmpty()) return Style()
        val codes = paramsStr.split(';').mapNotNull { it.toIntOrNull() }
        if (codes.isEmpty()) return Style()

        var style = base
        var i = 0
        while (i < codes.size) {
            when (val code = codes[i]) {
                0 -> style = Style()
                1 -> style = style.copy(bold = true)
                2 -> style = style.copy(dim = true)
                3 -> style = style.copy(italic = true)
                4 -> style = style.copy(underline = true)
                7 -> style = style.copy(inverse = true)
                22 -> style = style.copy(bold = false, dim = false)
                23 -> style = style.copy(italic = false)
                24 -> style = style.copy(underline = false)
                27 -> style = style.copy(inverse = false)
                39 -> style = style.copy(fgColorIndex = null, fgRgb = null)
                49 -> style = style.copy(bgColorIndex = null, bgRgb = null)
                in 30..37 -> style = style.copy(fgColorIndex = code - 30, fgRgb = null)
                in 90..97 -> style = style.copy(fgColorIndex = code - 90 + 8, fgRgb = null)
                in 40..47 -> style = style.copy(bgColorIndex = code - 40, bgRgb = null)
                in 100..107 -> style = style.copy(bgColorIndex = code - 100 + 8, bgRgb = null)
                38 -> {
                    val (updated, consumed) = parseExtendedColor(codes, i, isForeground = true, style = style)
                    style = updated
                    i += consumed
                }
                48 -> {
                    val (updated, consumed) = parseExtendedColor(codes, i, isForeground = false, style = style)
                    style = updated
                    i += consumed
                }
            }
            i++
        }
        return style
    }

    private fun parseExtendedColor(
        codes: List<Int>,
        startIndex: Int,
        isForeground: Boolean,
        style: Style,
    ): Pair<Style, Int> {
        if (startIndex + 1 >= codes.size) return style to 0
        return when (codes[startIndex + 1]) {
            5 -> {
                if (startIndex + 2 >= codes.size) return style to 1
                val idx = codes[startIndex + 2].coerceIn(0, 255)
                val next = if (isForeground) {
                    style.copy(fgColorIndex = idx, fgRgb = null)
                } else {
                    style.copy(bgColorIndex = idx, bgRgb = null)
                }
                next to 2
            }
            2 -> {
                if (startIndex + 4 >= codes.size) return style to (codes.size - startIndex - 1)
                val r = codes[startIndex + 2].coerceIn(0, 255)
                val g = codes[startIndex + 3].coerceIn(0, 255)
                val b = codes[startIndex + 4].coerceIn(0, 255)
                val rgb = (r shl 16) or (g shl 8) or b
                val next = if (isForeground) {
                    style.copy(fgColorIndex = null, fgRgb = rgb)
                } else {
                    style.copy(bgColorIndex = null, bgRgb = rgb)
                }
                next to 4
            }
            else -> style to 0
        }
    }
}
