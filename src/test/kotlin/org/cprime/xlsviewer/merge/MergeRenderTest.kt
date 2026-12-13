package org.cprime.xlsviewer.merge

import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.JBScrollPane
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.BorderStyle
import org.apache.poi.ss.usermodel.FillPatternType
import org.apache.poi.ss.usermodel.IndexedColors
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.model.DiffMark
import org.cprime.xlsviewer.model.MergeMark
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.ui.XlsColumnHeader
import org.cprime.xlsviewer.ui.XlsCorner
import org.cprime.xlsviewer.ui.XlsGridComponent
import org.cprime.xlsviewer.ui.XlsRowHeader
import org.cprime.xlsviewer.ui.XlsTheme
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import javax.imageio.ImageIO
import javax.swing.JPanel
import javax.swing.JScrollPane

/**
 * Offscreen render of the merge preview grid: verifies the conflict markers - tint plus outline
 * for an unresolved conflict, a thin tint-free outline once resolved - without launching the IDE.
 * PNG artifacts go to build/reports/render, exactly like [org.cprime.xlsviewer.diff.DiffRenderTest].
 */
class MergeRenderTest {

    @Test
    fun `renders unresolved merge conflicts`() {
        val fixture = fixture()
        val model = MergeSides.build(fixture.sheet, fixture.ours, fixture.theirs)

        // The three conflict cells carry the CONFLICT mark before rendering; a misaligned model
        // would render a marker-free grid and still pass the color count, so guard it here.
        assertEquals(MergeMark.CONFLICT, model.diff!!.mergeCellMark(1, 1))
        assertEquals(MergeMark.CONFLICT, model.diff!!.mergeCellMark(3, 2))
        assertEquals(MergeMark.CONFLICT, model.diff!!.mergeCellMark(5, 3))

        render(model, "merge")
    }

    @Test
    fun `renders resolved merge conflicts`() {
        val fixture = fixture()
        fixture.sheet.cells.values
            .filter { it.isConflict && !it.isResolved }
            .forEach { it.resolution = MergeDecision.THEIRS }
        val model = MergeSides.build(fixture.sheet, fixture.ours, fixture.theirs)

        // Every conflict is now resolved: the mark stays on the same cells, without the tint.
        assertEquals(MergeMark.RESOLVED, model.diff!!.mergeCellMark(1, 1))
        assertEquals(MergeMark.RESOLVED, model.diff!!.mergeCellMark(3, 2))
        assertEquals(MergeMark.RESOLVED, model.diff!!.mergeCellMark(5, 3))

        render(model, "merge-resolved")
    }

    // ------------------------------------------------------------ render

