package org.cprime.xlsviewer.merge

import com.intellij.ui.components.JBScrollPane
import org.apache.poi.hssf.usermodel.HSSFWorkbook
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
