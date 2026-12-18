package org.cprime.xlsviewer.ui

import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.model.HeaderSelection.Axis
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createFormattingSample
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.util.Locale
import javax.swing.JComponent

/**
 * Synthetic mouse input on the owner-drawn row/column headers and the corner, plus the
 * selection mirroring used by the diff. Coordinates follow the grid geometry, as the headers
 * are hit-tested through [XlsGridComponent.rowAtViewportY]/[XlsGridComponent.colAtViewportX].
 */
class HeaderMouseInputTest {

    private val sampleSheet = WorkbookParser.open(createFormattingSample(), Locale.US).sheets.first()
    private val grid = XlsGridComponent().apply { setSheet(sampleSheet, 1f) }
    private val rowHeader = XlsRowHeader(grid)
    private val columnHeader = XlsColumnHeader(grid)
    private val corner = XlsCorner(grid)

    private fun rowY(row: Int): Int = grid.geometry.rowY[row] + grid.geometry.rowHeight(row) / 2

    private fun colX(col: Int): Int = grid.geometry.colX[col] + grid.geometry.colWidth(col) / 2

    private fun press(
        target: JComponent,
        x: Int,
        y: Int,
        modifiers: Int = InputEvent.BUTTON1_DOWN_MASK,
        button: Int = MouseEvent.BUTTON1,
        popup: Boolean = false,
    ) {
        target.dispatchEvent(
            MouseEvent(target, MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(), modifiers, x, y, 1, popup, button),
        )
    }

    private fun drag(
        target: JComponent,
        x: Int,
        y: Int,
        modifiers: Int = InputEvent.BUTTON1_DOWN_MASK,
        button: Int = MouseEvent.NOBUTTON,
    ) {
        target.dispatchEvent(
            MouseEvent(target, MouseEvent.MOUSE_DRAGGED, System.currentTimeMillis(), modifiers, x, y, 0, false, button),
        )
    }

    private fun release(
        target: JComponent,
        x: Int,
        y: Int,
        button: Int = MouseEvent.BUTTON1,
        popup: Boolean = false,
    ) {
        target.dispatchEvent(
            MouseEvent(target, MouseEvent.MOUSE_RELEASED, System.currentTimeMillis(), 0, x, y, 1, popup, button),
        )
    }

    private fun exit(
        target: JComponent,
        x: Int,
        y: Int,
        modifiers: Int = 0,
    ) {
        target.dispatchEvent(
            MouseEvent(
                target,
                MouseEvent.MOUSE_EXITED,
                System.currentTimeMillis(),
                modifiers,
                x,
                y,
                0,
                false,
                MouseEvent.NOBUTTON,
            ),
        )
    }

    private fun clickRow(row: Int, modifiers: Int = InputEvent.BUTTON1_DOWN_MASK) {
        val y = rowY(row)
        press(rowHeader, 2, y, modifiers)
        release(rowHeader, 2, y)
    }

    private fun clickColumn(col: Int, modifiers: Int = InputEvent.BUTTON1_DOWN_MASK) {
        val x = colX(col)
        press(columnHeader, x, 2, modifiers)
        release(columnHeader, x, 2)
    }

    @Test
    fun `pressing a row header selects the row and dragging extends it`() {
        press(rowHeader, 2, rowY(2))
        assertEquals(HeaderSelection.single(Axis.ROWS, 2), grid.headerSelection)
        assertEquals(CellRange(2, 0, 2, sampleSheet.colCount - 1), grid.selection)

        drag(rowHeader, 2, rowY(4))
        assertEquals(HeaderSelection.span(Axis.ROWS, 2, 4), grid.headerSelection)
        drag(rowHeader, 2, rowY(1))
        assertEquals(HeaderSelection.span(Axis.ROWS, 1, 2), grid.headerSelection)

        release(rowHeader, 2, rowY(1))
        drag(rowHeader, 2, rowY(5))
        assertEquals(HeaderSelection.span(Axis.ROWS, 1, 2), grid.headerSelection)

        press(rowHeader, 2, rowY(5))
        drag(rowHeader, 2, rowY(6))
        assertEquals(HeaderSelection.span(Axis.ROWS, 5, 6), grid.headerSelection)
        release(rowHeader, 2, rowY(6))
    }

