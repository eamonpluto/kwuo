package dev.kwuo.sftp.config

import dev.kwuo.sftp.model.AuthType
import dev.kwuo.sftp.model.ConnectionProfile
import java.io.File

/**
 * Lightweight parser for OpenSSH `~/.ssh/config` files.
 * Returns concrete (non-wildcard) Host blocks as [ConnectionProfile]s.
 */
object SshConfigParser {

    fun parseFile(file: File, homeDir: String = file.parentFile?.parent ?: ""): List<ConnectionProfile> {
        if (!file.exists() || !file.isFile || !file.canRead()) return emptyList()
        return runCatching { parse(file.readText(), homeDir) }.getOrDefault(emptyList())
    }

    fun parse(content: String, homeDir: String = ""): List<ConnectionProfile> {
        data class Draft(
            val aliases: List<String>,
            var hostName: String? = null,
            var user: String? = null,
            var port: Int = 22,
            var identityFile: String? = null,
            var proxyJump: String? = null,
        )

        val drafts = mutableListOf<Draft>()
        var current: Draft? = null

        for (rawLine in content.lineSequence()) {
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"), limit = 2)
            if (parts.size < 2) continue
            val key = parts[0].lowercase()
            val value = parts[1].trim().trim('"')

            when (key) {
                "host" -> {
                    val aliases = value.split(Regex("\\s+"))
                        .filter { it.isNotBlank() && !it.contains('*') && !it.contains('?') && !it.startsWith('!') }
                    current = if (aliases.isNotEmpty()) Draft(aliases).also(drafts::add) else null
                }
                "match" -> current = null
                "hostname" -> current?.hostName = value
                "user" -> current?.user = value
                "port" -> value.toIntOrNull()?.takeIf { it in 1..65535 }?.let { current?.port = it }
                "identityfile" -> current?.identityFile = expandTilde(value, homeDir)
                "proxyjump" -> current?.proxyJump = value
            }
        }

        val profiles = mutableListOf<ConnectionProfile>()
        for (draft in drafts) {
            for (alias in draft.aliases) {
                val host = draft.hostName ?: alias
                val user = draft.user.orEmpty()
                profiles.add(
                    ConnectionProfile(
                        id = "sshcfg:$alias",
                        label = alias,
                        host = host,
                        port = draft.port,
                        username = user,
                        authType = if (draft.identityFile != null) AuthType.KEY else AuthType.AGENT_OR_AUTO,
                        keyPath = draft.identityFile,
                        jumpHost = draft.proxyJump,
                    )
                )
            }
        }
        return profiles
    }

    /**
     * Resolves an alias against `~/.ssh/config` if a matching profile exists.
     */
    fun mergeWithConfig(profile: ConnectionProfile, configProfiles: List<ConnectionProfile>): ConnectionProfile {
        val match = configProfiles.firstOrNull {
            it.label.equals(profile.host, ignoreCase = true) ||
                it.host.equals(profile.host, ignoreCase = true)
        } ?: return profile

        return profile.copy(
            host = match.host,
            port = if (profile.port != 22) profile.port else match.port,
            username = profile.username.ifBlank { match.username },
            keyPath = profile.keyPath ?: match.keyPath,
            jumpHost = profile.jumpHost ?: match.jumpHost,
            authType = if (profile.keyPath != null || match.keyPath != null) AuthType.KEY else profile.authType,
        )
    }

    private fun expandTilde(path: String, homeDir: String): String {
        if (homeDir.isBlank()) return path
        return when {
            path == "~" -> homeDir
            path.startsWith("~/") -> "$homeDir/${path.removePrefix("~/")}"
            else -> path
        }
    }
}
