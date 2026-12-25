package dev.kwuo.session

/**
 * Strips terminal control sequences (CSI, OSC, DEC save/restore cursor, etc.)
 * and resolves carriage-return (\r) overwrites so chat output cards stay readable.
 * Full-screen TerminalView receives the raw PTY stream and does not use this.
 */
object AnsiCleaner {
    // OSC: ESC ] ... (BEL | ST)
    private val OSC_REGEX = Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)")
    // CSI: ESC [ params intermediate final
    private val CSI_REGEX = Regex("\u001B\\[[0-?]*[ -/]*[@-~]")
    // Two-byte escapes including DEC save/restore cursor (ESC 7 / ESC 8) and charset designators
    private val ESC_CHARSET_REGEX = Regex("\u001B[()*+#%].")
    private val ESC_TWO_BYTE_REGEX = Regex("\u001B[@-Z\\\\-_78=>]")

    fun clean(raw: String): String {
        if (raw.isEmpty()) return raw
        val withoutEscapes = raw
            .replace(OSC_REGEX, "")
            .replace(CSI_REGEX, "")
            .replace(ESC_CHARSET_REGEX, "")
            .replace(ESC_TWO_BYTE_REGEX, "")
            .replace("\r\n", "\n")

        // Collapse carriage-return overwrites within each line (e.g. apt progress bars).
        // Use split('\n') because Kotlin's lineSequence() splits on '\r' as well.
        return withoutEscapes.split('\n').joinToString("\n") { line ->
            val crIndex = line.lastIndexOf('\r')
            if (crIndex >= 0) {
                // Keep the last non-empty segment, or empty if trailing CR only
                val segments = line.split('\r')
                segments.lastOrNull { it.isNotEmpty() } ?: ""
            } else {
                line
            }
        }
    }
}
