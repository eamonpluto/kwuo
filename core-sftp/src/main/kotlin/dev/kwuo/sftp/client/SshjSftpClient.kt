package dev.kwuo.sftp.client

import dev.kwuo.sftp.config.HostKeyCheckResult
import dev.kwuo.sftp.config.KnownHostsStore
import dev.kwuo.sftp.model.AuthPrompt
import dev.kwuo.sftp.model.AuthPromptKind
import dev.kwuo.sftp.model.ConnectionProfile
import dev.kwuo.sftp.model.HostKeyPrompt
import dev.kwuo.sftp.model.RemoteEntry
import dev.kwuo.sftp.model.RemoteEntryType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.RemoteResourceInfo
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import net.schmizz.sshj.userauth.method.AuthKeyboardInteractive
import net.schmizz.sshj.userauth.method.ChallengeResponseProvider
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.PublicKey
import java.util.EnumSet

/**
 * Callback interface bridging SSHJ's synchronous auth/verification hooks to Kwuo's Compose UI.
 * All secrets are passed as [CharArray] and wiped immediately after use.
 */
interface SshInteractionHandler {
    fun confirmHostKey(prompt: HostKeyPrompt): Boolean
    fun promptAuth(prompt: AuthPrompt): CharArray?
}

/**
 * Real Apache-2.0 SSHJ-backed SFTP client.
 * - Strict OpenSSH `~/.ssh/known_hosts` verification (never auto-trusts)
 * - Ed25519 / ECDSA / RSA key auth with passphrase prompt support
 * - Password & keyboard-interactive (2FA/OTP) auth
 * - Random-access byte-offset streaming for pause/resume transfers
 */
