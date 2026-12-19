package org.cprime.xlsviewer.ui

import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createFormattingSample
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Dimension
import java.awt.image.BufferedImage
import java.io.File
import java.util.Locale
import javax.imageio.ImageIO

/**
 * Search hits in the grid: the tint of every match, the stronger tint and outline of the active
 * one and the cleanup when the sheet changes. While no search is active the marks must be gone,
 * so the plain frame has to stay pixel-identical (the diff and merge markings depend on that).
 * The PNG artifact (build/reports/render/search-highlight.png) makes the highlight visible
 * without launching the IDE.
 */
class GridSearchMarkTest {

    private val sheet: SheetModel = WorkbookParser.open(createFormattingSample(), Locale.US).sheets.first()

    // The merged title of the sample (the region starts at its anchor) plus two product rows of
    // the first table, sorted keys as the binary search contract requires.
    private val titleKey = CellRange.keyOf(0, 0)
    private val firstKey = CellRange.keyOf(2, 1)
    private val secondKey = CellRange.keyOf(3, 1)
    private val matches: LongArray = longArrayOf(titleKey, firstKey, secondKey).also { it.sort() }

    @Test
    fun `search hits render tints and the active hit an outline`() {
        val plain = render(marked = false)
        val marked = render(marked = true)
        writeImage("search-highlight", marked)

        assertTrue(diffCount(plain, marked) > 0, "search marks must change the frame")
    }

    @Test
    fun `the active hit is outlined in the theme colour and every match gets a tint`() {
        // The current hit is a product cell, not the default active cell (0, 0): an overlap of
        // the two outlines on the active cell is pinned by its own test below.
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)
        grid.searchMatches = matches
        grid.currentSearchMatch = firstKey
        grid.size = Dimension(WIDTH, HEIGHT)
        val titleRect = grid.geometry.rectOf(0, 0, 0, 5)
        val hitRect = grid.geometry.rectOf(2, 1, 2, 1)

        val plain = paint(unmarkedGrid())
        val marked = paint(grid)

        // Every match carries the tint, including the merged title rect before its centred text.
        assertNotEquals(
            plain.getRGB(titleRect.x + 10, titleRect.y + titleRect.height / 2),
            marked.getRGB(titleRect.x + 10, titleRect.y + titleRect.height / 2),
            "the search tint must cover the whole merged region",
        )

