package org.cprime.xlsviewer.diff

import org.apache.poi.ss.usermodel.FormulaError
import org.cprime.xlsviewer.edit.CellValue
import org.cprime.xlsviewer.edit.WorkbookEdit
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellModel
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.SheetModel

/** Which pane of the diff is being reverted; the clicked pane owns the file that is written. */
enum class DiffSide { LEFT, RIGHT }

/**
 * The journal that brings one side of a diff back to the other side, plus the kind of change
 * it reverts. The kind only drives the context menu label; the edits are the actual work.
 */
class RevertPlan(val kind: Kind, val edits: List<WorkbookEdit>) {

    enum class Kind {
        /** Nothing on this side can be reverted. */
        NONE,

        /** Changed cells of a selection. */
        CELLS,

        /** The target has a row/column the other side does not have: the revert removes it. */
        ADDED_LINE,

        /** The other side has a row/column the target lacks: the revert inserts it back. */
        DELETED_LINE,

        /** Changed cells of the whole row/column. */
        CHANGED_LINE,

        /** The same worksheet exists on both sides under different names. */
        RENAMED_SHEET,

        /** Every change inside one worksheet, reverted step by step. */
        CHANGED_SHEET,

        /** The target has a worksheet the other side does not have: the revert removes it. */
        ADDED_SHEET,

        /** The other side has a worksheet the target lacks: the revert recreates it. */
        DELETED_SHEET,

        /** The worksheet is too large to be recreated from values. */
        TOO_LARGE_SHEET,
    }

    val isNoop: Boolean get() = kind == Kind.NONE || (edits.isEmpty() && kind != Kind.TOO_LARGE_SHEET)

    companion object {
        val NONE = RevertPlan(Kind.NONE, emptyList())
    }
}

/**
 * Builds revert journals for the diff context menus.
 *
 * Values are transferred, formatting is not: a numeric or date cell also borrows the number
 * format of the other side (the diff compares the *displayed* text, so a date written as
 * `dd.MM.yyyy` against `MM/dd/yyyy` would otherwise stay marked). Fonts, fills, borders,
 * column widths and merged regions are untouched. Formulas are written as their cached value,
 * the same rule that copying a block from another workbook follows.
 *
 * Coordinates in a [SheetDiff] are aligned: the same row/column index addresses both sides.
 * The plan always targets the *physical* indexes of the side being written.
 */
object DiffRevert {

    /** Offset between the 1900 and 1904 date systems, in days. */
    private const val DATE_SYSTEM_OFFSET = 1462.0

    /** Upper bound of the cells one revert recreates when it restores a deleted worksheet. */
    const val MAX_RESTORED_CELLS = 100_000

    /** Reverting only makes sense when the sheet exists on both sides. */
    fun isRevertible(diff: SheetDiff): Boolean = diff.left != null && diff.right != null

    /**
     * Changed cells of [range] (aligned coordinates) reverted on [side]. Cells that differ only
     * by formatting are skipped: values are what this command can restore.
     */
    fun cellPlan(
        diff: SheetDiff,
        side: DiffSide,
        range: CellRange,
        left1904: Boolean,
        right1904: Boolean,
    ): RevertPlan = cellsPlan(diff, side, listOf(range), left1904, right1904)

