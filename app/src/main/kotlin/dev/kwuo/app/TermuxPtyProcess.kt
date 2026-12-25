package dev.kwuo.app

import android.os.ParcelFileDescriptor
import android.system.Os
import com.termux.terminal.JNI
import dev.kwuo.exec.PtySession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Real PTY session backed by Apache-2.0 `com.termux.terminal.JNI` (`libtermux.so`).
 */
class TermuxPtyProcess(
    cmd: String,
    cwd: String,
    args: Array<String>,
    env: Map<String, String>,
    cols: Int = 80,
    rows: Int = 24,
    private val scope: CoroutineScope,
) : PtySession {

    private val pidHolder = IntArray(1)
    private val fd: Int
    val pid: Int

    private val pfd: ParcelFileDescriptor
    private val inputStream: FileInputStream
    private val outputStream: FileOutputStream

    private val _output = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    override val output: Flow<ByteArray> = _output.asSharedFlow()

    private val _exit = CompletableDeferred<Int>()
    override val exit: Deferred<Int> = _exit

    @Volatile
    private var closed = false

    init {
        val envArray = env.entries.map { "${it.key}=${it.value}" }.toTypedArray()
        fd = JNI.createSubprocess(cmd, cwd, args, envArray, pidHolder, rows, cols, 0, 0)
        pid = pidHolder[0]
        pfd = ParcelFileDescriptor.adoptFd(fd)
        inputStream = FileInputStream(pfd.fileDescriptor)
        outputStream = FileOutputStream(pfd.fileDescriptor)

        scope.launch(Dispatchers.IO) {
            val buf = ByteArray(4096)
            try {
                while (!closed) {
                    val n = inputStream.read(buf)
                    if (n <= 0) break
                    _output.emit(buf.copyOf(n))
                }
            } catch (_: Throwable) {
                // Stream closed when child exits or close() is called.
            }
        }

        scope.launch(Dispatchers.IO) {
            val status = try {
                JNI.waitFor(pid)
            } catch (_: Throwable) {
                -1
            }
            val exitCode = if (status >= 0) status else 128 + (-status)
            _exit.complete(exitCode)
            closeQuietly()
        }
    }

    override suspend fun write(bytes: ByteArray) {
        if (closed) return
        withContext(Dispatchers.IO) {
            runCatching {
                outputStream.write(bytes)
                outputStream.flush()
            }
        }
    }

    override fun resize(cols: Int, rows: Int) {
        if (closed) return
        runCatching {
            JNI.setPtyWindowSize(fd, rows, cols, 0, 0)
        }
    }

    override fun signal(sig: Int) {
        if (pid <= 0) return
        runCatching {
            Os.kill(-pid, sig)
        }.onFailure {
            runCatching { Os.kill(pid, sig) }
        }
    }

    override fun isEchoEnabled(): Boolean {
        if (closed) return true
        return try {
            JNI.isPtyEchoEnabled(fd)
        } catch (_: UnsatisfiedLinkError) {
            true
        } catch (_: Throwable) {
            true
        }
    }

    fun closeQuietly() {
        if (closed) return
        closed = true
        runCatching { inputStream.close() }
        runCatching { outputStream.close() }
        runCatching { pfd.close() }
    }
}
