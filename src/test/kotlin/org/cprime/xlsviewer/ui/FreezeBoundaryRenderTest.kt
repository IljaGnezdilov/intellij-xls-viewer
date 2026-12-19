package org.cprime.xlsviewer.ui

import com.intellij.ui.components.JBScrollPane
import org.apache.poi.hssf.usermodel.HSSFWorkbook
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
import javax.swing.SwingUtilities

/**
 * Frozen-pane boundary line: a 2px line in the theme's `freezeBoundary` colour on the trailing
 * edge of the last frozen column and row, continued across the headers. Nothing is drawn without
 * a freeze, the line stays above selection tint and below the transient resize guide. The PNG
 * artifact (build/reports/render/freeze-boundary.png) shows the composite view without the IDE.
 */
class FreezeBoundaryRenderTest {

    private val sheet: SheetModel = WorkbookParser.open(createFormattingSample(), Locale.US).sheets.first()

    @Test
    fun `draws a two pixel boundary on the frozen column and row edges`() {
        val grid = grid(sheet)
        val image = paint(grid)
        val color = grid.theme.freezeBoundary.rgb and 0xFFFFFF
        val x = boundaryX(grid)
        val y = boundaryY(grid)

        for (py in 0 until HEIGHT) {
            assertEquals(color, rgb(image, x - 1, py), "vertical boundary left pixel at y=$py")
            assertEquals(color, rgb(image, x, py), "vertical boundary right pixel at y=$py")
        }
        for (px in 0 until WIDTH) {
            assertEquals(color, rgb(image, px, y - 1), "horizontal boundary top pixel at x=$px")
            assertEquals(color, rgb(image, px, y), "horizontal boundary bottom pixel at x=$px")
        }
    }

    @Test
    fun `the line changes the frame only on the boundary pixels`() {
        // A blank sheet keeps antialiased text out of the colour check below; the 2x2 frozen
        // quadrant keeps the default A1 selection frame clear of the frozen edges.
        val blank = blankSheet(freezeRows = 2, freezeCols = 2)
        val frozenGrid = grid(blank)
        val unfrozenGrid = grid(blank.withFreezePanes(0, 0))
        val frozen = paint(frozenGrid)
        val unfrozen = paint(unfrozenGrid)
        val color = frozenGrid.theme.freezeBoundary.rgb and 0xFFFFFF
        val x = boundaryX(frozenGrid)
        val y = boundaryY(frozenGrid)

        var differing = 0
        var linePixels = 0
        for (py in 0 until HEIGHT) {
            for (px in 0 until WIDTH) {
                if (unfrozen.getRGB(px, py) != frozen.getRGB(px, py)) {
                    val onBand = px == x - 1 || px == x || py == y - 1 || py == y
                    assertTrue(onBand, "pixel ($px, $py) outside the boundary bands changed")
                    differing++
                }
                if (rgb(unfrozen, px, py) == color) linePixels++
            }
        }
        assertEquals(2 * HEIGHT + 2 * WIDTH - 4, differing)
        assertEquals(0, linePixels, "an unfrozen frame must not paint the boundary colour")
    }

    @Test
    fun `no freeze draws no boundary`() {
        val grid = grid(blankSheet(freezeRows = 0, freezeCols = 0))
        val image = paint(grid)
        assertEquals(0, countColor(image, grid.theme.freezeBoundary.rgb and 0xFFFFFF))
    }

    @Test
    fun `only frozen columns draw the vertical line and only frozen rows the horizontal`() {
        val columnsGrid = grid(blankSheet(freezeRows = 0, freezeCols = 1))
        val columnsImage = paint(columnsGrid)
        val columnsColor = columnsGrid.theme.freezeBoundary.rgb and 0xFFFFFF
        val x = boundaryX(columnsGrid)
        for (py in 0 until HEIGHT) {
            assertEquals(columnsColor, rgb(columnsImage, x - 1, py))
            assertEquals(columnsColor, rgb(columnsImage, x, py))
        }
        for (py in 0 until HEIGHT) {
            for (px in 0 until WIDTH) {
                if (px == x - 1 || px == x) continue
                assertNotEquals(columnsColor, rgb(columnsImage, px, py), "no horizontal line expected at ($px, $py)")
            }
        }

        val rowsGrid = grid(blankSheet(freezeRows = 2, freezeCols = 0))
        val rowsImage = paint(rowsGrid)
        val rowsColor = rowsGrid.theme.freezeBoundary.rgb and 0xFFFFFF
        val y = boundaryY(rowsGrid)
        for (px in 0 until WIDTH) {
            assertEquals(rowsColor, rgb(rowsImage, px, y - 1))
            assertEquals(rowsColor, rgb(rowsImage, px, y))
        }
        for (py in 0 until HEIGHT) {
            for (px in 0 until WIDTH) {
                if (py == y - 1 || py == y) continue
                assertNotEquals(rowsColor, rgb(rowsImage, px, py), "no vertical line expected at ($px, $py)")
            }
        }
    }