class SshjSftpClient(
    val profile: ConnectionProfile,
    private val knownHosts: KnownHostsStore,
    private val interaction: SshInteractionHandler,
    private val sshDir: File? = null,
) : SftpClient {

    override val label: String get() = profile.label

    private var ssh: SSHClient? = null
    private var sftp: SFTPClient? = null

    override val isConnected: Boolean
        get() = ssh?.isConnected == true && ssh?.isAuthenticated == true && sftp != null

    suspend fun connect() = withContext(Dispatchers.IO) {
        close()
        val client = SSHClient(buildSafeConfig())
        client.connectTimeout = 15_000
        client.timeout = 30_000

        client.addHostKeyVerifier(object : HostKeyVerifier {
            override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
                val keyBytes = encodeSshPublicKey(key)
                val algo = sshAlgorithmName(key)
                return when (val result = knownHosts.check(hostname, port, algo, keyBytes)) {
                    HostKeyCheckResult.Trusted -> true
                    is HostKeyCheckResult.Unknown -> {
                        val accepted = interaction.confirmHostKey(
                            HostKeyPrompt(
                                host = hostname,
                                port = port,
                                algorithm = algo,
                                sha256Fingerprint = result.sha256Fingerprint,
                                isMismatch = false,
                            )
                        )
                        if (accepted) {
                            knownHosts.trust(hostname, port, algo, keyBytes)
                        }
                        accepted
                    }
                    is HostKeyCheckResult.Mismatch -> {
                        // Show high-visibility warning; never silently overwrite known_hosts.
                        interaction.confirmHostKey(
                            HostKeyPrompt(
                                host = hostname,
                                port = port,
                                algorithm = algo,
                                sha256Fingerprint = result.actualFingerprint,
                                isMismatch = true,
                                expectedFingerprint = result.expectedFingerprint,
                            )
                        )
                        false
                    }
                }
            }

            override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
        })

        client.connect(profile.host, profile.port)
        val user = profile.username.ifBlank {
            val prompted = interaction.promptAuth(
                AuthPrompt(
                    host = profile.host,
                    username = "",
                    kind = AuthPromptKind.KEYBOARD_INTERACTIVE,
                    message = "Enter username for ${profile.host}",
                )
            )
            prompted?.concatToString()?.also { prompted.fill('\u0000') }
                ?: throw IllegalStateException("Connection cancelled (no username provided).")
        }

        try {
            authenticate(client, user)
            sftp = client.newSFTPClient()
            ssh = client
        } catch (t: Throwable) {
            runCatching { client.disconnect() }
            throw t
        }
    }

    private fun authenticate(client: SSHClient, user: String) {
        // 1. Try explicit keyPath or standard keys in ~/.ssh/
        val keyFiles = buildKeyCandidates()
        if (keyFiles.isNotEmpty()) {
            val providers = mutableListOf<KeyProvider>()
            for (kf in keyFiles) {
                val finder = object : PasswordFinder {
                    override fun reqPassword(resource: Resource<*>?): CharArray? =
                        interaction.promptAuth(
                            AuthPrompt(
                                host = profile.host,
                                username = user,
                                kind = AuthPromptKind.KEY_PASSPHRASE,
                                message = "Passphrase for ${kf.name}",
                                keyPath = kf.absolutePath,
                            )
                        )

                    override fun shouldRetry(resource: Resource<*>?): Boolean = false
                }
                runCatching { client.loadKeys(kf.absolutePath, finder) }
                    .onSuccess { providers.add(it) }
            }
            if (providers.isNotEmpty()) {
                runCatching { client.authPublickey(user, providers) }
                if (client.isAuthenticated) return
            }
        }

        // 2. Try keyboard-interactive / password prompt (secret wiped immediately after auth)
        val pw = interaction.promptAuth(
            AuthPrompt(
                host = profile.host,
                username = user,
                kind = AuthPromptKind.PASSWORD,
                message = "Password for $user@${profile.host}",
            )
        )
        if (pw != null) {
            try {
                client.authPassword(user, pw)
            } finally {
                pw.fill('\u0000')
            }
            if (client.isAuthenticated) return
        }

        // 3. Fallback to keyboard-interactive (e.g. 2FA / OTP)
        val kbi = AuthKeyboardInteractive(object : ChallengeResponseProvider {
            override fun getSubmethods(): List<String> = emptyList()
            override fun init(resource: Resource<*>?, name: String?, instruction: String?) = Unit
            override fun getResponse(prompt: String?, echo: Boolean): CharArray {
                return interaction.promptAuth(
                    AuthPrompt(
                        host = profile.host,
                        username = user,
                        kind = AuthPromptKind.KEYBOARD_INTERACTIVE,
                        message = prompt ?: "Verification code",
                    )
                ) ?: CharArray(0)
            }
            override fun shouldRetry(): Boolean = false
        })
        client.auth(user, kbi)
        if (!client.isAuthenticated) {
            throw IllegalStateException("Authentication failed for $user@${profile.host}")
        }
    }

    private fun buildKeyCandidates(): List<File> {
        val candidates = mutableListOf<File>()
        if (!profile.keyPath.isNullOrBlank()) {
            val f = File(profile.keyPath)
            if (f.exists() && f.isFile && f.canRead()) candidates.add(f)
        }
        val dir = sshDir
        if (dir != null && dir.isDirectory) {
            for (name in listOf("id_ed25519", "id_ecdsa", "id_rsa")) {
                val f = File(dir, name)
                if (f.exists() && f.isFile && f.canRead() && candidates.none { it.absolutePath == f.absolutePath }) {
                    candidates.add(f)
                }
            }
        }
        return candidates
    }

    private fun requireSftp(): SFTPClient =
        sftp ?: throw IllegalStateException("SFTP session is not connected to ${profile.label}")

    override suspend fun realpath(path: String): String = withContext(Dispatchers.IO) {
        requireSftp().canonicalize(path)
    }

    override suspend fun list(path: String): List<RemoteEntry> = withContext(Dispatchers.IO) {
        val client = requireSftp()
        client.ls(path).map { info -> toEntry(client, info) }
    }

    override suspend fun lstat(path: String): RemoteEntry = withContext(Dispatchers.IO) {
        val client = requireSftp()
        val attrs = client.lstat(path)
        val name = path.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
        val isLink = attrs.type == FileMode.Type.SYMLINK
        val linkTarget = if (isLink) runCatching { client.readlink(path) }.getOrNull() else null
        val linkToDir = isLink && runCatching { client.stat(path).type == FileMode.Type.DIRECTORY }.getOrDefault(false)
        RemoteEntry(
            name = name,
            path = path,
            type = mapType(attrs.type),
            sizeBytes = attrs.size,
            mode = attrs.mode.mask,
            modifiedAtMs = attrs.mtime * 1000L,
            uid = attrs.uid,
            gid = attrs.gid,
            symlinkTarget = linkTarget,
            symlinkPointsToDir = linkToDir,
        )
    }

    override suspend fun stat(path: String): RemoteEntry = withContext(Dispatchers.IO) {
        val client = requireSftp()
        val attrs = client.stat(path)
        val name = path.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
        RemoteEntry(
            name = name,
            path = path,
            type = mapType(attrs.type),
            sizeBytes = attrs.size,
            mode = attrs.mode.mask,
            modifiedAtMs = attrs.mtime * 1000L,
            uid = attrs.uid,
            gid = attrs.gid,
        )
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { requireSftp().statExistence(path) != null }.getOrDefault(false)
    }

    override suspend fun mkdir(path: String) = withContext(Dispatchers.IO) {
        requireSftp().mkdirs(path)
    }

    override suspend fun createEmptyFile(path: String) = withContext(Dispatchers.IO) {
        requireSftp().open(path, EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)).use { }
    }

    override suspend fun rename(oldPath: String, newPath: String) = withContext(Dispatchers.IO) {
        requireSftp().rename(oldPath, newPath)
    }

    override suspend fun deleteFile(path: String) = withContext(Dispatchers.IO) {
        requireSftp().rm(path)
    }

    override suspend fun deleteDirectory(path: String, recursive: Boolean): Unit = withContext(Dispatchers.IO) {
        val client = requireSftp()
        if (recursive) {
            for (child in client.ls(path)) {
                if (child.attributes.type == FileMode.Type.DIRECTORY) {
                    deleteDirectory(child.path, recursive = true)
                } else {
                    client.rm(child.path)
                }
            }
        }
        client.rmdir(path)
    }

    override suspend fun chmod(path: String, mode: Int, recursive: Boolean): Unit = withContext(Dispatchers.IO) {
        val client = requireSftp()
        client.chmod(path, mode)
        if (recursive) {
            val attrs = runCatching { client.lstat(path) }.getOrNull()
            if (attrs?.type == FileMode.Type.DIRECTORY) {
                for (child in client.ls(path)) {
                    chmod(child.path, mode, recursive = true)
                }
            }
        }
    }

    override suspend fun readlink(path: String): String = withContext(Dispatchers.IO) {
        requireSftp().readlink(path)
    }

    override suspend fun symlink(target: String, linkPath: String) = withContext(Dispatchers.IO) {
        requireSftp().symlink(target, linkPath)
    }

    override suspend fun readStream(
        path: String,
        offset: Long,
        out: OutputStream,
        onProgress: (Long, Long) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        val client = requireSftp()
        val total = runCatching { client.stat(path).size }.getOrDefault(-1L)
        val buffer = ByteArray(STREAM_CHUNK_BYTES)
        var pos = offset
        var copied = 0L
        client.open(path, EnumSet.of(OpenMode.READ)).use { remoteFile ->
            while (true) {
                val n = remoteFile.read(pos, buffer, 0, buffer.size)
                if (n <= 0) break
                out.write(buffer, 0, n)
                pos += n
                copied += n
                onProgress(pos, total)
            }
        }
        out.flush()
        copied
    }

    override suspend fun writeStream(
        path: String,
        offset: Long,
        input: InputStream,
        totalBytes: Long,
        onProgress: (Long, Long) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        val client = requireSftp()
        val modes = if (offset > 0L) {
            EnumSet.of(OpenMode.WRITE, OpenMode.CREAT)
        } else {
            EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)
        }
        val buffer = ByteArray(STREAM_CHUNK_BYTES)
        var pos = offset
        var copied = 0L
        client.open(path, modes).use { remoteFile ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                remoteFile.write(pos, buffer, 0, n)
                pos += n
                copied += n
                onProgress(pos, totalBytes)
            }
        }
        copied
    }

    override suspend fun readTextFile(path: String, maxBytes: Int): Pair<String, RemoteEntry> {
        val entry = lstat(path)
        if (entry.sizeBytes > maxBytes) {
            throw IllegalStateException("File is too large for the built-in editor (${entry.sizeBytes} bytes).")
        }
        val baos = ByteArrayOutputStream()
        readStream(path, 0L, baos)
        return baos.toString(Charsets.UTF_8.name()) to entry
    }

    override suspend fun writeTextFile(path: String, content: String): RemoteEntry {
        val bytes = content.toByteArray(Charsets.UTF_8)
        writeStream(path, 0L, ByteArrayInputStream(bytes), bytes.size.toLong())
        return lstat(path)
    }

    override fun close() {
        runCatching { sftp?.close() }
        sftp = null
        runCatching { ssh?.disconnect() }
        ssh = null
    }

    private fun toEntry(client: SFTPClient, info: RemoteResourceInfo): RemoteEntry {
        val attrs = info.attributes
        val isLink = attrs.type == FileMode.Type.SYMLINK
        val linkTarget = if (isLink) runCatching { client.readlink(info.path) }.getOrNull() else null
        val linkToDir = isLink && runCatching { client.stat(info.path).type == FileMode.Type.DIRECTORY }.getOrDefault(false)
        return RemoteEntry(
            name = info.name,
            path = info.path,
            type = mapType(attrs.type),
            sizeBytes = attrs.size,
            mode = attrs.mode.mask,
            modifiedAtMs = attrs.mtime * 1000L,
            uid = attrs.uid,
            gid = attrs.gid,
            symlinkTarget = linkTarget,
            symlinkPointsToDir = linkToDir,
        )
    }

    private fun mapType(type: FileMode.Type?): RemoteEntryType = when (type) {
        FileMode.Type.REGULAR -> RemoteEntryType.FILE
        FileMode.Type.DIRECTORY -> RemoteEntryType.DIRECTORY
        FileMode.Type.SYMLINK -> RemoteEntryType.SYMLINK
        else -> RemoteEntryType.OTHER
    }

    private fun encodeSshPublicKey(key: PublicKey): ByteArray {
        val buf = Buffer.PlainBuffer()
        buf.putPublicKey(key)
        return buf.compactData
    }

    private fun sshAlgorithmName(key: PublicKey): String = when (key.algorithm.uppercase()) {
        "EDDSA", "ED25519" -> "ssh-ed25519"
        "EC", "ECDSA" -> "ecdsa-sha2-nistp256"
        "RSA" -> "ssh-rsa"
        else -> key.algorithm.lowercase()
    }

    companion object {
        private const val STREAM_CHUNK_BYTES = 64 * 1024

        /**
         * Android ships a stripped system BouncyCastle ("BC") provider that lacks X25519,
         * causing SSHJ's curve25519 KEX to throw "no such algorithm: X25519 for provider BC".
         * Probe at runtime and fall back cleanly to ECDH/DH KEX when unavailable.
         */
        internal fun buildSafeConfig(): DefaultConfig {
            val config = DefaultConfig()
            val hasX25519 = try {
                javax.crypto.KeyAgreement.getInstance("X25519", "BC")
                true
            } catch (_: Throwable) {
                false
            }
            if (!hasX25519) {
                val safeKex = config.keyExchangeFactories.filterNot { factory ->
                    factory.name.contains("curve25519", ignoreCase = true) ||
                        factory.name.contains("x25519", ignoreCase = true)
                }
                if (safeKex.isNotEmpty()) {
                    config.keyExchangeFactories = safeKex
                }
            }
            return config
        }
    }
}
