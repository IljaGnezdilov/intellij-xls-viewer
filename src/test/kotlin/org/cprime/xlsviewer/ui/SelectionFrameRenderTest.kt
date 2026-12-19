package org.cprime.xlsviewer.ui

import com.intellij.ui.components.JBScrollPane
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.util.CellRangeAddress
import org.cprime.xlsviewer.diff.DiffSides
import org.cprime.xlsviewer.diff.WorkbookDiffer
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.HeaderSelection.Axis
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.SheetTab
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createFormattingSample
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Point
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import javax.imageio.ImageIO
import javax.swing.JPanel
import javax.swing.JScrollPane

/**
 * Selection frame of the grid: a 2 screen pixel band around every selected range and the active
 * cell, two pixels outside the block at every zoom level, closed at the top/left and
 * bottom/right edges of the sheet, drawn over the cell contents and below the freeze boundary;
 * a single cell carries the outer frame, and the active cell gets the same outer frame around
 * its cell or merged region without the old bold inner outline. The PNG artifact
 * (build/reports/render/selection-frame.png) shows a selected block and a multi-range row header
 * selection without the IDE.
 */
class SelectionFrameRenderTest {

    @Test
    fun `the frame bands sit two pixels outside the block`() {
        val grid = grid(markerSheet(10, 6)) { it.selectArea(CellRange(2, 1, 4, 2)) }
        val image = paint(grid)
        val color = outline(grid)
        val geo = grid.geometry
        val x1 = geo.colX[1]
        val x2 = geo.colX[3]
        val y1 = geo.rowY[2]
        val y2 = geo.rowY[5]

        for (y in y1 - 2 until y2 + 2) {
            assertEquals(color, rgb(image, x1 - 2, y), "left band outer pixel at y=$y")
            assertEquals(color, rgb(image, x1 - 1, y), "left band inner pixel at y=$y")
            assertEquals(color, rgb(image, x2, y), "right band inner pixel at y=$y")
            assertEquals(color, rgb(image, x2 + 1, y), "right band outer pixel at y=$y")
        }
        for (x in x1 - 2 until x2 + 2) {
            assertEquals(color, rgb(image, x, y1 - 2), "top band outer pixel at x=$x")
            assertEquals(color, rgb(image, x, y1 - 1), "top band inner pixel at x=$x")
            assertEquals(color, rgb(image, x, y2), "bottom band inner pixel at x=$x")
            assertEquals(color, rgb(image, x, y2 + 1), "bottom band outer pixel at x=$x")
        }
        assertEquals(color, rgb(image, x1 - 2, y1 - 2), "top-left corner")
        assertEquals(color, rgb(image, x2 + 1, y1 - 2), "top-right corner")
        assertEquals(color, rgb(image, x1 - 2, y2 + 1), "bottom-left corner")
        assertEquals(color, rgb(image, x2 + 1, y2 + 1), "bottom-right corner")

        // The old frame was drawn one pixel inside the block; those pixels carry only the tint.
        val midY = (y1 + y2) / 2
        assertEquals(rgb(image, x1 + 8, midY), rgb(image, x1 + 1, midY), "left inside edge carries only the selection tint")
        assertEquals(rgb(image, x2 - 8, midY), rgb(image, x2 - 2, midY), "right inside edge carries only the selection tint")
    }

    @Test
    fun `the frame keeps its two pixel bands and overshoot at zoomed levels`() {
        for (zoom in listOf(1.5f, 2f)) {
            val grid = grid(markerSheet(10, 6), zoom = zoom) { it.selectArea(CellRange(2, 1, 4, 2)) }
            val image = paint(grid)
            val color = outline(grid)
            val geo = grid.geometry
            val x1 = geo.colX[1]
            val x2 = geo.colX[3]
            val y1 = geo.rowY[2]
            val y2 = geo.rowY[5]
            val midY = (y1 + y2) / 2
            val midX = (x1 + x2) / 2

            for (y in y1 - 2 until y2 + 2) {
                assertEquals(color, rgb(image, x1 - 2, y), "zoom $zoom left outer at y=$y")
                assertEquals(color, rgb(image, x1 - 1, y), "zoom $zoom left inner at y=$y")
                assertEquals(color, rgb(image, x2, y), "zoom $zoom right inner at y=$y")
                assertEquals(color, rgb(image, x2 + 1, y), "zoom $zoom right outer at y=$y")
            }
            for (x in x1 - 2 until x2 + 2) {
                assertEquals(color, rgb(image, x, y1 - 2), "zoom $zoom top outer at x=$x")
                assertEquals(color, rgb(image, x, y1 - 1), "zoom $zoom top inner at x=$x")
                assertEquals(color, rgb(image, x, y2), "zoom $zoom bottom inner at x=$x")
                assertEquals(color, rgb(image, x, y2 + 1), "zoom $zoom bottom outer at x=$x")
            }
            assertNotEquals(color, rgb(image, x1 - 3, midY), "zoom $zoom no third pixel on the left")
            assertNotEquals(color, rgb(image, x2 + 2, midY), "zoom $zoom no third pixel on the right")
            assertNotEquals(color, rgb(image, midX, y1 - 3), "zoom $zoom no third pixel on the top")
            assertNotEquals(color, rgb(image, midX, y2 + 2), "zoom $zoom no third pixel on the bottom")
        }
    }

