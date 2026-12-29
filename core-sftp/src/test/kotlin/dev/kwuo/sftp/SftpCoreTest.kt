package dev.kwuo.sftp

import dev.kwuo.sftp.client.LocalSftpClient
import dev.kwuo.sftp.config.HostKeyCheckResult
import dev.kwuo.sftp.config.KnownHostsStore
import dev.kwuo.sftp.config.SshCommandParser
import dev.kwuo.sftp.config.SshConfigParser
import dev.kwuo.sftp.model.ConflictPolicy
import dev.kwuo.sftp.model.TransferState
import dev.kwuo.sftp.transfer.TransferQueue
import dev.kwuo.sftp.util.HumanSize
import dev.kwuo.sftp.util.PathUtils
import dev.kwuo.sftp.util.PosixMode
import dev.kwuo.sftp.util.ShellQuote
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SftpCoreTest {

    @Test
    fun parsesActiveSshCommands() {
        val simple = SshCommandParser.parse("ssh wPfKi9@ssh.app.daytona.io")
        assertNotNull(simple)
        assertEquals("wPfKi9", simple.username)
        assertEquals("ssh.app.daytona.io", simple.host)
        assertEquals(22, simple.port)

        val full = SshCommandParser.parse("TERM=xterm-256color /usr/bin/ssh -p 2222 -i ~/.ssh/id_ed25519 -J bastion -o StrictHostKeyChecking=yes alice@prod.example.com")
        assertNotNull(full)
        assertEquals("alice", full.username)
        assertEquals("prod.example.com", full.host)
        assertEquals(2222, full.port)
        assertEquals("~/.ssh/id_ed25519", full.keyPath)
        assertEquals("bastion", full.jumpHost)

        val lFlag = SshCommandParser.parse("ssh -l deploy -p2200 10.0.0.5")
        assertNotNull(lFlag)
        assertEquals("deploy", lFlag.username)
        assertEquals("10.0.0.5", lFlag.host)
        assertEquals(2200, lFlag.port)

        assertNull(SshCommandParser.parse("ls -la"))
        assertNull(SshCommandParser.parse("ssh"))
    }

    @Test
    fun parsesSshConfigSkippingWildcards() {
        val cfg = """
            Host *
              ServerAliveInterval 60

            Host prod api-prod
              HostName 203.0.113.10
              User deploy
              Port 2202
              IdentityFile ~/.ssh/prod_ed25519
              ProxyJump bastion
        """.trimIndent()
        val profiles = SshConfigParser.parse(cfg, homeDir = "/data/home")
        assertEquals(2, profiles.size)
        assertEquals("prod", profiles[0].label)
        assertEquals("203.0.113.10", profiles[0].host)
        assertEquals("deploy", profiles[0].username)
        assertEquals(2202, profiles[0].port)
        assertEquals("/data/home/.ssh/prod_ed25519", profiles[0].keyPath)
        assertEquals("bastion", profiles[0].jumpHost)
    }

    @Test
    fun shellQuotesHostilePaths() {
        assertEquals("'simple.txt'", ShellQuote.quote("simple.txt"))
        assertEquals("'my file with spaces.log'", ShellQuote.quote("my file with spaces.log"))
        assertEquals("'it'\\''s \$HOME; rm -rf /'", ShellQuote.quote("it's \$HOME; rm -rf /"))
        assertEquals("''", ShellQuote.quote(""))
    }

    @Test
    fun pathUtilsAndPosixModeWork() {
        assertEquals("/var/www/nginx.conf", PathUtils.join("/var/www/", "nginx.conf"))
        assertEquals("/var/www", PathUtils.parent("/var/www/nginx.conf"))
        assertEquals("nginx.conf", PathUtils.name("/var/www/nginx.conf"))
        assertEquals("report (1).pdf", PathUtils.uniqueSiblingName("report.pdf", setOf("report.pdf")))
        assertEquals("-rw-r--r--", PosixMode.format(0b110_100_100))
        assertEquals("drwxr-xr-x", PosixMode.format(0b111_101_101, isDir = true))
        assertEquals("644", PosixMode.toOctalString(0b110_100_100))
        assertEquals(0b111_101_101, PosixMode.parseOctal("755"))
        assertNull(PosixMode.parseOctal("999"))
        assertEquals("1.5 KB", HumanSize.format(1536))
    }

    @Test
    fun knownHostsDetectsUnknownTrustedAndMismatch() {
        val temp = Files.createTempFile("known_hosts", ".txt").toFile()
        try {
            temp.writeText("")
            val store = KnownHostsStore(temp)
            val key1 = "fake-ed25519-key-one".toByteArray()
            val key2 = "fake-ed25519-key-two".toByteArray()

            assertIs<HostKeyCheckResult.Unknown>(store.check("example.com", 22, "ssh-ed25519", key1))
            store.trust("example.com", 22, "ssh-ed25519", key1)
            assertIs<HostKeyCheckResult.Trusted>(store.check("example.com", 22, "ssh-ed25519", key1))
            assertIs<HostKeyCheckResult.Mismatch>(store.check("example.com", 22, "ssh-ed25519", key2))
        } finally {
            temp.delete()
        }
    }

    @Test
    fun localClientAndTransferQueueStreamServerToServer() = runBlocking {
        val srcDir = Files.createTempDirectory("sftp_src").toFile()
        val dstDir = Files.createTempDirectory("sftp_dst").toFile()
        try {
            val srcClient = LocalSftpClient(srcDir, label = "src")
            val dstClient = LocalSftpClient(dstDir, label = "dst")

            val payload = "hello kwuo sftp streaming!".repeat(2000)
            srcClient.writeTextFile(File(srcDir, "hello.txt").absolutePath, payload)

            val queue = TransferQueue(maxConcurrent = 2)
            val task = queue.enqueueClientToClient(
                sourceClient = srcClient,
                destClient = dstClient,
                fileName = "hello.txt",
                sourcePath = File(srcDir, "hello.txt").absolutePath,
                destPath = File(dstDir, "hello.txt").absolutePath,
                totalBytes = payload.toByteArray().size.toLong(),
                conflictPolicy = ConflictPolicy.KEEP_BOTH,
            )

            repeat(50) {
                val cur = queue.tasks.value.firstOrNull { it.id == task.id }
                if (cur?.state == TransferState.COMPLETED) return@repeat
                delay(50)
            }
            val finalTask = queue.tasks.value.first { it.id == task.id }
            assertEquals(TransferState.COMPLETED, finalTask.state)
            assertEquals(payload, File(dstDir, "hello.txt").readText())
            assertTrue(srcClient.exists(File(srcDir, "hello.txt").absolutePath))
        } finally {
            srcDir.deleteRecursively()
            dstDir.deleteRecursively()
        }
    }
}
