package dev.kwuo.sftp.client

import dev.kwuo.sftp.model.RemoteEntry
import dev.kwuo.sftp.model.RemoteEntryType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * Local filesystem implementation of [SftpClient] rooted at the user's home/files dir.
 */
class LocalSftpClient(
    private val homeDir: File,
    override val label: String = "Local",
) : SftpClient {

    override val isConnected: Boolean = true

    override suspend fun realpath(path: String): String = withContext(Dispatchers.IO) {
        resolveFile(path).canonicalPath
    }

    override suspend fun list(path: String): List<RemoteEntry> = withContext(Dispatchers.IO) {
        val dir = resolveFile(path)
        if (!dir.exists() || !dir.isDirectory) {
            throw IllegalStateException("Not a directory: ${dir.absolutePath}")
        }
        val children = dir.listFiles() ?: emptyArray()
        children.map { toEntry(it) }
    }

    override suspend fun lstat(path: String): RemoteEntry = withContext(Dispatchers.IO) {
        toEntry(resolveFile(path))
    }

    override suspend fun stat(path: String): RemoteEntry = withContext(Dispatchers.IO) {
        toEntry(resolveFile(path).canonicalFile)
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        resolveFile(path).exists()
    }

    override suspend fun mkdir(path: String) = withContext(Dispatchers.IO) {
        val dir = resolveFile(path)
        if (!dir.mkdirs() && !dir.isDirectory) {
            throw IllegalStateException("Could not create folder: ${dir.absolutePath}")
        }
    }

    override suspend fun createEmptyFile(path: String) = withContext(Dispatchers.IO) {
        val file = resolveFile(path)
        file.parentFile?.mkdirs()
        if (!file.createNewFile() && !file.exists()) {
            throw IllegalStateException("Could not create file: ${file.absolutePath}")
        }
    }

    override suspend fun rename(oldPath: String, newPath: String) = withContext(Dispatchers.IO) {
        val src = resolveFile(oldPath)
        val dst = resolveFile(newPath)
        if (!src.renameTo(dst)) {
            throw IllegalStateException("Could not rename ${src.name} to ${dst.name}")
        }
    }

    override suspend fun deleteFile(path: String) = withContext(Dispatchers.IO) {
        val file = resolveFile(path)
        if (!file.delete() && file.exists()) {
            throw IllegalStateException("Could not delete: ${file.absolutePath}")
        }
    }

    override suspend fun deleteDirectory(path: String, recursive: Boolean) = withContext(Dispatchers.IO) {
        val dir = resolveFile(path)
        val ok = if (recursive) dir.deleteRecursively() else dir.delete()
        if (!ok && dir.exists()) {
            throw IllegalStateException("Could not delete directory: ${dir.absolutePath}")
        }
    }

    override suspend fun chmod(path: String, mode: Int, recursive: Boolean) = withContext(Dispatchers.IO) {
        val target = resolveFile(path)
        fun apply(f: File) {
            f.setReadable((mode and 0b100_000_000) != 0, (mode and 0b000_100_100) == 0)
            f.setWritable((mode and 0b010_000_000) != 0, (mode and 0b000_010_010) == 0)
            f.setExecutable((mode and 0b001_000_000) != 0, (mode and 0b000_001_001) == 0)
            if (recursive && f.isDirectory) {
                f.listFiles()?.forEach(::apply)
            }
        }
        apply(target)
    }

    override suspend fun readlink(path: String): String = withContext(Dispatchers.IO) {
        val f = resolveFile(path)
        runCatching { Files.readSymbolicLink(f.toPath()).toString() }
            .getOrDefault(f.canonicalPath)
    }

    override suspend fun symlink(target: String, linkPath: String) = withContext(Dispatchers.IO) {
        val link = resolveFile(linkPath).toPath()
        val tgt = File(target).toPath()
        Files.createSymbolicLink(link, tgt)
        Unit
    }

    override suspend fun readStream(
        path: String,
        offset: Long,
        out: OutputStream,
        onProgress: (Long, Long) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        val file = resolveFile(path)
        val total = file.length()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE_BYTES)
        var copied = 0L
        FileInputStream(file).use { input ->
            if (offset > 0L) {
                var remaining = offset
                while (remaining > 0L) {
                    val skipped = input.skip(remaining)
                    if (skipped <= 0L) break
                    remaining -= skipped
                }
            }
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                copied += n
                onProgress(offset + copied, total)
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
        val file = resolveFile(path)
        file.parentFile?.mkdirs()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE_BYTES)
        var copied = 0L
        if (offset > 0L && file.exists()) {
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(offset)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    raf.write(buffer, 0, n)
                    copied += n
                    onProgress(offset + copied, totalBytes)
                }
            }
        } else {
            FileOutputStream(file, false).use { out ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    copied += n
                    onProgress(copied, totalBytes)
                }
                out.flush()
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

    override fun close() = Unit

    private fun resolveFile(path: String): File =
        if (path == "." || path.isBlank()) homeDir else File(path)

    private fun toEntry(file: File): RemoteEntry {
        val isSymlink = runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)
        val type = when {
            isSymlink -> RemoteEntryType.SYMLINK
            file.isDirectory -> RemoteEntryType.DIRECTORY
            file.isFile -> RemoteEntryType.FILE
            else -> RemoteEntryType.OTHER
        }
        var mode = 0
        if (file.canRead()) mode = mode or 0b100_100_100
        if (file.canWrite()) mode = mode or 0b010_000_000
        if (file.canExecute()) mode = mode or 0b001_001_001
        val linkTarget = if (isSymlink) {
            runCatching { Files.readSymbolicLink(file.toPath()).toString() }.getOrNull()
        } else null
        val linkPointsToDir = isSymlink && runCatching { Files.isDirectory(file.toPath()) }.getOrDefault(false)
        val size = runCatching {
            if (isSymlink) Files.size(file.toPath())
            else if (file.isFile) file.length()
            else 0L
        }.getOrDefault(0L)
        val mtime = runCatching {
            Files.getLastModifiedTime(file.toPath(), LinkOption.NOFOLLOW_LINKS).toMillis()
        }.getOrDefault(file.lastModified())

        return RemoteEntry(
            name = file.name.ifEmpty { "/" },
            path = file.absolutePath,
            type = type,
            sizeBytes = size,
            mode = mode,
            modifiedAtMs = mtime,
            symlinkTarget = linkTarget,
            symlinkPointsToDir = linkPointsToDir,
        )
    }

    companion object {
        private const val DEFAULT_BUFFER_SIZE_BYTES = 64 * 1024
    }
}
