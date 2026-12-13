package org.cprime.xlsviewer.merge

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.util.CellRangeAddress
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellModel
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.DiffMark
import org.cprime.xlsviewer.model.MergeMark
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.WorkbookParser
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Pure-logic tests of the merge preview model: [MergeEngine] decides, [MergeSides] turns a
 * [MergedSheet] into an aligned [SheetModel] for the grid. Fixtures are built on the fly with
 * HSSF and parsed with [WorkbookParser], exactly like [MergeEngineTest]; no IDE platform is
 * involved.
 */
class MergeSidesTest {

    private val header = listOf("A", "B", "C")
    private val rowX = listOf("x", "1", "p")
    private val rowY = listOf("y", "2", "q")
    private val rowZ = listOf("z", "3", "r")
    private val gridRows = listOf(header, rowX, rowY, rowZ)
    private val notesRows = listOf(listOf("N"), listOf("n1"))
    private val extraRow: List<String> = listOf("w", "4", "s")

    // ------------------------------------------------------------ geometry

    @Test
    fun `the model geometry follows the aligned lines`() {
        val fixture = mergeFixture(baseWorkbook(), baseWorkbook(), baseWorkbook())

        val sheet = fixture.merged.sheet("Data")
        val model = buildData(fixture)

        assertEquals(sheet.rows.size, model.rowCount)
        assertEquals(sheet.cols.size, model.colCount)
        assertEquals(model.rowCount, model.usedRows)
        assertEquals(model.colCount, model.usedCols)
        assertEquals(model.rowCount, model.rows.size)
        assertEquals(model.rowHeights.size, model.rowCount)
        assertEquals(model.colWidths.size, model.colCount)
        assertEquals(model.hiddenRows.size, model.rowCount)
        assertEquals(model.hiddenCols.size, model.colCount)
        // An unchanged merge shows every line: no placeholder, no mark.
        assertFalse(model.diff!!.isPlaceholderRow(0))
        assertNull(model.diff!!.rowMark(0))
    }

    // ------------------------------------------------------------ dropped and inserted lines

    @Test
    fun `a dropped row becomes a placeholder with a hidden header label`() {
        // Theirs deletes the "y" row; ours kept it unedited, so the merge drops it.
        val theirs = xls("Data" to listOf(header, rowX, rowZ), "Notes" to notesRows)
        val fixture = mergeFixture(baseWorkbook(), baseWorkbook(), theirs)
        val sheet = fixture.merged.sheet("Data")
        assertTrue(sheet.rows[2] is DroppedLine)

        val model = buildData(fixture)
        val marks = model.diff!!
        assertTrue(marks.isPlaceholderRow(2))
        assertFalse(marks.isPlaceholderRow(0))
        assertFalse(marks.isPlaceholderRow(1))
        // The header number of a dropped row is hidden.
        assertEquals(0, marks.displayRow(2))
        assertEquals(1, marks.displayRow(0))
        assertEquals(2, marks.displayRow(1))
        assertEquals(4, marks.displayRow(3))
        // The dropped line carries no cells.
        assertNull(model.cell(2, 0))
        assertNull(model.cell(2, 2))
        // Kept lines still show their ours values.
        assertEquals("x", model.cell(1, 0)!!.text)
        assertEquals("z", model.cell(3, 0)!!.text)
    }

    @Test
    fun `a dropped column becomes a placeholder with a hidden header label`() {
        // Theirs deletes column B; the header row identifies the remaining columns.
        val theirs = xls(
            "Data" to listOf(
                listOf("A", "C"),
                listOf("x", "p"),
                listOf("y", "q"),
                listOf("z", "r"),
            ),
            "Notes" to notesRows,
        )
        val fixture = mergeFixture(baseWorkbook(), baseWorkbook(), theirs)
        val sheet = fixture.merged.sheet("Data")
        assertTrue(sheet.cols[1] is DroppedLine)

        val model = buildData(fixture)
        val marks = model.diff!!
        assertTrue(marks.isPlaceholderCol(1))
        assertFalse(marks.isPlaceholderCol(0))
        assertFalse(marks.isPlaceholderCol(2))
        // The header letter of a dropped column is hidden.
        assertEquals(-1, marks.displayCol(1))
        assertEquals(0, marks.displayCol(0))
        assertEquals(2, marks.displayCol(2))
        assertNull(model.cell(0, 1))
        assertNull(model.cell(3, 1))
        assertEquals("A", model.cell(0, 0)!!.text)
        assertEquals("C", model.cell(0, 2)!!.text)
    }

