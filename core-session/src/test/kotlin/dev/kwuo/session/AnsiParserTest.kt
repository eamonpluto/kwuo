package dev.kwuo.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnsiParserTest {
    @Test
    fun parsesBoldAndColorSpans() {
        val parsed = AnsiParser.parse("\u001B[1;32mOK\u001B[0m plain")
        assertEquals("OK plain", parsed.text)
        assertEquals(1, parsed.spans.size)
        val span = parsed.spans[0]
        assertEquals(0, span.start)
        assertEquals(2, span.end)
        assertTrue(span.style.bold)
        assertEquals(2, span.style.fgColorIndex)
    }

    @Test
    fun collapsesCarriageReturnProgressBars() {
        val parsed = AnsiParser.parse("5%\r50%\r100% done\n")
        assertEquals("100% done\n", parsed.text)
    }

    @Test
    fun stripsNonSgrEscapesWithoutCorruptingText() {
        val parsed = AnsiParser.parse("\u001B7\u001B[24;0f\u001B[31mError\u001B[0m\u001B8")
        assertEquals("Error", parsed.text)
        assertEquals(1, parsed.spans.size)
        assertEquals(1, parsed.spans[0].style.fgColorIndex)
    }
}