        // The active hit outline is a 2f stroke centred on the rect edge: the Java2D rasteriser
        // lands its fully covered row/column one pixel inside, so that row/column carries the
        // theme colour exactly (the cell is not the active one, nothing paints over it).
        val theme = XlsTheme.current(false)
        val cx = hitRect.x + hitRect.width / 2
        assertEquals(theme.searchCurrent.rgb, marked.getRGB(cx, hitRect.y + 1))
        assertEquals(theme.searchCurrent.rgb, marked.getRGB(hitRect.x + 1, hitRect.y + hitRect.height / 2))
        assertNotEquals(plain.getRGB(cx, hitRect.y + 1), marked.getRGB(cx, hitRect.y + 1))
    }

    @Test
    fun `the current match keeps its outline when it is also the active cell`() {
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)
        grid.searchMatches = matches
        grid.currentSearchMatch = titleKey // (0, 0) is the default active cell
        grid.size = Dimension(WIDTH, HEIGHT)
        val titleRect = grid.geometry.rectOf(0, 0, 0, 5)

        val theme = XlsTheme.current(false)
        val marked = paint(grid)

        // The search outline is drawn with the cell, so the theme colour survives on the rect
        // edge even where the active cell frame surrounds the same cell; the bottom edge is
        // checked because the selection frame of the merged title covers the top one.
        val cx = titleRect.x + titleRect.width / 2
        assertEquals(theme.searchCurrent.rgb, marked.getRGB(cx, titleRect.y + titleRect.height - 2))
    }

    @Test
    fun `the frame closing inside the left edge covers the current hit outline sides`() {
        // The parser pads a small sheet to 50x12, so the sample's last content row is not the
        // sheet bottom; column 0 is the edge that closes the frame band. A current hit there
        // that is also the active cell loses its outline on the closed side, keeps it elsewhere.
        val leftKey = CellRange.keyOf(5, 0) // a product cell of column 0, inside the viewport
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)
        grid.searchMatches = (matches + leftKey).also { it.sort() }
        grid.currentSearchMatch = leftKey
        grid.selectCell(5, 0) // the hit is the active cell too, so its frame wraps the same cell
        grid.size = Dimension(WIDTH, HEIGHT)
        val hitRect = grid.geometry.rectOf(5, 0, 5, 0)

        val theme = XlsTheme.current(false)
        val marked = paint(grid)

        // Both sides of the compromise: the frame band that closes inside the block wins the
        // outline side it covers (left at column 0), while the opposite non-edge sides of the
        // hit keep the outline colour.
        val cx = hitRect.x + hitRect.width / 2
        assertEquals(theme.activeCellOutline.rgb, marked.getRGB(hitRect.x + 1, hitRect.y + hitRect.height / 2))
        assertEquals(theme.searchCurrent.rgb, marked.getRGB(cx, hitRect.y + 1))
        assertEquals(theme.searchCurrent.rgb, marked.getRGB(cx, hitRect.y + hitRect.height - 2))
    }

    private fun unmarkedGrid(): XlsGridComponent = XlsGridComponent().apply {
        setSheet(this@GridSearchMarkTest.sheet, 1f)
        size = Dimension(WIDTH, HEIGHT)
    }

    @Test
    fun `a key set without a hit renders the plain frame`() {
        val plain = render(marked = false)
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)
        grid.searchMatches = longArrayOf((firstKey + secondKey) / 2)

        assertEquals(0, diffCount(plain, paint(grid)), "an unmatched key set must paint nothing")
    }

    @Test
    fun `clearing the marks restores the plain frame pixel for pixel`() {
        val plain = render(marked = false)

        val grid = markedGrid()
        assertTrue(diffCount(plain, paint(grid)) > 0)

        grid.clearSearchMarks()

        assertEquals(0, diffCount(plain, paint(grid)), "clearing the marks must restore the plain frame")
    }

    @Test
    fun `setSheet clears the search marks`() {
        val grid = markedGrid()
        grid.setSheet(sheet, 1f)
        assertMarksCleared(grid)
    }

    @Test
    fun `updateSheet clears the search marks`() {
        val grid = markedGrid()
        grid.updateSheet(sheet)
        assertMarksCleared(grid)
    }

    @Test
    fun `updateCellValues clears the search marks`() {
        val grid = markedGrid()
        grid.updateCellValues(sheet)
        assertMarksCleared(grid)
    }

    private fun markedGrid(): XlsGridComponent {
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)
        grid.searchMatches = matches
        grid.currentSearchMatch = titleKey
        assertFalse(grid.searchMatches.isEmpty())
        assertEquals(titleKey as Any?, grid.currentSearchMatch as Any?)
        return grid
    }

    private fun assertMarksCleared(grid: XlsGridComponent) {
        assertTrue(grid.searchMatches.isEmpty())
        assertNull(grid.currentSearchMatch)
    }

    private fun render(marked: Boolean): BufferedImage {
        val grid = XlsGridComponent()
        grid.setSheet(sheet, 1f)
        if (marked) {
            grid.searchMatches = matches
            grid.currentSearchMatch = firstKey
        }
        return paint(grid)
    }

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

    private fun diffCount(a: BufferedImage, b: BufferedImage): Int {
        assertEquals(a.width, b.width)
        assertEquals(a.height, b.height)
        var count = 0
        var y = 0
        while (y < a.height) {
            var x = 0
            while (x < a.width) {
                if (a.getRGB(x, y) != b.getRGB(x, y)) count++
                x++
            }
            y++
        }
        return count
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