package dev.kwuo.sftp

import dev.kwuo.sftp.client.LocalSftpClient
import dev.kwuo.sftp.model.ConflictPolicy
import dev.kwuo.sftp.model.ConnectionProfile
import dev.kwuo.sftp.model.TransferState
import dev.kwuo.sftp.model.TransferTask
import dev.kwuo.sftp.transfer.TransferQueue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.file.Files

class SecretLeakAuditTest {

    private val forbiddenFieldSubstrings = listOf(
        "password",
        "passphrase",
        "secret",
        "privatekey",
        "otp",
        "credential",
        "token",
    )

    @Test
    fun `connection profile contains no secret fields`() {
        val fieldNames = ConnectionProfile::class.java.declaredFields.map { it.name.lowercase() }
        for (name in fieldNames) {
            for (forbidden in forbiddenFieldSubstrings) {
                assertFalse(
                    "ConnectionProfile must not contain secret field '$name'",
                    name.contains(forbidden),
                )
            }
        }
    }

    @Test
    fun `transfer task contains no secret fields`() {
        val fieldNames = TransferTask::class.java.declaredFields.map { it.name.lowercase() }
        for (name in fieldNames) {
            for (forbidden in forbiddenFieldSubstrings) {
                assertFalse(
                    "TransferTask must not contain secret field '$name'",
                    name.contains(forbidden),
                )
            }
        }
    }

    @Test
    fun `transfer queue invokes onConflict when policy is ASK`() = runBlocking {
        val dir = Files.createTempDirectory("kwuo-conflict-test").toFile()
        try {
            val client = LocalSftpClient(dir, label = "Local")
            val existing = dir.resolve("notes.txt")
            existing.writeText("original")

            var askedPath: String? = null
            val queue = TransferQueue(
                maxConcurrent = 1,
                onConflict = { _, destPath ->
                    askedPath = destPath
                    ConflictPolicy.SKIP
                },
            )
            val task = queue.enqueueStreamUpload(
                destClient = client,
                fileName = "notes.txt",
                sourceLabel = "Test",
                sourcePath = "mem://notes.txt",
                destPath = existing.absolutePath,
                totalBytes = 3L,
                openInput = { ByteArrayInputStream("new".toByteArray()) },
                conflictPolicy = ConflictPolicy.ASK,
            )

            // Wait briefly for the coroutine to complete
            repeat(50) {
                val cur = queue.tasks.value.firstOrNull { it.id == task.id }
                if (cur?.state == TransferState.CANCELLED || cur?.state == TransferState.COMPLETED) {
                    return@repeat
                }
                Thread.sleep(20)
            }

            assertEquals(existing.absolutePath, askedPath)
            assertEquals("original", existing.readText())
            val finalState = queue.tasks.value.firstOrNull { it.id == task.id }?.state
            assertTrue("Expected CANCELLED (skipped), got $finalState", finalState == TransferState.CANCELLED)
        } finally {
            dir.deleteRecursively()
        }
    }
}
