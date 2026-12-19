package org.cprime.xlsviewer.ui

/** Thickness of a mark-area contour band in screen pixels at every zoom level. */
internal const val MARK_CONTOUR_WIDTH = 2

/** Thickness of the inner contour of a resolved merge conflict in screen pixels. */
internal const val MARK_CONTOUR_THIN_WIDTH = 1

/**
 * A marked rectangle in aligned cell coordinates (a single cell or a merged region):
 * [group] decides connectivity, [token] is the mark ordinal (paint colour),
 * [thin] selects the 1px inner contour instead of the 2px centred band.
 */
internal class MarkedRect(
    val startRow: Int,
    val startCol: Int,
    val endRow: Int,
    val endCol: Int,
    val group: Int,
    val token: Int,
    val thin: Boolean,
)

/** One straight contour stroke: the exact fillRect rectangle and the mark token of its owner. */
internal class MarkContourRun(val x: Int, val y: Int, val width: Int, val height: Int, val token: Int)

/** One 1x1 corner filler pixel of a 2px contour turning at (x, y). */
internal class MarkContourCorner(val x: Int, val y: Int, val token: Int)

/**
 * Pixel geometry of the contours of 4-connected marked areas, built once per model and zoom.
 *
 * Cell `(r, c)` spans pixels `[colX[c], colX[c + 1])` x `[rowY[r], rowY[r + 1])`. A thick
 * contour side on the grid line `y` is the 2px band `[y - 1, y]` (on a vertical line `x` the
 * columns `[x - 1, x]`); at the sheet edge the band is pushed inside the sheet so the last row
 * is `totalHeight - 1` (likewise for columns), and a 1px sheet keeps a 1px band. A thin contour
 * is the inner half of that band: top on `y`, bottom on `y - 1`, left on `x`, right on `x - 1`.
 *
 * A side is contoured only when the neighbour cell is not in the same group; a neighbour
 * outside the sheet counts as "not in the group" without consulting the `sameGroup` predicate
 * passed to [build].
 *
 * A 2px contour turning at a lattice vertex `(px, py)` leaves one pixel of the vertex 2x2 block
 * uncovered; it becomes a [MarkContourCorner] named by the two incident edges extending from
 * the vertex: right + down -> `(px - 1, py - 1)`, left + down -> `(px, py - 1)`,
 * left + up -> `(px, py)`, right + up -> `(px - 1, py)`. Straight, T and cross vertices leave
 * no gap and produce no corner; only thick sides take part. The corner takes the colour token
 * of the incident vertical side (else the horizontal one), and corners outside the sheet are
 * dropped because the edge bands already meet there.
 *
 * [horizontal] is sorted by `(y asc, x asc, token desc)`, [vertical] by
 * `(x asc, y asc, token desc)` and [corners] by `(y asc, x asc, token desc)`. At equal
 * coordinates a larger token comes first, so the smaller ordinal (merge `CONFLICT` over
 * `RESOLVED`) is painted last, on top.
 */
