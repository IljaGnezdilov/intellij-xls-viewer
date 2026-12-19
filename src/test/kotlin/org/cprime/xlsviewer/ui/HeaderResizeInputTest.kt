package org.cprime.xlsviewer.ui

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.model.HeaderSelection.Axis
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.parse.WorkbookParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Cursor
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Locale
import javax.swing.JComponent

/**
 * Synthetic mouse input driving row/column resizing through the owner-drawn headers: the border
 * press arms a drag instead of selecting the line, the drag moves the guide, the release fires
 * `onLineResize`, and the lost-release, cursor, popup and in-place-editor paths stay intact.
 */
class HeaderResizeInputTest {

    private fun fixture(
        rows: Int = 8,
        columns: Int = 6,
        hiddenRow: Int? = null,
        hiddenColumn: Int? = null,
    ): SheetModel {
        val workbook = HSSFWorkbook()
        try {
            val raw = workbook.createSheet("Data")
            for (r in 0 until rows) {
                val row = raw.createRow(r)
                row.heightInPoints = 20f
                for (c in 0 until columns) row.createCell(c).setCellValue("$r,$c")
            }
            for (c in 0 until columns) raw.setColumnWidth(c, (10 + c) * 256)
            if (hiddenRow != null) raw.getRow(hiddenRow).zeroHeight = true
            if (hiddenColumn != null) raw.setColumnHidden(hiddenColumn, true)
            val buffer = ByteArrayOutputStream()
            workbook.write(buffer)
            return WorkbookParser.open(buffer.toByteArray(), Locale.US).sheets.first()
        } finally {
            workbook.close()
        }
    }

    private fun newGrid(sheet: SheetModel, editable: Boolean = true): XlsGridComponent {
        val grid = XlsGridComponent()
        grid.editingEnabled = editable
        grid.setSheet(sheet, 1f)
        return grid
    }

    private val sheet = fixture()
    private val events = mutableListOf<Triple<Axis, Int, Float>>()
    private val grid = newGrid(sheet).also { g ->
        g.onLineResize = { axis, index, size -> events.add(Triple(axis, index, size)) }
    }
    private val rowHeader = XlsRowHeader(grid)
    private val columnHeader = XlsColumnHeader(grid)

    private fun rowEdge(g: XlsGridComponent, row: Int): Int = g.geometry.rowY[row + 1]