    @Test
    fun `the frame closes inside the top and left edges of the sheet`() {
        val sheet = markerSheet(10, 6)
        val blockGrid = grid(sheet) { it.selectArea(CellRange(0, 0, 2, 1)) }
        val blockImage = paint(blockGrid)
        val color = outline(blockGrid)
        val geo = blockGrid.geometry
        val x2 = geo.colX[2]
        val y2 = geo.rowY[3]

        for (y in 0 until y2 + 2) {
            assertEquals(color, rgb(blockImage, 0, y), "closed left band outer at y=$y")
            assertEquals(color, rgb(blockImage, 1, y), "closed left band inner at y=$y")
        }
        for (x in 0 until x2 + 2) {
            assertEquals(color, rgb(blockImage, x, 0), "closed top band outer at x=$x")
            assertEquals(color, rgb(blockImage, x, 1), "closed top band inner at x=$x")
        }
        val leftInteriorX = geo.colX[0] + 10
        val row1Mid = (geo.rowY[1] + geo.rowY[2]) / 2
        assertNotEquals(color, rgb(blockImage, leftInteriorX, row1Mid), "left band stays inside the sheet")
        val col1Mid = (geo.colX[1] + geo.colX[2]) / 2
        val topInteriorY = geo.rowY[0] + 10
        assertNotEquals(color, rgb(blockImage, col1Mid, topInteriorY), "top band stays inside the sheet")

        val allGrid = grid(sheet) { it.selectAllCells() }
        val allGeo = allGrid.geometry
        val totalWidth = allGeo.totalWidth
        val totalHeight = allGeo.totalHeight
        val allImage = paint(allGrid, width = totalWidth, height = totalHeight)

        for (y in 0 until totalHeight) {
            assertEquals(color, rgb(allImage, 0, y), "whole-sheet left outer at y=$y")
            assertEquals(color, rgb(allImage, 1, y), "whole-sheet left inner at y=$y")
            assertEquals(color, rgb(allImage, totalWidth - 2, y), "whole-sheet right inner at y=$y")
            assertEquals(color, rgb(allImage, totalWidth - 1, y), "whole-sheet right outer at y=$y")
        }
        for (x in 0 until totalWidth) {
            assertEquals(color, rgb(allImage, x, 0), "whole-sheet top outer at x=$x")
            assertEquals(color, rgb(allImage, x, 1), "whole-sheet top inner at x=$x")
            assertEquals(color, rgb(allImage, x, totalHeight - 2), "whole-sheet bottom inner at x=$x")
            assertEquals(color, rgb(allImage, x, totalHeight - 1), "whole-sheet bottom outer at x=$x")
        }
    }

