package org.cprime.xlsviewer.merge

import org.cprime.xlsviewer.model.CellModel
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.DiffMark
import org.cprime.xlsviewer.model.FontModel
import org.cprime.xlsviewer.model.RowModel
import org.cprime.xlsviewer.model.SheetDiffMarks
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.StyleTable
import org.cprime.xlsviewer.model.XlsDocument

/** Which source pane of the three-way merge view a model is built for. */
enum class MergeSide { BASE, OURS, THEIRS }

/**
 * Builds the synthetic "merged" sheet model rendered by the merge preview, from a
 * [MergedSheet] produced by [MergeEngine]. Mirrors [org.cprime.xlsviewer.diff.DiffSides]: the
 * geometry is stored in *aligned* coordinates, so a row (or column) at result position `rowPos`
 * holds the physical lines of the three sides and every array is indexed by that position.
 *
 * Aligned coordinates are the single source of truth: [MergedSheet.cells] is already keyed by
 * [CellRange.keyOf] of the aligned row/column positions (dropped lines included), so a conflict
 * resolved through the grid selection needs no index recomputation. The result is a pure value:
 * it never touches [org.cprime.xlsviewer.diff.DiffSides], the diff viewer or the writer.
 *
 * The preview is not a pixel-exact copy of the written file. A merged sheet shows ours' formatting
 * with theirs' values and number formats, and an inserted *line* is shown without styles, as
 * [MergeWriter] leaves it. An inserted *sheet* is the one exception: the preview paints it with
 * theirs' full formatting so the user can see what was added, but [MergeWriter] recreates an
 * inserted sheet from values and number formats only - its font, fill and borders are not carried
 * over (the values-only rule a diff uses to restore a deleted sheet, and the "formatting comes from
 * ours" contract). That mismatch is a deliberate visual simplification of the preview, not a bug
 * in the writer.
 *
 * [buildSide] builds the model of one read-only source pane from the same [MergedSheet]: the
 * aligned geometry, the side's own cells at the aligned positions and placeholders where that
 * side has no line. A sheet whose lines are ours-only - a dropped sheet, an ours-only leftover -
 * anchors no base line, so the base pane renders it as placeholders throughout.
 */
object MergeSides {
    private const val DEFAULT_ROW_HEIGHT = 17f
    private const val DEFAULT_COL_WIDTH = 64f

