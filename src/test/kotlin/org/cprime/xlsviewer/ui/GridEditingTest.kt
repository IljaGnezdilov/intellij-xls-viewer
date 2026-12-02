package org.cprime.xlsviewer.ui

import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createFormattingSample
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class GridEditingTest {

    private val sheet = WorkbookParser.open(createFormattingSample(), Locale.US).sheets.first()

    @Test
    fun `in-place editor commits typed text`() {
        val grid = XlsGridComponent()
        grid.editingEnabled = true
        grid.setSheet(sheet, 1f)
        var committed: Triple<Int, Int, String>? = null
        grid.onCellEditCommitted = { row, col, text ->
            committed = Triple(row, col, text)
            true
        }

        grid.beginEdit(0, 0, initialText = "hello")
        assertTrue(grid.isEditing)
        assertTrue(grid.commitEdit())
        assertFalse(grid.isEditing)
        assertEquals(Triple(0, 0, "hello"), committed)
    }

    @Test
    fun `rejected input keeps the editor open`() {
        val grid = XlsGridComponent()
        grid.editingEnabled = true
        grid.setSheet(sheet, 1f)
        grid.onCellEditCommitted = { _, _, _ -> false }

        grid.beginEdit(0, 0)
        assertFalse(grid.commitEdit())
        assertTrue(grid.isEditing)
        grid.cancelEdit()
        assertFalse(grid.isEditing)
    }

    @Test
    fun `editing is disabled in read-only grids`() {
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)
        grid.beginEdit(0, 0)
        assertFalse(grid.isEditing)
    }

    @Test
    fun `header selection covers the whole row or column`() {
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)

        grid.selectRow(2)
        assertEquals(CellRange(2, 0, 2, sheet.colCount - 1), grid.selection)

        grid.selectColumn(3)
        assertEquals(CellRange(0, 3, sheet.rowCount - 1, 3), grid.selection)
    }

    @Test
    fun `updated sheet keeps the active cell`() {
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)
        grid.selectCell(2, 2)

        grid.updateSheet(sheet)

        assertEquals(2, grid.activeRow)
        assertEquals(2, grid.activeCol)
    }
}