    /**
     * Changed cells of every range in [ranges] (aligned coordinates) reverted on [side]. Only
     * cell values are transferred: added and deleted rows or columns are the job of [rowsPlan]
     * and [columnsPlan]. Cells that differ only by formatting are skipped: values are what this
     * command can restore.
     *
     * The changed cells are bucketed by range in one pass over [SheetDiff.changedCells], so a
     * multi-range selection does not re-scan the whole map once per range.
     */
    fun cellsPlan(
        diff: SheetDiff,
        side: DiffSide,
        ranges: List<CellRange>,
        left1904: Boolean,
        right1904: Boolean,
    ): RevertPlan {
        val context = context(diff, side, left1904, right1904) ?: return RevertPlan.NONE
        val keysByRange = Array(ranges.size) { ArrayList<Long>() }
        for (key in context.diff.changedCells.keys) {
            val row = rowOf(key)
            val col = colOf(key)
            for (index in ranges.indices) {
                val range = ranges[index]
                if (row in range.startRow..range.endRow && col in range.startCol..range.endCol) {
                    keysByRange[index].add(key)
                }
            }
        }
        val edits = ArrayList<WorkbookEdit>()
        for (index in ranges.indices) {
            val range = ranges[index]
            edits += changedCellsIn(
                context,
                range.startRow..range.endRow,
                range.startCol..range.endCol,
                keys = keysByRange[index],
            )
        }
        return if (edits.isEmpty()) RevertPlan.NONE else RevertPlan(RevertPlan.Kind.CELLS, edits)
    }

    /**
     * Reverts one aligned row on [side]: removes it when the target has it and the other side
     * does not, restores it from the other side when it is missing, or reverts its changed cells.
     * A delegate of [rowsPlan] with a single-line selection.
     */
    fun rowPlan(
        diff: SheetDiff,
        side: DiffSide,
        row: Int,
        left1904: Boolean,
        right1904: Boolean,
    ): RevertPlan = rowsPlan(diff, side, listOf(row..row), left1904, right1904)

    /**
     * Reverts every selected aligned row in [rows] on [side] in one journal.
     *
     * The selected lines are processed in ascending aligned order with an accumulated delta:
     * the physical indexes of the lines that stay on the target side are monotonic in aligned
     * order, every structural edit shifts only lines below it (which have not been processed
     * yet), and delta converts their pre-edit physical indexes to the workbook state after the
     * earlier edits. Consecutive deleted lines share the same insertion point; delta places each
     * restored line after the previous one, so their values keep their original order.
     *
     * A single selected line keeps the kind of [rowPlan] ([RevertPlan.Kind.ADDED_LINE],
     * [RevertPlan.Kind.DELETED_LINE] or [RevertPlan.Kind.CHANGED_LINE]); a multi-line selection
     * reports [RevertPlan.Kind.CELLS] because the menu has one label for the whole selection.
     *
     * The changed cells are grouped by aligned row in one pass over [SheetDiff.changedCells]
     * before the loop, so the cost does not grow with the number of selected rows.
     */
    fun rowsPlan(
        diff: SheetDiff,
        side: DiffSide,
        rows: List<IntRange>,
        left1904: Boolean,
        right1904: Boolean,
    ): RevertPlan {
        val context = context(diff, side, left1904, right1904) ?: return RevertPlan.NONE
        val indices = selectedIndices(rows, diff.rows.size)
        val singleKind = if (indices.size == 1) lineKind(context.targetRows, context.sourceRows, indices[0]) else null
        val changedByRow = changedKeysByLine(context.diff.changedCells.keys, indices.toSet(), ::rowOf)
        val edits = ArrayList<WorkbookEdit>()
        var delta = 0
        for (row in indices) {
            val targetRow = context.targetRows[row]
            val sourceRow = context.sourceRows[row]
            when {
                targetRow != null && sourceRow == null -> {
                    edits += WorkbookEdit.DeleteRows(context.sheetIndex, targetRow + delta, 1)
                    delta -= 1
                }

                targetRow == null && sourceRow != null -> {
                    val insertAt = insertionRow(context, row) + delta
                    edits += WorkbookEdit.InsertRows(context.sheetIndex, insertAt, 1)
                    for (alignedCol in diff.cols.indices) {
                        val targetCol = context.targetCols[alignedCol] ?: continue
                        val sourceCol = context.sourceCols[alignedCol] ?: continue
                        val source = context.sourceSheet.cell(sourceRow, sourceCol)
                        // The inserted row/column is blank; only values need to be written.
                        if (source != null && source.kind != CellKind.BLANK) {
                            appendValue(
                                edits,
                                context.sheetIndex,
                                context.sourceSheet,
                                context.source1904,
                                context.target1904,
                                insertAt,
                                targetCol,
                                source,
                            )
                        }
                    }
                    delta += 1
                }

                else -> edits += changedCellsIn(
                    context,
                    row..row,
                    0 until diff.cols.size,
                    rowDelta = delta,
                    keys = changedByRow[row].orEmpty(),
                )
            }
        }
        if (edits.isEmpty()) return RevertPlan.NONE
        return RevertPlan(singleKind ?: RevertPlan.Kind.CELLS, edits)
    }

