package org.cprime.xlsviewer.edit

import org.cprime.xlsviewer.model.CellKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ClipboardBlockTest {

    @Test
    fun `round trips a block through the codec`() {
        val block = ClipboardBlock(
            workbookId = "workbook-1",
            rows = listOf(
                listOf(
                    ClipboardCell("42", CellKind.NUMBER, numeric = 42.0, styleId = 3),
                    ClipboardCell("text", CellKind.TEXT),
                ),
                listOf(
                    ClipboardCell(
                        "01.12.2026",
                        CellKind.DATE,
                        numeric = 46387.0,
                        styleId = 4,
                        formatOverride = "dd.MM.yyyy",
                    ),
                    ClipboardCell("", CellKind.BLANK),
                ),
            ),
            date1904 = true,
        )

        val decoded = ClipboardBlockCodec.decode(ClipboardBlockCodec.encode(block))!!

        assertEquals(block, decoded)
        assertEquals(2, decoded.rowCount)
        assertEquals(2, decoded.colCount)
        assertEquals(4, decoded.cellCount)
    }

    @Test
    fun `escapes separators and line breaks inside a value`() {
        val value = "a\tb\nc\rd\\e\u0001f"
        val block = ClipboardBlock("id", listOf(listOf(ClipboardCell(value, CellKind.TEXT))))

        assertEquals(block, ClipboardBlockCodec.decode(ClipboardBlockCodec.encode(block)))
    }

    @Test
    fun `round trips an empty workbook id and a multiline block`() {
        val block = ClipboardBlock(
            workbookId = null,
            rows = listOf(
                listOf(ClipboardCell("one", CellKind.TEXT)),
                listOf(ClipboardCell("two", CellKind.TEXT)),
            ),
        )

        assertEquals(block, ClipboardBlockCodec.decode(ClipboardBlockCodec.encode(block)))
    }

    @Test
    fun `rejects a broken payload`() {
        assertNull(ClipboardBlockCodec.decode(""))
        assertNull(ClipboardBlockCodec.decode("not a block"))
        assertNull(ClipboardBlockCodec.decode("v1\tid"))
        assertNull(ClipboardBlockCodec.decode("v1\tid\t0\nBROKEN"))
        assertNull(ClipboardBlockCodec.decode("v1\tid\t0\nUNKNOWN\t\t0\t\tvalue"))
    }
}
