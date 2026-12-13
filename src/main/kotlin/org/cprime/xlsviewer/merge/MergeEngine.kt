package org.cprime.xlsviewer.merge

import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.diff.DiffRevert
import org.cprime.xlsviewer.diff.SheetDiff
import org.cprime.xlsviewer.diff.SheetDiffer
import org.cprime.xlsviewer.diff.WorkbookDiff
import org.cprime.xlsviewer.diff.WorkbookDiffer
import org.cprime.xlsviewer.model.CellModel
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.DiffMark
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.XlsDocument

/** Outcome of one merged cell. */
enum class CellState {
    /** Both sides show the same value (or nothing): no edit. */
    SAME,

    /** The sides differ and the rules keep the ours value: no edit. */
    AUTO_OURS,

    /** The sides differ and the theirs value wins: a journal edit writes it. */
    AUTO_THEIRS,

    /** Both sides changed the cell differently: the user has to resolve it. */
    CONFLICT,
}

/** What the user picked for one conflict. */
enum class MergeDecision {
    /** Keep the ours value. */
    OURS,

    /** Take the theirs value. */
    THEIRS,

    /** The user typed a value of their own. */
    EDITED,
}

/**
 * One aligned cell of the merged sheet. [ours] and [theirs] are the cell models on the two
 * sides (null when the side has no line at this position); [resolution] is filled in by the UI
 * while the user works through the conflicts.
 */
class CellDecision(
    val state: CellState,
    val ours: CellModel?,
    val theirs: CellModel?,
) {
    /** How a conflict was resolved; null while a conflict is unresolved. */
    var resolution: MergeDecision? = null

    /** Value typed by the user for a [MergeDecision.EDITED] resolution. */
    var editedValue: CellModel? = null

    val isConflict: Boolean get() = state == CellState.CONFLICT

    val isResolved: Boolean get() = resolution != null

    val edited: Boolean get() = resolution == MergeDecision.EDITED

    /** The value the merged cell ends up with, once every conflict is resolved. */
    fun resolvedCell(): CellModel? = when {
        state == CellState.AUTO_THEIRS -> theirs
        state == CellState.CONFLICT -> when (resolution) {
            MergeDecision.OURS -> ours
            MergeDecision.THEIRS -> theirs
            MergeDecision.EDITED -> editedValue
            null -> ours
        }
        else -> ours
    }
}

/**
 * One aligned row (or column) of the merged sheet: which physical lines of the three sides map
 * to it. Indices are physical (parsed) indices of the respective document.
 */
sealed interface LineEntry {
    /** Physical ours index, null when the line exists only in theirs. */
    val ours: Int?

    /** Physical theirs index, null when the line does not exist in theirs. */
    val theirs: Int?

    /** Physical base index, null in two-way mode or when the line is not anchored in the base. */
    val base: Int?
}

/** A line the merged result keeps: it is an ours line (possibly also a theirs line). */
class KeptLine(
    override val ours: Int,
    override val base: Int? = null,
    override val theirs: Int? = null,
) : LineEntry

/** A line only theirs has: the merge inserts it into the result. */
class InsertedLine(override val theirs: Int) : LineEntry {
    override val ours: Int? = null
    override val base: Int? = null
}

/** An ours line theirs deleted while ours left it alone: the merge removes it. */
class DroppedLine(override val ours: Int, override val base: Int? = null) : LineEntry {
    override val theirs: Int? = null
}

