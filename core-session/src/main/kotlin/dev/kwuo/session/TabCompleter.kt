package dev.kwuo.session

import java.io.File

/**
 * Pure-JVM shell composer tab completion for command names and local filesystem paths.
 */
object TabCompleter {

    data class CompletionResult(
        val updatedInput: String,
        val candidates: List<String>,
    )

    fun complete(
        input: String,
        cwd: String,
        extraCommands: Collection<String> = emptyList(),
        maxCandidates: Int = 12,
    ): CompletionResult {
        if (input.isEmpty()) return CompletionResult(input, emptyList())

        val lastSpace = input.lastIndexOf(' ')
        val prefixBeforeToken = if (lastSpace >= 0) input.substring(0, lastSpace + 1) else ""
        val token = if (lastSpace >= 0) input.substring(lastSpace + 1) else input
        val isFirstToken = lastSpace < 0

        val candidates = if (token.contains('/') || token.startsWith('.') || token.startsWith('~') || !isFirstToken) {
            completePath(token, cwd, maxCandidates)
        } else {
            val cmdMatches = extraCommands
                .filter { it.startsWith(token) }
                .distinct()
                .sorted()
            val pathMatches = completePath(token, cwd, maxCandidates)
            (cmdMatches + pathMatches).distinct().take(maxCandidates)
        }

        if (candidates.isEmpty()) return CompletionResult(input, emptyList())

        val common = if (candidates.size == 1) {
            candidates.first()
        } else {
            longestCommonPrefix(candidates)
        }
        val finalToken = if (common.length >= token.length) common else token
        return CompletionResult(prefixBeforeToken + finalToken, candidates)
    }

    private fun completePath(token: String, cwd: String, maxCandidates: Int): List<String> {
        val home = System.getProperty("user.home").orEmpty()
        val expandedPrefix = when {
            token == "~" -> "$home/"
            token.startsWith("~/") -> "$home/${token.removePrefix("~/")}"
            else -> token
        }

        val slashIdx = expandedPrefix.lastIndexOf('/')
        val dirPart = if (slashIdx >= 0) expandedPrefix.substring(0, slashIdx + 1) else ""
        val namePrefix = if (slashIdx >= 0) expandedPrefix.substring(slashIdx + 1) else expandedPrefix

        val targetDir = when {
            dirPart.isEmpty() -> File(cwd)
            dirPart.startsWith('/') -> File(dirPart)
            else -> File(cwd, dirPart)
        }
        if (!targetDir.exists() || !targetDir.isDirectory) return emptyList()

        val displayDir = when {
            token.startsWith("~/") -> {
                val rel = token.substring(0, token.lastIndexOf('/') + 1)
                rel
            }
            token == "~" -> "~/"
            else -> dirPart
        }

        val children = targetDir.listFiles() ?: return emptyList()
        return children
            .filter { file ->
                val name = file.name
                name.startsWith(namePrefix) && (namePrefix.startsWith('.') || !name.startsWith('.'))
            }
            .sortedBy { it.name.lowercase() }
            .take(maxCandidates)
            .map { file ->
                val suffix = if (file.isDirectory) "/" else ""
                "$displayDir${file.name}$suffix"
            }
    }

    private fun longestCommonPrefix(values: List<String>): String {
        val first = values.first()
        var end = first.length
        for (i in 1 until values.size) {
            val other = values[i]
            end = minOf(end, other.length)
            var j = 0
            while (j < end && first[j] == other[j]) j++
            end = j
            if (end == 0) break
        }
        return first.substring(0, end)
    }
}
