package dev.kwuo.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MarkSplitterTest {

    private fun loadFixture(): ByteArray {
        val candidates = listOf(
            File("../tests/fixtures/session.bin"),
            File("tests/fixtures/session.bin"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate tests/fixtures/session.bin from ${File(".").absolutePath}")
        return file.readBytes()
    }

    @Test
    fun chunkSizesProduceIdenticalMarksAndBlocks() {
        val fixture = loadFixture()
        val baseline = runWithChunkSize(fixture, fixture.size)
        assertTrue(baseline.isNotEmpty(), "Expected at least one mark in session.bin")

        for (size in listOf(1, 2, 3, 7, 13, 64, 512)) {
            val result = runWithChunkSize(fixture, size)
            assertEquals(baseline, result, "Mismatch when feeding fixture in chunks of $size bytes")
        }
    }

    @Test
    fun rejectsSpoofedMarksWithWrongNonce() {
        val splitter = MarkSplitter(nonce = "test123")
        val spoof = "\u001b]133;D;0;k=wrong\u0007hello".toByteArray(Charsets.ISO_8859_1)
        val events = splitter.feed(spoof)
        assertTrue(events.none { it is MarkSplitter.Event.Mark }, "Spoofed mark should not be trusted")
        val output = events.filterIsInstance<MarkSplitter.Event.Output>()
            .joinToString("") { it.bytes.toString(Charsets.ISO_8859_1) }
        assertTrue(output.contains("hello"))
    }

    private fun runWithChunkSize(data: ByteArray, chunkSize: Int): List<List<String>> {
        val splitter = MarkSplitter(nonce = "test123")
        val marks = mutableListOf<List<String>>()
        var offset = 0
        while (offset < data.size) {
            val end = minOf(offset + chunkSize, data.size)
            val events = splitter.feed(data.copyOfRange(offset, end))
            events.filterIsInstance<MarkSplitter.Event.Mark>().forEach { marks += it.fields }
            offset = end
        }
        return marks
    }
}