/** One worksheet of the merge result. */
class MergedSheet(
    /** Stable identity of the sheet: the ours name, or the theirs name for an inserted sheet. */
    val key: String,
    /** Name the merged workbook gives the sheet. */
    val name: String,
    val kind: Kind,
    /** Physical ours sheet index, null for [Kind.INSERTED]. */
    val oursIndex: Int?,
    /** Physical theirs sheet index, null when theirs has no such sheet. */
    val theirsIndex: Int?,
    /**
     * Physical index of the base worksheet the sheet is anchored in, null when the merge runs
     * two-way or the sheet has no base anchor (a sheet theirs added, an ours-only leftover).
     * It is the anchor sheet the lines refer to: the base pane of the three-way merge view shows
     * content only where a line carries a base anchor ([LineEntry.base]), and a dropped or an
     * ours-only sheet anchors none of its lines, so its base pane is placeholders throughout
     * even when this index is set.
     */
    val baseIndex: Int?,
    /**
     * Aligned rows of the merged sheet, in result order. Always filled, also for inserted and
     * dropped sheets: an [Kind.INSERTED] sheet lists an [InsertedLine] for every theirs row and
     * a [Kind.DROPPED] sheet a [KeptLine] for every ours row, so the UI can render any sheet
     * from these entries alone.
     */
    val rows: List<LineEntry>,
    /** Aligned columns of the merged sheet, in result order. */
    val cols: List<LineEntry>,
    /** Decisions for every cell whose sides differ, keyed by [CellRange.keyOf] of the aligned
     * row/column positions. Identical (SAME) cells and dropped lines are not stored. */
    val cells: Map<Long, CellDecision>,
    /** Unresolved cell conflicts on this sheet. */
    val conflicts: Int,
    /** Structural differences resolved to the ours side (a delete against an edit, a rename
     * against another rename and so on). */
    val structuralConflicts: Int,
) {
    enum class Kind {
        /** The sheet exists in ours and is merged with theirs (or kept as an ours-only sheet). */
        MERGED,

        /** The sheet exists only in theirs and is inserted into the result. */
        INSERTED,

        /** The sheet is removed from the result: theirs deleted it and ours left it alone. */
        DROPPED,
    }

    val isInserted: Boolean get() = kind == Kind.INSERTED
    val isDropped: Boolean get() = kind == Kind.DROPPED
}

/** The whole merge result: one [MergedSheet] per worksheet involved in the merge. */
class MergedWorkbook(
    val sheets: List<MergedSheet>,
    /** Total unresolved cell conflicts. */
    val conflicts: Int,
    /** Total structural conflicts resolved to the ours side. */
    val structuralConflicts: Int,
) {
    val hasConflicts: Boolean get() = conflicts > 0
}

/** A merge that cannot be planned: a limit was exceeded. */
class MergeException(message: String) : RuntimeException(message)

/**
 * Three-way merge of two workbooks against their common base, as pure logic over parsed
 * documents. The result is based on *ours*: formatting, widths, merges and every other part the
 * viewer does not model stay those of the ours workbook, and only cell values (plus the number
 * format of a value taken from theirs) are merged.
 *
 * Alignment reuses [WorkbookDiffer]: the base anchors both comparisons, columns are matched by
 * their header cell and rows by their content, so an inserted row does not mark everything below
 * it. With no base (two-way merge) ours and theirs are aligned directly and a cell only conflicts
 * when both sides hold different non-empty values.
 */
object MergeEngine {

    /**
     * Upper bound of the journal entries one merge may plan. Structural edits and cell values
     * together stay below it for every realistic workbook; past it the merge is refused instead
     * of building a journal POI would replay for minutes.
     */
    const val MAX_MERGE_EDITS = 200_000

    /**
     * Merges [theirs] into [ours]. [base] is the common ancestor; null runs a two-way merge.
     *
     * @throws MergeException when a theirs-only worksheet is too large to recreate or when the
     *   merged geometry would not fit the ours container.
     */
    fun merge(base: XlsDocument?, ours: XlsDocument, theirs: XlsDocument): MergedWorkbook =
        Session(ours, theirs).run(base)

    // ------------------------------------------------------------------ session

    /**
     * One merge run. [structuralConflicts] is mutable because a structural difference can be
     * noticed while aligning the lines of a sheet, before that sheet is assembled.
     */
    private class Session(val ours: XlsDocument, val theirs: XlsDocument) {

        var structuralConflicts = 0

        /** Runs the merge against an optional base anchor. */
        fun run(base: XlsDocument?): MergedWorkbook = if (base != null) threeWay(base) else twoWay()

        private fun result(sheets: List<MergedSheet>): MergedWorkbook = MergedWorkbook(
            sheets = sheets,
            conflicts = sheets.sumOf { it.conflicts },
            structuralConflicts = structuralConflicts,
        )

        // ------------------------------------------------------------ three-way