    /**
     * Builds the preview model of one [sheet]. [ours] and [theirs] are the parsed sides the
     * alignment refers to; a sheet only reads the side its kind needs (an inserted sheet reads
     * theirs, a merged or dropped sheet reads ours).
     */
    fun build(sheet: MergedSheet, ours: XlsDocument, theirs: XlsDocument): SheetModel {
        val oursSheet = sheet.oursIndex?.let { ours.sheets.getOrNull(it) }
        val theirsSheet = sheet.theirsIndex?.let { theirs.sheets.getOrNull(it) }
        val rowCount = sheet.rows.size
        val colCount = sheet.cols.size
        if (rowCount == 0 || colCount == 0) return emptyModel(sheet)

        val geometry = geometryOf(sheet, oursSheet, theirsSheet)
        val rowHeights = geometry.rowHeights
        val colWidths = geometry.colWidths
        val hiddenRows = geometry.hiddenRows
        val hiddenCols = geometry.hiddenCols

        val rows = arrayOfNulls<RowModel>(rowCount)
        for (rowPos in 0 until rowCount) {
            val rowLine = sheet.rows[rowPos]
            if (rowLine is DroppedLine) continue
            val cells = arrayOfNulls<CellModel>(colCount)
            var any = false
            for (colPos in 0 until colCount) {
                val colLine = sheet.cols[colPos]
                if (colLine is DroppedLine) continue
                val shown: CellModel?
                val styleId: Int
                if (sheet.kind == MergedSheet.Kind.INSERTED) {
                    // The whole sheet is theirs: keep its cells (and style ids) as they are.
                    val theirsCell = lineCell(theirsSheet, rowLine.theirs, colLine.theirs)
                    shown = theirsCell
                    styleId = theirsCell?.styleId ?: 0
                } else {
                    val decision = sheet.cells[CellRange.keyOf(rowPos, colPos)]
                    val oursCell = lineCell(oursSheet, rowLine.ours, colLine.ours)
                    // A decision carries the merged value (theirs for AUTO_THEIRS, ours until a
                    // conflict is resolved); without one the two sides agree, so ours shows. An
                    // inserted line has no ours line, so its value comes from theirs.
                    shown = decision?.resolvedCell()
                        ?: if (rowLine is InsertedLine) {
                            lineCell(theirsSheet, rowLine.theirs, colLine.theirs)
                        } else {
                            oursCell
                        }
                    // Formatting of the result is always ours; an inserted line is written without
                    // styles by MergeWriter, so the preview keeps it style-less too.
                    styleId = if (rowLine is InsertedLine || colLine is InsertedLine) {
                        0
                    } else {
                        oursCell?.styleId ?: 0
                    }
                }
                if (shown == null) continue
                cells[colPos] = CellModel(
                    row = rowPos,
                    col = colPos,
                    kind = shown.kind,
                    text = shown.text,
                    styleId = styleId,
                    formula = shown.formula,
                )
                any = true
            }
            if (any) {
                rows[rowPos] = RowModel(rowPos, rowHeights[rowPos], hiddenRows[rowPos], cells)
            }
        }

        val merged = if (sheet.kind == MergedSheet.Kind.MERGED && oursSheet != null) {
            // The result keeps a region only when every line it spans exists on both sides.
            mapRegions(
                oursSheet,
                sheet,
                rowIndex = { (it as? KeptLine)?.takeIf { kept -> kept.theirs != null }?.ours },
                colIndex = { (it as? KeptLine)?.takeIf { kept -> kept.theirs != null }?.ours },
            )
        } else {
            emptyList()
        }

        val styles = when (sheet.kind) {
            MergedSheet.Kind.INSERTED -> theirsSheet?.styles ?: oursSheet?.styles ?: defaultStyles()
            else -> oursSheet?.styles ?: theirsSheet?.styles ?: defaultStyles()
        }

        val rowMarks: Array<DiffMark?> = when (sheet.kind) {
            MergedSheet.Kind.DROPPED -> Array(rowCount) { DiffMark.DELETED }
            else -> Array(rowCount) { if (sheet.rows[it] is InsertedLine) DiffMark.ADDED else null }
        }
        val colMarks: Array<DiffMark?> = when (sheet.kind) {
            MergedSheet.Kind.DROPPED -> Array(colCount) { DiffMark.DELETED }
            else -> Array(colCount) { if (sheet.cols[it] is InsertedLine) DiffMark.ADDED else null }
        }
        val displayRows = IntArray(rowCount) { index ->
            when (val line = sheet.rows[index]) {
                is DroppedLine -> 0
                is KeptLine -> line.ours + 1
                is InsertedLine -> line.theirs + 1
            }
        }
        val displayCols = IntArray(colCount) { index ->
            when (val line = sheet.cols[index]) {
                is DroppedLine -> -1
                is KeptLine -> line.ours
                is InsertedLine -> line.theirs
            }
        }
        val mergeConflicts = sheet.cells
            .filterValues { it.isConflict }
            .mapValues { !it.value.isResolved }

        val marks = SheetDiffMarks(
            rowMarks = rowMarks,
            colMarks = colMarks,
            changedCells = emptyMap(),
            placeholderRows = BooleanArray(rowCount) { sheet.rows[it] is DroppedLine },
            placeholderCols = BooleanArray(colCount) { sheet.cols[it] is DroppedLine },
            displayRows = displayRows,
            displayCols = displayCols,
            collapsedRows = BooleanArray(rowCount),
            collapsedCols = BooleanArray(colCount),
            mergeConflicts = mergeConflicts,
        )

        return SheetModel(
            index = sheet.oursIndex ?: sheet.theirsIndex ?: 0,
            name = sheet.name,
            hidden = false,
            tabColor = null,
            rowCount = rowCount,
            colCount = colCount,
            rows = rows,
            rowHeights = rowHeights,
            colWidths = colWidths,
            hiddenRows = hiddenRows,
            hiddenCols = hiddenCols,
            merged = merged,
            freezeRows = 0,
            freezeCols = 0,
            showGridlines = oursSheet?.showGridlines ?: theirsSheet?.showGridlines ?: true,
            rtl = oursSheet?.rtl ?: theirsSheet?.rtl ?: false,
            styles = styles,
            usedRows = rowCount,
            usedCols = colCount,
            diff = marks,
        )
    }

