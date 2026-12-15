package org.cprime.xlsviewer.search

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.SheetVisibility
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.ss.util.CellRangeAddress
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.WorkbookParser
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import java.util.Locale

class WorkbookSearchTest {

    @Test
    fun `finds formatted numbers, dates and booleans by their displayed text`() {
        val document = open(buildWorkbook())

        val number = WorkbookSearch.find(document, "1,234", true, true, 0)!!
        assertEquals(1, number.size, "the formatted number must match the text the user sees")
        assertEquals(1, number.rowAt(0))
        assertEquals(0L, number.colAt(0))

        val bare = WorkbookSearch.find(document, "1234", true, true, 0)!!
        assertEquals(0, bare.size, "the raw value is not displayed and must not match")

        val date = WorkbookSearch.find(document, "17.11.2025", true, true, 0)!!
        assertEquals(1, date.size)
        assertEquals(1, date.rowAt(0))
        assertEquals(1L, date.colAt(0))

        val bool = WorkbookSearch.find(document, "TRUE", true, true, 0)!!
        assertEquals(1, bool.size)
        assertEquals(1, bool.rowAt(0))
        assertEquals(2L, bool.colAt(0))

        val insensitive = WorkbookSearch.find(document, "true", false, true, 0)!!
        assertEquals(1, insensitive.size, "ignore-case search finds the boolean cell too")
        assertEquals(2L, insensitive.colAt(0))
    }

    @Test
    fun `finds a formula cell by its displayed result and never by its formula`() {
        val document = open(buildWorkbook())

        val result = WorkbookSearch.find(document, "1236", true, false, 0)!!
        assertEquals(1, result.size, "the cached formula result is the displayed text")
        assertEquals(2, result.rowAt(0))
        assertEquals(3L, result.colAt(0))

        val formulaSource = WorkbookSearch.find(document, "SUM", true, false, 0)!!
        assertEquals(0, formulaSource.size, "the formula source is not searched")
    }

    @Test
    fun `honours the match case flag for latin and cyrillic letters`() {
        val document = open(buildWorkbook())

        val sensitive = WorkbookSearch.find(document, "Ёлка", true, false, 0)!!
        assertEquals(1, sensitive.size)
        assertEquals(3, sensitive.rowAt(0))
        assertEquals(0L, sensitive.colAt(0))

        val insensitiveCyrillic = WorkbookSearch.find(document, "ёлка", false, false, 0)!!
        assertEquals(2, insensitiveCyrillic.size)
        assertEquals(0L, insensitiveCyrillic.colAt(0))
        assertEquals(1L, insensitiveCyrillic.colAt(1))

        val sensitiveLatin = WorkbookSearch.find(document, "needle", true, false, 0)!!
        assertEquals(
            listOf(CellRange.keyOf(0, 0), CellRange.keyOf(20, 0)),
            WorkbookSearch.cellKeysOfSheet(sensitiveLatin, 0).toList(),
        )

        val insensitiveLatin = WorkbookSearch.find(document, "NEEDLE", false, false, 0)!!
        assertEquals(3, insensitiveLatin.size, "ignore-case search finds every case variant")
        assertEquals(listOf(0, 0, 20), (0 until insensitiveLatin.size).map { insensitiveLatin.rowAt(it) })
    }

    @Test
    fun `whole book search covers hidden sheets in book order`() {
        val document = open(buildWorkbook())
        val result = WorkbookSearch.find(document, "needle", true, true, 0)!!

        assertEquals(3, result.size)
        assertEquals(listOf(0, 0, 1), (0 until result.size).map { result.sheetAt(it) })
        assertEquals(listOf(0, 20, 5), (0 until result.size).map { result.rowAt(it) })
        for (index in 1 until result.matches.size) {
            assertTrue(result.matches[index - 1] < result.matches[index], "matches must stay sorted")
        }
    }

    @Test
    fun `current sheet search stays on the selected sheet`() {
        val document = open(buildWorkbook())
        val result = WorkbookSearch.find(document, "needle", true, false, 0)!!

        assertEquals(2, result.size)
        assertTrue(result.matches.all { SearchResult.sheetOf(it) == 0 })
    }

    @Test
    fun `finds matches on hidden xlsx sheets and their formulas`() {
        val document = open(buildXlsxWorkbook())

        val whole = WorkbookSearch.find(document, "xlsx", true, true, 0)!!
        assertEquals(2, whole.size)
        assertEquals(listOf(0, 1), (0 until whole.size).map { whole.sheetAt(it) })

        val single = WorkbookSearch.find(document, "xlsx", true, false, 0)!!
        assertEquals(1, single.size)
        assertEquals(0, single.sheetAt(0))

        val formula = WorkbookSearch.find(document, "42", true, false, 0)!!
        assertEquals(1, formula.size)
        assertEquals(1, formula.rowAt(0))
        assertEquals(1L, formula.colAt(0))
    }

    @Test
    fun `never searches hidden rows and columns`() {
        val document = open(buildWorkbook())

        assertEquals(0, WorkbookSearch.find(document, "hidden-row-needle", true, true, 0)!!.size)
        assertEquals(0, WorkbookSearch.find(document, "hidden-col-needle", false, true, 0)!!.size)
    }

