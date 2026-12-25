package dev.kwuo.app

import android.content.Context
import dev.kwuo.session.BlockStatus
import dev.kwuo.session.CommandBlock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PersistedSession(
    val id: String = "s-1",
    val title: String = "Shell 1",
    val cwd: String,
    val blocks: List<CommandBlock>,
)

/**
 * Room/FTS4-backed persistence for multi-tab session history and working directories.
 * Supports 10,000+ blocks per tab and automatically migrates legacy kwuo-session.json once.
 */
class SessionStore(context: Context) {
    private val db = KwuoDatabase.getInstance(context)
    private val dao = db.dao()
    private val legacyFile = File(context.filesDir, "kwuo-session.json")
    private val defaultCwd = context.filesDir.absolutePath

    fun loadAllSessions(): List<PersistedSession> {
        migrateLegacyJsonIfNeeded()
        val sessions = dao.getAllSessions()
        if (sessions.isEmpty()) {
            val initial = defaultSession()
            saveSession(initial.id, initial.title, initial.cwd, initial.blocks, sortOrder = 0)
            return listOf(initial)
        }
        return sessions.map { s ->
            val rawBlocks = dao.getBlocksForSession(s.id, MAX_BLOCKS_PER_SESSION)
            val blocks = rawBlocks.map { it.toDomain() }
            PersistedSession(
                id = s.id,
                title = s.title,
                cwd = s.cwd.ifBlank { defaultCwd },
                blocks = if (blocks.isEmpty()) listOf(welcomeBlock(s.cwd.ifBlank { defaultCwd }, s.id)) else blocks,
            )
        }
    }

    /** Backwards-compatible single-session loader. */
    fun load(): PersistedSession = loadAllSessions().first()

    /** Backwards-compatible save targeting default tab s-1. */
    fun save(cwd: String, blocks: List<CommandBlock>) {
        saveSession("s-1", "Shell 1", cwd, blocks, sortOrder = 0)
    }

    fun saveSession(
        sessionId: String,
        title: String,
        cwd: String,
        blocks: List<CommandBlock>,
        sortOrder: Int = 0,
    ) {
        runCatching {
            val bounded = blocks.takeLast(MAX_BLOCKS_PER_SESSION)
            dao.upsertSession(
                SessionEntity(
                    id = sessionId,
                    title = title,
                    cwd = cwd,
                    sortOrder = sortOrder,
                    updatedAtMs = System.currentTimeMillis(),
                )
            )
            val entities = bounded.mapIndexed { idx, b ->
                val storedOutput = if (b.output.length > MAX_OUTPUT_CHARS_PERSISTED) {
                    b.output.takeLast(MAX_OUTPUT_CHARS_PERSISTED)
                } else {
                    b.output
                }
                CommandBlockEntity(
                    id = "${sessionId}:${b.id}",
                    sessionId = sessionId,
                    command = b.command,
                    cwd = b.cwd,
                    output = storedOutput,
                    status = b.status.name,
                    exitCode = b.exitCode,
                    isPinned = b.isPinned,
                    isCollapsed = b.isCollapsed,
                    timestampMs = b.timestampMs,
                    sortIndex = idx,
                )
            }
            db.runInTransaction {
                dao.deleteAllBlocksForSession(sessionId)
                if (entities.isNotEmpty()) {
                    dao.upsertBlocks(entities)
                }
            }
        }
    }

    fun deleteSession(sessionId: String) {
        runCatching {
            db.runInTransaction {
                dao.deleteAllBlocksForSession(sessionId)
                dao.deleteSession(sessionId)
            }
        }
    }

    fun clearUnpinned(sessionId: String) {
        runCatching {
            dao.deleteUnpinnedBlocksForSession(sessionId)
        }
    }

    /**
     * Full-text search via Room FTS4 over command and output text for the given tab.
     */
    fun searchBlocks(sessionId: String, query: String, limit: Int = 500): List<CommandBlock> {
        val tokens = query
            .trim()
            .split(Regex("\\s+"))
            .map { it.replace(Regex("[^A-Za-z0-9_./:-]"), "") }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val ftsQuery = tokens.joinToString(" ") { "\"$it\"*" }
        return runCatching {
            dao.searchBlocksFts(sessionId, ftsQuery, limit).map { it.toDomain() }
        }.getOrDefault(emptyList())
    }

    private fun migrateLegacyJsonIfNeeded() {
        if (!legacyFile.exists() || dao.countSessions() > 0) return
        runCatching {
            val root = JSONObject(legacyFile.readText(Charsets.UTF_8))
            val cwd = root.optString("cwd", defaultCwd).ifBlank { defaultCwd }
            val arr = root.optJSONArray("blocks") ?: JSONArray()
            val blocks = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val statusName = obj.optString("status", BlockStatus.SUCCEEDED.name)
                    val status = runCatching { BlockStatus.valueOf(statusName) }
                        .getOrDefault(BlockStatus.SUCCEEDED)
                    val normalizedStatus = if (status == BlockStatus.RUNNING) BlockStatus.STOPPED else status
                    add(
                        CommandBlock(
                            id = obj.getString("id"),
                            command = obj.getString("command"),
                            cwd = obj.optString("cwd", cwd),
                            output = obj.optString("output", ""),
                            status = normalizedStatus,
                            exitCode = if (obj.has("exitCode") && !obj.isNull("exitCode")) obj.getInt("exitCode") else null,
                            isPinned = obj.optBoolean("isPinned", false),
                            isCollapsed = obj.optBoolean("isCollapsed", false),
                            timestampMs = obj.optLong("timestampMs", 0L),
                        )
                    )
                }
            }
            val finalBlocks = if (blocks.isEmpty()) listOf(welcomeBlock(cwd, "s-1")) else blocks
            saveSession("s-1", "Shell 1", cwd, finalBlocks, sortOrder = 0)
            val migratedBackup = File(legacyFile.parentFile, "kwuo-session.json.migrated")
            if (!legacyFile.renameTo(migratedBackup)) {
                legacyFile.copyTo(migratedBackup, overwrite = true)
                legacyFile.delete()
            }
        }
    }

    private fun CommandBlockEntity.toDomain(): CommandBlock {
        val rawStatus = runCatching { BlockStatus.valueOf(status) }.getOrDefault(BlockStatus.SUCCEEDED)
        val normalizedStatus = if (rawStatus == BlockStatus.RUNNING) BlockStatus.STOPPED else rawStatus
        val localId = id.substringAfter(':', id)
        return CommandBlock(
            id = localId,
            command = command,
            cwd = cwd,
            output = output,
            status = normalizedStatus,
            exitCode = exitCode,
            isPinned = isPinned,
            isCollapsed = isCollapsed,
            timestampMs = timestampMs,
        )
    }

    private fun welcomeBlock(cwd: String, suffix: String): CommandBlock = CommandBlock(
        id = "welcome-$suffix",
        command = "kwuo",
        cwd = cwd,
        output = "Welcome to Kwuo. Ask in plain words or switch to ⌘ for shell commands.",
        status = BlockStatus.SUCCEEDED,
        exitCode = 0,
    )

    private fun defaultSession(cwd: String = defaultCwd): PersistedSession = PersistedSession(
        id = "s-1",
        title = "Shell 1",
        cwd = cwd,
        blocks = listOf(welcomeBlock(cwd, "s-1")),
    )

    companion object {
        const val MAX_BLOCKS_PER_SESSION = 10_000
        const val MAX_OUTPUT_CHARS_PERSISTED = 256 * 1024
    }
}
