package org.cprime.xlsviewer.diff

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.DiffMark
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createClearedValuePair
import org.cprime.xlsviewer.tools.createDeletedSheetPair
import org.cprime.xlsviewer.tools.createDiffPair
import org.cprime.xlsviewer.tools.createEmptyCellsPair
import org.cprime.xlsviewer.tools.createEmptyRowColumnPair
import org.cprime.xlsviewer.tools.createRenamedSheetPair
import org.cprime.xlsviewer.tools.createReplacedSheetPair
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.Locale

class SheetDifferTest {

    @Test
    fun `matches sheets by name and marks added and deleted ones`() {
        val diff = compare()

        assertEquals(listOf("Данные", "Добавленный лист", "Удалённый лист"), diff.sheets.map { it.name })
        assertEquals(DiffMark.CHANGED, diff.sheets[0].mark)
        assertEquals(DiffMark.ADDED, diff.sheets[1].mark)
        assertEquals(DiffMark.DELETED, diff.sheets[2].mark)
        assertEquals(3, diff.changedSheetCount)
    }

    @Test
    fun `aligns rows and columns instead of shifting everything`() {
        val data = compare().sheets[0]

        assertEquals(
            listOf(
                RowPair(0, 0),
                RowPair(1, 1),
                RowPair(2, 2),
                RowPair(3, null),
                RowPair(4, 3),
                RowPair(5, 4),
                RowPair(null, 5),
            ),
            data.rows,
        )
        assertEquals(
            listOf(ColPair(0, 0), ColPair(null, 1), ColPair(1, 2), ColPair(2, 3)),
            data.cols,
        )
    }

    @Test
    fun `marks changed cells and rows`() {
        val data = compare().sheets[0]

        assertEquals(setOf(CellRange.keyOf(2, 3)), data.changedCells.keys)
        assertEquals(1, data.changedCellCount)
        assertEquals(DiffMark.CHANGED, data.rowMarks[2])
        assertEquals(DiffMark.DELETED, data.rowMarks[3])
        assertEquals(DiffMark.ADDED, data.rowMarks[6])
        assertEquals(DiffMark.ADDED, data.colMarks[1])
        assertEquals(DiffMark.CHANGED, data.colMarks[3])
        assertNull(data.rowMarks[0])
        assertNull(data.colMarks[0])
        assertNull(data.colMarks[2])
    }

    @Test
    fun `builds aligned panes with placeholders`() {
        val data = compare().sheets[0]
        val left = DiffSides.build(data, leftSide = true)
        val right = DiffSides.build(data, leftSide = false)

        assertEquals(left.rowCount, right.rowCount)
        assertEquals(left.colCount, right.colCount)

        val leftMarks = left.diff!!
        val rightMarks = right.diff!!

        // Deleted row: present on the left, placeholder on the right.
        assertFalse(leftMarks.isPlaceholderRow(3))
        assertTrue(rightMarks.isPlaceholderRow(3))
        // Added row: placeholder on the left.
        assertTrue(leftMarks.isPlaceholderRow(6))
        assertFalse(rightMarks.isPlaceholderRow(6))
        // Added column placeholder on the left.
        assertTrue(leftMarks.isPlaceholderCol(1))
        assertFalse(rightMarks.isPlaceholderCol(1))

        assertEquals("Слива", left.cell(3, 0)?.text)
        assertNull(right.cell(3, 0))
        assertEquals("Абрикос", right.cell(6, 0)?.text)
        assertNull(left.cell(6, 0))

        assertEquals(4, leftMarks.displayRow(3))
        assertEquals(4, rightMarks.displayRow(4))
        assertEquals(1, leftMarks.displayCol(2))
        assertEquals(2, rightMarks.displayCol(2))
    }

    @Test
    fun `empty cells are ignored by default`() {
        val diff = comparePair(createEmptyCellsPair(), ignoreEmptyChanges = true)
        val sheet = diff.sheets.single()

        assertFalse(sheet.hasChanges)
        assertEquals(0, sheet.changedCellCount)
        assertEquals(2, sheet.ignoredEmptyCellCount)
        assertEquals(2, diff.ignoredEmptyCellCount)
        assertTrue(sheet.rowMarks.all { it == null })
        assertTrue(sheet.colMarks.all { it == null })
        assertEquals(3, sheet.rows.size)
        assertEquals(3, sheet.cols.size)
    }

    @Test
    fun `showing empty changes restores their marks`() {
        val sheet = comparePair(createEmptyCellsPair(), ignoreEmptyChanges = false).sheets.single()

        assertEquals(DiffMark.CHANGED, sheet.mark)
        assertEquals(2, sheet.changedCellCount)
        assertEquals(0, sheet.ignoredEmptyCellCount)
        assertEquals(2, sheet.changedRowCount)
        assertEquals(1, sheet.changedColCount)
    }