    /** Column counterpart of [rowPlan]. */
    fun columnPlan(
        diff: SheetDiff,
        side: DiffSide,
        column: Int,
        left1904: Boolean,
        right1904: Boolean,
    ): RevertPlan = columnsPlan(diff, side, listOf(column..column), left1904, right1904)

    /**
     * Reverts every selected aligned column in [columns] on [side]. The processing order,
     * delta mechanics and kind rules are the column counterpart of [rowsPlan]; the changed cells
     * are likewise grouped by aligned column in one pass over [SheetDiff.changedCells].
     */
    fun columnsPlan(
        diff: SheetDiff,
        side: DiffSide,
        columns: List<IntRange>,
        left1904: Boolean,
        right1904: Boolean,
    ): RevertPlan {
        val context = context(diff, side, left1904, right1904) ?: return RevertPlan.NONE
        val indices = selectedIndices(columns, diff.cols.size)
        val singleKind = if (indices.size == 1) lineKind(context.targetCols, context.sourceCols, indices[0]) else null
        val changedByColumn = changedKeysByLine(context.diff.changedCells.keys, indices.toSet(), ::colOf)
        val edits = ArrayList<WorkbookEdit>()
        var delta = 0
        for (column in indices) {
            val targetCol = context.targetCols[column]
            val sourceCol = context.sourceCols[column]
            when {
                targetCol != null && sourceCol == null -> {
                    edits += WorkbookEdit.DeleteColumns(context.sheetIndex, targetCol + delta, 1)
                    delta -= 1
                }

                targetCol == null && sourceCol != null -> {
                    val insertAt = insertionColumn(context, column) + delta
                    edits += WorkbookEdit.InsertColumns(context.sheetIndex, insertAt, 1)
                    for (alignedRow in diff.rows.indices) {
                        val targetRow = context.targetRows[alignedRow] ?: continue
                        val sourceRow = context.sourceRows[alignedRow] ?: continue
                        val source = context.sourceSheet.cell(sourceRow, sourceCol)
                        if (source != null && source.kind != CellKind.BLANK) {
                            appendValue(
                                edits,
                                context.sheetIndex,
                                context.sourceSheet,
                                context.source1904,
                                context.target1904,
                                targetRow,
                                insertAt,
                                source,
                            )
                        }
                    }
                    delta += 1
                }

                else -> edits += changedCellsIn(
                    context,
                    0 until diff.rows.size,
                    column..column,
                    colDelta = delta,
                    keys = changedByColumn[column].orEmpty(),
                )
            }
        }
        if (edits.isEmpty()) return RevertPlan.NONE
        return RevertPlan(singleKind ?: RevertPlan.Kind.CELLS, edits)
    }

    /** Selected aligned indexes of [ranges] in ascending order, clipped to [size]. */
    private fun selectedIndices(ranges: List<IntRange>, size: Int): List<Int> =
        ranges.asSequence()
            .flatMap { it.asSequence() }
            .filter { it in 0 until size }
            .distinct()
            .sorted()
            .toList()

    /**
     * Groups the keys of [keys] by their aligned line in one pass, keeping the map's iteration
     * order inside each line. Only lines in [selected] are kept.
     */
    private fun changedKeysByLine(
        keys: Collection<Long>,
        selected: Set<Int>,
        lineOf: (Long) -> Int,
    ): Map<Int, List<Long>> {
        val grouped = HashMap<Int, MutableList<Long>>()
        for (key in keys) {
            val line = lineOf(key)
            if (line !in selected) continue
            grouped.getOrPut(line) { ArrayList() }.add(key)
        }
        return grouped
    }