    @Test
    fun `a block ending at the bottom right corner closes its right and bottom bands inside`() {
        val sheet = markerSheet(10, 6)
        val grid = grid(sheet) {
            it.selectArea(CellRange(sheet.rowCount - 2, sheet.colCount - 3, sheet.rowCount - 1, sheet.colCount - 1))
        }
        val geo = grid.geometry
        val x1 = geo.colX[sheet.colCount - 3]
        val y1 = geo.rowY[sheet.rowCount - 2]
        val image = paint(grid, width = geo.totalWidth, height = geo.totalHeight)
        val color = outline(grid)

        for (y in y1 - 2 until geo.totalHeight) {
            assertEquals(color, rgb(image, x1 - 2, y), "left band outer at y=$y")
            assertEquals(color, rgb(image, x1 - 1, y), "left band inner at y=$y")
            assertEquals(color, rgb(image, geo.totalWidth - 2, y), "closed right band inner at y=$y")
            assertEquals(color, rgb(image, geo.totalWidth - 1, y), "closed right band outer at y=$y")
        }
        for (x in x1 - 2 until geo.totalWidth) {
            assertEquals(color, rgb(image, x, y1 - 2), "top band outer at x=$x")
            assertEquals(color, rgb(image, x, y1 - 1), "top band inner at x=$x")
            assertEquals(color, rgb(image, x, geo.totalHeight - 2), "closed bottom band inner at x=$x")
            assertEquals(color, rgb(image, x, geo.totalHeight - 1), "closed bottom band outer at x=$x")
        }
    }

    @Test
    fun `hidden lines at the sheet edges still close the frame by geometry`() {
        val base = markerSheet(10, 6)
        val lastRow = base.rowCount - 1
        val lastCol = base.colCount - 1
        val workbook = HSSFWorkbook()
        val sheet = try {
            val raw = workbook.createSheet("Data")
            raw.createRow(0).zeroHeight = true
            raw.createRow(lastRow).zeroHeight = true
            raw.setColumnHidden(0, true)
            raw.setColumnHidden(lastCol, true)
            raw.createRow(1).createCell(1).setCellValue(1.0)
            val buffer = ByteArrayOutputStream()
            workbook.write(buffer)
            WorkbookParser.open(buffer.toByteArray(), Locale.US).sheets.first()
        } finally {
            workbook.close()
        }
        assertTrue(sheet.isHidden(0) && sheet.isHidden(lastRow), "hidden edge rows must survive the parse")
        assertTrue(sheet.isHiddenColumn(0) && sheet.isHiddenColumn(lastCol), "hidden edge columns must survive the parse")
        val grid = grid(sheet) { it.selectArea(CellRange(1, 1, lastRow - 1, lastCol - 1)) }
        val geo = grid.geometry
        val image = paint(grid, width = geo.totalWidth, height = geo.totalHeight)
        val color = outline(grid)

        // The hidden edge lines have zero length, so the selected block spans the whole component
        // geometrically and every side has to close inside it.
        for (y in 0 until geo.totalHeight) {
            assertEquals(color, rgb(image, 0, y), "closed left band outer at y=$y")
            assertEquals(color, rgb(image, 1, y), "closed left band inner at y=$y")
            assertEquals(color, rgb(image, geo.totalWidth - 2, y), "closed right band inner at y=$y")
            assertEquals(color, rgb(image, geo.totalWidth - 1, y), "closed right band outer at y=$y")
        }
        for (x in 0 until geo.totalWidth) {
            assertEquals(color, rgb(image, x, 0), "closed top band outer at x=$x")
            assertEquals(color, rgb(image, x, 1), "closed top band inner at x=$x")
            assertEquals(color, rgb(image, x, geo.totalHeight - 2), "closed bottom band inner at x=$x")
            assertEquals(color, rgb(image, x, geo.totalHeight - 1), "closed bottom band outer at x=$x")
        }
    }

    @Test
    fun `a single cell gets the outer frame without the bold inner outline`() {
        val grid = grid(markerSheet(10, 6)) { it.selectCell(3, 2) }
        val image = paint(grid)
        val color = outline(grid)
        val geo = grid.geometry
        val x1 = geo.colX[2]
        val x2 = geo.colX[3]
        val y1 = geo.rowY[3]
        val y2 = geo.rowY[4]
        val midY = (y1 + y2) / 2
        val midX = (x1 + x2) / 2

        for (y in y1 - 2 until y2 + 2) {
            assertEquals(color, rgb(image, x1 - 2, y), "single cell left outer at y=$y")
            assertEquals(color, rgb(image, x1 - 1, y), "single cell left inner at y=$y")
            assertEquals(color, rgb(image, x2, y), "single cell right inner at y=$y")
            assertEquals(color, rgb(image, x2 + 1, y), "single cell right outer at y=$y")
        }
        for (x in x1 - 2 until x2 + 2) {
            assertEquals(color, rgb(image, x, y1 - 2), "single cell top outer at x=$x")
            assertEquals(color, rgb(image, x, y1 - 1), "single cell top inner at x=$x")
            assertEquals(color, rgb(image, x, y2), "single cell bottom inner at x=$x")
            assertEquals(color, rgb(image, x, y2 + 1), "single cell bottom outer at x=$x")
        }

        assertNotEquals(color, rgb(image, x1 + 2, midY), "no bold active outline on the left inside")
        assertNotEquals(color, rgb(image, x2 - 2, midY), "no bold active outline on the right inside")
        assertNotEquals(color, rgb(image, midX, y1 + 2), "no bold active outline on the top inside")
        assertNotEquals(color, rgb(image, midX, y2 - 2), "no bold active outline on the bottom inside")
        assertNotEquals(color, rgb(image, x1 - 3, midY), "no doubled left band")
        assertNotEquals(color, rgb(image, x2 + 2, midY), "no doubled right band")
        assertNotEquals(color, rgb(image, midX, y1 - 3), "no doubled top band")
        assertNotEquals(color, rgb(image, midX, y2 + 2), "no doubled bottom band")
    }