    @Test
    fun `pressing a column header selects the column and dragging extends it`() {
        press(columnHeader, colX(1), 2)
        assertEquals(HeaderSelection.single(Axis.COLUMNS, 1), grid.headerSelection)
        assertEquals(CellRange(0, 1, sampleSheet.rowCount - 1, 1), grid.selection)

        drag(columnHeader, colX(3), 2)
        assertEquals(HeaderSelection.span(Axis.COLUMNS, 1, 3), grid.headerSelection)
        release(columnHeader, colX(3), 2)
        drag(columnHeader, colX(5), 2)
        assertEquals(HeaderSelection.span(Axis.COLUMNS, 1, 3), grid.headerSelection)
    }

    @Test
    fun `a drag whose release was lost stops when the pointer leaves the header`() {
        press(rowHeader, 2, rowY(2))
        exit(rowHeader, 2, rowY(2))
        drag(rowHeader, 2, rowY(5))
        assertEquals(HeaderSelection.single(Axis.ROWS, 2), grid.headerSelection)
        release(rowHeader, 2, rowY(5))

        press(columnHeader, colX(2), 2)
        exit(columnHeader, colX(2), 2)
        drag(columnHeader, colX(4), 2)
        assertEquals(HeaderSelection.single(Axis.COLUMNS, 2), grid.headerSelection)
        release(columnHeader, colX(4), 2)
    }

    @Test
    fun `leaving the header with the button still held keeps the drag alive`() {
        press(rowHeader, 2, rowY(2))
        exit(rowHeader, 2, rowY(2), modifiers = InputEvent.BUTTON1_DOWN_MASK)
        drag(rowHeader, 2, rowY(4))
        assertEquals(HeaderSelection.span(Axis.ROWS, 2, 4), grid.headerSelection)
        release(rowHeader, 2, rowY(4))
    }

    @Test
    fun `shift click extends from the anchor`() {
        clickRow(2)
        press(rowHeader, 2, rowY(5), modifiers = InputEvent.SHIFT_DOWN_MASK or InputEvent.BUTTON1_DOWN_MASK)
        release(rowHeader, 2, rowY(5))
        assertEquals(HeaderSelection.span(Axis.ROWS, 2, 5), grid.headerSelection)
        assertEquals(CellRange(2, 0, 5, sampleSheet.colCount - 1), grid.selection)

        press(rowHeader, 2, rowY(7), modifiers = InputEvent.SHIFT_DOWN_MASK or InputEvent.BUTTON1_DOWN_MASK)
        release(rowHeader, 2, rowY(7))
        assertEquals(HeaderSelection.span(Axis.ROWS, 2, 7), grid.headerSelection)

        clickColumn(1)
        clickColumn(4, modifiers = InputEvent.SHIFT_DOWN_MASK or InputEvent.BUTTON1_DOWN_MASK)
        assertEquals(HeaderSelection.span(Axis.COLUMNS, 1, 4), grid.headerSelection)
    }

    @Test
    fun `ctrl and meta clicks toggle rows and columns`() {
        clickRow(1)
        clickRow(3, modifiers = InputEvent.CTRL_DOWN_MASK or InputEvent.BUTTON1_DOWN_MASK)
        assertEquals(HeaderSelection(Axis.ROWS, listOf(1..1, 3..3)), grid.headerSelection)

        clickRow(3, modifiers = InputEvent.META_DOWN_MASK or InputEvent.BUTTON1_DOWN_MASK)
        assertEquals(HeaderSelection.single(Axis.ROWS, 1), grid.headerSelection)

        clickRow(5, modifiers = InputEvent.CTRL_DOWN_MASK or InputEvent.BUTTON1_DOWN_MASK)
        assertEquals(HeaderSelection(Axis.ROWS, listOf(1..1, 5..5)), grid.headerSelection)

        clickColumn(2)
        clickColumn(4, modifiers = InputEvent.CTRL_DOWN_MASK or InputEvent.BUTTON1_DOWN_MASK)
        assertEquals(HeaderSelection(Axis.COLUMNS, listOf(2..2, 4..4)), grid.headerSelection)
    }

