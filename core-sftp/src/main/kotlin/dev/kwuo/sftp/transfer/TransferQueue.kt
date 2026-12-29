package dev.kwuo.sftp.transfer

import dev.kwuo.sftp.client.SftpClient
import dev.kwuo.sftp.model.ConflictPolicy
import dev.kwuo.sftp.model.TransferDirection
import dev.kwuo.sftp.model.TransferState
import dev.kwuo.sftp.model.TransferTask
import dev.kwuo.sftp.util.PathUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Resilient transfer queue managing uploads, downloads, local copies,
 * and direct server-to-server streaming between two [SftpClient]s.
 */
class TransferQueue(
    private val maxConcurrent: Int = 2,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onTaskChanged: (TransferTask) -> Unit = {},
    private val onConflict: (suspend (TransferTask, String) -> ConflictPolicy)? = null,
) {
    private val semaphore = Semaphore(maxConcurrent.coerceIn(1, 4))
    private val _tasks = MutableStateFlow<List<TransferTask>>(emptyList())
    val tasks: StateFlow<List<TransferTask>> = _tasks.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val pauseFlags = ConcurrentHashMap<String, Boolean>()
    private val runners = ConcurrentHashMap<String, suspend (TransferTask, Long) -> Unit>()

    fun enqueueStreamUpload(
        destClient: SftpClient,
        fileName: String,
        sourceLabel: String,
        sourcePath: String,
        destPath: String,
        totalBytes: Long,
        openInput: suspend () -> InputStream,
        conflictPolicy: ConflictPolicy = ConflictPolicy.OVERWRITE,
    ): TransferTask {
        val id = UUID.randomUUID().toString()
        val task = TransferTask(
            id = id,
            direction = TransferDirection.UPLOAD,
            fileName = fileName,
            sourceLabel = sourceLabel,
            sourcePath = sourcePath,
            destLabel = destClient.label,
            destPath = destPath,
            totalBytes = totalBytes,
        )
        val runner: suspend (TransferTask, Long) -> Unit = runner@{ current, resumeOffset ->
            val targetPath = resolveConflictPath(current, destClient, current.destPath, conflictPolicy)
            if (targetPath == null) {
                updateTask(current.id) { it.copy(state = TransferState.CANCELLED, error = "Skipped (file exists)") }
                return@runner
            }
            if (targetPath != current.destPath) {
                updateTask(current.id) { it.copy(destPath = targetPath, fileName = PathUtils.name(targetPath)) }
            }
            val startMs = System.currentTimeMillis()
            openInput().use { input ->
                if (resumeOffset > 0L) {
                    skipFully(input, resumeOffset)
                }
                destClient.writeStream(
                    path = targetPath,
                    offset = resumeOffset,
                    input = input,
                    totalBytes = totalBytes,
                ) { bytesDone, total ->
                    if (pauseFlags[current.id] == true) throw PauseSignal()
                    emitProgress(current.id, bytesDone, total, startMs, resumeOffset)
                }
            }
        }
        registerAndLaunch(task, runner)
        return task
    }

    fun enqueueStreamDownload(
        sourceClient: SftpClient,
        fileName: String,
        sourcePath: String,
        destLabel: String,
        destPath: String,
        totalBytes: Long,
        openOutput: suspend (append: Boolean) -> OutputStream,
    ): TransferTask {
        val id = UUID.randomUUID().toString()
        val task = TransferTask(
            id = id,
            direction = TransferDirection.DOWNLOAD,
            fileName = fileName,
            sourceLabel = sourceClient.label,
            sourcePath = sourcePath,
            destLabel = destLabel,
            destPath = destPath,
            totalBytes = totalBytes,
        )
        val runner: suspend (TransferTask, Long) -> Unit = { current, resumeOffset ->
            val startMs = System.currentTimeMillis()
            openOutput(resumeOffset > 0L).use { out ->
                sourceClient.readStream(
                    path = current.sourcePath,
                    offset = resumeOffset,
                    out = out,
                ) { bytesDone, total ->
                    if (pauseFlags[current.id] == true) throw PauseSignal()
                    emitProgress(current.id, bytesDone, total, startMs, resumeOffset)
                }
            }
        }
        registerAndLaunch(task, runner)
        return task
    }

    /**
     * Direct server-to-server streaming between two open [SftpClient]s using an in-memory pipe.
     * Avoids duplicating large files on phone storage.
     */
    fun enqueueClientToClient(
        sourceClient: SftpClient,
        destClient: SftpClient,
        fileName: String,
        sourcePath: String,
        destPath: String,
        totalBytes: Long,
        direction: TransferDirection = TransferDirection.SERVER_TO_SERVER,
        conflictPolicy: ConflictPolicy = ConflictPolicy.OVERWRITE,
    ): TransferTask {
        val id = UUID.randomUUID().toString()
        val task = TransferTask(
            id = id,
            direction = direction,
            fileName = fileName,
            sourceLabel = sourceClient.label,
            sourcePath = sourcePath,
            destLabel = destClient.label,
            destPath = destPath,
            totalBytes = totalBytes,
        )
        val runner: suspend (TransferTask, Long) -> Unit = runner@{ current, resumeOffset ->
            val targetPath = resolveConflictPath(current, destClient, current.destPath, conflictPolicy)
            if (targetPath == null) {
                updateTask(current.id) { it.copy(state = TransferState.CANCELLED, error = "Skipped (file exists)") }
                return@runner
            }
            if (targetPath != current.destPath) {
                updateTask(current.id) { it.copy(destPath = targetPath, fileName = PathUtils.name(targetPath)) }
            }
            val startMs = System.currentTimeMillis()
            val pipedIn = PipedInputStream(PIPE_BUFFER_BYTES)
            val pipedOut = PipedOutputStream(pipedIn)

            coroutineScope {
                val readerJob = async(Dispatchers.IO) {
                    pipedOut.use { out ->
                        sourceClient.readStream(
                            path = current.sourcePath,
                            offset = resumeOffset,
                            out = out,
                        ) { _, _ ->
                            if (pauseFlags[current.id] == true) throw PauseSignal()
                        }
                    }
                }
                val writerJob = async(Dispatchers.IO) {
                    pipedIn.use { input ->
                        destClient.writeStream(
                            path = targetPath,
                            offset = resumeOffset,
                            input = input,
                            totalBytes = totalBytes,
                        ) { bytesDone, total ->
                            if (pauseFlags[current.id] == true) throw PauseSignal()
                            emitProgress(current.id, bytesDone, total, startMs, resumeOffset)
                        }
                    }
                }
                readerJob.await()
                writerJob.await()
            }
        }
        registerAndLaunch(task, runner)
        return task
    }

    fun pause(taskId: String) {
        pauseFlags[taskId] = true
        updateTask(taskId) {
            if (it.state == TransferState.RUNNING || it.state == TransferState.QUEUED) {
                it.copy(state = TransferState.PAUSED, speedBytesPerSec = 0L)
            } else it
        }
    }

    fun resume(taskId: String) {
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        val runner = runners[taskId] ?: return
        pauseFlags.remove(taskId)
        val resumeOffset = task.transferredBytes.coerceAtLeast(0L)
        launchTask(task.copy(state = TransferState.QUEUED, error = null), runner, resumeOffset)
    }

    fun retry(taskId: String) {
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        val runner = runners[taskId] ?: return
        pauseFlags.remove(taskId)
        launchTask(
            task.copy(state = TransferState.QUEUED, transferredBytes = 0L, speedBytesPerSec = 0L, error = null),
            runner,
            0L,
        )
    }

    fun cancel(taskId: String) {
        pauseFlags.remove(taskId)
        jobs.remove(taskId)?.cancel()
        updateTask(taskId) {
            if (it.state != TransferState.COMPLETED) {
                it.copy(state = TransferState.CANCELLED, speedBytesPerSec = 0L)
            } else it
        }
    }

    fun clearFinished() {
        val finishedIds = _tasks.value
            .filter {
                it.state == TransferState.COMPLETED ||
                    it.state == TransferState.CANCELLED ||
                    it.state == TransferState.FAILED
            }
            .map { it.id }
            .toSet()
        finishedIds.forEach { id ->
            runners.remove(id)
            jobs.remove(id)
            pauseFlags.remove(id)
        }
        _tasks.update { list -> list.filterNot { it.id in finishedIds } }
    }

    /**
     * Restores persisted transfer metadata from Room on service startup so
     * incomplete tasks remain visible in the queue history.
     */
    fun restoreTasks(persisted: List<TransferTask>) {
        if (persisted.isEmpty()) return
        _tasks.update { existing ->
            val existingIds = existing.mapTo(HashSet()) { it.id }
            val toAdd = persisted.filterNot { it.id in existingIds }.map { task ->
                when (task.state) {
                    TransferState.RUNNING,
                    TransferState.QUEUED,
                    TransferState.AWAITING_CONFLICT,
                    -> task.copy(state = TransferState.PAUSED, speedBytesPerSec = 0L)
                    else -> task
                }
            }
            existing + toAdd
        }
    }

    private fun registerAndLaunch(task: TransferTask, runner: suspend (TransferTask, Long) -> Unit) {
        runners[task.id] = runner
        _tasks.update { listOf(task) + it }
        onTaskChanged(task)
        launchTask(task, runner, 0L)
    }

    private fun launchTask(
        task: TransferTask,
        runner: suspend (TransferTask, Long) -> Unit,
        resumeOffset: Long,
    ) {
        jobs[task.id]?.cancel()
        val job = scope.launch {
            semaphore.withPermit {
                if (pauseFlags[task.id] == true) {
                    updateTask(task.id) { it.copy(state = TransferState.PAUSED) }
                    return@withPermit
                }
                updateTask(task.id) { it.copy(state = TransferState.RUNNING, error = null) }
                try {
                    runner(task, resumeOffset)
                    val latest = _tasks.value.firstOrNull { it.id == task.id }
                    if (latest != null && latest.state == TransferState.RUNNING) {
                        updateTask(task.id) {
                            it.copy(
                                state = TransferState.COMPLETED,
                                transferredBytes = if (it.totalBytes > 0L) it.totalBytes else it.transferredBytes,
                                speedBytesPerSec = 0L,
                            )
                        }
                    }
                } catch (_: PauseSignal) {
                    updateTask(task.id) { it.copy(state = TransferState.PAUSED, speedBytesPerSec = 0L) }
                } catch (_: CancellationException) {
                    updateTask(task.id) {
                        if (it.state == TransferState.PAUSED) it
                        else it.copy(state = TransferState.CANCELLED, speedBytesPerSec = 0L)
                    }
                } catch (t: Throwable) {
                    updateTask(task.id) {
                        it.copy(
                            state = TransferState.FAILED,
                            speedBytesPerSec = 0L,
                            error = t.message ?: t::class.simpleName ?: "Transfer failed",
                        )
                    }
                } finally {
                    jobs.remove(task.id)
                }
            }
        }
        jobs[task.id] = job
    }

    private suspend fun resolveConflictPath(
        task: TransferTask,
        destClient: SftpClient,
        destPath: String,
        policy: ConflictPolicy,
    ): String? {
        if (policy == ConflictPolicy.OVERWRITE) return destPath
        if (!destClient.exists(destPath)) return destPath
        val effectivePolicy = if (policy == ConflictPolicy.ASK && onConflict != null) {
            updateTask(task.id) { it.copy(state = TransferState.AWAITING_CONFLICT, speedBytesPerSec = 0L) }
            try {
                onConflict.invoke(task, destPath)
            } finally {
                updateTask(task.id) {
                    if (it.state == TransferState.AWAITING_CONFLICT) it.copy(state = TransferState.RUNNING) else it
                }
            }
        } else {
            policy
        }
        return when (effectivePolicy) {
            ConflictPolicy.SKIP -> null
            ConflictPolicy.KEEP_BOTH -> {
                val parent = PathUtils.parent(destPath)
                val name = PathUtils.name(destPath)
                val siblings = runCatching { destClient.list(parent).map { it.name }.toSet() }
                    .getOrDefault(emptySet())
                val unique = PathUtils.uniqueSiblingName(name, siblings)
                PathUtils.join(parent, unique)
            }
            ConflictPolicy.ASK, ConflictPolicy.OVERWRITE -> destPath
        }
    }

    private fun emitProgress(taskId: String, bytesDone: Long, total: Long, startMs: Long, startOffset: Long) {
        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        val deltaBytes = (bytesDone - startOffset).coerceAtLeast(0L)
        val speed = (deltaBytes * 1000L) / elapsedMs
        updateTask(taskId) {
            it.copy(
                transferredBytes = bytesDone,
                totalBytes = if (total > 0L) total else it.totalBytes,
                speedBytesPerSec = speed,
                updatedAtMs = System.currentTimeMillis(),
            )
        }
    }

    private fun updateTask(taskId: String, transform: (TransferTask) -> TransferTask) {
        var updated: TransferTask? = null
        _tasks.update { list ->
            list.map { item ->
                if (item.id == taskId) {
                    transform(item).also { updated = it }
                } else item
            }
        }
        updated?.let(onTaskChanged)
    }

    private fun skipFully(input: InputStream, bytes: Long) {
        var remaining = bytes
        val sink = ByteArray(8192)
        while (remaining > 0L) {
            val n = input.read(sink, 0, minOf(sink.size.toLong(), remaining).toInt())
            if (n < 0) break
            remaining -= n
        }
    }

    private class PauseSignal : RuntimeException()

    companion object {
        private const val PIPE_BUFFER_BYTES = 128 * 1024
    }
}
