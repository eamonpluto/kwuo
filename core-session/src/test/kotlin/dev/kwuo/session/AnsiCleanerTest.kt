package dev.kwuo.session

import org.junit.Assert.assertEquals
import org.junit.Test

class AnsiCleanerTest {
    @Test
    fun stripsAptProgressAndColorEscapes() {
        val raw = "\u001B7\u001B[24;0f\u001B[42m\u001B[30mProgress: [ 92%]\u001B[49m\u001B[39m [###...]\u001B8"
        assertEquals("Progress: [ 92%] [###...]", AnsiCleaner.clean(raw))
    }

    @Test
    fun stripsScrollRegionAndErrors() {
        val raw = "\u001B7\u001B[0;24r\u001B8\u001B[1A\u001B[J\u001B[1;33mW: \u001B[0mCould not open file\n\u001B[1;31mE: \u001B[0mDirectory missing\u001B[0m"
        assertEquals("W: Could not open file\nE: Directory missing", AnsiCleaner.clean(raw))
    }

    @Test
    fun collapsesCarriageReturnProgressLines() {
        val raw = "Reading package lists... 0%\rReading package lists... 100%\rReading package lists... Done\n"
        assertEquals("Reading package lists... Done\n", AnsiCleaner.clean(raw))
    }

    @Test
    fun preservesNormalMultilineOutputWithCrlf() {
        val raw = "Python 3.14.11\r\nDone\r\n"
        assertEquals("Python 3.14.11\nDone\n", AnsiCleaner.clean(raw))
    }
}