    /**
     * Aligned model of one read-only source pane: the same aligned geometry as [build] (identical
     * row heights, column widths and hidden flags, so all four grids line up), the cells of [side]
     * at their aligned positions, placeholders where that side has no line, and the side's own
     * style table and merged regions. No merge/diff marks: sources show their own content, every
     * judgement lives in the result model only. A sheet whose lines are ours-only (a dropped
     * sheet, an ours-only leftover) carries no base anchor, so the [MergeSide.BASE] pane renders
     * it as placeholders throughout.
     *
     * @return a 1x1 empty model when [side] is [MergeSide.BASE] and [base] is null.
     */
    fun buildSide(
        sheet: MergedSheet,
        side: MergeSide,
        ours: XlsDocument,
        theirs: XlsDocument,
        base: XlsDocument?,
    ): SheetModel {
        if (side == MergeSide.BASE && base == null) return emptyModel(sheet)
        val rowCount = sheet.rows.size
        val colCount = sheet.cols.size
        if (rowCount == 0 || colCount == 0) return emptyModel(sheet)

        // The physical line of [side] at an aligned position, null when the side has no line:
        // such a position is a placeholder on this pane.
        val sideIndex: (LineEntry) -> Int? = { line ->
            when (side) {
                MergeSide.BASE -> line.base
                MergeSide.OURS -> line.ours
                MergeSide.THEIRS -> line.theirs
            }
        }
        val oursSheet = sheet.oursIndex?.let { ours.sheets.getOrNull(it) }
        val theirsSheet = sheet.theirsIndex?.let { theirs.sheets.getOrNull(it) }
        val sideSheet = when (side) {
            MergeSide.BASE -> sheet.baseIndex?.let { base?.sheets?.getOrNull(it) }
            MergeSide.OURS -> oursSheet
            MergeSide.THEIRS -> theirsSheet
        }

        val geometry = geometryOf(sheet, oursSheet, theirsSheet)

        val rows = arrayOfNulls<RowModel>(rowCount)
        for (rowPos in 0 until rowCount) {
            val srcRow = sideIndex(sheet.rows[rowPos]) ?: continue
            val cells = arrayOfNulls<CellModel>(colCount)
            var any = false
            for (colPos in 0 until colCount) {
                val srcCol = sideIndex(sheet.cols[colPos]) ?: continue
                // The side's own cells with the side's own style ids: the pane shows the real
                // formatting of that side against the side's style table.
                val cell = lineCell(sideSheet, srcRow, srcCol) ?: continue
                cells[colPos] = CellModel(
                    row = rowPos,
                    col = colPos,
                    kind = cell.kind,
                    text = cell.text,
                    styleId = cell.styleId,
                    formula = cell.formula,
                )
                any = true
            }
            if (any) {
                rows[rowPos] = RowModel(rowPos, geometry.rowHeights[rowPos], geometry.hiddenRows[rowPos], cells)
            }
        }

        val marks = SheetDiffMarks(
            rowMarks = Array<DiffMark?>(rowCount) { null },
            colMarks = Array<DiffMark?>(colCount) { null },
            changedCells = emptyMap(),
            placeholderRows = BooleanArray(rowCount) { sideIndex(sheet.rows[it]) == null },
            placeholderCols = BooleanArray(colCount) { sideIndex(sheet.cols[it]) == null },
            // The header numbers are the side's own: 1-based rows, 0-based columns, hidden
            // (0/-1) for a placeholder - the same convention [build] follows.
            displayRows = IntArray(rowCount) { sideIndex(sheet.rows[it])?.plus(1) ?: 0 },
            displayCols = IntArray(colCount) { sideIndex(sheet.cols[it]) ?: -1 },
            collapsedRows = BooleanArray(rowCount),
            collapsedCols = BooleanArray(colCount),
            mergeConflicts = emptyMap(),
        )

        return SheetModel(
            index = sheet.oursIndex ?: sheet.theirsIndex ?: 0,
            name = sheet.name,
            hidden = false,
            tabColor = null,
            rowCount = rowCount,
            colCount = colCount,
            rows = rows,
            rowHeights = geometry.rowHeights,
            colWidths = geometry.colWidths,
            hiddenRows = geometry.hiddenRows,
            hiddenCols = geometry.hiddenCols,
            merged = mapRegions(sideSheet, sheet, sideIndex, sideIndex),
            freezeRows = 0,
            freezeCols = 0,
            showGridlines = sideSheet?.showGridlines ?: oursSheet?.showGridlines ?: true,
            rtl = sideSheet?.rtl ?: oursSheet?.rtl ?: false,
            styles = sideSheet?.styles ?: defaultStyles(),
            usedRows = rowCount,
            usedCols = colCount,
            diff = marks,
        )
    }