    @Test
    fun `the boundary stays two pixel wide at 150 percent zoom`() {
        val grid = grid(blankSheet(freezeRows = 2, freezeCols = 1), zoom = 1.5f)
        val image = paint(grid)
        val color = grid.theme.freezeBoundary.rgb and 0xFFFFFF
        val x = boundaryX(grid)
        val y = boundaryY(grid)

        for (py in 0 until HEIGHT) {
            assertEquals(color, rgb(image, x - 1, py))
            assertEquals(color, rgb(image, x, py))
        }
        for (px in 0 until WIDTH) {
            assertEquals(color, rgb(image, px, y - 1))
            assertEquals(color, rgb(image, px, y))
        }
        // One pixel beyond either band stays free of the line colour.
        assertNotEquals(color, rgb(image, x - 2, HEIGHT / 2))
        assertNotEquals(color, rgb(image, x + 1, HEIGHT / 2))
        assertNotEquals(color, rgb(image, WIDTH / 2, y - 2))
        assertNotEquals(color, rgb(image, WIDTH / 2, y + 1))
    }

    @Test
    fun `headers continue the boundary line`() {
        val grid = grid(sheet)
        val color = grid.theme.freezeBoundary.rgb and 0xFFFFFF
        val frozenWidth = grid.geometry.colX[1]
        val frozenHeight = grid.geometry.rowY[2]

        val rowHeader = XlsRowHeader(grid)
        val rowWidth = grid.rowHeaderWidth()
        val rowHeight = 300
        val rowImage = paintComponent(rowHeader, rowWidth, rowHeight)
        // The last header pixel is the separator line painted after the boundary.
        for (px in 0 until rowWidth - 1) {
            assertEquals(color, rgb(rowImage, px, frozenHeight - 1))
            assertEquals(color, rgb(rowImage, px, frozenHeight))
        }

        val columnHeader = XlsColumnHeader(grid)
        val columnWidth = 800
        val columnHeight = grid.headerHeight()
        val columnImage = paintComponent(columnHeader, columnWidth, columnHeight)
        for (py in 0 until columnHeight - 1) {
            assertEquals(color, rgb(columnImage, frozenWidth - 1, py))
            assertEquals(color, rgb(columnImage, frozenWidth, py))
        }

        val corner = XlsCorner(grid)
        val cornerImage = paintComponent(corner, grid.rowHeaderWidth(), grid.headerHeight())
        assertEquals(0, countColor(cornerImage, color), "the corner never paints the boundary line")

        // Without a freeze the frozen headers differ from the frozen ones only on the boundary
        // pixels, and the corner stays unchanged.
        val unfrozen = grid(sheet.withFreezePanes(0, 0))
        val unfrozenRowHeader = XlsRowHeader(unfrozen)
        val unfrozenRowImage = paintComponent(unfrozenRowHeader, unfrozen.rowHeaderWidth(), rowHeight)
        assertEquals((rowWidth - 1) * 2, diffCount(rowImage, unfrozenRowImage))
        val unfrozenColumnHeader = XlsColumnHeader(unfrozen)
        val unfrozenColumnImage = paintComponent(unfrozenColumnHeader, columnWidth, unfrozen.headerHeight())
        assertEquals((columnHeight - 1) * 2, diffCount(columnImage, unfrozenColumnImage))
        val unfrozenCornerImage = paintComponent(XlsCorner(unfrozen), unfrozen.rowHeaderWidth(), unfrozen.headerHeight())
        assertEquals(0, diffCount(cornerImage, unfrozenCornerImage))
    }