        private fun threeWay(base: XlsDocument): MergedWorkbook {
            val diffOurs = WorkbookDiffer.compare(base, ours)
            val diffTheirs = WorkbookDiffer.compare(base, theirs)
            val oursByBase = sheetDiffByBase(diffOurs)
            val theirsByBase = sheetDiffByBase(diffTheirs)

            val sheets = ArrayList<MergedSheet>(
                maxOf(base.sheets.size, maxOf(ours.sheets.size, theirs.sheets.size)),
            )
            val pairedTheirs = BooleanArray(theirs.sheets.size)

            for ((baseIndex, baseSheet) in base.sheets.withIndex()) {
                val oursSheet = oursByBase[baseIndex]?.right
                val theirsSheet = theirsByBase[baseIndex]?.right
                if (theirsSheet != null) pairedTheirs[theirsSheet.index] = true
                baseSheet(baseSheet, oursSheet, theirsSheet, oursByBase[baseIndex], theirsByBase[baseIndex], pairedTheirs)
                    ?.let { sheets += it }
            }

            // Sheets ours added (or renamed beyond recognition) and sheets theirs added: pair the
            // leftovers by name, then keep or insert what is left.
            val leftoverOurs = diffOurs.sheets.mapNotNull { sheetDiff -> sheetDiff.right?.takeIf { sheetDiff.left == null } }
            val leftoverTheirs = diffTheirs.sheets.mapNotNull { sheetDiff -> sheetDiff.right?.takeIf { sheetDiff.left == null } }
                .filterNot { pairedTheirs[it.index] }
            val matched = BooleanArray(theirs.sheets.size)
            for (oursSheet in leftoverOurs) {
                val match = leftoverTheirs.firstOrNull { it.name == oursSheet.name && !matched[it.index] }
                if (match == null) {
                    sheets += oursOnlySheet(oursSheet)
                } else {
                    matched[match.index] = true
                    sheets += withoutBaseSheet(oursSheet, match)
                }
            }
            for (theirsSheet in leftoverTheirs) {
                if (!matched[theirsSheet.index]) sheets += insertedSheet(theirsSheet)
            }
            return result(sheets)
        }

        /** One base worksheet: merged, dropped, kept against ours alone, or absent on both. */
        private fun baseSheet(
            baseSheet: SheetModel,
            oursSheet: SheetModel?,
            theirsSheet: SheetModel?,
            diffOurs: SheetDiff?,
            diffTheirs: SheetDiff?,
            pairedTheirs: BooleanArray,
        ): MergedSheet? {
            if (oursSheet == null && theirsSheet == null) return null
            if (oursSheet == null) {
                // Ours deleted the sheet, theirs kept it: ours wins and the sheet is gone from the
                // result. A theirs edit inside it is a structural conflict resolved to ours.
                if (theirsSheet != null) pairedTheirs[theirsSheet.index] = true
                if (diffTheirs?.hasChanges == true) structuralConflicts++
                return null
            }
            if (theirsSheet == null) {
                // Theirs deleted the sheet, ours kept it. Remove it unless ours edited it.
                return if (diffOurs?.hasChanges == true) {
                    // oursOnlySheet counts the conflict resolved to ours.
                    oursOnlySheet(oursSheet, sheetConflict = true, baseIndex = baseSheet.index)
                } else {
                    droppedSheet(oursSheet, baseSheet.index)
                }
            }
            // The sheet survives on both sides. Two different renames of one base sheet cannot be
            // reconciled; the ours name wins and the difference is reported.
            val renamedBoth = oursSheet.name != baseSheet.name &&
                theirsSheet.name != baseSheet.name &&
                oursSheet.name != theirsSheet.name
            // A rename only theirs made is adopted; ours keeps its own name otherwise and wins a
            // double rename (reported as a structural conflict).
            val adoptTheirsName = theirsSheet.name != baseSheet.name && oursSheet.name == baseSheet.name
            return alignedSheet(
                key = oursSheet.name,
                name = if (adoptTheirsName) theirsSheet.name else oursSheet.name,
                oursSheet = oursSheet,
                theirsSheet = theirsSheet,
                baseSheet = baseSheet,
                diffOurs = diffOurs,
                diffTheirs = diffTheirs,
                sheetConflict = if (renamedBoth) 1 else 0,
            )
        }

        // ------------------------------------------------------------ two-way

        private fun twoWay(): MergedWorkbook {
            val diff = WorkbookDiffer.compare(ours, theirs)
            val sheets = ArrayList<MergedSheet>(maxOf(ours.sheets.size, theirs.sheets.size))
            for (sheetDiff in diff.sheets) {
                val oursSheet = sheetDiff.left
                val theirsSheet = sheetDiff.right
                when {
                    oursSheet != null && theirsSheet != null -> sheets += withoutBaseSheet(oursSheet, theirsSheet)
                    oursSheet != null -> sheets += oursOnlySheet(oursSheet)
                    theirsSheet != null -> sheets += insertedSheet(theirsSheet)
                }
            }
            return result(sheets)
        }