    @Test
    fun `reports the anchor cell of a merged region once`() {
        val document = open(buildWorkbook())
        val result = WorkbookSearch.find(document, "merged", true, false, 0)!!

        assertEquals(1, result.size)
        assertEquals(20, result.rowAt(0))
        assertEquals(0L, result.colAt(0))
    }

    @Test
    fun `empty query and empty areas return the shared EMPTY result`() {
        val document = open(buildWorkbook())
        assertSame(SearchResult.EMPTY, WorkbookSearch.find(document, "", true, true, 0))

        val missing = WorkbookSearch.find(document, "needle", true, false, 99)
        assertSame(SearchResult.EMPTY, missing)

        val empty = open(emptyWorkbook())
        assertSame(SearchResult.EMPTY, WorkbookSearch.find(empty, "needle", true, true, 0))
        assertSame(SearchResult.EMPTY, WorkbookSearch.find(empty, "needle", true, false, 0))

        val whitespace = WorkbookSearch.find(document, " ", true, true, 0)
        assertNotNull(whitespace, "a whitespace query is a valid search")
        assertEquals(1, whitespace!!.size)
        assertEquals(1, whitespace.sheetAt(0))
        assertEquals(5, whitespace.rowAt(0))
    }

    @Test
    fun `stops at the limit and reports truncation`() {
        val document = open(buildWorkbook())

        val limited = WorkbookSearch.find(document, "marker", true, false, 0, limit = 2)!!
        assertEquals(2, limited.size)
        assertTrue(limited.truncated)

        val full = WorkbookSearch.find(document, "marker", true, false, 0, limit = 10)!!
        assertEquals(5, full.size)
        assertFalse(full.truncated)
    }

    @Test
    fun `a result that fills the limit exactly is complete`() {
        val document = open(buildWorkbook())

        val exact = WorkbookSearch.find(document, "marker", true, false, 0, limit = 5)!!
        assertEquals(5, exact.size)
        assertFalse(exact.truncated, "filling the limit with no match left behind is not truncation")
    }

    @Test
    fun `a non-positive limit returns the shared empty result`() {
        val document = open(buildWorkbook())

        assertSame(SearchResult.EMPTY, WorkbookSearch.find(document, "marker", true, true, 0, limit = 0))
        assertSame(SearchResult.EMPTY, WorkbookSearch.find(document, "marker", true, true, 0, limit = -1))
    }

    @Test
    fun `returns null when the search is canceled before it starts`() {
        val document = open(buildWorkbook())
        assertNull(WorkbookSearch.find(document, "needle", true, true, 0, isCanceled = { true }))
    }

    @Test
    fun `cancels in the middle of a long sheet scan`() {
        val document = open(tallWorkbook(3000))
        var checks = 0
        val result = WorkbookSearch.find(document, "tail-needle", true, false, 0, isCanceled = { checks++ == 2 })

        assertNull(result, "cancellation must discard the partial results")
        assertEquals(3, checks, "cancel runs before the sheet and every 1024 rows")
    }

    @Test
    fun `pack round-trips rows, columns and sheets at the container limits`() {
        val key = SearchResult.pack(12, 1_048_575, 16_383)
        assertTrue(key > 0, "the packed key must stay inside a positive long")
        assertEquals(12, SearchResult.sheetOf(key))
        assertEquals(1_048_575, SearchResult.rowOf(key))
        assertEquals(16_383L, SearchResult.colOf(key))

        assertEquals(0L, SearchResult.pack(0, 0, 0))
        assertNotEquals(key, SearchResult.pack(12, 1_048_575, 16_382))
        assertNotEquals(key, SearchResult.pack(12, 1_048_574, 16_383))
        assertNotEquals(key, SearchResult.pack(13, 1_048_575, 16_383))
    }

    @Test
    fun `cellKeysOfSheet filters one sheet and keeps the keys sorted`() {
        val document = open(buildWorkbook())
        val result = WorkbookSearch.find(document, "needle", true, true, 0)!!

        val first = WorkbookSearch.cellKeysOfSheet(result, 0)
        assertArrayEquals(longArrayOf(CellRange.keyOf(0, 0), CellRange.keyOf(20, 0)), first)
        val second = WorkbookSearch.cellKeysOfSheet(result, 1)
        assertArrayEquals(longArrayOf(CellRange.keyOf(5, 0)), second)

        for (keys in listOf(first, second)) {
            for (index in 1 until keys.size) {
                assertTrue(keys[index - 1] < keys[index], "keys must stay sorted")
            }
        }
        assertEquals(0, java.util.Arrays.binarySearch(first, CellRange.keyOf(0, 0)))
        assertEquals(1, java.util.Arrays.binarySearch(first, CellRange.keyOf(20, 0)))
    }

    @Test
    fun `estimatedCells sums the used ranges of the search area`() {
        val document = open(estimateWorkbook())

        assertEquals(19L, WorkbookSearch.estimatedCells(document, true, 0))
        assertEquals(18L, WorkbookSearch.estimatedCells(document, false, 0))
        assertEquals(1L, WorkbookSearch.estimatedCells(document, false, 1))
        assertEquals(0L, WorkbookSearch.estimatedCells(document, false, 7))
    }