internal class MarkAreaOutline private constructor(
    val horizontal: Array<MarkContourRun>,
    val vertical: Array<MarkContourRun>,
    val corners: Array<MarkContourCorner>,
) {
    companion object {
        /** Shared empty outline: no runs, no corners. */
        val EMPTY: MarkAreaOutline = MarkAreaOutline(emptyArray(), emptyArray(), emptyArray())

        /**
         * Contours of the 4-connected same-group areas of [rects] in grid pixels.
         * [colX]/[rowY] are prefix sums (size colCount+1 / rowCount+1); a neighbour outside the
         * sheet counts as "not in the group" without calling [sameGroup]. Neighbours inside one
         * [MarkedRect] are never tested - a region is one rectangle. Returns the shared [EMPTY]
         * when [rects] is empty or the sheet has no positive pixel extent; otherwise a fresh
         * outline, which may still carry no runs when no rect contributes a pixel span.
         */
        fun build(
            colX: IntArray,
            rowY: IntArray,
            rects: List<MarkedRect>,
            sameGroup: (row: Int, col: Int, group: Int) -> Boolean,
        ): MarkAreaOutline {
            if (rects.isEmpty()) return EMPTY
            val rowCount = rowY.size - 1
            val colCount = colX.size - 1
            if (rowCount <= 0 || colCount <= 0) return EMPTY
            val totalWidth = colX[colCount]
            val totalHeight = rowY[rowCount]
            if (totalWidth <= 0 || totalHeight <= 0) return EMPTY

            val horizontalRaw = ArrayList<Segment>()
            val verticalRaw = ArrayList<Segment>()
            for (rect in rects) {
                val thin = rect.thin
                val token = rect.token
                val group = rect.group

                val topLine = rowY[rect.startRow]
                for (col in rect.startCol..rect.endCol) {
                    if (rect.startRow - 1 < 0 || !sameGroup(rect.startRow - 1, col, group)) {
                        addSegment(horizontalRaw, topLine, colX[col], colX[col + 1], token, thin, 0)
                    }
                }

                val bottomLine = rowY[rect.endRow + 1]
                for (col in rect.startCol..rect.endCol) {
                    if (rect.endRow + 1 >= rowCount || !sameGroup(rect.endRow + 1, col, group)) {
                        addSegment(horizontalRaw, bottomLine, colX[col], colX[col + 1], token, thin, -1)
                    }
                }

                val leftLine = colX[rect.startCol]
                for (row in rect.startRow..rect.endRow) {
                    if (rect.startCol - 1 < 0 || !sameGroup(row, rect.startCol - 1, group)) {
                        addSegment(verticalRaw, leftLine, rowY[row], rowY[row + 1], token, thin, 0)
                    }
                }

                val rightLine = colX[rect.endCol + 1]
                for (row in rect.startRow..rect.endRow) {
                    if (rect.endCol + 1 >= colCount || !sameGroup(row, rect.endCol + 1, group)) {
                        addSegment(verticalRaw, rightLine, rowY[row], rowY[row + 1], token, thin, -1)
                    }
                }
            }

            val horizontalMerged = mergeSegments(horizontalRaw)
            val verticalMerged = mergeSegments(verticalRaw)
            val thickHorizontal = horizontalMerged.filter { !it.thin }.sortedWith(SEGMENT_ORDER)
            val thickVertical = verticalMerged.filter { !it.thin }.sortedWith(SEGMENT_ORDER)

            val cornerList = ArrayList<MarkContourCorner>()
            if (thickHorizontal.isNotEmpty() && thickVertical.isNotEmpty()) {
                val horizontalCoverage = coverageOf(thickHorizontal)
                val verticalCoverage = coverageOf(thickVertical)
                val vertices = collectVertices(horizontalCoverage, verticalCoverage)
                for (key in vertices) {
                    val px = (key and 0xFFFF_FFFFL).toInt()
                    val py = (key ushr 32).toInt()
                    val h = directionsAt(horizontalCoverage, py, px)
                    if (h == 0) continue
                    val v = directionsAt(verticalCoverage, px, py)
                    if (v == 0) continue
                    val leftH = h and DIR_BEFORE != 0
                    val rightH = h and DIR_AFTER != 0
                    val upV = v and DIR_BEFORE != 0
                    val downV = v and DIR_AFTER != 0
                    if (leftH == rightH || upV == downV) continue

                    var token = segmentToken(thickVertical, px, py, after = downV)
                    if (token < 0) token = segmentToken(thickHorizontal, py, px, after = rightH)
                    if (token < 0) continue

                    val cornerX = if (rightH) px - 1 else px
                    val cornerY = if (downV) py - 1 else py
                    if (cornerX in 0 until totalWidth && cornerY in 0 until totalHeight) {
                        cornerList.add(MarkContourCorner(cornerX, cornerY, token))
                    }
                }
            }

            val horizontalRuns = horizontalRuns(horizontalMerged, totalHeight)
            val verticalRuns = verticalRuns(verticalMerged, totalWidth)
            cornerList.sortWith(CORNER_ORDER)
            return MarkAreaOutline(horizontalRuns, verticalRuns, cornerList.toTypedArray())
        }
    }
}

