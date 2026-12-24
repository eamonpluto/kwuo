package dev.kwuo.app

import android.content.Context
import dev.kwuo.session.BlockStatus
import dev.kwuo.session.CommandBlock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PersistedSession(
    val cwd: String,
    val blocks: List<CommandBlock>,
)

/**
 * Lightweight local persistence for session blocks and working directory.
 * Writes atomically via a temp file so partial writes cannot corrupt history.
 */
class SessionStore(context: Context) {
    private val file = File(context.filesDir, "kwuo-session.json")
    private val tmpFile = File(context.filesDir, "kwuo-session.json.tmp")
    private val defaultCwd = context.filesDir.absolutePath

    fun load(): PersistedSession {
        if (!file.exists()) {
            return defaultSession()
        }
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val cwd = root.optString("cwd", defaultCwd).ifBlank { defaultCwd }
            val arr = root.optJSONArray("blocks") ?: JSONArray()
            val blocks = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val statusName = obj.optString("status", BlockStatus.SUCCEEDED.name)
                    val status = runCatching { BlockStatus.valueOf(statusName) }
                        .getOrDefault(BlockStatus.SUCCEEDED)
                    // Commands that were still running before process death become STOPPED.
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
            if (blocks.isEmpty()) defaultSession(cwd) else PersistedSession(cwd, blocks)
        }.getOrElse {
            defaultSession()
        }
    }

    fun save(cwd: String, blocks: List<CommandBlock>) {
        runCatching {
            val arr = JSONArray()
            // Keep the most recent 200 blocks to bound disk usage.
            blocks.takeLast(200).forEach { b ->
                arr.put(
                    JSONObject().apply {
                        put("id", b.id)
                        put("command", b.command)
                        put("cwd", b.cwd)
                        put("output", b.output)
                        put("status", b.status.name)
                        if (b.exitCode != null) put("exitCode", b.exitCode) else put("exitCode", JSONObject.NULL)
                        put("isPinned", b.isPinned)
                        put("isCollapsed", b.isCollapsed)
                        put("timestampMs", b.timestampMs)
                    }
                )
            }
            val root = JSONObject().apply {
                put("version", 1)
                put("cwd", cwd)
                put("blocks", arr)
            }
            tmpFile.writeText(root.toString(), Charsets.UTF_8)
            if (!tmpFile.renameTo(file)) {
                tmpFile.copyTo(file, overwrite = true)
                tmpFile.delete()
            }
        }
    }

    private fun defaultSession(cwd: String = defaultCwd): PersistedSession = PersistedSession(
        cwd = cwd,
        blocks = listOf(
            CommandBlock(
                id = "welcome",
                command = "kwuo",
                cwd = cwd,
                output = "Welcome to Kwuo. Ask in plain words or switch to ⌘ for shell commands.",
                status = BlockStatus.SUCCEEDED,
                exitCode = 0,
            )
        ),
    )
}
