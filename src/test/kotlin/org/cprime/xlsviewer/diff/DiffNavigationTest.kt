package org.cprime.xlsviewer.diff

import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.DiffMark
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createDiffPair
import org.cprime.xlsviewer.tools.createPartiallyChangedPair
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class DiffNavigationTest {

    private fun dataSheet(): SheetDiff {
        val (oldBytes, newBytes) = createDiffPair()
        val diff = WorkbookDiffer.compare(
            WorkbookParser.open(oldBytes, Locale.US),
            WorkbookParser.open(newBytes, Locale.US),
        )
        return diff.sheets.first()
    }

    private fun sheetDiff(
        rows: Int = 6,
        cols: Int = 6,
        changed: List<Pair<Int, Int>> = emptyList(),
        rowMarks: Map<Int, DiffMark> = emptyMap(),
        colMarks: Map<Int, DiffMark> = emptyMap(),
    ): SheetDiff = SheetDiff(
        name = "Sheet1",
        left = null,
        right = null,
        mark = DiffMark.CHANGED,
        rows = List(rows) { RowPair(it, it) },
        cols = List(cols) { ColPair(it, it) },
        rowMarks = Array(rows) { rowMarks[it] },
        colMarks = Array(cols) { colMarks[it] },
        changedCells = changed.associate { CellRange.keyOf(it.first, it.second) to DiffMark.CHANGED },
        changedCellCount = changed.size,
        ignoredEmptyCellCount = 0,
        changedRowCount = 0,
        addedRowCount = rowMarks.values.count { it == DiffMark.ADDED },
        deletedRowCount = rowMarks.values.count { it == DiffMark.DELETED },
        changedColCount = 0,
        addedColCount = colMarks.values.count { it == DiffMark.ADDED },
        deletedColCount = colMarks.values.count { it == DiffMark.DELETED },
    )

    private fun anchors(diff: SheetDiff): List<Pair<Int, Int>> =
        DiffNavigation.changeBlocks(diff).map { (it ushr 32).toInt() to (it and 0xFFFF_FFFFL).toInt() }

    @Test
    fun `finds first changed cell in rows and columns`() {
        val diff = dataSheet()
        assertEquals(3, DiffNavigation.firstChangedInRow(diff, 2))
        assertNull(DiffNavigation.firstChangedInRow(diff, 0))
        assertEquals(2, DiffNavigation.firstChangedInColumn(diff, 3))
        assertNull(DiffNavigation.firstChangedInColumn(diff, 0))
    }

    @Test
    fun `row and column header clicks target the first change`() {
        val diff = dataSheet()

        assertEquals(2 to 3, DiffNavigation.cellForRow(diff, 2))
        // Added/deleted row: no per-cell changes, go to the first marked column.
        assertEquals(3 to 1, DiffNavigation.cellForRow(diff, 3))
        // Unchanged row: plain first cell.
        assertEquals(0 to 0, DiffNavigation.cellForRow(diff, 0))

        assertEquals(2 to 3, DiffNavigation.cellForColumn(diff, 3))
        // Added column: first marked row.
        assertEquals(2 to 1, DiffNavigation.cellForColumn(diff, 1))
        assertEquals(0 to 0, DiffNavigation.cellForColumn(diff, 0))
    }

    @Test
    fun `marked rows and columns navigate with wrapping`() {
        val diff = dataSheet()

        assertEquals(3, DiffNavigation.nextMarkedRow(diff, 2, 1))
        assertEquals(2, DiffNavigation.nextMarkedRow(diff, 6, 1))
        assertEquals(6, DiffNavigation.nextMarkedRow(diff, 2, -1))
        assertEquals(2, DiffNavigation.nextMarkedRow(diff, 0, 1))

        assertEquals(3, DiffNavigation.nextMarkedColumn(diff, 1, 1))
        assertEquals(1, DiffNavigation.nextMarkedColumn(diff, 3, 1))
        assertEquals(1, DiffNavigation.nextMarkedColumn(diff, 0, 1))
    }

    @Test
    fun `first change prefers a changed cell`() {
        assertEquals(2 to 3, DiffNavigation.firstChange(dataSheet()))
    }

    @Test
    fun `connected changed cells form one block`() {
        val diff = sheetDiff(changed = listOf(1 to 1, 1 to 2, 1 to 3, 2 to 1, 2 to 2))
        assertEquals(listOf(1 to 1), anchors(diff))
    }

    @Test
    fun `diagonally touching cells are separate blocks`() {
        val diff = sheetDiff(changed = listOf(0 to 0, 1 to 1))
        assertEquals(listOf(0 to 0, 1 to 1), anchors(diff))
    }

    @Test
    fun `two segments of one row are two blocks`() {
        val diff = sheetDiff(changed = listOf(0 to 1, 0 to 2, 0 to 4))
        assertEquals(listOf(0 to 1, 0 to 4), anchors(diff))
    }

    @Test
    fun `runs of added and deleted rows count once`() {
        val diff = sheetDiff(
            rowMarks = mapOf(1 to DiffMark.ADDED, 2 to DiffMark.ADDED, 4 to DiffMark.DELETED),
        )
        assertEquals(listOf(1 to 0, 4 to 0), anchors(diff))
    }

    @Test
    fun `runs of added columns count once`() {
        val diff = sheetDiff(
            colMarks = mapOf(1 to DiffMark.ADDED, 2 to DiffMark.ADDED, 4 to DiffMark.DELETED),
        )
        assertEquals(listOf(0 to 1, 0 to 4), anchors(diff))
    }

    @Test
    fun `cell blocks and row runs keep reading order`() {
        val diff = sheetDiff(
            changed = listOf(0 to 4, 0 to 5, 3 to 2, 3 to 3),
            rowMarks = mapOf(2 to DiffMark.ADDED),
        )
        assertEquals(listOf(0 to 4, 2 to 0, 3 to 2), anchors(diff))
    }

    @Test
    fun `navigation walks blocks left to right and top to bottom`() {
        val diff = sheetDiff(changed = listOf(1 to 1, 1 to 2, 1 to 5, 3 to 0))
        val blocks = DiffNavigation.changeBlocks(diff)
        assertEquals(listOf(1 to 1, 1 to 5, 3 to 0), anchors(diff))

        assertEquals(1 to 1, DiffNavigation.nextChange(blocks, 0, 0, 1))
        assertEquals(1 to 5, DiffNavigation.nextChange(blocks, 1, 1, 1))
        assertEquals(3 to 0, DiffNavigation.nextChange(blocks, 1, 5, 1))
        assertEquals(1 to 1, DiffNavigation.nextChange(blocks, 3, 0, 1))

        assertEquals(3 to 0, DiffNavigation.nextChange(blocks, 1, 1, -1))
        assertEquals(1 to 5, DiffNavigation.nextChange(blocks, 3, 0, -1))
        assertEquals(3 to 0, DiffNavigation.nextChange(blocks, 0, 0, -1))
    }

    @Test
    fun `navigation from inside a block targets the block edges`() {
        val diff = sheetDiff(changed = listOf(1 to 1, 1 to 2, 1 to 3, 3 to 0))
        val blocks = DiffNavigation.changeBlocks(diff)

        assertEquals(3 to 0, DiffNavigation.nextChange(blocks, 1, 2, 1))
        assertEquals(1 to 1, DiffNavigation.nextChange(blocks, 1, 2, -1))
    }

    @Test
    fun `unchanged sheet has no blocks to navigate`() {
        val diff = sheetDiff()
        val blocks = DiffNavigation.changeBlocks(diff)
        assertTrue(blocks.isEmpty())
        assertNull(DiffNavigation.nextChange(blocks, 0, 0, 1))
        assertNull(DiffNavigation.nextChange(blocks, 0, 0, -1))
    }

    @Test
    fun `only-changes mode filters out unchanged sheets`() {
        val (oldBytes, newBytes) = createPartiallyChangedPair()
        val diff = WorkbookDiffer.compare(
            WorkbookParser.open(oldBytes, Locale.US),
            WorkbookParser.open(newBytes, Locale.US),
        )
        assertEquals(listOf(0, 1), DiffNavigation.visibleSheets(diff, onlyDiffs = false))
        assertEquals(listOf(0), DiffNavigation.visibleSheets(diff, onlyDiffs = true))

        val same = WorkbookParser.open(oldBytes, Locale.US)
        val unchanged = WorkbookDiffer.compare(same, same)
        assertEquals(listOf(0, 1), DiffNavigation.visibleSheets(unchanged, onlyDiffs = true))
    }
}