private const val DIR_BEFORE = 1
private const val DIR_AFTER = 2

private class Segment(
    val line: Int,
    val start: Int,
    val end: Int,
    val token: Int,
    val thin: Boolean,
    val offset: Int,
)

private class Coverage(val line: Int, val start: Int, val end: Int)

private val SEGMENT_ORDER: Comparator<Segment> = compareBy<Segment> { it.line }
    .thenBy { it.start }
    .thenBy { it.token }

private val MERGE_ORDER: Comparator<Segment> = compareBy<Segment> { it.line }
    .thenBy { it.token }
    .thenBy { it.thin }
    .thenBy { it.offset }
    .thenBy { it.start }

private val HORIZONTAL_ORDER: Comparator<MarkContourRun> = compareBy<MarkContourRun> { it.y }
    .thenBy { it.x }
    .thenByDescending { it.token }

private val VERTICAL_ORDER: Comparator<MarkContourRun> = compareBy<MarkContourRun> { it.x }
    .thenBy { it.y }
    .thenByDescending { it.token }

private val CORNER_ORDER: Comparator<MarkContourCorner> = compareBy<MarkContourCorner> { it.y }
    .thenBy { it.x }
    .thenByDescending { it.token }

private fun addSegment(
    list: MutableList<Segment>,
    line: Int,
    start: Int,
    end: Int,
    token: Int,
    thin: Boolean,
    offset: Int,
) {
    if (start >= end) return
    list.add(Segment(line, start, end, token, thin, if (thin) offset else 0))
}

private fun mergeSegments(raw: List<Segment>): List<Segment> {
    if (raw.isEmpty()) return emptyList()
    val sorted = raw.sortedWith(MERGE_ORDER)
    val merged = ArrayList<Segment>(sorted.size)
    var line = sorted[0].line
    var token = sorted[0].token
    var thin = sorted[0].thin
    var offset = sorted[0].offset
    var start = sorted[0].start
    var end = sorted[0].end
    for (index in 1 until sorted.size) {
        val next = sorted[index]
        if (next.line == line && next.token == token && next.thin == thin &&
            next.offset == offset && next.start <= end
        ) {
            if (next.end > end) end = next.end
        } else {
            merged.add(Segment(line, start, end, token, thin, offset))
            line = next.line
            token = next.token
            thin = next.thin
            offset = next.offset
            start = next.start
            end = next.end
        }
    }
    merged.add(Segment(line, start, end, token, thin, offset))
    return merged
}

private fun coverageOf(segments: List<Segment>): List<Coverage> {
    if (segments.isEmpty()) return emptyList()
    val sorted = segments.sortedWith(
        compareBy<Segment> { it.line }.thenBy { it.start }.thenBy { it.end }
    )
    val result = ArrayList<Coverage>(sorted.size)
    var line = sorted[0].line
    var start = sorted[0].start
    var end = sorted[0].end
    for (index in 1 until sorted.size) {
        val next = sorted[index]
        if (next.line == line && next.start <= end) {
            if (next.end > end) end = next.end
        } else {
            result.add(Coverage(line, start, end))
            line = next.line
            start = next.start
            end = next.end
        }
    }
    result.add(Coverage(line, start, end))
    return result
}

private fun collectVertices(horizontal: List<Coverage>, vertical: List<Coverage>): LongArray {
    val keys = ArrayList<Long>(horizontal.size * 2 + vertical.size * 2)
    for (coverage in horizontal) {
        keys.add(vertexKey(coverage.start, coverage.line))
        keys.add(vertexKey(coverage.end, coverage.line))
    }
    for (coverage in vertical) {
        keys.add(vertexKey(coverage.line, coverage.start))
        keys.add(vertexKey(coverage.line, coverage.end))
    }
    val vertices = keys.toLongArray()
    vertices.sort()
    var unique = 0
    for (index in vertices.indices) {
        if (index == 0 || vertices[index] != vertices[index - 1]) vertices[unique++] = vertices[index]
    }
    return if (unique == vertices.size) vertices else vertices.copyOf(unique)
}