    @Test
    fun `a multi cell block gives the active cell the same outer frame`() {
        val grid = grid(markerSheet(10, 6)) { it.selectArea(CellRange(2, 1, 4, 2)) }
        assertEquals(2 to 1, grid.activeRow to grid.activeCol, "selectArea places the active cell at the block origin")
        val image = paint(grid)
        val color = outline(grid)
        val geo = grid.geometry
        val x1 = geo.colX[1]
        val x2 = geo.colX[2]
        val y1 = geo.rowY[2]
        val y2 = geo.rowY[3]

        // The active cell (2, 1) carries the same outer frame as the block: its left/top bands
        // coincide with the block frame, its right/bottom bands sit outside its own cell inside
        // the block (at [x2, x2 + 2) and [y2, y2 + 2)).
        for (y in y1 - 2 until y2 + 2) {
            assertEquals(color, rgb(image, x1 - 2, y), "active left outer at y=$y")
            assertEquals(color, rgb(image, x1 - 1, y), "active left inner at y=$y")
            assertEquals(color, rgb(image, x2, y), "active right inner at y=$y")
            assertEquals(color, rgb(image, x2 + 1, y), "active right outer at y=$y")
        }
        for (x in x1 - 2 until x2 + 2) {
            assertEquals(color, rgb(image, x, y1 - 2), "active top outer at x=$x")
            assertEquals(color, rgb(image, x, y1 - 1), "active top inner at x=$x")
            assertEquals(color, rgb(image, x, y2), "active bottom inner at x=$x")
            assertEquals(color, rgb(image, x, y2 + 1), "active bottom outer at x=$x")
        }

        // The old inner 3px outline is gone: its inset pixels are no longer the outline colour.
        val midX = (x1 + x2) / 2
        val midY = (y1 + y2) / 2
        assertNotEquals(color, rgb(image, x1 + 2, midY), "no bold active outline on the left inside")
        assertNotEquals(color, rgb(image, x2 - 2, midY), "no bold active outline on the right inside")
        assertNotEquals(color, rgb(image, midX, y1 + 2), "no bold active outline on the top inside")
        assertNotEquals(color, rgb(image, midX, y2 - 2), "no bold active outline on the bottom inside")
    }

    @Test
    fun `a single merged cell selection gets the outer frame around the region`() {
        val merged = CellRange(2, 1, 3, 2)
        val grid = grid(markerSheet(10, 6, merged = merged)) { it.selectCell(2, 1) }
        assertEquals(merged, grid.selection, "selecting one merged cell selects the whole region")
        val image = paint(grid)
        val color = outline(grid)
        val geo = grid.geometry
        val x1 = geo.colX[1]
        val x2 = geo.colX[3]
        val y1 = geo.rowY[2]
        val y2 = geo.rowY[4]
        val midX = (x1 + x2) / 2
        val midY = (y1 + y2) / 2

        for (y in y1 - 2 until y2 + 2) {
            assertEquals(color, rgb(image, x1 - 2, y), "merged left outer at y=$y")
            assertEquals(color, rgb(image, x1 - 1, y), "merged left inner at y=$y")
            assertEquals(color, rgb(image, x2, y), "merged right inner at y=$y")
            assertEquals(color, rgb(image, x2 + 1, y), "merged right outer at y=$y")
        }
        for (x in x1 - 2 until x2 + 2) {
            assertEquals(color, rgb(image, x, y1 - 2), "merged top outer at x=$x")
            assertEquals(color, rgb(image, x, y1 - 1), "merged top inner at x=$x")
            assertEquals(color, rgb(image, x, y2), "merged bottom inner at x=$x")
            assertEquals(color, rgb(image, x, y2 + 1), "merged bottom outer at x=$x")
        }
        // The active cell is the merged region itself: no inner 3px outline sits inside the frame.
        assertNotEquals(color, rgb(image, x1 + 2, midY), "no bold active outline on the left inside")
        assertNotEquals(color, rgb(image, x2 - 2, midY), "no bold active outline on the right inside")
        assertNotEquals(color, rgb(image, midX, y1 + 2), "no bold active outline on the top inside")
        assertNotEquals(color, rgb(image, midX, y2 - 2), "no bold active outline on the bottom inside")
    }

