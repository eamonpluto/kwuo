package dev.kwuo.session

/**
 * Lightweight SGR (ANSI color/style) parser that converts raw terminal output into
 * plain text plus styled [Span] ranges, while collapsing carriage-return (\r) overwrites
 * per line for smooth progress bar rendering in Chat cards.
 */
object AnsiParser {

    data class Style(
        val fgColorIndex: Int? = null, // 0..15 standard/bright ANSI color
        val bold: Boolean = false,
        val dim: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
    ) {
        val isPlain: Boolean
            get() = fgColorIndex == null && !bold && !dim && !italic && !underline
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
                22 -> style = style.copy(bold = false, dim = false)
                23 -> style = style.copy(italic = false)
                24 -> style = style.copy(underline = false)
                39 -> style = style.copy(fgColorIndex = null)
                in 30..37 -> style = style.copy(fgColorIndex = code - 30)
                in 90..97 -> style = style.copy(fgColorIndex = code - 90 + 8)
                38 -> {
                    // Skip extended color arguments (38;5;N or 38;2;R;G;B) gracefully
                    if (i + 1 < codes.size && codes[i + 1] == 5) i += 2
                    else if (i + 1 < codes.size && codes[i + 1] == 2) i += 4
                }
            }
            i++
        }
        return style
    }
}
