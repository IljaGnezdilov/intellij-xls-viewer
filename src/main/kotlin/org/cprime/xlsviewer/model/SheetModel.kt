package org.cprime.xlsviewer.model

/**
 * Parsed, immutable snapshot of one worksheet. The geometry of the sheet is stored in
 * "model pixels" at 100% zoom; the UI multiplies it by the current zoom factor.
 */
class SheetModel(
    val index: Int,
    val name: String,
    val hidden: Boolean,
    val tabColor: Int?,
    /** Number of rows to show, at least 1. */
    val rowCount: Int,
    /** Number of columns to show, at least 1. */
    val colCount: Int,
    /** Sparse row storage, size == [rowCount]. */
    val rows: Array<RowModel?>,
    /** Row heights in model pixels at 100% zoom, size == [rowCount]. */
    val rowHeights: FloatArray,
    /** Column widths in model pixels at 100% zoom, size == [colCount]. */
    val colWidths: FloatArray,
    val hiddenRows: BooleanArray,
    val hiddenCols: BooleanArray,
    val merged: List<CellRange>,
    val freezeRows: Int,
    val freezeCols: Int,
    val showGridlines: Boolean,
    val rtl: Boolean,
    val styles: StyleTable,
    /** Number of rows that actually contain data, used for the status bar and navigation. */
    val usedRows: Int,
    val usedCols: Int,
    /**
     * Empty trailing rows/columns the editor appended to the parsed extent, so a new row/column
     * can be typed into without a structural edit. Zero for parsed models and the diff. The
     * extent is recomputed from this base and the content on every change, so clearing a value
     * or undoing it removes the appended row/column again.
     */
    val extraRows: Int = 0,
    val extraCols: Int = 0,
    /** Diff metadata, only present for synthetic models shown in the diff viewer. */
    val diff: SheetDiffMarks? = null,
    /**
     * Height in model pixels the sheet shows for an untouched row: the workbook/sheet default
     * Excel applies when a line has no size of its own. Used to reset a resized row. Synthetic
     * models (diff, merge, [empty]) keep the default constants.
     */
    val defaultRowHeightPx: Float = DEFAULT_ROW_HEIGHT,
    /**
     * Width in model pixels the sheet shows for an untouched column: the workbook/sheet default
     * Excel applies when a line has no size of its own. Used to reset a resized column. Synthetic
     * models (diff, merge, [empty]) keep the default constants.
     */
    val defaultColWidthPx: Float = DEFAULT_COL_WIDTH,
) {
    /**
     * Merged regions indexed by row. Built lazily and skipped for pathological files
     * with enormous merged areas, in which case [regionAt] falls back to a linear scan.
     */
    private val regionsByRow: Map<Int, List<CellRange>>? by lazy {
        if (merged.isEmpty()) return@lazy emptyMap()
        var entries = 0L
        for (region in merged) {
            entries += region.rowCount
            if (entries > 200_000L) return@lazy null
        }
        val map = HashMap<Int, MutableList<CellRange>>()
        for (region in merged) {
            for (row in region.startRow..region.endRow) {
                map.getOrPut(row) { ArrayList(2) }.add(region)
            }
        }
        map
    }

    fun cell(row: Int, col: Int): CellModel? {
        if (row < 0 || row >= rowCount || col < 0 || col >= colCount) return null
        return rows[row]?.cellAt(col)
    }

    /** Merged region containing the given cell, if any. */
    fun regionAt(row: Int, col: Int): CellRange? {
        if (merged.isEmpty()) return null
        val byRow = regionsByRow
        if (byRow != null) {
            val candidates = byRow[row] ?: return null
            for (candidate in candidates) {
                if (candidate.contains(row, col)) return candidate
            }
            return null
        }
        return merged.firstOrNull { it.contains(row, col) }
    }

    /** Converts a cell into the anchor of the merged region it belongs to (or the cell itself). */
    fun anchorOf(row: Int, col: Int): CellRange {
        val region = regionAt(row, col)
        if (region != null) return region
        return CellRange.single(row, col)
    }

    /**
     * True when the last displayed row holds nothing at all. The editor keeps such a row at the
     * end of every editable sheet ([padded]), so a new row can be added by typing into it
     * instead of inserting one, which would rewrite the whole workbook.
     */
    val hasTrailingBlankRow: Boolean get() = rowCount > 0 && rows[rowCount - 1] == null

    /** True when no cell reaches the last displayed column; the column counterpart of [hasTrailingBlankRow]. */
    val hasTrailingBlankCol: Boolean get() = colCount > 0 && usedCols < colCount

    /**
     * Returns a copy whose extent is the parsed extent ([extraRows]/[extraCols] below the last
     * row/column) or the content end, whichever is larger, plus one empty row and column to type
     * into. Both directions are possible: a value typed into the spare row grows the sheet, and
     * clearing or undoing it shrinks the sheet back, because the extent is derived from
     * [usedRows]/[usedCols] and never grows past the container limits.
     */
    fun padded(maxRows: Int, maxCols: Int): SheetModel {
        val baseRows = (rowCount - extraRows).coerceIn(1, maxRows)
        val baseCols = (colCount - extraCols).coerceIn(1, maxCols)
        val newRows = minOf(maxOf(baseRows, usedRows + 1), maxRows)
        val newCols = minOf(maxOf(baseCols, usedCols + 1), maxCols)
        if (newRows == rowCount && newCols == colCount) return this
        return resized(newRows, newCols, newRows - baseRows, newCols - baseCols)
    }

    /**
     * Returns a copy large enough to cover [rows] x [cols] cells. Never shrinks the sheet and never
     * exceeds the container limits. Used by a paste whose block does not fit into the area the
     * sheet currently shows; the added empty rows/columns count as editor padding, so undoing the
     * paste restores the original extent.
     */
    fun extendedTo(rows: Int, cols: Int, maxRows: Int, maxCols: Int): SheetModel {
        val newRows = maxOf(rowCount, minOf(rows, maxRows))
        val newCols = maxOf(colCount, minOf(cols, maxCols))
        if (newRows == rowCount && newCols == colCount) return this
        return resized(
            newRows,
            newCols,
            extraRows + (newRows - rowCount),
            extraCols + (newCols - colCount),
        )
    }

    /** Copies the geometry into a larger grid, filling the appended rows/columns with the last entry. */
    private fun resized(newRowCount: Int, newColCount: Int, extraRows: Int, extraCols: Int): SheetModel {
        val height = rowHeights.getOrElse(rowCount - 1) { DEFAULT_ROW_HEIGHT }
        val width = colWidths.getOrElse(colCount - 1) { DEFAULT_COL_WIDTH }
        val newHeights = rowHeights.copyOf(newRowCount)
        for (index in rowCount until newRowCount) newHeights[index] = height
        val newWidths = colWidths.copyOf(newColCount)
        for (index in colCount until newColCount) newWidths[index] = width
        return SheetModel(
            index = index,
            name = name,
            hidden = hidden,
            tabColor = tabColor,
            rowCount = newRowCount,
            colCount = newColCount,
            rows = rows.copyOf(newRowCount),
            rowHeights = newHeights,
            colWidths = newWidths,
            hiddenRows = hiddenRows.copyOf(newRowCount),
            hiddenCols = hiddenCols.copyOf(newColCount),
            merged = merged,
            freezeRows = freezeRows,
            freezeCols = freezeCols,
            showGridlines = showGridlines,
            rtl = rtl,
            styles = styles,
            usedRows = usedRows,
            usedCols = usedCols,
            extraRows = extraRows.coerceIn(0, newRowCount),
            extraCols = extraCols.coerceIn(0, newColCount),
            diff = diff,
            defaultRowHeightPx = defaultRowHeightPx,
            defaultColWidthPx = defaultColWidthPx,
        )
    }

    /**
     * Returns a copy that references [table] instead of the parsed style table. Used when
     * formatting pasted from another workbook is added to the session: the style ids the editor
     * assigned to those cells only exist in the merged table.
     */
    fun withStyles(table: StyleTable): SheetModel = if (styles === table) {
        this
    } else {
        SheetModel(
            index = index,
            name = name,
            hidden = hidden,
            tabColor = tabColor,
            rowCount = rowCount,
            colCount = colCount,
            rows = rows,
            rowHeights = rowHeights,
            colWidths = colWidths,
            hiddenRows = hiddenRows,
            hiddenCols = hiddenCols,
            merged = merged,
            freezeRows = freezeRows,
            freezeCols = freezeCols,
            showGridlines = showGridlines,
            rtl = rtl,
            styles = table,
            usedRows = usedRows,
            usedCols = usedCols,
            extraRows = extraRows,
            extraCols = extraCols,
            diff = diff,
            defaultRowHeightPx = defaultRowHeightPx,
            defaultColWidthPx = defaultColWidthPx,
        )
    }

    fun isHidden(row: Int): Boolean = row in hiddenRows.indices && hiddenRows[row]

    fun isHiddenColumn(col: Int): Boolean = col in hiddenCols.indices && hiddenCols[col]

    /** Column width used by the UI, honouring hidden columns. */
    fun widthOf(col: Int): Float = if (isHiddenColumn(col)) 0f else colWidths.getOrElse(col) { DEFAULT_COL_WIDTH }

    fun heightOf(row: Int): Float = if (isHidden(row)) 0f else rowHeights.getOrElse(row) { DEFAULT_ROW_HEIGHT }

    /**
     * Returns a copy of this sheet with one cell replaced. The row model is rebuilt because
     * [RowModel] trims trailing empty cells, and the used range is kept up to date.
     */
    fun withCell(row: Int, col: Int, cell: CellModel?): SheetModel {
        if (row !in 0 until rowCount || col !in 0 until colCount) return this
        val oldRow = rows[row]
        val oldCells = oldRow?.cells ?: EMPTY_CELLS
        val size = maxOf(oldCells.size, col + 1)
        val cells = arrayOfNulls<CellModel>(size)
        oldCells.copyInto(cells, 0, 0, minOf(oldCells.size, size))
        cells[col] = cell
        val newRow = RowModel(
            index = row,
            heightPx = oldRow?.heightPx ?: rowHeights.getOrElse(row) { 17f },
            hidden = oldRow?.hidden ?: isHidden(row),
            cells = cells,
        ).takeUnless { it.isEmpty }

        val newRows = rows.copyOf()
        newRows[row] = newRow

        var newUsedRows = usedRows
        var newUsedCols = usedCols
        if (cell != null && !cell.isEmpty) {
            newUsedRows = maxOf(newUsedRows, row + 1)
            newUsedCols = maxOf(newUsedCols, col + 1)
        } else if (row + 1 >= usedRows || col + 1 >= usedCols) {
            // The edit may have removed the last value in the used range.
            newUsedRows = 0
            newUsedCols = 0
            for (index in newRows.indices) {
                val candidate = newRows[index] ?: continue
                if (candidate.isEmpty) continue
                newUsedRows = index + 1
                newUsedCols = maxOf(newUsedCols, candidate.cells.size)
            }
        }

        return SheetModel(
            index = index,
            name = name,
            hidden = hidden,
            tabColor = tabColor,
            rowCount = rowCount,
            colCount = colCount,
            rows = newRows,
            rowHeights = rowHeights,
            colWidths = colWidths,
            hiddenRows = hiddenRows,
            hiddenCols = hiddenCols,
            merged = merged,
            freezeRows = freezeRows,
            freezeCols = freezeCols,
            showGridlines = showGridlines,
            rtl = rtl,
            styles = styles,
            usedRows = newUsedRows,
            usedCols = newUsedCols,
            extraRows = extraRows,
            extraCols = extraCols,
            diff = diff,
            defaultRowHeightPx = defaultRowHeightPx,
            defaultColWidthPx = defaultColWidthPx,
        )
    }

    /**
     * Returns a copy of this sheet with several cells replaced at once. Keys are built with
     * [CellRange.keyOf], values are the new cell or `null` to remove it.
     *
     * Bulk edits copy the row array exactly once. Calling [withCell] per cell would copy it
     * once per cell, which is quadratic for a pasted block or a cleared column.
     */
    fun withCells(changes: Map<Long, CellModel?>): SheetModel {
        if (changes.isEmpty()) return this
        val byRow = HashMap<Int, MutableList<Pair<Int, CellModel?>>>()
        for ((key, cell) in changes) {
            val row = (key ushr 32).toInt()
            val col = (key and 0xFFFF_FFFFL).toInt()
            byRow.getOrPut(row) { ArrayList(2) } += col to cell
        }

        val newRows = rows.copyOf()
        for ((row, rowChanges) in byRow) {
            if (row !in 0 until rowCount) continue
            val oldRow = rows[row]
            val oldCells = oldRow?.cells ?: EMPTY_CELLS
            var size = oldCells.size
            for ((col, _) in rowChanges) {
                if (col in 0 until colCount) size = maxOf(size, col + 1)
            }
            val cells = arrayOfNulls<CellModel>(size)
            oldCells.copyInto(cells, 0, 0, minOf(oldCells.size, size))
            for ((col, cell) in rowChanges) {
                if (col in 0 until colCount) cells[col] = cell
            }
            val rebuilt = RowModel(
                index = row,
                heightPx = oldRow?.heightPx ?: rowHeights.getOrElse(row) { 17f },
                hidden = oldRow?.hidden ?: isHidden(row),
                cells = cells,
            ).takeUnless { it.isEmpty }
            newRows[row] = rebuilt
        }

        var newUsedRows = 0
        var newUsedCols = 0
        for (index in newRows.indices) {
            val candidate = newRows[index] ?: continue
            if (candidate.isEmpty) continue
            newUsedRows = index + 1
            newUsedCols = maxOf(newUsedCols, candidate.cells.size)
        }

        return SheetModel(
            index = index,
            name = name,
            hidden = hidden,
            tabColor = tabColor,
            rowCount = rowCount,
            colCount = colCount,
            rows = newRows,
            rowHeights = rowHeights,
            colWidths = colWidths,
            hiddenRows = hiddenRows,
            hiddenCols = hiddenCols,
            merged = merged,
            freezeRows = freezeRows,
            freezeCols = freezeCols,
            showGridlines = showGridlines,
            rtl = rtl,
            styles = styles,
            usedRows = newUsedRows,
            usedCols = newUsedCols,
            extraRows = extraRows,
            extraCols = extraCols,
            diff = diff,
            defaultRowHeightPx = defaultRowHeightPx,
            defaultColWidthPx = defaultColWidthPx,
        )
    }

    /**
     * Returns a copy with the heights of the rows in [heights] (row index to model pixels at 100%
     * zoom) replaced. Indices outside `0 until rowCount` are ignored; returns `this` when no
     * index applies. [RowModel.heightPx] is not rebuilt - geometry reads [rowHeights].
     */
    fun withRowHeights(heights: Map<Int, Float>): SheetModel {
        if (heights.keys.none { it in 0 until rowCount }) return this
        val newHeights = rowHeights.copyOf()
        for ((row, height) in heights) {
            if (row in 0 until rowCount) newHeights[row] = height
        }
        return SheetModel(
            index = index,
            name = name,
            hidden = hidden,
            tabColor = tabColor,
            rowCount = rowCount,
            colCount = colCount,
            rows = rows,
            rowHeights = newHeights,
            colWidths = colWidths,
            hiddenRows = hiddenRows,
            hiddenCols = hiddenCols,
            merged = merged,
            freezeRows = freezeRows,
            freezeCols = freezeCols,
            showGridlines = showGridlines,
            rtl = rtl,
            styles = styles,
            usedRows = usedRows,
            usedCols = usedCols,
            extraRows = extraRows,
            extraCols = extraCols,
            diff = diff,
            defaultRowHeightPx = defaultRowHeightPx,
            defaultColWidthPx = defaultColWidthPx,
        )
    }

    /**
     * Returns a copy with the widths of the columns in [widths] (column index to model pixels at
     * 100% zoom) replaced. Indices outside `0 until colCount` are ignored; returns `this` when
     * no index applies.
     */
    fun withColumnWidths(widths: Map<Int, Float>): SheetModel {
        if (widths.keys.none { it in 0 until colCount }) return this
        val newWidths = colWidths.copyOf()
        for ((col, width) in widths) {
            if (col in 0 until colCount) newWidths[col] = width
        }
        return SheetModel(
            index = index,
            name = name,
            hidden = hidden,
            tabColor = tabColor,
            rowCount = rowCount,
            colCount = colCount,
            rows = rows,
            rowHeights = rowHeights,
            colWidths = newWidths,
            hiddenRows = hiddenRows,
            hiddenCols = hiddenCols,
            merged = merged,
            freezeRows = freezeRows,
            freezeCols = freezeCols,
            showGridlines = showGridlines,
            rtl = rtl,
            styles = styles,
            usedRows = usedRows,
            usedCols = usedCols,
            extraRows = extraRows,
            extraCols = extraCols,
            diff = diff,
            defaultRowHeightPx = defaultRowHeightPx,
            defaultColWidthPx = defaultColWidthPx,
        )
    }

    /**
     * Returns a copy with [rows] top rows and [cols] left columns frozen, replacing any existing
     * freeze; `(0, 0)` removes it. The values are clamped to the sheet extent, and `this` is
     * returned when the clamped freeze equals the current one.
     */
    fun withFreezePanes(rows: Int, cols: Int): SheetModel {
        val newRows = rows.coerceIn(0, rowCount)
        val newCols = cols.coerceIn(0, colCount)
        if (newRows == freezeRows && newCols == freezeCols) return this
        return SheetModel(
            index = index,
            name = name,
            hidden = hidden,
            tabColor = tabColor,
            rowCount = rowCount,
            colCount = colCount,
            rows = this.rows,
            rowHeights = rowHeights,
            colWidths = colWidths,
            hiddenRows = hiddenRows,
            hiddenCols = hiddenCols,
            merged = merged,
            freezeRows = newRows,
            freezeCols = newCols,
            showGridlines = showGridlines,
            rtl = rtl,
            styles = styles,
            usedRows = usedRows,
            usedCols = usedCols,
            extraRows = extraRows,
            extraCols = extraCols,
            diff = diff,
            defaultRowHeightPx = defaultRowHeightPx,
            defaultColWidthPx = defaultColWidthPx,
        )
    }

    companion object {
        private val EMPTY_CELLS = emptyArray<CellModel?>()

        /** Default geometry of a row and a column, used when a sheet has no entry of its own. */
        private const val DEFAULT_ROW_HEIGHT = 17f
        private const val DEFAULT_COL_WIDTH = 64f

        /** Placeholder used by UI components before a real sheet is attached. */
        fun empty(): SheetModel = SheetModel(
            index = 0,
            name = "",
            hidden = false,
            tabColor = null,
            rowCount = 1,
            colCount = 1,
            rows = arrayOfNulls(1),
            rowHeights = floatArrayOf(17f),
            colWidths = floatArrayOf(64f),
            hiddenRows = BooleanArray(1),
            hiddenCols = BooleanArray(1),
            merged = emptyList(),
            freezeRows = 0,
            freezeCols = 0,
            showGridlines = true,
            rtl = false,
            styles = StyleTable(emptyMap(), CellStyleModel(0, FontModel("Arial", 10f))),
            usedRows = 0,
            usedCols = 0,
            defaultRowHeightPx = DEFAULT_ROW_HEIGHT,
            defaultColWidthPx = DEFAULT_COL_WIDTH,
        )
    }
}

