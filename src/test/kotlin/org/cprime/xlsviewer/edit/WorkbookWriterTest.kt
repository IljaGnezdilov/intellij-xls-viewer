package org.cprime.xlsviewer.edit

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.FillPatternType
import org.apache.poi.ss.usermodel.IndexedColors
import org.apache.poi.ss.usermodel.PaneType
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.ss.util.CellRangeAddress
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.parse.WorkbookParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

class WorkbookWriterTest {

    private enum class Format { XLS, XLSX }

    @Test
    fun `writes cell values, booleans and dates in both formats`() {
        for (format in Format.values()) {
            val source = build(format)
            val rendered = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.SetCell(0, 1, 1, CellValue.Text("changed")),
                    WorkbookEdit.SetCell(0, 1, 2, CellValue.Number(42.5)),
                    WorkbookEdit.SetCell(0, 1, 3, CellValue.BooleanValue(true)),
                    WorkbookEdit.SetCell(0, 1, 4, CellValue.DateValue(LocalDate.of(2026, 12, 1), "dd.MM.yyyy")),
                ),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            assertEquals("changed", sheet.cell(1, 1)!!.text)
            assertEquals(CellKind.NUMBER, sheet.cell(1, 2)!!.kind)
            assertEquals("42.5", sheet.cell(1, 2)!!.text)
            assertEquals(CellKind.BOOLEAN, sheet.cell(1, 3)!!.kind)
            assertEquals("TRUE", sheet.cell(1, 3)!!.text)
            assertEquals(CellKind.DATE, sheet.cell(1, 4)!!.kind)
            assertEquals("01.12.2026", sheet.cell(1, 4)!!.text)
            assertEquals("dd.MM.yyyy", sheet.styles[sheet.cell(1, 4)!!.styleId].dataFormat)
        }
    }

    @Test
    fun `inserts rows and shifts values, formulas and merged regions`() {
        for (format in Format.values()) {
            val source = buildRowFixture(format)
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.InsertRows(0, 1, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals("1", sheet.cell(0, 0)?.text)
            assertEquals(null, sheet.cell(1, 0))
            assertEquals("2", sheet.cell(2, 0)?.text)
            assertEquals("3", sheet.cell(3, 0)?.text)
            assertEquals("A1+A4", sheet.cell(0, 1)?.formula)
            assertEquals(CellRange(6, 0, 6, 1), sheet.regionAt(6, 0))
        }
    }

    @Test
    fun `deletes rows and shifts values, formulas and merged regions`() {
        for (format in Format.values()) {
            val source = buildRowFixture(format)
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.DeleteRows(0, 1, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals("1", sheet.cell(0, 0)?.text)
            assertEquals("3", sheet.cell(1, 0)?.text)
            assertEquals("A1+A2", sheet.cell(0, 1)?.formula)
            assertEquals(CellRange(4, 0, 4, 1), sheet.regionAt(4, 0))
        }
    }

    @Test
    fun `inserts columns and shifts values, formulas, widths and merges`() {
        for (format in Format.values()) {
            val source = buildColumnFixture(format)
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.InsertColumns(0, 1, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals("1", sheet.cell(0, 0)?.text)
            assertEquals(null, sheet.cell(0, 1))
            assertEquals("10", sheet.cell(0, 2)?.text)
            assertEquals("20", sheet.cell(0, 3)?.text)
            assertEquals("A1+D1", sheet.cell(0, 4)?.formula)
            assertEquals(CellRange(5, 0, 5, 2), sheet.regionAt(5, 0))
            assertFalse(sheet.isHiddenColumn(1))
            assertTrue(sheet.isHiddenColumn(2))
            assertTrue(abs(sheet.colWidths[1] - sheet.colWidths[2]) < 1f)
            assertTrue(sheet.colWidths[3] > sheet.colWidths[2])
        }
    }

    @Test
    fun `deletes columns and shifts values, formulas and widths`() {
        for (format in Format.values()) {
            val source = buildColumnFixture(format)
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.DeleteColumns(0, 1, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals("1", sheet.cell(0, 0)?.text)
            assertEquals("20", sheet.cell(0, 1)?.text)
            assertEquals("A1+B1", sheet.cell(0, 2)?.formula)
            assertFalse(sheet.isHiddenColumn(1))
            assertTrue(sheet.colWidths[1] > sheet.colWidths[0])
        }
    }

    @Test
    fun `deletes several disjoint row ranges and keeps the rest in order`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                for (row in 0..6) sheet.createRow(row).createCell(0).setCellValue("r$row")
            }
            val rendered = WorkbookWriter.render(
                source,
                // Bottom-up, the order the editor context menu builds: the lower range goes
                // first so deleting it does not shift the rows of the upper one.
                listOf(
                    WorkbookEdit.DeleteRows(0, 4, 2),
                    WorkbookEdit.DeleteRows(0, 1, 2),
                ),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            assertEquals(listOf("r0", "r3", "r6"), (0..2).map { sheet.cell(it, 0)?.text })
            assertNull(sheet.cell(3, 0))
        }
    }

    @Test
    fun `deletes several disjoint column ranges and keeps the rest in order`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                val row = sheet.createRow(0)
                for (col in 0..6) row.createCell(col).setCellValue("c$col")
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.DeleteColumns(0, 4, 2),
                    WorkbookEdit.DeleteColumns(0, 1, 2),
                ),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            assertEquals(listOf("c0", "c3", "c6"), (0..2).map { sheet.cell(0, it)?.text })
            assertNull(sheet.cell(0, 3))
        }
    }

    @Test
    fun `replaces a formula with a value`() {
        for (format in Format.values()) {
            val source = write(format) { workbook, sheet ->
                val row = sheet.createRow(0)
                row.createCell(0).setCellValue(2.0)
                row.createCell(1).cellFormula = "A1*2"
                evaluate(workbook, row.getCell(1))
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetCell(0, 0, 1, CellValue.Text("manual"))),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            assertEquals("manual", sheet.cell(0, 1)?.text)
            assertEquals(null, sheet.cell(0, 1)?.formula)
        }
    }

    @Test
    fun `writes a number with its format, also into an inserted row`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                sheet.createRow(0).createCell(0).setCellValue("header")
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.InsertRows(0, 1, 1),
                    WorkbookEdit.SetNumber(0, 1, 0, 1.5, "0.00"),
                    WorkbookEdit.SetNumber(0, 1, 1, 2.0),
                ),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            assertEquals("header", sheet.cell(0, 0)?.text)
            assertEquals("1.50", sheet.cell(1, 0)?.text)
            assertEquals("0.00", sheet.styles[sheet.cell(1, 0)!!.styleId].dataFormat)
            assertEquals("2", sheet.cell(1, 1)?.text)
        }
    }

    @Test
    fun `recalculates formulas after a value edit`() {
        for (format in Format.values()) {
            val source = write(format) { workbook, sheet ->
                val row = sheet.createRow(0)
                row.createCell(0).setCellValue(1.0)
                row.createCell(1).cellFormula = "A1*2"
                evaluate(workbook, row.getCell(1))
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetCell(0, 0, 0, CellValue.Number(5.0))),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            assertEquals("5", sheet.cell(0, 0)?.text)
            assertEquals("10", sheet.cell(0, 1)?.text)
            assertEquals("A1*2", sheet.cell(0, 1)?.formula)
        }
    }

    @Test
    fun `writes dates using the 1904 date system`() {
        val workbook = XSSFWorkbook()
        val bytes = workbook.use {
            val workbookPr = if (workbook.ctWorkbook.isSetWorkbookPr) {
                workbook.ctWorkbook.workbookPr
            } else {
                workbook.ctWorkbook.addNewWorkbookPr()
            }
            workbookPr.date1904 = true
            val sheet = workbook.createSheet("Data")
            sheet.createRow(0).createCell(0).setCellValue(0.0)
            ByteArrayOutputStream().use { output ->
                workbook.write(output)
                output.toByteArray()
            }
        }

        val rendered = WorkbookWriter.render(
            bytes,
            listOf(
                WorkbookEdit.SetCell(
                    0,
                    0,
                    0,
                    CellValue.DateValue(LocalDate.of(2026, 12, 1), "dd.MM.yyyy"),
                ),
            ),
            Locale.US,
        )
        val document = WorkbookParser.open(rendered, Locale.US)
        val cell = document.sheets.single().cell(0, 0)!!
        assertTrue(document.date1904)
        assertEquals(CellKind.DATE, cell.kind)
        assertEquals("01.12.2026", cell.text)
    }

    @Test
    fun `inserts a column after the last used column and keeps the sheet wide enough`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                val row = sheet.createRow(0)
                for (col in 0..12) row.createCell(col).setCellValue("c$col")
            }
            val sourceSheet = WorkbookParser.open(source, Locale.US).sheets.single()
            assertEquals(13, sourceSheet.colCount, "source columns")

            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.InsertColumns(0, 13, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals(14, sheet.colCount, "reparsed columns")
            assertEquals(14, sheet.usedCols)
            for (col in 0..12) assertEquals("c$col", sheet.cell(0, col)?.text)
            // The marker is an unstyled blank cell: it extends the sheet but adds no content.
            val marker = sheet.cell(0, 13)
            assertTrue(marker == null || marker.isEmpty, "marker must stay invisible: $marker")
        }
    }

    @Test
    fun `inserts a column into an empty column on a sheet with an empty record tail`() {
        for (format in Format.values()) {
            val lastRow = lastRowIndex(format)
            val source = writeWorkbook(format) { workbook ->
                val sheet = workbook.createSheet("Data")
                for (row in 0..2) {
                    val rowRecord = sheet.createRow(row)
                    for (col in 0..1) {
                        rowRecord.createCell(col).setCellValue("r${row}c$col")
                    }
                }
                // Exporters keep such records for rows they never filled: no cell, only a record.
                for (index in lastRow - 2..lastRow) sheet.createRow(index)
            }
            val sourceSheet = WorkbookParser.open(source, Locale.US).sheets.single()
            assertEquals(3, sourceSheet.usedRows, "the empty tail does not stretch the source")

            // 2 sits right after the data, 3 and 7 are empty columns the viewer shows (12 minimum).
            for (col in listOf(2, 3, 7)) {
                val rendered = WorkbookWriter.render(
                    source,
                    listOf(WorkbookEdit.InsertColumns(0, col, 1)),
                    Locale.US,
                )
                val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

                for (row in 0..2) {
                    for (sourceCol in 0..1) {
                        assertEquals("r${row}c$sourceCol", sheet.cell(row, sourceCol)?.text)
                    }
                }
                assertEquals(3, sheet.usedRows, "column $col must not stretch the sheet downwards")
                assertEquals(50, sheet.rowCount, "column $col must keep the minimum height")
                assertEquals(col + 1, sheet.usedCols, "column $col must be part of the sheet")
                assertEquals(maxOf(12, col + 1), sheet.colCount)
                val marker = sheet.cell(2, col)
                assertTrue(marker == null || marker.isEmpty, "marker at column $col must stay invisible: $marker")

                openPoi(format, rendered).use { workbook ->
                    val poiSheet = workbook.getSheetAt(0)
                    assertEquals(lastRow, poiSheet.lastRowNum, "the empty tail is not moved")
                    assertTrue(
                        poiSheet.physicalNumberOfRows <= 8,
                        "column $col must not materialise the tail: ${poiSheet.physicalNumberOfRows} rows",
                    )
                }
            }
        }
    }

    @Test
    fun `inserts a column into an empty sheet with an empty record tail without stretching it`() {
        for (format in Format.values()) {
            val lastRow = lastRowIndex(format)
            val source = writeWorkbook(format) { workbook ->
                val sheet = workbook.createSheet("Data")
                for (index in lastRow - 2..lastRow) sheet.createRow(index)
            }

            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.InsertColumns(0, 2, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals(1, sheet.usedRows, "the marker is the only cell and it sits in the first row")
            assertEquals(50, sheet.rowCount)
            assertEquals(3, sheet.usedCols)
            openPoi(format, rendered).use { workbook ->
                assertEquals(lastRow, workbook.getSheetAt(0).lastRowNum, "the empty tail is not moved")
            }
        }
    }

    @Test
    fun `inserts a row after the last used row and keeps the sheet tall enough`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                sheet.createRow(0).createCell(0).setCellValue("value")
            }
            val sourceSheet = WorkbookParser.open(source, Locale.US).sheets.single()
            assertEquals(50, sourceSheet.rowCount, "source rows use the minimum")

            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.InsertRows(0, 60, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals(61, sheet.rowCount, "reparsed rows")
            assertEquals(61, sheet.usedRows)
            assertEquals("value", sheet.cell(0, 0)?.text)
            val marker = sheet.cell(60, 0)
            assertTrue(marker == null || marker.isEmpty, "marker must stay invisible: $marker")
        }
    }

    @Test
    fun `inserts a row when empty row records reach the last row of the sheet`() {
        for (format in Format.values()) {
            val lastRow = lastRowIndex(format)
            val source = writeWorkbook(format) { workbook ->
                val sheet = workbook.createSheet("Data")
                for (index in 0..2) sheet.createRow(index).createCell(0).setCellValue("${index + 1}")
                // Exporters keep such records for rows they never filled: no cell, only a record.
                for (index in lastRow - 2..lastRow) sheet.createRow(index)
            }

            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.InsertRows(0, 1, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals("1", sheet.cell(0, 0)?.text)
            assertNull(sheet.cell(1, 0))
            assertEquals("2", sheet.cell(2, 0)?.text)
            assertEquals("3", sheet.cell(3, 0)?.text)
        }
    }

    @Test
    fun `inserts a row on a sheet whose empty rows reach the bottom, next to a normal sheet`() {
        for (format in Format.values()) {
            val lastRow = lastRowIndex(format)
            val source = writeWorkbook(format) { workbook ->
                workbook.createSheet("First").createRow(0).createCell(0).setCellValue("first")
                val second = workbook.createSheet("Second")
                second.createRow(0).createCell(0).setCellValue("1")
                second.createRow(1).createCell(0).setCellValue("2")
                for (index in lastRow - 1..lastRow) second.createRow(index)
            }

            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.InsertRows(1, 1, 1)),
                Locale.US,
            )
            val document = WorkbookParser.open(rendered, Locale.US)
            val first = document.sheets.first { it.index == 0 }
            val second = document.sheets.first { it.index == 1 }

            assertEquals("first", first.cell(0, 0)?.text, "the untouched sheet must not change")
            assertEquals("1", second.cell(0, 0)?.text)
            assertNull(second.cell(1, 0))
            assertEquals("2", second.cell(2, 0)?.text)
        }
    }

    @Test
    fun `deletes a row without materialising the empty tail of the sheet`() {
        for (format in Format.values()) {
            val lastRow = lastRowIndex(format)
            val source = writeWorkbook(format) { workbook ->
                val sheet = workbook.createSheet("Data")
                for (index in 0..2) sheet.createRow(index).createCell(0).setCellValue("${index + 1}")
                for (index in lastRow - 2..lastRow) sheet.createRow(index)
            }

            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.DeleteRows(0, 0, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            assertEquals("2", sheet.cell(0, 0)?.text)
            assertEquals("3", sheet.cell(1, 0)?.text)

            openPoi(format, rendered).use { workbook ->
                val poiSheet = workbook.getSheetAt(0)
                assertEquals(lastRow, poiSheet.lastRowNum, "the empty tail is not moved")
                assertTrue(
                    poiSheet.physicalNumberOfRows <= 8,
                    "the tail must not be materialised: ${poiSheet.physicalNumberOfRows} rows",
                )
            }
            assertTrue(
                rendered.size < source.size * 2,
                "the rewrite must not blow the file up: ${source.size} -> ${rendered.size}",
            )
        }
    }

    @Test
    fun `inserting below the last row of a sheet with an empty tail extends it`() {
        for (format in Format.values()) {
            val lastRow = lastRowIndex(format)
            val source = writeWorkbook(format) { workbook ->
                val sheet = workbook.createSheet("Data")
                for (index in 0..2) sheet.createRow(index).createCell(0).setCellValue("${index + 1}")
                for (index in lastRow - 1..lastRow) sheet.createRow(index)
            }
            assertEquals(3, WorkbookParser.open(source, Locale.US).sheets.single().usedRows)

            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.InsertRows(0, 3, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals("1", sheet.cell(0, 0)?.text)
            assertEquals("3", sheet.cell(2, 0)?.text)
            assertEquals(4, sheet.usedRows, "the inserted row is part of the sheet")
            val marker = sheet.cell(3, 0)
            assertTrue(marker == null || marker.isEmpty, "marker must stay invisible: $marker")
        }
    }

    @Test
    fun `refuses to insert a row when the last row of the sheet has content`() {
        for (format in Format.values()) {
            val lastRow = lastRowIndex(format)
            val source = write(format) { _, sheet ->
                sheet.createRow(0).createCell(0).setCellValue("value")
                sheet.createRow(lastRow).createCell(0).setCellValue("totals")
            }

            val error = assertThrows(EditException::class.java) {
                WorkbookWriter.render(source, listOf(WorkbookEdit.InsertRows(0, 0, 1)), Locale.US)
            }
            assertTrue("${lastRow + 1}" in error.message.orEmpty(), "message names the row: ${error.message}")
        }
    }

    @Test
    fun `refuses to insert a row when the only bottom row is a formatted blank`() {
        for (format in Format.values()) {
            val lastRow = lastRowIndex(format)
            val source = write(format) { workbook, sheet ->
                val yellow = workbook.createCellStyle().apply {
                    fillForegroundColor = IndexedColors.YELLOW.index
                    fillPattern = FillPatternType.SOLID_FOREGROUND
                }
                sheet.createRow(0).createCell(0).setCellValue("value")
                sheet.createRow(lastRow).createCell(0).apply {
                    setBlank()
                    cellStyle = yellow
                }
            }

            assertThrows(EditException::class.java) {
                WorkbookWriter.render(source, listOf(WorkbookEdit.InsertRows(0, 0, 1)), Locale.US)
            }
        }
    }

    @Test
    fun `inserts rows and columns before a freeze pane`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                sheet.createRow(0).createCell(0).setCellValue(1.0)
                sheet.createFreezePane(1, 1)
            }
            val sourceSheet = WorkbookParser.open(source, Locale.US).sheets.single()
            assertEquals(1, sourceSheet.freezeRows, "source freeze rows")
            assertEquals(1, sourceSheet.freezeCols, "source freeze cols")
            val rendered = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.InsertRows(0, 0, 1),
                    WorkbookEdit.InsertColumns(0, 0, 1),
                ),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            assertEquals(2, sheet.freezeRows)
            assertEquals(2, sheet.freezeCols)
        }
    }

    @Test
    fun `freezes rows and columns in both formats`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                sheet.createRow(0).createCell(0).setCellValue("value")
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetFreezePanes(0, 2, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            assertEquals(2, sheet.freezeRows)
            assertEquals(1, sheet.freezeCols)

            openPoi(format, rendered).use { workbook ->
                val pane = workbook.getSheetAt(0).paneInformation
                assertNotNull(pane, "the pane must be written in $format")
                assertTrue(pane.isFreezePane, "a freeze pane must be written in $format")
                assertEquals(2, pane.horizontalSplitPosition)
                assertEquals(1, pane.verticalSplitPosition)
            }
        }
    }

    @Test
    fun `freezing one axis only`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                sheet.createRow(0).createCell(0).setCellValue("value")
            }
            val rowsOnly = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetFreezePanes(0, 2, 0)),
                Locale.US,
            )
            val rowsSheet = WorkbookParser.open(rowsOnly, Locale.US).sheets.single()
            assertEquals(2, rowsSheet.freezeRows, "only rows are frozen in $format")
            assertEquals(0, rowsSheet.freezeCols, "no column may be frozen in $format")

            val colsOnly = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetFreezePanes(0, 0, 1)),
                Locale.US,
            )
            val colsSheet = WorkbookParser.open(colsOnly, Locale.US).sheets.single()
            assertEquals(0, colsSheet.freezeRows, "no row may be frozen in $format")
            assertEquals(1, colsSheet.freezeCols, "only columns are frozen in $format")
        }
    }

    @Test
    fun `replaces an existing freeze pane`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                sheet.createRow(0).createCell(0).setCellValue("value")
                sheet.createFreezePane(1, 3)
            }
            val sourceSheet = WorkbookParser.open(source, Locale.US).sheets.single()
            assertEquals(3, sourceSheet.freezeRows, "source freeze rows")
            assertEquals(1, sourceSheet.freezeCols, "source freeze cols")

            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetFreezePanes(0, 2, 0)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            assertEquals(2, sheet.freezeRows)
            assertEquals(0, sheet.freezeCols, "the previous column freeze must be replaced, not kept")
        }
    }

    @Test
    fun `unfreezing removes the pane in both formats`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                sheet.createRow(0).createCell(0).setCellValue("value")
                sheet.createFreezePane(1, 2)
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetFreezePanes(0, 0, 0)),
                Locale.US,
            )
            openPoi(format, rendered).use { workbook ->
                assertNull(
                    workbook.getSheetAt(0).paneInformation,
                    "the pane record must be removed in $format",
                )
            }
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            assertEquals(0, sheet.freezeRows)
            assertEquals(0, sheet.freezeCols)
        }
    }

    @Test
    fun `replaces a split pane with a freeze pane`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                sheet.createRow(0).createCell(0).setCellValue("value")
                sheet.createSplitPane(2000, 2000, 1, 1, PaneType.LOWER_RIGHT)
            }
            val sourcePane = openPoi(format, source).use { it.getSheetAt(0).paneInformation }
            assertNotNull(sourcePane, "the split pane must be written in $format")
            assertFalse(sourcePane.isFreezePane, "the source pane must be a split, not a freeze, in $format")

            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetFreezePanes(0, 2, 1)),
                Locale.US,
            )
            openPoi(format, rendered).use { workbook ->
                val pane = workbook.getSheetAt(0).paneInformation
                assertNotNull(pane, "the pane must exist in $format")
                assertTrue(pane.isFreezePane, "a split pane must be replaced by a freeze pane in $format")
                assertEquals(2, pane.horizontalSplitPosition)
                assertEquals(1, pane.verticalSplitPosition)
            }
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            assertEquals(2, sheet.freezeRows)
            assertEquals(1, sheet.freezeCols)
        }
    }

    @Test
    fun `freeze command replays in journal order with inserts and deletes`() {
        for (format in Format.values()) {
            val source = buildRowFixture(format)
            val afterInsert = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetFreezePanes(0, 2, 1), WorkbookEdit.InsertRows(0, 0, 1)),
                Locale.US,
            )
            val inserted = WorkbookParser.open(afterInsert, Locale.US).sheets.single()
            assertEquals(3, inserted.freezeRows, "inserting a row before the freeze shifts it down in $format")
            assertEquals(1, inserted.freezeCols)

            val afterDelete = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetFreezePanes(0, 2, 1), WorkbookEdit.DeleteRows(0, 0, 1)),
                Locale.US,
            )
            val deleted = WorkbookParser.open(afterDelete, Locale.US).sheets.single()
            assertEquals(1, deleted.freezeRows, "deleting a row before the freeze shifts it up in $format")
            assertEquals(1, deleted.freezeCols)
        }
    }

    @Test
    fun `deletes a column when rows end at different columns`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                val wide = sheet.createRow(0)
                for (col in 0..11) wide.createCell(col).setCellValue("r0c$col")
                val short = sheet.createRow(1)
                for (col in 0..4) short.createCell(col).setCellValue("r1c$col")
                val medium = sheet.createRow(2)
                for (col in 0..6) medium.createCell(col).setCellValue("r2c$col")
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.DeleteColumns(0, 5, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals("r0c6", sheet.cell(0, 5)?.text)
            assertEquals("r0c11", sheet.cell(0, 10)?.text)
            assertNull(sheet.cell(0, 11))
            for (col in 0..4) assertEquals("r1c$col", sheet.cell(1, col)?.text)
            assertNull(sheet.cell(1, 5))
            assertEquals("r2c6", sheet.cell(2, 5)?.text)
            assertNull(sheet.cell(2, 6))
        }
    }

    @Test
    fun `preserves formatted blank cells when a column is deleted`() {
        for (format in Format.values()) {
            val source = write(format) { workbook, sheet ->
                val row = sheet.createRow(0)
                for (col in 0..8) row.createCell(col).setCellValue("c$col")
                val yellow = workbook.createCellStyle().apply {
                    fillForegroundColor = IndexedColors.YELLOW.index
                    fillPattern = FillPatternType.SOLID_FOREGROUND
                }
                val red = workbook.createCellStyle().apply {
                    fillForegroundColor = IndexedColors.RED.index
                    fillPattern = FillPatternType.SOLID_FOREGROUND
                }
                row.createCell(9).apply { setBlank(); cellStyle = yellow }
                row.createCell(10).apply { setBlank(); cellStyle = red }
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.DeleteColumns(0, 5, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            for (col in 0..4) assertEquals("c$col", sheet.cell(0, col)?.text)
            assertEquals("c6", sheet.cell(0, 5)?.text)
            assertEquals("c7", sheet.cell(0, 6)?.text)
            assertEquals("c8", sheet.cell(0, 7)?.text)
            assertEquals(CellKind.BLANK, sheet.cell(0, 8)?.kind)
            assertEquals(CellKind.BLANK, sheet.cell(0, 9)?.kind)
            val firstBlankStyle = sheet.styles[sheet.cell(0, 8)!!.styleId]
            val secondBlankStyle = sheet.styles[sheet.cell(0, 9)!!.styleId]
            assertNotNull(firstBlankStyle.fillColor)
            assertNotNull(secondBlankStyle.fillColor)
            assertNotEquals(firstBlankStyle.fillColor, secondBlankStyle.fillColor)
            assertNull(sheet.cell(0, 10))
        }
    }

    @Test
    fun `preserves formatted blank cells when a column is inserted`() {
        for (format in Format.values()) {
            val source = write(format) { workbook, sheet ->
                val row = sheet.createRow(0)
                for (col in 0..3) row.createCell(col).setCellValue("c$col")
                val yellow = workbook.createCellStyle().apply {
                    fillForegroundColor = IndexedColors.YELLOW.index
                    fillPattern = FillPatternType.SOLID_FOREGROUND
                }
                row.createCell(5).apply { setBlank(); cellStyle = yellow }
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.InsertColumns(0, 2, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals("c0", sheet.cell(0, 0)?.text)
            assertEquals("c1", sheet.cell(0, 1)?.text)
            assertNull(sheet.cell(0, 2))
            assertEquals("c2", sheet.cell(0, 3)?.text)
            assertEquals("c3", sheet.cell(0, 4)?.text)
            assertEquals(CellKind.BLANK, sheet.cell(0, 6)?.kind)
            assertNotNull(sheet.styles[sheet.cell(0, 6)!!.styleId].fillColor)
        }
    }

    @Test
    fun `applies cell edits, a row insert and a column delete together`() {
        for (format in Format.values()) {
            val source = write(format) { workbook, sheet ->
                val wide = sheet.createRow(0)
                for (col in 0..11) wide.createCell(col).setCellValue("r0c$col")
                val short = sheet.createRow(1)
                for (col in 0..4) short.createCell(col).setCellValue("r1c$col")
                val blankStyle = workbook.createCellStyle().apply {
                    fillForegroundColor = IndexedColors.GREEN.index
                    fillPattern = FillPatternType.SOLID_FOREGROUND
                }
                short.createCell(9).apply { setBlank(); cellStyle = blankStyle }
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.SetCell(0, 0, 1, CellValue.Text("edited")),
                    WorkbookEdit.InsertRows(0, 1, 1),
                    WorkbookEdit.DeleteColumns(0, 5, 1),
                ),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals("edited", sheet.cell(0, 1)?.text)
            assertEquals("r0c6", sheet.cell(0, 5)?.text)
            assertEquals("r0c7", sheet.cell(0, 6)?.text)
            assertEquals("r1c4", sheet.cell(2, 4)?.text)
            assertEquals(CellKind.BLANK, sheet.cell(2, 8)?.kind)
        }
    }

    @Test
    fun `deletes a column when a merged region extends past the cells`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                val row = sheet.createRow(0)
                for (col in 0..4) row.createCell(col).setCellValue("r0c$col")
                sheet.addMergedRegion(CellRangeAddress(0, 0, 0, 7))
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.DeleteColumns(0, 5, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals(CellRange(0, 0, 0, 6), sheet.regionAt(0, 0))
            assertEquals("r0c4", sheet.cell(0, 4)?.text)
            assertNull(sheet.cell(0, 5))
        }
    }

    @Test
    fun `keeps cell styling when a value is replaced`() {
        for (format in Format.values()) {
            val source = build(format)
            val before = WorkbookParser.open(source, Locale.US).sheets.single()
            val edited = WorkbookParser.open(
                WorkbookWriter.render(
                    source,
                    listOf(WorkbookEdit.SetCell(0, 1, 1, CellValue.Text("changed"))),
                    Locale.US,
                ),
                Locale.US,
            ).sheets.single()

            val oldStyle = before.styles[before.cell(1, 1)!!.styleId]
            val newStyle = edited.styles[edited.cell(1, 1)!!.styleId]
            assertEquals(oldStyle.font.bold, newStyle.font.bold)
            assertEquals(oldStyle.fillColor, newStyle.fillColor)
        }
    }

    @Test
    fun `copies cell formatting by reusing the style record`() {
        for (format in Format.values()) {
            val source = write(format) { workbook, sheet ->
                val bold = workbook.createFont().apply { bold = true }
                val style = workbook.createCellStyle().apply {
                    setFont(bold)
                    fillForegroundColor = IndexedColors.YELLOW.index
                    fillPattern = FillPatternType.SOLID_FOREGROUND
                    dataFormat = workbook.createDataFormat().getFormat("0.00%")
                }
                val row = sheet.createRow(0)
                row.createCell(0).apply {
                    setCellValue(0.25)
                    cellStyle = style
                }
                row.createCell(1).setCellValue("target")
            }
            val parsed = WorkbookParser.open(source, Locale.US).sheets.single()
            val sourceStyle = parsed.styles[parsed.cell(0, 0)!!.styleId]

            val rendered = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.SetCellFormat(0, 0, 1, parsed.cell(0, 0)!!.styleId),
                    WorkbookEdit.SetCell(0, 0, 1, CellValue.Number(0.5)),
                ),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            val target = sheet.cell(0, 1)!!
            val targetStyle = sheet.styles[target.styleId]

            assertEquals(sourceStyle.font.bold, targetStyle.font.bold)
            assertEquals(sourceStyle.fillColor, targetStyle.fillColor)
            assertEquals(sourceStyle.dataFormat, targetStyle.dataFormat)
            assertEquals(CellKind.NUMBER, target.kind)
            assertEquals("50.00%", target.text)
        }
    }

    @Test
    fun `clears formatting of a range but keeps the values`() {
        for (format in Format.values()) {
            val source = build(format)
            val sourceSheet = WorkbookParser.open(source, Locale.US).sheets.single()
            assertNotEquals(0, sourceSheet.cell(1, 1)!!.styleId)

            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.ClearFormat(0, 1, 1, 1, 1)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals("original", sheet.cell(1, 1)?.text)
            // BIFF8 resets to its default cell XF (index 15), OOXML to index 0.
            assertTrue(sheet.styles[sheet.cell(1, 1)!!.styleId].sameAppearance(sheet.styles.default))
        }
    }

    @Test
    fun `clearing formatting turns a date into a number`() {
        for (format in Format.values()) {
            val source = write(format) { workbook, sheet ->
                val dateStyle = workbook.createCellStyle().apply {
                    dataFormat = workbook.createDataFormat().getFormat("dd.MM.yyyy")
                }
                sheet.createRow(0).createCell(0).apply {
                    setCellValue(org.apache.poi.ss.usermodel.DateUtil.getExcelDate(LocalDate.of(2026, 12, 1)))
                    cellStyle = dateStyle
                }
            }
            val before = WorkbookParser.open(source, Locale.US).sheets.single()
            assertEquals(CellKind.DATE, before.cell(0, 0)!!.kind)

            val rendered = WorkbookWriter.render(source, listOf(WorkbookEdit.ClearFormat(0, 0, 0, 0, 0)), Locale.US)
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            val cell = sheet.cell(0, 0)!!

            assertEquals(CellKind.NUMBER, cell.kind)
            assertTrue(sheet.styles[cell.styleId].sameAppearance(sheet.styles.default))
            assertEquals(before.cell(0, 0)!!.numericValue, cell.numericValue)
        }
    }

    @Test
    fun `clears values of a range but keeps the formatting`() {
        for (format in Format.values()) {
            val source = build(format)
            val styleId = WorkbookParser.open(source, Locale.US).sheets.single().cell(1, 1)!!.styleId

            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.ClearValues(0, 1, 1, 1, 2)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            val cleared = sheet.cell(1, 1)
            assertNotNull(cleared)
            assertEquals(CellKind.BLANK, cleared!!.kind)
            assertEquals(styleId, cleared.styleId)
            // A plain cell may keep a blank record with the default XF of BIFF8 (index 15).
            assertTrue(sheet.cell(1, 2) == null || sheet.cell(1, 2)!!.isEmpty)
        }
    }

    @Test
    fun `writes error values`() {
        for (format in Format.values()) {
            val source = build(format)
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetCell(0, 1, 3, CellValue.ErrorValue(org.apache.poi.ss.usermodel.FormulaError.DIV0.code))),
                Locale.US,
            )
            val cell = WorkbookParser.open(rendered, Locale.US).sheets.single().cell(1, 3)!!

            assertEquals(CellKind.ERROR, cell.kind)
            assertEquals("#DIV/0!", cell.text)
        }
    }

    @Test
    fun `a cell written past the sheet extent becomes a real row and column`() {
        for (format in Format.values()) {
            val source = build(format)
            val parsed = WorkbookParser.open(source, Locale.US).sheets.single()
            val row = parsed.rowCount
            val col = parsed.colCount
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetCell(0, row, col, CellValue.Text("appended"))),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()
            assertEquals("appended", sheet.cell(row, col)?.text)
            assertEquals(row + 1, sheet.usedRows)
            assertEquals(col + 1, sheet.usedCols)
        }
    }

    @Test
    fun `sets a row height and keeps hidden rows`() {
        for (format in Format.values()) {
            val source = buildLineFixture(format)
            val before = WorkbookParser.open(source, Locale.US).sheets.single()
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetRowHeights(0, listOf(4), 40f)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertTrue(abs(sheet.rowHeights[4] - 40f) < 0.1f, "unexpected height ${sheet.rowHeights[4]}")
            assertTrue(sheet.isHidden(4), "the hidden row must stay hidden")
            assertEquals(before.rowHeights[0], sheet.rowHeights[0], 0.1f)
        }
    }

    @Test
    fun `sets a column width and keeps hidden columns`() {
        for (format in Format.values()) {
            val source = buildLineFixture(format)
            val before = WorkbookParser.open(source, Locale.US).sheets.single()
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetColumnWidths(0, listOf(2), 100f)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertTrue(abs(sheet.colWidths[2] - 100f) < 0.1f, "unexpected width ${sheet.colWidths[2]}")
            assertTrue(sheet.isHiddenColumn(2), "the hidden column must stay hidden")
            assertEquals(before.colWidths[0], sheet.colWidths[0], 0.1f)
        }
    }

    @Test
    fun `sets several rows and columns in one render`() {
        for (format in Format.values()) {
            val source = buildLineFixture(format)
            val before = WorkbookParser.open(source, Locale.US).sheets.single()
            val rendered = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.SetRowHeights(0, listOf(1, 2, 3), 30f),
                    WorkbookEdit.SetColumnWidths(0, listOf(1, 3), 100f),
                ),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            for (row in listOf(1, 2, 3)) {
                assertTrue(abs(sheet.rowHeights[row] - 30f) < 0.1f, "row $row: ${sheet.rowHeights[row]}")
            }
            for (col in listOf(1, 3)) {
                assertTrue(abs(sheet.colWidths[col] - 100f) < 0.1f, "column $col: ${sheet.colWidths[col]}")
            }
            assertEquals(before.rowHeights[0], sheet.rowHeights[0], 0.1f)
            assertEquals(before.colWidths[0], sheet.colWidths[0], 0.1f)
        }
    }

    @Test
    fun `resets an explicit column width to the sheet default`() {
        for (format in Format.values()) {
            val source = buildLineFixture(format)
            val before = WorkbookParser.open(source, Locale.US).sheets.single()
            assertTrue(before.colWidths[0] > before.defaultColWidthPx + 10f, "fixture has an explicit width")

            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetColumnWidths(0, listOf(0), null)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals(sheet.colWidths[3], sheet.colWidths[0], 0.1f)
            assertEquals(sheet.defaultColWidthPx, sheet.colWidths[0], 0.1f)
        }
    }

    @Test
    fun `resets a custom row height to the sheet default`() {
        for (format in Format.values()) {
            val source = buildLineFixture(format)
            val before = WorkbookParser.open(source, Locale.US).sheets.single()
            assertTrue(before.rowHeights[0] > before.defaultRowHeightPx + 10f, "fixture has a custom height")

            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetRowHeights(0, listOf(0), null)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals(sheet.rowHeights[1], sheet.rowHeights[0], 0.1f)
            assertEquals(sheet.defaultRowHeightPx, sheet.rowHeights[0], 0.1f)
        }
    }

    @Test
    fun `resetting a row without a row record changes nothing`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                sheet.createRow(0).createCell(0).setCellValue("value")
                sheet.createRow(1).createCell(0).setCellValue("other")
            }
            val before = WorkbookParser.open(source, Locale.US).sheets.single()
            val rendered = WorkbookWriter.render(
                source,
                listOf(WorkbookEdit.SetRowHeights(0, listOf(20), null)),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals(before.usedRows, sheet.usedRows)
            assertEquals(before.rowCount, sheet.rowCount)
            assertEquals(before.rowHeights[20], sheet.rowHeights[20], 0.1f)
            assertEquals(sheet.defaultRowHeightPx, sheet.rowHeights[20], 0.1f)
            openPoi(format, rendered).use { workbook ->
                assertNull(workbook.getSheetAt(0).getRow(20), "the reset must not create the row record")
            }
        }
    }

    @Test
    fun `a reset later in the journal overrides an earlier set`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                for (row in 0..1) sheet.createRow(row).createCell(0).setCellValue("r$row")
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.SetRowHeights(0, listOf(1), 40f),
                    WorkbookEdit.SetRowHeights(0, listOf(1), null),
                    WorkbookEdit.SetColumnWidths(0, listOf(1), 100f),
                    WorkbookEdit.SetColumnWidths(0, listOf(1), null),
                ),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals(sheet.defaultRowHeightPx, sheet.rowHeights[1], 0.1f)
            assertEquals(sheet.defaultColWidthPx, sheet.colWidths[1], 0.1f)
        }
    }

    @Test
    fun `inserting rows carries resized and hidden rows down`() {
        for (format in Format.values()) {
            val source = buildLineFixture(format)
            val before = WorkbookParser.open(source, Locale.US).sheets.single()
            val rendered = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.SetRowHeights(0, listOf(1), 60f),
                    WorkbookEdit.InsertRows(0, 0, 1),
                ),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals(listOf("r0", "r1", "r2", "r3", "r4"), (1..5).map { sheet.cell(it, 0)?.text })
            assertEquals(sheet.defaultRowHeightPx, sheet.rowHeights[0], 0.1f)
            assertEquals(before.rowHeights[0], sheet.rowHeights[1], 0.1f)
            assertTrue(abs(sheet.rowHeights[2] - 60f) < 0.1f, "row 2: ${sheet.rowHeights[2]}")
            assertTrue(sheet.isHidden(5), "the hidden row must move down")
            assertFalse(sheet.isHidden(0))
            assertFalse(sheet.isHidden(4))
        }
    }

    @Test
    fun `resizing a row after an insert keeps the old rows' heights`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                for (row in 0..3) sheet.createRow(row).createCell(0).setCellValue("r$row")
                sheet.getRow(1).heightInPoints = 30f
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.InsertRows(0, 1, 1),
                    WorkbookEdit.SetRowHeights(0, listOf(1), 60f),
                ),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals(listOf("r0", "r1", "r2", "r3"), listOf(0, 2, 3, 4).map { sheet.cell(it, 0)?.text })
            assertTrue(abs(sheet.rowHeights[1] - 60f) < 0.1f, "row 1: ${sheet.rowHeights[1]}")
            assertTrue(abs(sheet.rowHeights[2] - 40f) < 0.1f, "row 2: ${sheet.rowHeights[2]}")
            assertEquals(sheet.defaultRowHeightPx, sheet.rowHeights[0], 0.1f)
        }
    }

    @Test
    fun `deleting a row carries resized and hidden rows up`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                for (row in 0..5) sheet.createRow(row).createCell(0).setCellValue("r$row")
                sheet.getRow(3).zeroHeight = true
                sheet.getRow(4).heightInPoints = 50f
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.SetRowHeights(0, listOf(5), 40f),
                    WorkbookEdit.DeleteRows(0, 0, 1),
                ),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals(listOf("r1", "r2", "r3", "r4", "r5"), (0..4).map { sheet.cell(it, 0)?.text })
            assertEquals(sheet.defaultRowHeightPx, sheet.rowHeights[0], 0.1f)
            assertTrue(sheet.isHidden(2), "the hidden row must move up")
            assertFalse(sheet.isHidden(3))
            assertTrue(abs(sheet.rowHeights[3] - 50f * 96f / 72f) < 0.1f, "row 3: ${sheet.rowHeights[3]}")
            assertTrue(abs(sheet.rowHeights[4] - 40f) < 0.1f, "row 4: ${sheet.rowHeights[4]}")
        }
    }

    @Test
    fun `a reset row height stays default after inserting rows above it`() {
        for (format in Format.values()) {
            val source = write(format) { _, sheet ->
                for (row in 0..4) sheet.createRow(row).createCell(0).setCellValue("r$row")
                sheet.getRow(4).zeroHeight = true
            }
            val rendered = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.SetRowHeights(0, listOf(1, 2), 50f),
                    WorkbookEdit.SetRowHeights(0, listOf(1), null),
                    WorkbookEdit.InsertRows(0, 1, 1),
                ),
                Locale.US,
            )
            val sheet = WorkbookParser.open(rendered, Locale.US).sheets.single()

            assertEquals(sheet.defaultRowHeightPx, sheet.rowHeights[1], 0.1f)
            assertEquals(sheet.defaultRowHeightPx, sheet.rowHeights[2], 0.1f)
            assertTrue(abs(sheet.rowHeights[3] - 50f) < 0.1f, "row 3: ${sheet.rowHeights[3]}")
            assertTrue(sheet.isHidden(5))
            assertEquals(listOf("r0", "r1", "r2", "r3", "r4"), listOf(0, 2, 3, 4, 5).map { sheet.cell(it, 0)?.text })
        }
    }

    @Test
    fun `column widths follow a column across an insert and a delete`() {
        for (format in Format.values()) {
            val source = buildColumnFixture(format)
            val before = WorkbookParser.open(source, Locale.US).sheets.single()
            val inserted = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.SetColumnWidths(0, listOf(2), 100f),
                    WorkbookEdit.InsertColumns(0, 0, 1),
                ),
                Locale.US,
            )
            val afterInsert = WorkbookParser.open(inserted, Locale.US).sheets.single()

            assertTrue(abs(afterInsert.colWidths[3] - 100f) < 0.1f, "column 3: ${afterInsert.colWidths[3]}")
            assertEquals(before.colWidths[0], afterInsert.colWidths[1], 0.1f)
            assertTrue(afterInsert.isHiddenColumn(2), "the hidden column must move right")

            val deleted = WorkbookWriter.render(
                source,
                listOf(
                    WorkbookEdit.SetColumnWidths(0, listOf(2), 100f),
                    WorkbookEdit.DeleteColumns(0, 0, 1),
                ),
                Locale.US,
            )
            val afterDelete = WorkbookParser.open(deleted, Locale.US).sheets.single()

            assertTrue(abs(afterDelete.colWidths[1] - 100f) < 0.1f, "column 1: ${afterDelete.colWidths[1]}")
            assertTrue(afterDelete.isHiddenColumn(0), "the hidden column must move left")
        }
    }

    private fun build(format: Format): ByteArray = write(format) { workbook, sheet ->
        val header = sheet.createRow(0)
        header.heightInPoints = 30f
        header.createCell(0).setCellValue("Name")
        header.createCell(1).setCellValue("Value")
        header.createCell(2).setCellValue("Calc")
        header.createCell(3).setCellValue("Flag")
        header.createCell(4).setCellValue("Date")

        val row = sheet.createRow(1)
        val bold = workbook.createFont().apply { bold = true }
        val style = workbook.createCellStyle().apply {
            setFont(bold)
            fillForegroundColor = org.apache.poi.ss.usermodel.IndexedColors.YELLOW.index
            fillPattern = org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND
        }
        row.createCell(1).apply {
            setCellValue("original")
            cellStyle = style
        }
        row.createCell(2).setCellValue(1.5)
        row.createCell(3).setCellValue(false)
        row.createCell(4).setCellValue(0.0)
        val dateStyle = workbook.createCellStyle().apply {
            dataFormat = workbook.createDataFormat().getFormat("dd.MM.yyyy")
        }
        row.getCell(4).cellStyle = dateStyle
    }

    private fun buildRowFixture(format: Format): ByteArray = write(format) { workbook, sheet ->
        sheet.createRow(0).createCell(0).setCellValue(1.0)
        sheet.getRow(0).createCell(1).cellFormula = "A1+A3"
        sheet.createRow(1).createCell(0).setCellValue(2.0)
        sheet.createRow(2).createCell(0).setCellValue(3.0)
        sheet.createRow(5).createCell(0).setCellValue("merged")
        sheet.addMergedRegion(CellRangeAddress(5, 5, 0, 1))
        evaluate(workbook, sheet.getRow(0).getCell(1))
    }

    private fun buildColumnFixture(format: Format): ByteArray = write(format) { workbook, sheet ->
        val row = sheet.createRow(0)
        row.createCell(0).setCellValue(1.0)
        row.createCell(1).setCellValue(10.0)
        row.createCell(2).setCellValue(20.0)
        row.createCell(3).cellFormula = "A1+C1"
        sheet.createRow(5).createCell(0).setCellValue("merged")
        sheet.addMergedRegion(CellRangeAddress(5, 5, 0, 1))
        sheet.setColumnWidth(0, 20 * 256)
        sheet.setColumnWidth(1, 30 * 256)
        sheet.setColumnWidth(2, 40 * 256)
        sheet.setColumnWidth(3, 50 * 256)
        sheet.setColumnHidden(1, true)
        evaluate(workbook, row.getCell(3))
    }

    private fun buildLineFixture(format: Format): ByteArray = write(format) { _, sheet ->
        for (rowIndex in 0..4) {
            sheet.createRow(rowIndex).createCell(0).setCellValue("r$rowIndex")
        }
        // A custom row height and column width, plus a hidden row and column to check that a size
        // edit leaves the visibility alone.
        sheet.getRow(0).heightInPoints = 30f
        sheet.setColumnWidth(0, 20 * 256)
        sheet.getRow(4).zeroHeight = true
        sheet.setColumnHidden(2, true)
    }

    private fun write(format: Format, block: (Workbook, org.apache.poi.ss.usermodel.Sheet) -> Unit): ByteArray =
        writeWorkbook(format) { workbook ->
            block(workbook, workbook.createSheet("Data"))
        }

    private fun writeWorkbook(format: Format, block: (Workbook) -> Unit): ByteArray {
        val workbook: Workbook = when (format) {
            Format.XLS -> HSSFWorkbook()
            Format.XLSX -> XSSFWorkbook()
        }
        return workbook.use {
            block(workbook)
            ByteArrayOutputStream().use { output ->
                workbook.write(output)
                output.toByteArray()
            }
        }
    }

    private fun lastRowIndex(format: Format): Int = when (format) {
        Format.XLS -> 65_535
        Format.XLSX -> 1_048_575
    }

    /** Opens rendered bytes with POI to look at the row records a sheet really has. */
    private fun openPoi(format: Format, bytes: ByteArray): Workbook = when (format) {
        Format.XLS -> HSSFWorkbook(ByteArrayInputStream(bytes))
        Format.XLSX -> XSSFWorkbook(ByteArrayInputStream(bytes))
    }

    private fun evaluate(workbook: Workbook, cell: org.apache.poi.ss.usermodel.Cell) {
        if (cell.cellType != CellType.FORMULA) return
        workbook.creationHelper.createFormulaEvaluator().evaluateFormulaCell(cell)
    }
}
