package org.cprime.xlsviewer.ui

import com.intellij.ui.components.JBScrollPane
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellModel
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.DiffMark
import org.cprime.xlsviewer.model.FontModel
import org.cprime.xlsviewer.model.MergeMark
import org.cprime.xlsviewer.model.RowModel
import org.cprime.xlsviewer.model.SheetDiffMarks
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.StyleTable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.max
import kotlin.math.min

/**
 * Diff mark areas rendered offscreen: a 2px contour band centred on the border line of the
 * 4-connected mark area, coloured per segment by the owning cell, solid and pushed inside at the
 * sheet edge, corners coloured by the vertical side, and a 1px 2/2 dashed internal border between
 * cells of one area in the colour of the left/top cell. Layer order: internal dashes under the
 * cell text, contour over the cells and under the selection frame, the freeze boundary on top.
 * Merged regions are outlined as one region by their anchor mark; marks in hidden rows/columns,
 * placeholder columns and non-anchor keys are ignored. Merge marks use the same area mechanism
 * with separate `CONFLICT` (thick band plus tint) and `RESOLVED` (thin inner contour, no tint)
 * groups; the band keeps its pixel thickness at zoom, only clips to the visible viewport, the
 * area cache rebuilds exactly once per model/geometry change and never on paint, and repeated
 * painting is bit identical (artifact build/reports/render/mark-areas.png). Fixtures are
 * synthetic [SheetModel] instances with [SheetDiffMarks] and gridlines off, so the cell interior
 * is the plain sheet background and every assertion addresses an exact pixel of the deterministic
 * geometry.
 */
class MarkAreaRenderTest {

    @Test
    fun `a single marked cell draws a two pixel band centred on the cell border`() {
        val grid = grid(sheet(changed = mapOf((2 to 3) to DiffMark.CHANGED)))
        val image = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val x0 = geo.colX[3]
        val x1 = geo.colX[4]
        val y0 = geo.rowY[2]
        val y1 = geo.rowY[3]
        val midX = (x0 + x1) / 2
        val midY = (y0 + y1) / 2

        // Left and right sides: the band [line - 1, line] on the border line, nothing inside.
        assertEquals(mark, rgb(image, x0 - 1, midY), "left band outer pixel")
        assertEquals(mark, rgb(image, x0, midY), "left band inner pixel")
        assertEquals(background, rgb(image, x0 + 1, midY), "no inset frame one pixel inside")
        assertEquals(background, rgb(image, x0 + 2, midY), "no inset frame two pixels inside")
        assertEquals(mark, rgb(image, x1 - 1, midY), "right band inner pixel")
        assertEquals(mark, rgb(image, x1, midY), "right band outer pixel")
        assertEquals(background, rgb(image, x1 - 2, midY), "no inset frame one pixel inside on the right")
        assertEquals(background, rgb(image, x1 - 3, midY), "no inset frame two pixels inside on the right")

        // Top and bottom sides.
        assertEquals(mark, rgb(image, midX, y0 - 1), "top band outer pixel")
        assertEquals(mark, rgb(image, midX, y0), "top band inner pixel")
        assertEquals(background, rgb(image, midX, y0 + 1), "no inset frame one pixel inside the top")
        assertEquals(background, rgb(image, midX, y0 + 2), "no inset frame two pixels inside the top")
        assertEquals(mark, rgb(image, midX, y1 - 1), "bottom band inner pixel")
        assertEquals(mark, rgb(image, midX, y1), "bottom band outer pixel")
        assertEquals(background, rgb(image, midX, y1 - 2), "no inset frame one pixel inside the bottom")
        assertEquals(background, rgb(image, midX, y1 - 3), "no inset frame two pixels inside the bottom")

        // Turning corners fill the fourth pixel of the vertex 2x2 block.
        assertEquals(mark, rgb(image, x0 - 1, y0 - 1), "top-left corner pixel")
        assertEquals(mark, rgb(image, x1, y0 - 1), "top-right corner pixel")
        assertEquals(mark, rgb(image, x0 - 1, y1), "bottom-left corner pixel")
        assertEquals(mark, rgb(image, x1, y1), "bottom-right corner pixel")
    }

    @Test
    fun `a cell at the sheet origin closes its contour inside the top and left edges`() {
        val grid = grid(sheet(changed = mapOf((0 to 0) to DiffMark.CHANGED)))
        val image = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val midX = geo.colX[1] / 2
        val midY = geo.rowY[1] / 2

        // At the sheet edge the band is pushed inside: rows 0 and 1 / columns 0 and 1 are both
        // painted, so the contour is full thickness and closed.
        for (x in 2 until geo.colX[1] - 2) {
            assertEquals(mark, rgb(image, x, 0), "top band outer pixel at x=$x")
            assertEquals(mark, rgb(image, x, 1), "top band inner pixel at x=$x")
        }
        for (y in 2 until geo.rowY[1] - 2) {
            assertEquals(mark, rgb(image, 0, y), "left band outer pixel at y=$y")
            assertEquals(mark, rgb(image, 1, y), "left band inner pixel at y=$y")
        }
        assertEquals(background, rgb(image, midX, 2), "no band three pixels down")
        assertEquals(background, rgb(image, 2, midY), "no band three pixels right")

        // The opposite sides keep the centred band on the border lines.
        for (y in 0 until geo.rowY[1]) {
            assertEquals(mark, rgb(image, geo.colX[1] - 1, y), "right band inner pixel at y=$y")
            assertEquals(mark, rgb(image, geo.colX[1], y), "right band outer pixel at y=$y")
        }
        for (x in 0 until geo.colX[1]) {
            assertEquals(mark, rgb(image, x, geo.rowY[1] - 1), "bottom band inner pixel at x=$x")
            assertEquals(mark, rgb(image, x, geo.rowY[1]), "bottom band outer pixel at x=$x")
        }
    }

    @Test
    fun `contour segments take the colour of their own cell`() {
        val grid = grid(
            sheet(
                changed = mapOf(
                    (2 to 2) to DiffMark.CHANGED,
                    (2 to 3) to DiffMark.ADDED,
                )
            )
        )
        val image = paint(grid)
        val changed = markColor(grid, DiffMark.CHANGED)
        val added = markColor(grid, DiffMark.ADDED)
        val geo = grid.geometry
        val x0 = geo.colX[2]
        val junction = geo.colX[3]
        val x1 = geo.colX[4]
        val y0 = geo.rowY[2]
        val y1 = geo.rowY[3]
        val midY = (y0 + y1) / 2
        val leftMidX = (x0 + junction) / 2
        val rightMidX = (junction + x1) / 2

        // The shared top and bottom contours switch colour exactly at the column junction.
        for (y in listOf(y0 - 1, y0, y1 - 1, y1)) {
            assertEquals(changed, rgb(image, leftMidX, y), "left segment of the horizontal contour at y=$y")
            assertEquals(changed, rgb(image, junction - 1, y), "last left pixel of the horizontal contour at y=$y")
            assertEquals(added, rgb(image, junction, y), "first right pixel of the horizontal contour at y=$y")
            assertEquals(added, rgb(image, rightMidX, y), "right segment of the horizontal contour at y=$y")
        }

        // The outer verticals carry the colour of the cell they belong to.
        assertEquals(changed, rgb(image, x0 - 1, midY), "left outer band pixel 1")
        assertEquals(changed, rgb(image, x0, midY), "left outer band pixel 2")
        assertEquals(added, rgb(image, x1 - 1, midY), "right outer band pixel 1")
        assertEquals(added, rgb(image, x1, midY), "right outer band pixel 2")

        // Outer corners take the token of the vertical side (here equal to the horizontal one).
        assertEquals(changed, rgb(image, x0 - 1, y0 - 1), "top-left corner")
        assertEquals(added, rgb(image, x1, y0 - 1), "top-right corner")
        assertEquals(changed, rgb(image, x0 - 1, y1), "bottom-left corner")
        assertEquals(added, rgb(image, x1, y1), "bottom-right corner")
    }

    @Test
    fun `a corner pixel takes the colour of the vertical side`() {
        // L-shape: the concave vertex has an ADDED horizontal side (bottom of the upper right
        // cell) and a CHANGED vertical side (right of the lower left cell).
        val grid = grid(
            sheet(
                changed = mapOf(
                    (2 to 2) to DiffMark.CHANGED,
                    (2 to 3) to DiffMark.ADDED,
                    (3 to 2) to DiffMark.CHANGED,
                )
            )
        )
        val image = paint(grid)
        val changed = markColor(grid, DiffMark.CHANGED)
        val added = markColor(grid, DiffMark.ADDED)
        val geo = grid.geometry
        val vertexX = geo.colX[3]
        val vertexY = geo.rowY[3]

        assertEquals(added, rgb(image, vertexX, vertexY - 1), "horizontal side of the concave vertex is ADDED")
        assertEquals(changed, rgb(image, vertexX - 1, vertexY), "vertical side of the concave vertex is CHANGED")
        assertEquals(changed, rgb(image, vertexX, vertexY), "vertical side keeps the corner block")
        assertEquals(
            changed,
            rgb(image, vertexX - 1, vertexY - 1),
            "the corner pixel of the vertex takes the colour of the vertical side",
        )
    }

