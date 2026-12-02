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
    /** Diff metadata, only present for synthetic models shown in the diff viewer. */
    val diff: SheetDiffMarks? = null,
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

    fun isHidden(row: Int): Boolean = row in hiddenRows.indices && hiddenRows[row]

    fun isHiddenColumn(col: Int): Boolean = col in hiddenCols.indices && hiddenCols[col]

    /** Column width used by the UI, honouring hidden columns. */
    fun widthOf(col: Int): Float = if (isHiddenColumn(col)) 0f else colWidths.getOrElse(col) { 64f }

    fun heightOf(row: Int): Float = if (isHidden(row)) 0f else rowHeights.getOrElse(row) { 17f }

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
            diff = diff,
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
            diff = diff,
        )
    }

    companion object {
        private val EMPTY_CELLS = emptyArray<CellModel?>()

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

    companion object {
        val EMPTY = XlsDocument(emptyList())
    }
}