    @Test
    fun `cleared value stays a change when empty changes are hidden`() {
        val sheet = comparePair(createClearedValuePair(), ignoreEmptyChanges = true).sheets.single()

        assertEquals(DiffMark.CHANGED, sheet.mark)
        assertEquals(1, sheet.changedCellCount)
        assertEquals(setOf(CellRange.keyOf(1, 1)), sheet.changedCells.keys)
        assertEquals(0, sheet.ignoredEmptyCellCount)
    }

    @Test
    fun `added empty rows and columns stay visible`() {
        val sheet = comparePair(createEmptyRowColumnPair(), ignoreEmptyChanges = true).sheets.single()

        assertEquals(DiffMark.CHANGED, sheet.mark)
        assertEquals(0, sheet.changedCellCount)
        assertEquals(1, sheet.addedRowCount)
        assertEquals(1, sheet.addedColCount)
        assertEquals(0, sheet.changedRowCount)
        assertEquals(0, sheet.changedColCount)
        assertEquals(0, sheet.ignoredEmptyCellCount)
        assertEquals(4, sheet.rows.size)
        assertEquals(3, sheet.cols.size)
    }

    @Test
    fun `a renamed sheet is one changed sheet, not an add plus a delete`() {
        val diff = comparePair(createRenamedSheetPair(), ignoreEmptyChanges = true)

        assertEquals(listOf("Data", "Заметки"), diff.sheets.map { it.name })
        val renamed = diff.sheets[1]
        assertTrue(renamed.renamed)
        assertEquals("Notes", renamed.leftName)
        assertEquals("Заметки", renamed.rightName)
        assertEquals(DiffMark.CHANGED, renamed.mark)
        assertEquals(0, renamed.changedCellCount)
        assertEquals(2, diff.changedSheetCount)
        assertFalse(diff.sheets[0].renamed)
    }

    @Test
    fun `an added and a deleted sheet at the same position are not a rename`() {
        val diff = comparePair(createReplacedSheetPair(), ignoreEmptyChanges = true)

        assertEquals(DiffMark.ADDED, diff.sheets[1].mark)
        assertEquals(DiffMark.DELETED, diff.sheets[2].mark)
        assertFalse(diff.sheets[1].renamed)
        assertFalse(diff.sheets[2].renamed)
        assertEquals("New sheet", diff.sheets[1].rightName)
        assertEquals("Old sheet", diff.sheets[2].leftName)
    }

    @Test
    fun `a deleted sheet keeps its own name`() {
        val diff = comparePair(createDeletedSheetPair(), ignoreEmptyChanges = true)

        val deleted = diff.sheets.single { it.right == null }
        assertEquals("Archive", deleted.name)
        assertEquals("Archive", deleted.leftName)
        assertNull(deleted.rightName)
        assertEquals(DiffMark.DELETED, deleted.mark)
        assertFalse(deleted.renamed)
    }

    @Test
    fun `a renamed sheet with an inserted column is still a rename`() {
        val diff = comparePair(
            renameWidenedWorkbook(renamed = false) to renameWidenedWorkbook(renamed = true),
            ignoreEmptyChanges = true,
        )

        assertEquals(listOf("Data", "Заметки"), diff.sheets.map { it.name })
        assertTrue(diff.sheets[1].renamed)
        assertEquals(1, diff.sheets[1].addedColCount)
    }

    private fun compare(): WorkbookDiff = comparePair(createDiffPair(), ignoreEmptyChanges = true)

    /** The new revision renames the second sheet and inserts a column into it. */
    private fun renameWidenedWorkbook(renamed: Boolean): ByteArray = HSSFWorkbook().use { workbook ->
        workbook.createSheet("Data").createRow(0).createCell(0).setCellValue("x")
        val notes = workbook.createSheet(if (renamed) "Заметки" else "Notes")
        for (row in 0..2) {
            val model = notes.createRow(row)
            model.createCell(0).setCellValue("row $row")
            model.createCell(1).setCellValue(row * 2.0)
            if (renamed) model.createCell(2).setCellValue("new column")
        }
        ByteArrayOutputStream().use { output ->
            workbook.write(output)
            output.toByteArray()
        }
    }

    private fun comparePair(pair: Pair<ByteArray, ByteArray>, ignoreEmptyChanges: Boolean): WorkbookDiff =
        WorkbookDiffer.compare(
            WorkbookParser.open(pair.first, Locale.US),
            WorkbookParser.open(pair.second, Locale.US),
            ignoreEmptyChanges = ignoreEmptyChanges,
        )
}