    @Test
    fun `an internal vertical border is a 1px 2 by 2 dashed line in the left cell colour`() {
        val grid = grid(
            sheet(
                changed = mapOf(
                    (2 to 2) to DiffMark.CHANGED,
                    (2 to 3) to DiffMark.ADDED,
                )
            )
        )
        val image = paint(grid)
        val changed = markColor(grid, DiffMark.CHANGED)
        val added = markColor(grid, DiffMark.ADDED)
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val x0 = geo.colX[2]
        val line = geo.colX[3] - 1
        val y0 = geo.rowY[2]
        val height = geo.rowY[3] - y0

        // Interior rows only (the top and bottom contour rows are solid); period 4 starting at
        // the cell top: offset 1 is a full dash pixel, offset 3 is background, offsets 0/2 are
        // the antialiased dash ends. The full pixels carry the LEFT cell's colour.
        assertDashPattern(
            message = "vertical internal border",
            offsets = 1..(height - 2),
            color = changed,
            other = added,
            background = background,
            pixelAt = { offset -> rgb(image, line, y0 + offset) },
        )

        // The line is one pixel wide and lives in the left cell, not across the border.
        assertEquals(background, rgb(image, line - 1, y0 + height / 2), "no dash pixel left of the line")
        assertEquals(background, rgb(image, line + 1, y0 + height / 2), "no dash pixel in the right cell")
        assertEquals(background, rgb(image, line + 1, y0 + 1), "first column of the right cell stays plain")
    }

    @Test
    fun `an internal horizontal border is a 1px 2 by 2 dashed line in the top cell colour`() {
        val grid = grid(
            sheet(
                changed = mapOf(
                    (2 to 2) to DiffMark.CHANGED,
                    (3 to 2) to DiffMark.ADDED,
                )
            )
        )
        val image = paint(grid)
        val changed = markColor(grid, DiffMark.CHANGED)
        val added = markColor(grid, DiffMark.ADDED)
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val x0 = geo.colX[2]
        val width = geo.colX[3] - x0
        val line = geo.rowY[3] - 1

        assertDashPattern(
            message = "horizontal internal border",
            offsets = 1..(width - 2),
            color = changed,
            other = added,
            background = background,
            pixelAt = { offset -> rgb(image, x0 + offset, line) },
        )

        val midX = x0 + width / 2
        assertEquals(background, rgb(image, midX, line - 1), "no dash pixel above the line")
        assertEquals(background, rgb(image, midX, line + 1), "no dash pixel in the cell below")
        assertEquals(background, rgb(image, x0 + 1, line + 1), "first row of the lower cell stays plain")
    }

    @Test
    fun `a vertical pair of different marks keeps per segment colours and a dashed border in the top colour`() {
        val grid = grid(
            sheet(
                changed = mapOf(
                    (2 to 2) to DiffMark.CHANGED,
                    (3 to 2) to DiffMark.ADDED,
                )
            )
        )
        val image = paint(grid)
        val changed = markColor(grid, DiffMark.CHANGED)
        val added = markColor(grid, DiffMark.ADDED)
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val x0 = geo.colX[2]
        val x1 = geo.colX[3]
        val y0 = geo.rowY[2]
        val split = geo.rowY[3]
        val y2 = geo.rowY[4]
        val midTop = (y0 + split) / 2
        val midBottom = (split + y2) / 2
        val midX = (x0 + x1) / 2

        // Outer verticals switch colour exactly at the row boundary.
        for (x in listOf(x0 - 1, x0, x1 - 1, x1)) {
            assertEquals(changed, rgb(image, x, midTop), "top segment at x=$x")
            assertEquals(added, rgb(image, x, midBottom), "bottom segment at x=$x")
            assertEquals(changed, rgb(image, x, split - 1), "top segment last row at x=$x")
            assertEquals(added, rgb(image, x, split), "bottom segment first row at x=$x")
        }
        assertEquals(changed, rgb(image, midX, y0 - 1), "top contour outer pixel")
        assertEquals(changed, rgb(image, midX, y0), "top contour inner pixel")
        assertEquals(added, rgb(image, midX, y2 - 1), "bottom contour inner pixel")
        assertEquals(added, rgb(image, midX, y2), "bottom contour outer pixel")

        // The internal horizontal border between the cells takes the TOP cell's colour.
        val width = x1 - x0
        assertDashPattern(
            message = "internal border of the vertical pair",
            offsets = 1..(width - 2),
            color = changed,
            other = added,
            background = background,
            pixelAt = { offset -> rgb(image, x0 + offset, split - 1) },
        )
    }

    @Test
    fun `an isolated cell has no internal dashed border`() {
        val grid = grid(sheet(changed = mapOf((2 to 2) to DiffMark.CHANGED)))
        val image = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val x0 = geo.colX[2]
        val x1 = geo.colX[3]
        val y0 = geo.rowY[2]
        val y1 = geo.rowY[3]
        val midX = (x0 + x1) / 2
        val midY = (y0 + y1) / 2

        // Without a right/bottom neighbour the border is the solid 2px contour: no gaps of the
        // background appear along it, unlike a dashed internal line.
        for (y in y0..y1) {
            assertEquals(mark, rgb(image, x1 - 1, y), "right border inner pixel is solid at y=$y")
            assertEquals(mark, rgb(image, x1, y), "right border outer pixel is solid at y=$y")
        }
        for (x in x0..(x1 - 1)) {
            assertEquals(mark, rgb(image, x, y1 - 1), "bottom border inner pixel is solid at x=$x")
            assertEquals(mark, rgb(image, x, y1), "bottom border outer pixel is solid at x=$x")
        }
        // The interior keeps only the background: no dashed edge is drawn inside the cell.
        for (y in y0 + 1 until y1 - 1) {
            assertEquals(background, rgb(image, midX, y), "no internal horizontal dash at y=$y")
        }
        for (x in x0 + 1 until x1 - 1) {
            assertEquals(background, rgb(image, x, midY), "no internal vertical dash at x=$x")
        }
    }

    @Test
    fun `the selection frame is painted over the mark contour`() {
        val grid = grid(sheet(changed = mapOf((2 to 2) to DiffMark.CHANGED))) {
            it.selectCell(2, 2)
        }
        val image = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        val outline = grid.theme.activeCellOutline.rgb and 0xFFFFFF
        val geo = grid.geometry
        val x0 = geo.colX[2]
        val x1 = geo.colX[3]
        val y0 = geo.rowY[2]
        val y1 = geo.rowY[3]
        val midX = (x0 + x1) / 2
        val midY = (y0 + y1) / 2

        // The frame band [line - 2, line - 1] and the contour band [line - 1, line] overlap in
        // one pixel: the frame (painted after the contour) wins it, the other contour pixel stays.
        assertEquals(outline, rgb(image, x0 - 2, midY), "left frame outer pixel")
        assertEquals(outline, rgb(image, x0 - 1, midY), "left frame inner pixel over the contour")
        assertEquals(mark, rgb(image, x0, midY), "left contour inner pixel survives under the frame")
        assertEquals(mark, rgb(image, x1 - 1, midY), "right contour inner pixel survives under the frame")
        assertEquals(outline, rgb(image, x1, midY), "right frame inner pixel over the contour")
        assertEquals(outline, rgb(image, x1 + 1, midY), "right frame outer pixel")
        assertEquals(outline, rgb(image, midX, y0 - 1), "top frame inner pixel over the contour")
        assertEquals(mark, rgb(image, midX, y0), "top contour inner pixel survives under the frame")
        assertEquals(mark, rgb(image, midX, y1 - 1), "bottom contour inner pixel survives under the frame")
        assertEquals(outline, rgb(image, midX, y1), "bottom frame inner pixel over the contour")
    }

    @Test
    fun `the freeze boundary is painted over the mark contour`() {
        val grid = grid(
            sheet(
                changed = mapOf((2 to 1) to DiffMark.CHANGED),
                freezeCols = 2,
            )
        )
        val image = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        val boundary = grid.theme.freezeBoundary.rgb and 0xFFFFFF
        val geo = grid.geometry
        val x0 = geo.colX[1]
        val freezeLine = geo.colX[2]
        val y0 = geo.rowY[2]
        val y1 = geo.rowY[3]
        val midX = (x0 + freezeLine) / 2
        val midY = (y0 + y1) / 2

        // The marked cell sits in the last frozen column: its right contour band [freeze - 1,
        // freeze] is exactly where the freeze boundary is painted afterwards.
        assertEquals(boundary, rgb(image, freezeLine - 1, midY), "freeze boundary left pixel over the contour")
        assertEquals(boundary, rgb(image, freezeLine, midY), "freeze boundary right pixel over the contour")
        assertEquals(boundary, rgb(image, freezeLine - 1, 5), "freeze boundary away from the mark")
        assertEquals(boundary, rgb(image, freezeLine, 5), "freeze boundary away from the mark")

        // The other sides of the same cell keep their contour colour.
        assertEquals(mark, rgb(image, x0 - 1, midY), "left contour outer pixel")
        assertEquals(mark, rgb(image, x0, midY), "left contour inner pixel")
        assertEquals(mark, rgb(image, midX, y0 - 1), "top contour outer pixel")
        assertEquals(mark, rgb(image, midX, y0), "top contour inner pixel")
        assertEquals(mark, rgb(image, midX, y1 - 1), "bottom contour inner pixel")
        assertEquals(mark, rgb(image, midX, y1), "bottom contour outer pixel")
    }

