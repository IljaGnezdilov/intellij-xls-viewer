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
    ): RevertPlan {
        val context = context(diff, side, left1904, right1904) ?: return RevertPlan.NONE
        val edits = changedCellsIn(context, range.startRow..range.endRow, range.startCol..range.endCol)
        return if (edits.isEmpty()) RevertPlan.NONE else RevertPlan(RevertPlan.Kind.CELLS, edits)
    }

    /**
     * Reverts one aligned row on [side]: removes it when the target has it and the other side
     * does not, restores it from the other side when it is missing, or reverts its changed cells.
     * A whole run of added/deleted rows is reverted row by row, as the user clicks each row.
     */
    fun rowPlan(
        diff: SheetDiff,
        side: DiffSide,
        row: Int,
        left1904: Boolean,
        right1904: Boolean,
    ): RevertPlan {
        val context = context(diff, side, left1904, right1904) ?: return RevertPlan.NONE
        if (row !in diff.rows.indices) return RevertPlan.NONE
        val targetRow = context.targetRows[row]
        val sourceRow = context.sourceRows[row]
        when {
            targetRow != null && sourceRow == null -> return RevertPlan(
                RevertPlan.Kind.ADDED_LINE,
                listOf(WorkbookEdit.DeleteRows(context.sheetIndex, targetRow, 1)),
            )

            targetRow == null && sourceRow != null -> {
                val insertAt = insertionRow(context, row)
                val edits = ArrayList<WorkbookEdit>(1 + diff.cols.size)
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
                return RevertPlan(RevertPlan.Kind.DELETED_LINE, edits)
            }

            else -> {
                val edits = changedCellsIn(context, row..row, 0 until diff.cols.size)
                return if (edits.isEmpty()) RevertPlan.NONE else RevertPlan(RevertPlan.Kind.CHANGED_LINE, edits)
            }
        }
    }

    /** Column counterpart of [rowPlan]. */
    fun columnPlan(
        diff: SheetDiff,
        side: DiffSide,
        column: Int,
        left1904: Boolean,
        right1904: Boolean,
    ): RevertPlan {
        val context = context(diff, side, left1904, right1904) ?: return RevertPlan.NONE
        if (column !in diff.cols.indices) return RevertPlan.NONE
        val targetCol = context.targetCols[column]
        val sourceCol = context.sourceCols[column]
        when {
            targetCol != null && sourceCol == null -> return RevertPlan(
                RevertPlan.Kind.ADDED_LINE,
                listOf(WorkbookEdit.DeleteColumns(context.sheetIndex, targetCol, 1)),
            )

            targetCol == null && sourceCol != null -> {
                val insertAt = insertionColumn(context, column)
                val edits = ArrayList<WorkbookEdit>(1 + diff.rows.size)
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
                return RevertPlan(RevertPlan.Kind.DELETED_LINE, edits)
            }

            else -> {
                val edits = changedCellsIn(context, 0 until diff.rows.size, column..column)
                return if (edits.isEmpty()) RevertPlan.NONE else RevertPlan(RevertPlan.Kind.CHANGED_LINE, edits)
            }
        }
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

    private fun changedCellsIn(context: Context, rows: IntRange, cols: IntRange): List<WorkbookEdit> {
        val edits = ArrayList<WorkbookEdit>()
        for (key in context.diff.changedCells.keys) {
            val row = (key ushr 32).toInt()
            val col = (key and 0xFFFF_FFFFL).toInt()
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
                targetRow,
                targetCol,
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
