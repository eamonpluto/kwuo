package dev.kwuo.exec

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow

/**
 * Core execution boundary from SPEC §7.2.
 * All process/PTY execution stays behind this interface so the backend
 * (SystemShell, LocalUserland, SSH) can be swapped cleanly.
 */
interface ExecutionProvider {
    val id: String
    suspend fun prepare(progress: (Float) -> Unit = {})
    fun open(spec: SessionSpec): PtySession
}

data class SessionSpec(
    val cwd: String,
    val env: Map<String, String> = emptyMap(),
    val cols: Int = 80,
    val rows: Int = 24,
)

interface PtySession {
    val output: Flow<ByteArray>
    val exit: Deferred<Int>
    suspend fun write(bytes: ByteArray)
    fun resize(cols: Int, rows: Int)
    fun signal(sig: Int)
    fun isEchoEnabled(): Boolean
}
