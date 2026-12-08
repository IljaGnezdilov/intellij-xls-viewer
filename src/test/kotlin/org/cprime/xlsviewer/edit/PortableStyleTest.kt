package org.cprime.xlsviewer.edit

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.cprime.xlsviewer.model.BorderKind
import org.cprime.xlsviewer.model.BorderSide
import org.cprime.xlsviewer.model.Borders
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.FontModel
import org.cprime.xlsviewer.model.HAlign
import org.cprime.xlsviewer.model.VAlign
import org.cprime.xlsviewer.parse.WorkbookParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Writes a style that was copied from another workbook into both containers. The description only
 * covers what the viewer models, so the test checks exactly those parts, and that two cells with
 * the same appearance share one XF record.
 */
class PortableStyleTest {

    private val style = CellStyleModel(
        index = 0,
        font = FontModel(
            name = "Courier New",
            sizePt = 13f,
            bold = true,
            italic = true,
            underline = true,
            strikeout = true,
            color = 0xFF0000FF.toInt(),
        ),
        fillColor = 0xFFFF0000.toInt(),
        borders = Borders(
            left = BorderSide(BorderKind.THIN, 0),
            right = BorderSide(BorderKind.MEDIUM, 0),
            top = BorderSide(BorderKind.DOUBLE, 0),
            bottom = BorderSide(BorderKind.DOTTED, 0),
        ),
        hAlign = HAlign.CENTER,
        vAlign = VAlign.TOP,
        indent = 1,
        wrap = true,
        rotation = 30,
        dataFormat = "0.00",
    )

    @Test
    fun `writes the description into an xls workbook`() = check(build(xlsx = false))

    @Test
    fun `writes the description into an xlsx workbook`() = check(build(xlsx = true))

    private fun check(source: ByteArray) {
        val rendered = WorkbookWriter.render(
            source,
            listOf(
                WorkbookEdit.SetCellStyle(0, 0, 0, style),
                WorkbookEdit.SetCell(0, 0, 0, CellValue.Number(1.5)),
                WorkbookEdit.SetCellStyle(0, 0, 1, style),
                WorkbookEdit.SetCell(0, 0, 1, CellValue.Number(2.5)),
                // a cell that does not exist yet still gets the formatting
                WorkbookEdit.SetCellStyle(0, 3, 0, style),
            ),
            Locale.US,
        )

        val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
        val first = sheet.cell(0, 0)!!
        assertEquals(CellKind.NUMBER, first.kind)
        assertEquals("1.50", first.text)
        assertEquals("2.50", sheet.cell(0, 1)!!.text)
        assertEquals(first.styleId, sheet.cell(0, 1)!!.styleId, "equal appearances share one record")

        val written = sheet.styles[first.styleId]
        assertEquals("Courier New", written.font.name)
        assertEquals(13f, written.font.sizePt)
        assertTrue(written.font.bold)
        assertTrue(written.font.italic)
        assertTrue(written.font.underline)
        assertTrue(written.font.strikeout)
        assertEquals(0xFF0000FF.toInt(), written.font.color)
        assertEquals(0xFFFF0000.toInt(), written.fillColor)
        assertEquals(BorderKind.THIN, written.borders.left.kind)
        assertEquals(BorderKind.MEDIUM, written.borders.right.kind)
        assertEquals(BorderKind.DOUBLE, written.borders.top.kind)
        assertEquals(BorderKind.DOTTED, written.borders.bottom.kind)
        assertEquals(HAlign.CENTER, written.hAlign)
        assertEquals(VAlign.TOP, written.vAlign)
        assertEquals(1, written.indent)
        assertTrue(written.wrap)
        assertEquals(30, written.rotation)
        assertEquals("0.00", written.dataFormat)

        assertEquals(first.styleId, sheet.cell(3, 0)!!.styleId, "a formatted empty cell is created")
        assertEquals(CellKind.BLANK, sheet.cell(3, 0)!!.kind)

        assertEquals(
            styleCount(source) + 1,
            styleCount(rendered),
            "two cells with the same appearance add a single style record",
        )
    }

    private fun styleCount(bytes: ByteArray): Int = open(bytes).use { it.numCellStyles }

    private fun open(bytes: ByteArray): Workbook {
        val header = bytes.take(4).toByteArray()
        return if (header.size >= 4 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()) {
            XSSFWorkbook(ByteArrayInputStream(bytes))
        } else {
            HSSFWorkbook(ByteArrayInputStream(bytes))
        }
    }

    private fun build(xlsx: Boolean): ByteArray {
        val workbook: Workbook = if (xlsx) XSSFWorkbook() else HSSFWorkbook()
        return workbook.use {
            val sheet = it.createSheet("Data")
            sheet.createRow(0).createCell(0).setCellValue(1.0)
            ByteArrayOutputStream().use { output ->
                it.write(output)
                output.toByteArray()
            }
        }
    }
}
