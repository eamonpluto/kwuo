package dev.kwuo.session

import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PolishHelpersTest {

    @Test
    fun exitCodeExplainerReturnsNullForZeroOrNull() {
        assertNull(ExitCodeExplainer.explain(null))
        assertNull(ExitCodeExplainer.explain(0))
    }

    @Test
    fun exitCodeExplainerExplainsCommonCodes() {
        val sig9 = ExitCodeExplainer.explain(137, "node server.js")
        assertNotNull(sig9)
        assertTrue(sig9.title.contains("signal 9"))
        assertTrue(sig9.suggestion!!.contains("Wake lock"))

        val notFound = ExitCodeExplainer.explain(127, "foobar --help")
        assertNotNull(notFound)
        assertTrue(notFound.detail.contains("foobar"))

        val sshFail = ExitCodeExplainer.explain(255, "ssh user@host")
        assertNotNull(sshFail)
        assertTrue(sshFail.title.contains("SSH"))
    }

    @Test
    fun markdownExporterStripsAnsiAndFormatsBlocks() {
        val blocks = listOf(
            CommandBlock(
                id = "1",
                command = "echo hi",
                cwd = "/tmp",
                output = "\u001B[32mhi\u001B[0m",
                status = BlockStatus.SUCCEEDED,
                exitCode = 0,
                isPinned = true,
            )
        )
        val md = MarkdownExporter.exportSession("Shell 1", "/tmp", blocks)
        assertTrue(md.contains("# Shell 1"))
        assertTrue(md.contains("$ echo hi"))
        assertTrue(md.contains("hi"))
        assertTrue(!md.contains("\u001B[32m"))
        assertTrue(md.contains("pinned"))
    }

    @Test
    fun tabCompleterCompletesCommandsAndPaths() {
        val dir = createTempDirectory("kwuo-tab").toFile()
        try {
            dir.resolve("alpha.txt").writeText("a")
            dir.resolve("alpine.txt").writeText("b")
            dir.resolve("docs").mkdir()

            val cmdRes = TabCompleter.complete("gi", dir.absolutePath, listOf("git", "grep", "ls"))
            assertEquals("g", cmdRes.updatedInput.take(1))
            assertEquals(listOf("git"), cmdRes.candidates)
            assertEquals("git", cmdRes.updatedInput)

            val pathRes = TabCompleter.complete("cat al", dir.absolutePath)
            assertEquals("cat alp", pathRes.updatedInput)
            assertEquals(listOf("alpha.txt", "alpine.txt"), pathRes.candidates)

            val dirRes = TabCompleter.complete("cd do", dir.absolutePath)
            assertEquals("cd docs/", dirRes.updatedInput)
        } finally {
            dir.deleteRecursively()
        }
    }
}