/**
 * Parsed workbook. Sheet models are produced eagerly on a background thread, so this
 * object holds no native or POI resources and can be kept in memory freely.
 */
class XlsDocument(
    val sheets: List<SheetModel>,
    val warnings: List<String> = emptyList(),
    /** OOXML workbooks may use the 1904 date system; needed to format edited dates. */
    val date1904: Boolean = false,
    /** Hard limit of the container format, used to validate insert/delete operations. */
    val maxRows: Int = 65_536,
    val maxCols: Int = 256,
) {
    val firstVisibleSheet: Int
        get() = sheets.indexOfFirst { !it.hidden }.let { if (it >= 0) it else 0 }

    fun replaceSheet(index: Int, sheet: SheetModel): XlsDocument = XlsDocument(
        sheets = sheets.map { if (it.index == index) sheet else it },
        warnings = warnings,
        date1904 = date1904,
        maxRows = maxRows,
        maxCols = maxCols,
    )

    /**
     * Points every sheet at [table]. The parser builds one style table per workbook and all
     * sheets share it, so a single table has to be replaced everywhere.
     */
    fun withStyleTable(table: StyleTable): XlsDocument = XlsDocument(
        sheets = sheets.map { it.withStyles(table) },
        warnings = warnings,
        date1904 = date1904,
        maxRows = maxRows,
        maxCols = maxCols,
    )

    /**
     * Applies the editor's spare-tail invariant to every sheet: one empty row and column beyond
     * the parsed extent and the content. This is a view invariant of the editor only - the
     * parser, the diff and read-only viewers keep the exact sheet extent of the file - and it
     * works both ways: `EditSession` calls it after every change, so a value typed into the spare
     * row grows the sheet and clearing or undoing it shrinks the sheet back.
     */
    fun padded(): XlsDocument {
        var changed = false
        val updated = sheets.map { sheet ->
            val padded = sheet.padded(maxRows, maxCols)
            if (padded !== sheet) changed = true
            padded
        }
        if (!changed) return this
        return XlsDocument(updated, warnings, date1904, maxRows, maxCols)
    }

    companion object {
        val EMPTY = XlsDocument(emptyList())
    }
}