    private fun rowOf(key: Long): Int = (key ushr 32).toInt()

    private fun colOf(key: Long): Int = (key and 0xFFFF_FFFFL).toInt()

    private fun lineKind(target: List<Int?>, source: List<Int?>, index: Int): RevertPlan.Kind =
        when {
            target[index] != null && source[index] == null -> RevertPlan.Kind.ADDED_LINE
            target[index] == null && source[index] != null -> RevertPlan.Kind.DELETED_LINE
            else -> RevertPlan.Kind.CHANGED_LINE
        }

    // ------------------------------------------------------------------ sheets

    /** Reverting a rename needs the same worksheet on both sides under two names. */
    fun renamePlan(diff: SheetDiff, side: DiffSide): RevertPlan {
        val left = diff.left ?: return RevertPlan.NONE
        val right = diff.right ?: return RevertPlan.NONE
        val target = if (side == DiffSide.RIGHT) right else left
        val source = if (side == DiffSide.RIGHT) left else right
        if (target.name == source.name) return RevertPlan.NONE
        return RevertPlan(
            RevertPlan.Kind.RENAMED_SHEET,
            listOf(WorkbookEdit.RenameSheet(target.index, source.name)),
        )
    }

    /**
     * One step of reverting every change of one worksheet. The caller runs it in a loop: render
     * the edits, re-read the workbook, compare the sheets again and plan the next step. Values
     * and the values of added/deleted rows and columns are transferred, formatting is not.
     *
     * [targetSheetCount] is the number of sheets in the workbook that gets written; it places a
     * worksheet that is recreated on this side.
     */
    fun sheetPlan(
        diff: SheetDiff,
        side: DiffSide,
        left1904: Boolean,
        right1904: Boolean,
        targetSheetCount: Int,
    ): RevertPlan {
        val left = diff.left
        val right = diff.right
        val target = if (side == DiffSide.RIGHT) right else left
        val source = if (side == DiffSide.RIGHT) left else right
        if (target == null && source == null) return RevertPlan.NONE
        if (target == null) {
            return restoreSheet(source!!, side, left1904, right1904, targetSheetCount)
        }
        if (source == null) {
            return RevertPlan(RevertPlan.Kind.ADDED_SHEET, listOf(WorkbookEdit.DeleteSheet(target.index)))
        }
        val context = context(diff, side, left1904, right1904) ?: return RevertPlan.NONE
        val cells = changedCellsIn(context, 0 until diff.rows.size, 0 until diff.cols.size)
        if (cells.isNotEmpty()) return RevertPlan(RevertPlan.Kind.CHANGED_SHEET, cells)
        for (row in diff.rows.indices) {
            val plan = rowPlan(diff, side, row, left1904, right1904)
            if (plan.kind == RevertPlan.Kind.ADDED_LINE || plan.kind == RevertPlan.Kind.DELETED_LINE) return plan
        }
        for (column in diff.cols.indices) {
            val plan = columnPlan(diff, side, column, left1904, right1904)
            if (plan.kind == RevertPlan.Kind.ADDED_LINE || plan.kind == RevertPlan.Kind.DELETED_LINE) return plan
        }
        return RevertPlan.NONE
    }