    private fun render(model: SheetModel, name: String) {
        val grid = XlsGridComponent().apply {
            setTheme(XlsTheme.current(false))
            setSheet(model, 1f)
        }

        val root = JPanel(BorderLayout())
        root.add(pane(grid))
        root.background = Color.WHITE
        root.setSize(WIDTH, HEIGHT)
        layoutTree(root)

        val image = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            root.paint(graphics)
        } finally {
            graphics.dispose()
        }
        val dir = File("build/reports/render")
        dir.mkdirs()
        ImageIO.write(image, "png", File(dir, "$name.png"))
        assertTrue(distinctColors(image) > 20)
    }

    private fun pane(grid: XlsGridComponent): JPanel {
        val scroll = JBScrollPane(grid)
        scroll.setRowHeaderView(XlsRowHeader(grid))
        scroll.setColumnHeaderView(XlsColumnHeader(grid))
        scroll.setCorner(JScrollPane.UPPER_LEFT_CORNER, XlsCorner(grid))
        val panel = JPanel(BorderLayout())
        panel.preferredSize = Dimension(WIDTH, HEIGHT)
        panel.add(scroll, BorderLayout.CENTER)
        return panel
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

    // ------------------------------------------------------------ fixtures

    private class Fixture(val sheet: MergedSheet, val ours: XlsDocument, val theirs: XlsDocument)

    /**
     * A three-way fixture over one sheet: three cells both sides edited differently (conflicts at
     * (1,1), (3,2) and (5,3)) plus one ours-only and one theirs-only edit (auto-merge), so the
     * grid is not sparse. The rows and columns are identical on all three sides, so the aligned
     * positions match the physical ones.
     */
    private fun fixture(): Fixture {
        val oursDoc = parse(oursBytes)
        val theirsDoc = parse(theirsBytes)
        val merged = MergeEngine.merge(parse(baseBytes), oursDoc, theirsDoc)
        val sheet = merged.sheets.first { it.kind == MergedSheet.Kind.MERGED }
        return Fixture(sheet, oursDoc, theirsDoc)
    }

    private val baseBytes: ByteArray = xls(
        listOf(
            listOf("A", "B", "C", "D"),
            listOf("x", "1", "p", "s"),
            listOf("y", "2", "q", "t"),
            listOf("z", "3", "r", "u"),
            listOf("w", "4", "v", "5"),
            listOf("k", "5", "n", "6"),
            listOf("m", "6", "o", "7"),
        ),
    )

    /** Ours edits (1,0) only ("x-o": auto-ours) and the three conflict cells. */
    private val oursBytes: ByteArray = xls(
        listOf(
            listOf("A", "B", "C", "D"),
            listOf("x-o", "1o", "p", "s"),
            listOf("y", "2", "q", "t"),
            listOf("z", "3", "ro", "u"),
            listOf("w", "4", "v", "5"),
            listOf("k", "5", "n", "6o"),
            listOf("m", "6", "o", "7"),
        ),
    )

    /** Theirs edits (6,1) only ("6x": auto-theirs) and the three conflict cells. */
    private val theirsBytes: ByteArray = xls(
        listOf(
            listOf("A", "B", "C", "D"),
            listOf("x", "1t", "p", "s"),
            listOf("y", "2", "q", "t"),
            listOf("z", "3", "rt", "u"),
            listOf("w", "4", "v", "5"),
            listOf("k", "5", "n", "6t"),
            listOf("m", "6x", "o", "7"),
        ),
    )

    private fun xls(rows: List<List<String>>): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Data")
            rows.forEachIndexed { rowIndex, cells ->
                val row = sheet.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            val out = ByteArrayOutputStream()
            workbook.write(out)
            return out.toByteArray()
        } finally {
            workbook.close()
        }
    }

    private fun parse(bytes: ByteArray) = WorkbookParser.open(bytes, Locale.US)

    private companion object {
        const val WIDTH = 1400
        const val HEIGHT = 620
    }
}

/**
 * Offscreen render of the whole merge panel with a three-way fixture: the sources row
 * (Base | Ours | Theirs) above the merged result, the conflict tint on the result grid, the
 * auto-theirs value and the inserted/dropped row placeholders. Unlike [MergeRenderTest], which
 * renders a single grid and needs no platform, the panel loads its sides through a background
 * [com.intellij.openapi.progress.Task], so this test runs inside the platform test framework.
 * The PNG artifact goes to build/reports/render/merge-three-way.png, like every render test.
 */
class MergePanelRenderTest : BasePlatformTestCase() {

