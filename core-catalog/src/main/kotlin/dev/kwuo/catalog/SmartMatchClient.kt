package dev.kwuo.catalog

import java.net.HttpURLConnection
import java.net.URL

/**
 * Minimal opt-in HTTP client for the Kwuo Smart Match proxy (SPEC §10.7, Task 16).
 *
 * Security invariants:
 *   - No API keys in the client; talks only to the configured proxy endpoint.
 *   - Strictly validates that the returned ID exists in the supplied [actions] list.
 *   - Never invents or executes raw shell commands.
 *   - Enforces a 2-second read timeout so keyword results remain responsive.
 */
class SmartMatchClient(
    private val endpointUrl: String = DEFAULT_ENDPOINT_URL,
    private val connectTimeoutMs: Int = 1_000,
    private val readTimeoutMs: Int = 2_000,
    private val installId: String? = null,
) {
    /**
     * Queries the Smart Match proxy for [query] against [actions].
     * Returns the matching [CatalogAction], or null on no match / network failure / timeout / invalid ID.
     */
    fun match(query: String, actions: List<CatalogAction>): CatalogAction? {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || actions.isEmpty() || looksLikeSecret(trimmed)) return null

        val allowed = actions.associateBy { it.id }
        val payload = buildRequestJson(trimmed, actions)

        return try {
            val conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                if (!installId.isNullOrBlank()) {
                    setRequestProperty("X-Kwuo-Install-Id", installId)
                }
            }
            conn.outputStream.use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return null
            }
            val body = conn.inputStream.use { input ->
                val buf = ByteArray(MAX_RESPONSE_BYTES + 1)
                var total = 0
                while (total < buf.size) {
                    val n = input.read(buf, total, buf.size - total)
                    if (n <= 0) break
                    total += n
                }
                if (total > MAX_RESPONSE_BYTES) return null
                String(buf, 0, total, Charsets.UTF_8)
            }
            conn.disconnect()
            val id = parseIdFromJson(body) ?: return null
            allowed[id]
        } catch (_: Exception) {
            null
        }
    }

    internal fun looksLikeSecret(query: String): Boolean = SECRET_PATTERNS.any { it.containsMatchIn(query) }

    internal fun buildRequestJson(query: String, actions: List<CatalogAction>): String {
        val catalogEntries = actions.joinToString(",") { action ->
            """{"id":"${escapeJson(action.id)}","label":"${escapeJson(action.label)}"}"""
        }
        return """{"query":"${escapeJson(query)}","catalog":[$catalogEntries]}"""
    }

    internal fun parseIdFromJson(json: String): String? {
        val nullMatch = Regex(""""id"\s*:\s*null\b""").find(json)
        if (nullMatch != null) return null
        val match = Regex(""""id"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(json) ?: return null
        return unescapeJson(match.groupValues[1]).ifEmpty { null }
    }

    private fun escapeJson(value: String): String = buildString(value.length + 8) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    private fun unescapeJson(value: String): String =
        value
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\n", "\n")
            .replace("\\r", "\r")
            .replace("\\t", "\t")

    companion object {
        const val DEFAULT_ENDPOINT_URL =
            "https://eamonpluto--kwuo-smart-match-web.us-east.modal.run/match"
        internal const val MAX_RESPONSE_BYTES = 4 * 1024

        private val SECRET_PATTERNS = listOf(
            Regex("""\b(sk|pk|apik|ghp|gho|ghu|ghs|ghr|xoxb|xoxp)[_-]?[A-Za-z0-9]{16,}\b"""),
            Regex("""\bAKIA[0-9A-Z]{16}\b"""),
            Regex("""\bBearer\s+[A-Za-z0-9._\-]{16,}\b""", RegexOption.IGNORE_CASE),
            Regex("""\b(password|passwd|secret|api[_-]?key|token)\s*[:=]\s*\S+""", RegexOption.IGNORE_CASE),
            Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----"""),
        )
    }
}
