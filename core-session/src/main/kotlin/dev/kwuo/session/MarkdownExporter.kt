package dev.kwuo.session

/**
 * Exports a Kwuo session thread as clean, ANSI-stripped Markdown.
 */
object MarkdownExporter {

    fun exportSession(
        title: String,
        cwd: String,
        blocks: List<CommandBlock>,
    ): String = buildString {
        appendLine("# $title")
        appendLine()
        if (cwd.isNotBlank()) {
            appendLine("- **Working directory:** `$cwd`")
        }
        appendLine("- **Commands:** ${blocks.size}")
        appendLine()
        var lastCwd = ""
        for (block in blocks) {
            if (block.cwd.isNotBlank() && block.cwd != lastCwd) {
                appendLine("> _cwd: `${block.cwd}`_")
                appendLine()
                lastCwd = block.cwd
            }
            val statusLabel = when (block.status) {
                BlockStatus.SUCCEEDED -> if (block.exitCode != null) "exit ${block.exitCode}" else "done"
                BlockStatus.FAILED -> "exit ${block.exitCode ?: "?"}"
                BlockStatus.STOPPED -> "stopped"
                BlockStatus.RUNNING -> "running"
                BlockStatus.LIVE -> "live"
            }
            val pinTag = if (block.isPinned) " · pinned" else ""
            appendLine("```sh")
            appendLine("$ ${block.command}")
            appendLine("```")
            appendLine()
            appendLine("_Status: ${statusLabel}${pinTag}_")
            val plain = AnsiParser.parse(block.output).text.trimEnd()
            if (plain.isNotEmpty()) {
                val fence = if (plain.contains("```")) "````" else "```"
                appendLine()
                appendLine(fence)
                appendLine(plain)
                appendLine(fence)
            }
            appendLine()
            appendLine("---")
            appendLine()
        }
    }.trimEnd() + "\n"
}