        // ------------------------------------------------------------ sheet assembly

        /** A sheet pair with (or without) a base anchor: rows and columns are aligned, cells decided. */
        private fun alignedSheet(
            key: String,
            name: String,
            oursSheet: SheetModel,
            theirsSheet: SheetModel,
            baseSheet: SheetModel?,
            diffOurs: SheetDiff?,
            diffTheirs: SheetDiff?,
            sheetConflict: Int,
        ): MergedSheet {
            val (rows, rowConflicts) = alignLines(oursSheet, theirsSheet, baseSheet, diffOurs, diffTheirs, isRow = true)
            val (cols, colConflicts) = alignLines(oursSheet, theirsSheet, baseSheet, diffOurs, diffTheirs, isRow = false)
            checkGeometry(rows.size, cols.size, name)
            val structural = sheetConflict + rowConflicts + colConflicts
            structuralConflicts += structural

            val cells = HashMap<Long, CellDecision>()
            var conflicts = 0
            for ((rowPos, row) in rows.withIndex()) {
                if (row is DroppedLine) continue
                if (!rowHasCells(row, oursSheet, theirsSheet)) continue
                for ((colPos, col) in cols.withIndex()) {
                    if (col is DroppedLine) continue
                    val oursCell = lineCell(oursSheet, row.ours, col.ours)
                    val theirsCell = lineCell(theirsSheet, row.theirs, col.theirs)
                    val baseRow = row.base
                    val baseCol = col.base
                    val baseCell = if (baseSheet != null && baseRow != null && baseCol != null) {
                        baseSheet.cell(baseRow, baseCol)
                    } else {
                        null
                    }
                    val decision = decide(baseCell, oursCell, theirsCell)
                    if (decision == CellState.SAME) continue
                    if (decision == CellState.CONFLICT) conflicts++
                    cells[CellRange.keyOf(rowPos, colPos)] = CellDecision(decision, oursCell, theirsCell)
                }
            }
            return MergedSheet(
                key = key,
                name = name,
                kind = MergedSheet.Kind.MERGED,
                oursIndex = oursSheet.index,
                theirsIndex = theirsSheet.index,
                baseIndex = baseSheet?.index,
                rows = rows,
                cols = cols,
                cells = cells,
                conflicts = conflicts,
                structuralConflicts = structural,
            )
        }

        /** A sheet pair without a base anchor (two-way merge or name-paired leftovers). */
        private fun withoutBaseSheet(oursSheet: SheetModel, theirsSheet: SheetModel): MergedSheet {
            val diff = SheetDiffer.compare(oursSheet.name, oursSheet, theirsSheet)
            return alignedSheet(
                key = oursSheet.name,
                name = oursSheet.name,
                oursSheet = oursSheet,
                theirsSheet = theirsSheet,
                baseSheet = null,
                diffOurs = diff,
                diffTheirs = diff,
                sheetConflict = 0,
            )
        }

        // ------------------------------------------------------------ line alignment

