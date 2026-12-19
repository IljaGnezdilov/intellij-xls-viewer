package org.cprime.xlsviewer.ui

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.HeaderSelection.Axis
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.parse.WorkbookParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Locale
import javax.swing.JComponent

/**
 * Excel-like header selection: a selected row/column header band is one solid fill in the theme's
 * `headerSelectionBackground` colour with an inverted label, without the old 1px accent frames
 * around each range; a plain cell block highlights only the row and column span of its block.
 */
class HeaderSelectionRenderTest {

    @Test
    fun `a row header range fills the whole bands and draws no accent frame`() {
        val grid = grid(markerSheet()) {
            it.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
            it.headerDragged(Axis.ROWS, 4)
            it.headerReleased()
        }
        assertEquals(listOf(2..4), grid.headerSelection?.ranges)
        val image = paintRowHeader(grid)
        val theme = grid.theme
        val fill = color(theme.headerSelectionBackground)
        val geo = grid.geometry

        for (row in 2..4) {
            for (y in geo.rowY[row] until geo.rowY[row + 1]) {
                assertEquals(fill, rgb(image, 2, y), "selected row $row interior at y=$y")
                assertEquals(fill, rgb(image, 0, y), "selected row $row left edge at y=$y")
            }
        }
        assertEquals(fill, rgb(image, image.width - 2, geo.rowY[2]), "range top pixel without an accent frame")
        assertEquals(fill, rgb(image, image.width - 2, geo.rowY[5] - 1), "range bottom pixel without an accent frame")
        assertEquals(color(theme.headerBackground), rgb(image, 2, midY(grid, 0)))
        assertEquals(color(theme.headerBackground), rgb(image, 2, midY(grid, 5)))
        assertEquals(0, countColor(image, color(theme.accent)), "no accent frame around the range")
    }

    @Test
    fun `a multi range row header selection fills each range and keeps the gap row plain`() {
        val grid = grid(markerSheet()) {
            it.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
            it.headerReleased()
            it.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)
            it.headerReleased()
        }
        assertEquals(listOf(1..1, 3..3), grid.headerSelection?.ranges)
        val image = paintRowHeader(grid)
        val theme = grid.theme
        val fill = color(theme.headerSelectionBackground)
        val plain = color(theme.headerBackground)
        val geo = grid.geometry