    @Test
    fun `an inserted line is marked ADDED and shows the theirs value`() {
        // Theirs appends a row; the merge inserts it into the result.
        val theirs = xls("Data" to listOf(header, rowX, rowY, rowZ, extraRow), "Notes" to notesRows)
        val fixture = mergeFixture(baseWorkbook(), baseWorkbook(), theirs)
        val sheet = fixture.merged.sheet("Data")
        assertTrue(sheet.rows[4] is InsertedLine)

        val model = buildData(fixture)
        val marks = model.diff!!
        assertEquals(DiffMark.ADDED, marks.rowMark(4))
        assertNull(marks.rowMark(0))
        assertFalse(marks.isPlaceholderRow(4))
        // The header shows the theirs line number (physical row 4 -> display number 5).
        assertEquals(5, marks.displayRow(4))
        // The inserted row's values come from theirs.
        assertEquals("w", model.cell(4, 0)!!.text)
        assertEquals("4", model.cell(4, 1)!!.text)
    }

    @Test
    fun `an inserted column is marked ADDED and shows the theirs value`() {
        // Theirs appends a column; the header cell identifies it.
        val theirs = xls(
            "Data" to listOf(header + "D", rowX + "4", rowY + "5", rowZ + "6"),
            "Notes" to notesRows,
        )
        val fixture = mergeFixture(baseWorkbook(), baseWorkbook(), theirs)
        val sheet = fixture.merged.sheet("Data")
        assertTrue(sheet.cols[3] is InsertedLine)

        val model = buildData(fixture)
        val marks = model.diff!!
        assertEquals(DiffMark.ADDED, marks.colMark(3))
        assertNull(marks.colMark(0))
        assertFalse(marks.isPlaceholderCol(3))
        assertEquals(3, marks.displayCol(3))
        assertEquals("D", model.cell(0, 3)!!.text)
        assertEquals("4", model.cell(1, 3)!!.text)
    }

    // ------------------------------------------------------------ cell decisions

    @Test
    fun `cell text follows the merge decision`() {
        val base = baseWorkbook()
        val oursEdited = xls("Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ), "Notes" to notesRows)
        val theirsEdited = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)

        // SAME: an unchanged cell shows the ours value and carries no decision.
        val same = mergeFixture(base, base, base)
        val sameModel = buildData(same)
        assertNull(same.merged.sheet("Data").cell(0, 0))
        assertEquals("A", sameModel.cell(0, 0)!!.text)

        // AUTO_OURS: the ours edit wins.
        val autoOurs = mergeFixture(base, oursEdited, base)
        assertEquals(CellState.AUTO_OURS, autoOurs.merged.sheet("Data").cell(1, 1)!!.state)
        assertEquals("1o", buildData(autoOurs).cell(1, 1)!!.text)

        // AUTO_THEIRS: the theirs edit wins.
        val autoTheirs = mergeFixture(base, base, theirsEdited)
        assertEquals(CellState.AUTO_THEIRS, autoTheirs.merged.sheet("Data").cell(1, 1)!!.state)
        assertEquals("1t", buildData(autoTheirs).cell(1, 1)!!.text)

        // CONFLICT: ours until resolved, the picked value after.
        val conflict = mergeFixture(base, oursEdited, theirsEdited)
        val sheet = conflict.merged.sheet("Data")
        val decision = sheet.cell(1, 1)!!
        assertEquals(CellState.CONFLICT, decision.state)
        assertEquals("1o", buildData(conflict).cell(1, 1)!!.text)
        decision.resolution = MergeDecision.THEIRS
        assertEquals("1t", buildData(conflict).cell(1, 1)!!.text)
        decision.resolution = MergeDecision.EDITED
        decision.editedValue = CellModel(1, 1, CellKind.TEXT, "mine", 0)
        assertEquals("mine", buildData(conflict).cell(1, 1)!!.text)
        decision.resolution = MergeDecision.OURS
        assertEquals("1o", buildData(conflict).cell(1, 1)!!.text)
    }

