package dev.kwuo.app

import org.junit.Assert.assertFalse
import org.junit.Test

class AppSecretLeakAuditTest {

    private val forbiddenFieldSubstrings = listOf(
        "password",
        "passphrase",
        "secret",
        "privatekey",
        "otp",
        "credential",
        "token",
    )

    private fun assertNoSecretFields(clazz: Class<*>) {
        val fieldNames = clazz.declaredFields.map { it.name.lowercase() }
        for (name in fieldNames) {
            for (forbidden in forbiddenFieldSubstrings) {
                assertFalse(
                    "${clazz.simpleName} must not contain secret field '$name'",
                    name.contains(forbidden),
                )
            }
        }
    }

    @Test
    fun `room sftp connection entity contains no secret fields`() {
        assertNoSecretFields(SftpConnectionEntity::class.java)
    }

    @Test
    fun `room sftp transfer entity contains no secret fields`() {
        assertNoSecretFields(SftpTransferEntity::class.java)
    }

    @Test
    fun `room session and command block entities contain no secret fields`() {
        assertNoSecretFields(SessionEntity::class.java)
        assertNoSecretFields(CommandBlockEntity::class.java)
    }
}