    @Test
    fun `a merged region is outlined along its whole perimeter without internal dashes`() {
        val region = CellRange(1, 1, 2, 3)
        val grid = grid(
            sheet(
                changed = mapOf((1 to 1) to DiffMark.CHANGED),
                merged = listOf(region),
            )
        )
        val image = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val x0 = geo.colX[1]
        val x1 = geo.colX[4]
        val y0 = geo.rowY[1]
        val y1 = geo.rowY[3]
        val midX = (x0 + x1) / 2
        val midY = (y0 + y1) / 2

        for (y in y0 until y1) {
            assertEquals(mark, rgb(image, x0 - 1, y), "region left outer band at y=$y")
            assertEquals(mark, rgb(image, x0, y), "region left inner band at y=$y")
            assertEquals(mark, rgb(image, x1 - 1, y), "region right inner band at y=$y")
            assertEquals(mark, rgb(image, x1, y), "region right outer band at y=$y")
        }
        for (x in x0 until x1) {
            assertEquals(mark, rgb(image, x, y0 - 1), "region top outer band at x=$x")
            assertEquals(mark, rgb(image, x, y0), "region top inner band at x=$x")
            assertEquals(mark, rgb(image, x, y1 - 1), "region bottom inner band at x=$x")
            assertEquals(mark, rgb(image, x, y1), "region bottom outer band at x=$x")
        }

        // The internal cell borders of the region carry neither contour pixels nor dashes.
        for (internalX in listOf(geo.colX[2], geo.colX[3])) {
            for (y in listOf(y0 + 3, midY, y1 - 4)) {
                assertEquals(background, rgb(image, internalX, y), "no internal vertical line at x=$internalX, y=$y")
            }
        }
        for (internalY in listOf(geo.rowY[2])) {
            for (x in listOf(x0 + 4, geo.colX[2], midX, geo.colX[3], x1 - 4)) {
                assertEquals(background, rgb(image, x, internalY), "no internal horizontal line at x=$x, y=$internalY")
            }
        }
    }

    @Test
    fun `a mark on a non anchor cell of a merged region is ignored`() {
        val region = CellRange(1, 1, 2, 3)
        val plain = paint(grid(sheet(merged = listOf(region))))
        val nonAnchor = paint(
            grid(
                sheet(
                    changed = mapOf((2 to 2) to DiffMark.CHANGED),
                    merged = listOf(region),
                )
            )
        )
        assertEquals(0, differingPixels(plain, nonAnchor), "a non-anchor mark must not change a single pixel")
    }

    @Test
    fun `a mark in a hidden row draws no contour`() {
        val plain = paint(grid(sheet(hiddenRows = setOf(2))))
        val hiddenMark = paint(
            grid(
                sheet(
                    changed = mapOf((2 to 1) to DiffMark.CHANGED),
                    hiddenRows = setOf(2),
                )
            )
        )
        assertEquals(0, differingPixels(plain, hiddenMark), "a mark in a hidden row must not paint anything")

        // A visible marked neighbour below the hidden row still gets its own full contour.
        val grid = grid(
            sheet(
                changed = mapOf(
                    (2 to 1) to DiffMark.CHANGED,
                    (3 to 1) to DiffMark.CHANGED,
                ),
                hiddenRows = setOf(2),
            )
        )
        val image = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        val geo = grid.geometry
        val x0 = geo.colX[1]
        val x1 = geo.colX[2]
        val y0 = geo.rowY[3]
        val y1 = geo.rowY[4]
        val midX = (x0 + x1) / 2
        val midY = (y0 + y1) / 2
        assertEquals(mark, rgb(image, x0 - 1, midY), "visible left contour outer pixel")
        assertEquals(mark, rgb(image, x0, midY), "visible left contour inner pixel")
        assertEquals(mark, rgb(image, x1 - 1, midY), "visible right contour inner pixel")
        assertEquals(mark, rgb(image, x1, midY), "visible right contour outer pixel")
        assertEquals(mark, rgb(image, midX, y0 - 1), "visible top contour outer pixel")
        assertEquals(mark, rgb(image, midX, y0), "visible top contour inner pixel")
        assertEquals(mark, rgb(image, midX, y1 - 1), "visible bottom contour inner pixel")
        assertEquals(mark, rgb(image, midX, y1), "visible bottom contour outer pixel")
    }

    @Test
    fun `a mark in a hidden column draws no contour`() {
        val plain = paint(grid(sheet(hiddenCols = setOf(2))))
        val hiddenMark = paint(
            grid(
                sheet(
                    changed = mapOf((1 to 2) to DiffMark.CHANGED),
                    hiddenCols = setOf(2),
                )
            )
        )
        assertEquals(0, differingPixels(plain, hiddenMark), "a mark in a hidden column must not paint anything")

        // A visible marked neighbour right of the hidden column keeps its own contour.
        val grid = grid(
            sheet(
                changed = mapOf(
                    (1 to 2) to DiffMark.CHANGED,
                    (1 to 3) to DiffMark.CHANGED,
                ),
                hiddenCols = setOf(2),
            )
        )
        val image = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        val geo = grid.geometry
        val x0 = geo.colX[3]
        val x1 = geo.colX[4]
        val y0 = geo.rowY[1]
        val y1 = geo.rowY[2]
        val midX = (x0 + x1) / 2
        val midY = (y0 + y1) / 2
        assertEquals(mark, rgb(image, x0 - 1, midY), "visible left contour outer pixel")
        assertEquals(mark, rgb(image, x0, midY), "visible left contour inner pixel")
        assertEquals(mark, rgb(image, x1 - 1, midY), "visible right contour inner pixel")
        assertEquals(mark, rgb(image, x1, midY), "visible right contour outer pixel")
        assertEquals(mark, rgb(image, midX, y0 - 1), "visible top contour outer pixel")
        assertEquals(mark, rgb(image, midX, y0), "visible top contour inner pixel")
        assertEquals(mark, rgb(image, midX, y1 - 1), "visible bottom contour inner pixel")
        assertEquals(mark, rgb(image, midX, y1), "visible bottom contour outer pixel")
    }

    @Test
    fun `a mark in a placeholder column draws no contour`() {
        val plain = paint(grid(sheet(placeholderCols = setOf(2))))
        val placeheld = paint(
            grid(
                sheet(
                    changed = mapOf((1 to 2) to DiffMark.CHANGED),
                    placeholderCols = setOf(2),
                )
            )
        )
        assertEquals(0, differingPixels(plain, placeheld), "a mark in a placeholder column must not paint anything")
    }

    @Test
    fun `hidden lines inside a merged region keep the region one area`() {
        val region = CellRange(1, 1, 2, 3)
        val grid = grid(
            sheet(
                changed = mapOf((1 to 1) to DiffMark.CHANGED),
                merged = listOf(region),
                hiddenRows = setOf(2),
            )
        )
        val image = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val x0 = geo.colX[1]
        val x1 = geo.colX[4]
        val y0 = geo.rowY[1]
        val y1 = geo.rowY[3]
        val midX = (x0 + x1) / 2

        assertTrue(geo.rowY[2] == geo.rowY[3], "the hidden row inside the region has zero height")
        assertEquals(mark, rgb(image, x0 - 1, y0 + 3), "region left outer band")
        assertEquals(mark, rgb(image, x0, y1 - 4), "region left inner band")
        assertEquals(mark, rgb(image, x1 - 1, y0 + 3), "region right inner band")
        assertEquals(mark, rgb(image, x1, y1 - 4), "region right outer band")
        assertEquals(mark, rgb(image, midX, y0 - 1), "region top outer band")
        assertEquals(mark, rgb(image, midX, y0), "region top inner band")
        assertEquals(mark, rgb(image, midX, y1 - 1), "region bottom inner band")
        assertEquals(mark, rgb(image, midX, y1), "region bottom outer band")
        assertEquals(background, rgb(image, midX, (y0 + y1) / 2), "the visible region interior stays plain")
    }

    @Test
    fun `cell text is painted in front of the internal dashed border`() {
        val marks = mapOf(
            (2 to 2) to DiffMark.CHANGED,
            (2 to 3) to DiffMark.CHANGED,
        )
        val withoutText = paint(grid(sheet(changed = marks)))
        val grid = grid(sheet(changed = marks, texts = mapOf((2 to 2) to "WWWWWW")))
        val image = paint(grid)
        val changed = markColor(grid, DiffMark.CHANGED)
        val background = backgroundColor(grid)
        val textColor = grid.theme.defaultText.rgb and 0xFFFFFF
        val geo = grid.geometry
        val x0 = geo.colX[2]
        val x1 = geo.colX[3]
        val line = x1 - 1
        val y0 = geo.rowY[2]
        val y1 = geo.rowY[3]

        var glyphPixels = 0
        var exactTextPixels = 0
        var glyphsNextToTheLine = 0
        for (y in y0 + 1 until y1 - 1) {
            for (x in x0 + 1 until x1 - 1) {
                val pixel = rgb(image, x, y)
                if (pixel == textColor) exactTextPixels++
                if (pixel != rgb(withoutText, x, y)) {
                    glyphPixels++
                    assertNotEquals(changed, pixel, "a glyph pixel at ($x,$y) must not take the dash colour")
                    if (x == line - 1) glyphsNextToTheLine++
                }
            }
        }
        assertTrue(glyphPixels > 0, "the cell text must be painted")
        assertTrue(exactTextPixels > 0, "the glyph stems keep the text colour")
        assertTrue(glyphsNextToTheLine > 0, "the glyphs reach the pixel next to the dashed border")

        // The dashed border stays intact on its own pixel column: the text never replaces it.
        for (y in y0 + 1 until y1 - 1) {
            assertEquals(
                rgb(withoutText, line, y),
                rgb(image, line, y),
                "text must not change the dashed border pixel at y=$y",
            )
        }
        val fullDashRows = (y0 + 1 until y1 - 1).filter { (it - y0) % 4 == 1 }
        assertTrue(fullDashRows.isNotEmpty(), "fixture must contain full dash rows")
        for (y in fullDashRows) {
            assertEquals(changed, rgb(image, line, y), "full dash pixel stays in the mark colour at y=$y")
            assertEquals(changed, rgb(withoutText, line, y), "full dash pixel without text at y=$y")
        }
        assertEquals(background, rgb(withoutText, line, y0 + 3), "dash gap row carries the plain background")
    }

