package org.cprime.xlsviewer.ui

import org.cprime.xlsviewer.model.DiffMark
import org.cprime.xlsviewer.model.MergeMark
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MarkAreaOutlineTest {

    private val colX = intArrayOf(0, 10, 20, 30, 40)
    private val rowY = intArrayOf(0, 20, 40, 60)

    private val changed = DiffMark.CHANGED.ordinal
    private val added = DiffMark.ADDED.ordinal
    private val conflict = MergeMark.CONFLICT.ordinal
    private val resolved = MergeMark.RESOLVED.ordinal

    private val tupleOrder = Comparator<List<Int>> { left, right ->
        var result = 0
        var index = 0
        while (index < minOf(left.size, right.size) && result == 0) {
            result = left[index].compareTo(right[index])
            index++
        }
        if (result != 0) result else left.size.compareTo(right.size)
    }

    private fun cell(
        row: Int,
        col: Int,
        group: Int = 0,
        token: Int = changed,
        thin: Boolean = false,
    ): MarkedRect = MarkedRect(
        startRow = row,
        startCol = col,
        endRow = row,
        endCol = col,
        group = group,
        token = token,
        thin = thin,
    )

    private fun membership(rects: List<MarkedRect>): (Int, Int, Int) -> Boolean = { row, col, group ->
        rects.any {
            it.group == group &&
                row >= it.startRow && row <= it.endRow &&
                col >= it.startCol && col <= it.endCol
        }
    }

    private fun build(rects: List<MarkedRect>, xs: IntArray = colX, ys: IntArray = rowY): MarkAreaOutline =
        MarkAreaOutline.build(xs, ys, rects, membership(rects))

    private fun sortedRuns(runs: Array<MarkContourRun>): List<List<Int>> =
        runs.map { listOf(it.x, it.y, it.width, it.height, it.token) }.sortedWith(tupleOrder)

    private fun sortedCorners(corners: Array<MarkContourCorner>): List<List<Int>> =
        corners.map { listOf(it.x, it.y, it.token) }.sortedWith(tupleOrder)

    private fun assertHorizontal(outline: MarkAreaOutline, vararg expected: List<Int>) {
        assertEquals(expected.toList().sortedWith(tupleOrder), sortedRuns(outline.horizontal), "horizontal runs")
    }

    private fun assertVertical(outline: MarkAreaOutline, vararg expected: List<Int>) {
        assertEquals(expected.toList().sortedWith(tupleOrder), sortedRuns(outline.vertical), "vertical runs")
    }

    private fun assertCorners(outline: MarkAreaOutline, vararg expected: List<Int>) {
        assertEquals(expected.toList().sortedWith(tupleOrder), sortedCorners(outline.corners), "corners")
    }

    @Test
    fun `empty rects return the shared empty outline`() {
        val outline = MarkAreaOutline.build(colX, rowY, emptyList()) { _, _, _ -> false }
        assertSame(MarkAreaOutline.EMPTY, outline)
        assertTrue(outline.horizontal.isEmpty() && outline.vertical.isEmpty() && outline.corners.isEmpty())
    }

    @Test
    fun `single cell gets four centred thick runs and four corner pixels`() {
        val outline = build(listOf(cell(1, 1)))

        assertHorizontal(outline, listOf(10, 19, 10, 2, changed), listOf(10, 39, 10, 2, changed))
        assertVertical(outline, listOf(9, 20, 2, 20, changed), listOf(19, 20, 2, 20, changed))
        assertCorners(
            outline,
            listOf(9, 19, changed),
            listOf(20, 19, changed),
            listOf(9, 40, changed),
            listOf(20, 40, changed),
        )
    }

    @Test
    fun `horizontally adjacent cells of one group share one contour`() {
        val outline = build(listOf(cell(1, 1), cell(1, 2)))

        assertHorizontal(outline, listOf(10, 19, 20, 2, changed), listOf(10, 39, 20, 2, changed))
        assertVertical(outline, listOf(9, 20, 2, 20, changed), listOf(29, 20, 2, 20, changed))
        assertCorners(
            outline,
            listOf(9, 19, changed),
            listOf(30, 19, changed),
            listOf(9, 40, changed),
            listOf(30, 40, changed),
        )
    }

    @Test
    fun `vertically adjacent cells of one group share one contour`() {
        val outline = build(listOf(cell(1, 1), cell(2, 1)))

        assertHorizontal(outline, listOf(10, 19, 10, 2, changed), listOf(10, 58, 10, 2, changed))
        assertVertical(outline, listOf(9, 20, 2, 40, changed), listOf(19, 20, 2, 40, changed))
        assertCorners(
            outline,
            listOf(9, 19, changed),
            listOf(20, 19, changed),
        )
    }

    @Test
    fun `adjacent cells with different tokens keep one contour split by colour`() {
        val outline = build(listOf(cell(1, 1, token = changed), cell(1, 2, token = added)))

        assertHorizontal(
            outline,
            listOf(10, 19, 10, 2, changed),
            listOf(20, 19, 10, 2, added),
            listOf(10, 39, 10, 2, changed),
            listOf(20, 39, 10, 2, added),
        )
        assertVertical(outline, listOf(9, 20, 2, 20, changed), listOf(29, 20, 2, 20, added))
        assertCorners(
            outline,
            listOf(9, 19, changed),
            listOf(30, 19, added),
            listOf(9, 40, changed),
            listOf(30, 40, added),
        )
    }

    @Test
    fun `diagonal cells stay two areas with no corner at their common vertex`() {
        val outline = build(listOf(cell(1, 1), cell(2, 2)))

        assertHorizontal(
            outline,
            listOf(10, 19, 10, 2, changed),
            listOf(10, 39, 20, 2, changed),
            listOf(20, 58, 10, 2, changed),
        )
        assertVertical(
            outline,
            listOf(9, 20, 2, 20, changed),
            listOf(19, 20, 2, 40, changed),
            listOf(29, 40, 2, 20, changed),
        )
        assertCorners(
            outline,
            listOf(9, 19, changed),
            listOf(20, 19, changed),
            listOf(30, 39, changed),
            listOf(9, 40, changed),
        )
    }

    @Test
    fun `merge conflict and resolved contours sit side by side on the shared line`() {
        val outline = build(
            listOf(
                cell(1, 1, group = resolved, token = resolved, thin = true),
                cell(1, 2, group = conflict, token = conflict),
            )
        )

        assertHorizontal(
            outline,
            listOf(10, 20, 10, 1, resolved),
            listOf(20, 19, 10, 2, conflict),
            listOf(10, 39, 10, 1, resolved),
            listOf(20, 39, 10, 2, conflict),
        )
        assertVertical(
            outline,
            listOf(10, 20, 1, 20, resolved),
            listOf(19, 20, 1, 20, resolved),
            listOf(19, 20, 2, 20, conflict),
            listOf(29, 20, 2, 20, conflict),
        )
        assertCorners(
            outline,
            listOf(19, 19, conflict),
            listOf(30, 19, conflict),
            listOf(19, 40, conflict),
            listOf(30, 40, conflict),
        )

        // At equal (x, y) the larger token comes first, so CONFLICT is painted later, on top.
        val ordered = outline.vertical.map { listOf(it.x, it.y, it.width, it.height, it.token) }
        val resolvedIndex = ordered.indexOf(listOf(19, 20, 1, 20, resolved))
        val conflictIndex = ordered.indexOf(listOf(19, 20, 2, 20, conflict))
        assertTrue(resolvedIndex in 0 until conflictIndex, "expected RESOLVED before CONFLICT: $ordered")
    }

    @Test
    fun `single resolved cell gets one pixel inner contour without corners`() {
        val outline = build(listOf(cell(1, 1, group = resolved, token = resolved, thin = true)))

        assertHorizontal(outline, listOf(10, 20, 10, 1, resolved), listOf(10, 39, 10, 1, resolved))
        assertVertical(outline, listOf(10, 20, 1, 20, resolved), listOf(19, 20, 1, 20, resolved))
        assertCorners(outline)
    }

    @Test
    fun `top left edge cell pushes its left and top bands inside the sheet`() {
        val outline = build(listOf(cell(0, 0)))

        assertHorizontal(outline, listOf(0, 0, 10, 2, changed), listOf(0, 19, 10, 2, changed))
        assertVertical(outline, listOf(0, 0, 2, 20, changed), listOf(9, 0, 2, 20, changed))
        assertCorners(outline, listOf(10, 20, changed))
    }

    @Test
    fun `bottom right edge cell pushes its right and bottom bands inside the sheet`() {
        val outline = build(listOf(cell(2, 3)))

        assertHorizontal(outline, listOf(30, 39, 10, 2, changed), listOf(30, 58, 10, 2, changed))
        assertVertical(outline, listOf(29, 40, 2, 20, changed), listOf(38, 40, 2, 20, changed))
        assertCorners(outline, listOf(29, 39, changed))
    }

    @Test
    fun `one pixel sheet shrinks the band to one pixel and drops corners`() {
        val outline = build(
            listOf(cell(0, 0)),
            xs = intArrayOf(0, 1),
            ys = intArrayOf(0, 1),
        )

        assertTrue(outline.horizontal.isNotEmpty())
        assertTrue(outline.horizontal.all { it.width == 1 && it.height == 1 && it.x == 0 && it.y == 0 })
        assertTrue(outline.vertical.isNotEmpty())
        assertTrue(outline.vertical.all { it.width == 1 && it.height == 1 && it.x == 0 && it.y == 0 })
        assertCorners(outline)
    }

    @Test
    fun `hidden column keeps no zero width runs and does not split the band`() {
        val outline = build(
            listOf(
                MarkedRect(
                    startRow = 0, startCol = 0, endRow = 0, endCol = 2,
                    group = 0, token = changed, thin = false,
                )
            ),
            xs = intArrayOf(0, 10, 10, 20),
            ys = intArrayOf(0, 20),
        )

        assertTrue(outline.horizontal.all { it.width > 0 && it.height > 0 })
        assertTrue(outline.vertical.all { it.width > 0 && it.height > 0 })
        assertHorizontal(outline, listOf(0, 0, 20, 2, changed), listOf(0, 18, 20, 2, changed))
        assertVertical(outline, listOf(0, 0, 2, 20, changed), listOf(18, 0, 2, 20, changed))
        assertCorners(outline)
    }

    @Test
    fun `hidden row keeps no zero height runs and does not split the band`() {
        val outline = build(
            listOf(
                MarkedRect(
                    startRow = 0, startCol = 0, endRow = 2, endCol = 0,
                    group = 0, token = changed, thin = false,
                )
            ),
            xs = intArrayOf(0, 10, 20),
            ys = intArrayOf(0, 20, 20, 40),
        )

        assertTrue(outline.horizontal.all { it.width > 0 && it.height > 0 })
        assertTrue(outline.vertical.all { it.width > 0 && it.height > 0 })
        assertHorizontal(outline, listOf(0, 0, 10, 2, changed), listOf(0, 38, 10, 2, changed))
        assertVertical(outline, listOf(0, 0, 2, 40, changed), listOf(9, 0, 2, 40, changed))
        assertCorners(outline)
    }

    @Test
    fun `neighbours outside the sheet never reach the same-group predicate`() {
        val rowCount = rowY.size - 1
        val colCount = colX.size - 1
        val rects = listOf(cell(0, 0), cell(2, 3))
        val strict: (Int, Int, Int) -> Boolean = { row, col, _ ->
            assertTrue(
                row in 0 until rowCount && col in 0 until colCount,
                "sameGroup called for a cell outside the sheet: ($row, $col)",
            )
            false
        }
        val outline = MarkAreaOutline.build(colX, rowY, rects, strict)

        assertCorners(outline, listOf(10, 20, changed), listOf(29, 39, changed))
    }

    @Test
    fun `areas match four-connected components of the marked cells`() {
        // Same rule as DiffNavigation.changeBlocks: 4-connected marked cells form one area.
        val cells = listOf(
            0 to 0, 1 to 0, 2 to 0, 2 to 1,
            0 to 2, 1 to 2,
        ).toSet()
        val rects = cells.map { cell(it.first, it.second) }
        val outline = build(rects)

        fun hasSharedEdgeContour(first: Pair<Int, Int>, second: Pair<Int, Int>): Boolean {
            if (first.first == second.first) {
                val leftCol = minOf(first.second, second.second)
                val rightCol = maxOf(first.second, second.second)
                val lineX = colX[rightCol]
                val y0 = rowY[first.first]
                val y1 = rowY[first.first + 1]
                return outline.vertical.any {
                    it.x <= lineX - 1 && it.x + it.width >= lineX + 1 && it.y < y1 && it.y + it.height > y0
                }
            }
            val topRow = minOf(first.first, second.first)
            val bottomRow = maxOf(first.first, second.first)
            val lineY = rowY[bottomRow]
            val x0 = colX[first.second]
            val x1 = colX[first.second + 1]
            return outline.horizontal.any {
                it.y <= lineY - 1 && it.y + it.height >= lineY + 1 && it.x < x1 && it.x + it.width > x0
            }
        }

        fun neighbours(cell: Pair<Int, Int>): List<Pair<Int, Int>> = listOf(
            cell.first - 1 to cell.second,
            cell.first + 1 to cell.second,
            cell.first to cell.second - 1,
            cell.first to cell.second + 1,
        )

        fun components(connected: (Pair<Int, Int>, Pair<Int, Int>) -> Boolean): Int {
            val seen = HashSet<Pair<Int, Int>>()
            var count = 0
            for (start in cells) {
                if (!seen.add(start)) continue
                count++
                val queue = ArrayDeque<Pair<Int, Int>>()
                queue.add(start)
                while (queue.isNotEmpty()) {
                    val current = queue.removeFirst()
                    for (next in neighbours(current)) {
                        if (next in cells && next !in seen && connected(current, next)) {
                            seen.add(next)
                            queue.add(next)
                        }
                    }
                }
            }
            return count
        }

        val naive = components { first, second -> true }
        assertEquals(2, naive)
        assertEquals(naive, components { first, second -> !hasSharedEdgeContour(first, second) })

        for (cell in cells) {
            for (next in listOf(cell.first to cell.second + 1, cell.first + 1 to cell.second)) {
                if (next in cells) {
                    assertTrue(!hasSharedEdgeContour(cell, next), "unexpected contour between $cell and $next")
                }
            }
        }
    }
}