    @Test
    fun `kept cells keep the ours style id and inserted lines are style-less`() {
        val base = baseWorkbook()
        // Ours bolds (2,2) at the same value as the base: SAME, so the ours cell shows with its
        // ours style id. Theirs appends a row, which the merge inserts without styles.
        val fixture = mergeFixture(
            base,
            styledWorkbook(),
            xls("Data" to listOf(header, rowX, rowY, rowZ, extraRow), "Notes" to notesRows),
        )

        val oursData = fixture.ours.sheets.single { it.name == "Data" }
        val model = buildData(fixture)
        // The styled ours cell keeps its ours style id (different from a plain cell's).
        val styledId = oursData.cell(2, 2)!!.styleId
        assertNotEquals(oursData.cell(2, 1)!!.styleId, styledId)
        assertEquals(styledId, model.cell(2, 2)!!.styleId)
        // A plain kept cell keeps the ours style id too.
        assertEquals(oursData.cell(0, 0)!!.styleId, model.cell(0, 0)!!.styleId)
        // The inserted line is written without styles by MergeWriter: the preview keeps it style-less.
        assertEquals(0, model.cell(4, 0)!!.styleId)
        assertEquals("w", model.cell(4, 0)!!.text)
    }

    // ------------------------------------------------------------ merge marks