        /**
         * Unifies the row (or column) alignments of the two comparisons into the result sequence
         * and counts the structural conflicts it resolves to ours. With a base anchor both diffs
         * cover every base line in order, so the base lines are the anchors and lines only one
         * side has attach to the base line they follow. Without an anchor the alignment is direct
         * and every line survives.
         *
         * When both sides insert a line at the same anchor, the result holds two entries: ours as
         * a [KeptLine], theirs as an [InsertedLine]. The duplicated value is not avoided; the UI
         * may show both lines.
         */
        private fun alignLines(
            oursSheet: SheetModel,
            theirsSheet: SheetModel,
            baseSheet: SheetModel?,
            diffOurs: SheetDiff?,
            diffTheirs: SheetDiff?,
            isRow: Boolean,
        ): Pair<List<LineEntry>, Int> {
            val oursPairs = pairs(diffOurs, isRow)
            val theirsPairs = pairs(diffTheirs, isRow)
            if (baseSheet == null || diffOurs == null || diffTheirs == null) {
                return alignDirect(oursPairs) to 0
            }

            val oursByBase = HashMap<Int, Int?>()
            for ((base, ours) in oursPairs) if (base != null) oursByBase[base] = ours
            val theirsByBase = HashMap<Int, Int?>()
            for ((base, theirs) in theirsPairs) if (base != null) theirsByBase[base] = theirs
            val baseCount = oursByBase.size

            val oursInserts = oneSided(oursPairs).groupBy({ it.first }, { it.second })
            val theirsInserts = oneSided(theirsPairs).groupBy({ it.first }, { it.second })
            val marksOurs = if (isRow) diffOurs.rowMarks else diffOurs.colMarks
            val marksTheirs = if (isRow) diffTheirs.rowMarks else diffTheirs.colMarks
            // Marks are indexed by aligned position, not by base index: re-key them by the base
            // line they anchor, so an insertion above a line does not shift its mark.
            val oursMarkByBase = marksByBase(oursPairs, marksOurs)
            val theirsMarkByBase = marksByBase(theirsPairs, marksTheirs)

            val result = ArrayList<LineEntry>(baseCount + oursInserts.size + theirsInserts.size)
            var conflicts = 0
            for (anchor in 0..baseCount) {
                for (ours in oursInserts[anchor].orEmpty()) result += KeptLine(ours = ours)
                for (theirs in theirsInserts[anchor].orEmpty()) result += InsertedLine(theirs = theirs)
                if (anchor == baseCount) break
                val ours = oursByBase[anchor]
                val theirs = theirsByBase[anchor]
                when {
                    ours != null && theirs != null ->
                        result += KeptLine(ours = ours, base = anchor, theirs = theirs)

                    // Theirs deleted the base line, ours kept it: drop it unless ours edited it.
                    ours != null -> if (oursMarkByBase[anchor] == DiffMark.CHANGED) {
                        conflicts++
                        result += KeptLine(ours = ours, base = anchor, theirs = null)
                    } else {
                        result += DroppedLine(ours = ours, base = anchor)
                    }

                    // Ours deleted the base line, theirs kept it: ours wins. A theirs edit inside
                    // it is a structural conflict resolved to ours.
                    theirs != null -> if (theirsMarkByBase[anchor] == DiffMark.CHANGED) conflicts++
                }
            }
            return result to conflicts
        }

        /**
         * Re-keys a mark array (indexed by aligned position) by the base line each aligned entry
         * anchors, so a mark can be read by base index even when the side inserted lines above it.
         */
        private fun marksByBase(pairs: List<Pair<Int?, Int?>>, marks: Array<DiffMark?>): Map<Int, DiffMark?> {
            val result = HashMap<Int, DiffMark?>()
            for ((aligned, pair) in pairs.withIndex()) pair.first?.let { result[it] = marks.getOrNull(aligned) }
            return result
        }

        /** Direct alignment of one sequence (two-way): ours lines are kept, theirs-only inserted. */
        private fun alignDirect(pairs: List<Pair<Int?, Int?>>): List<LineEntry> {
            val result = ArrayList<LineEntry>(pairs.size)
            for ((ours, theirs) in pairs) {
                when {
                    ours != null -> result += KeptLine(ours = ours, theirs = theirs)
                    theirs != null -> result += InsertedLine(theirs = theirs)
                }
            }
            return result
        }

        private fun pairs(diff: SheetDiff?, isRow: Boolean): List<Pair<Int?, Int?>> = when {
            diff == null -> emptyList()
            isRow -> diff.rows.map { it.left to it.right }
            else -> diff.cols.map { it.left to it.right }
        }

        /** One-sided (base-null) entries as (anchor position, index) pairs, in order. */
        private fun oneSided(pairs: List<Pair<Int?, Int?>>): List<Pair<Int, Int>> {
            val result = ArrayList<Pair<Int, Int>>()
            var baseCount = 0
            for ((base, other) in pairs) {
                if (base != null) baseCount++ else if (other != null) result += baseCount to other
            }
            return result
        }

        private fun rowHasCells(row: LineEntry, oursSheet: SheetModel, theirsSheet: SheetModel): Boolean {
            row.ours?.let { if (oursSheet.rows.getOrNull(it) != null) return true }
            row.theirs?.let { if (theirsSheet.rows.getOrNull(it) != null) return true }
            return false
        }

        private fun lineCell(sheet: SheetModel, rowIndex: Int?, colIndex: Int?): CellModel? =
            if (rowIndex != null && colIndex != null) sheet.cell(rowIndex, colIndex) else null

        // ------------------------------------------------------------ sheet kinds