    /** Sorted [CellRange.keyOf] anchors of every conflict on [sheet] the user has not resolved. */
    fun unresolvedConflictAnchors(sheet: MergedSheet): LongArray {
        val keys = sheet.cells.entries
            .filter { it.value.isConflict && !it.value.isResolved }
            .map { it.key }
            .toLongArray()
        keys.sort()
        return keys
    }

    /** Total number of conflicts across every sheet that are still unresolved. */
    fun unresolvedConflicts(merged: MergedWorkbook): Int =
        merged.sheets.sumOf { sheet ->
            sheet.cells.values.count { it.isConflict && !it.isResolved }
        }

    /**
     * Maps the merged regions of [source] onto aligned positions. A region survives only when
     * every line it spans is one [source] has: [rowIndex]/[colIndex] return the source's physical
     * index for a line the side has and null for a line it does not (its geometry no longer
     * matches the result).
     */
    private fun mapRegions(
        source: SheetModel?,
        sheet: MergedSheet,
        rowIndex: (LineEntry) -> Int?,
        colIndex: (LineEntry) -> Int?,
    ): List<CellRange> {
        if (source == null) return emptyList()
        val rowMap = IntArray(source.rowCount) { -1 }
        for ((pos, line) in sheet.rows.withIndex()) {
            val index = rowIndex(line) ?: continue
            if (index in rowMap.indices) rowMap[index] = pos
        }
        val colMap = IntArray(source.colCount) { -1 }
        for ((pos, line) in sheet.cols.withIndex()) {
            val index = colIndex(line) ?: continue
            if (index in colMap.indices) colMap[index] = pos
        }
        return source.merged.mapNotNull { region ->
            val startRow = rowMap.getOrNull(region.startRow) ?: return@mapNotNull null
            val endRow = rowMap.getOrNull(region.endRow) ?: return@mapNotNull null
            val startCol = colMap.getOrNull(region.startCol) ?: return@mapNotNull null
            val endCol = colMap.getOrNull(region.endCol) ?: return@mapNotNull null
            if (startRow < 0 || endRow < 0 || startCol < 0 || endCol < 0) {
                null
            } else {
                CellRange(startRow, startCol, endRow, endCol)
            }
        }
    }

