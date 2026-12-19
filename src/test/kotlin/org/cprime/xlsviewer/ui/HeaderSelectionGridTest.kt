package org.cprime.xlsviewer.ui

import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.model.HeaderSelection.Axis
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createFormattingSample
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.util.Locale
import javax.swing.JComponent
import javax.swing.KeyStroke

class HeaderSelectionGridTest {

    private val sheet = WorkbookParser.open(createFormattingSample(), Locale.US).sheets.first()

    private fun newGrid(): XlsGridComponent {
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)
        return grid
    }

    private fun pressKey(grid: XlsGridComponent, keyCode: Int, modifiers: Int = 0) {
        val stroke = KeyStroke.getKeyStroke(keyCode, modifiers)
        val actionKey = grid.getInputMap(JComponent.WHEN_FOCUSED).get(stroke) ?: error("no binding for $stroke")
        val action = grid.actionMap.get(actionKey) ?: error("no action for $actionKey")
        action.actionPerformed(ActionEvent(grid, ActionEvent.ACTION_PERFORMED, ""))
    }

    private fun clickCell(grid: XlsGridComponent, row: Int, col: Int) {
        val x = grid.geometry.colX[col] + 2
        val y = grid.geometry.rowY[row] + 2
        val now = System.currentTimeMillis()
        grid.dispatchEvent(
            MouseEvent(
                grid, MouseEvent.MOUSE_PRESSED, now, InputEvent.BUTTON1_DOWN_MASK,
                x, y, 1, false, MouseEvent.BUTTON1,
            ),
        )
        grid.dispatchEvent(
            MouseEvent(grid, MouseEvent.MOUSE_RELEASED, now, 0, x, y, 1, false, MouseEvent.BUTTON1),
        )
    }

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
    fun `pressing a row header selects the row and the first cell becomes active`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)

        assertEquals(HeaderSelection.single(Axis.ROWS, 2), grid.headerSelection)
        assertEquals(CellRange(2, 0, 2, sheet.colCount - 1), grid.selection)
        assertEquals(2, grid.activeRow)
        assertEquals(0, grid.activeCol)
    }

    @Test
    fun `pressing a column header selects the column and keeps the active row`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
        grid.headerPressed(Axis.COLUMNS, 3, shift = false, toggle = false)

        assertEquals(HeaderSelection.single(Axis.COLUMNS, 3), grid.headerSelection)
        assertEquals(CellRange(0, 3, sheet.rowCount - 1, 3), grid.selection)
        assertEquals(3, grid.activeCol)
        assertEquals(2, grid.activeRow)
    }

    @Test
    fun `shift click extends from the anchor and keeps it across repeated shifts`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, 4, shift = true, toggle = false)
        assertEquals(HeaderSelection.span(Axis.ROWS, 2, 4), grid.headerSelection)
        assertEquals(CellRange(2, 0, 4, sheet.colCount - 1), grid.selection)
        assertEquals(4, grid.activeRow)

        grid.headerPressed(Axis.ROWS, 3, shift = true, toggle = false)
        assertEquals(HeaderSelection.span(Axis.ROWS, 2, 3), grid.headerSelection)
        assertEquals(3, grid.activeRow)
    }

    @Test
    fun `shift click without a selection or after another axis starts a single selection`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 3, shift = true, toggle = false)
        assertEquals(HeaderSelection.single(Axis.ROWS, 3), grid.headerSelection)

        val other = newGrid()
        other.selectColumn(1)
        other.headerPressed(Axis.ROWS, 3, shift = true, toggle = false)
        assertEquals(HeaderSelection.single(Axis.ROWS, 3), other.headerSelection)

        other.headerPressed(Axis.ROWS, 5, shift = true, toggle = false)
        assertEquals(HeaderSelection.span(Axis.ROWS, 3, 5), other.headerSelection)
    }

    @Test
    fun `ctrl toggle adds merges and removes indexes`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)
        assertEquals(HeaderSelection(Axis.ROWS, listOf(1..1, 3..3)), grid.headerSelection)
        assertEquals(CellRange(1, 0, 3, sheet.colCount - 1), grid.selection)
        assertEquals(3, grid.activeRow)

        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = true)
        assertEquals(HeaderSelection.span(Axis.ROWS, 1, 3), grid.headerSelection)

        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = true)
        assertEquals(HeaderSelection(Axis.ROWS, listOf(1..1, 3..3)), grid.headerSelection)
    }

    @Test
    fun `ctrl toggle on the only selected index keeps the selection`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = true)
        assertEquals(HeaderSelection.single(Axis.ROWS, 2), grid.headerSelection)
        assertEquals(CellRange(2, 0, 2, sheet.colCount - 1), grid.selection)
    }

    @Test
    fun `a header operation on another axis replaces the selection`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, 3, shift = true, toggle = false)
        grid.headerPressed(Axis.COLUMNS, 2, shift = false, toggle = false)

        assertEquals(HeaderSelection.single(Axis.COLUMNS, 2), grid.headerSelection)
        assertEquals(CellRange(0, 2, sheet.rowCount - 1, 2), grid.selection)

        grid.headerPressed(Axis.ROWS, 4, shift = false, toggle = true)
        assertEquals(HeaderSelection.single(Axis.ROWS, 4), grid.headerSelection)
    }

    @Test
    fun `dragging extends an armed press and stops after release`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
        grid.headerDragged(Axis.ROWS, 4)
        assertEquals(HeaderSelection.span(Axis.ROWS, 2, 4), grid.headerSelection)
        grid.headerDragged(Axis.ROWS, 1)
        assertEquals(HeaderSelection.span(Axis.ROWS, 1, 2), grid.headerSelection)

        grid.headerReleased()
        grid.headerDragged(Axis.ROWS, 5)
        assertEquals(HeaderSelection.span(Axis.ROWS, 1, 2), grid.headerSelection)
    }

    @Test
    fun `dragging with another axis or after a toggle is ignored`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        grid.headerDragged(Axis.COLUMNS, 3)
        assertEquals(HeaderSelection.single(Axis.ROWS, 1), grid.headerSelection)

        grid.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)
        val toggled = grid.headerSelection
        grid.headerDragged(Axis.ROWS, 5)
        assertEquals(toggled, grid.headerSelection)
    }

    @Test
    fun `cell selection resets the header selection`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)
        grid.selectCell(2, 2)
        assertNull(grid.headerSelection)
        assertEquals(CellRange.single(2, 2), grid.selection)

        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        clickCell(grid, 2, 2)
        assertNull(grid.headerSelection)
        assertEquals(CellRange.single(2, 2), grid.selection)
        assertEquals(2, grid.activeRow)
        assertEquals(2, grid.activeCol)

        grid.headerPressed(Axis.COLUMNS, 1, shift = false, toggle = false)
        grid.selectArea(CellRange(1, 1, 2, 3))
        assertNull(grid.headerSelection)
        assertEquals(CellRange(1, 1, 2, 3), grid.selection)
    }

    @Test
    fun `keyboard movement resets the header selection`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
        pressKey(grid, KeyEvent.VK_DOWN)
        assertNull(grid.headerSelection)
        assertEquals(3, grid.activeRow)
        assertEquals(0, grid.activeCol)
        assertEquals(CellRange.single(3, 0), grid.selection)

        val blocked = newGrid()
        blocked.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
        pressKey(blocked, KeyEvent.VK_LEFT)
        assertNull(blocked.headerSelection)
        assertEquals(CellRange.single(2, 0), blocked.selection)
    }

    @Test
    fun `setSheet resets the header selection`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
        grid.setSheet(sheet, 1f)
        assertNull(grid.headerSelection)
        // setSheet normalises the initial selection to the merged region at (0, 0),
        // the same way updateSheet does; the sample's title row is merged (0,0)-(0,5).
        assertEquals(CellRange(0, 0, 0, 5), grid.selection)
    }

    @Test
    fun `updateSheet resets the header selection`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
        grid.updateSheet(sheet)
        assertNull(grid.headerSelection)
    }

    @Test
    fun `updateCellValues keeps the header selection when the size is unchanged`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)
        val reloaded = WorkbookParser.open(createFormattingSample(), Locale.US).sheets.first()
        grid.updateCellValues(reloaded)
        assertEquals(HeaderSelection(Axis.ROWS, listOf(1..1, 3..3)), grid.headerSelection)
    }

    @Test
    fun `updateCellValues clears the header selection when the size changes`() {
        val extended = sheet.extendedTo(65_536, 256, 65_536, 256)
        val grid = XlsGridComponent()
        grid.setSheet(extended, 1f)
        grid.headerPressed(Axis.ROWS, 20, shift = false, toggle = false)

        grid.updateCellValues(sheet)

        assertNull(grid.headerSelection)
        assertEquals(minOf(20, sheet.rowCount - 1), grid.activeRow)
        assertEquals(0, grid.activeCol)
    }

    @Test
    fun `select row and column for menu keep a containing header selection and collapse otherwise`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)

        grid.selectRowForMenu(3)
        assertEquals(HeaderSelection(Axis.ROWS, listOf(1..1, 3..3)), grid.headerSelection)

        grid.selectRowForMenu(2)
        assertEquals(HeaderSelection.single(Axis.ROWS, 2), grid.headerSelection)
        assertEquals(CellRange(2, 0, 2, sheet.colCount - 1), grid.selection)
        assertEquals(2, grid.activeRow)
        assertEquals(0, grid.activeCol)

        grid.headerPressed(Axis.COLUMNS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.COLUMNS, 3, shift = false, toggle = true)
        grid.selectColumnForMenu(1)
        assertEquals(HeaderSelection(Axis.COLUMNS, listOf(1..1, 3..3)), grid.headerSelection)
        grid.selectColumnForMenu(2)
        assertEquals(HeaderSelection.single(Axis.COLUMNS, 2), grid.headerSelection)

        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)
        grid.selectColumnForMenu(4)
        assertEquals(HeaderSelection.single(Axis.COLUMNS, 4), grid.headerSelection)
    }

    @Test
    fun `selectAllCells selects the whole sheet and resets the header selection`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
        grid.selectAllCells()

        assertNull(grid.headerSelection)
        assertEquals(CellRange(0, 0, sheet.rowCount - 1, sheet.colCount - 1), grid.selection)
        assertEquals(0, grid.activeRow)
        assertEquals(0, grid.activeCol)
    }

    @Test
    fun `header selection is a no-op when disabled`() {
        val grid = newGrid()
        grid.selectCell(2, 2)
        grid.headerSelectionEnabled = false

        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        grid.selectAllCells()

        assertNull(grid.headerSelection)
        assertEquals(CellRange.single(2, 2), grid.selection)
        assertEquals(2, grid.activeRow)
        assertEquals(2, grid.activeCol)
    }

    @Test
    fun `right click inside a header selected row keeps the header selection`() {
        val grid = newGrid()
        grid.editingEnabled = true
        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)
        var popup: Pair<Int, Int>? = null
        grid.onPopup = { row, col, _ -> popup = row to col }

        rightClick(grid, 3, 2)

        assertEquals(HeaderSelection(Axis.ROWS, listOf(1..1, 3..3)), grid.headerSelection)
        assertEquals(3 to 2, popup)
    }

    @Test
    fun `right click outside a header selected row collapses to the clicked cell`() {
        val grid = newGrid()
        grid.editingEnabled = true
        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        var popup: Pair<Int, Int>? = null
        grid.onPopup = { row, col, _ -> popup = row to col }

        rightClick(grid, 4, 2)

        assertNull(grid.headerSelection)
        assertEquals(CellRange.single(4, 2), grid.selection)
        assertEquals(4 to 2, popup)
    }

    @Test
    fun `selection queries follow a plain cell block`() {
        val grid = newGrid()
        grid.selectArea(CellRange(1, 1, 2, 3))

        assertFalse(grid.hasMultiHeaderSelection)
        assertEquals(listOf(CellRange(1, 1, 2, 3)), grid.selectionRanges())
        assertEquals(listOf(1..2), grid.selectedRowRanges())
        assertEquals(listOf(1..3), grid.selectedColumnRanges())
        assertTrue(grid.isCellInSelection(1, 1))
        assertTrue(grid.isCellInSelection(2, 3))
        assertFalse(grid.isCellInSelection(0, 1))
        assertFalse(grid.isCellInSelection(1, 4))
        assertFalse(grid.isHeaderRowSelected(1))
        assertFalse(grid.isHeaderColumnSelected(1))
        assertNull(grid.rowHeaderRange(1))
        assertNull(grid.columnHeaderRange(1))
    }

    @Test
    fun `selection queries follow a contiguous row header selection`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, 3, shift = true, toggle = false)

        assertTrue(grid.hasMultiHeaderSelection)
        assertEquals(listOf(CellRange(1, 0, 3, sheet.colCount - 1)), grid.selectionRanges())
        assertEquals(listOf(1..3), grid.selectedRowRanges())
        assertTrue(grid.selectedColumnRanges().isEmpty())
        assertTrue(grid.isCellInSelection(2, 5))
        assertFalse(grid.isCellInSelection(0, 0))
        assertTrue(grid.isHeaderRowSelected(2))
        assertFalse(grid.isHeaderRowSelected(4))
        assertEquals(1..3, grid.rowHeaderRange(2))
        assertNull(grid.rowHeaderRange(0))
        assertFalse(grid.isHeaderColumnSelected(1))
        assertNull(grid.columnHeaderRange(1))
    }

    @Test
    fun `selection queries follow a multi range row header selection`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)

        assertTrue(grid.hasMultiHeaderSelection)
        assertEquals(
            listOf(
                CellRange(1, 0, 1, sheet.colCount - 1),
                CellRange(3, 0, 3, sheet.colCount - 1),
            ),
            grid.selectionRanges(),
        )
        assertEquals(listOf(1..1, 3..3), grid.selectedRowRanges())
        assertTrue(grid.selectedColumnRanges().isEmpty())
        assertTrue(grid.isCellInSelection(1, 5))
        assertTrue(grid.isCellInSelection(3, 0))
        assertTrue(grid.isCellInSelection(3, sheet.colCount - 1))
        assertFalse(grid.isCellInSelection(2, 0))
        assertEquals(1..1, grid.rowHeaderRange(1))
        assertNull(grid.rowHeaderRange(2))
        assertEquals(3..3, grid.rowHeaderRange(3))
        assertFalse(grid.isHeaderRowSelected(2))
        assertFalse(grid.isHeaderColumnSelected(1))
    }

    @Test
    fun `selection queries follow a multi range column header selection`() {
        val grid = newGrid()
        grid.headerPressed(Axis.COLUMNS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.COLUMNS, 3, shift = false, toggle = true)

        assertTrue(grid.hasMultiHeaderSelection)
        assertEquals(
            listOf(
                CellRange(0, 1, sheet.rowCount - 1, 1),
                CellRange(0, 3, sheet.rowCount - 1, 3),
            ),
            grid.selectionRanges(),
        )
        assertTrue(grid.selectedRowRanges().isEmpty())
        assertEquals(listOf(1..1, 3..3), grid.selectedColumnRanges())
        assertTrue(grid.isCellInSelection(0, 1))
        assertTrue(grid.isCellInSelection(5, 3))
        assertFalse(grid.isCellInSelection(5, 2))
        assertEquals(3..3, grid.columnHeaderRange(3))
        assertNull(grid.columnHeaderRange(2))
        assertTrue(grid.isHeaderColumnSelected(1))
        assertFalse(grid.isHeaderColumnSelected(2))
        assertFalse(grid.isHeaderRowSelected(0))
        assertNull(grid.rowHeaderRange(0))
    }

    @Test
    fun `selection block copies the selected rows only`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)
        val cols = minOf(sheet.usedCols, sheet.colCount)

        val block = grid.selectionBlock()!!

        assertEquals(2, block.rowCount)
        assertEquals(cols, block.colCount)
        for ((blockRow, sourceRow) in listOf(1, 3).withIndex()) {
            for (col in 0 until cols) {
                val expected = sheet.cell(sourceRow, col)
                val actual = block.rows[blockRow][col]
                assertEquals(expected?.text ?: "", actual.text)
                assertEquals(expected?.styleId ?: 0, actual.styleId)
            }
        }
    }

    @Test
    fun `selection block copies the selected columns only`() {
        val grid = newGrid()
        grid.headerPressed(Axis.COLUMNS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.COLUMNS, 4, shift = false, toggle = true)
        val rows = minOf(sheet.usedRows, sheet.rowCount)

        val block = grid.selectionBlock()!!

        assertEquals(rows, block.rowCount)
        assertEquals(2, block.colCount)
        for (row in 0 until rows) {
            for ((blockCol, sourceCol) in listOf(1, 4).withIndex()) {
                val expected = sheet.cell(row, sourceCol)
                val actual = block.rows[row][blockCol]
                assertEquals(expected?.text ?: "", actual.text)
                assertEquals(expected?.styleId ?: 0, actual.styleId)
            }
        }
    }

    @Test
    fun `single header selection keeps the old copy range and block`() {
        val grid = newGrid()
        grid.selectRow(1)
        val cols = minOf(sheet.usedCols, sheet.colCount)
        assertEquals(CellRange(1, 0, 1, cols - 1), grid.copyRange())
        val rowBlock = grid.selectionBlock()!!
        assertEquals(1, rowBlock.rowCount)
        assertEquals(cols, rowBlock.colCount)
        for (col in 0 until cols) {
            assertEquals(sheet.cell(1, col)?.text ?: "", rowBlock.rows[0][col].text)
        }

        grid.selectColumn(1)
        val rows = minOf(sheet.usedRows, sheet.rowCount)
        assertEquals(CellRange(0, 1, rows - 1, 1), grid.copyRange())
        val colBlock = grid.selectionBlock()!!
        assertEquals(rows, colBlock.rowCount)
        assertEquals(1, colBlock.colCount)
        for (row in 0 until rows) {
            assertEquals(sheet.cell(row, 1)?.text ?: "", colBlock.rows[row][0].text)
        }
    }

    @Test
    fun `multi range copyRange reports the first range`() {
        val grid = newGrid()
        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)
        val cols = minOf(sheet.usedCols, sheet.colCount)
        assertEquals(CellRange(1, 0, 1, cols - 1), grid.copyRange())
    }

    @Test
    fun `too large a header selection warns and returns no block`() {
        val extended = sheet.extendedTo(65_536, 256, 65_536, 256)
        val grid = XlsGridComponent()
        grid.setSheet(extended, 1f)
        grid.headerPressed(Axis.ROWS, 0, shift = false, toggle = false)
        grid.headerDragged(Axis.ROWS, 65_535)
        var warned = false
        grid.onClipboardWarning = { warned = true }

        assertNull(grid.selectionBlock())
        assertTrue(warned)
    }

    @Test
    fun `header press commits a pending edit and keeps it open when rejected`() {
        val grid = newGrid()
        grid.editingEnabled = true
        grid.onCellEditCommitted = { _, _, _ -> true }
        grid.beginEdit(2, 2, initialText = "x")
        grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        assertFalse(grid.isEditing)
        assertEquals(HeaderSelection.single(Axis.ROWS, 1), grid.headerSelection)

        grid.onCellEditCommitted = { _, _, _ -> false }
        grid.beginEdit(2, 2, initialText = "y")
        grid.headerPressed(Axis.ROWS, 4, shift = false, toggle = false)
        assertTrue(grid.isEditing)
        assertEquals(HeaderSelection.single(Axis.ROWS, 1), grid.headerSelection)
        grid.cancelEdit()
    }

    @Test
    fun `select all cells commits a pending edit and stays put when rejected`() {
        val grid = newGrid()
        grid.editingEnabled = true
        grid.onCellEditCommitted = { _, _, _ -> true }
        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
        grid.beginEdit(2, 2, initialText = "x")
        grid.selectAllCells()

        assertFalse(grid.isEditing)
        assertNull(grid.headerSelection)
        assertEquals(CellRange(0, 0, sheet.rowCount - 1, sheet.colCount - 1), grid.selection)
        assertEquals(0, grid.activeRow)
        assertEquals(0, grid.activeCol)

        grid.onCellEditCommitted = { _, _, _ -> false }
        grid.selectCell(2, 2)
        grid.beginEdit(2, 2, initialText = "y")
        grid.selectAllCells()

        assertTrue(grid.isEditing)
        assertEquals(CellRange.single(2, 2), grid.selection)
        assertEquals(2, grid.activeRow)
        assertEquals(2, grid.activeCol)
        grid.cancelEdit()
    }

    @Test
    fun `select row and column for menu do not leave a drag armed`() {
        val grid = newGrid()
        grid.selectRowForMenu(2)
        grid.headerDragged(Axis.ROWS, 5)
        assertEquals(HeaderSelection.single(Axis.ROWS, 2), grid.headerSelection)
        assertEquals(CellRange(2, 0, 2, sheet.colCount - 1), grid.selection)

        grid.selectColumnForMenu(1)
        grid.headerDragged(Axis.COLUMNS, 4)
        assertEquals(HeaderSelection.single(Axis.COLUMNS, 1), grid.headerSelection)
        assertEquals(CellRange(0, 1, sheet.rowCount - 1, 1), grid.selection)
    }

    @Test
    fun `hasMultiHeaderSelection is false for a single selected header`() {
        val grid = newGrid()
        grid.selectRow(2)
        assertNotNull(grid.headerSelection)
        assertFalse(grid.hasMultiHeaderSelection)
        grid.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)
        assertTrue(grid.hasMultiHeaderSelection)
    }
}
