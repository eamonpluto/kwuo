package dev.kwuo.session

/**
 * Plain-English explanations and actionable suggestions for common shell exit codes.
 */
object ExitCodeExplainer {

    data class Explanation(
        val code: Int,
        val title: String,
        val detail: String,
        val suggestion: String? = null,
    )

    fun explain(exitCode: Int?, command: String = ""): Explanation? {
        if (exitCode == null || exitCode == 0) return null
        val cmdName = command.trim().split(Regex("\\s+")).firstOrNull()?.lowercase().orEmpty()
        return when (exitCode) {
            1 -> Explanation(
                code = 1,
                title = "General error",
                detail = "The command exited with a generic failure status.",
                suggestion = "Review the output above for the specific error message.",
            )
            2 -> Explanation(
                code = 2,
                title = "Misuse of command or syntax error",
                detail = "An invalid option, missing argument, or shell syntax issue was encountered.",
                suggestion = if (cmdName.isNotEmpty()) "Try `$cmdName --help` to check supported flags." else "Check command syntax and quoting.",
            )
            126 -> Explanation(
                code = 126,
                title = "Permission denied / not executable",
                detail = "The file was found, but cannot be executed.",
                suggestion = "Check execute permissions with `ls -l` or run `chmod +x <file>`.",
            )
            127 -> Explanation(
                code = 127,
                title = "Command not found",
                detail = "The shell could not locate `${cmdName.ifEmpty { "this command" }}` in PATH.",
                suggestion = "Check spelling or install it with `pkg search` / `apt search`.",
            )
            130 -> Explanation(
                code = 130,
                title = "Interrupted (Ctrl-C / SIGINT)",
                detail = "The command was stopped by an interrupt signal.",
            )
            137 -> Explanation(
                code = 137,
                title = "Killed (signal 9 / SIGKILL)",
                detail = "The process was forcefully terminated, often by Android's Phantom Process Killer or low memory.",
                suggestion = "Enable Wake lock in Settings. On Android 14+, turn on 'Disable child process restrictions' in Developer Options.",
            )
            139 -> Explanation(
                code = 139,
                title = "Segmentation fault (SIGSEGV)",
                detail = "The program crashed while accessing invalid memory.",
                suggestion = "Verify architecture compatibility (aarch64) or check library versions.",
            )
            143 -> Explanation(
                code = 143,
                title = "Terminated (SIGTERM)",
                detail = "The command was asked to shut down cleanly.",
            )
            255 -> if (cmdName == "ssh" || cmdName == "scp" || cmdName == "sftp") {
                Explanation(
                    code = 255,
                    title = "SSH connection failed",
                    detail = "SSH could not establish or maintain the remote session.",
                    suggestion = "Check hostname, port, network connectivity, host key prompt, and credentials (try `ssh -v ...`).",
                )
            } else {
                Explanation(
                    code = 255,
                    title = "Exit status out of range or fatal error",
                    detail = "The command returned exit code 255.",
                    suggestion = "Check the output above for connection, auth, or fatal runtime errors.",
                )
            }
            in 129..191 -> {
                val sig = exitCode - 128
                Explanation(
                    code = exitCode,
                    title = "Terminated by signal $sig",
                    detail = "The process ended because it received POSIX signal $sig.",
                )
            }
            else -> Explanation(
                code = exitCode,
                title = "Exited with code $exitCode",
                detail = "Non-zero exit status returned by the command.",
            )
        }
    }
}
