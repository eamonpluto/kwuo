package dev.kwuo.sftp.config

import java.io.File
import java.security.MessageDigest
import java.util.Base64

sealed class HostKeyCheckResult {
    data object Trusted : HostKeyCheckResult()
    data class Unknown(val sha256Fingerprint: String) : HostKeyCheckResult()
    data class Mismatch(
        val expectedFingerprint: String,
        val actualFingerprint: String,
    ) : HostKeyCheckResult()
}

/**
 * Simple OpenSSH-compatible `~/.ssh/known_hosts` store.
 * Never auto-trusts unknown or changed host keys.
 */
class KnownHostsStore(val file: File) {

    data class Entry(
        val hostPattern: String,
        val algorithm: String,
        val base64Key: String,
    )

    fun check(host: String, port: Int, algorithm: String, keyBytes: ByteArray): HostKeyCheckResult {
        val actualFp = sha256Fingerprint(keyBytes)
        val entries = readEntries()
        val hostKey = hostToken(host, port)

        val matchingHostEntries = entries.filter { entry ->
            matchesHost(entry.hostPattern, hostKey, host)
        }
        if (matchingHostEntries.isEmpty()) {
            return HostKeyCheckResult.Unknown(actualFp)
        }

        val actualB64 = Base64.getEncoder().encodeToString(keyBytes)
        val exactMatch = matchingHostEntries.any { it.base64Key == actualB64 }
        if (exactMatch) {
            return HostKeyCheckResult.Trusted
        }

        val expected = matchingHostEntries.firstOrNull { it.algorithm == algorithm }
            ?: matchingHostEntries.first()
        val expectedBytes = runCatching { Base64.getDecoder().decode(expected.base64Key) }.getOrNull()
        val expectedFp = expectedBytes?.let { sha256Fingerprint(it) } ?: "unknown"
        return HostKeyCheckResult.Mismatch(
            expectedFingerprint = expectedFp,
            actualFingerprint = actualFp,
        )
    }

    fun trust(host: String, port: Int, algorithm: String, keyBytes: ByteArray) {
        val parent = file.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val token = hostToken(host, port)
        val b64 = Base64.getEncoder().encodeToString(keyBytes)
        val line = "$token $algorithm $b64\n"
        file.appendText(line)
    }

    private fun readEntries(): List<Entry> {
        if (!file.exists() || !file.isFile || !file.canRead()) return emptyList()
        return runCatching {
            file.readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("@") }
                .mapNotNull { line ->
                    val parts = line.split(Regex("\\s+"))
                    if (parts.size < 3) null else Entry(parts[0], parts[1], parts[2])
                }
        }.getOrDefault(emptyList())
    }

    private fun matchesHost(pattern: String, hostToken: String, plainHost: String): Boolean {
        val candidates = pattern.split(',')
        return candidates.any { it == hostToken || (it == plainHost && !hostToken.startsWith("[")) }
    }

    companion object {
        fun hostToken(host: String, port: Int): String =
            if (port == 22) host else "[$host]:$port"

        fun sha256Fingerprint(keyBytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(keyBytes)
            val b64 = Base64.getEncoder().withoutPadding().encodeToString(digest)
            return "SHA256:$b64"
        }
    }
}