    /**
     * Recreates a worksheet that exists only on the other side: an empty sheet at the position it
     * has there plus the values of its cells. Formats, widths, merged regions and formulas are
     * not restored - the same rule that restores a deleted row or column.
     */
    private fun restoreSheet(
        source: SheetModel,
        side: DiffSide,
        left1904: Boolean,
        right1904: Boolean,
        targetSheetCount: Int,
    ): RevertPlan {
        val position = source.index.coerceIn(0, maxOf(targetSheetCount, 0))
        val edits = ArrayList<WorkbookEdit>()
        edits += WorkbookEdit.InsertSheet(position, source.name)
        val source1904 = if (side == DiffSide.RIGHT) left1904 else right1904
        val target1904 = if (side == DiffSide.RIGHT) right1904 else left1904
        var restored = 0
        for (row in 0 until source.usedRows) {
            val rowModel = source.rows.getOrNull(row) ?: continue
            for (col in 0 until rowModel.cells.size) {
                val cell = rowModel.cellAt(col) ?: continue
                if (cell.kind == CellKind.BLANK) continue
                if (restored >= MAX_RESTORED_CELLS) {
                    return RevertPlan(RevertPlan.Kind.TOO_LARGE_SHEET, emptyList())
                }
                appendValue(edits, position, source, source1904, target1904, row, col, cell)
                restored++
            }
        }
        return RevertPlan(RevertPlan.Kind.DELETED_SHEET, edits)
    }

    // ------------------------------------------------------------------ journal

    /**
     * Journal edits for the changed cells inside [rows] x [cols], scanned in the order of
     * [keys] (by default every changed cell of the diff). The target cells are read and
     * compared at their original coordinates; [rowDelta]/[colDelta] shift only the coordinates
     * that are written, to account for structural edits emitted earlier in the same plan.
     */
    private fun changedCellsIn(
        context: Context,
        rows: IntRange,
        cols: IntRange,
        rowDelta: Int = 0,
        colDelta: Int = 0,
        keys: Collection<Long> = context.diff.changedCells.keys,
    ): List<WorkbookEdit> {
        val edits = ArrayList<WorkbookEdit>()
        for (key in keys) {
            val row = rowOf(key)
            val col = colOf(key)
            if (row !in rows || col !in cols) continue
            val targetRow = context.targetRows.getOrNull(row) ?: continue
            val sourceRow = context.sourceRows.getOrNull(row) ?: continue
            val targetCol = context.targetCols.getOrNull(col) ?: continue
            val sourceCol = context.sourceCols.getOrNull(col) ?: continue
            val source = context.sourceSheet.cell(sourceRow, sourceCol)
            val target = context.targetSheet.cell(targetRow, targetCol)
            // A formatting-only difference has no value to write: it cannot be reverted.
            if (isFormattingOnly(source, target)) continue
            appendValue(
                edits,
                context.sheetIndex,
                context.sourceSheet,
                context.source1904,
                context.target1904,
                targetRow + rowDelta,
                targetCol + colDelta,
                source,
            )
        }
        return edits
    }

    /**
     * Appends the journal edit that writes [source] into one cell. Shared with the merge writer,
     * which transfers theirs values (plus the number format and the date-system conversion) the
     * same way a diff revert does.
     */
    internal fun appendValue(
        out: MutableList<WorkbookEdit>,
        sheetIndex: Int,
        sourceSheet: SheetModel,
        source1904: Boolean,
        target1904: Boolean,
        row: Int,
        col: Int,
        source: CellModel?,
    ) {
        if (source == null) {
            out += WorkbookEdit.SetCell(sheetIndex, row, col, CellValue.Blank)
            return
        }
        when (source.kind) {
            CellKind.BLANK -> out += WorkbookEdit.SetCell(sheetIndex, row, col, CellValue.Blank)
            CellKind.TEXT -> out += WorkbookEdit.SetCell(sheetIndex, row, col, CellValue.Text(source.text))
            CellKind.BOOLEAN -> out += WorkbookEdit.SetCell(
                sheetIndex,
                row,
                col,
                CellValue.BooleanValue(source.text.equals("TRUE", ignoreCase = true)),
            )

            CellKind.ERROR -> {
                val error = runCatching { FormulaError.forString(source.text) }.getOrNull()
                out += if (error != null) {
                    WorkbookEdit.SetCell(sheetIndex, row, col, CellValue.ErrorValue(error.code))
                } else {
                    WorkbookEdit.SetCell(sheetIndex, row, col, CellValue.Text(source.text))
                }
            }

            CellKind.NUMBER -> {
                val value = source.numericValue ?: source.text.toDoubleOrNull()
                out += if (value == null) {
                    WorkbookEdit.SetCell(sheetIndex, row, col, CellValue.Text(source.text))
                } else {
                    WorkbookEdit.SetNumber(sheetIndex, row, col, value, numberFormat(sourceSheet, source))
                }
            }

            CellKind.DATE -> {
                val serial = source.numericValue ?: source.text.toDoubleOrNull()
                out += if (serial == null) {
                    WorkbookEdit.SetCell(sheetIndex, row, col, CellValue.Text(source.text))
                } else {
                    WorkbookEdit.SetNumber(
                        sheetIndex,
                        row,
                        col,
                        convertDateSerial(serial, source1904, target1904),
                        numberFormat(sourceSheet, source),
                    )
                }
            }
        }
    }

