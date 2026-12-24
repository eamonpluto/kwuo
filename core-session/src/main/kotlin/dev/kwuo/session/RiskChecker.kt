package dev.kwuo.session

enum class RiskLevel {
    SAFE,
    CAUTION,
    DANGER,
}

data class RiskAssessment(
    val warn: Boolean,
    val level: RiskLevel,
    val reasons: List<String> = emptyList(),
)

/**
 * Safety-net parser for potentially destructive shell commands (SPEC §6.7).
 * Ignores comments and quoted literals so strings like `echo 'rm -rf /'`
 * do not trigger false warnings. Not a security sandbox.
 */
object RiskChecker {

    fun check(command: String): RiskAssessment {
        val unquoted = stripCommentsAndQuotes(command)
        if (unquoted.isBlank()) {
            return RiskAssessment(warn = false, level = RiskLevel.SAFE)
        }

        val reasons = mutableListOf<String>()
        val segments = splitCommandSegments(unquoted)

        // Check piping downloads into a shell across segments
        if (segments.size >= 2) {
            for (i in 0 until segments.size - 1) {
                val left = segments[i].trim()
                val right = segments[i + 1].trim()
                val leftTokens = tokenize(left)
                val rightTokens = tokenize(right)
                val downloads = leftTokens.any { it in setOf("curl", "wget") }
                val shells = rightTokens.any { it in setOf("sh", "bash", "zsh", "dash", "ash", "ksh") }
                if (downloads && shells) {
                    reasons += "Pipes downloaded content directly into a shell."
                }
            }
        }

        // Check overwrite redirects (single '>' not part of '>>', '>&', '2>&1', etc.)
        if (hasOverwriteRedirect(unquoted)) {
            reasons += "Overwrites an existing file with output redirection (>)."
        }

        for (seg in segments) {
            val tokens = unwrapPrefixes(tokenize(seg))
            if (tokens.isEmpty()) continue
            val cmd = tokens[0].substringAfterLast('/')
            val args = tokens.drop(1)

            when (cmd) {
                "rm" -> {
                    val recursive = args.any { isShortFlag(it, 'r', 'R') || it == "--recursive" }
                    if (recursive) {
                        reasons += "Recursively deletes files or folders (rm -r)."
                    }
                }
                "find" -> {
                    if (args.contains("-delete")) {
                        reasons += "Deletes matching files directly (find -delete)."
                    }
                }
                "dd" -> {
                    reasons += "Low-level disk/file write (dd) can overwrite data irreversibly."
                }
                "git" -> {
                    val sub = args.firstOrNull()
                    val subArgs = args.drop(1)
                    when (sub) {
                        "reset" -> if (subArgs.contains("--hard")) {
                            reasons += "Discards uncommitted git changes (git reset --hard)."
                        }
                        "push" -> if (subArgs.any { it == "--force" || it == "-f" || it.startsWith("--force-with-lease") }) {
                            reasons += "Force-pushes git history, potentially overwriting remote commits."
                        }
                        "clean" -> if (subArgs.any { isShortFlag(it, 'f') || it == "--force" }) {
                            reasons += "Deletes untracked files in git (git clean -f)."
                        }
                    }
                }
                "chmod", "chown" -> {
                    val recursive = args.any { isShortFlag(it, 'R') || it == "--recursive" }
                    if (recursive) {
                        reasons += "Recursively changes permissions or ownership ($cmd -R)."
                    }
                }
                "xargs" -> {
                    // Check the command executed by xargs
                    val xargsInner = args.dropWhile { it.startsWith("-") }
                    if (xargsInner.isNotEmpty()) {
                        val inner = check(xargsInner.joinToString(" "))
                        if (inner.warn) {
                            reasons += inner.reasons
                        }
                    }
                }
            }

            if (cmd.startsWith("mkfs")) {
                reasons += "Formats a filesystem ($cmd), erasing existing data."
            }
        }

        val unique = reasons.distinct()
        return if (unique.isEmpty()) {
            RiskAssessment(warn = false, level = RiskLevel.SAFE)
        } else {
            RiskAssessment(warn = true, level = RiskLevel.DANGER, reasons = unique)
        }
    }

    private fun stripCommentsAndQuotes(input: String): String {
        val out = StringBuilder(input.length)
        var i = 0
        var inSingle = false
        var inDouble = false
        var atTokenStart = true

        while (i < input.length) {
            val c = input[i]
            when {
                inSingle -> {
                    if (c == '\'') inSingle = false
                }
                inDouble -> {
                    if (c == '\\' && i + 1 < input.length) {
                        i++
                    } else if (c == '"') {
                        inDouble = false
                    }
                }
                c == '\\' && i + 1 < input.length -> {
                    out.append(' ')
                    i++
                    atTokenStart = false
                }
                c == '\'' -> {
                    inSingle = true
                    out.append("''")
                    atTokenStart = false
                }
                c == '"' -> {
                    inDouble = true
                    out.append("\"\"")
                    atTokenStart = false
                }
                c == '#' && atTokenStart -> {
                    while (i < input.length && input[i] != '\n') i++
                    continue
                }
                else -> {
                    out.append(c)
                    atTokenStart = c.isWhitespace() || c in charArrayOf(';', '|', '&', '(', ')')
                }
            }
            i++
        }
        return out.toString()
    }

    private fun splitCommandSegments(s: String): List<String> {
        val result = mutableListOf<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == ';' || c == '\n' || c == '|') {
                result += cur.toString()
                cur.setLength(0)
                if (c == '|' && i + 1 < s.length && s[i + 1] == '|') i++
            } else if (c == '&' && i + 1 < s.length && s[i + 1] == '&') {
                result += cur.toString()
                cur.setLength(0)
                i++
            } else {
                cur.append(c)
            }
            i++
        }
        if (cur.isNotEmpty()) result += cur.toString()
        return result
    }

    private fun hasOverwriteRedirect(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            if (s[i] == '>') {
                val next = s.getOrNull(i + 1)
                if (next == '>') {
                    i += 2
                    continue
                }
                if (next == '&') {
                    i += 2
                    continue
                }
                return true
            }
            i++
        }
        return false
    }

    private fun tokenize(segment: String): List<String> =
        segment.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun unwrapPrefixes(tokens: List<String>): List<String> {
        var idx = 0
        while (idx < tokens.size) {
            val t = tokens[idx]
            if (t in setOf("sudo", "env", "command", "nohup", "time")) {
                idx++
                while (idx < tokens.size && (tokens[idx].startsWith("-") || (t == "env" && tokens[idx].contains("=")))) {
                    idx++
                }
            } else if (t.contains("=") && t.substringBefore("=").matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) {
                idx++
            } else {
                break
            }
        }
        return tokens.drop(idx)
    }

    private fun isShortFlag(token: String, vararg flags: Char): Boolean {
        if (!token.startsWith("-") || token.startsWith("--") || token.length < 2) return false
        val body = token.substring(1)
        return body.all { it.isLetter() } && flags.any { it in body }
    }
}
