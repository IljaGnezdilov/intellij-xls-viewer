package org.cprime.xlsviewer.merge

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.cprime.xlsviewer.edit.WorkbookEdit
import org.cprime.xlsviewer.edit.WorkbookWriter
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellModel
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.WorkbookParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/**
 * Writer tests of the three-way merge: [MergeEngine] decides, [MergeWriter] turns the decision
 * into a [org.cprime.xlsviewer.edit.WorkbookEdit] journal and [WorkbookWriter] replays it over
 * the ours bytes. Every test renders and re-parses the result, so the assertions run on the
 * workbook Excel would open, not on the journal.
 */
class MergeWriterTest {

    private val header = listOf("A", "B", "C")
    private val rowX = listOf("x", "1", "p")
    private val rowY = listOf("y", "2", "q")
    private val rowZ = listOf("z", "3", "r")
    private val gridRows = listOf(header, rowX, rowY, rowZ)
    private val notesRows = listOf(listOf("N"), listOf("n1"))

    // ------------------------------------------------------------ cell values

    @Test
    fun `writes the theirs value of an AUTO_THEIRS cell`() {
        val base = baseWorkbook()
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)

        val result = renderDoc(base, base, theirs)

        val data = result.sheet("Data")
        assertEquals("1t", data.cell(1, 1)!!.text)
        // Untouched cells keep their ours values.
        assertEquals("x", data.cell(1, 0)!!.text)
        assertEquals("2", data.cell(2, 1)!!.text)
        assertEquals("n1", result.sheet("Notes").cell(1, 0)!!.text)
    }

    @Test
    fun `a theirs number carries its number format`() {
        val base = baseWorkbook()
        val theirs = workbookWithFormattedNumber()

        val result = renderDoc(base, base, theirs)

        // 1.5 written with theirs' "0.00" format displays as 1.50; a General cell would show 1.5.
        assertEquals("1.50", result.sheet("Data").cell(1, 1)!!.text)
    }

    @Test
    fun `a conflict resolved to ours keeps our value`() {
        val result = renderDoc(baseWorkbook(), conflictOurs(), conflictTheirs()) { merged ->
            merged.resolveConflicts { it.resolution = MergeDecision.OURS }
        }
        assertEquals("1o", result.sheet("Data").cell(1, 1)!!.text)
    }

    @Test
    fun `a conflict resolved to theirs writes the theirs value`() {
        val result = renderDoc(baseWorkbook(), conflictOurs(), conflictTheirs()) { merged ->
            merged.resolveConflicts { it.resolution = MergeDecision.THEIRS }
        }
        assertEquals("1t", result.sheet("Data").cell(1, 1)!!.text)
    }

    @Test
    fun `a conflict resolved to an edited value writes the edited value`() {
        val result = renderDoc(baseWorkbook(), conflictOurs(), conflictTheirs()) { merged ->
            merged.resolveConflicts {
                it.resolution = MergeDecision.EDITED
                it.editedValue = CellModel(1, 1, CellKind.TEXT, "custom", styleId = 0)
            }
        }
        assertEquals("custom", result.sheet("Data").cell(1, 1)!!.text)
    }

    @Test
    fun `an unresolved conflict keeps the ours value`() {
        val result = renderDoc(baseWorkbook(), conflictOurs(), conflictTheirs())
        assertEquals("1o", result.sheet("Data").cell(1, 1)!!.text)
    }

    @Test
    fun `an edited value uses its formatOverride`() {
        val base = baseWorkbook()
        // Theirs carries a "0.00" format on the conflicting cell; the edited value must not pick it up.
        val theirs = workbookWithNumberAt11(2.0, "0.00")

        val result = renderDoc(base, conflictOurs(), theirs) { merged ->
            merged.resolveConflicts {
                it.resolution = MergeDecision.EDITED
                it.editedValue = CellModel(
                    1, 1, CellKind.NUMBER, "5.25", styleId = 0, numericValue = 5.25, formatOverride = "0.000",
                )
            }
        }

        // "5.250" proves the override was applied: neither the ours General cell ("5.25")
        // nor the theirs "0.00" format ("5.25") would display it.
        assertEquals("5.250", result.sheet("Data").cell(1, 1)!!.text)
    }

    @Test
    fun `an edited value without an override takes the ours number format`() {
        val base = baseWorkbook()
        val ours = workbookWithNumberAt11(1.0, "0.00")
        // Theirs formats the same cell with "0": a theirs format lookup would display "5".
        val theirs = workbookWithNumberAt11(2.0, "0")

        val result = renderDoc(base, ours, theirs) { merged ->
            merged.resolveConflicts {
                it.resolution = MergeDecision.EDITED
                it.editedValue = CellModel(1, 1, CellKind.NUMBER, "5", styleId = 0, numericValue = 5.0)
            }
        }

        // The ours "0.00" format survives the edit; the theirs "0" format must not leak in.
        assertEquals("5.00", result.sheet("Data").cell(1, 1)!!.text)
    }

    @Test
    fun `an edited date keeps the ours date system and the override format`() {
        val result = renderDoc(baseWorkbook(), conflictOurs(), conflictTheirs()) { merged ->
            merged.resolveConflicts {
                it.resolution = MergeDecision.EDITED
                it.editedValue = CellModel(
                    1, 1, CellKind.DATE, "1900-01-01", styleId = 0, numericValue = 1.0, formatOverride = "yyyy-mm-dd",
                )
            }
        }

        val cell = result.sheet("Data").cell(1, 1)!!
        assertEquals(CellKind.DATE, cell.kind)
        // Serial 1 of the ours 1900 workbook is 1900-01-01: the typed serial is written as is.
        assertEquals("1900-01-01", cell.text)
    }

    // ------------------------------------------------------------ row surgery

    @Test
    fun `drops a row theirs deleted and shifts the rows below up`() {
        val base = baseWorkbook()
        val theirs = xls("Data" to listOf(header, rowX, rowZ), "Notes" to notesRows)

        val result = renderDoc(base, base, theirs)

        val data = result.sheet("Data")
        assertEquals(3, data.usedRows)
        assertEquals("x", data.cell(1, 0)!!.text)
        // The row below the deleted one moved up one and kept its values.
        assertEquals("z", data.cell(2, 0)!!.text)
        assertEquals("3", data.cell(2, 1)!!.text)
        assertTrue((0 until data.usedRows).none { row -> data.cell(row, 0)?.text == "y" })
    }

    @Test
    fun `a block of three dropped rows becomes one DeleteRows edit`() {
        val rowW = listOf("w", "4", "s")
        val base = xls("Data" to listOf(header, rowX, rowY, rowZ, rowW))
        // Theirs deletes the three rows below rowX; ours keeps them, so they are dropped runs.
        val theirs = xls("Data" to listOf(header, rowX))

        val edits = MergeWriter.plan(merge(base, base, theirs), parse(base), parse(theirs))

        // One edit for the whole run - not one DeleteRows per deleted row.
        val deleteRows = edits.filterIsInstance<WorkbookEdit.DeleteRows>()
        assertEquals(1, deleteRows.size, "a run of dropped rows must become one DeleteRows edit")
        assertEquals(WorkbookEdit.DeleteRows(0, 2, 3), deleteRows.single())

        val data = parse(renderBytes(base, base, theirs)).sheet("Data")
        assertEquals(2, data.usedRows)
        assertEquals("x", data.cell(1, 0)!!.text)
        assertTrue((0 until data.usedRows).none { row -> data.cell(row, 0)?.text in setOf("y", "z", "w") })
    }

    @Test
    fun `inserts a row theirs added with the theirs values`() {
        val base = baseWorkbook()
        val extraRow = listOf("w", "4", "s")
        val theirs = xls("Data" to listOf(header, rowX, rowY, rowZ, extraRow), "Notes" to notesRows)

        val result = renderDoc(base, base, theirs)

        val data = result.sheet("Data")
        assertEquals(5, data.usedRows)
        assertEquals("w", data.cell(4, 0)!!.text)
        assertEquals("4", data.cell(4, 1)!!.text)
        assertEquals("s", data.cell(4, 2)!!.text)
        // The rows above keep their values.
        assertEquals("z", data.cell(3, 0)!!.text)
    }

    @Test
    fun `inserts a row theirs added at the top`() {
        val base = baseWorkbook()
        // A one-cell row keeps the header row the column matcher looks at.
        val topRow = listOf("t")
        val theirs = xls("Data" to listOf(topRow, header, rowX, rowY, rowZ), "Notes" to notesRows)

        val result = renderDoc(base, base, theirs)

        val data = result.sheet("Data")
        assertEquals(5, data.usedRows)
        assertEquals("t", data.cell(0, 0)!!.text)
        assertEquals("A", data.cell(1, 0)!!.text)
        assertEquals("z", data.cell(4, 0)!!.text)
    }

    @Test
    fun `keeps the order of two rows theirs added at the same target`() {
        val base = baseWorkbook()
        val add1 = listOf("w", "4", "s")
        val add2 = listOf("v", "5", "t")
        val theirs = xls("Data" to listOf(header, rowX, rowY, rowZ, add1, add2), "Notes" to notesRows)

        val result = renderDoc(base, base, theirs)

        val data = result.sheet("Data")
        assertEquals(6, data.usedRows)
        assertEquals("w", data.cell(4, 0)!!.text)
        assertEquals("v", data.cell(5, 0)!!.text)
        assertEquals("t", data.cell(5, 2)!!.text)
    }

    // ------------------------------------------------------------ column surgery

    @Test
    fun `inserts a column theirs added with the theirs values`() {
        val base = baseWorkbook()
        val theirs = xls(
            "Data" to listOf(header + "D", rowX + "4", rowY + "5", rowZ + "6"),
            "Notes" to notesRows,
        )

        val result = renderDoc(base, base, theirs)

        val data = result.sheet("Data")
        assertEquals(4, data.usedCols)
        assertEquals("D", data.cell(0, 3)!!.text)
        assertEquals("4", data.cell(1, 3)!!.text)
        assertEquals("6", data.cell(3, 3)!!.text)
        assertEquals("C", data.cell(0, 2)!!.text)
    }

    @Test
    fun `a block of three dropped columns becomes one DeleteColumns edit`() {
        val base = xls("Data" to listOf(listOf("A", "B", "C", "D", "E"), listOf("x", "1", "p", "q", "s")))
        // Theirs deletes columns B, C and D; ours keeps them.
        val theirs = xls("Data" to listOf(listOf("A", "E"), listOf("x", "s")))

        val edits = MergeWriter.plan(merge(base, base, theirs), parse(base), parse(theirs))

        // One edit for the whole run - not one DeleteColumns per dropped column.
        val deleteColumns = edits.filterIsInstance<WorkbookEdit.DeleteColumns>()
        assertEquals(1, deleteColumns.size, "a run of dropped columns must become one DeleteColumns edit")
        assertEquals(WorkbookEdit.DeleteColumns(0, 1, 3), deleteColumns.single())

        val data = parse(renderBytes(base, base, theirs)).sheet("Data")
        assertEquals(2, data.usedCols)
        assertEquals("E", data.cell(0, 1)!!.text)
        assertEquals("s", data.cell(1, 1)!!.text)
    }

    // ------------------------------------------------------------ combined torture

    @Test
    fun `combined row and column surgery matches the merged grid`() {
        val base = baseWorkbook()
        // Ours edits one cell of rowY. Theirs drops column B and rowX, adds column D and rowN.
        val ours = xls(
            "Data" to listOf(header, rowX, listOf("yo", "2", "q"), rowZ),
            "Notes" to notesRows,
        )
        val theirs = xls(
            "Data" to listOf(
                listOf("A", "C", "D"),
                listOf("y", "q", "q2"),
                listOf("z", "r", "z2"),
                listOf("n", "t", "n2"),
            ),
            "Notes" to notesRows,
        )

        val merged = merge(base, ours, theirs)
        val result = renderBytes(base, ours, theirs)
        val doc = parse(result)
        val data = doc.sheet("Data")

        // The rendered grid equals the logical result grid of MergedSheet, position by position.
        val expected = expectedGrid(merged.sheet("Data"), parse(ours), parse(theirs))
        assertEquals(expected.size, data.usedRows, "row count")
        assertEquals(expected[0].size, data.usedCols, "column count")
        for ((rowPos, expectedRow) in expected.withIndex()) {
            for ((colPos, text) in expectedRow.withIndex()) {
                assertEquals(text, data.cell(rowPos, colPos)?.text.orEmpty(), "cell ${rowPos + 1}:${colPos + 1}")
            }
        }

        // Independent structural facts: the dropped row and column are gone, the theirs row and
        // column are in, the ours edit survived, the untouched sheet is intact.
        assertEquals(
            listOf(
                listOf("A", "C", "D"),
                listOf("yo", "q", "q2"),
                listOf("z", "r", "z2"),
                listOf("n", "t", "n2"),
            ),
            gridOf(data),
        )
        assertEquals(listOf("Data", "Notes"), doc.sheets.map { it.name })
        assertEquals("n1", doc.sheet("Notes").cell(1, 0)!!.text)
    }

    // ------------------------------------------------------------ two-way merge

    @Test
    fun `a two-way merge renders a resolved conflict`() {
        val ours = conflictOurs()
        val theirs = conflictTheirs()

        // No base: both sides hold different values, so the cell is a conflict without an anchor.
        val merged = MergeEngine.merge(null, parse(ours), parse(theirs))
        merged.resolveConflicts { it.resolution = MergeDecision.THEIRS }

        val bytes = WorkbookWriter.render(ours, MergeWriter.plan(merged, parse(ours), parse(theirs)), Locale.US)

        assertEquals("1t", parse(bytes).sheet("Data").cell(1, 1)!!.text)
    }

    // ------------------------------------------------------------ date systems

    @Test
    fun `a theirs 1904 date lands on the ours 1900 serial`() {
        val base = baseWorkbook()
        // Theirs is a 1904-system workbook whose (1,1) is 17.11.2025.
        val theirs = workbook1904WithDate()

        val result = renderDoc(base, base, theirs)

        val cell = result.sheet("Data").cell(1, 1)!!
        assertEquals(CellKind.DATE, cell.kind)
        // Without the serial conversion the 1904 serial would land roughly four years
        // earlier in the ours 1900 workbook.
        assertEquals("17.11.2025", cell.text)
    }

    // ------------------------------------------------------------ sheet structure

    @Test
    fun `drops a sheet, inserts a sheet and renames one in a single merge`() {
        val base = baseWorkbook()
        // Theirs renames Data to Main, deletes Notes and adds Extra.
        val theirs = xls(
            "Main" to gridRows,
            "Extra" to listOf(listOf("e"), listOf("e1")),
        )

        val result = renderDoc(base, base, theirs)

        assertEquals(listOf("Main", "Extra"), result.sheets.map { it.name })
        val main = result.sheet("Main")
        assertEquals("x", main.cell(1, 0)!!.text)
        assertEquals("z", main.cell(3, 0)!!.text)
        val extra = result.sheet("Extra")
        assertEquals("e", extra.cell(0, 0)!!.text)
        assertEquals("e1", extra.cell(1, 0)!!.text)
    }

    @Test
    fun `a sheet renamed only by ours keeps its name`() {
        val base = baseWorkbook()
        val ours = xls("Local" to gridRows, "Notes" to notesRows)

        val result = renderDoc(base, ours, base)

        // The bug this guards: the merge adopted the base name and the writer renamed the sheet
        // back to "Data" in the ours file.
        assertEquals(listOf("Local", "Notes"), result.sheets.map { it.name })
        assertEquals("z", result.sheet("Local").cell(3, 0)!!.text)
    }

    // ------------------------------------------------------------ formatting

    @Test
    fun `a formatting-only difference keeps the ours formatting`() {
        val base = baseWorkbook()
        val ours = workbookWithBoldCell()
        // Theirs restyles the same cell the other way and edits another cell, so the journal is
        // not empty while the formatting-only cell stays a SAME with no edit.
        val theirs = workbookWithItalicCellAndEdit()

        val bytes = renderBytes(base, ours, theirs)

        val data = parse(bytes).sheet("Data")
        assertEquals("1", data.cell(1, 1)!!.text)
        assertEquals("2t", data.cell(2, 1)!!.text)
        HSSFWorkbook(ByteArrayInputStream(bytes)).use { book ->
            val cell = book.getSheet("Data").getRow(1).getCell(1)
            val font = book.getFontAt(cell.cellStyle.fontIndex)
            assertTrue(font.bold, "the ours bold formatting must survive the merge")
            assertFalse(font.italic, "the theirs italic formatting must not be applied")
        }
    }

    // ------------------------------------------------------------ journal limits

    @Test
    fun `an unchanged merge plans an empty journal and renders the source bytes`() {
        val base = baseWorkbook()
        val merged = merge(base, base, base)

        val edits = MergeWriter.plan(merged, parse(base), parse(base))

        assertTrue(edits.isEmpty())
        assertTrue(parse(renderBytes(base, base, base)).sheets.isNotEmpty())
        assertTrue(renderBytes(base, base, base).contentEquals(base))
    }

    @Test
    fun `refuses a journal beyond the merge edit limit`() {
        // 800 x 256 cells, every one of them different on theirs: more edits than
        // MergeEngine.MAX_MERGE_EDITS, so the plan is refused instead of replayed.
        val rows = (0 until 800).map { row -> (0 until 256).map { col -> "b$row-$col" } }
        val otherRows = (0 until 800).map { row -> (0 until 256).map { col -> "t$row-$col" } }
        val base = xls("Data" to rows)
        val theirs = xls("Data" to otherRows)
        val merged = merge(base, base, theirs)

        assertThrows(MergeException::class.java) {
            MergeWriter.plan(merged, parse(base), parse(theirs))
        }
    }

    // ------------------------------------------------------------ fixtures

    private fun baseWorkbook(): ByteArray = xls("Data" to gridRows, "Notes" to notesRows)

    private fun conflictOurs(): ByteArray =
        xls("Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ), "Notes" to notesRows)

    private fun conflictTheirs(): ByteArray =
        xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)

    /** "Data" with (1,1) = 1.5 displayed with the "0.00" number format. */
    private fun workbookWithFormattedNumber(): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Data")
            gridRows.forEachIndexed { rowIndex, cells ->
                val row = sheet.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            val style = workbook.createCellStyle().apply {
                dataFormat = workbook.createDataFormat().getFormat("0.00")
            }
            val cell = sheet.getRow(1).getCell(1)
            cell.setCellValue(1.5)
            cell.cellStyle = style
            val notes = workbook.createSheet("Notes")
            notesRows.forEachIndexed { rowIndex, cells ->
                val row = notes.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    /** The standard workbook with (1,1) = [value] displayed with the given number format. */
    private fun workbookWithNumberAt11(value: Double, format: String?): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Data")
            gridRows.forEachIndexed { rowIndex, cells ->
                val row = sheet.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            val cell = sheet.getRow(1).getCell(1)
            cell.setCellValue(value)
            if (format != null) {
                cell.cellStyle = workbook.createCellStyle().apply {
                    dataFormat = workbook.createDataFormat().getFormat(format)
                }
            }
            val notes = workbook.createSheet("Notes")
            notesRows.forEachIndexed { rowIndex, cells ->
                val row = notes.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    /** The standard workbook whose (1,1) is 17.11.2025 (noon) in the 1904 date system. */
    private fun workbook1904WithDate(): ByteArray {
        val workbook = XSSFWorkbook()
        try {
            val workbookPr = if (workbook.ctWorkbook.isSetWorkbookPr) {
                workbook.ctWorkbook.workbookPr
            } else {
                workbook.ctWorkbook.addNewWorkbookPr()
            }
            workbookPr.date1904 = true

            val sheet = workbook.createSheet("Data")
            gridRows.forEachIndexed { rowIndex, cells ->
                val row = sheet.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            val style = workbook.createCellStyle().apply {
                dataFormat = workbook.createDataFormat().getFormat("dd.MM.yyyy")
            }
            sheet.getRow(1).getCell(1).apply {
                setCellValue(DateUtil.getExcelDate(noonOf(2025, 11, 17), true))
                cellStyle = style
            }
            val notes = workbook.createSheet("Notes")
            notesRows.forEachIndexed { rowIndex, cells ->
                val row = notes.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            val out = ByteArrayOutputStream()
            workbook.write(out)
            return out.toByteArray()
        } finally {
            workbook.close()
        }
    }

    private fun noonOf(year: Int, month: Int, day: Int): Date =
        Date.from(
            LocalDate.of(year, month, day)
                .atTime(LocalTime.NOON)
                .atZone(ZoneId.systemDefault())
                .toInstant(),
        )

    /** The standard workbook with (1,1) bold at the same value. */
    private fun workbookWithBoldCell(): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Data")
            gridRows.forEachIndexed { rowIndex, cells ->
                val row = sheet.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            val bold = workbook.createCellStyle().apply {
                setFont(workbook.createFont().apply { bold = true })
            }
            sheet.getRow(1).getCell(1).cellStyle = bold
            val notes = workbook.createSheet("Notes")
            notesRows.forEachIndexed { rowIndex, cells ->
                val row = notes.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    /** (1,1) italic (theirs' formatting-only change) and (2,1) edited to "2t". */
    private fun workbookWithItalicCellAndEdit(): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Data")
            gridRows.forEachIndexed { rowIndex, cells ->
                val row = sheet.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            val italic = workbook.createCellStyle().apply {
                setFont(workbook.createFont().apply { italic = true })
            }
            sheet.getRow(1).getCell(1).cellStyle = italic
            sheet.getRow(2).getCell(1).setCellValue("2t")
            val notes = workbook.createSheet("Notes")
            notesRows.forEachIndexed { rowIndex, cells ->
                val row = notes.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    private fun xls(vararg sheets: Pair<String, List<List<String>>>): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            for ((name, rows) in sheets) {
                val sheet = workbook.createSheet(name)
                rows.forEachIndexed { rowIndex, cells ->
                    val row = sheet.createRow(rowIndex)
                    cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
                }
            }
            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    private fun write(workbook: HSSFWorkbook): ByteArray {
        val out = ByteArrayOutputStream()
        workbook.write(out)
        return out.toByteArray()
    }

    private fun parse(bytes: ByteArray): XlsDocument = WorkbookParser.open(bytes, Locale.US)

    private fun merge(base: ByteArray, ours: ByteArray, theirs: ByteArray): MergedWorkbook =
        MergeEngine.merge(parse(base), parse(ours), parse(theirs))

    private fun renderDoc(base: ByteArray, ours: ByteArray, theirs: ByteArray, resolve: (MergedWorkbook) -> Unit = {}): XlsDocument =
        parse(renderBytes(base, ours, theirs, resolve))

    private fun renderBytes(
        base: ByteArray,
        ours: ByteArray,
        theirs: ByteArray,
        resolve: (MergedWorkbook) -> Unit = {},
    ): ByteArray {
        val merged = merge(base, ours, theirs)
        resolve(merged)
        val oursDoc = parse(ours)
        val theirsDoc = parse(theirs)
        return WorkbookWriter.render(ours, MergeWriter.plan(merged, oursDoc, theirsDoc), Locale.US)
    }

    private fun MergedWorkbook.resolveConflicts(resolve: (CellDecision) -> Unit) {
        for (sheet in sheets) {
            for (decision in sheet.cells.values) {
                if (decision.isConflict) resolve(decision)
            }
        }
    }

    private fun XlsDocument.sheet(name: String): SheetModel = sheets.single { it.name == name }

    private fun MergedWorkbook.sheet(key: String): MergedSheet = sheets.single { it.key == key }

    /** The text grid of a parsed sheet, empty cells as "". */
    private fun gridOf(sheet: SheetModel): List<List<String>> =
        (0 until sheet.usedRows).map { row ->
            (0 until sheet.usedCols).map { col -> sheet.cell(row, col)?.text.orEmpty() }
        }

    /**
     * The logical result grid of one merged sheet: kept lines carry the ours value, inserted
     * lines the theirs value, and every written decision its resolved value. This is the
     * independent mapping the writer's physical edits have to reproduce.
     */
    private fun expectedGrid(sheet: MergedSheet, ours: XlsDocument, theirs: XlsDocument): List<List<String>> {
        val oursSheet = ours.sheets[sheet.oursIndex!!]
        val rows = sheet.rows.indices.filter { sheet.rows[it] !is DroppedLine }
        val cols = sheet.cols.indices.filter { sheet.cols[it] !is DroppedLine }
        return rows.map { rowPos ->
            cols.map { colPos ->
                val decision = sheet.cells[CellRange.keyOf(rowPos, colPos)]
                val written = decision != null && (
                    decision.state == CellState.AUTO_THEIRS ||
                        (decision.isConflict && decision.resolution == MergeDecision.THEIRS) ||
                        (decision.isConflict && decision.resolution == MergeDecision.EDITED)
                    )
                when {
                    written -> decision.resolvedCell()?.text.orEmpty()
                    else -> {
                        val row = sheet.rows[rowPos] as? KeptLine
                        val col = sheet.cols[colPos] as? KeptLine
                        // No written decision means the sides agree (or ours wins): the ours cell
                        // is the value; an inserted line has no ours cell and stays empty.
                        if (row != null && col != null) oursSheet.cell(row.ours, col.ours)?.text.orEmpty() else ""
                    }
                }
            }
        }
    }
}
