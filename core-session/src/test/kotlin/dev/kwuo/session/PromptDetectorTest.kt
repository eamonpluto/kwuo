package dev.kwuo.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptDetectorTest {
    @Test
    fun detectsSshHostKeyFingerprintPrompt() {
        val output = """
            The authenticity of host 'example.com (1.2.3.4)' can't be established.
            ED25519 key fingerprint is SHA256:abcdef123456.
            Are you sure you want to continue connecting (yes/no/[fingerprint])?
        """.trimIndent()
        val prompt = PromptDetector.detect(output)
        assertNotNull(prompt)
        assertEquals(PromptDetector.Kind.YES_NO_WORD, prompt!!.kind)
        assertTrue(prompt.message.contains("Are you sure you want to continue connecting"))
    }

    @Test
    fun detectsShortYnPromptWithDefaultYes() {
        val prompt = PromptDetector.detect("Do you want to continue? [Y/n] ")
        assertNotNull(prompt)
        assertEquals(PromptDetector.Kind.Y_N, prompt!!.kind)
        assertEquals(true, prompt.defaultYes)
    }

    @Test
    fun detectsShortYnPromptWithDefaultNo() {
        val prompt = PromptDetector.detect("Overwrite file? [y/N]")
        assertNotNull(prompt)
        assertEquals(PromptDetector.Kind.Y_N, prompt!!.kind)
        assertEquals(false, prompt.defaultYes)
    }

    @Test
    fun detectsPasswordAndPassphrasePrompts() {
        val p1 = PromptDetector.detect("root@host's password: ")
        assertNotNull(p1)
        assertEquals(PromptDetector.Kind.SECRET, p1!!.kind)

        val p2 = PromptDetector.detect("Enter passphrase for key '/root/.ssh/id_ed25519':")
        assertNotNull(p2)
        assertEquals(PromptDetector.Kind.SECRET, p2!!.kind)
    }

    @Test
    fun detectsContinuePrompt() {
        val prompt = PromptDetector.detect("Press Enter to continue...")
        assertNotNull(prompt)
        assertEquals(PromptDetector.Kind.CONTINUE, prompt!!.kind)
    }

    @Test
    fun returnsNullForNormalShellOutput() {
        assertNull(PromptDetector.detect("root@sandbox:~#"))
        assertNull(PromptDetector.detect("Python 3.14.11\n"))
        assertNull(PromptDetector.detect(""))
    }

    @Test
    fun identifiesRemoteSshEchoOffCorrectly() {
        assertTrue(
            PromptDetector.isLikelyRemoteSshEchoOff(
                runningCommand = "ssh user@host",
                echoEnabled = false,
                detectedPrompt = null,
            )
        )
        assertFalse(
            PromptDetector.isLikelyRemoteSshEchoOff(
                runningCommand = "ssh user@host",
                echoEnabled = false,
                detectedPrompt = PromptDetector.DetectedPrompt(PromptDetector.Kind.SECRET, "password:"),
            )
        )
        assertFalse(
            PromptDetector.isLikelyRemoteSshEchoOff(
                runningCommand = "sudo apt update",
                echoEnabled = false,
                detectedPrompt = null,
            )
        )
    }
}
