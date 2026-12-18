package org.cprime.xlsviewer.ui

import com.intellij.ui.components.JBScrollPane
import org.cprime.xlsviewer.edit.ClipboardBlock
import org.cprime.xlsviewer.edit.ClipboardCell
import org.cprime.xlsviewer.edit.EditSession
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createFormattingSample
import org.cprime.xlsviewer.tools.createFormattingSampleXlsx
import org.cprime.xlsviewer.tools.createLargeSample
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.image.BufferedImage
import java.io.File
import java.util.Locale
import javax.imageio.ImageIO
import javax.swing.JPanel
import javax.swing.JScrollPane

/**
 * Renders the grid offscreen. This is both a regression test for painting code and a way
 * to produce PNG artifacts for visual inspection (build/reports/render).
 */
class GridRenderTest {

    @Test
    fun `renders formatting sample`() {
        val document = WorkbookParser.open(createFormattingSample(), Locale.US)
        val image = render(document.sheets.first(), scrollY = 0)
        writeImage("formatting", image)
        assertTrue(distinctColors(image) > 12, "unexpectedly flat rendering")
    }

    @Test
    fun `renders xlsx formatting sample`() {
        val document = WorkbookParser.open(createFormattingSampleXlsx(), Locale.US)
        val image = render(document.sheets.first(), scrollY = 0)
        writeImage("formatting-xlsx", image)
        assertTrue(distinctColors(image) > 12, "unexpectedly flat rendering")
    }

    @Test
    fun `renders scrolled sheet with frozen panes`() {
        val document = WorkbookParser.open(createFormattingSample(), Locale.US)
        val image = render(document.sheets.first(), scrollY = 120)
        writeImage("formatting-scrolled", image)
        assertTrue(distinctColors(image) > 12, "unexpectedly flat rendering")
    }

    @Test
    fun `renders large sheet without loading it all`() {
        val document = WorkbookParser.open(createLargeSample(), Locale.US)
        val sheet = document.sheets.first()
        val started = System.nanoTime()
        val image = render(sheet, scrollY = 200_000)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        writeImage("large", image)
        assertTrue(elapsedMs < 4_000, "rendering a single viewport took ${elapsedMs}ms")
    }

    @Test
    fun `renders the sheet tab strip with an add tab and a rename`() {
        val tabs = XlsSheetTabs()
        tabs.sheets = listOf(
            org.cprime.xlsviewer.model.SheetTab(0, "Data", hidden = false),
            org.cprime.xlsviewer.model.SheetTab(
                1,
                org.cprime.xlsviewer.XlsViewerBundle.message("diff.sheet.rename", "Notes", "Заметки"),
                hidden = false,
                mark = org.cprime.xlsviewer.model.DiffMark.CHANGED,
            ),
            org.cprime.xlsviewer.model.SheetTab(2, "Archive", hidden = false, tabColor = 0xFF7F7F7F.toInt()),
        )
        tabs.selectedIndex = 0
        tabs.theme = XlsTheme.current(false)
        tabs.onAddSheet = {}
        val height = tabs.preferredSize.height
        tabs.size = Dimension(WIDTH, height)

        val image = BufferedImage(WIDTH, height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            graphics.color = Color.WHITE
            graphics.fillRect(0, 0, WIDTH, height)
            tabs.paint(graphics)
        } finally {
            graphics.dispose()
        }
        writeImage("sheet-tabs", image)
        assertTrue(distinctColors(image) > 5, "unexpectedly flat tab strip")
        assertNotNull(tabs.addTabBoundsForTests(), "the + tab must be laid out")
    }

    @Test
    fun `renders the spare trailing row and column of an editable sheet`() {
        val document = WorkbookParser.open(createFormattingSample(), Locale.US)
        val raw = document.sheets.first()
        val sheet = raw.padded(document.maxRows, document.maxCols)
        assertTrue(sheet.hasTrailingBlankRow)
        assertTrue(sheet.hasTrailingBlankCol)
        val image = render(sheet, scrollY = 0, spareTail = true, scrollToEnd = true, width = 1450)
        writeImage("spare-tail", image)
        assertTrue(distinctColors(image) > 12, "unexpectedly flat rendering")
    }

