package org.cprime.xlsviewer.ui

import com.intellij.util.ui.UIUtil
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createFormattingSample
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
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

    @Test
    fun `selectArea selects a pasted block`() {
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)

        grid.selectArea(CellRange(1, 1, 2, 3))

        assertEquals(CellRange(1, 1, 2, 3), grid.selection)
        assertEquals(1, grid.activeRow)
        assertEquals(1, grid.activeCol)
    }

    @Test
    fun `copying a whole column trims the selection to the used rows`() {
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)
        grid.selectColumn(1)

        val range = grid.copyRange()!!
        assertEquals(0, range.startRow)
        assertEquals(1, range.startCol)
        assertEquals(sheet.usedRows - 1, range.endRow)
        assertEquals(1, range.endCol)

        val block = grid.selectionBlock()!!
        assertEquals(sheet.usedRows, block.rowCount)
        assertEquals(1, block.colCount)
    }

    @Test
    fun `copying a whole row trims the selection to the used columns`() {
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)
        grid.selectRow(1)

        val range = grid.copyRange()!!
        assertEquals(1, range.startRow)
        assertEquals(0, range.startCol)
        assertEquals(1, range.endRow)
        assertEquals(sheet.usedCols - 1, range.endCol)
    }

    @Test
    fun `copying a block keeps values, formulas and styles`() {
        val grid = XlsGridComponent()
        grid.workbookId = "workbook"
        grid.setSheet(sheet, 1f)
        grid.selectArea(CellRange(0, 0, 0, 5))

        val block = grid.selectionBlock()!!
        assertEquals("workbook", block.workbookId)
        assertEquals(1, block.rowCount)
        assertEquals(6, block.colCount)
        assertEquals(sheet.cell(0, 0)!!.styleId, block.rows[0][0].styleId)
        assertEquals(sheet.cell(0, 0)!!.text, block.rows[0][0].text)
    }

    @Test
    fun `right click inside the selection keeps the block`() {
        val grid = XlsGridComponent()
        grid.editingEnabled = true
        grid.setSheet(sheet, 1f)
        grid.selectArea(CellRange(1, 1, 2, 3))
        var popup: Pair<Int, Int>? = null
        grid.onPopup = { row, col, _ -> popup = row to col }

        rightClick(grid, 2, 2)

        assertEquals(CellRange(1, 1, 2, 3), grid.selection)
        assertEquals(1, grid.activeRow)
        assertEquals(1, grid.activeCol)
        assertEquals(2 to 2, popup)
    }

    @Test
    fun `right click outside the selection selects the clicked cell`() {
        val grid = XlsGridComponent()
        grid.editingEnabled = true
        grid.setSheet(sheet, 1f)
        grid.selectArea(CellRange(1, 1, 2, 3))
        var popup: Pair<Int, Int>? = null
        grid.onPopup = { row, col, _ -> popup = row to col }

        rightClick(grid, 4, 3)

        assertEquals(CellRange(4, 3, 4, 3), grid.selection)
        assertEquals(4, grid.activeRow)
        assertEquals(3, grid.activeCol)
        assertEquals(4 to 3, popup)
    }

    /** Windows reports the popup trigger on release; the press must keep the block selection. */
    private fun rightClick(grid: XlsGridComponent, row: Int, col: Int) {
        val x = grid.geometry.colX[col] + 2
        val y = grid.geometry.rowY[row] + 2
        val now = System.currentTimeMillis()
        grid.dispatchEvent(
            MouseEvent(
                grid, MouseEvent.MOUSE_PRESSED, now, InputEvent.BUTTON3_DOWN_MASK,
                x, y, 1, false, MouseEvent.BUTTON3,
            ),
        )
        grid.dispatchEvent(
            MouseEvent(grid, MouseEvent.MOUSE_RELEASED, now, 0, x, y, 1, true, MouseEvent.BUTTON3),
        )
    }

    @Test
    fun `the spare trailing row and column are marked only for the editor`() {
        val padded = sheet.padded(65_536, 256)
        val lastRow = padded.rowCount - 1
        val lastCol = padded.colCount - 1
        val grid = XlsGridComponent()
        grid.setSheet(padded, 1f)
        assertFalse(grid.isSpareRow(lastRow), "a read-only grid must not mark the last row")
        assertFalse(grid.isSpareColumn(lastCol))
        assertEquals((lastRow + 1).toString(), grid.rowHeaderLabel(lastRow))
        assertEquals(columnName(lastCol), grid.columnHeaderLabel(lastCol))

        grid.spareTail = true
        assertTrue(grid.isSpareRow(lastRow))
        assertTrue(grid.isSpareColumn(lastCol))
        assertEquals("+", grid.rowHeaderLabel(lastRow))
        assertEquals("+", grid.columnHeaderLabel(lastCol))
        assertEquals("1", grid.rowHeaderLabel(0))
        assertEquals("A", grid.columnHeaderLabel(0))

        // At the container limit the last row/column is real, so the marker goes away again.
        grid.spareTailMaxRows = padded.rowCount
        grid.spareTailMaxCols = padded.colCount
        assertFalse(grid.isSpareRow(lastRow))
        assertFalse(grid.isSpareColumn(lastCol))
        assertEquals((lastRow + 1).toString(), grid.rowHeaderLabel(lastRow))
        assertEquals(columnName(lastCol), grid.columnHeaderLabel(lastCol))

        // The platform label font without synthetic bold: the JBR Inter family has no Bold face,
        // so deriveFont(Font.BOLD) only thickened the strokes, and deriveFont always returns a
        // fresh Font. The contract is instance identity with UIUtil.getLabelFont() itself: in the
        // bare test environment the Metal L&F label font is already bold, so a style comparison
        // could not tell a deriveFont(BOLD) wrapper apart, while a new instance fails assertSame.
        // Metrics must not have moved with the style.
        val header = grid.headerFont()
        val label = UIUtil.getLabelFont()
        assertSame(label, header)
        val metrics = grid.getFontMetrics(header)
        assertEquals(metrics.height + 8, grid.headerHeight())
        val digits = maxOf(2, padded.rowCount.toString().length)
        assertEquals(metrics.charWidth('0') * digits + 18, grid.rowHeaderWidth())
    }

    @Test
    fun `copying the whole sheet stops at the used range`() {
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)
        grid.selectArea(CellRange(0, 0, sheet.rowCount - 1, sheet.colCount - 1))

        val range = grid.copyRange()!!
        assertEquals(sheet.usedRows - 1, range.endRow)
        assertEquals(sheet.usedCols - 1, range.endCol)
    }
}
