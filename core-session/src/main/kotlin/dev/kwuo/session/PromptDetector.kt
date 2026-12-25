package dev.kwuo.session

/**
 * Detects interactive terminal prompts in the trailing lines of command output
 * so Kwuo can surface an unmistakable, high-contrast prompt card instead of
 * burying prompts inside plain stdout.
 */
object PromptDetector {

    enum class Kind {
        /** Explicit yes/no prompt (e.g. SSH host-key verification). Sends "yes" / "no". */
        YES_NO_WORD,
        /** Short y/N prompt (e.g. apt, dpkg, pip, npm). Sends "y" / "n" / Enter. */
        Y_N,
        /** Password, passphrase, OTP, or verification code prompt. Enables secret input. */
        SECRET,
        /** Press Enter / Continue prompt. Sends empty newline. */
        CONTINUE,
    }

    data class DetectedPrompt(
        val kind: Kind,
        val message: String,
        val defaultYes: Boolean? = null,
    )

    private val SSH_YES_NO_REGEX = Regex(
        """\(yes/no(?:/\[fingerprint])?\)\??\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val BRACKET_YES_NO_REGEX = Regex(
        """\[yes/no\]\??\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val TYPE_YES_REGEX = Regex(
        """type ['"]?yes['"]?""",
        RegexOption.IGNORE_CASE,
    )
    private val SHORT_YN_REGEX = Regex(
        """[\[(]([yY])/([nN])[\])]\s*[:?]?\s*$""",
    )
    private val SECRET_REGEX = Regex(
        """(password|passphrase|verification code|otp|enter pin|passcode)[^:\n]*:\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val CONTINUE_REGEX = Regex(
        """(press (enter|return|any key)[^\n]*|do you want to continue\?\s*$|continue\?\s*$)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Inspects the trailing chunk of cleaned output and returns a [DetectedPrompt]
     * if the program appears to be waiting on user input, or null otherwise.
     */
    fun detect(rawOutput: String): DetectedPrompt? {
        if (rawOutput.isBlank()) return null
        val cleaned = AnsiCleaner.clean(rawOutput).trimEnd()
        if (cleaned.isEmpty()) return null

        val lines = cleaned.lines()
        val lastLine = lines.last().trim()
        if (lastLine.isEmpty()) return null

        // Check up to the last 2 non-empty lines so SSH host-key questions stay readable.
        val tailContext = lines.takeLast(2).map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")

        if (SECRET_REGEX.containsMatchIn(lastLine)) {
            return DetectedPrompt(
                kind = Kind.SECRET,
                message = lastLine,
            )
        }

        if (SSH_YES_NO_REGEX.containsMatchIn(lastLine) ||
            BRACKET_YES_NO_REGEX.containsMatchIn(lastLine) ||
            TYPE_YES_REGEX.containsMatchIn(lastLine)
        ) {
            return DetectedPrompt(
                kind = Kind.YES_NO_WORD,
                message = tailContext,
            )
        }

        val ynMatch = SHORT_YN_REGEX.find(lastLine)
        if (ynMatch != null) {
            val yChar = ynMatch.groupValues[1]
            val nChar = ynMatch.groupValues[2]
            val defaultYes = when {
                yChar == "Y" && nChar == "n" -> true
                yChar == "y" && nChar == "N" -> false
                else -> null
            }
            return DetectedPrompt(
                kind = Kind.Y_N,
                message = lastLine,
                defaultYes = defaultYes,
            )
        }

        if (CONTINUE_REGEX.containsMatchIn(lastLine)) {
            return DetectedPrompt(
                kind = Kind.CONTINUE,
                message = lastLine,
            )
        }

        return null
    }

    /**
     * Returns true when a local echo-off state is likely caused by SSH delegating
     * echo to the remote host rather than a local password prompt.
     */
    fun isLikelyRemoteSshEchoOff(
        runningCommand: String?,
        echoEnabled: Boolean,
        detectedPrompt: DetectedPrompt?,
    ): Boolean {
        if (echoEnabled) return false
        if (detectedPrompt?.kind == Kind.SECRET) return false
        val cmd = runningCommand?.trim().orEmpty()
        return cmd == "ssh" || cmd.startsWith("ssh ")
    }
}