    @Test
    fun `a single merge conflict draws a tinted cell inside a two pixel band`() {
        val grid = grid(sheet(merge = mapOf((2 to 3) to true)))
        val image = paint(grid)
        val conflict = mergeColor(grid, MergeMark.CONFLICT)
        val tint = mergeTintOverBackground(grid, MergeMark.CONFLICT)
        val background = backgroundColor(grid)
        assertNotEquals(background, tint, "the conflict tint must differ from the plain background")
        val geo = grid.geometry
        val x0 = geo.colX[3]
        val x1 = geo.colX[4]
        val y0 = geo.rowY[2]
        val y1 = geo.rowY[3]
        val midX = (x0 + x1) / 2
        val midY = (y0 + y1) / 2

        // Left and right sides: the 2px band [line - 1, line] on the border line.
        assertEquals(conflict, rgb(image, x0 - 1, midY), "left band outer pixel")
        assertEquals(conflict, rgb(image, x0, midY), "left band inner pixel")
        assertEquals(tint, rgb(image, x0 + 1, midY), "conflict tint one pixel inside the left band")
        assertEquals(tint, rgb(image, x0 + 2, midY), "conflict tint two pixels inside the left band")
        assertEquals(conflict, rgb(image, x1 - 1, midY), "right band inner pixel")
        assertEquals(conflict, rgb(image, x1, midY), "right band outer pixel")
        assertEquals(tint, rgb(image, x1 - 2, midY), "conflict tint one pixel inside the right band")
        assertEquals(tint, rgb(image, x1 - 3, midY), "conflict tint two pixels inside the right band")

        // Top and bottom sides.
        assertEquals(conflict, rgb(image, midX, y0 - 1), "top band outer pixel")
        assertEquals(conflict, rgb(image, midX, y0), "top band inner pixel")
        assertEquals(tint, rgb(image, midX, y0 + 1), "conflict tint one pixel inside the top band")
        assertEquals(tint, rgb(image, midX, y0 + 2), "conflict tint two pixels inside the top band")
        assertEquals(conflict, rgb(image, midX, y1 - 1), "bottom band inner pixel")
        assertEquals(conflict, rgb(image, midX, y1), "bottom band outer pixel")
        assertEquals(tint, rgb(image, midX, y1 - 2), "conflict tint one pixel inside the bottom band")
        assertEquals(tint, rgb(image, midX, y1 - 3), "conflict tint two pixels inside the bottom band")

        // Corners and the whole cell interior.
        assertEquals(conflict, rgb(image, x0 - 1, y0 - 1), "top-left corner pixel")
        assertEquals(conflict, rgb(image, x1, y0 - 1), "top-right corner pixel")
        assertEquals(conflict, rgb(image, x0 - 1, y1), "bottom-left corner pixel")
        assertEquals(conflict, rgb(image, x1, y1), "bottom-right corner pixel")
        assertEquals(tint, rgb(image, midX, midY), "the cell interior carries the conflict tint")
        assertEquals(background, rgb(image, x0 - 2, midY), "outside the left band stays plain")
        assertEquals(background, rgb(image, x1 + 1, midY), "outside the right band stays plain")
    }

    @Test
    fun `a single resolved merge conflict draws a one pixel inner contour without tint`() {
        val grid = grid(sheet(merge = mapOf((2 to 3) to false)))
        val image = paint(grid)
        val resolved = mergeColor(grid, MergeMark.RESOLVED)
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val x0 = geo.colX[3]
        val x1 = geo.colX[4]
        val y0 = geo.rowY[2]
        val y1 = geo.rowY[3]
        val midX = (x0 + x1) / 2
        val midY = (y0 + y1) / 2

        // Each side is the inner half of the border band: top at row y0, bottom at row y1 - 1,
        // left at column x0, right at column x1 - 1. The outer half stays untouched.
        assertEquals(resolved, rgb(image, midX, y0), "top side inner half")
        assertEquals(background, rgb(image, midX, y0 - 1), "top side outer half is not painted")
        assertEquals(resolved, rgb(image, midX, y1 - 1), "bottom side inner half")
        assertEquals(background, rgb(image, midX, y1), "bottom side outer half is not painted")
        assertEquals(resolved, rgb(image, x0, midY), "left side inner half")
        assertEquals(background, rgb(image, x0 - 1, midY), "left side outer half is not painted")
        assertEquals(resolved, rgb(image, x1 - 1, midY), "right side inner half")
        assertEquals(background, rgb(image, x1, midY), "right side outer half is not painted")

        // The thin sides close inside the cell.
        assertEquals(resolved, rgb(image, x0, y0), "top-left corner pixel")
        assertEquals(resolved, rgb(image, x1 - 1, y0), "top-right corner pixel")
        assertEquals(resolved, rgb(image, x0, y1 - 1), "bottom-left corner pixel")
        assertEquals(resolved, rgb(image, x1 - 1, y1 - 1), "bottom-right corner pixel")
        assertEquals(background, rgb(image, x0 - 1, y0 - 1), "no corner pixel outside the cell")

        // A resolved conflict carries no tint: the interior is the plain sheet background.
        for (y in listOf(y0 + 1, midY, y1 - 2)) {
            for (x in listOf(x0 + 1, midX, x1 - 2)) {
                assertEquals(background, rgb(image, x, y), "resolved interior at ($x,$y) carries no tint")
            }
        }
    }

    @Test
    fun `two adjacent merge conflicts form one area with a dashed internal border`() {
        val grid = grid(
            sheet(
                merge = mapOf(
                    (2 to 2) to true,
                    (2 to 3) to true,
                )
            )
        )
        val image = paint(grid)
        val conflict = mergeColor(grid, MergeMark.CONFLICT)
        val resolved = mergeColor(grid, MergeMark.RESOLVED)
        val tint = mergeTintOverBackground(grid, MergeMark.CONFLICT)
        val geo = grid.geometry
        val x0 = geo.colX[2]
        val junction = geo.colX[3]
        val x2 = geo.colX[4]
        val y0 = geo.rowY[2]
        val y1 = geo.rowY[3]
        val height = y1 - y0
        val midY = (y0 + y1) / 2

        // The outer contour is one solid 2px band around the pair: the top and bottom bands span
        // both cells across the shared junction without a break.
        for (x in listOf(x0 - 1, x0, junction - 1, junction, x2 - 1, x2)) {
            assertEquals(conflict, rgb(image, x, y0 - 1), "pair top outer band at x=$x")
            assertEquals(conflict, rgb(image, x, y0), "pair top inner band at x=$x")
            assertEquals(conflict, rgb(image, x, y1 - 1), "pair bottom inner band at x=$x")
            assertEquals(conflict, rgb(image, x, y1), "pair bottom outer band at x=$x")
        }
        for (y in listOf(y0 - 1, y0, midY, y1 - 1, y1)) {
            assertEquals(conflict, rgb(image, x0 - 1, y), "pair left outer band at y=$y")
            assertEquals(conflict, rgb(image, x0, y), "pair left inner band at y=$y")
            assertEquals(conflict, rgb(image, x2 - 1, y), "pair right inner band at y=$y")
            assertEquals(conflict, rgb(image, x2, y), "pair right outer band at y=$y")
        }
        assertEquals(conflict, rgb(image, x0 - 1, y0 - 1), "top-left corner pixel")
        assertEquals(conflict, rgb(image, x2, y0 - 1), "top-right corner pixel")
        assertEquals(conflict, rgb(image, x0 - 1, y1), "bottom-left corner pixel")
        assertEquals(conflict, rgb(image, x2, y1), "bottom-right corner pixel")

        // The shared junction carries no solid contour: a 1px 2/2 dashed line in the left cell's
        // colour sits inside the pair over the tint.
        assertDashPattern(
            message = "internal merge border",
            offsets = 1..(height - 2),
            color = conflict,
            other = resolved,
            background = tint,
            pixelAt = { offset -> rgb(image, junction - 1, y0 + offset) },
        )
        // The dashed line lives in the left cell only; the right cell keeps its tint.
        for (offset in 1..(height - 2)) {
            assertEquals(tint, rgb(image, junction, y0 + offset), "no dash pixel in the right cell at offset $offset")
        }
    }