    @Test
    fun `merge marks distinguish unresolved and resolved conflicts`() {
        val ours = xls("Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ), "Notes" to notesRows)
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val fixture = mergeFixture(baseWorkbook(), ours, theirs)
        val sheet = fixture.merged.sheet("Data")
        val decision = sheet.cell(1, 1)!!

        val before = buildData(fixture)
        assertEquals(MergeMark.CONFLICT, before.diff!!.mergeCellMark(1, 1))
        // Non-conflict cells carry no merge mark.
        assertNull(before.diff!!.mergeCellMark(0, 0))
        assertNull(before.diff!!.mergeCellMark(1, 0))
        assertNull(before.diff!!.mergeCellMark(2, 2))

        decision.resolution = MergeDecision.THEIRS
        val after = buildData(fixture)
        assertEquals(MergeMark.RESOLVED, after.diff!!.mergeCellMark(1, 1))
        assertEquals("1t", after.cell(1, 1)!!.text)
    }

    @Test
    fun `unresolved conflict anchors are sorted and empty once resolved`() {
        val ours = xls("Data" to listOf(header, listOf("x", "1o", "po"), rowY, rowZ), "Notes" to notesRows)
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "pt"), rowY, rowZ), "Notes" to notesRows)
        val fixture = mergeFixture(baseWorkbook(), ours, theirs)
        val sheet = fixture.merged.sheet("Data")
        assertEquals(2, sheet.conflicts)

        val anchors = MergeSides.unresolvedConflictAnchors(sheet)
        assertEquals(listOf(CellRange.keyOf(1, 1), CellRange.keyOf(1, 2)), anchors.toList())

        sheet.cells.values.forEach { it.resolution = MergeDecision.OURS }
        assertEquals(0, MergeSides.unresolvedConflictAnchors(sheet).size)
        assertEquals(0, MergeSides.unresolvedConflicts(fixture.merged))
    }

    @Test
    fun `unresolved conflicts count across every sheet`() {
        val ours = xls(
            "Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ),
            "Notes" to listOf(listOf("N"), listOf("n1o")),
        )
        val theirs = xls(
            "Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ),
            "Notes" to listOf(listOf("N"), listOf("n1t")),
        )
        val fixture = mergeFixture(baseWorkbook(), ours, theirs)
        assertEquals(2, fixture.merged.conflicts)
        assertEquals(2, MergeSides.unresolvedConflicts(fixture.merged))

        fixture.merged.sheet("Data").cells.values.single().resolution = MergeDecision.THEIRS
        assertEquals(1, MergeSides.unresolvedConflicts(fixture.merged))

        fixture.merged.sheet("Notes").cells.values.single().resolution = MergeDecision.OURS
        assertEquals(0, MergeSides.unresolvedConflicts(fixture.merged))
    }

    @Test
    fun `merge marks exist only on conflict cells`() {
        // Shared-regression guard: the merge model carries merge marks on conflicts only, while
        // the diff models stay merge-free (DiffSidesTest covers the diff side).
        val ours = xls("Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ), "Notes" to notesRows)
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val fixture = mergeFixture(baseWorkbook(), ours, theirs)
        val sheet = fixture.merged.sheet("Data")
        val conflictKeys = sheet.cells.filterValues { it.isConflict }.keys

        val model = buildData(fixture)
        val marks = model.diff!!
        for (row in 0 until model.rowCount) {
            for (col in 0 until model.colCount) {
                val expected = CellRange.keyOf(row, col) in conflictKeys
                assertEquals(expected, marks.mergeCellMark(row, col) != null, "cell ($row,$col)")
            }
        }
        assertEquals(MergeMark.CONFLICT, marks.mergeCellMark(1, 1))
    }

    // ------------------------------------------------------------ sheet kinds

    @Test
    fun `an inserted sheet shows theirs content with its own style table`() {
        val theirs = xls("Data" to gridRows, "Notes" to notesRows, "New" to listOf(listOf("n"), listOf("v1")))
        val fixture = mergeFixture(baseWorkbook(), baseWorkbook(), theirs)
        val inserted = fixture.merged.sheets.single { it.isInserted }
        assertEquals("New", inserted.name)

        val model = MergeSides.build(inserted, fixture.ours, fixture.theirs)
        assertEquals("n", model.cell(0, 0)!!.text)
        assertEquals("v1", model.cell(1, 0)!!.text)
        assertEquals(2, model.rowCount)
        assertEquals(1, model.colCount)
        // The whole sheet is theirs: its style table travels with it.
        assertSame(fixture.theirs.sheets.single { it.name == "New" }.styles, model.styles)
        // Every line of an inserted sheet is an insertion.
        assertEquals(DiffMark.ADDED, model.diff!!.rowMark(0))
        assertEquals(DiffMark.ADDED, model.diff!!.colMark(0))
        assertEquals(1, model.diff!!.displayRow(0))
    }

    @Test
    fun `a dropped sheet shows ours content marked deleted`() {
        // Theirs deletes the Notes sheet; ours left it alone.
        val theirs = xls("Data" to gridRows)
        val fixture = mergeFixture(baseWorkbook(), baseWorkbook(), theirs)
        val dropped = fixture.merged.sheets.single { it.isDropped }
        assertEquals("Notes", dropped.name)

        val model = MergeSides.build(dropped, fixture.ours, fixture.theirs)
        assertEquals("N", model.cell(0, 0)!!.text)
        assertEquals("n1", model.cell(1, 0)!!.text)
        val marks = model.diff!!
        assertEquals(DiffMark.DELETED, marks.rowMark(0))
        assertEquals(DiffMark.DELETED, marks.rowMark(1))
        assertEquals(DiffMark.DELETED, marks.colMark(0))
        assertFalse(marks.isPlaceholderRow(0))
        assertEquals(1, marks.displayRow(0))
        assertSame(fixture.ours.sheets.single { it.name == "Notes" }.styles, model.styles)
    }

    @Test
    fun `merged regions map only when every line survives on both sides`() {
        val withRegion = xlsWithRegion()
        // Nothing is deleted: the region maps onto the same aligned coordinates.
        val intact = mergeFixture(withRegion, withRegion, withRegion)
        assertEquals(listOf(CellRange(0, 0, 2, 1)), buildData(intact).merged)

        // Theirs deletes a row inside the region: the region no longer matches the result.
        val theirs = xls("Data" to listOf(header, rowX, rowZ), "Notes" to notesRows)
        val broken = mergeFixture(withRegion, withRegion, theirs)
        assertTrue(buildData(broken).merged.isEmpty())
    }

    // ------------------------------------------------------------ source panes (buildSide)

    @Test
    fun `each source pane shows its own value at the aligned position`() {
        val base = baseWorkbook()
        val ours = xls("Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ), "Notes" to notesRows)
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val fixture = mergeFixture(base, ours, theirs)
        val sheet = fixture.merged.sheet("Data")

        // (1,1) is the conflict cell: every pane shows the value of its own side.
        assertEquals("1", buildSide(fixture, sheet, MergeSide.BASE).cell(1, 1)!!.text)
        assertEquals("1o", buildSide(fixture, sheet, MergeSide.OURS).cell(1, 1)!!.text)
        assertEquals("1t", buildSide(fixture, sheet, MergeSide.THEIRS).cell(1, 1)!!.text)
        // An unchanged cell shows the same value on every pane.
        assertEquals("A", buildSide(fixture, sheet, MergeSide.BASE).cell(0, 0)!!.text)
        assertEquals("A", buildSide(fixture, sheet, MergeSide.OURS).cell(0, 0)!!.text)
        assertEquals("A", buildSide(fixture, sheet, MergeSide.THEIRS).cell(0, 0)!!.text)
    }

    @Test
    fun `a dropped line is a placeholder only on the pane that lost it`() {
        // Theirs deletes the "y" row; ours kept it unedited, so the merge drops it.
        val theirs = xls("Data" to listOf(header, rowX, rowZ), "Notes" to notesRows)
        val fixture = mergeFixture(baseWorkbook(), baseWorkbook(), theirs)
        val sheet = fixture.merged.sheet("Data")
        assertTrue(sheet.rows[2] is DroppedLine)

        val oursModel = buildSide(fixture, sheet, MergeSide.OURS)
        val baseModel = buildSide(fixture, sheet, MergeSide.BASE)
        val theirsModel = buildSide(fixture, sheet, MergeSide.THEIRS)

        // Ours and the base still have the line: they show its value and its own line number.
        assertFalse(oursModel.diff!!.isPlaceholderRow(2))
        assertEquals("y", oursModel.cell(2, 0)!!.text)
        assertEquals(3, oursModel.diff!!.displayRow(2))
        assertFalse(baseModel.diff!!.isPlaceholderRow(2))
        assertEquals("y", baseModel.cell(2, 0)!!.text)
        assertEquals(3, baseModel.diff!!.displayRow(2))
        // Theirs has no line there: placeholder, no cells, hidden number.
        assertTrue(theirsModel.diff!!.isPlaceholderRow(2))
        assertNull(theirsModel.cell(2, 0))
        assertEquals(0, theirsModel.diff!!.displayRow(2))
    }

    @Test
    fun `display numbers are the physical line numbers of each side`() {
        // Theirs appends a row: the inserted line exists only in theirs.
        val theirs = xls("Data" to listOf(header, rowX, rowY, rowZ, extraRow), "Notes" to notesRows)
        val fixture = mergeFixture(baseWorkbook(), baseWorkbook(), theirs)
        val sheet = fixture.merged.sheet("Data")
        assertTrue(sheet.rows[4] is InsertedLine)

        val oursModel = buildSide(fixture, sheet, MergeSide.OURS)
        val theirsModel = buildSide(fixture, sheet, MergeSide.THEIRS)
        val baseModel = buildSide(fixture, sheet, MergeSide.BASE)

        // The inserted position is a placeholder on ours and the base (display 0) and the
        // theirs line number 5 on theirs.
        assertTrue(oursModel.diff!!.isPlaceholderRow(4))
        assertEquals(0, oursModel.diff!!.displayRow(4))
        assertTrue(baseModel.diff!!.isPlaceholderRow(4))
        assertEquals(0, baseModel.diff!!.displayRow(4))
        assertFalse(theirsModel.diff!!.isPlaceholderRow(4))
        assertEquals(5, theirsModel.diff!!.displayRow(4))
        assertEquals("w", theirsModel.cell(4, 0)!!.text)
        // Kept lines show the same physical number on every pane that has the line.
        assertEquals(2, oursModel.diff!!.displayRow(1))
        assertEquals(2, theirsModel.diff!!.displayRow(1))
        assertEquals(2, baseModel.diff!!.displayRow(1))

        // Theirs deletes column B: on theirs the column is a placeholder (letter -1), on ours
        // and the base it keeps its physical 0-based index.
        val noB = xls(
            "Data" to listOf(listOf("A", "C"), listOf("x", "p"), listOf("y", "q"), listOf("z", "r")),
            "Notes" to notesRows,
        )
        val colFixture = mergeFixture(baseWorkbook(), baseWorkbook(), noB)
        val colSheet = colFixture.merged.sheet("Data")
        assertTrue(colSheet.cols[1] is DroppedLine)
        assertEquals(-1, buildSide(colFixture, colSheet, MergeSide.THEIRS).diff!!.displayCol(1))
        assertNull(buildSide(colFixture, colSheet, MergeSide.THEIRS).cell(0, 1))
        assertEquals(1, buildSide(colFixture, colSheet, MergeSide.OURS).diff!!.displayCol(1))
        assertEquals("B", buildSide(colFixture, colSheet, MergeSide.OURS).cell(0, 1)!!.text)
        assertEquals(1, buildSide(colFixture, colSheet, MergeSide.BASE).diff!!.displayCol(1))
        assertEquals("B", buildSide(colFixture, colSheet, MergeSide.BASE).cell(0, 1)!!.text)
    }

    @Test
    fun `side panes keep the style ids and the table of their own side`() {
        // Ours bolds (2,2) at the same value as the base; theirs is unchanged.
        val fixture = mergeFixture(baseWorkbook(), styledWorkbook(), baseWorkbook())
        val sheet = fixture.merged.sheet("Data")

        val oursData = fixture.ours.sheets.single { it.name == "Data" }
        val baseData = fixture.base!!.sheets.single { it.name == "Data" }
        val theirsData = fixture.theirs.sheets.single { it.name == "Data" }

        val oursModel = buildSide(fixture, sheet, MergeSide.OURS)
        val baseModel = buildSide(fixture, sheet, MergeSide.BASE)
        val theirsModel = buildSide(fixture, sheet, MergeSide.THEIRS)

        // Each pane carries its own style table.
        assertSame(oursData.styles, oursModel.styles)
        assertSame(baseData.styles, baseModel.styles)
        assertSame(theirsData.styles, theirsModel.styles)
        // The bold ours cell keeps its ours style id, which differs from the plain ours cell.
        val styledId = oursData.cell(2, 2)!!.styleId
        assertNotEquals(oursData.cell(2, 1)!!.styleId, styledId)
        // Every pane shows the style id of its own side.
        assertEquals(styledId, oursModel.cell(2, 2)!!.styleId)
        assertEquals(baseData.cell(2, 2)!!.styleId, baseModel.cell(2, 2)!!.styleId)
        assertEquals(theirsData.cell(2, 2)!!.styleId, theirsModel.cell(2, 2)!!.styleId)
    }

    @Test
    fun `side panes carry no merge marks`() {
        val ours = xls("Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ), "Notes" to notesRows)
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val fixture = mergeFixture(baseWorkbook(), ours, theirs)
        val sheet = fixture.merged.sheet("Data")
        // Sanity: the fixture does have a conflict in the result model.
        assertEquals(CellState.CONFLICT, sheet.cell(1, 1)!!.state)

        for (side in MergeSide.entries) {
            val model = buildSide(fixture, sheet, side)
            val marks = model.diff!!
            assertFalse(marks.hasAnyMark, "$side")
            for (row in 0 until model.rowCount) {
                for (col in 0 until model.colCount) {
                    assertNull(marks.mergeCellMark(row, col), "$side cell ($row,$col)")
                    assertNull(marks.cellMark(row, col), "$side cell ($row,$col)")
                }
                assertNull(marks.rowMark(row), "$side row $row")
            }
            for (col in 0 until model.colCount) {
                assertNull(marks.colMark(col), "$side col $col")
            }
        }
    }

    @Test
    fun `side panes share the geometry of the result model`() {
        // A fixture with a dropped row (theirs deletes row "y") ...
        val deleting = mergeFixture(
            baseWorkbook(),
            baseWorkbook(),
            xls("Data" to listOf(header, rowX, rowZ), "Notes" to notesRows),
        )
        // ... and one with an inserted row (theirs appends a row).
        val appending = mergeFixture(
            baseWorkbook(),
            baseWorkbook(),
            xls("Data" to listOf(header, rowX, rowY, rowZ, extraRow), "Notes" to notesRows),
        )
        for (fixture in listOf(deleting, appending)) {
            val sheet = fixture.merged.sheet("Data")
            val result = MergeSides.build(sheet, fixture.ours, fixture.theirs)
            for (side in MergeSide.entries) {
                val model = buildSide(fixture, sheet, side)
                assertEquals(result.rowCount, model.rowCount, "$side rowCount")
                assertEquals(result.colCount, model.colCount, "$side colCount")
                assertArrayEquals(result.rowHeights, model.rowHeights, "$side rowHeights")
                assertArrayEquals(result.colWidths, model.colWidths, "$side colWidths")
                assertArrayEquals(result.hiddenRows, model.hiddenRows, "$side hiddenRows")
                assertArrayEquals(result.hiddenCols, model.hiddenCols, "$side hiddenCols")
            }
        }
    }

    @Test
    fun `a base pane without a base document is an empty model`() {
        val ours = parse(xls("Data" to gridRows))
        val theirs = parse(xls("Data" to gridRows))
        val merged = MergeEngine.merge(null, ours, theirs)

        val model = MergeSides.buildSide(merged.sheets.single(), MergeSide.BASE, ours, theirs, null)
        assertEquals(1, model.rowCount)
        assertEquals(1, model.colCount)
        assertNull(model.cell(0, 0))
    }

    @Test
    fun `an inserted sheet is a placeholder on the base and ours panes and theirs content on theirs`() {
        val theirs = xls("Data" to gridRows, "Notes" to notesRows, "New" to listOf(listOf("n"), listOf("v1")))
        val fixture = mergeFixture(baseWorkbook(), baseWorkbook(), theirs)
        val inserted = fixture.merged.sheets.single { it.isInserted }

        val oursModel = buildSide(fixture, inserted, MergeSide.OURS)
        val baseModel = buildSide(fixture, inserted, MergeSide.BASE)
        val theirsModel = buildSide(fixture, inserted, MergeSide.THEIRS)

        // Ours and the base have no such sheet: every line is a placeholder, no cells.
        assertTrue(oursModel.diff!!.isPlaceholderRow(0))
        assertNull(oursModel.cell(0, 0))
        assertTrue(baseModel.diff!!.isPlaceholderRow(0))
        assertNull(baseModel.cell(0, 0))
        assertEquals(0, baseModel.diff!!.displayRow(0))
        // Theirs shows its content with its own styles.
        assertFalse(theirsModel.diff!!.isPlaceholderRow(0))
        assertEquals("n", theirsModel.cell(0, 0)!!.text)
        assertEquals("v1", theirsModel.cell(1, 0)!!.text)
        assertSame(fixture.theirs.sheets.single { it.name == "New" }.styles, theirsModel.styles)
        // The geometry is still the aligned one of the inserted sheet.
        assertEquals(2, oursModel.rowCount)
        assertEquals(1, oursModel.colCount)
        assertEquals(2, theirsModel.rowCount)
    }

    @Test
    fun `a dropped sheet shows ours content and is a placeholder on the base and theirs panes`() {
        // Theirs deletes the Notes sheet; ours left it alone.
        val theirs = xls("Data" to gridRows)
        val fixture = mergeFixture(baseWorkbook(), baseWorkbook(), theirs)
        val dropped = fixture.merged.sheets.single { it.isDropped }
        assertEquals("Notes", dropped.name)

        val oursModel = buildSide(fixture, dropped, MergeSide.OURS)
        val baseModel = buildSide(fixture, dropped, MergeSide.BASE)
        val theirsModel = buildSide(fixture, dropped, MergeSide.THEIRS)

        // The ours pane shows the sheet as it is. Its lines are ours-only (the engine does not
        // anchor a dropped sheet's lines in the base), so the base and theirs panes are
        // placeholders.
        assertEquals("N", oursModel.cell(0, 0)!!.text)
        assertEquals("n1", oursModel.cell(1, 0)!!.text)
        assertFalse(oursModel.diff!!.isPlaceholderRow(0))
        assertSame(fixture.ours.sheets.single { it.name == "Notes" }.styles, oursModel.styles)
        assertTrue(baseModel.diff!!.isPlaceholderRow(0))
        assertNull(baseModel.cell(0, 0))
        assertTrue(theirsModel.diff!!.isPlaceholderRow(0))
        assertNull(theirsModel.cell(0, 0))
    }

    @Test
    fun `side panes map their own merged regions`() {
        val withRegion = xlsWithRegion()
        val intact = mergeFixture(withRegion, withRegion, withRegion)
        val intactSheet = intact.merged.sheet("Data")

        // Nothing changed: every pane maps the region onto the same aligned coordinates.
        for (side in MergeSide.entries) {
            assertEquals(listOf(CellRange(0, 0, 2, 1)), buildSide(intact, intactSheet, side).merged, "$side")
        }

        // Theirs deletes a row inside the region: the region survives on the panes that still
        // have every line of it (ours and base) and is left out on theirs.
        val theirs = xls("Data" to listOf(header, rowX, rowZ), "Notes" to notesRows)
        val broken = mergeFixture(withRegion, withRegion, theirs)
        val brokenSheet = broken.merged.sheet("Data")
        assertEquals(listOf(CellRange(0, 0, 2, 1)), buildSide(broken, brokenSheet, MergeSide.OURS).merged)
        assertEquals(listOf(CellRange(0, 0, 2, 1)), buildSide(broken, brokenSheet, MergeSide.BASE).merged)
        assertTrue(buildSide(broken, brokenSheet, MergeSide.THEIRS).merged.isEmpty())
        // The result model keeps its both-sides rule: the region is gone there.
        assertTrue(MergeSides.build(brokenSheet, broken.ours, broken.theirs).merged.isEmpty())
    }

    // ------------------------------------------------------------ fixtures

    private class Fixture(
        val merged: MergedWorkbook,
        val ours: XlsDocument,
        val theirs: XlsDocument,
        val base: XlsDocument? = null,
    )

    private fun baseWorkbook(): ByteArray = xls("Data" to gridRows, "Notes" to notesRows)

    private fun mergeFixture(base: ByteArray, ours: ByteArray, theirs: ByteArray): Fixture {
        val oursDoc = parse(ours)
        val theirsDoc = parse(theirs)
        val baseDoc = parse(base)
        val merged = MergeEngine.merge(baseDoc, oursDoc, theirsDoc)
        return Fixture(merged, oursDoc, theirsDoc, baseDoc)
    }

    private fun buildData(fixture: Fixture): SheetModel =
        MergeSides.build(fixture.merged.sheet("Data"), fixture.ours, fixture.theirs)

    private fun buildSide(fixture: Fixture, sheet: MergedSheet, side: MergeSide): SheetModel =
        MergeSides.buildSide(sheet, side, fixture.ours, fixture.theirs, fixture.base)

    private fun xls(vararg sheets: Pair<String, List<List<String>>>): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            for ((name, rows) in sheets) {
                val sheet = workbook.createSheet(name)
                rows.forEachIndexed { rowIndex, cells ->
                    val row = sheet.createRow(rowIndex)
                    cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
                }
            }
            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    /** Our "Data" sheet with (2,2) bold at the same value as the base. */
    private fun styledWorkbook(): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Data")
            gridRows.forEachIndexed { rowIndex, cells ->
                val row = sheet.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            val font = workbook.createFont().apply { bold = true }
            val style = workbook.createCellStyle().apply { setFont(font) }
            sheet.getRow(2).getCell(2).cellStyle = style
            val notes = workbook.createSheet("Notes")
            notesRows.forEachIndexed { rowIndex, cells ->
                val row = notes.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    /** The standard grid plus a merged region covering (0,0)..(2,1). */
    private fun xlsWithRegion(): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Data")
            gridRows.forEachIndexed { rowIndex, cells ->
                val row = sheet.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            sheet.addMergedRegion(CellRangeAddress(0, 2, 0, 1))
            val notes = workbook.createSheet("Notes")
            notesRows.forEachIndexed { rowIndex, cells ->
                val row = notes.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    private fun write(workbook: HSSFWorkbook): ByteArray {
        val out = ByteArrayOutputStream()
        workbook.write(out)
        return out.toByteArray()
    }

    private fun parse(bytes: ByteArray) = WorkbookParser.open(bytes, Locale.US)

    private fun MergedWorkbook.sheet(key: String): MergedSheet = sheets.single { it.key == key }

    private fun MergedSheet.cell(row: Int, col: Int): CellDecision? = cells[CellRange.keyOf(row, col)]
}