    @Test
    fun `renders a multi row header selection`() {
        val document = WorkbookParser.open(createFormattingSample(), Locale.US)
        val image = render(document.sheets.first(), scrollY = 0) { grid ->
            grid.headerPressed(HeaderSelection.Axis.ROWS, 2, shift = false, toggle = false)
            grid.headerDragged(HeaderSelection.Axis.ROWS, 4)
            grid.headerReleased()
        }
        writeImage("multi-row-selection", image)
        assertTrue(distinctColors(image) > 12, "unexpectedly flat rendering")
    }

    @Test
    fun `renders a multi column header selection`() {
        val document = WorkbookParser.open(createFormattingSample(), Locale.US)
        val image = render(document.sheets.first(), scrollY = 0) { grid ->
            grid.headerPressed(HeaderSelection.Axis.COLUMNS, 1, shift = false, toggle = false)
            grid.headerDragged(HeaderSelection.Axis.COLUMNS, 3)
            grid.headerReleased()
        }
        writeImage("multi-column-selection", image)
        assertTrue(distinctColors(image) > 12, "unexpectedly flat rendering")
    }

    @Test
    fun `renders a whole sheet selection from the corner`() {
        val document = WorkbookParser.open(createFormattingSample(), Locale.US)
        val image = render(document.sheets.first(), scrollY = 0) { grid ->
            grid.selectAllCells()
        }
        writeImage("select-all", image)
        assertTrue(distinctColors(image) > 12, "unexpectedly flat rendering")
    }

    @Test
    fun `renders a block pasted from another workbook`() {
        val bytes = createFormattingSample()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val source = session.document.sheets.first()
        val header = source.styles[source.cell(1, 0)!!.styleId].copy(index = 0)
        val title = source.styles[source.cell(0, 0)!!.styleId].copy(index = 0)
        val block = ClipboardBlock(
            "another-workbook",
            listOf(
                listOf(
                    ClipboardCell("Позаимствовано", CellKind.TEXT, styleIndex = 0),
                    ClipboardCell("42", CellKind.NUMBER, numeric = 42.0, styleIndex = 0),
                ),
                listOf(
                    ClipboardCell("формат", CellKind.TEXT, styleIndex = 1),
                    ClipboardCell("1 234,50", CellKind.NUMBER, numeric = 1234.5, styleIndex = 1),
                ),
            ),
            styles = listOf(header, title),
        )
        session.applyPaste(0, 12, 3, block, sameWorkbook = false)

        val image = render(session.document.sheets.first(), scrollY = 120)
        writeImage("paste-cross-workbook", image)

        assertTrue(distinctColors(image) > 12, "unexpectedly flat rendering")
    }

    private fun render(
        sheet: org.cprime.xlsviewer.model.SheetModel,
        scrollY: Int,
        spareTail: Boolean = false,
        scrollToEnd: Boolean = false,
        width: Int = WIDTH,
        configure: (XlsGridComponent) -> Unit = {},
    ): BufferedImage {
        val grid = XlsGridComponent()
        grid.setTheme(XlsTheme.current(false))
        grid.spareTail = spareTail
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
        tabs.sheets = listOf(org.cprime.xlsviewer.model.SheetTab(sheet.index, sheet.name, sheet.hidden))
        tabs.selectedIndex = 0
        tabs.theme = grid.theme
        tabs.onAddSheet = {}

        val root = JPanel(BorderLayout())
        root.add(scroll, BorderLayout.CENTER)
        root.add(tabs, BorderLayout.SOUTH)
        root.background = Color.WHITE
        root.setSize(width, HEIGHT)
        layoutTree(root)
        if (scrollToEnd) {
            val preferred = grid.preferredSize
            scroll.viewport.viewPosition = java.awt.Point(
                (preferred.width - scroll.viewport.width).coerceAtLeast(0),
                (preferred.height - scroll.viewport.height).coerceAtLeast(0),
            )
        } else {
            scroll.viewport.viewPosition = java.awt.Point(0, scrollY)
        }
        layoutTree(root)

        val image = BufferedImage(width, HEIGHT, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            root.paint(graphics)
        } finally {
            graphics.dispose()
        }
        return image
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