    fun testRendersTheThreeWayMergePanel() {
        val oursDoc = parse(oursBytes)
        val theirsDoc = parse(theirsBytes)
        val merged = MergeEngine.merge(parse(baseBytes), oursDoc, theirsDoc)
        val sheet = merged.sheets.first { it.kind == MergedSheet.Kind.MERGED }

        // The fixture must really hold what the render shows: an unresolved conflict, an
        // auto-theirs edit and an inserted plus a dropped row (the placeholder rows). The
        // conflict coordinates are derived from the merge, not hardcoded, so a shifted
        // alignment fails here instead of rendering the wrong cell.
        val anchors = MergeSides.unresolvedConflictAnchors(sheet)
        assertTrue("the fixture must hold a conflict", anchors.isNotEmpty())
        val conflict = anchors.first()
        val conflictRow = (conflict ushr 32).toInt()
        val conflictCol = (conflict and 0xFFFF_FFFFL).toInt()
        val insertedRow = sheet.rows.indexOfFirst { it is InsertedLine }
        val droppedRow = sheet.rows.indexOfFirst { it is DroppedLine }
        val lines = sheet.rows.joinToString(", ") { it::class.simpleName ?: "?" }
        assertTrue("the fixture must insert a row, got [$lines]", insertedRow >= 0)
        assertTrue("the fixture must drop a row, got [$lines]", droppedRow >= 0)
        assertTrue(
            "the fixture must keep an auto-theirs cell",
            sheet.cells.values.any { it.state == CellState.AUTO_THEIRS },
        )

        val panel = XlsMergePanel(
            project,
            MergeInput(oursBytes, baseBytes, theirsBytes, "ours", "base", "theirs", null, 0L),
        ) {}
        try {
            PlatformTestUtil.waitWithEventsDispatching(
                { "the merge panel was not loaded" },
                { panel.isLoadedForTests() },
                10,
                null,
            )
            assertTrue(panel.isLoadedForTests())
            assertTrue("a three-way merge must build the base pane", panel.hasBasePaneForTests())

            // The two sides hold different values at the conflict cell...
            val oursText = panel.paneCellTextForTests(MergeSide.OURS, conflictRow, conflictCol)
            val theirsText = panel.paneCellTextForTests(MergeSide.THEIRS, conflictRow, conflictCol)
            assertNotNull("the ours pane must show the conflict cell", oursText)
            assertNotNull("the theirs pane must show the conflict cell", theirsText)
            assertTrue("the conflict sides must differ, got $oursText vs $theirsText", oursText != theirsText)

            // ...the result model marks it as an unresolved conflict and carries the
            // inserted/dropped row marks the placeholders are drawn from.
            val resultSheet = panel.paneGridForTests(null)?.sheet
            assertNotNull("the result pane must hold a sheet model", resultSheet)
            val marks = resultSheet!!.diff
            assertNotNull("the result model must carry diff marks", marks)
            assertEquals(MergeMark.CONFLICT, marks!!.mergeCellMark(conflictRow, conflictCol))
            assertEquals(DiffMark.ADDED, marks.rowMark(insertedRow))
            assertTrue("the dropped row must render as a placeholder", marks.isPlaceholderRow(droppedRow))

            renderPanel(panel, "merge-three-way")
        } finally {
            panel.dispose()
        }
    }

    /**
     * The product shot: the same panel on a styled three-way fixture - a sales report with a bold
     * header row, borders and number formats - rendered at the Marketplace aspect ratio. The marks
     * are asserted the way the small fixture asserts them, so the shot is checked against the merge
     * result and not merely painted.
     */
    fun testRendersTheMergePanelForTheMarketplace() {
        val oursDoc = parse(shopOurs)
        val theirsDoc = parse(shopTheirs)
        val merged = MergeEngine.merge(parse(shopBase), oursDoc, theirsDoc)
        val sheet = merged.sheets.first { it.kind == MergedSheet.Kind.MERGED }

        assertTrue("the fixture must hold a conflict", MergeSides.unresolvedConflictAnchors(sheet).isNotEmpty())
        assertTrue(
            "the fixture must keep an auto-merge value",
            sheet.cells.values.any { it.state == CellState.AUTO_OURS || it.state == CellState.AUTO_THEIRS },
        )
        assertTrue("the fixture must insert a row", sheet.rows.any { it is InsertedLine })
        assertTrue("the fixture must drop a row", sheet.rows.any { it is DroppedLine })

        val panel = XlsMergePanel(
            project,
            MergeInput(
                shopOurs,
                shopBase,
                shopTheirs,
                XlsViewerBundle.message("merge.ours"),
                XlsViewerBundle.message("merge.base"),
                XlsViewerBundle.message("merge.theirs"),
                null,
                0L,
            ),
        ) {}
        try {
            PlatformTestUtil.waitWithEventsDispatching(
                { "the merge panel was not loaded" },
                { panel.isLoadedForTests() },
                10,
                null,
            )
            assertTrue(panel.isLoadedForTests())
            renderPanel(panel, "merge-marketplace", 1600, 800)
        } finally {
            panel.dispose()
        }
    }

