package org.cprime.xlsviewer.edit

import org.cprime.xlsviewer.model.BorderKind
import org.cprime.xlsviewer.model.BorderSide
import org.cprime.xlsviewer.model.Borders
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.FontModel
import org.cprime.xlsviewer.model.HAlign
import org.cprime.xlsviewer.model.VAlign
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ClipboardBlockTest {

    private val style = CellStyleModel(
        index = 0,
        font = FontModel(
            name = "Courier New",
            sizePt = 12.5f,
            bold = true,
            italic = true,
            underline = true,
            strikeout = true,
            color = 0xFF112233.toInt(),
        ),
        fillColor = 0xFFAABBCC.toInt(),
        borders = Borders(
            left = BorderSide(BorderKind.THIN, 0xFF000000.toInt()),
            right = BorderSide.NONE,
            top = BorderSide(BorderKind.DOUBLE, 0),
            bottom = BorderSide(BorderKind.DOTTED, 0xFF00FF00.toInt()),
        ),
        hAlign = HAlign.CENTER,
        vAlign = VAlign.TOP,
        indent = 2,
        wrap = true,
        shrinkToFit = true,
        rotation = 45,
        dataFormat = "dd.MM.yyyy",
    )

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
        assertFalse(decoded.hasStyles)
    }

    @Test
    fun `round trips the portable styles of a block`() {
        val block = ClipboardBlock(
            workbookId = "workbook-1",
            rows = listOf(
                listOf(
                    ClipboardCell("42", CellKind.NUMBER, numeric = 42.0, styleId = 9, styleIndex = 0),
                    ClipboardCell("plain", CellKind.TEXT),
                ),
            ),
            styles = listOf(style),
        )

        val decoded = ClipboardBlockCodec.decode(ClipboardBlockCodec.encode(block))!!

        assertEquals(block, decoded)
        assertTrue(decoded.hasStyles)
        assertEquals(style, decoded.styles.single())
        assertEquals(style, decoded.styleOf(decoded.rows[0][0]))
        assertNull(decoded.styleOf(decoded.rows[0][1]))
    }

    @Test
    fun `decodes a version 1 payload as a block without styles`() {
        val decoded = ClipboardBlockCodec.decode("v1\tworkbook-1\t0\nTEXT\t\t3\t\tvalue")!!

        assertEquals("workbook-1", decoded.workbookId)
        assertEquals(0, decoded.styles.size)
        assertEquals(-1, decoded.rows[0][0].styleIndex)
        assertEquals("value", decoded.rows[0][0].text)
    }

    @Test
    fun `escapes separators and line breaks inside a value`() {
        val value = "a\tb\nc\rd\\e\u0001f"
        val block = ClipboardBlock("id", listOf(listOf(ClipboardCell(value, CellKind.TEXT))))

        assertEquals(block, ClipboardBlockCodec.decode(ClipboardBlockCodec.encode(block)))
    }

    @Test
    fun `escapes separators inside a font name and a number format`() {
        val escaped = style.copy(
            font = style.font.copy(name = "Od\td\\ball"),
            dataFormat = "0.00;\t\"neg\"",
        )
        val block = ClipboardBlock(
            "id",
            listOf(listOf(ClipboardCell("1", CellKind.NUMBER, 1.0, styleIndex = 0))),
            styles = listOf(escaped),
        )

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
        assertNull(ClipboardBlockCodec.decode("v2\tid\t0\t0\nBROKEN"))
        assertNull(ClipboardBlockCodec.decode("v2\tid\t0\t1\nBROKEN\t1\t1\t1\t1\t\t\t1\t1\t1\t1\t1\t1\t1\t1\t1\t1\t1\t1\t1\t1\nTEXT\t\t0\t\t0\tx"))
        // a style reference outside the style table
        assertNull(ClipboardBlockCodec.decode("v2\tid\t0\t0\nTEXT\t\t0\t\t5\tx"))
        // more styles announced than encoded
        assertNull(ClipboardBlockCodec.decode("v2\tid\t0\t2\nTEXT\t\t0\t\t-1\tx"))
    }
}