private fun vertexKey(x: Int, y: Int): Long = (y.toLong() shl 32) or (x.toLong() and 0xFFFF_FFFFL)

private fun directionsAt(coverage: List<Coverage>, line: Int, point: Int): Int {
    val found = coverageAt(coverage, line, point) ?: return 0
    var directions = 0
    if (found.start < point && found.end >= point) directions = directions or DIR_BEFORE
    if (found.start <= point && found.end > point) directions = directions or DIR_AFTER
    return directions
}

private fun coverageAt(coverage: List<Coverage>, line: Int, point: Int): Coverage? {
    var low = 0
    var high = coverage.size - 1
    var index = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        val candidate = coverage[mid]
        if (candidate.line < line || (candidate.line == line && candidate.start <= point)) {
            index = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    if (index < 0) return null
    val found = coverage[index]
    return if (found.line == line) found else null
}

private fun segmentToken(segments: List<Segment>, line: Int, point: Int, after: Boolean): Int {
    val maxStart = if (after) point else point - 1
    var low = 0
    var high = segments.size - 1
    var index = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        val candidate = segments[mid]
        if (candidate.line < line || (candidate.line == line && candidate.start <= maxStart)) {
            index = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    if (index < 0) return -1
    val found = segments[index]
    if (found.line != line) return -1
    val covers = if (after) found.end > point else found.end >= point
    return if (covers) found.token else -1
}

private fun bandStart(line: Int, total: Int): Int = when {
    line <= 0 -> 0
    line >= total -> maxOf(0, total - MARK_CONTOUR_WIDTH)
    else -> line - 1
}

private fun bandSize(line: Int, total: Int): Int {
    if (total <= 0) return 0
    val start = bandStart(line, total)
    val nominalEnd = when {
        line <= 0 -> MARK_CONTOUR_WIDTH
        line >= total -> total
        else -> line + 1
    }
    return (minOf(nominalEnd, total) - start).coerceAtLeast(0)
}

private fun horizontalRuns(segments: List<Segment>, totalHeight: Int): Array<MarkContourRun> {
    if (segments.isEmpty()) return emptyArray()
    val runs = ArrayList<MarkContourRun>(segments.size)
    for (segment in segments) {
        val width = segment.end - segment.start
        if (width <= 0) continue
        if (segment.thin) {
            val y = segment.line + segment.offset
            if (y < 0 || y >= totalHeight) continue
            runs.add(MarkContourRun(segment.start, y, width, MARK_CONTOUR_THIN_WIDTH, segment.token))
        } else {
            val height = bandSize(segment.line, totalHeight)
            if (height <= 0) continue
            runs.add(MarkContourRun(segment.start, bandStart(segment.line, totalHeight), width, height, segment.token))
        }
    }
    runs.sortWith(HORIZONTAL_ORDER)
    return runs.toTypedArray()
}

private fun verticalRuns(segments: List<Segment>, totalWidth: Int): Array<MarkContourRun> {
    if (segments.isEmpty()) return emptyArray()
    val runs = ArrayList<MarkContourRun>(segments.size)
    for (segment in segments) {
        val height = segment.end - segment.start
        if (height <= 0) continue
        if (segment.thin) {
            val x = segment.line + segment.offset
            if (x < 0 || x >= totalWidth) continue
            runs.add(MarkContourRun(x, segment.start, MARK_CONTOUR_THIN_WIDTH, height, segment.token))
        } else {
            val width = bandSize(segment.line, totalWidth)
            if (width <= 0) continue
            runs.add(MarkContourRun(bandStart(segment.line, totalWidth), segment.start, width, height, segment.token))
        }
    }
    runs.sortWith(VERTICAL_ORDER)
    return runs.toTypedArray()
}