    @Test
    fun `alt and non-left clicks on headers are ignored`() {
        grid.selectCell(2, 2)

        press(rowHeader, 2, rowY(3), modifiers = InputEvent.ALT_DOWN_MASK or InputEvent.BUTTON1_DOWN_MASK)
        release(rowHeader, 2, rowY(3))
        press(rowHeader, 2, rowY(3), modifiers = InputEvent.BUTTON2_DOWN_MASK, button = MouseEvent.BUTTON2)
        release(rowHeader, 2, rowY(3), button = MouseEvent.BUTTON2)
        press(rowHeader, 2, rowY(3), modifiers = InputEvent.BUTTON3_DOWN_MASK, button = MouseEvent.BUTTON3)
        release(rowHeader, 2, rowY(3), button = MouseEvent.BUTTON3)

        press(columnHeader, colX(3), 2, modifiers = InputEvent.ALT_DOWN_MASK or InputEvent.BUTTON1_DOWN_MASK)
        release(columnHeader, colX(3), 2)
        press(columnHeader, colX(3), 2, modifiers = InputEvent.BUTTON2_DOWN_MASK, button = MouseEvent.BUTTON2)
        release(columnHeader, colX(3), 2, button = MouseEvent.BUTTON2)

        assertNull(grid.headerSelection)
        assertEquals(CellRange.single(2, 2), grid.selection)
        assertEquals(2, grid.activeRow)
        assertEquals(2, grid.activeCol)
    }

    @Test
    fun `dragging with a non-left button does not extend the selection`() {
        grid.selectCell(1, 1)

        press(rowHeader, 2, rowY(2), modifiers = InputEvent.BUTTON2_DOWN_MASK, button = MouseEvent.BUTTON2)
        drag(rowHeader, 2, rowY(4), modifiers = InputEvent.BUTTON2_DOWN_MASK, button = MouseEvent.BUTTON2)
        release(rowHeader, 2, rowY(4), button = MouseEvent.BUTTON2)
        drag(rowHeader, 2, rowY(5), modifiers = InputEvent.BUTTON1_DOWN_MASK)

        press(columnHeader, colX(2), 2, modifiers = InputEvent.BUTTON3_DOWN_MASK, button = MouseEvent.BUTTON3)
        drag(columnHeader, colX(4), 2, modifiers = InputEvent.BUTTON3_DOWN_MASK, button = MouseEvent.BUTTON3)
        release(columnHeader, colX(4), 2, button = MouseEvent.BUTTON3)
        drag(columnHeader, colX(5), 2, modifiers = InputEvent.BUTTON1_DOWN_MASK)

        assertNull(grid.headerSelection)
        assertEquals(CellRange.single(1, 1), grid.selection)
    }

    @Test
    fun `corner press selects every cell and resets the header selection`() {
        clickRow(3)
        press(corner, 2, 2)
        release(corner, 2, 2)

        assertNull(grid.headerSelection)
        assertEquals(CellRange(0, 0, sampleSheet.rowCount - 1, sampleSheet.colCount - 1), grid.selection)
        assertEquals(0, grid.activeRow)
        assertEquals(0, grid.activeCol)
    }

    @Test
    fun `corner and header input is ignored while header selection is disabled`() {
        grid.selectCell(2, 2)
        grid.headerSelectionEnabled = false

        press(corner, 2, 2)
        release(corner, 2, 2)
        clickRow(3)
        clickColumn(3)

        assertNull(grid.headerSelection)
        assertEquals(CellRange.single(2, 2), grid.selection)
        assertEquals(2, grid.activeRow)
        assertEquals(2, grid.activeCol)
    }

    @Test
    fun `copySelectionFrom mirrors the header selection and drops the drag state`() {
        val source = XlsGridComponent().apply { setSheet(sampleSheet, 1f) }
        source.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
        source.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)

        val target = XlsGridComponent().apply { setSheet(sampleSheet, 1f) }
        var notified = 0
        target.onSelectionChanged = { notified++ }

        target.copySelectionFrom(source)

        assertEquals(HeaderSelection(Axis.ROWS, listOf(1..1, 3..3)), target.headerSelection)
        assertEquals(source.selection, target.selection)
        assertEquals(source.activeRow, target.activeRow)
        assertEquals(source.activeCol, target.activeCol)
        assertEquals(1, notified)

        target.headerDragged(Axis.ROWS, 5)
        assertEquals(HeaderSelection(Axis.ROWS, listOf(1..1, 3..3)), target.headerSelection)

        source.selectCell(4, 5)
        target.copySelectionFrom(source)
        assertNull(target.headerSelection)
        assertEquals(CellRange.single(4, 5), target.selection)
        assertEquals(4, target.activeRow)
        assertEquals(5, target.activeCol)
        assertEquals(2, notified)
    }
}
