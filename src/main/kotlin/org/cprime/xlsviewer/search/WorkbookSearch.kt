package org.cprime.xlsviewer.search

import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.XlsDocument

/**
 * The result of one [WorkbookSearch.find] call. [matches] holds one packed key per hit
 * (see [SearchResult.pack]) in scan order: sheets in book order, then rows and columns
 * ascending inside a sheet. Fields of the key never overlap, so [matches] is sorted by key
 * value and can be searched with `java.util.Arrays.binarySearch`.
 */
class SearchResult(
    val matches: LongArray,
    /** True when [WorkbookSearch.find] stopped because it reached the match limit. */
    val truncated: Boolean,
) {
    val size: Int get() = matches.size

    fun sheetAt(index: Int): Int = sheetOf(matches[index])

    fun rowAt(index: Int): Int = rowOf(matches[index])

    fun colAt(index: Int): Long = colOf(matches[index])

    companion object {
        val EMPTY = SearchResult(LongArray(0), false)

        /**
         * Packs one hit into a single long: 14 bits for the column (up to 16 383, the OOXML
         * column limit), 20 bits for the row (up to 1 048 575, the OOXML row limit), and the
         * remaining bits for the sheet index. The fields do not overlap, so pack/unpack never
         * collides at the container limits.
         */
        fun pack(sheet: Int, row: Int, col: Long): Long =
            (sheet.toLong() shl SHEET_SHIFT) or (row.toLong() shl COL_SHIFT) or (col and COL_MASK)

        fun sheetOf(key: Long): Int = ((key ushr SHEET_SHIFT) and SHEET_MASK).toInt()

        fun rowOf(key: Long): Int = ((key ushr COL_SHIFT) and ROW_MASK).toInt()

        fun colOf(key: Long): Long = key and COL_MASK

        private const val COL_SHIFT = 14
        private const val SHEET_SHIFT = 34
        private const val COL_MASK = (1L shl COL_SHIFT) - 1
        private const val ROW_MASK = (1L shl 20) - 1
        private const val SHEET_MASK = (1L shl 30) - 1
    }
}

/**
 * Pure search over a parsed workbook. It carries no Swing or platform dependencies and can run
 * on any thread (the document snapshots are immutable).
 *
 * Cells are matched by their display text - formatted numbers, dates, booleans and cached
 * formula results - because that is what the user sees; formula sources are never searched.
 * Hidden rows and columns are skipped. Sparse rows (`rows[r] == null`) and empty texts are
 * skipped without touching the lazy merge indexes of [org.cprime.xlsviewer.model.SheetModel],
 * so a search started from a background thread cannot initialize a cache under another thread.
 */
object WorkbookSearch {

    /** Most matches one [find] collects; beyond that the result is marked [SearchResult.truncated]. */
    const val MAX_MATCHES = 100_000

    /**
     * Estimated cell count of a search area above which [find] should run in a background
     * task instead of on the calling thread. The UI compares [estimatedCells] with it.
     */
    const val BACKGROUND_CELL_THRESHOLD = 250_000L

    private const val INITIAL_MATCHES = 4096
    private const val CANCEL_CHECK_ROWS = 1024

    /**
     * Finds every cell whose display text contains [query]. Whitespace queries are allowed,
     * an empty one returns [SearchResult.EMPTY]; so does a non-positive [limit].
     *
     * The area is the whole book (including hidden sheets) when [wholeBook] is true, otherwise
     * the single sheet whose index equals [currentSheet]; a missing current sheet returns
     * [SearchResult.EMPTY].
     *
     * Returns `null` when [isCanceled] fires - it is checked before every sheet and every
     * 1024 rows of a sheet. [onProgress] reports the finished sheets with the fraction of the
     * area's rows processed so far, in `0..1`. The scan stops as soon as it meets one more
     * match beyond [limit]; [SearchResult.truncated] then reports that hits were left out.
     * Reaching [limit] with no further match behind it is a complete result.
     */
    fun find(
        document: XlsDocument,
        query: String,
        matchCase: Boolean,
        wholeBook: Boolean,
        currentSheet: Int,
        limit: Int = MAX_MATCHES,
        isCanceled: () -> Boolean = { false },
        onProgress: (sheetName: String, fraction: Double) -> Unit = { _, _ -> },
    ): SearchResult? {
        if (query.isEmpty()) return SearchResult.EMPTY
        if (limit <= 0) return SearchResult.EMPTY

        val sheets = if (wholeBook) document.sheets
        else document.sheets.filter { it.index == currentSheet }
        if (sheets.isEmpty()) return SearchResult.EMPTY

        val totalRows = sheets.sumOf { it.rowCount.toLong() }
        var matches = LongArray(minOf(limit, INITIAL_MATCHES).coerceAtLeast(1))
        var matchesSize = matches.size
        var count = 0
        var truncated = false
        var processedRows = 0L

        for (sheet in sheets) {
            if (isCanceled()) return null

            val rows = sheet.rows
            for (r in rows.indices) {
                if (r % CANCEL_CHECK_ROWS == 0 && isCanceled()) return null
                processedRows++
                val row = rows[r] ?: continue
                if (sheet.isHidden(r)) continue

                val cells = row.cells
                for (c in cells.indices) {
                    val cell = cells[c] ?: continue
                    if (sheet.isHiddenColumn(cell.col)) continue
                    val text = cell.text
                    if (text.isEmpty()) continue
                    val hit = if (matchCase) text.contains(query)
                    else text.contains(query, ignoreCase = true)
                    if (!hit) continue

                    if (count == limit) {
                        // One more match beyond the limit: the result is truncated. Checking
                        // before the write keeps a result that fills the limit exactly
                        // complete; the scan continues until it meets that extra match.
                        truncated = true
                        break
                    }
                    if (count == matchesSize) {
                        matches = matches.copyOf(matchesSize * 2)
                        matchesSize = matches.size
                    }
                    matches[count++] = SearchResult.pack(sheet.index, cell.row, cell.col.toLong())
                }
                if (truncated) break
            }

            onProgress(sheet.name, (processedRows.toDouble() / totalRows).coerceIn(0.0, 1.0))
            if (truncated) break
        }

        return SearchResult(matches.copyOf(count), truncated)
    }

    /**
     * Upper-bound estimate of the cells [find] would visit: the sum of `usedRows * usedCols`
     * over the sheets of the search area. One pass over the sheet list, no cell access; the
     * UI uses it to decide whether [find] needs a background task.
     */
    fun estimatedCells(document: XlsDocument, wholeBook: Boolean, currentSheet: Int): Long {
        var total = 0L
        for (sheet in document.sheets) {
            if (!wholeBook && sheet.index != currentSheet) continue
            total += sheet.usedRows.toLong() * sheet.usedCols
        }
        return total
    }

    /**
     * The keys of the hits that belong to sheet [sheetIndex], translated to [CellRange.keyOf]
     * so they can be looked up among the model's cells. Scan order keeps them ascending, like
     * [SearchResult.matches].
     */
    fun cellKeysOfSheet(result: SearchResult, sheetIndex: Int): LongArray {
        val keys = LongArray(result.size)
        var count = 0
        for (key in result.matches) {
            if (SearchResult.sheetOf(key) != sheetIndex) continue
            keys[count++] = CellRange.keyOf(SearchResult.rowOf(key), SearchResult.colOf(key).toInt())
        }
        return if (count == keys.size) keys else keys.copyOf(count)
    }
}