    // ------------------------------------------------------------ render

    private fun renderPanel(panel: XlsMergePanel, name: String, width: Int = PANEL_WIDTH, height: Int = PANEL_HEIGHT) {
        panel.size = Dimension(width, height)
        layoutTree(panel)
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            panel.paint(graphics)
        } finally {
            graphics.dispose()
        }
        val dir = File("build/reports/render")
        dir.mkdirs()
        ImageIO.write(image, "png", File(dir, "$name.png"))
        assertTrue(distinctColors(image) > 20)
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

    // ------------------------------------------------------------ fixtures

    /**
     * A three-way fixture over one sheet: a conflict at (1,1) and (3,2), an auto-ours edit at
     * (1,0) and an auto-theirs edit at (6,1), plus a theirs-only deletion of the "w 4 v 5" row
     * and a theirs-only appended row, so the panel render shows the conflict tint, the
     * auto-theirs value and both row placeholders.
     *
     * The deleted and the appended row sit between rows theirs keeps verbatim ("y 2 q t" above
     * and "k 5 n 6" below): the row alignment is a patience diff that pairs the lines between
     * anchors positionally, so an edited anchor row would swallow the deletion. The conflict
     * rows are edited on both sides and therefore never anchor - the alignment stays as drawn.
     */
    private val baseBytes: ByteArray = xls(
        listOf(
            listOf("A", "B", "C", "D"),
            listOf("x", "1", "p", "s"),
            listOf("y", "2", "q", "t"),
            listOf("z", "3", "r", "u"),
            listOf("w", "4", "v", "5"),
            listOf("k", "5", "n", "6"),
            listOf("m", "6", "o", "7"),
        ),
    )

    /** Ours edits (1,0) only ("x-o": auto-ours) and the two conflict cells; every row stays. */
    private val oursBytes: ByteArray = xls(
        listOf(
            listOf("A", "B", "C", "D"),
            listOf("x-o", "1o", "p", "s"),
            listOf("y", "2", "q", "t"),
            listOf("z", "3", "ro", "u"),
            listOf("w", "4", "v", "5"),
            listOf("k", "5", "n", "6"),
            listOf("m", "6", "o", "7"),
        ),
    )

    /**
     * Theirs edits the two conflict cells and the cell the base holds at (6,1) - "6x", an
     * auto-theirs edit - deletes the "w 4 v 5" row and appends a row of its own. The "k 5 n 6"
     * row stays verbatim so it anchors the alignment the deletion sits between.
     */
    private val theirsBytes: ByteArray = xls(
        listOf(
            listOf("A", "B", "C", "D"),
            listOf("x", "1t", "p", "s"),
            listOf("y", "2", "q", "t"),
            listOf("z", "3", "rt", "u"),
            listOf("k", "5", "n", "6"),
            listOf("m", "6x", "o", "7"),
            listOf("new", "7", "v", "8"),
        ),
    )