    private fun colEdge(g: XlsGridComponent, col: Int): Int = g.geometry.colX[col + 1]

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
            MouseEvent(target, MouseEvent.MOUSE_EXITED, System.currentTimeMillis(), modifiers, x, y, 0, false, MouseEvent.NOBUTTON),
        )
    }

    private fun move(target: JComponent, x: Int, y: Int) {
        target.dispatchEvent(
            MouseEvent(target, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0, x, y, 0, false, MouseEvent.NOBUTTON),
        )
    }

    // ------------------------------------------------------------------ resize drags

    @Test
    fun `dragging a column border resizes the column and clears the guide`() {
        val edge = colEdge(grid, 1)
        press(columnHeader, edge, 2)
        assertTrue(grid.isResizingLine)
        assertNull(grid.headerSelection)
        drag(columnHeader, edge + 30, 2)
        assertEquals(LineResizeGuide(Axis.COLUMNS, edge + 30), grid.resizeGuide)
        assertTrue(events.isEmpty())
        release(columnHeader, edge + 30, 2)

        assertFalse(grid.isResizingLine)
        assertNull(grid.resizeGuide)
        assertEquals(listOf(Triple(Axis.COLUMNS, 1, sheet.colWidths[1] + 30f)), events)
    }

    @Test
    fun `dragging a row border resizes the row and clears the guide`() {
        val edge = rowEdge(grid, 2)
        press(rowHeader, 2, edge)
        assertTrue(grid.isResizingLine)
        assertNull(grid.headerSelection)
        drag(rowHeader, 2, edge + 30)
        assertEquals(LineResizeGuide(Axis.ROWS, edge + 30), grid.resizeGuide)
        release(rowHeader, 2, edge + 30)

        assertFalse(grid.isResizingLine)
        assertNull(grid.resizeGuide)
        assertEquals(listOf(Triple(Axis.ROWS, 2, sheet.rowHeights[2] + 30f)), events)
    }

    // ------------------------------------------------------------------ selection regressions

    @Test
    fun `pressing the middle of a header still selects the line`() {
        press(columnHeader, colX(1), 2)
        release(columnHeader, colX(1), 2)
        assertEquals(HeaderSelection.single(Axis.COLUMNS, 1), grid.headerSelection)
        assertFalse(grid.isResizingLine)

        press(rowHeader, 2, rowY(2))
        release(rowHeader, 2, rowY(2))
        assertEquals(HeaderSelection.single(Axis.ROWS, 2), grid.headerSelection)
        assertFalse(grid.isResizingLine)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `a border press selects the line as before while editing is disabled`() {
        val disabled = newGrid(sheet, editable = false)
        disabled.onLineResize = { axis, index, size -> events.add(Triple(axis, index, size)) }
        val disabledRowHeader = XlsRowHeader(disabled)
        val disabledColumnHeader = XlsColumnHeader(disabled)
        val control = newGrid(sheet)
        val controlRowHeader = XlsRowHeader(control)
        val controlColumnHeader = XlsColumnHeader(control)

        val x = colEdge(disabled, 1)
        val y = rowEdge(disabled, 2)
        assertNull(disabled.lineResizeEdgeAt(Axis.COLUMNS, x))
        assertNull(disabled.lineResizeEdgeAt(Axis.ROWS, y))

        press(disabledColumnHeader, x, 2)
        release(disabledColumnHeader, x, 2)
        press(controlColumnHeader, x, 2)
        release(controlColumnHeader, x, 2)
        assertNotNull(disabled.headerSelection)
        assertEquals(Axis.COLUMNS, disabled.headerSelection?.axis)
        assertEquals(control.headerSelection, disabled.headerSelection)

        press(disabledRowHeader, 2, y)
        release(disabledRowHeader, 2, y)
        press(controlRowHeader, 2, y)
        release(controlRowHeader, 2, y)
        assertNotNull(disabled.headerSelection)
        assertEquals(Axis.ROWS, disabled.headerSelection?.axis)
        assertEquals(control.headerSelection, disabled.headerSelection)

        assertFalse(disabled.isResizingLine)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `spare and hidden lines are not resize targets and get selected as before`() {
        val padded = fixture(rows = 50, columns = 12).padded(1000, 1000)
        val spareGrid = newGrid(padded)
        spareGrid.spareTail = true
        spareGrid.onLineResize = { axis, index, size -> events.add(Triple(axis, index, size)) }
        val spareColumnHeader = XlsColumnHeader(spareGrid)
        val spareRowHeader = XlsRowHeader(spareGrid)

        val spareColEdge = spareGrid.geometry.totalWidth
        assertTrue(spareGrid.isSpareColumn(padded.colCount - 1))
        assertNull(spareGrid.lineResizeEdgeAt(Axis.COLUMNS, spareColEdge))
        press(spareColumnHeader, spareColEdge, 2)
        release(spareColumnHeader, spareColEdge, 2)
        assertEquals(HeaderSelection.single(Axis.COLUMNS, padded.colCount - 1), spareGrid.headerSelection)
        assertFalse(spareGrid.isResizingLine)

        val spareRowEdge = spareGrid.geometry.totalHeight
        assertTrue(spareGrid.isSpareRow(padded.rowCount - 1))
        assertNull(spareGrid.lineResizeEdgeAt(Axis.ROWS, spareRowEdge))
        press(spareRowHeader, 2, spareRowEdge)
        release(spareRowHeader, 2, spareRowEdge)
        assertEquals(HeaderSelection.single(Axis.ROWS, padded.rowCount - 1), spareGrid.headerSelection)
        assertFalse(spareGrid.isResizingLine)

        val hidden = fixture(hiddenRow = 2, hiddenColumn = 2)
        val hiddenGrid = newGrid(hidden)
        hiddenGrid.onLineResize = { axis, index, size -> events.add(Triple(axis, index, size)) }
        val hiddenRowHeader = XlsRowHeader(hiddenGrid)
        val hiddenColumnHeader = XlsColumnHeader(hiddenGrid)
        val control = newGrid(hidden)
        val controlRowHeader = XlsRowHeader(control)
        val controlColumnHeader = XlsColumnHeader(control)

        val hiddenColBoundary = hiddenGrid.geometry.colX[3]
        assertNull(hiddenGrid.lineResizeEdgeAt(Axis.COLUMNS, hiddenColBoundary))
        press(hiddenColumnHeader, hiddenColBoundary, 2)
        release(hiddenColumnHeader, hiddenColBoundary, 2)
        press(controlColumnHeader, hiddenColBoundary, 2)
        release(controlColumnHeader, hiddenColBoundary, 2)
        assertNotNull(hiddenGrid.headerSelection)
        assertEquals(control.headerSelection, hiddenGrid.headerSelection)
        assertFalse(hiddenGrid.isResizingLine)

        val hiddenRowBoundary = hiddenGrid.geometry.rowY[3]
        assertNull(hiddenGrid.lineResizeEdgeAt(Axis.ROWS, hiddenRowBoundary))
        press(hiddenRowHeader, 2, hiddenRowBoundary)
        release(hiddenRowHeader, 2, hiddenRowBoundary)
        press(controlRowHeader, 2, hiddenRowBoundary)
        release(controlRowHeader, 2, hiddenRowBoundary)
        assertNotNull(hiddenGrid.headerSelection)
        assertEquals(control.headerSelection, hiddenGrid.headerSelection)
        assertFalse(hiddenGrid.isResizingLine)

        assertTrue(events.isEmpty())
    }

    // ------------------------------------------------------------------ lost release, popup, editor

    @Test
    fun `a resize whose release was lost is cancelled when the pointer leaves the header`() {
        val edge = colEdge(grid, 1)
        press(columnHeader, edge, 2)
        drag(columnHeader, edge + 30, 2)
        assertNotNull(grid.resizeGuide)

        exit(columnHeader, edge + 30, 2)
        assertFalse(grid.isResizingLine)
        assertNull(grid.resizeGuide)

        // A later drag and release without a new border press must not fire the listener.
        drag(columnHeader, edge + 40, 2)
        assertNull(grid.resizeGuide)
        release(columnHeader, edge + 40, 2)
        assertTrue(events.isEmpty())

        val rowStart = rowEdge(grid, 2)
        press(rowHeader, 2, rowStart)
        drag(rowHeader, 2, rowStart + 30)
        assertNotNull(grid.resizeGuide)
        exit(rowHeader, 2, rowStart + 30)
        assertFalse(grid.isResizingLine)
        assertNull(grid.resizeGuide)
        drag(rowHeader, 2, rowStart + 40)
        release(rowHeader, 2, rowStart + 40)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `leaving the header with the button still held keeps the resize alive`() {
        val edge = colEdge(grid, 1)
        press(columnHeader, edge, 2)
        drag(columnHeader, edge + 10, 2)
        exit(columnHeader, edge + 10, 2, modifiers = InputEvent.BUTTON1_DOWN_MASK)
        assertTrue(grid.isResizingLine)
        drag(columnHeader, edge + 30, 2)
        release(columnHeader, edge + 30, 2)
        assertEquals(listOf(Triple(Axis.COLUMNS, 1, sheet.colWidths[1] + 30f)), events)
    }

    @Test
    fun `the cursor changes over a border and resets away from it and on exit`() {
        val eResize = Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)
        val sResize = Cursor.getPredefinedCursor(Cursor.S_RESIZE_CURSOR)
        val default = Cursor.getPredefinedCursor(Cursor.DEFAULT_CURSOR)

        move(columnHeader, colEdge(grid, 1), 2)
        assertEquals(eResize, columnHeader.cursor)
        move(columnHeader, colX(1), 2)
        assertEquals(default, columnHeader.cursor)
        move(columnHeader, colEdge(grid, 1), 2)
        assertEquals(eResize, columnHeader.cursor)
        exit(columnHeader, colEdge(grid, 1), 2)
        assertEquals(default, columnHeader.cursor)

        move(rowHeader, 2, rowEdge(grid, 2))
        assertEquals(sResize, rowHeader.cursor)
        move(rowHeader, 2, rowY(2))
        assertEquals(default, rowHeader.cursor)
        move(rowHeader, 2, rowEdge(grid, 2))
        assertEquals(sResize, rowHeader.cursor)
        exit(rowHeader, 2, rowEdge(grid, 2))
        assertEquals(default, rowHeader.cursor)
    }

    @Test
    fun `a popup press on a border opens the menu as before and does not start a resize`() {
        var popups = 0
        columnHeader.onPopup = { _, _ -> popups++ }
        rowHeader.onPopup = { _, _ -> popups++ }

        val edge = colEdge(grid, 1)
        press(columnHeader, edge, 2, modifiers = InputEvent.BUTTON3_DOWN_MASK, button = MouseEvent.BUTTON3)
        assertFalse(grid.isResizingLine)
        release(columnHeader, edge, 2, button = MouseEvent.BUTTON3, popup = true)
        assertEquals(1, popups)
        assertFalse(grid.isResizingLine)
        assertNull(grid.headerSelection)

        press(columnHeader, edge, 2, popup = true)
        assertEquals(2, popups)
        assertFalse(grid.isResizingLine)
        release(columnHeader, edge, 2)
        assertNull(grid.headerSelection)

        val rowStart = rowEdge(grid, 2)
        press(rowHeader, 2, rowStart, modifiers = InputEvent.BUTTON3_DOWN_MASK, button = MouseEvent.BUTTON3)
        release(rowHeader, 2, rowStart, button = MouseEvent.BUTTON3, popup = true)
        assertEquals(3, popups)
        assertFalse(grid.isResizingLine)
        assertNull(grid.headerSelection)

        assertTrue(events.isEmpty())
    }

    @Test
    fun `a border press commits an open cell editor first and refuses when the commit is rejected`() {
        val committed = mutableListOf<Triple<Int, Int, String>>()
        grid.onCellEditCommitted = { row, col, text ->
            committed.add(Triple(row, col, text))
            true
        }
        grid.beginEdit(1, 1, initialText = "x")
        assertTrue(grid.isEditing)

        val edge = rowEdge(grid, 2)
        press(rowHeader, 2, edge)
        assertFalse(grid.isEditing)
        assertEquals(listOf(Triple(1, 1, "x")), committed)
        assertTrue(grid.isResizingLine)
        drag(rowHeader, 2, edge + 30)
        release(rowHeader, 2, edge + 30)
        assertEquals(listOf(Triple(Axis.ROWS, 2, sheet.rowHeights[2] + 30f)), events)

        events.clear()
        grid.onCellEditCommitted = { _, _, _ -> false }
        grid.beginEdit(1, 1, initialText = "y")
        assertTrue(grid.isEditing)
        press(rowHeader, 2, edge)
        assertTrue(grid.isEditing)
        assertFalse(grid.isResizingLine)
        drag(rowHeader, 2, edge + 30)
        release(rowHeader, 2, edge + 30)
        assertTrue(events.isEmpty())
        assertNull(grid.headerSelection)
        grid.cancelEdit()
    }

    // ------------------------------------------------------------------ guide rendering

    @Test
    fun `guide segment is painted in the headers in the accent colour and disappears after cancel`() {
        val accent = grid.theme.accent.rgb
        val columnWidth = grid.preferredSize.width
        val columnHeight = grid.headerHeight()
        val rowWidth = grid.rowHeaderWidth()
        val rowHeight = grid.preferredSize.height

        val colStart = colEdge(grid, 1)
        press(columnHeader, colStart, 2)
        drag(columnHeader, colStart + 30, 2)
        val colGuide = grid.resizeGuide!!
        assertEquals(LineResizeGuide(Axis.COLUMNS, colStart + 30), colGuide)
        assertEquals(accent, paint(columnHeader, columnWidth, columnHeight).getRGB(colGuide.position, 2))

        val rowStart = rowEdge(grid, 2)
        press(rowHeader, 2, rowStart)
        drag(rowHeader, 2, rowStart + 30)
        val rowGuide = grid.resizeGuide!!
        assertEquals(LineResizeGuide(Axis.ROWS, rowStart + 30), rowGuide)
        // The row guide belongs to the row header only; the column header drops the old column guide.
        assertEquals(accent, paint(rowHeader, rowWidth, rowHeight).getRGB(3, rowGuide.position))
        assertNotEquals(accent, paint(columnHeader, columnWidth, columnHeight).getRGB(colGuide.position, 2))

        exit(rowHeader, 2, rowStart + 30)
        assertNull(grid.resizeGuide)
        assertNotEquals(accent, paint(rowHeader, rowWidth, rowHeight).getRGB(3, rowGuide.position))
        assertTrue(events.isEmpty())
    }

    private fun paint(component: JComponent, width: Int, height: Int): BufferedImage {
        component.setSize(width, height)
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            component.paint(graphics)
        } finally {
            graphics.dispose()
        }
        return image
    }
}
