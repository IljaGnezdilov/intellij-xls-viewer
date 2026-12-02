package org.cprime.xlsviewer.edit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TsvCodecTest {

    @Test
    fun `encodes and decodes rectangular rows`() {
        val rows = listOf(listOf("a", "b"), listOf("1", "2"))
        val text = TsvCodec.encode(rows)
        assertEquals("a\tb\r\n1\t2", text)
        assertEquals(rows, TsvCodec.decode(text))
    }

    @Test
    fun `quotes tabs, line breaks and quotes`() {
        val rows = listOf(listOf("a\tb", "line1\nline2", "say \"hi\""))
        val text = TsvCodec.encode(rows)
        assertEquals(rows, TsvCodec.decode(text))
    }

    @Test
    fun `drops the trailing line break of excel`() {
        assertEquals(listOf(listOf("a", "b")), TsvCodec.decode("a\tb\r\n"))
        assertEquals(listOf(listOf("a")), TsvCodec.decode("a\n"))
    }

    @Test
    fun `keeps empty cells on both sides`() {
        assertEquals(listOf(listOf("", "x", "")), TsvCodec.decode("\tx\t"))
        assertEquals(listOf(listOf(""), listOf("x")), TsvCodec.decode("\r\nx"))
    }

    @Test
    fun `decodes an empty text into no rows`() {
        assertEquals(emptyList<List<String>>(), TsvCodec.decode(""))
    }

    @Test
    fun `round trips a block with empty and special values`() {
        val rows = listOf(
            listOf("", "  ", "a\"b"),
            listOf("line\r\nbreak", "\t", ""),
        )
        assertEquals(rows, TsvCodec.decode(TsvCodec.encode(rows)))
    }
}
