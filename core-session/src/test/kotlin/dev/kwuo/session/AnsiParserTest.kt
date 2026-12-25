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

    @Test
    fun parses256ColorAndTrueColorForegroundAndBackground() {
        val parsed = AnsiParser.parse(
            "\u001B[38;5;208;48;5;236mwarn\u001B[0m " +
                "\u001B[38;2;255;128;0;48;2;10;20;30mrgb\u001B[39;49m plain"
        )
        assertEquals("warn rgb plain", parsed.text)
        assertEquals(2, parsed.spans.size)

        val s0 = parsed.spans[0].style
        assertEquals(208, s0.fgColorIndex)
        assertEquals(236, s0.bgColorIndex)

        val s1 = parsed.spans[1].style
        assertEquals(0xFF8000, s1.fgRgb)
        assertEquals(0x0A141E, s1.bgRgb)
    }

    @Test
    fun parsesStandardBrightBackgroundAndInverse() {
        val parsed = AnsiParser.parse("\u001B[41;7mALERT\u001B[27;102mOK\u001B[49m")
        assertEquals("ALERTOK", parsed.text)
        assertEquals(2, parsed.spans.size)
        assertEquals(1, parsed.spans[0].style.bgColorIndex)
        assertTrue(parsed.spans[0].style.inverse)
        assertEquals(10, parsed.spans[1].style.bgColorIndex)
        assertEquals(false, parsed.spans[1].style.inverse)
    }

    @Test
    fun convertsXterm256PaletteToRgb() {
        assertEquals(null, AnsiParser.xterm256ToRgb(5))
        assertEquals(0x000000, AnsiParser.xterm256ToRgb(16))
        assertEquals(0xFFFFFF, AnsiParser.xterm256ToRgb(231))
        assertEquals(0xFF8700, AnsiParser.xterm256ToRgb(208))
        assertEquals(0x303030, AnsiParser.xterm256ToRgb(236))
    }

    @Test
    fun handlesTruncatedExtendedColorsGracefully() {
        val parsed = AnsiParser.parse("\u001B[38;5mA\u001B[38;2;1;2mB\u001B[48mC")
        assertEquals("ABC", parsed.text)
    }
}