    @Test
    fun `scrolled viewport pins the boundary to the frozen band in the grid and headers`() {
        val composite = composite(sheet, scrollY = 120, scrollX = 60)
        val image = composite.image()
        val grid = composite.grid
        val visible = grid.visibleRect
        assertEquals(120, visible.y)
        assertEquals(60, visible.x)
        assertEquals(120, composite.rowHeader.visibleRect.y)
        assertEquals(visible.x, composite.columnHeader.visibleRect.x)
        assertTrue(visible.x > 0, "a horizontal scroll is needed to exercise the vertical boundary")

        val geo = grid.geometry
        val frozenWidth = geo.colX[1]
        val frozenHeight = geo.rowY[2]
        val color = grid.theme.freezeBoundary.rgb and 0xFFFFFF
        val gridOrigin = composite.origin(grid)
        val viewportOrigin = composite.origin(composite.scroll.viewport)
        val visibleX = gridOrigin.x + visible.x
        val visibleY = gridOrigin.y + visible.y
        val bottom = if (composite.scroll.horizontalScrollBar.isVisible) {
            composite.origin(composite.scroll.horizontalScrollBar).y
        } else {
            visibleY + visible.height
        }
        val right = if (composite.scroll.verticalScrollBar.isVisible) {
            composite.origin(composite.scroll.verticalScrollBar).x
        } else {
            visibleX + visible.width
        }

        for (yy in viewportOrigin.y until bottom) {
            assertEquals(color, rgb(image, visibleX + frozenWidth - 1, yy))
            assertEquals(color, rgb(image, visibleX + frozenWidth, yy))
        }
        for (xx in viewportOrigin.x until right) {
            assertEquals(color, rgb(image, xx, visibleY + frozenHeight - 1))
            assertEquals(color, rgb(image, xx, visibleY + frozenHeight))
        }

        val rowHeader = composite.rowHeader
        val rowPoint = SwingUtilities.convertPoint(
            rowHeader,
            5,
            rowHeader.visibleRect.y + frozenHeight - 1,
            composite.root,
        )
        assertEquals(color, rgb(image, rowPoint.x, rowPoint.y))
        assertEquals(color, rgb(image, rowPoint.x, rowPoint.y + 1))

        val columnHeader = composite.columnHeader
        val columnPoint = SwingUtilities.convertPoint(
            columnHeader,
            columnHeader.visibleRect.x + frozenWidth - 1,
            5,
            composite.root,
        )
        assertEquals(color, rgb(image, columnPoint.x, columnPoint.y))
        assertEquals(color, rgb(image, columnPoint.x + 1, columnPoint.y))
        assertEquals(visibleX + frozenWidth - 1, columnPoint.x, "the header line lines up with the grid line")
        assertEquals(visibleY + frozenHeight - 1, rowPoint.y, "the row header line lines up with the grid line")
    }

    @Test
    fun `the line stays above selection tint and the selection frame survives`() {
        val selection = CellRange(2, 0, 4, 2)
        val frozenGrid = grid(sheet) { it.selectArea(selection) }
        val unfrozenGrid = grid(sheet.withFreezePanes(0, 0)) { it.selectArea(selection) }
        val frozen = paint(frozenGrid)
        val unfrozen = paint(unfrozenGrid)
        val color = frozenGrid.theme.freezeBoundary.rgb and 0xFFFFFF
        val outline = frozenGrid.theme.activeCellOutline.rgb and 0xFFFFFF
        val x = boundaryX(frozenGrid)
        val py = frozenGrid.geometry.rowY[2] + frozenGrid.geometry.rowHeight(2) / 2

        assertEquals(color, rgb(frozen, x - 1, py), "the line covers the selection tint")
        assertEquals(color, rgb(frozen, x, py), "the line covers the selection tint")
        assertNotEquals(color, rgb(unfrozen, x, py), "the boundary pixel is selection tint without the freeze")
        assertNotEquals(outline, rgb(frozen, x - 2, py), "no old bold active cell outline next to the line")
        assertEquals(outline, rgb(frozen, 0, py), "the selection frame survives in the frozen column pane")
        assertEquals(outline, rgb(frozen, 1, py), "the selection frame inner band survives in the frozen column pane")
        // Inside the selected block, past the line, the tint is identical to the unfrozen frame.
        assertEquals(unfrozen.getRGB(x + 5, py), frozen.getRGB(x + 5, py))
    }

    @Test
    fun `the resize guide stays on top of the boundary line`() {
        val grid = XlsGridComponent()
        grid.editingEnabled = true
        grid.onLineResize = { _, _, _ -> }
        grid.setSheet(sheet, 1f)
        grid.size = Dimension(WIDTH, HEIGHT)
        val accent = grid.theme.accent.rgb and 0xFFFFFF
        val color = grid.theme.freezeBoundary.rgb and 0xFFFFFF
        val x = boundaryX(grid)
        val py = HEIGHT / 2
        assertTrue(grid.beginLineResize(Axis.COLUMNS, 0, x))
        grid.dragLineResize(x - 1)
        assertEquals(x - 1, grid.resizeGuide?.position)

        val image = paint(grid)
        assertEquals(accent, rgb(image, x - 1, py), "the guide paints over the boundary line")
        assertEquals(color, rgb(image, x, py), "the uncovered pixel of the boundary stays")
        grid.finishLineResize()
    }