    @Test
    fun `a conflict left of a resolved cell keeps the thick band on the shared line`() {
        val grid = grid(
            sheet(
                merge = mapOf(
                    (2 to 2) to true,
                    (2 to 3) to false,
                )
            )
        )
        val image = paint(grid)
        val conflict = mergeColor(grid, MergeMark.CONFLICT)
        val resolved = mergeColor(grid, MergeMark.RESOLVED)
        val tint = mergeTintOverBackground(grid, MergeMark.CONFLICT)
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val x0 = geo.colX[2]
        val junction = geo.colX[3]
        val x2 = geo.colX[4]
        val y0 = geo.rowY[2]
        val y1 = geo.rowY[3]
        val midY = (y0 + y1) / 2
        val leftMidX = (x0 + junction) / 2
        val rightMidX = (junction + x2) / 2

        // Shared line: the thick CONFLICT band covers both pixels of the line on every row, hiding
        // the thin RESOLVED left side; the two groups draw no internal dash between them.
        for (y in y0 until y1) {
            assertEquals(conflict, rgb(image, junction - 1, y), "conflict band left pixel of the line at y=$y")
            assertEquals(conflict, rgb(image, junction, y), "conflict band right pixel of the line at y=$y")
        }
        assertEquals(conflict, rgb(image, junction, y0 - 1), "top-right corner of the conflict area")
        assertEquals(conflict, rgb(image, junction, y1), "bottom-right corner of the conflict area")

        // Conflict cell: thick outer sides and tint.
        assertEquals(conflict, rgb(image, x0 - 1, midY), "conflict left outer band")
        assertEquals(conflict, rgb(image, x0, midY), "conflict left inner band")
        assertEquals(tint, rgb(image, leftMidX, midY), "conflict cell interior tint")
        assertEquals(conflict, rgb(image, leftMidX, y0 - 1), "conflict top outer band")
        assertEquals(conflict, rgb(image, leftMidX, y0), "conflict top inner band")
        assertEquals(conflict, rgb(image, leftMidX, y1 - 1), "conflict bottom inner band")
        assertEquals(conflict, rgb(image, leftMidX, y1), "conflict bottom outer band")

        // Resolved cell: its thin top/bottom/right sides stay visible, the interior has no tint.
        assertEquals(resolved, rgb(image, rightMidX, y0), "resolved top inner half")
        assertEquals(background, rgb(image, rightMidX, y0 - 1), "resolved top outer half is not painted")
        assertEquals(resolved, rgb(image, rightMidX, y1 - 1), "resolved bottom inner half")
        assertEquals(background, rgb(image, rightMidX, y1), "resolved bottom outer half is not painted")
        assertEquals(resolved, rgb(image, x2 - 1, midY), "resolved right inner half")
        assertEquals(background, rgb(image, x2, midY), "resolved right outer half is not painted")
        assertEquals(background, rgb(image, rightMidX, midY), "resolved interior carries no tint")
    }

    @Test
    fun `a conflict right of a resolved cell keeps the thick band on the shared line`() {
        val grid = grid(
            sheet(
                merge = mapOf(
                    (2 to 2) to false,
                    (2 to 3) to true,
                )
            )
        )
        val image = paint(grid)
        val conflict = mergeColor(grid, MergeMark.CONFLICT)
        val resolved = mergeColor(grid, MergeMark.RESOLVED)
        val tint = mergeTintOverBackground(grid, MergeMark.CONFLICT)
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val x0 = geo.colX[2]
        val junction = geo.colX[3]
        val x2 = geo.colX[4]
        val y0 = geo.rowY[2]
        val y1 = geo.rowY[3]
        val midY = (y0 + y1) / 2
        val leftMidX = (x0 + junction) / 2
        val rightMidX = (junction + x2) / 2

        // Shared line: the thick CONFLICT band covers both pixels of the line, hiding the thin
        // RESOLVED right side; no internal dash between the two groups.
        for (y in y0 until y1) {
            assertEquals(conflict, rgb(image, junction - 1, y), "conflict band left pixel of the line at y=$y")
            assertEquals(conflict, rgb(image, junction, y), "conflict band right pixel of the line at y=$y")
        }
        assertEquals(conflict, rgb(image, junction - 1, y0 - 1), "top-left corner of the conflict area")

        // Resolved cell: its thin left/top/bottom sides stay visible, the interior has no tint.
        assertEquals(resolved, rgb(image, x0, midY), "resolved left inner half")
        assertEquals(background, rgb(image, x0 - 1, midY), "resolved left outer half is not painted")
        assertEquals(resolved, rgb(image, leftMidX, y0), "resolved top inner half")
        assertEquals(background, rgb(image, leftMidX, y0 - 1), "resolved top outer half is not painted")
        assertEquals(resolved, rgb(image, leftMidX, y1 - 1), "resolved bottom inner half")
        assertEquals(background, rgb(image, leftMidX, y1), "resolved bottom outer half is not painted")
        assertEquals(background, rgb(image, leftMidX, midY), "resolved interior carries no tint")

        // Conflict cell: thick outer sides and tint.
        assertEquals(conflict, rgb(image, rightMidX, y0 - 1), "conflict top outer band")
        assertEquals(conflict, rgb(image, rightMidX, y0), "conflict top inner band")
        assertEquals(conflict, rgb(image, rightMidX, y1 - 1), "conflict bottom inner band")
        assertEquals(conflict, rgb(image, rightMidX, y1), "conflict bottom outer band")
        assertEquals(conflict, rgb(image, x2 - 1, midY), "conflict right inner band")
        assertEquals(conflict, rgb(image, x2, midY), "conflict right outer band")
        assertEquals(conflict, rgb(image, x2, y0 - 1), "conflict top-right corner")
        assertEquals(conflict, rgb(image, x2, y1), "conflict bottom-right corner")
        assertEquals(tint, rgb(image, rightMidX, midY), "conflict cell interior tint")
    }

    @Test
    fun `merge marks alone build the area cache and draw contours`() {
        val sheet = sheet(merge = mapOf((2 to 3) to true))
        assertTrue(sheet.diff!!.changedCells.isEmpty(), "the fixture must carry no diff cell marks")
        assertTrue(sheet.diff!!.hasAnyCellMark, "merge marks count as cell marks")
        val grid = grid(sheet)
        assertEquals(1, grid.markAreaBuildsForTests, "merge marks must build the area cache once")
        val image = paint(grid)
        val conflict = mergeColor(grid, MergeMark.CONFLICT)
        val tint = mergeTintOverBackground(grid, MergeMark.CONFLICT)
        val geo = grid.geometry
        val x0 = geo.colX[3]
        val x1 = geo.colX[4]
        val y0 = geo.rowY[2]
        val y1 = geo.rowY[3]
        val midX = (x0 + x1) / 2
        val midY = (y0 + y1) / 2

        assertEquals(conflict, rgb(image, x0 - 1, midY), "left band outer pixel")
        assertEquals(conflict, rgb(image, x0, midY), "left band inner pixel")
        assertEquals(conflict, rgb(image, x1 - 1, midY), "right band inner pixel")
        assertEquals(conflict, rgb(image, x1, midY), "right band outer pixel")
        assertEquals(conflict, rgb(image, midX, y0 - 1), "top band outer pixel")
        assertEquals(conflict, rgb(image, midX, y0), "top band inner pixel")
        assertEquals(conflict, rgb(image, midX, y1 - 1), "bottom band inner pixel")
        assertEquals(conflict, rgb(image, midX, y1), "bottom band outer pixel")
        assertEquals(tint, rgb(image, midX, midY), "conflict interior tint")
    }

    @Test
    fun `a merge conflict on the anchor outlines the whole merged region`() {
        val region = CellRange(1, 1, 2, 3)
        val grid = grid(
            sheet(
                merge = mapOf((1 to 1) to true),
                merged = listOf(region),
            )
        )
        val image = paint(grid)
        val conflict = mergeColor(grid, MergeMark.CONFLICT)
        val tint = mergeTintOverBackground(grid, MergeMark.CONFLICT)
        val geo = grid.geometry
        val x0 = geo.colX[1]
        val x1 = geo.colX[4]
        val y0 = geo.rowY[1]
        val y1 = geo.rowY[3]
        val midX = (x0 + x1) / 2
        val midY = (y0 + y1) / 2

        for (y in y0 until y1) {
            assertEquals(conflict, rgb(image, x0 - 1, y), "region left outer band at y=$y")
            assertEquals(conflict, rgb(image, x0, y), "region left inner band at y=$y")
            assertEquals(conflict, rgb(image, x1 - 1, y), "region right inner band at y=$y")
            assertEquals(conflict, rgb(image, x1, y), "region right outer band at y=$y")
        }
        for (x in x0 until x1) {
            assertEquals(conflict, rgb(image, x, y0 - 1), "region top outer band at x=$x")
            assertEquals(conflict, rgb(image, x, y0), "region top inner band at x=$x")
            assertEquals(conflict, rgb(image, x, y1 - 1), "region bottom inner band at x=$x")
            assertEquals(conflict, rgb(image, x, y1), "region bottom outer band at x=$x")
        }
        assertEquals(conflict, rgb(image, x0 - 1, y0 - 1), "region top-left corner pixel")
        assertEquals(conflict, rgb(image, x1, y0 - 1), "region top-right corner pixel")
        assertEquals(conflict, rgb(image, x0 - 1, y1), "region bottom-left corner pixel")
        assertEquals(conflict, rgb(image, x1, y1), "region bottom-right corner pixel")

        // The internal cell borders of the region carry no contour or dash: the merged region is
        // one tinted rectangle.
        for (internalX in listOf(geo.colX[2], geo.colX[3])) {
            for (y in listOf(y0 + 3, midY, y1 - 4)) {
                assertEquals(tint, rgb(image, internalX, y), "no internal vertical line at x=$internalX, y=$y")
            }
        }
        for (x in listOf(x0 + 4, geo.colX[2], midX, geo.colX[3], x1 - 4)) {
            assertEquals(tint, rgb(image, x, geo.rowY[2]), "no internal horizontal line at x=$x")
        }
        assertEquals(tint, rgb(image, midX, midY), "the region interior carries the conflict tint")
    }

