package org.cprime.xlsviewer.ui

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.model.HeaderSelection.Axis
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.parse.LineMetrics
import org.cprime.xlsviewer.parse.WorkbookParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Point
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Locale
import javax.swing.JPanel
import javax.swing.JScrollPane
import kotlin.math.roundToInt

/**
 * Row/column border resizing in the grid: the hit zone of a border, the drag state machine, the
 * guide line, and [XlsGridComponent.updateSheetMetrics] preserving the view state. The header
 * mouse handling is a separate step; here the resize methods are driven directly.
 */
class LineResizeGridTest {

    private fun fixture(
        rows: Int = 8,
        columns: Int = 6,
        hiddenRow: Int? = null,
        hiddenColumn: Int? = null,
        freezeRows: Int = 0,
        freezeCols: Int = 0,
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
            if (freezeRows > 0 || freezeCols > 0) raw.createFreezePane(freezeCols, freezeRows)
            val buffer = ByteArrayOutputStream()
            workbook.write(buffer)
            return WorkbookParser.open(buffer.toByteArray(), Locale.US).sheets.first()
        } finally {
            workbook.close()
        }
    }

    private fun newGrid(sheet: SheetModel, zoom: Float = 1f, editable: Boolean = true): XlsGridComponent {
        val grid = XlsGridComponent()
        grid.editingEnabled = editable
        grid.setSheet(sheet, zoom)
        return grid
    }

    private fun rowEdge(grid: XlsGridComponent, row: Int): Int = grid.geometry.rowY[row + 1]

    private fun colEdge(grid: XlsGridComponent, col: Int): Int = grid.geometry.colX[col + 1]

    /** Places [grid] in a small scroll pane with the given viewport origin, laid out like a real editor. */
    private fun scrolled(grid: XlsGridComponent, x: Int, y: Int) {
        val scroll = JScrollPane(grid)
        val root = JPanel(BorderLayout())
        root.add(scroll, BorderLayout.CENTER)
        root.setSize(300, 200)
        layoutTree(root)
        scroll.viewport.viewPosition = Point(x, y)
        layoutTree(root)
    }

    private fun layoutTree(component: Component) {
        if (component is Container) {
            component.doLayout()
            for (child in component.components) layoutTree(child)
        }
    }

    // ------------------------------------------------------------------ hit testing

    @Test
    fun `border hit test accepts the edge and the hot zone around it`() {
        val sheet = fixture()
        val grid = newGrid(sheet)
        grid.onLineResize = { _, _, _ -> }

        val columnEdge = colEdge(grid, 2)
        for (offset in listOf(0, -1, 1, -3, 3)) {
            assertEquals(2, grid.lineResizeEdgeAt(Axis.COLUMNS, columnEdge + offset), "column offset $offset")
        }
        assertNull(grid.lineResizeEdgeAt(Axis.COLUMNS, columnEdge + 10))
        assertNull(grid.lineResizeEdgeAt(Axis.COLUMNS, columnEdge - 10))

        val rowEdge = rowEdge(grid, 2)
        for (offset in listOf(0, -1, 1, -3, 3)) {
            assertEquals(2, grid.lineResizeEdgeAt(Axis.ROWS, rowEdge + offset), "row offset $offset")
        }
        assertNull(grid.lineResizeEdgeAt(Axis.ROWS, rowEdge + 10))
        assertNull(grid.lineResizeEdgeAt(Axis.ROWS, rowEdge - 10))
    }

    @Test
    fun `frozen column boundary stays hittable after horizontal scrolling`() {
        val sheet = fixture(freezeCols = 1)
        val grid = newGrid(sheet)
        grid.onLineResize = { _, _, _ -> }
        scrolled(grid, x = 150, y = 0)
        val visible = grid.visibleRect
        assertEquals(150, visible.x)
        val boundary = visible.x + grid.geometry.colX[1]

        for (offset in listOf(0, -1, 1, -3, 3)) {
            assertEquals(0, grid.lineResizeEdgeAt(Axis.COLUMNS, boundary + offset), "offset $offset")
        }
        assertNull(grid.lineResizeEdgeAt(Axis.COLUMNS, boundary + 10))
        assertNull(grid.lineResizeEdgeAt(Axis.COLUMNS, boundary - 10))
        assertTrue(grid.beginLineResize(Axis.COLUMNS, 0, boundary))
        assertTrue(grid.isResizingLine)
        grid.cancelLineResize()
    }

    @Test
    fun `frozen row boundary stays hittable after vertical scrolling`() {
        val sheet = fixture(freezeRows = 1)
        val grid = newGrid(sheet)
        grid.onLineResize = { _, _, _ -> }
        scrolled(grid, x = 0, y = 100)
        val visible = grid.visibleRect
        assertEquals(100, visible.y)
        val boundary = visible.y + grid.geometry.rowY[1]

        for (offset in listOf(0, -1, 1, -3, 3)) {
            assertEquals(0, grid.lineResizeEdgeAt(Axis.ROWS, boundary + offset), "offset $offset")
        }
        assertNull(grid.lineResizeEdgeAt(Axis.ROWS, boundary + 20))
        assertNull(grid.lineResizeEdgeAt(Axis.ROWS, boundary - 10))
        assertTrue(grid.beginLineResize(Axis.ROWS, 0, boundary))
        assertTrue(grid.isResizingLine)
        grid.cancelLineResize()
    }

    @Test
    fun `first and last lines are hit when they are real`() {
        val sheet = fixture()
        val grid = newGrid(sheet)
        grid.onLineResize = { _, _, _ -> }

        assertEquals(0, grid.lineResizeEdgeAt(Axis.COLUMNS, colEdge(grid, 0)))
        assertEquals(0, grid.lineResizeEdgeAt(Axis.COLUMNS, colEdge(grid, 0) - 2))
        assertEquals(sheet.colCount - 1, grid.lineResizeEdgeAt(Axis.COLUMNS, colEdge(grid, sheet.colCount - 1)))

        assertEquals(0, grid.lineResizeEdgeAt(Axis.ROWS, rowEdge(grid, 0)))
        assertEquals(0, grid.lineResizeEdgeAt(Axis.ROWS, rowEdge(grid, 0) - 2))
        assertEquals(sheet.rowCount - 1, grid.lineResizeEdgeAt(Axis.ROWS, rowEdge(grid, sheet.rowCount - 1)))
    }

    @Test
    fun `hit test is off while editing is disabled or no resize listener is set`() {
        val sheet = fixture()
        val disabled = newGrid(sheet, editable = false)
        disabled.onLineResize = { _, _, _ -> }
        assertNull(disabled.lineResizeEdgeAt(Axis.COLUMNS, colEdge(disabled, 1)))
        assertNull(disabled.lineResizeEdgeAt(Axis.ROWS, rowEdge(disabled, 1)))

        val unowned = newGrid(sheet)
        assertNull(unowned.lineResizeEdgeAt(Axis.COLUMNS, colEdge(unowned, 1)))
        assertNull(unowned.lineResizeEdgeAt(Axis.ROWS, rowEdge(unowned, 1)))
    }

    @Test
    fun `spare and hidden lines are not resize targets`() {
        val padded = fixture(rows = 50, columns = 12).padded(1000, 1000)
        val grid = newGrid(padded)
        grid.spareTail = true
        grid.onLineResize = { _, _, _ -> }
        assertTrue(grid.isSpareColumn(padded.colCount - 1))
        assertTrue(grid.isSpareRow(padded.rowCount - 1))
        assertNull(grid.lineResizeEdgeAt(Axis.COLUMNS, grid.geometry.totalWidth))
        assertNull(grid.lineResizeEdgeAt(Axis.ROWS, grid.geometry.totalHeight))
        // The border before the spare line still belongs to the last real line.
        assertEquals(padded.colCount - 2, grid.lineResizeEdgeAt(Axis.COLUMNS, grid.geometry.colX[padded.colCount - 1]))
        assertEquals(padded.rowCount - 2, grid.lineResizeEdgeAt(Axis.ROWS, grid.geometry.rowY[padded.rowCount - 1]))

        val hidden = fixture(hiddenRow = 2, hiddenColumn = 2)
        val hiddenGrid = newGrid(hidden)
        hiddenGrid.onLineResize = { _, _, _ -> }
        // Hidden lines have zero size, so the edge of the hidden line coincides with its neighbour's start.
        assertNull(hiddenGrid.lineResizeEdgeAt(Axis.COLUMNS, hiddenGrid.geometry.colX[3]))
        assertNull(hiddenGrid.lineResizeEdgeAt(Axis.ROWS, hiddenGrid.geometry.rowY[3]))
        assertEquals(3, hiddenGrid.lineResizeEdgeAt(Axis.COLUMNS, colEdge(hiddenGrid, 3)))
        assertEquals(3, hiddenGrid.lineResizeEdgeAt(Axis.ROWS, rowEdge(hiddenGrid, 3)))
    }

    // ------------------------------------------------------------------ drag state machine

    @Test
    fun `drag commits the new row and column size at zoom 1`() {
        val sheet = fixture()
        val grid = newGrid(sheet)
        var resized: Triple<Axis, Int, Float>? = null
        grid.onLineResize = { axis, index, size -> resized = Triple(axis, index, size) }

        val rowStart = rowEdge(grid, 2)
        assertTrue(grid.beginLineResize(Axis.ROWS, 2, rowStart))
        assertTrue(grid.isResizingLine)
        grid.dragLineResize(rowStart + 30)
        grid.finishLineResize()
        assertNotNull(resized)
        assertEquals(Axis.ROWS, resized!!.first)
        assertEquals(2, resized!!.second)
        assertEquals(sheet.rowHeights[2] + 30f, resized!!.third, 0.001f)

        resized = null
        val colStart = colEdge(grid, 1)
        assertTrue(grid.beginLineResize(Axis.COLUMNS, 1, colStart))
        grid.dragLineResize(colStart + 30)
        grid.finishLineResize()
        assertNotNull(resized)
        assertEquals(Axis.COLUMNS, resized!!.first)
        assertEquals(1, resized!!.second)
        assertEquals(sheet.colWidths[1] + 30f, resized!!.third, 0.001f)
    }

    @Test
    fun `drag converts screen pixels to model pixels at zoom 2`() {
        val sheet = fixture()
        val grid = newGrid(sheet, zoom = 2f)
        var resized: Triple<Axis, Int, Float>? = null
        grid.onLineResize = { axis, index, size -> resized = Triple(axis, index, size) }

        val start = rowEdge(grid, 2)
        assertTrue(grid.beginLineResize(Axis.ROWS, 2, start))
        grid.dragLineResize(start + 40)
        assertEquals(LineResizeGuide(Axis.ROWS, start + 40), grid.resizeGuide)
        grid.finishLineResize()
        assertNotNull(resized)
        assertEquals(sheet.rowHeights[2] + 20f, resized!!.third, 0.001f)
    }

    @Test
    fun `a click without movement or a clamped no-op does not invoke the listener`() {
        val sheet = fixture().withRowHeights(mapOf(2 to LineMetrics.MIN_ROW_HEIGHT_PX))
        val grid = newGrid(sheet)
        var calls = 0
        grid.onLineResize = { _, _, _ -> calls++ }

        val start = rowEdge(grid, 2)
        assertTrue(grid.beginLineResize(Axis.ROWS, 2, start))
        grid.finishLineResize()
        assertEquals(0, calls)

        assertTrue(grid.beginLineResize(Axis.ROWS, 2, start))
        grid.dragLineResize(start - 1) // clamped at the minimum, pointer moved less than 2 px
        grid.finishLineResize()
        assertEquals(0, calls)
    }

    @Test
    fun `drag clamps to the line size limits and keeps the guide within them`() {
        val sheet = fixture()
        val grid = newGrid(sheet)
        var resized: Triple<Axis, Int, Float>? = null
        grid.onLineResize = { axis, index, size -> resized = Triple(axis, index, size) }

        val rowStart = rowEdge(grid, 2)
        assertTrue(grid.beginLineResize(Axis.ROWS, 2, rowStart))
        grid.dragLineResize(rowStart - 10_000)
        assertEquals(
            LineResizeGuide(
                Axis.ROWS,
                rowStart + ((LineMetrics.MIN_ROW_HEIGHT_PX - sheet.rowHeights[2]) * grid.zoom).roundToInt(),
            ),
            grid.resizeGuide,
        )
        grid.finishLineResize()
        assertEquals(LineMetrics.MIN_ROW_HEIGHT_PX, resized!!.third, 0.001f)

        val rowMax = rowEdge(grid, 2)
        assertTrue(grid.beginLineResize(Axis.ROWS, 2, rowMax))
        grid.dragLineResize(rowMax + 10_000)
        assertEquals(
            LineResizeGuide(
                Axis.ROWS,
                rowMax + ((LineMetrics.MAX_ROW_HEIGHT_PX - sheet.rowHeights[2]) * grid.zoom).roundToInt(),
            ),
            grid.resizeGuide,
        )
        grid.finishLineResize()
        assertEquals(LineMetrics.MAX_ROW_HEIGHT_PX, resized!!.third, 0.001f)

        val colStart = colEdge(grid, 1)
        assertTrue(grid.beginLineResize(Axis.COLUMNS, 1, colStart))
        grid.dragLineResize(colStart - 10_000)
        grid.finishLineResize()
        assertEquals(LineMetrics.MIN_COL_WIDTH_PX, resized!!.third, 0.001f)

        val colMax = colEdge(grid, 1)
        assertTrue(grid.beginLineResize(Axis.COLUMNS, 1, colMax))
        grid.dragLineResize(colMax + 10_000)
        grid.finishLineResize()
        assertEquals(LineMetrics.MAX_COL_WIDTH_PX, resized!!.third, 0.001f)
    }

    @Test
    fun `finish clears the guide and cancel drops the drag without a callback`() {
        val sheet = fixture()
        val grid = newGrid(sheet)
        var calls = 0
        grid.onLineResize = { _, _, _ -> calls++ }

        val start = rowEdge(grid, 2)
        assertTrue(grid.beginLineResize(Axis.ROWS, 2, start))
        grid.dragLineResize(start + 30)
        assertNotNull(grid.resizeGuide)
        grid.finishLineResize()
        assertNull(grid.resizeGuide)
        assertFalse(grid.isResizingLine)
        assertEquals(1, calls)
        // A second finish without an armed drag does nothing.
        grid.finishLineResize()
        assertEquals(1, calls)

        assertTrue(grid.beginLineResize(Axis.ROWS, 2, start))
        grid.dragLineResize(start + 30)
        assertNotNull(grid.resizeGuide)
        grid.cancelLineResize()
        assertNull(grid.resizeGuide)
        assertFalse(grid.isResizingLine)
        grid.finishLineResize()
        assertEquals(1, calls)
    }

    @Test
    fun `sheet, zoom and edit mode changes cancel an active drag`() {
        val sheet = fixture()
        val grid = newGrid(sheet)
        var calls = 0
        grid.onLineResize = { _, _, _ -> calls++ }
        val start = rowEdge(grid, 2)

        assertTrue(grid.beginLineResize(Axis.ROWS, 2, start))
        grid.dragLineResize(start + 30)
        grid.setZoom(2f)
        assertNull(grid.resizeGuide)
        assertFalse(grid.isResizingLine)
        grid.finishLineResize()
        assertEquals(0, calls)

        grid.setZoom(1f)
        assertTrue(grid.beginLineResize(Axis.ROWS, 2, start))
        grid.dragLineResize(start + 30)
        grid.updateSheet(sheet)
        assertNull(grid.resizeGuide)
        assertFalse(grid.isResizingLine)
        grid.finishLineResize()
        assertEquals(0, calls)

        assertTrue(grid.beginLineResize(Axis.ROWS, 2, start))
        grid.dragLineResize(start + 30)
        grid.setSheet(sheet, 1f)
        assertNull(grid.resizeGuide)
        assertFalse(grid.isResizingLine)
        grid.finishLineResize()
        assertEquals(0, calls)

        assertTrue(grid.beginLineResize(Axis.ROWS, 2, start))
        grid.dragLineResize(start + 30)
        grid.editingEnabled = false
        assertNull(grid.resizeGuide)
        assertFalse(grid.isResizingLine)
        grid.finishLineResize()
        assertEquals(0, calls)
    }

    // ------------------------------------------------------------------ in-place editor

    @Test
    fun `begin commits an open cell editor and refuses when the commit is rejected`() {
        val sheet = fixture()
        val grid = newGrid(sheet)
        var committed: Triple<Int, Int, String>? = null
        var resized: Pair<Int, Float>? = null
        grid.onCellEditCommitted = { row, col, text ->
            committed = Triple(row, col, text)
            true
        }
        grid.onLineResize = { _, index, size -> resized = index to size }

        grid.beginEdit(1, 1, initialText = "x")
        assertTrue(grid.isEditing)
        val start = rowEdge(grid, 2)
        assertTrue(grid.beginLineResize(Axis.ROWS, 2, start))
        assertFalse(grid.isEditing)
        assertEquals(Triple(1, 1, "x"), committed)
        assertTrue(grid.isResizingLine)
        grid.dragLineResize(start + 30)
        grid.finishLineResize()
        assertEquals(2 to sheet.rowHeights[2] + 30f, resized)

        grid.onCellEditCommitted = { _, _, _ -> false }
        grid.beginEdit(1, 1, initialText = "y")
        assertFalse(grid.beginLineResize(Axis.ROWS, 2, start))
        assertTrue(grid.isEditing)
        assertFalse(grid.isResizingLine)
        grid.cancelEdit()
    }

    // ------------------------------------------------------------------ updateSheetMetrics

    @Test
    fun `updateSheetMetrics rebuilds geometry and keeps selection and active cell`() {
        val sheet = fixture()
        val grid = newGrid(sheet)
        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
        val headerBefore = grid.headerSelection
        val selectionBefore = grid.selection
        val activeBefore = grid.activeRow to grid.activeCol
        grid.searchMatches = longArrayOf(CellRange.keyOf(0, 0))
        val preferredBefore = grid.preferredSize

        val resized = sheet
            .withRowHeights(mapOf(2 to 40f, 3 to 30f))
            .withColumnWidths(mapOf(1 to 120f))
        grid.updateSheetMetrics(resized)

        assertEquals(40, grid.geometry.rowHeight(2))
        assertEquals(30, grid.geometry.rowHeight(3))
        assertEquals(120, grid.geometry.colWidth(1))
        assertEquals(headerBefore, grid.headerSelection)
        assertEquals(selectionBefore, grid.selection)
        assertEquals(activeBefore, grid.activeRow to grid.activeCol)
        assertTrue(grid.searchMatches.isEmpty())
        assertNotEquals(preferredBefore, grid.preferredSize)
        assertEquals(grid.geometry.totalHeight, grid.preferredSize.height)
    }

    @Test
    fun `updateSheetMetrics falls back to updateSheet when the sheet size changed`() {
        val sheet = fixture(rows = 50, columns = 12)
        val bigger = sheet.padded(1000, 1000)
        assertEquals(51, bigger.rowCount)
        assertEquals(13, bigger.colCount)

        val grid = newGrid(sheet)
        grid.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
        grid.updateSheetMetrics(bigger)

        val control = newGrid(sheet)
        control.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
        control.updateSheet(bigger)

        assertNull(grid.headerSelection)
        assertEquals(control.headerSelection, grid.headerSelection)
        assertEquals(control.selection, grid.selection)
        assertEquals(control.activeRow, grid.activeRow)
        assertEquals(control.activeCol, grid.activeCol)
        assertEquals(control.geometry.totalWidth, grid.geometry.totalWidth)
        assertEquals(control.geometry.totalHeight, grid.geometry.totalHeight)
    }

    // ------------------------------------------------------------------ guide rendering

    @Test
    fun `guide is painted in the accent colour and disappears after cancel`() {
        val sheet = fixture()
        val grid = newGrid(sheet)
        grid.onLineResize = { _, _, _ -> }
        grid.size = Dimension(WIDTH, HEIGHT)
        val accent = grid.theme.accent.rgb

        val rowStart = rowEdge(grid, 2)
        assertTrue(grid.beginLineResize(Axis.ROWS, 2, rowStart))
        grid.dragLineResize(rowStart + 30)
        val rowGuide = grid.resizeGuide!!
        assertEquals(Axis.ROWS, rowGuide.axis)
        assertEquals(accent, paint(grid).getRGB(WIDTH / 2, rowGuide.position))

        grid.cancelLineResize()
        assertNull(grid.resizeGuide)
        assertNotEquals(accent, paint(grid).getRGB(WIDTH / 2, rowGuide.position))

        val colStart = colEdge(grid, 1)
        assertTrue(grid.beginLineResize(Axis.COLUMNS, 1, colStart))
        grid.dragLineResize(colStart + 40)
        val colGuide = grid.resizeGuide!!
        assertEquals(Axis.COLUMNS, colGuide.axis)
        assertEquals(accent, paint(grid).getRGB(colGuide.position, HEIGHT / 2))

        grid.cancelLineResize()
        assertNotEquals(accent, paint(grid).getRGB(colGuide.position, HEIGHT / 2))
    }

    private fun paint(grid: XlsGridComponent): BufferedImage {
        val image = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            grid.paint(graphics)
        } finally {
            graphics.dispose()
        }
        return image
    }

    private companion object {
        const val WIDTH = 900
        const val HEIGHT = 600
    }
}