        for (row in listOf(1, 3)) {
            for (y in geo.rowY[row] until geo.rowY[row + 1]) {
                assertEquals(fill, rgb(image, 2, y), "selected row $row interior at y=$y")
                assertEquals(fill, rgb(image, 0, y), "selected row $row left edge at y=$y")
            }
        }
        for (y in geo.rowY[2] until geo.rowY[3] - 1) {
            assertEquals(plain, rgb(image, 2, y), "gap row 2 stays plain at y=$y")
        }
        assertEquals(color(theme.gridLine), rgb(image, 2, geo.rowY[3] - 1), "gap row keeps its bottom grid line")
        assertEquals(plain, rgb(image, 2, geo.rowY[2]), "no frame between the selected row and the gap row")
        assertEquals(0, countColor(image, color(theme.accent)), "no accent frame around either range")
    }

    @Test
    fun `a column header range fills the whole bands and keeps the separator on top`() {
        val grid = grid(markerSheet()) {
            it.headerPressed(Axis.COLUMNS, 2, shift = false, toggle = false)
            it.headerDragged(Axis.COLUMNS, 4)
            it.headerReleased()
        }
        assertEquals(listOf(2..4), grid.headerSelection?.ranges)
        val image = paintColumnHeader(grid)
        val theme = grid.theme
        val fill = color(theme.headerSelectionBackground)
        val geo = grid.geometry
        val height = image.height

        for (col in 2..4) {
            for (x in geo.colX[col] until geo.colX[col + 1]) {
                assertEquals(fill, rgb(image, x, 0), "selected column $col top pixel at x=$x")
            }
            assertEquals(fill, rgb(image, geo.colX[col], 3), "selected column $col left edge")
            assertEquals(fill, rgb(image, geo.colX[col + 1] - 1, 3), "selected column $col right edge")
        }
        assertEquals(color(theme.separator), rgb(image, geo.colX[2] + 2, height - 1), "bottom separator stays on top")
        assertEquals(color(theme.headerBackground), rgb(image, geo.colX[0] + 2, height / 2))
        assertEquals(color(theme.headerBackground), rgb(image, geo.colX[5] + 2, height / 2))
        assertEquals(0, countColor(image, color(theme.accent)), "no accent frame around the range")
    }

    @Test
    fun `selected header labels are inverted and unselected ones keep the header foreground`() {
        val rowGrid = grid(markerSheet()) {
            it.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
            it.headerReleased()
        }
        val rowTheme = rowGrid.theme
        val rowImage = paintRowHeader(rowGrid)
        val rowGeo = rowGrid.geometry
        val rowWidth = rowImage.width
        val selectedRowRect = Rect(0, rowWidth - 1, rowGeo.rowY[2], rowGeo.rowY[3])
        val plainRowRect = Rect(0, rowWidth - 1, rowGeo.rowY[0], rowGeo.rowY[1])
        assertTrue(
            countColorInRect(rowImage, color(rowTheme.headerSelectionForeground), selectedRowRect) > 0,
            "the selected row label is drawn in the inverted foreground",
        )
        assertEquals(
            0,
            countColorInRect(rowImage, color(rowTheme.headerForeground), selectedRowRect),
            "the selected row label is not drawn in the plain foreground",
        )
        assertTrue(
            countColorInRect(rowImage, color(rowTheme.headerForeground), plainRowRect) > 0,
            "the unselected row label keeps the header foreground",
        )

        val columnGrid = grid(markerSheet()) {
            it.headerPressed(Axis.COLUMNS, 2, shift = false, toggle = false)
            it.headerReleased()
        }
        val columnTheme = columnGrid.theme
        val columnImage = paintColumnHeader(columnGrid)
        val columnGeo = columnGrid.geometry
        val columnHeight = columnImage.height
        val selectedColumnRect = Rect(columnGeo.colX[2], columnGeo.colX[3], 0, columnHeight - 1)
        val plainColumnRect = Rect(columnGeo.colX[0], columnGeo.colX[1], 0, columnHeight - 1)
        assertTrue(
            countColorInRect(columnImage, color(columnTheme.headerSelectionForeground), selectedColumnRect) > 0,
            "the selected column label is drawn in the inverted foreground",
        )
        assertTrue(
            countColorInRect(columnImage, color(columnTheme.headerForeground), plainColumnRect) > 0,
            "the unselected column label keeps the header foreground",
        )
    }

    @Test
    fun `a plain cell block highlights its row and column header bands`() {
        val grid = grid(markerSheet()) { it.selectArea(CellRange(2, 1, 4, 2)) }
        assertNull(grid.headerSelection)
        val theme = grid.theme
        val fill = color(theme.headerSelectionBackground)
        val plain = color(theme.headerBackground)
        val geo = grid.geometry

        val rowImage = paintRowHeader(grid)
        for (row in 2..4) {
            assertEquals(fill, rgb(rowImage, 2, midY(grid, row)), "row $row is highlighted")
        }
        for (row in listOf(1, 5)) {
            assertEquals(plain, rgb(rowImage, 2, midY(grid, row)), "row $row stays plain")
        }

        val columnImage = paintColumnHeader(grid)
        for (col in 1..2) {
            assertEquals(fill, rgb(columnImage, geo.colX[col] + 2, columnImage.height / 2), "column $col is highlighted")
        }
        for (col in listOf(0, 3)) {
            assertEquals(plain, rgb(columnImage, geo.colX[col] + 2, columnImage.height / 2), "column $col stays plain")
        }

        val corner = paintCorner(grid)
        assertEquals(plain, rgb(corner, 2, 2), "a partial block leaves the corner plain")
        assertEquals(color(theme.separator), rgb(corner, corner.width - 1, 2), "the corner keeps its right separator")
        assertEquals(color(theme.separator), rgb(corner, 2, corner.height - 1), "the corner keeps its bottom separator")
        assertEquals(0, countColor(corner, fill), "no selection fill in the corner")
    }

    @Test
    fun `select all fills every header band and the corner like Excel`() {
        val grid = grid(markerSheet())
        grid.selectAllCells()
        assertNull(grid.headerSelection)
        val sheet = grid.sheet!!
        val theme = grid.theme
        val fill = color(theme.headerSelectionBackground)
        val separator = color(theme.separator)
        val plain = color(theme.headerBackground)
        val geo = grid.geometry

        val rowImage = paintRowHeader(grid)
        for (row in 0 until sheet.rowCount) {
            assertEquals(fill, rgb(rowImage, 2, midY(grid, row)), "row $row is highlighted")
        }
        val columnImage = paintColumnHeader(grid)
        for (col in 0 until sheet.colCount) {
            assertEquals(fill, rgb(columnImage, geo.colX[col] + 2, columnImage.height / 2), "column $col is highlighted")
        }

        val corner = paintCorner(grid)
        assertEquals(fill, rgb(corner, 2, 2), "the corner interior is highlighted")
        assertEquals(
            fill,
            rgb(corner, corner.width - 2, corner.height - 2),
            "the corner interior is highlighted at the bottom right",
        )
        for (y in 0 until corner.height) {
            assertEquals(separator, rgb(corner, corner.width - 1, y), "corner right separator at y=$y")
        }
        for (x in 0 until corner.width) {
            assertEquals(separator, rgb(corner, x, corner.height - 1), "corner bottom separator at x=$x")
        }
        assertEquals(0, countColor(corner, plain), "no header background is left in the corner")
    }

    @Test
    fun `select all on a padded sheet also highlights the spare line and the corner`() {
        val sheet = markerSheet().padded(1000, 1000)
        val grid = grid(sheet) { it.spareTail = true }
        val spareRow = sheet.rowCount - 1
        val spareCol = sheet.colCount - 1
        grid.selectAllCells()
        assertNull(grid.headerSelection)
        assertEquals(CellRange(0, 0, spareRow, spareCol), grid.selection)
        val theme = grid.theme
        val fill = color(theme.headerSelectionBackground)
        val geo = grid.geometry

        val rowImage = paintRowHeader(grid)
        for (y in geo.rowY[spareRow] until geo.rowY[spareRow + 1]) {
            assertEquals(fill, rgb(rowImage, 0, y), "selected spare row is filled at y=$y")
        }
        val columnImage = paintColumnHeader(grid)
        for (y in 0 until columnImage.height - 1) {
            assertEquals(fill, rgb(columnImage, geo.colX[spareCol] + 2, y), "selected spare column filled at y=$y")
        }
        val corner = paintCorner(grid)
        assertEquals(fill, rgb(corner, 2, 2), "the corner is highlighted for the padded whole sheet")
    }

    @Test
    fun `a single cell selection does not highlight the corner`() {
        val grid = grid(markerSheet()) { it.selectCell(3, 2) }
        val theme = grid.theme
        val plain = color(theme.headerBackground)
        val corner = paintCorner(grid)
        assertEquals(plain, rgb(corner, 2, 2), "the corner stays plain")
        assertEquals(color(theme.separator), rgb(corner, corner.width - 1, 2), "the corner keeps its right separator")
        assertEquals(color(theme.separator), rgb(corner, 2, corner.height - 1), "the corner keeps its bottom separator")
        assertEquals(0, countColor(corner, color(theme.headerSelectionBackground)), "no selection fill in the corner")
    }

    @Test
    fun `the spare line highlights only when it is selected and inverts its plus label`() {
        val sheet = markerSheet().padded(1000, 1000)
        val spareRow = sheet.rowCount - 1
        val spareCol = sheet.colCount - 1
        val grid = grid(sheet) { it.spareTail = true }
        assertTrue(grid.isSpareRow(spareRow))
        assertTrue(grid.isSpareColumn(spareCol))
        val theme = grid.theme
        val fill = color(theme.headerSelectionBackground)
        val plain = color(theme.headerBackground)
        val geo = grid.geometry

        val unselectedRowImage = paintRowHeader(grid)
        val spareRowRect = Rect(0, unselectedRowImage.width - 1, geo.rowY[spareRow], geo.rowY[spareRow + 1])
        assertEquals(plain, rgb(unselectedRowImage, 2, midY(grid, spareRow)), "unselected spare row is not filled")
        assertTrue(
            countColorInRect(unselectedRowImage, color(theme.accent), spareRowRect) > 0,
            "unselected spare row keeps the accent plus",
        )

        grid.headerPressed(Axis.ROWS, spareRow, shift = false, toggle = false)
        grid.headerReleased()
        val selectedRowImage = paintRowHeader(grid)
        for (y in geo.rowY[spareRow] until geo.rowY[spareRow + 1]) {
            assertEquals(fill, rgb(selectedRowImage, 0, y), "selected spare row is filled at y=$y")
        }
        assertTrue(
            countColorInRect(selectedRowImage, color(theme.headerSelectionForeground), spareRowRect) > 0,
            "selected spare row inverts its plus label",
        )
        assertEquals(0, countColor(selectedRowImage, color(theme.accent)), "the selected spare plus is no longer accent")

        val columnGrid = grid(sheet) { it.spareTail = true }
        val columnGeo = columnGrid.geometry
        val unselectedColumnImage = paintColumnHeader(columnGrid)
        val spareColRect = Rect(columnGeo.colX[spareCol], columnGeo.colX[spareCol + 1], 0, unselectedColumnImage.height - 1)
        assertEquals(
            plain,
            rgb(unselectedColumnImage, columnGeo.colX[spareCol] + 2, 2),
            "unselected spare column is not filled",
        )
        assertTrue(
            countColorInRect(unselectedColumnImage, color(theme.accent), spareColRect) > 0,
            "unselected spare column keeps the accent plus",
        )

        columnGrid.headerPressed(Axis.COLUMNS, spareCol, shift = false, toggle = false)
        columnGrid.headerReleased()
        val selectedColumnImage = paintColumnHeader(columnGrid)
        for (y in 0 until selectedColumnImage.height - 1) {
            assertEquals(
                fill,
                rgb(selectedColumnImage, columnGeo.colX[spareCol] + 2, y),
                "selected spare column filled at y=$y",
            )
        }
        assertTrue(
            countColorInRect(selectedColumnImage, color(theme.headerSelectionForeground), spareColRect) > 0,
            "selected spare column inverts its plus label",
        )
        assertEquals(0, countColor(selectedColumnImage, color(theme.accent)))
    }

    @Test
    fun `the freeze boundary stays on top of the selected header fill`() {
        val grid = grid(markerSheet(freezeRows = 2)) {
            it.headerPressed(Axis.ROWS, 0, shift = false, toggle = false)
            it.headerDragged(Axis.ROWS, 4)
            it.headerReleased()
        }
        assertEquals(listOf(0..4), grid.headerSelection?.ranges)
        val image = paintRowHeader(grid)
        val theme = grid.theme
        val fill = color(theme.headerSelectionBackground)
        val boundary = color(theme.freezeBoundary)
        val frozenHeight = grid.geometry.rowY[2]

        for (x in 0 until image.width - 1) {
            assertEquals(boundary, rgb(image, x, frozenHeight - 1), "boundary top pixel at x=$x")
            assertEquals(boundary, rgb(image, x, frozenHeight), "boundary bottom pixel at x=$x")
        }
        assertEquals(fill, rgb(image, 2, frozenHeight - 2), "selected fill above the boundary")
        assertEquals(fill, rgb(image, 2, frozenHeight + 1), "selected fill below the boundary")
    }

    @Test
    fun `a disabled header selection ignores header presses and paints no highlight`() {
        val grid = grid(markerSheet()) {
            it.selectCell(2, 2)
            it.headerSelectionEnabled = false
            it.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
            it.headerDragged(Axis.ROWS, 4)
            it.headerReleased()
            it.headerPressed(Axis.COLUMNS, 2, shift = false, toggle = false)
            it.headerDragged(Axis.COLUMNS, 4)
            it.headerReleased()
        }
        assertNull(grid.headerSelection)
        val theme = grid.theme
        val geo = grid.geometry
        val fill = color(theme.headerSelectionBackground)
        val plain = color(theme.headerBackground)

        // The plain cell selection sits on the visible cell (2, 2), so the painted region really
        // carries it: the single-cell block fills its own row 2 and column 2 bands. What the
        // disabled header presses must never paint is the wider range the ignored rows 2->4 and
        // columns 2->4 drags would have produced - the drag-target bands stay plain
        // headerBackground even though rows 3..4 / columns 3..4 are inside the painted region.
        val rowImage = paintRowHeader(grid, geo.rowY[5])
        assertEquals(fill, rgb(rowImage, 2, midY(grid, 2)), "the visible selection fills row 2 in the region")
        for (row in 3..4) {
            assertEquals(plain, rgb(rowImage, 2, midY(grid, row)), "an ignored row drag paints no band on row $row")
        }
        val columnImage = paintColumnHeader(grid, geo.colX[5])
        assertEquals(fill, rgb(columnImage, geo.colX[2] + 2, columnImage.height / 2), "the visible selection fills column 2")
        for (col in 3..4) {
            assertEquals(plain, rgb(columnImage, geo.colX[col] + 2, columnImage.height / 2), "an ignored column drag paints no band on column $col")
        }
    }

    @Test
    fun `a disabled header selection never highlights the corner even on a whole-sheet selection`() {
        // The merge panes resolve per cell with header selection off, and their 1x1 view or a
        // whole-sheet merged region makes the plain selection cover the entire sheet - the
        // corner must stay plain there because the highlight is part of the header-selection
        // contract.
        val grid = grid(markerSheet()) {
            it.headerSelectionEnabled = false
            // selectAllCells() is a no-op while header selection is off, so the whole-sheet
            // selection is set directly, as a merged region covering the sheet would leave it.
            it.selectArea(CellRange(0, 0, it.sheet!!.rowCount - 1, it.sheet!!.colCount - 1))
        }
        assertFalse(grid.headerSelectionEnabled)
        assertNull(grid.headerSelection)
        val sheet = grid.sheet!!
        assertEquals(CellRange(0, 0, sheet.rowCount - 1, sheet.colCount - 1), grid.selection)

        val theme = grid.theme
        val corner = paintCorner(grid)
        assertEquals(color(theme.headerBackground), rgb(corner, 2, 2), "the corner stays plain")
        assertEquals(color(theme.separator), rgb(corner, corner.width - 1, 2), "the corner keeps its right separator")
        assertEquals(color(theme.separator), rgb(corner, 2, corner.height - 1), "the corner keeps its bottom separator")
        assertEquals(0, countColor(corner, color(theme.headerSelectionBackground)), "no selection fill in the corner")
    }

    @Test
    fun `the excel colors theme paints the header selection tokens`() {
        val grid = grid(markerSheet()) {
            it.setTheme(XlsTheme.current(true))
            it.headerPressed(Axis.ROWS, 2, shift = false, toggle = false)
            it.headerDragged(Axis.ROWS, 4)
            it.headerReleased()
        }
        val theme = grid.theme
        val fill = color(theme.headerSelectionBackground)
        val geo = grid.geometry
        val rowImage = paintRowHeader(grid, geo.rowY[5])
        for (row in 2..4) {
            assertEquals(fill, rgb(rowImage, 0, midY(grid, row)), "excel colors row $row fill")
        }
        val selectedRowRect = Rect(0, rowImage.width - 1, geo.rowY[2], geo.rowY[5])
        assertTrue(
            countColorInRect(rowImage, color(theme.headerSelectionForeground), selectedRowRect) > 0,
            "excel colors inverted label",
        )
        assertEquals(0, countColor(rowImage, color(theme.accent)))

        val columnGrid = grid(markerSheet()) {
            it.setTheme(XlsTheme.current(true))
            it.headerPressed(Axis.COLUMNS, 2, shift = false, toggle = false)
            it.headerDragged(Axis.COLUMNS, 4)
            it.headerReleased()
        }
        val columnTheme = columnGrid.theme
        val columnFill = color(columnTheme.headerSelectionBackground)
        val columnGeo = columnGrid.geometry
        val columnImage = paintColumnHeader(columnGrid, columnGeo.colX[6])
        for (col in 2..4) {
            assertEquals(columnFill, rgb(columnImage, columnGeo.colX[col], 3), "excel colors column $col fill")
        }
        val selectedColumnRect = Rect(columnGeo.colX[2], columnGeo.colX[5], 0, columnImage.height - 1)
        assertTrue(
            countColorInRect(columnImage, color(columnTheme.headerSelectionForeground), selectedColumnRect) > 0,
            "excel colors inverted column label",
        )
    }

    @Test
    fun `one corner instance repaints between plain and whole-sheet selection`() {
        val grid = grid(markerSheet())
        val theme = grid.theme
        val fill = color(theme.headerSelectionBackground)
        val plain = color(theme.headerBackground)
        val separator = color(theme.separator)
        // A single corner instance, repainted as the selection changes - never rebuilt - so a
        // paint must derive its colour from the grid state every time with no cached transition.
        val corner = XlsCorner(grid)

        grid.selectArea(CellRange(2, 1, 4, 2))
        var image = paintComponent(corner, grid.rowHeaderWidth(), grid.headerHeight())
        assertEquals(plain, rgb(image, 2, 2), "a partial selection leaves the corner plain")
        assertEquals(0, countColor(image, fill), "no selection fill in the corner")

        grid.selectAllCells()
        image = paintComponent(corner, grid.rowHeaderWidth(), grid.headerHeight())
        assertEquals(fill, rgb(image, 2, 2), "select-all repaints the same corner highlighted")
        assertEquals(fill, rgb(image, image.width - 2, image.height - 2), "the bottom-right interior is highlighted")
        for (y in 0 until image.height) {
            assertEquals(separator, rgb(image, image.width - 1, y), "corner right separator at y=$y")
        }
        for (x in 0 until image.width) {
            assertEquals(separator, rgb(image, x, image.height - 1), "corner bottom separator at x=$x")
        }
        assertEquals(0, countColor(image, plain), "no header background is left in the corner")

        grid.selectCell(3, 2)
        image = paintComponent(corner, grid.rowHeaderWidth(), grid.headerHeight())
        assertEquals(plain, rgb(image, 2, 2), "a single cell repaints the same corner back to plain")
        assertEquals(0, countColor(image, fill), "no selection fill is left in the corner")
    }

    // ------------------------------------------------------------------ helpers

    /** Sheet with at least [rows] rows and [cols] columns; only the bottom-right cell carries a value. */
    private fun markerSheet(
        rows: Int = 10,
        cols: Int = 6,
        freezeRows: Int = 0,
        freezeCols: Int = 0,
    ): SheetModel {
        val workbook = HSSFWorkbook()
        try {
            val raw = workbook.createSheet("Data")
            raw.createRow(rows - 1).createCell(cols - 1).setCellValue(1.0)
            if (freezeRows > 0 || freezeCols > 0) raw.createFreezePane(freezeCols, freezeRows)
            val buffer = ByteArrayOutputStream()
            workbook.write(buffer)
            return WorkbookParser.open(buffer.toByteArray(), Locale.US).sheets.first()
        } finally {
            workbook.close()
        }
    }

    private fun grid(sheet: SheetModel, configure: (XlsGridComponent) -> Unit = {}): XlsGridComponent {
        val grid = XlsGridComponent()
        grid.setTheme(XlsTheme.current(false))
        grid.setSheet(sheet, 1f)
        configure(grid)
        return grid
    }

    private fun paintRowHeader(
        grid: XlsGridComponent,
        height: Int = grid.geometry.totalHeight,
    ): BufferedImage {
        val header = XlsRowHeader(grid)
        return paintComponent(header, grid.rowHeaderWidth(), height)
    }

    private fun paintColumnHeader(
        grid: XlsGridComponent,
        width: Int = grid.geometry.totalWidth,
    ): BufferedImage {
        val header = XlsColumnHeader(grid)
        return paintComponent(header, width, grid.headerHeight())
    }

    private fun paintCorner(grid: XlsGridComponent): BufferedImage {
        val corner = XlsCorner(grid)
        return paintComponent(corner, grid.rowHeaderWidth(), grid.headerHeight())
    }

    private fun paintComponent(component: JComponent, width: Int, height: Int): BufferedImage {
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

    private fun midY(grid: XlsGridComponent, row: Int): Int =
        grid.geometry.rowY[row] + grid.geometry.rowHeight(row) / 2

    private fun color(color: Color): Int = color.rgb and 0xFFFFFF

    private fun rgb(image: BufferedImage, x: Int, y: Int): Int = image.getRGB(x, y) and 0xFFFFFF

    private fun countColor(image: BufferedImage, color: Int): Int {
        var count = 0
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                if (rgb(image, x, y) == color) count++
            }
        }
        return count
    }

    private fun countColorInRect(image: BufferedImage, color: Int, rect: Rect): Int {
        var count = 0
        for (y in rect.fromY until rect.untilY) {
            for (x in rect.fromX until rect.untilX) {
                if (rgb(image, x, y) == color) count++
            }
        }
        return count
    }

    private data class Rect(val fromX: Int, val untilX: Int, val fromY: Int, val untilY: Int)
}