    /** The aligned row heights, column widths and hidden flags every pane of the view shares. */
    private class AlignedGeometry(
        val rowHeights: FloatArray,
        val colWidths: FloatArray,
        val hiddenRows: BooleanArray,
        val hiddenCols: BooleanArray,
    )

    private fun geometryOf(
        sheet: MergedSheet,
        oursSheet: SheetModel?,
        theirsSheet: SheetModel?,
    ): AlignedGeometry {
        val rowCount = sheet.rows.size
        val colCount = sheet.cols.size
        val rowHeights = FloatArray(rowCount) { index ->
            when (val line = sheet.rows[index]) {
                is KeptLine -> oursSheet?.heightOf(line.ours) ?: DEFAULT_ROW_HEIGHT
                is InsertedLine -> theirsSheet?.heightOf(line.theirs) ?: DEFAULT_ROW_HEIGHT
                is DroppedLine -> DEFAULT_ROW_HEIGHT
            }
        }
        val colWidths = FloatArray(colCount) { index ->
            when (val line = sheet.cols[index]) {
                is KeptLine -> oursSheet?.widthOf(line.ours) ?: DEFAULT_COL_WIDTH
                is InsertedLine -> theirsSheet?.widthOf(line.theirs) ?: DEFAULT_COL_WIDTH
                is DroppedLine -> DEFAULT_COL_WIDTH
            }
        }
        val hiddenRows = BooleanArray(rowCount) { index ->
            when (val line = sheet.rows[index]) {
                is KeptLine -> oursSheet?.isHidden(line.ours) ?: false
                is InsertedLine -> theirsSheet?.isHidden(line.theirs) ?: false
                is DroppedLine -> false
            }
        }
        val hiddenCols = BooleanArray(colCount) { index ->
            when (val line = sheet.cols[index]) {
                is KeptLine -> oursSheet?.isHiddenColumn(line.ours) ?: false
                is InsertedLine -> theirsSheet?.isHiddenColumn(line.theirs) ?: false
                is DroppedLine -> false
            }
        }
        return AlignedGeometry(rowHeights, colWidths, hiddenRows, hiddenCols)
    }

    private fun lineCell(sheet: SheetModel?, row: Int?, col: Int?): CellModel? =
        if (sheet != null && row != null && col != null) sheet.cell(row, col) else null

    private fun defaultStyles(): StyleTable =
        StyleTable(emptyMap(), CellStyleModel(0, FontModel("Arial", 10f)))

    /** A 1x1 fallback for a sheet with no aligned lines, so a degenerate result never crashes. */
    private fun emptyModel(sheet: MergedSheet): SheetModel = SheetModel(
        index = sheet.oursIndex ?: sheet.theirsIndex ?: 0,
        name = sheet.name,
        hidden = false,
        tabColor = null,
        rowCount = 1,
        colCount = 1,
        rows = arrayOfNulls(1),
        rowHeights = floatArrayOf(DEFAULT_ROW_HEIGHT),
        colWidths = floatArrayOf(DEFAULT_COL_WIDTH),
        hiddenRows = BooleanArray(1),
        hiddenCols = BooleanArray(1),
        merged = emptyList(),
        freezeRows = 0,
        freezeCols = 0,
        showGridlines = true,
        rtl = false,
        styles = defaultStyles(),
        usedRows = 0,
        usedCols = 0,
        diff = SheetDiffMarks(
            rowMarks = arrayOfNulls(1),
            colMarks = arrayOfNulls(1),
            changedCells = emptyMap(),
            placeholderRows = BooleanArray(1),
            placeholderCols = BooleanArray(1),
            displayRows = intArrayOf(1),
            displayCols = intArrayOf(0),
            collapsedRows = BooleanArray(1),
            collapsedCols = BooleanArray(1),
        ),
    )
}
