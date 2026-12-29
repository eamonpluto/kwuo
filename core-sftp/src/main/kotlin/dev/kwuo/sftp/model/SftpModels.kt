package dev.kwuo.sftp.model

/**
 * Auth mechanism recorded in non-secret connection profiles.
 * Secrets (passwords, passphrases, OTP codes) are NEVER stored in this model.
 */
enum class AuthType {
    KEY,
    PASSWORD,
    AGENT_OR_AUTO,
}

enum class RemoteEntryType {
    FILE,
    DIRECTORY,
    SYMLINK,
    OTHER,
}

data class RemoteEntry(
    val name: String,
    val path: String,
    val type: RemoteEntryType,
    val sizeBytes: Long,
    val mode: Int,
    val modifiedAtMs: Long,
    val uid: Int? = null,
    val gid: Int? = null,
    val symlinkTarget: String? = null,
    val symlinkPointsToDir: Boolean = false,
) {
    val isDirectory: Boolean get() = type == RemoteEntryType.DIRECTORY || (type == RemoteEntryType.SYMLINK && symlinkPointsToDir)
    val isSymlink: Boolean get() = type == RemoteEntryType.SYMLINK
    val isHidden: Boolean get() = name.startsWith(".")
}

data class ConnectionProfile(
    val id: String,
    val label: String,
    val host: String,
    val port: Int = 22,
    val username: String,
    val authType: AuthType = AuthType.AGENT_OR_AUTO,
    val keyPath: String? = null,
    val initialPath: String = ".",
    val jumpHost: String? = null,
    val lastUsedAtMs: Long = System.currentTimeMillis(),
) {
    val endpointKey: String get() = "${username}@${host}:${port}"
}

data class HostKeyPrompt(
    val host: String,
    val port: Int,
    val algorithm: String,
    val sha256Fingerprint: String,
    val isMismatch: Boolean = false,
    val expectedFingerprint: String? = null,
)

enum class AuthPromptKind {
    PASSWORD,
    KEY_PASSPHRASE,
    KEYBOARD_INTERACTIVE,
}

data class AuthPrompt(
    val host: String,
    val username: String,
    val kind: AuthPromptKind,
    val message: String,
    val keyPath: String? = null,
)

enum class TransferDirection {
    UPLOAD,
    DOWNLOAD,
    SERVER_TO_SERVER,
    LOCAL_COPY,
}

enum class TransferState {
    QUEUED,
    RUNNING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
    AWAITING_CONFLICT,
}

enum class ConflictPolicy {
    ASK,
    OVERWRITE,
    SKIP,
    KEEP_BOTH,
}

data class TransferTask(
    val id: String,
    val direction: TransferDirection,
    val fileName: String,
    val sourceLabel: String,
    val sourcePath: String,
    val destLabel: String,
    val destPath: String,
    val totalBytes: Long = -1L,
    val transferredBytes: Long = 0L,
    val state: TransferState = TransferState.QUEUED,
    val speedBytesPerSec: Long = 0L,
    val error: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    val progressFraction: Float?
        get() = if (totalBytes > 0L) (transferredBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null

    val etaSeconds: Long?
        get() = if (totalBytes > 0L && speedBytesPerSec > 0L && transferredBytes < totalBytes) {
            (totalBytes - transferredBytes) / speedBytesPerSec
        } else null
}