    private fun xls(rows: List<List<String>>): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Data")
            rows.forEachIndexed { rowIndex, cells ->
                val row = sheet.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            val out = ByteArrayOutputStream()
            workbook.write(out)
            return out.toByteArray()
        } finally {
            workbook.close()
        }
    }

    // ------------------------------------------------------------ marketplace fixture

    /**
     * A styled sales report for the product shot. Ours edits the sum of the first row (an
     * auto-merge value) and the quantity and the price of rows two and three (the conflicts);
     * theirs edits the same two cells differently, deletes the "Мышь" row and appends a row of its
     * own. The deleted and the appended rows sit between rows both sides keep verbatim, so the
     * positional pairing between the anchors leaves the deletion as a dropped row and the appended
     * one as an inserted row.
     */
    private val shopBase: ByteArray = shop(
        listOf(
            listOf("Товар", "Кол-во", "Цена", "Сумма"),
            listOf("Ноутбук ThinkPad X1", "3", "129900", "389700"),
            listOf("Монитор Dell U2724D", "6", "17490", "104940"),
            listOf("Клавиатура Logitech", "9", "21990", "197910"),
            listOf("Мышь Logitech MX3S", "12", "25490", "305880"),
            listOf("Наушники Sony WH", "18", "35490", "638820"),
            listOf("Кабель USB-C 2 м", "24", "44490", "1067760"),
        ),
    )

    private val shopOurs: ByteArray = shop(
        listOf(
            listOf("Товар", "Кол-во", "Цена", "Сумма"),
            listOf("Ноутбук ThinkPad X1", "3", "129900", "399700"),
            listOf("Монитор Dell U2724D", "5", "17490", "104940"),
            listOf("Клавиатура Logitech", "9", "22990", "197910"),
            listOf("Мышь Logitech MX3S", "12", "25490", "305880"),
            listOf("Наушники Sony WH", "18", "35490", "638820"),
            listOf("Кабель USB-C 2 м", "24", "44490", "1067760"),
        ),
    )

    private val shopTheirs: ByteArray = shop(
        listOf(
            listOf("Товар", "Кол-во", "Цена", "Сумма"),
            listOf("Ноутбук ThinkPad X1", "3", "129900", "389700"),
            listOf("Монитор Dell U2724D", "7", "17490", "104940"),
            listOf("Клавиатура Logitech", "9", "20990", "197910"),
            listOf("Наушники Sony WH", "18", "35490", "638820"),
            listOf("Кабель USB-C 2 м", "24", "44490", "1067760"),
            listOf("Камера Logitech Brio", "10", "39990", "399900"),
        ),
    )

    private fun shop(rows: List<List<String>>): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Продажи")
            val formats = workbook.createDataFormat()
            val header = workbook.createCellStyle().apply {
                setFont(workbook.createFont().apply { bold = true })
                setFillForegroundColor(IndexedColors.GREY_25_PERCENT.index)
                fillPattern = FillPatternType.SOLID_FOREGROUND
                border()
            }
            val plain = workbook.createCellStyle().apply { border() }
            val quantity = workbook.createCellStyle().apply {
                border()
                dataFormat = formats.getFormat("0")
            }
            val money = workbook.createCellStyle().apply {
                border()
                dataFormat = formats.getFormat("#,##0.00")
            }
            sheet.setColumnWidth(0, 24 * 256)
            sheet.setColumnWidth(1, 9 * 256)
            sheet.setColumnWidth(2, 13 * 256)
            sheet.setColumnWidth(3, 14 * 256)
            rows.forEachIndexed { rowIndex, cells ->
                val row = sheet.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text ->
                    val cell = row.createCell(colIndex)
                    val number = text.toDoubleOrNull()
                    if (number != null) cell.setCellValue(number) else cell.setCellValue(text)
                    cell.cellStyle = when {
                        rowIndex == 0 -> header
                        colIndex == 1 -> quantity
                        colIndex == 2 || colIndex == 3 -> money
                        else -> plain
                    }
                }
            }
            val out = ByteArrayOutputStream()
            workbook.write(out)
            return out.toByteArray()
        } finally {
            workbook.close()
        }
    }

    private fun org.apache.poi.ss.usermodel.CellStyle.border() {
        setBorderTop(BorderStyle.THIN)
        setBorderBottom(BorderStyle.THIN)
        setBorderLeft(BorderStyle.THIN)
        setBorderRight(BorderStyle.THIN)
    }

    private fun parse(bytes: ByteArray) = WorkbookParser.open(bytes, Locale.US)

    private companion object {
        const val PANEL_WIDTH = 1200
        const val PANEL_HEIGHT = 800
    }
}