    @Test
    fun `a merge mark on a non anchor cell of a merged region is ignored`() {
        val region = CellRange(1, 1, 2, 3)
        val plain = paint(grid(sheet(merged = listOf(region))))
        val nonAnchor = paint(
            grid(
                sheet(
                    merge = mapOf((2 to 2) to true),
                    merged = listOf(region),
                )
            )
        )
        assertEquals(0, differingPixels(plain, nonAnchor), "a non-anchor merge mark must not change a single pixel")
    }

    @Test
    fun `mark contours keep their pixel thickness at zoom levels 1_5 and 2`() {
        for (zoom in listOf(1.5f, 2f)) {
            val grid = grid(
                sheet(
                    changed = mapOf((2 to 3) to DiffMark.CHANGED),
                    merge = mapOf((4 to 2) to false),
                )
            ) { it.setZoom(zoom) }
            val image = paint(grid)
            val changed = markColor(grid, DiffMark.CHANGED)
            val resolved = mergeColor(grid, MergeMark.RESOLVED)
            val background = backgroundColor(grid)
            val geo = grid.geometry
            assertEquals(zoom, geo.zoom, "the geometry must follow the zoom")

            // Thick diff band: two screen pixels centred on the zoomed cell border line.
            val x0 = geo.colX[3]
            val x1 = geo.colX[4]
            val y0 = geo.rowY[2]
            val y1 = geo.rowY[3]
            val midX = (x0 + x1) / 2
            val midY = (y0 + y1) / 2
            assertEquals(changed, rgb(image, x0 - 1, midY), "zoom $zoom left band outer pixel")
            assertEquals(changed, rgb(image, x0, midY), "zoom $zoom left band inner pixel")
            assertEquals(background, rgb(image, x0 + 1, midY), "zoom $zoom no band one pixel inside left")
            assertEquals(background, rgb(image, x0 + 2, midY), "zoom $zoom no band two pixels inside left")
            assertEquals(background, rgb(image, x0 - 2, midY), "zoom $zoom no band outside left")
            assertEquals(changed, rgb(image, x1 - 1, midY), "zoom $zoom right band inner pixel")
            assertEquals(changed, rgb(image, x1, midY), "zoom $zoom right band outer pixel")
            assertEquals(background, rgb(image, x1 - 2, midY), "zoom $zoom no band one pixel inside right")
            assertEquals(background, rgb(image, x1 + 1, midY), "zoom $zoom no band outside right")
            assertEquals(changed, rgb(image, midX, y0 - 1), "zoom $zoom top band outer pixel")
            assertEquals(changed, rgb(image, midX, y0), "zoom $zoom top band inner pixel")
            assertEquals(background, rgb(image, midX, y0 + 1), "zoom $zoom no band one pixel inside top")
            assertEquals(background, rgb(image, midX, y0 + 2), "zoom $zoom no band two pixels inside top")
            assertEquals(changed, rgb(image, midX, y1 - 1), "zoom $zoom bottom band inner pixel")
            assertEquals(changed, rgb(image, midX, y1), "zoom $zoom bottom band outer pixel")
            assertEquals(background, rgb(image, midX, y1 - 2), "zoom $zoom no band one pixel inside bottom")
            assertEquals(background, rgb(image, midX, y1 - 3), "zoom $zoom no band two pixels inside bottom")
            assertEquals(changed, rgb(image, x0 - 1, y0 - 1), "zoom $zoom top-left corner pixel")
            assertEquals(changed, rgb(image, x1, y1), "zoom $zoom bottom-right corner pixel")

            // Thin resolved contour: one screen pixel at the inner half of the zoomed border lines.
            val rx0 = geo.colX[2]
            val rx1 = geo.colX[3]
            val ry0 = geo.rowY[4]
            val ry1 = geo.rowY[5]
            val rMidX = (rx0 + rx1) / 2
            val rMidY = (ry0 + ry1) / 2
            assertEquals(resolved, rgb(image, rMidX, ry0), "zoom $zoom resolved top inner half")
            assertEquals(background, rgb(image, rMidX, ry0 - 1), "zoom $zoom resolved top outer half")
            assertEquals(resolved, rgb(image, rMidX, ry1 - 1), "zoom $zoom resolved bottom inner half")
            assertEquals(background, rgb(image, rMidX, ry1), "zoom $zoom resolved bottom outer half")
            assertEquals(resolved, rgb(image, rx0, rMidY), "zoom $zoom resolved left inner half")
            assertEquals(background, rgb(image, rx0 - 1, rMidY), "zoom $zoom resolved left outer half")
            assertEquals(resolved, rgb(image, rx1 - 1, rMidY), "zoom $zoom resolved right inner half")
            assertEquals(background, rgb(image, rx1, rMidY), "zoom $zoom resolved right outer half")
            assertEquals(background, rgb(image, rMidX, rMidY), "zoom $zoom resolved interior has no tint")
        }
    }

    @Test
    fun `a scrolled viewport paints only the visible part of the contour`() {
        val grid = grid(
            sheet(
                changed = mapOf(
                    (2 to 2) to DiffMark.CHANGED,
                    (6 to 0) to DiffMark.ADDED,
                )
            )
        )
        val scrolled = paintScrolled(grid, scrollX = 150, scrollY = 0, width = 300, height = 120)
        val visible = grid.visibleRect
        assertEquals(150, visible.x, "the fixture must be scrolled horizontally")
        assertEquals(0, visible.y, "the fixture must not be scrolled vertically")
        val changed = markColor(grid, DiffMark.CHANGED)
        val added = markColor(grid, DiffMark.ADDED)
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val x0 = geo.colX[2]
        val x1 = geo.colX[3]
        val y0 = geo.rowY[2]
        val y1 = geo.rowY[3]
        val midY = (y0 + y1) / 2
        val viewport = scrolled.viewport

        // Geometry point of the grid to a pixel of the viewport image.
        fun at(gx: Int, gy: Int): Int =
            rgb(scrolled.image, viewport.x + gx - visible.x, viewport.y + gy - visible.y)

        // The marked cell starts left of the viewport: its left contour is clipped away and no
        // band is painted along the viewport edge inside the cell interior.
        assertTrue(x0 < visible.x && visible.x < x1, "the fixture cell must cross the left viewport edge")
        assertEquals(background, at(visible.x, midY), "the cell interior at the viewport edge stays plain")
        assertEquals(background, at(visible.x + 1, midY), "no clipped contour inside the cell")

        // The visible part of the contour is intact: top and bottom bands continue up to the
        // viewport edge, the right band keeps its two pixels.
        for (gx in listOf(visible.x, visible.x + 1, x1 - 1)) {
            assertEquals(changed, at(gx, y0 - 1), "visible top outer band at x=$gx")
            assertEquals(changed, at(gx, y0), "visible top inner band at x=$gx")
            assertEquals(changed, at(gx, y1 - 1), "visible bottom inner band at x=$gx")
            assertEquals(changed, at(gx, y1), "visible bottom outer band at x=$gx")
        }
        assertEquals(changed, at(x1 - 1, midY), "visible right inner band")
        assertEquals(changed, at(x1, midY), "visible right outer band")
        assertEquals(background, at(x1 - 2, midY), "one pixel inside the right band stays plain")
        assertEquals(background, at(visible.x, y0 - 2), "above the visible top band stays plain")

        // The ADDED cell lies completely outside the viewport: none of its colour may appear.
        var addedPixels = 0
        for (y in viewport.y until viewport.y + viewport.height) {
            for (x in viewport.x until viewport.x + viewport.width) {
                if (rgb(scrolled.image, x, y) == added) addedPixels++
            }
        }
        assertEquals(0, addedPixels, "a mark outside the viewport must not paint a single pixel")
    }

    @Test
    fun `mark area cache rebuilds once per model or geometry change and never on paint`() {
        val grid = XlsGridComponent()
        grid.setTheme(XlsTheme.current(false))
        grid.setSheet(sheet(changed = mapOf((2 to 2) to DiffMark.CHANGED)), 1f)
        assertEquals(1, grid.markAreaBuildsForTests, "setSheet with marks builds once")

        paint(grid)
        paint(grid)
        assertEquals(1, grid.markAreaBuildsForTests, "painting must reuse the cache")

        grid.setZoom(1.5f)
        assertEquals(2, grid.markAreaBuildsForTests, "setZoom builds once")

        grid.updateSheet(sheet(changed = mapOf((2 to 2) to DiffMark.ADDED)))
        assertEquals(3, grid.markAreaBuildsForTests, "updateSheet with changed marks builds once")

        grid.updateCellValues(sheet(changed = mapOf((3 to 3) to DiffMark.CHANGED)))
        assertEquals(4, grid.markAreaBuildsForTests, "same-size updateCellValues with marks builds once")

        grid.updateSheetMetrics(sheet(changed = mapOf((3 to 3) to DiffMark.CHANGED)))
        assertEquals(5, grid.markAreaBuildsForTests, "updateSheetMetrics builds once")

        // A size change rebuilds through rebuildGeometry(); updateCellValues must not add a
        // second build in its else branch.
        grid.updateCellValues(sheet(rows = 9, changed = mapOf((2 to 2) to DiffMark.CHANGED)))
        assertEquals(6, grid.markAreaBuildsForTests, "size-changing updateCellValues builds once, not twice")

        // A sheet without cell marks resets the cache without counting a build.
        grid.setSheet(sheet(), 1f)
        assertEquals(6, grid.markAreaBuildsForTests, "a sheet without cell marks must not build")
        paint(grid)
        assertEquals(6, grid.markAreaBuildsForTests, "painting an unmarked sheet must not build")

        // Merge marks alone count as cell marks too.
        grid.setSheet(sheet(merge = mapOf((2 to 2) to true)), 1f)
        assertEquals(7, grid.markAreaBuildsForTests, "merge-only marks build the cache")
    }

