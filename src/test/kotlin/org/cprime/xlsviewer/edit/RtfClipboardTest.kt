package org.cprime.xlsviewer.edit

import org.cprime.xlsviewer.model.BorderKind
import org.cprime.xlsviewer.model.BorderSide
import org.cprime.xlsviewer.model.Borders
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.FontModel
import org.cprime.xlsviewer.model.HAlign
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RtfClipboardTest {

    private val bordered = CellStyleModel(
        index = 0,
        font = FontModel("Courier New", 12f, bold = true, italic = true, color = 0xFFFF0000.toInt()),
        fillColor = 0xFFFFFF00.toInt(),
        borders = Borders(
            left = BorderSide(BorderKind.THIN, 0xFF000000.toInt()),
            right = BorderSide(BorderKind.THIN, 0xFF000000.toInt()),
            top = BorderSide(BorderKind.MEDIUM, 0xFF000000.toInt()),
            bottom = BorderSide(BorderKind.THIN, 0xFF000000.toInt()),
        ),
        hAlign = HAlign.CENTER,
        dataFormat = "0.00",
    )

    @Test
    fun `writes a table with the formatting of every cell`() {
        val block = ClipboardBlock(
            "id",
            listOf(
                listOf(
                    ClipboardCell("1.50", CellKind.NUMBER, numeric = 1.5, styleIndex = 0),
                    ClipboardCell("plain", CellKind.TEXT),
                ),
            ),
            styles = listOf(bordered),
        )

        val rtf = RtfClipboard.document(block)

        assertTrue(rtf.startsWith("{\\rtf1"), rtf)
        assertTrue(rtf.contains("{\\fonttbl"), rtf)
        assertTrue(rtf.contains("Courier New;"), rtf)
        assertTrue(rtf.contains("{\\colortbl;"), rtf)
        assertTrue(rtf.contains("\\trowd"), rtf)
        assertTrue(rtf.contains("\\cellx2400") && rtf.contains("\\cellx4800"), rtf)
        assertTrue(rtf.contains("\\clcbpat"), "the fill is a cell background")
        assertTrue(rtf.contains("\\clbrdrt\\brdrs\\brdrw45"), "medium border")
        assertTrue(rtf.contains("\\clbrdrb\\brdrs\\brdrw15"), "thin border")
        assertTrue(rtf.contains("\\qc"), "horizontal alignment")
        assertTrue(rtf.contains("\\b") && rtf.contains("\\i"), rtf)
        assertTrue(rtf.contains("\\cf"), "font colour")
        assertTrue(rtf.contains(" 1.50\\cell"), rtf)
        assertTrue(rtf.contains(" plain\\cell"), rtf)
        assertTrue(rtf.endsWith("}"), rtf)
    }

    @Test
    fun `a cell without borders emits no border tokens`() {
        val block = ClipboardBlock(
            "id",
            listOf(listOf(ClipboardCell("plain", CellKind.TEXT, styleIndex = 0))),
            styles = listOf(CellStyleModel(0, FontModel("Arial", 10f))),
        )

        val rtf = RtfClipboard.document(block)

        assertFalse(rtf.contains("\\clbrdr"), rtf)
        assertFalse(rtf.contains("\\brdrnil"), "LibreOffice turns \\brdrnil into a hairline")
    }

    @Test
    fun `a value that does not read back as a number is written as a plain decimal`() {
        val block = ClipboardBlock(
            "id",
            listOf(
                listOf(
                    ClipboardCell("1 234,50 в‚Ѕ", CellKind.NUMBER, numeric = 1234.5),
                    ClipboardCell("1 234,50", CellKind.NUMBER, numeric = 1234.5),
                ),
            ),
        )

        val rtf = RtfClipboard.document(block)

        assertTrue(rtf.contains(" 1234.5\\cell"), rtf)
        assertTrue(rtf.contains(" 1 234,50\\cell"), "the displayed grouped number is kept")
    }

    @Test
    fun `escapes rtf syntax and non ascii text`() {
        val block = ClipboardBlock(
            "id",
            listOf(listOf(ClipboardCell("a\\b{c}d\nРїСЂРёРІРµС‚", CellKind.TEXT))),
        )

        val rtf = RtfClipboard.document(block)

        assertTrue(rtf.contains("a\\\\b\\{c\\}d\\line "), rtf)
        assertTrue(rtf.contains("\\u").and(rtf.contains("?")), "non-ASCII text uses \\u escapes")
    }

    @Test
    fun `empty cells still produce one column`() {
        val block = ClipboardBlock(
            "id",
            listOf(listOf(ClipboardCell("", CellKind.BLANK), ClipboardCell("", CellKind.BLANK))),
        )

        val rtf = RtfClipboard.document(block)

        assertEquals(1, Regex("\\\\trowd").findAll(rtf).count())
        assertEquals(2, Regex("\\\\cellx").findAll(rtf).count())
        assertEquals(2, Regex("\\\\cell(?!x)").findAll(rtf).count(), "two cells and the row end")
    }
}