    @Test
    fun `finds a match at the end of a large sheet`() {
        val document = open(tallWorkbook(20_000))
        val result = WorkbookSearch.find(document, "tail-needle", true, false, 0)!!

        assertEquals(1, result.size)
        assertFalse(result.truncated)
        assertEquals(19_999, result.rowAt(0))
        assertEquals(4L, result.colAt(0))
    }

    private fun open(bytes: ByteArray): XlsDocument = WorkbookParser.open(bytes, Locale.US)

    /**
     * One `.xls` sheet with everything the search must see, plus a hidden second sheet:
     * display texts (formatted number, date, boolean), a formula with a cached result,
     * case variants, a hidden row, a hidden column, a merged region and five "marker" hits.
     */
    private fun buildWorkbook(): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Данные")
            val numberFormat = workbook.createDataFormat().getFormat("#,##0")
            val numberStyle = workbook.createCellStyle().apply { dataFormat = numberFormat }
            val dateStyle = workbook.createCellStyle().apply {
                dataFormat = workbook.createDataFormat().getFormat("dd.MM.yyyy")
            }

            sheet.createRow(0).apply {
                createCell(0).setCellValue("needle")
                createCell(1).setCellValue("NEEDLE")
            }
            sheet.createRow(1).apply {
                createCell(0).apply {
                    setCellValue(1234.0)
                    cellStyle = numberStyle
                }
                createCell(1).apply {
                    setCellValue(noonOf(2025, 11, 17))
                    cellStyle = dateStyle
                }
                createCell(2).setCellValue(true)
            }
            val formulaRow = sheet.createRow(2)
            formulaRow.createCell(0).setCellValue(2.0)
            val formula = formulaRow.createCell(3)
            formula.cellFormula = "SUM(A2:A3)"
            workbook.creationHelper.createFormulaEvaluator().evaluateFormulaCell(formula)
            sheet.createRow(3).apply {
                createCell(0).setCellValue("Ёлка")
                createCell(1).setCellValue("ёлка")
            }

            sheet.createRow(10).apply {
                zeroHeight = true
                createCell(0).setCellValue("hidden-row-needle")
            }
            sheet.setColumnHidden(7, true)
            sheet.createRow(11).createCell(7).setCellValue("hidden-col-needle")

            sheet.createRow(20).createCell(0).setCellValue("merged-needle")
            sheet.addMergedRegion(CellRangeAddress(20, 20, 0, 2))

            sheet.createRow(30).apply {
                for (col in 0..4) createCell(col).setCellValue("marker")
            }

            val hidden = workbook.createSheet("Скрытый лист")
            hidden.createRow(5).createCell(0).setCellValue("needle on hidden sheet")
            workbook.setSheetHidden(1, true)

            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    private fun buildXlsxWorkbook(): ByteArray {
        val workbook = XSSFWorkbook()
        try {
            val visible = workbook.createSheet("Данные")
            visible.createRow(0).createCell(0).setCellValue("xlsx visible sheet needle")
            val dataRow = visible.createRow(1)
            dataRow.createCell(0).setCellValue(21.0)
            val formula = dataRow.createCell(1)
            formula.cellFormula = "A2*2"
            workbook.creationHelper.createFormulaEvaluator().evaluateFormulaCell(formula)

            val hidden = workbook.createSheet("Примечания")
            hidden.createRow(0).createCell(0).setCellValue("xlsx hidden sheet needle")
            workbook.setSheetVisibility(1, SheetVisibility.HIDDEN)

            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    private fun emptyWorkbook(): ByteArray = write(HSSFWorkbook())

    /** A sheet with [rows] data rows and a unique match on the last one. */
    private fun tallWorkbook(rows: Int): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Большой")
            for (index in 0 until rows) {
                val row = sheet.createRow(index)
                row.createCell(0).setCellValue(index.toDouble())
                row.createCell(1).setCellValue("Строка №$index")
            }
            sheet.getRow(rows - 1).createCell(4).setCellValue("tail-needle")
            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    /** Two sheets with a known used range: 3x6 cells and 1x1 cell. */
    private fun estimateWorkbook(): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val big = workbook.createSheet("Большой")
            for (rowIndex in 0..2) {
                val row = big.createRow(rowIndex)
                for (colIndex in 0..5) row.createCell(colIndex).setCellValue("c$rowIndex-$colIndex")
            }
            val small = workbook.createSheet("Маленький")
            small.createRow(0).createCell(0).setCellValue("x")
            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    private fun write(workbook: Workbook): ByteArray {
        val buffer = ByteArrayOutputStream()
        workbook.write(buffer)
        return buffer.toByteArray()
    }

    private fun noonOf(year: Int, month: Int, day: Int): Date =
        Date.from(
            LocalDate.of(year, month, day)
                .atTime(LocalTime.NOON)
                .atZone(ZoneId.systemDefault())
                .toInstant(),
        )
}