    @Test
    fun `two paints of a marked grid are pixel identical and write the artifact`() {
        val grid = grid(
            sheet(
                changed = mapOf(
                    (1 to 1) to DiffMark.CHANGED,
                    (1 to 2) to DiffMark.ADDED,
                    (2 to 1) to DiffMark.CHANGED,
                ),
                merge = mapOf(
                    (4 to 2) to true,
                    (4 to 3) to false,
                    (5 to 2) to true,
                ),
            )
        )
        val first = paint(grid)
        val second = paint(grid)
        assertEquals(0, differingPixels(first, second), "repeated painting must be bit identical")

        val dir = File("build/reports/render")
        dir.mkdirs()
        val file = File(dir, "mark-areas.png")
        ImageIO.write(first, "png", file)
        assertTrue(file.isFile && file.length() > 0, "the mark-areas.png artifact must be written")
        assertTrue(countColor(first, markColor(grid, DiffMark.CHANGED)) > 0, "the artifact shows the CHANGED contour")
        assertTrue(countColor(first, markColor(grid, DiffMark.ADDED)) > 0, "the artifact shows the ADDED contour")
        assertTrue(countColor(first, mergeColor(grid, MergeMark.CONFLICT)) > 0, "the artifact shows the conflict band")
        assertTrue(countColor(first, mergeColor(grid, MergeMark.RESOLVED)) > 0, "the artifact shows the resolved contour")
        assertTrue(
            countColor(first, mergeTintOverBackground(grid, MergeMark.CONFLICT)) > 0,
            "the artifact shows the conflict tint",
        )
    }

    @Test
    fun `an internal dash follows a partially marked neighbour along the right side of a merged region`() {
        // Region A1:A2 is marked; B1 is plain, B2 carries the same mark. The contour of the
        // region's right side is open on row 1 only, so the dashed internal border must cover
        // row 1 while row 0 keeps the solid contour band.
        val region = CellRange(0, 0, 1, 0)
        val grid = grid(
            sheet(
                changed = mapOf(
                    (0 to 0) to DiffMark.CHANGED,
                    (1 to 1) to DiffMark.CHANGED,
                ),
                merged = listOf(region),
            )
        )
        val image = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        val other = grid.theme.markColor(DiffMark.ADDED).rgb and 0xFFFFFF
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val line = geo.colX[1] - 1
        val row1Start = geo.rowY[1]
        val row1Height = geo.rowY[2] - row1Start

        val row0Mid = (geo.rowY[0] + geo.rowY[1]) / 2
        assertEquals(mark, rgb(image, line, row0Mid), "row 0 right band inner pixel")
        assertEquals(mark, rgb(image, geo.colX[1], row0Mid), "row 0 right band outer pixel")

        assertDashPattern(
            message = "right internal border of the merged region",
            offsets = 1..(row1Height - 2),
            color = mark,
            other = other,
            background = background,
            pixelAt = { offset -> rgb(image, line, row1Start + offset) },
        )
        assertEquals(background, rgb(image, line - 1, row1Start + row1Height / 2), "no dash pixel inside the region")
        assertEquals(background, rgb(image, geo.colX[1], row1Start + row1Height / 2), "no dash pixel in the right cell")
    }

    @Test
    fun `an internal dash follows a partially marked neighbour along the bottom side of a merged region`() {
        // Region A3:B3 is marked; A4 is marked, B4 is plain. The contour of the region's bottom
        // side is open under column 2 only, so the dash runs along that column and column 3
        // keeps the solid contour band.
        val region = CellRange(2, 2, 2, 3)
        val grid = grid(
            sheet(
                changed = mapOf(
                    (2 to 2) to DiffMark.CHANGED,
                    (3 to 2) to DiffMark.CHANGED,
                ),
                merged = listOf(region),
            )
        )
        val image = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        val other = grid.theme.markColor(DiffMark.ADDED).rgb and 0xFFFFFF
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val line = geo.rowY[3] - 1
        val x0 = geo.colX[2]
        val width = geo.colX[3] - x0
        val col3MidX = (geo.colX[3] + geo.colX[4]) / 2

        assertEquals(mark, rgb(image, col3MidX, line), "column 3 bottom band inner pixel")
        assertEquals(mark, rgb(image, col3MidX, geo.rowY[3]), "column 3 bottom band outer pixel")

        assertDashPattern(
            message = "bottom internal border of the merged region",
            offsets = 1..(width - 2),
            color = mark,
            other = other,
            background = background,
            pixelAt = { offset -> rgb(image, x0 + offset, line) },
        )
        assertEquals(background, rgb(image, x0 + width / 2, line - 1), "no dash pixel inside the region")
        assertEquals(background, rgb(image, x0 + width / 2, geo.rowY[3] + 1), "no dash pixel in the cell below")
    }

    @Test
    fun `a merged region beyond the sheet extent is clamped when building mark areas`() {
        // A public SheetModel constructor accepts a region reaching past the last column; the
        // contour cache must clamp it to the sheet extent instead of indexing the geometry out
        // of bounds.
        val region = CellRange(0, 0, 2, 5)
        val grid = grid(
            sheet(
                rows = 4,
                cols = 4,
                changed = mapOf((0 to 0) to DiffMark.CHANGED),
                merged = listOf(region),
            )
        )
        assertEquals(1, grid.markAreaBuildsForTests, "setSheet with marks builds once")
        val image = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        val background = backgroundColor(grid)
        val geo = grid.geometry
        val midX = geo.colX[1] / 2
        val midY = geo.rowY[3] - 3

        assertEquals(mark, rgb(image, 0, midY), "left contour closes inside the left edge")
        assertEquals(mark, rgb(image, midX, 0), "top contour closes inside the top edge")
        assertEquals(mark, rgb(image, geo.totalWidth - 1, midY), "right contour closes inside the right edge")
        assertEquals(mark, rgb(image, midX, geo.rowY[3] - 1), "bottom contour sits on the clamped region bottom")
        assertEquals(mark, rgb(image, midX, geo.rowY[3]), "bottom contour outer pixel on the clamped region bottom")
        assertEquals(background, rgb(image, midX, geo.rowY[2] - 2), "region interior stays plain")
    }

    @Test
    fun `a mark in a placeholder row draws no contour`() {
        val plain = paint(grid(sheet(placeholderRows = setOf(2))))
        val placeheld = paint(
            grid(
                sheet(
                    changed = mapOf((2 to 1) to DiffMark.CHANGED),
                    placeholderRows = setOf(2),
                )
            )
        )
        assertEquals(0, differingPixels(plain, placeheld), "a mark in a placeholder row must not paint anything")
    }

    @Test
    fun `a theme change keeps the area cache and paints the contour in the new theme colours`() {
        val grid = grid(sheet(changed = mapOf((2 to 3) to DiffMark.CHANGED)))
        val geo = grid.geometry
        val x0 = geo.colX[3]
        val x1 = geo.colX[4]
        val midY = (geo.rowY[2] + geo.rowY[3]) / 2
        assertEquals(1, grid.markAreaBuildsForTests, "setSheet with marks builds once")
        val before = paint(grid)
        assertEquals(
            grid.theme.markColor(DiffMark.CHANGED).rgb and 0xFFFFFF,
            rgb(before, x0 - 1, midY),
            "contour in the initial theme colour",
        )

        grid.setTheme(XlsTheme.current(true))
        assertEquals(1, grid.markAreaBuildsForTests, "a theme change must not rebuild the area cache")
        val after = paint(grid)
        val newTheme = XlsTheme.current(true)
        val newColor = newTheme.markColor(DiffMark.CHANGED).rgb and 0xFFFFFF
        // The diff palette depends on the IDE brightness only (not on originalColors), so the
        // RGB usually equals the old one in a test environment; the pixel still has to come from
        // the new theme and the cache must not have been rebuilt.
        assertEquals(newColor, rgb(after, x0 - 1, midY), "left contour pixel in the new theme colour")
        assertEquals(newColor, rgb(after, x1, midY), "right contour pixel in the new theme colour")
    }

    @Test
    fun `clearing the marks through updateCellValues drops the old contour`() {
        val grid = grid(sheet(changed = mapOf((2 to 2) to DiffMark.CHANGED)))
        assertEquals(1, grid.markAreaBuildsForTests, "setSheet with marks builds once")
        val marked = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        assertTrue(countColor(marked, mark) > 0, "the fixture must paint the contour")

        grid.updateCellValues(sheet())
        assertEquals(1, grid.markAreaBuildsForTests, "clearing the marks resets the cache without counting a build")
        val after = paint(grid)
        assertEquals(
            0,
            differingPixels(after, paint(grid(sheet()))),
            "the old contour must be gone after clearing the marks",
        )
    }