    @Test
    fun `the diff shows the boundary of the source freeze`() {
        val (oldBytes, newBytes) = freezePairWithBothAxes()
        val diff = WorkbookDiffer.compare(
            WorkbookParser.open(oldBytes, Locale.US),
            WorkbookParser.open(newBytes, Locale.US),
        )
        val side = DiffSides.build(diff.sheets[0], leftSide = true)
        assertTrue(side.freezeRows > 0, "the diff side must inherit the source row freeze")
        assertTrue(side.freezeCols > 0, "the diff side must inherit the source column freeze")
        val grid = grid(side)
        val image = paint(grid)
        val color = grid.theme.freezeBoundary.rgb and 0xFFFFFF
        val x = grid.visibleRect.x + grid.geometry.colX[side.freezeCols]
        val y = grid.visibleRect.y + grid.geometry.rowY[side.freezeRows]

        for (px in 0 until WIDTH) {
            assertEquals(color, rgb(image, px, y - 1))
            assertEquals(color, rgb(image, px, y))
        }
        for (py in 0 until HEIGHT) {
            assertEquals(color, rgb(image, x - 1, py))
            assertEquals(color, rgb(image, x, py))
        }
    }

    @Test
    fun `the excel colors theme pins the boundary token to mid grey`() {
        assertEquals(Color(0x80, 0x80, 0x80), XlsTheme.current(true).freezeBoundary)
    }

    @Test
    fun `renders freeze boundary through grid and headers`() {
        val composite = composite(sheet, scrollY = 120) { it.selectArea(CellRange(2, 0, 4, 2)) }
        val image = composite.image()
        writeImage("freeze-boundary", image)
        assertTrue(distinctColors(image) > 12, "unexpectedly flat rendering")
    }

    // ------------------------------------------------------------------ helpers

    private fun blankSheet(freezeRows: Int, freezeCols: Int): SheetModel {
        val workbook = HSSFWorkbook()
        try {
            val raw = workbook.createSheet("Blank")
            if (freezeRows > 0 || freezeCols > 0) raw.createFreezePane(freezeCols, freezeRows)
            val buffer = ByteArrayOutputStream()
            workbook.write(buffer)
            return WorkbookParser.open(buffer.toByteArray(), Locale.US).sheets.first()
        } finally {
            workbook.close()
        }
    }

    /** Two revisions of a small sheet frozen on both axes, so the diff side carries both lines. */
    private fun freezePairWithBothAxes(): Pair<ByteArray, ByteArray> =
        freezeWorkbook(changed = false) to freezeWorkbook(changed = true)

    private fun freezeWorkbook(changed: Boolean): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val data = workbook.createSheet("Данные")
            for (rowIndex in 0 until 8) {
                val row = data.createRow(rowIndex)
                for (col in 0 until 4) {
                    val value = if (changed && rowIndex == 3 && col == 1) 999.0 else (rowIndex * 10 + col).toDouble()
                    row.createCell(col).setCellValue(value)
                }
            }
            data.createFreezePane(1, 1)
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
        height: Int = HEIGHT,
        configure: (XlsGridComponent) -> Unit = {},
    ): XlsGridComponent {
        val grid = XlsGridComponent()
        grid.setTheme(XlsTheme.current(false))
        grid.setSheet(sheet, zoom)
        configure(grid)
        grid.size = Dimension(WIDTH, height)
        return grid
    }

    private fun boundaryX(grid: XlsGridComponent): Int {
        val sheet = grid.sheet ?: error("no sheet")
        return grid.visibleRect.x + grid.geometry.colX[sheet.freezeCols]
    }

    private fun boundaryY(grid: XlsGridComponent): Int {
        val sheet = grid.sheet ?: error("no sheet")
        return grid.visibleRect.y + grid.geometry.rowY[sheet.freezeRows]
    }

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

    private fun paintComponent(component: javax.swing.JComponent, width: Int, height: Int): BufferedImage {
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

    private fun diffCount(a: BufferedImage, b: BufferedImage): Int {
        assertEquals(a.width, b.width)
        assertEquals(a.height, b.height)
        var count = 0
        for (y in 0 until a.height) {
            for (x in 0 until a.width) {
                if (a.getRGB(x, y) != b.getRGB(x, y)) count++
            }
        }
        return count
    }

    private fun composite(
        sheet: SheetModel,
        scrollY: Int,
        scrollX: Int = 0,
        configure: (XlsGridComponent) -> Unit = {},
    ): Composite {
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
        scroll.viewport.viewPosition = Point(scrollX, scrollY)
        layoutTree(root)
        return Composite(root, grid, rowHeader, columnHeader, corner, scroll)
    }

    private class Composite(
        val root: JPanel,
        val grid: XlsGridComponent,
        val rowHeader: XlsRowHeader,
        val columnHeader: XlsColumnHeader,
        val corner: XlsCorner,
        val scroll: JBScrollPane,
    ) {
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

        fun origin(component: Component): Point = SwingUtilities.convertPoint(component, 0, 0, root)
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