        /** A sheet ours keeps while theirs has none: shown with ours' full extent, nothing merged. */
        private fun oursOnlySheet(
            oursSheet: SheetModel,
            sheetConflict: Boolean = false,
            baseIndex: Int? = null,
        ): MergedSheet {
            if (sheetConflict) structuralConflicts++
            return MergedSheet(
                key = oursSheet.name,
                name = oursSheet.name,
                kind = MergedSheet.Kind.MERGED,
                oursIndex = oursSheet.index,
                theirsIndex = null,
                baseIndex = baseIndex,
                rows = ownLines(oursSheet, isRow = true),
                cols = ownLines(oursSheet, isRow = false),
                cells = emptyMap(),
                conflicts = 0,
                structuralConflicts = if (sheetConflict) 1 else 0,
            )
        }

        private fun droppedSheet(oursSheet: SheetModel, baseIndex: Int?): MergedSheet = MergedSheet(
            key = oursSheet.name,
            name = oursSheet.name,
            kind = MergedSheet.Kind.DROPPED,
            oursIndex = oursSheet.index,
            theirsIndex = null,
            baseIndex = baseIndex,
            rows = ownLines(oursSheet, isRow = true),
            cols = ownLines(oursSheet, isRow = false),
            cells = emptyMap(),
            conflicts = 0,
            structuralConflicts = 0,
        )

        private fun insertedSheet(theirsSheet: SheetModel): MergedSheet {
            var cells = 0
            for (row in 0 until theirsSheet.usedRows) {
                val rowModel = theirsSheet.rows.getOrNull(row) ?: continue
                for (col in 0 until rowModel.cells.size) {
                    val cell = rowModel.cellAt(col) ?: continue
                    if (cell.isEmpty) continue
                    cells++
                    if (cells > DiffRevert.MAX_RESTORED_CELLS) {
                        throw MergeException(XlsViewerBundle.message("merge.error.limit", theirsSheet.name))
                    }
                }
            }
            checkGeometry(theirsSheet.usedRows, theirsSheet.usedCols, theirsSheet.name)
            return MergedSheet(
                key = theirsSheet.name,
                name = theirsSheet.name,
                kind = MergedSheet.Kind.INSERTED,
                oursIndex = null,
                theirsIndex = theirsSheet.index,
                baseIndex = null,
                rows = (0 until theirsSheet.usedRows).map { InsertedLine(it) },
                cols = (0 until theirsSheet.usedCols).map { InsertedLine(it) },
                cells = emptyMap(),
                conflicts = 0,
                structuralConflicts = 0,
            )
        }

        /** The merged geometry has to fit the container ours is written into. */
        private fun checkGeometry(rows: Int, cols: Int, sheetName: String) {
            if (rows > ours.maxRows || cols > ours.maxCols) {
                throw MergeException(XlsViewerBundle.message("merge.error.limit", sheetName))
            }
        }

        private fun ownLines(sheet: SheetModel, isRow: Boolean): List<LineEntry> {
            val count = if (isRow) sheet.usedRows else sheet.usedCols
            return (0 until count).map { KeptLine(ours = it) }
        }
    }

    // ------------------------------------------------------------------ cell rules

    private fun decide(base: CellModel?, ours: CellModel?, theirs: CellModel?): CellState {
        if (isEmptyCell(ours) && isEmptyCell(theirs)) return CellState.SAME
        if (valuesEqual(ours, theirs)) {
            return if (valuesEqual(base, ours)) CellState.SAME else CellState.AUTO_OURS
        }
        if (valuesEqual(base, ours)) return CellState.AUTO_THEIRS
        if (valuesEqual(base, theirs)) return CellState.AUTO_OURS
        return CellState.CONFLICT
    }

    private fun isEmptyCell(cell: CellModel?): Boolean = cell == null || cell.isEmpty

    /**
     * Value equality with the empty-cell semantics of the differ: a formatting-only cell equals a
     * missing one, everything else compares kind and displayed text.
     */
    private fun valuesEqual(left: CellModel?, right: CellModel?): Boolean {
        val leftEmpty = isEmptyCell(left)
        val rightEmpty = isEmptyCell(right)
        if (leftEmpty || rightEmpty) return leftEmpty && rightEmpty
        return left!!.kind == right!!.kind && left.text == right.text
    }

    private fun sheetDiffByBase(diff: WorkbookDiff): Map<Int, SheetDiff> {
        val result = HashMap<Int, SheetDiff>()
        for (sheetDiff in diff.sheets) {
            val base = sheetDiff.left?.index ?: continue
            result[base] = sheetDiff
        }
        return result
    }
}