    internal fun numberFormat(sheet: SheetModel, cell: CellModel): String? {
        val format = cell.formatOverride ?: runCatching { sheet.styles[cell.styleId].dataFormat }.getOrNull()
        return format?.takeIf { it.isNotBlank() && !it.equals("General", ignoreCase = true) }
    }

    /**
     * Serial dates are stored in the workbook's own date system; writing a 1904 serial into a
     * 1900 workbook would shift the date by four years. Shifting the serial keeps the time part.
     */
    internal fun convertDateSerial(serial: Double, source1904: Boolean, target1904: Boolean): Double =
        if (source1904 == target1904) serial else serial + if (target1904) -DATE_SYSTEM_OFFSET else DATE_SYSTEM_OFFSET

    private fun isFormattingOnly(left: CellModel?, right: CellModel?): Boolean =
        (left == null || left.kind == CellKind.BLANK) && (right == null || right.kind == CellKind.BLANK)

    // ------------------------------------------------------------------ geometry

    private fun insertionRow(context: Context, aligned: Int): Int {
        for (index in aligned + 1 until context.targetRows.size) {
            context.targetRows[index]?.let { return it }
        }
        for (index in aligned - 1 downTo 0) {
            context.targetRows[index]?.let { return it + 1 }
        }
        return 0
    }

    private fun insertionColumn(context: Context, aligned: Int): Int {
        for (index in aligned + 1 until context.targetCols.size) {
            context.targetCols[index]?.let { return it }
        }
        for (index in aligned - 1 downTo 0) {
            context.targetCols[index]?.let { return it + 1 }
        }
        return 0
    }

    private fun context(diff: SheetDiff, side: DiffSide, left1904: Boolean, right1904: Boolean): Context? {
        val left = diff.left ?: return null
        val right = diff.right ?: return null
        val target = if (side == DiffSide.RIGHT) right else left
        val source = if (side == DiffSide.RIGHT) left else right
        return Context(
            diff = diff,
            targetSheet = target,
            sourceSheet = source,
            sheetIndex = target.index,
            targetRows = diff.rows.map { if (side == DiffSide.RIGHT) it.right else it.left },
            sourceRows = diff.rows.map { if (side == DiffSide.RIGHT) it.left else it.right },
            targetCols = diff.cols.map { if (side == DiffSide.RIGHT) it.right else it.left },
            sourceCols = diff.cols.map { if (side == DiffSide.RIGHT) it.left else it.right },
            source1904 = if (side == DiffSide.RIGHT) left1904 else right1904,
            target1904 = if (side == DiffSide.RIGHT) right1904 else left1904,
        )
    }

    private class Context(
        val diff: SheetDiff,
        val targetSheet: SheetModel,
        val sourceSheet: SheetModel,
        val sheetIndex: Int,
        val targetRows: List<Int?>,
        val sourceRows: List<Int?>,
        val targetCols: List<Int?>,
        val sourceCols: List<Int?>,
        val source1904: Boolean,
        val target1904: Boolean,
    )
}
