package org.cprime.xlsviewer.diff

import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.DiffMark
import java.util.Arrays

/**
 * Pure navigation helpers for the diff viewer: where the caret should go when a row or a
 * column is clicked, and which marked row/column or change block comes next.
 */
object DiffNavigation {

    /**
     * Anchors of all change blocks of a sheet in reading order: every cell of a 4-connected
     * block of changed cells counts once, anchored at its top-left cell; a run of consecutive
     * added or deleted rows counts once at its first row and column A, a run of added or
     * deleted columns - once at the first row and its first column. Packed with
     * [CellRange.keyOf], so sorting the array sorts by row and then by column.
     */
    fun changeBlocks(diff: SheetDiff): LongArray {
        val cells = diff.changedCells.keys.toLongArray()
        cells.sort()
        val result = LongArray(cells.size + diff.rowMarks.size + diff.colMarks.size)
        var count = appendCellBlocks(cells, result, 0)

        var index = 0
        while (index < diff.rowMarks.size) {
            val mark = diff.rowMarks[index]
            if (mark == null || mark == DiffMark.CHANGED) {
                index++
                continue
            }
            var end = index + 1
            while (end < diff.rowMarks.size && diff.rowMarks[end] == mark) end++
            result[count++] = CellRange.keyOf(index, 0)
            index = end
        }

        index = 0
        while (index < diff.colMarks.size) {
            val mark = diff.colMarks[index]
            if (mark == null || mark == DiffMark.CHANGED) {
                index++
                continue
            }
            var end = index + 1
            while (end < diff.colMarks.size && diff.colMarks[end] == mark) end++
            result[count++] = CellRange.keyOf(0, index)
            index = end
        }

        if (count == 0) return LongArray(0)
        val anchors = if (count == result.size) result else result.copyOf(count)
        anchors.sort()
        var unique = 0
        for (i in anchors.indices) {
            if (i == 0 || anchors[i] != anchors[i - 1]) anchors[unique++] = anchors[i]
        }
        return if (unique == anchors.size) anchors else anchors.copyOf(unique)
    }

    /** First change of the whole sheet, used when a sheet is opened. */
    fun firstChange(diff: SheetDiff): Pair<Int, Int> {
        val key = diff.changedCells.keys.minOrNull()
        if (key != null) return rowOf(key) to colOf(key)
        return firstMarkedRow(diff) to firstMarkedColumn(diff)
    }

    /**
     * Anchor of the next (`delta > 0`) or previous block relative to [row]/[col], wrapping
     * around at the ends. The current cell is never returned, so repeated presses always move.
     */
    fun nextChange(anchors: LongArray, row: Int, col: Int, delta: Int): Pair<Int, Int>? {
        if (anchors.isEmpty()) return null
        val current = CellRange.keyOf(row, col)
        val found = Arrays.binarySearch(anchors, current)
        val index = if (delta > 0) {
            val next = if (found >= 0) found + 1 else -found - 1
            if (next >= anchors.size) 0 else next
        } else {
            val previous = if (found >= 0) found - 1 else -found - 2
            if (previous < 0) anchors.size - 1 else previous
        }
        val key = anchors[index]
        return rowOf(key) to colOf(key)
    }

    /** First change block at or after [row]/[col], wrapping to the first block when none follows. */
    fun changeAtOrAfter(anchors: LongArray, row: Int, col: Int): Pair<Int, Int>? {
        if (anchors.isEmpty()) return null
        val found = Arrays.binarySearch(anchors, CellRange.keyOf(row, col))
        val next = if (found >= 0) found else -found - 1
        val key = anchors[if (next >= anchors.size) 0 else next]
        return rowOf(key) to colOf(key)
    }

    /** Column of the first changed cell in [row], or null when the row has no changed cells. */
    fun firstChangedInRow(diff: SheetDiff, row: Int): Int? = diff.changedCells.keys.asSequence()
        .filter { rowOf(it) == row }
        .map { colOf(it) }
        .minOrNull()

    /** Row of the first changed cell in [col], or null when the column has no changed cells. */
    fun firstChangedInColumn(diff: SheetDiff, col: Int): Int? = diff.changedCells.keys.asSequence()
        .filter { colOf(it) == col }
        .map { rowOf(it) }
        .minOrNull()

