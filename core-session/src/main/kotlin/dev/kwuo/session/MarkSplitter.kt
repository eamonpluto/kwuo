package dev.kwuo.session

/** Splits a PTY stream into terminal output and trusted Kwuo marks. Feed chunks in order. */
class MarkSplitter(private val nonce: String, private val maxMark: Int = 256 * 1024) {
    sealed interface Event {
        class Output(val bytes: ByteArray) : Event
        data class Mark(val fields: List<String>) : Event
    }

    private var pending = ByteArray(0)

    fun feed(chunk: ByteArray): List<Event> {
        // ISO-8859-1 maps bytes 1:1, so split UTF-8 characters survive.
        val s = String(pending + chunk, Charsets.ISO_8859_1)
        val events = mutableListOf<Event>()
        var emitted = 0
        var from = 0
        fun output(end: Int) {
            if (end > emitted) events += Event.Output(s.substring(emitted, end).toByteArray(Charsets.ISO_8859_1))
            emitted = end
        }
        while (true) {
            val start = s.indexOf('\u001b', from)
            if (start < 0) {
                output(s.length)
                break
            }
            val rest = s.substring(start, minOf(start + 7, s.length))
            val ours = listOf("\u001b]133;", "\u001b]7777;")
            if (ours.none { it.startsWith(rest) || rest.startsWith(it) }) {
                from = start + 1
                continue
            }
            val end = s.indexOf('\u0007', start)
            if (end < 0) {
                if (s.length - start > maxMark) {
                    from = start + 1
                    continue
                }
                output(start)
                break   // incomplete: wait for more
            }
            val f = s.substring(start + 2, end).split(';')
            val trusted = if (f[0] == "133") f.last() == "k=$nonce" else f.getOrNull(1) == nonce
            if (trusted) {
                output(start)
                events += Event.Mark(f)
                emitted = end + 1
            }
            from = end + 1
        }
        pending = s.substring(emitted).toByteArray(Charsets.ISO_8859_1)
        return events
    }

    fun flush(): List<Event> {
        if (pending.isEmpty()) return emptyList()
        val tail = pending
        pending = ByteArray(0)
        return listOf(Event.Output(tail))
    }
}
