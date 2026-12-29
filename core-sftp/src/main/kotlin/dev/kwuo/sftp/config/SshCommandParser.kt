package dev.kwuo.sftp.config

import dev.kwuo.sftp.model.AuthType
import dev.kwuo.sftp.model.ConnectionProfile

/**
 * Extracts SSH target details from an active command string (e.g. from SessionRuntime.runningCommand)
 * without executing anything.
 *
 * Supports:
 * - `ssh user@host`
 * - `ssh -p 2222 -i ~/.ssh/id_ed25519 user@host`
 * - `ssh -l user host`
 * - `ssh -J bastion host`
 * - `ssh host` (username left blank to be filled from ~/.ssh/config or prompt)
 */
object SshCommandParser {

    // Flags that take a separate value token (OpenSSH ssh(1))
    private val VALUE_FLAGS = setOf(
        "-b", "-c", "-D", "-E", "-e", "-F", "-I", "-i", "-J", "-L",
        "-l", "-m", "-O", "-o", "-P", "-p", "-Q", "-R", "-S", "-W", "-w",
    )

    fun isSshCommand(command: String?): Boolean = parse(command) != null

    fun parse(command: String?): ConnectionProfile? {
        if (command.isNullOrBlank()) return null
        val tokens = tokenize(command.trim())
        if (tokens.isEmpty()) return null

        // Allow leading env vars like `TERM=xterm ssh user@host` or full path `/usr/bin/ssh`
        var startIdx = 0
        while (startIdx < tokens.size && isEnvAssignment(tokens[startIdx])) {
            startIdx++
        }
        if (startIdx >= tokens.size) return null
        val exe = tokens[startIdx].substringAfterLast('/')
        if (exe != "ssh" && exe != "sftp") return null

        var port = 22
        var userFlag: String? = null
        var keyPath: String? = null
        var jumpHost: String? = null
        var destination: String? = null

        var i = startIdx + 1
        while (i < tokens.size) {
            val tok = tokens[i]
            if (tok == "--") {
                if (i + 1 < tokens.size) destination = tokens[i + 1]
                break
            }
            if (tok.startsWith("-") && tok.length >= 2) {
                val flag = tok.substring(0, 2)
                if (flag in VALUE_FLAGS) {
                    val value = if (tok.length > 2) {
                        tok.substring(2)
                    } else {
                        i++
                        tokens.getOrNull(i)
                    }
                    when (flag) {
                        "-p", "-P" -> value?.toIntOrNull()?.takeIf { it in 1..65535 }?.let { port = it }
                        "-l" -> userFlag = value?.takeIf { it.isNotBlank() }
                        "-i" -> keyPath = value?.takeIf { it.isNotBlank() }
                        "-J" -> jumpHost = value?.takeIf { it.isNotBlank() }
                    }
                }
                i++
                continue
            }
            destination = tok
            break
        }

        val dest = destination?.takeIf { it.isNotBlank() } ?: return null
        val (user, host) = if ('@' in dest) {
            val at = dest.lastIndexOf('@')
            dest.substring(0, at) to dest.substring(at + 1)
        } else {
            (userFlag ?: "") to dest
        }
        val cleanHost = host.trim('[', ']')
        if (cleanHost.isBlank()) return null

        return ConnectionProfile(
            id = "ssh:${user.ifBlank { "default" }}@$cleanHost:$port",
            label = if (user.isNotBlank()) "$user@$cleanHost" else cleanHost,
            host = cleanHost,
            port = port,
            username = user,
            authType = if (keyPath != null) AuthType.KEY else AuthType.AGENT_OR_AUTO,
            keyPath = keyPath,
            jumpHost = jumpHost,
        )
    }

    private fun isEnvAssignment(token: String): Boolean {
        val eq = token.indexOf('=')
        if (eq <= 0) return false
        return token.substring(0, eq).all { it.isLetterOrDigit() || it == '_' }
    }

    internal fun tokenize(input: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaped = false

        for (ch in input) {
            if (escaped) {
                cur.append(ch)
                escaped = false
                continue
            }
            when {
                ch == '\\' && !inSingle -> escaped = true
                ch == '\'' && !inDouble -> inSingle = !inSingle
                ch == '"' && !inSingle -> inDouble = !inDouble
                ch.isWhitespace() && !inSingle && !inDouble -> {
                    if (cur.isNotEmpty()) {
                        out.add(cur.toString())
                        cur.clear()
                    }
                }
                else -> cur.append(ch)
            }
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }
}