    @Test
    fun `the internal dashed border is painted over the worksheet gridlines`() {
        val grid = grid(
            sheet(
                changed = mapOf(
                    (2 to 2) to DiffMark.CHANGED,
                    (2 to 3) to DiffMark.CHANGED,
                ),
                showGridlines = true,
            )
        )
        val image = paint(grid)
        val mark = markColor(grid, DiffMark.CHANGED)
        val other = grid.theme.markColor(DiffMark.ADDED).rgb and 0xFFFFFF
        val gridLine = grid.theme.gridLine.rgb and 0xFFFFFF
        val geo = grid.geometry
        val line = geo.colX[3] - 1
        val y0 = geo.rowY[2]
        val height = geo.rowY[3] - y0

        // A dash gap shows the gridline underneath, a full dash pixel shows the mark colour.
        assertDashPattern(
            message = "internal border over the gridline",
            offsets = 1..(height - 2),
            color = mark,
            other = other,
            background = gridLine,
            pixelAt = { offset -> rgb(image, line, y0 + offset) },
        )
        assertTrue(countColor(image, gridLine) > 0, "the fixture must paint gridlines")
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Asserts the antialiased profile of a 1px 2/2 dashed line drawn from the pixel index [from]
     * to [until] along one axis. Java2D places line endpoints on pixel centres, so a dash of
     * length 2 starting at offset 0 covers offset 1 fully and leaves half covered pixels at
     * offsets 0 and 2; offset 3 is the gap. The period is 4 pixels. Full pixels carry the exact
     * mark [color], gaps carry the [background], half pixels are a blend between them.
     */
    private fun assertDashPattern(
        message: String,
        offsets: IntRange,
        color: Int,
        other: Int,
        background: Int,
        pixelAt: (Int) -> Int,
    ) {
        var full = 0
        var half = 0
        var gap = 0
        for (offset in offsets) {
            val pixel = pixelAt(offset)
            when (offset % 4) {
                1 -> {
                    assertEquals(color, pixel, "$message: full dash at offset $offset")
                    full++
                }
                3 -> {
                    assertEquals(background, pixel, "$message: gap at offset $offset")
                    gap++
                }
                else -> {
                    assertNotEquals(background, pixel, "$message: antialiased dash end at offset $offset")
                    assertNotEquals(color, pixel, "$message: antialiased dash end at offset $offset")
                    assertNotEquals(other, pixel, "$message: antialiased dash end at offset $offset")
                    assertBlend(color, background, pixel, "$message: antialiased dash end at offset $offset")
                    half++
                }
            }
        }
        assertTrue(full > 0 && gap > 0 && half > 0, "$message: expected a repeating 2/2 dash")
        assertTrue(full < gap + half, "$message: the border must not be a solid stripe")
    }

    /** Asserts every colour channel of [pixel] lies between [background] and [color] (1 tolerance). */
    private fun assertBlend(color: Int, background: Int, pixel: Int, message: String) {
        for (shift in intArrayOf(16, 8, 0)) {
            val expected = (color shr shift) and 0xFF
            val base = (background shr shift) and 0xFF
            val actual = (pixel shr shift) and 0xFF
            assertTrue(
                actual in (min(expected, base) - 1)..(max(expected, base) + 1),
                "$message: channel $shift of ${"%06X".format(pixel)} is not between " +
                    "${"%06X".format(background)} and ${"%06X".format(color)}",
            )
        }
    }

    private fun sheet(
        rows: Int = 8,
        cols: Int = 8,
        changed: Map<Pair<Int, Int>, DiffMark> = emptyMap(),
        merge: Map<Pair<Int, Int>, Boolean> = emptyMap(),
        hiddenRows: Set<Int> = emptySet(),
        hiddenCols: Set<Int> = emptySet(),
        placeholderCols: Set<Int> = emptySet(),
        placeholderRows: Set<Int> = emptySet(),
        merged: List<CellRange> = emptyList(),
        texts: Map<Pair<Int, Int>, String> = emptyMap(),
        freezeRows: Int = 0,
        freezeCols: Int = 0,
        showGridlines: Boolean = false,
    ): SheetModel {
        val rowModels = Array<RowModel?>(rows) { row ->
            val rowTexts = texts.filterKeys { it.first == row }
            if (rowTexts.isEmpty()) {
                null
            } else {
                val maxCol = rowTexts.keys.maxOf { it.second }
                val cells = arrayOfNulls<CellModel>(maxCol + 1)
                for ((key, text) in rowTexts) {
                    cells[key.second] = CellModel(row, key.second, CellKind.TEXT, text, 0)
                }
                RowModel(row, 17f, row in hiddenRows, cells)
            }
        }
        return SheetModel(
            index = 0,
            name = "Data",
            hidden = false,
            tabColor = null,
            rowCount = rows,
            colCount = cols,
            rows = rowModels,
            rowHeights = FloatArray(rows) { 17f },
            colWidths = FloatArray(cols) { 64f },
            hiddenRows = BooleanArray(rows) { it in hiddenRows },
            hiddenCols = BooleanArray(cols) { it in hiddenCols },
            merged = merged,
            freezeRows = freezeRows,
            freezeCols = freezeCols,
            showGridlines = showGridlines,
            rtl = false,
            styles = StyleTable(emptyMap(), CellStyleModel(0, FontModel("Arial", 10f))),
            usedRows = rows,
            usedCols = cols,
            diff = SheetDiffMarks(
                rowMarks = arrayOfNulls(rows),
                colMarks = arrayOfNulls(cols),
                changedCells = changed.mapKeys { CellRange.keyOf(it.key.first, it.key.second) },
                placeholderRows = BooleanArray(rows) { it in placeholderRows },
                placeholderCols = BooleanArray(cols) { it in placeholderCols },
                displayRows = IntArray(rows) { it + 1 },
                displayCols = IntArray(cols) { it },
                collapsedRows = BooleanArray(rows),
                collapsedCols = BooleanArray(cols),
                mergeConflicts = merge.mapKeys { CellRange.keyOf(it.key.first, it.key.second) },
            ),
        )
    }

    /** Grid on [sheet] at zoom 1 with the active cell moved away from the fixture marks. */
    private fun grid(sheet: SheetModel, configure: (XlsGridComponent) -> Unit = {}): XlsGridComponent {
        val grid = XlsGridComponent()
        grid.setTheme(XlsTheme.current(false))
        grid.setSheet(sheet, 1f)
        grid.selectCell(sheet.rowCount - 1, sheet.colCount - 1)
        configure(grid)
        grid.size = Dimension(WIDTH, HEIGHT)
        return grid
    }

    private fun markColor(grid: XlsGridComponent, mark: DiffMark): Int =
        grid.theme.markColor(mark).rgb and 0xFFFFFF

    private fun mergeColor(grid: XlsGridComponent, mark: MergeMark): Int =
        grid.theme.mergeColor(mark).rgb and 0xFFFFFF

    /** Exact pixel a cell interior gets from [XlsGridComponent]'s merge tint over the sheet background. */
    private fun mergeTintOverBackground(grid: XlsGridComponent, mark: MergeMark): Int {
        val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            graphics.color = grid.theme.sheetBackground
            graphics.fillRect(0, 0, 1, 1)
            graphics.color = grid.theme.mergeTint(mark)
            graphics.fillRect(0, 0, 1, 1)
        } finally {
            graphics.dispose()
        }
        return image.getRGB(0, 0) and 0xFFFFFF
    }

    private fun backgroundColor(grid: XlsGridComponent): Int =
        grid.theme.sheetBackground.rgb and 0xFFFFFF

    private fun paint(grid: XlsGridComponent): BufferedImage {
        grid.size = Dimension(WIDTH, HEIGHT)
        val image = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            grid.paint(graphics)
        } finally {
            graphics.dispose()
        }
        return image
    }

    private fun rgb(image: BufferedImage, x: Int, y: Int): Int = image.getRGB(x, y) and 0xFFFFFF

    private fun differingPixels(left: BufferedImage, right: BufferedImage): Int {
        var count = 0
        for (y in 0 until left.height) {
            for (x in 0 until left.width) {
                if (left.getRGB(x, y) != right.getRGB(x, y)) count++
            }
        }
        return count
    }

    private class Scrolled(val image: BufferedImage, val viewport: Rectangle)

    /** Paints [grid] inside a scroll pane sized to the image and scrolled to ([scrollX], [scrollY]). */
    private fun paintScrolled(
        grid: XlsGridComponent,
        scrollX: Int,
        scrollY: Int,
        width: Int,
        height: Int,
    ): Scrolled {
        val scroll = JBScrollPane(grid)
        scroll.setSize(width, height)
        layoutTree(scroll)
        scroll.viewport.viewPosition = Point(scrollX, scrollY)
        layoutTree(scroll)
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            scroll.paint(graphics)
        } finally {
            graphics.dispose()
        }
        val origin = SwingUtilities.convertPoint(scroll.viewport, 0, 0, scroll)
        return Scrolled(image, Rectangle(origin.x, origin.y, scroll.viewport.width, scroll.viewport.height))
    }

    private fun layoutTree(component: Component) {
        if (component is Container) {
            component.doLayout()
            for (child in component.components) layoutTree(child)
        }
    }

    private fun countColor(image: BufferedImage, color: Int): Int {
        var count = 0
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                if (rgb(image, x, y) == color) count++
            }
        }
        return count
    }

    private companion object {
        const val WIDTH = 1100
        const val HEIGHT = 620
    }
}