    @Test
    fun `a merged region at the sheet origin is selected by setSheet`() {
        val merged = CellRange(0, 0, 1, 1)
        val grid = grid(markerSheet(10, 6, merged = merged))
        assertEquals(merged, grid.selection, "initial selection covers the merged region at A1")
    }

    @Test
    fun `a multi range row header selection draws one closed frame per range`() {
        val grid = grid(markerSheet(10, 6)) {
            it.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
            it.headerReleased()
            it.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)
            it.headerReleased()
        }
        assertEquals(listOf(1..1, 3..3), grid.headerSelection?.ranges)
        val image = paint(grid)
        val color = outline(grid)
        val geo = grid.geometry

        for (x in 0 until geo.totalWidth) {
            assertEquals(color, rgb(image, x, geo.rowY[1] - 2), "row 1 top outer at x=$x")
            assertEquals(color, rgb(image, x, geo.rowY[1] - 1), "row 1 top inner at x=$x")
            assertEquals(color, rgb(image, x, geo.rowY[2]), "row 1 bottom inner at x=$x")
            assertEquals(color, rgb(image, x, geo.rowY[2] + 1), "row 1 bottom outer at x=$x")
            assertEquals(color, rgb(image, x, geo.rowY[3] - 2), "row 3 top outer at x=$x")
            assertEquals(color, rgb(image, x, geo.rowY[3] - 1), "row 3 top inner at x=$x")
            assertEquals(color, rgb(image, x, geo.rowY[4]), "row 3 bottom inner at x=$x")
            assertEquals(color, rgb(image, x, geo.rowY[4] + 1), "row 3 bottom outer at x=$x")
        }
        val row1Mid = (geo.rowY[1] + geo.rowY[2]) / 2
        val row2Mid = (geo.rowY[2] + geo.rowY[3]) / 2
        val row3Mid = (geo.rowY[3] + geo.rowY[4]) / 2
        for (sideX in listOf(0, 1, geo.totalWidth - 2, geo.totalWidth - 1)) {
            assertEquals(color, rgb(image, sideX, row1Mid), "row 1 frame closed at x=$sideX")
            assertEquals(color, rgb(image, sideX, row3Mid), "row 3 frame closed at x=$sideX")
            assertNotEquals(color, rgb(image, sideX, row2Mid), "no bounding box side in row 2 at x=$sideX")
        }
        // The gap row has no horizontal band of a bounding box across it either.
        assertNotEquals(color, rgb(image, geo.colX[2] + 10, row2Mid), "no bounding box band in row 2")
    }

    @Test
    fun `a multi range column header selection draws one closed frame per range`() {
        val grid = grid(markerSheet(10, 6)) {
            it.headerPressed(Axis.COLUMNS, 1, shift = false, toggle = false)
            it.headerReleased()
            it.headerPressed(Axis.COLUMNS, 3, shift = false, toggle = true)
            it.headerReleased()
        }
        assertEquals(listOf(1..1, 3..3), grid.headerSelection?.ranges)
        val geo = grid.geometry
        val totalHeight = geo.totalHeight
        val image = paint(grid, height = totalHeight + 10)
        val color = outline(grid)

        for (y in 0 until totalHeight) {
            for (x in listOf(geo.colX[1] - 2, geo.colX[1] - 1, geo.colX[2], geo.colX[2] + 1)) {
                assertEquals(color, rgb(image, x, y), "column 1 frame closed at x=$x, y=$y")
            }
            for (x in listOf(geo.colX[3] - 2, geo.colX[3] - 1, geo.colX[4], geo.colX[4] + 1)) {
                assertEquals(color, rgb(image, x, y), "column 3 frame closed at x=$x, y=$y")
            }
        }
        for (x in geo.colX[1] - 2 until geo.colX[2] + 2) {
            assertEquals(color, rgb(image, x, 0), "column 1 top closed at x=$x")
            assertEquals(color, rgb(image, x, 1), "column 1 top inner at x=$x")
            assertEquals(color, rgb(image, x, totalHeight - 2), "column 1 bottom inner at x=$x")
            assertEquals(color, rgb(image, x, totalHeight - 1), "column 1 bottom outer at x=$x")
        }
        for (x in geo.colX[3] - 2 until geo.colX[4] + 2) {
            assertEquals(color, rgb(image, x, 0), "column 3 top closed at x=$x")
            assertEquals(color, rgb(image, x, 1), "column 3 top inner at x=$x")
            assertEquals(color, rgb(image, x, totalHeight - 2), "column 3 bottom inner at x=$x")
            assertEquals(color, rgb(image, x, totalHeight - 1), "column 3 bottom outer at x=$x")
        }
        val col2Mid = (geo.colX[2] + geo.colX[3]) / 2
        assertNotEquals(color, rgb(image, col2Mid, 0), "no bounding box top in column 2")
        assertNotEquals(color, rgb(image, col2Mid, 1), "no bounding box top inner in column 2")
        assertNotEquals(color, rgb(image, col2Mid, totalHeight - 2), "no bounding box bottom inner in column 2")
        assertNotEquals(color, rgb(image, col2Mid, totalHeight - 1), "no bounding box bottom outer in column 2")
    }

    @Test
    fun `the frame is painted over diff marks`() {
        val diff = WorkbookDiffer.compare(
            WorkbookParser.open(diffWorkbook(changed = false), Locale.US),
            WorkbookParser.open(diffWorkbook(changed = true), Locale.US),
        )
        val side = DiffSides.build(diff.sheets[0], leftSide = true)
        assertNotNull(side.diff?.cellMark(2, 0), "the changed cell must carry a diff mark")
        val grid = grid(side) { it.selectArea(CellRange(2, 1, 4, 2)) }
        val image = paint(grid)
        val color = outline(grid)
        val geo = grid.geometry
        val x1 = geo.colX[1]
        val y = (geo.rowY[2] + geo.rowY[3]) / 2

        assertEquals(color, rgb(image, x1 - 2, y), "frame covers the diff mark outline")
        assertEquals(color, rgb(image, x1 - 1, y), "frame covers the diff mark tint")
    }

    @Test
    fun `the freeze boundary stays on top of the frame across panes`() {
        val grid = grid(markerSheet(10, 6, freezeRows = 2, freezeCols = 1)) {
            it.selectArea(CellRange(2, 0, 4, 2))
        }
        val image = paint(grid)
        val color = outline(grid)
        val boundaryColor = grid.theme.freezeBoundary.rgb and 0xFFFFFF
        val geo = grid.geometry
        val x = geo.colX[1]
        val y = geo.rowY[2]
        val midRow = (geo.rowY[3] + geo.rowY[4]) / 2
        val bodyColMid = (geo.colX[1] + geo.colX[2]) / 2
        val frozenColMid = geo.colX[0] + 5

        // The vertical freeze line splits the frozen column from the body over the selection tint;
        // the fixture frame does not cross it.
        assertEquals(boundaryColor, rgb(image, x - 1, midRow), "freeze line left pixel")
        assertEquals(boundaryColor, rgb(image, x, midRow), "freeze line right pixel")
        // The horizontal freeze line sits on the selection's top edge: no frame overshoot leaks
        // into the frozen rows above it.
        assertNotEquals(color, rgb(image, bodyColMid, y - 2), "no top overshoot above the freeze line")
        assertEquals(boundaryColor, rgb(image, bodyColMid, y - 1), "freeze line top pixel")
        assertEquals(boundaryColor, rgb(image, bodyColMid, y), "freeze line bottom pixel")
        // The frame is painted per quadrant: the left band reaches the frozen column pane and the
        // right band stays in the body pane, while the top band does not reach the frozen rows.
        assertNotEquals(color, rgb(image, frozenColMid, y - 2), "no top band in the frozen rows")
        assertEquals(color, rgb(image, 0, midRow), "left band outer in the frozen column pane")
        assertEquals(color, rgb(image, 1, midRow), "left band inner in the frozen column pane")
        assertEquals(color, rgb(image, geo.colX[3], midRow), "right band inner in the body pane")
        assertEquals(color, rgb(image, geo.colX[3] + 1, midRow), "right band outer in the body pane")
    }

    @Test
    fun `a frame ending on the last frozen column is clipped at the freeze line`() {
        val grid = grid(markerSheet(10, 6, freezeCols = 2)) {
            it.selectArea(CellRange(1, 0, 3, 1))
        }
        val image = paint(grid)
        val color = outline(grid)
        val geo = grid.geometry
        val x2 = geo.colX[2]
        val y1 = geo.rowY[1]
        val y2 = geo.rowY[4]
        val midY = (geo.rowY[2] + geo.rowY[3]) / 2

        for (y in y1 - 2 until y2 + 2) {
            assertEquals(color, rgb(image, 0, y), "closed left band outer at y=$y")
            assertEquals(color, rgb(image, 1, y), "closed left band inner at y=$y")
        }
        // The freeze line covers its two pixels [x2 - 1, x2] above the frame.
        for (x in 0 until x2 - 1) {
            assertEquals(color, rgb(image, x, y1 - 2), "top band outer at x=$x")
            assertEquals(color, rgb(image, x, y1 - 1), "top band inner at x=$x")
            assertEquals(color, rgb(image, x, y2), "bottom band inner at x=$x")
            assertEquals(color, rgb(image, x, y2 + 1), "bottom band outer at x=$x")
        }
        // The frozen quadrant clips the overshoot: no frame pixels pass the freeze line.
        assertNotEquals(color, rgb(image, x2, midY), "no frame pixel on the freeze line")
        assertNotEquals(color, rgb(image, x2 + 1, midY), "no frame overshoot past the freeze line")
    }

    @Test
    fun `no fill handle pixels appear beyond the frame`() {
        val grid = grid(markerSheet(10, 6)) { it.selectArea(CellRange(2, 1, 4, 2)) }
        val image = paint(grid)
        val color = outline(grid)
        val geo = grid.geometry
        val x1 = geo.colX[1]
        val x2 = geo.colX[3]
        val y1 = geo.rowY[2]
        val y2 = geo.rowY[5]
        val midX = (x1 + x2) / 2
        val midY = (y1 + y2) / 2

        for (offset in 2..5) {
            assertNotEquals(color, rgb(image, x2 + offset, midY), "no handle right of the frame at +$offset")
            assertNotEquals(color, rgb(image, x1 - 2 - offset, midY), "no handle left of the frame at -$offset")
            assertNotEquals(color, rgb(image, midX, y2 + offset), "no handle below the frame at +$offset")
            assertNotEquals(color, rgb(image, midX, y1 - 2 - offset), "no handle above the frame at -$offset")
        }
    }

    @Test
    fun `renders the selection frame artifact`() {
        val sample = WorkbookParser.open(createFormattingSample(), Locale.US).sheets.first()
        val block = composite(sample) { it.selectArea(CellRange(2, 1, 4, 2)) }.image()
        val header = composite(sample) { grid ->
            grid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
            grid.headerReleased()
            grid.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)
            grid.headerReleased()
        }.image()
        val combined = BufferedImage(WIDTH, HEIGHT * 2, BufferedImage.TYPE_INT_RGB)
        val graphics = combined.createGraphics()
        try {
            graphics.drawImage(block, 0, 0, null)
            graphics.drawImage(header, 0, HEIGHT, null)
        } finally {
            graphics.dispose()
        }
        writeImage("selection-frame", combined)
        assertTrue(distinctColors(combined) > 12, "unexpectedly flat rendering")
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Sheet with at least [rows] rows and [cols] columns (the parser pads smaller extents to
     * 50 x 12); only the bottom-right cell carries a value.
     */
    private fun markerSheet(
        rows: Int,
        cols: Int,
        freezeRows: Int = 0,
        freezeCols: Int = 0,
        merged: CellRange? = null,
    ): SheetModel {
        val workbook = HSSFWorkbook()
        try {
            val raw = workbook.createSheet("Data")
            raw.createRow(rows - 1).createCell(cols - 1).setCellValue(1.0)
            if (merged != null) raw.addMergedRegion(CellRangeAddress(merged.startRow, merged.endRow, merged.startCol, merged.endCol))
            if (freezeRows > 0 || freezeCols > 0) raw.createFreezePane(freezeCols, freezeRows)
            val buffer = ByteArrayOutputStream()
            workbook.write(buffer)
            return WorkbookParser.open(buffer.toByteArray(), Locale.US).sheets.first()
        } finally {
            workbook.close()
        }
    }

    private fun diffWorkbook(changed: Boolean): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Data")
            for (rowIndex in 0 until 8) {
                val row = sheet.createRow(rowIndex)
                for (col in 0 until 4) {
                    val value = if (changed && rowIndex == 2 && col == 0) 99.0 else (rowIndex * 10 + col).toDouble()
                    row.createCell(col).setCellValue(value)
                }
            }
            val buffer = ByteArrayOutputStream()
            workbook.write(buffer)
            return buffer.toByteArray()
        } finally {
            workbook.close()
        }
    }

    private fun grid(
        sheet: SheetModel,
        zoom: Float = 1f,
        configure: (XlsGridComponent) -> Unit = {},
    ): XlsGridComponent {
        val grid = XlsGridComponent()
        grid.setTheme(XlsTheme.current(false))
        grid.setSheet(sheet, zoom)
        configure(grid)
        grid.size = Dimension(WIDTH, HEIGHT)
        return grid
    }

    private fun outline(grid: XlsGridComponent): Int = grid.theme.activeCellOutline.rgb and 0xFFFFFF

    private fun paint(grid: XlsGridComponent, width: Int = WIDTH, height: Int = HEIGHT): BufferedImage {
        grid.size = Dimension(width, height)
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            grid.paint(graphics)
        } finally {
            graphics.dispose()
        }
        return image
    }

    private fun rgb(image: BufferedImage, x: Int, y: Int): Int = image.getRGB(x, y) and 0xFFFFFF

    private fun composite(sheet: SheetModel, configure: (XlsGridComponent) -> Unit): Composite {
        val grid = XlsGridComponent()
        grid.setTheme(XlsTheme.current(false))
        grid.setSheet(sheet, 1f)
        configure(grid)

        val rowHeader = XlsRowHeader(grid)
        val columnHeader = XlsColumnHeader(grid)
        val corner = XlsCorner(grid)
        val scroll = JBScrollPane(grid)
        scroll.setRowHeaderView(rowHeader)
        scroll.setColumnHeaderView(columnHeader)
        scroll.setCorner(JScrollPane.UPPER_LEFT_CORNER, corner)

        val tabs = XlsSheetTabs()
        tabs.sheets = listOf(SheetTab(sheet.index, sheet.name, sheet.hidden))
        tabs.selectedIndex = 0
        tabs.theme = grid.theme
        tabs.onAddSheet = {}

        val root = JPanel(BorderLayout())
        root.add(scroll, BorderLayout.CENTER)
        root.add(tabs, BorderLayout.SOUTH)
        root.background = Color.WHITE
        root.setSize(WIDTH, HEIGHT)
        layoutTree(root)
        scroll.viewport.viewPosition = Point(0, 0)
        layoutTree(root)
        return Composite(root)
    }

    private class Composite(val root: JPanel) {
        fun image(): BufferedImage {
            val image = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB)
            val graphics = image.createGraphics()
            try {
                root.paint(graphics)
            } finally {
                graphics.dispose()
            }
            return image
        }
    }

    private fun layoutTree(component: Component) {
        if (component is Container) {
            component.doLayout()
            for (child in component.components) layoutTree(child)
        }
    }

    private fun distinctColors(image: BufferedImage): Int {
        val colors = HashSet<Int>()
        var y = 0
        while (y < image.height) {
            var x = 0
            while (x < image.width) {
                colors.add(image.getRGB(x, y))
                x += 3
            }
            y += 3
        }
        return colors.size
    }

    private fun writeImage(name: String, image: BufferedImage) {
        val dir = File("build/reports/render")
        dir.mkdirs()
        ImageIO.write(image, "png", File(dir, "$name.png"))
    }

    private companion object {
        const val WIDTH = 1100
        const val HEIGHT = 620
    }
}