    /**
     * Target cell for a click on the row header: the first changed cell of that row.
     * For an added/deleted row (marked, but without per-cell changes) the caret goes to the
     * first marked column; for a completely unchanged row - to the first column.
     */
    fun cellForRow(diff: SheetDiff, row: Int): Pair<Int, Int> {
        firstChangedInRow(diff, row)?.let { return row to it }
        return if (diff.rowMarks.getOrNull(row) != null) {
            row to firstMarkedColumn(diff)
        } else {
            row to 0
        }
    }

    /** Target cell for a click on the column header, mirroring [cellForRow]. */
    fun cellForColumn(diff: SheetDiff, col: Int): Pair<Int, Int> {
        firstChangedInColumn(diff, col)?.let { return it to col }
        return if (diff.colMarks.getOrNull(col) != null) {
            firstMarkedRow(diff) to col
        } else {
            0 to col
        }
    }

    fun nextMarkedRow(diff: SheetDiff, current: Int, delta: Int): Int? =
        step(diff.rowMarks.indices.filter { diff.rowMarks[it] != null }, current, delta)

    fun nextMarkedColumn(diff: SheetDiff, current: Int, delta: Int): Int? =
        step(diff.colMarks.indices.filter { diff.colMarks[it] != null }, current, delta)

    /** Sheet indexes shown in tabs/combo: changed sheets only in "only changes" mode. */
    fun visibleSheets(diff: WorkbookDiff, onlyDiffs: Boolean): List<Int> {
        if (!onlyDiffs) return diff.sheets.indices.toList()
        val changed = diff.sheets.indices.filter { diff.sheets[it].hasChanges }
        return changed.ifEmpty { diff.sheets.indices.toList() }
    }

    /**
     * Appends the anchor of every 4-connected block of [cells] (sorted by row and column) to
     * [out] and returns the new element count. Union-find over the sorted keys, with the left
     * neighbour in the same row and the same column in the previous row.
     */
    private fun appendCellBlocks(cells: LongArray, out: LongArray, start: Int): Int {
        val size = cells.size
        if (size == 0) return start
        val parent = IntArray(size) { it }
        val rank = IntArray(size)

        fun find(node: Int): Int {
            var root = node
            while (parent[root] != root) root = parent[root]
            var current = node
            while (parent[current] != root) {
                val next = parent[current]
                parent[current] = root
                current = next
            }
            return root
        }

        fun union(first: Int, second: Int) {
            var left = find(first)
            var right = find(second)
            if (left == right) return
            if (rank[left] < rank[right]) {
                val swap = left
                left = right
                right = swap
            }
            parent[right] = left
            if (rank[left] == rank[right]) rank[left]++
        }

        var rowStart = 0
        var previousStart = -1
        var previousEnd = -1
        var previousRow = -2
        while (rowStart < size) {
            val row = rowOf(cells[rowStart])
            var rowEnd = rowStart + 1
            while (rowEnd < size && rowOf(cells[rowEnd]) == row) rowEnd++
            for (index in rowStart until rowEnd) {
                val col = colOf(cells[index])
                if (index > rowStart && colOf(cells[index - 1]) == col - 1) {
                    union(index, index - 1)
                }
                if (previousRow == row - 1) {
                    val above = Arrays.binarySearch(cells, previousStart, previousEnd, CellRange.keyOf(row - 1, col))
                    if (above >= 0) union(index, above)
                }
            }
            previousStart = rowStart
            previousEnd = rowEnd
            previousRow = row
            rowStart = rowEnd
        }

        val seen = BooleanArray(size)
        var count = start
        for (index in 0 until size) {
            val root = find(index)
            if (!seen[root]) {
                seen[root] = true
                // The array is sorted, so the first cell of a block is its top-left corner.
                out[count++] = cells[index]
            }
        }
        return count
    }

    private fun rowOf(key: Long): Int = (key ushr 32).toInt()

    private fun colOf(key: Long): Int = (key and 0xFFFF_FFFFL).toInt()

    private fun firstMarkedRow(diff: SheetDiff): Int =
        diff.rowMarks.indexOfFirst { it != null }.let { if (it >= 0) it else 0 }

    private fun firstMarkedColumn(diff: SheetDiff): Int =
        diff.colMarks.indexOfFirst { it != null }.let { if (it >= 0) it else 0 }

    private fun step(values: List<Int>, current: Int, delta: Int): Int? {
        if (values.isEmpty()) return null
        return if (delta > 0) {
            values.firstOrNull { it > current } ?: values.first()
        } else {
            values.lastOrNull { it < current } ?: values.last()
        }
    }
}
