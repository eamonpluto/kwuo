package dev.kwuo.sftp.client

import dev.kwuo.sftp.model.RemoteEntry
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/**
 * Unified filesystem/SFTP abstraction implemented by both [SshjSftpClient] (remote SSH)
 * and [LocalSftpClient] (app-private $HOME / local files).
 *
 * Keeping one interface lets the browser UI, text editor, and transfer queue handle
 * uploads, downloads, local copies, and server-to-server transfers uniformly.
 */
interface SftpClient : Closeable {
    val label: String
    val isConnected: Boolean

    suspend fun realpath(path: String): String
    suspend fun list(path: String): List<RemoteEntry>
    suspend fun lstat(path: String): RemoteEntry
    suspend fun stat(path: String): RemoteEntry
    suspend fun exists(path: String): Boolean

    suspend fun mkdir(path: String)
    suspend fun createEmptyFile(path: String)
    suspend fun rename(oldPath: String, newPath: String)
    suspend fun deleteFile(path: String)
    suspend fun deleteDirectory(path: String, recursive: Boolean = false)
    suspend fun chmod(path: String, mode: Int, recursive: Boolean = false)
    suspend fun readlink(path: String): String
    suspend fun symlink(target: String, linkPath: String)

    /**
     * Streams bytes from [path] starting at [offset] into [out].
     * Returns total bytes copied in this call.
     */
    suspend fun readStream(
        path: String,
        offset: Long = 0L,
        out: OutputStream,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Long

    /**
     * Streams bytes from [input] into [path] starting at [offset].
     * When [offset] > 0, opens for write without truncating existing bytes (resume).
     */
    suspend fun writeStream(
        path: String,
        offset: Long = 0L,
        input: InputStream,
        totalBytes: Long = -1L,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Long

    suspend fun readTextFile(path: String, maxBytes: Int = 2 * 1024 * 1024): Pair<String, RemoteEntry>
    suspend fun writeTextFile(path: String, content: String): RemoteEntry
}
