package com.nativepy.fridainjector

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.BufferedReader
import java.io.Reader

class ShellReadTest {
    /** Serves [text], then fails if anything reads further: stands in for libadb's hang after the close. */
    private fun reader(text: String) = BufferedReader(object : Reader() {
        var i = 0
        override fun read(buf: CharArray, off: Int, len: Int): Int {
            check(i < text.length) { "read past the marker" }
            val n = minOf(len, text.length - i)
            text.toCharArray(i, i + n).copyInto(buf, off); i += n; return n
        }
        override fun close() {}
    }, 1)

    @Test fun stopsAtMarker() = assertEquals("shell\n", readToMarker(reader("shell\n$SHELL_END\n")))
    @Test fun handlesCrLfAndMultiline() = assertEquals("a\nb\n", readToMarker(reader("a\r\nb\r\n$SHELL_END\r\n")))
    @Test fun keepsOutputWithoutTrailingNewline() = assertEquals("OK", readToMarker(reader("OK$SHELL_END\n")))
    @Test fun emptyOutput() = assertEquals("", readToMarker(reader("$SHELL_END\n")))
}
