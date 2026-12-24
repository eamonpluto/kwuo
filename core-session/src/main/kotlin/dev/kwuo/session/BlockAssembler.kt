package dev.kwuo.session

import java.util.Base64

enum class BlockStatus {
    RUNNING,
    SUCCEEDED,
    FAILED,
    STOPPED,
    LIVE,
}

data class CommandBlock(
    val id: String,
    val command: String,
    val cwd: String,
    val output: String,
    val status: BlockStatus,
    val exitCode: Int? = null,
    val isPinned: Boolean = false,
    val isCollapsed: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * State machine implementing SPEC §8.3:
 * PROMPT --C--> RUNNING --D--> PROMPT
 */
class BlockAssembler(
    private val initialCwd: String = "~",
    private val idFactory: (Int) -> String = { "block-$it" },
) {
    enum class State { PROMPT, RUNNING }

    var state: State = State.PROMPT
        private set

    var cwd: String = initialCwd
        private set

    var envSnapshot: String? = null
        private set

    private var counter = 0
    private var pendingCommand: String = ""
    private var currentOutput = StringBuilder()
    private val completed = mutableListOf<CommandBlock>()

    fun onEvent(event: MarkSplitter.Event) {
        when (event) {
            is MarkSplitter.Event.Output -> {
                if (state == State.RUNNING) {
                    currentOutput.append(event.bytes.toString(Charsets.UTF_8))
                }
            }
            is MarkSplitter.Event.Mark -> handleMark(event.fields)
        }
    }

    private fun handleMark(fields: List<String>) {
        when (fields.firstOrNull()) {
            "133" -> when (fields.getOrNull(1)) {
                "A" -> {
                    state = State.PROMPT
                }
                "B" -> {
                    state = State.PROMPT
                }
                "C" -> {
                    state = State.RUNNING
                    currentOutput.setLength(0)
                }
                "D" -> {
                    val exitCode = fields.getOrNull(2)?.toIntOrNull()
                    if (state == State.RUNNING || pendingCommand.isNotEmpty() || currentOutput.isNotEmpty()) {
                        counter += 1
                        val status = when {
                            exitCode == null -> BlockStatus.STOPPED
                            exitCode == 0 -> BlockStatus.SUCCEEDED
                            exitCode == 130 || exitCode == 143 -> BlockStatus.STOPPED
                            else -> BlockStatus.FAILED
                        }
                        completed += CommandBlock(
                            id = idFactory(counter),
                            command = pendingCommand.ifBlank { "(command)" },
                            cwd = cwd,
                            output = currentOutput.toString(),
                            status = status,
                            exitCode = exitCode,
                            isCollapsed = status == BlockStatus.SUCCEEDED && currentOutput.lines().size > 40,
                        )
                    }
                    pendingCommand = ""
                    currentOutput.setLength(0)
                    state = State.PROMPT
                }
            }
            "7777" -> {
                val kind = fields.getOrNull(2)
                val b64 = fields.getOrNull(3) ?: return
                val decoded = runCatching {
                    String(Base64.getDecoder().decode(b64), Charsets.UTF_8)
                }.getOrNull() ?: return
                when (kind) {
                    "cwd" -> cwd = decoded
                    "cmd" -> pendingCommand = decoded.trimEnd('\r', '\n')
                    "env" -> envSnapshot = decoded
                }
            }
        }
    }

    fun blocks(): List<CommandBlock> = completed.toList()

    fun activeBlock(): CommandBlock? {
        if (state != State.RUNNING) return null
        return CommandBlock(
            id = "active",
            command = pendingCommand.ifBlank { "(running)" },
            cwd = cwd,
            output = currentOutput.toString(),
            status = BlockStatus.RUNNING,
        )
    }
}
