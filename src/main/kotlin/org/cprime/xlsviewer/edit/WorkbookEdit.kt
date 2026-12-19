package org.cprime.xlsviewer.edit

import org.cprime.xlsviewer.model.CellStyleModel
import java.time.LocalDate

/**
 * A value typed into a cell. Dates are stored separately from numbers because Excel needs a
 * date number format for them; [DateValue.format] is the Excel number format to apply.
 */
sealed interface CellValue {
    data object Blank : CellValue

    data class Text(val value: String) : CellValue

    data class Number(val value: Double) : CellValue

    data class BooleanValue(val value: Boolean) : CellValue

    data class DateValue(val value: LocalDate, val format: String) : CellValue

    /** Excel error value, for example `#DIV/0!`; the code is a [org.apache.poi.ss.usermodel.FormulaError] constant. */
    data class ErrorValue(val code: Byte) : CellValue
}

/**
 * One reversible change in the editor journal. The journal is replayed against the bytes the
 * file had when it was opened, so a save always produces a valid workbook built by POI.
 */
sealed interface WorkbookEdit {
    val sheetIndex: Int

    data class SetCell(
        override val sheetIndex: Int,
        val row: Int,
        val col: Int,
        val value: CellValue,
    ) : WorkbookEdit

    /**
     * Writes a numeric value and, when given, the number format it should be displayed with.
     * Used by the diff revert: a changed cell on the other side may differ only by its number or
     * date format, and the displayed text (which the diff compares) has to match afterwards.
     * Only the format is borrowed - font, fill and borders stay those of the target workbook.
     */
    data class SetNumber(
        override val sheetIndex: Int,
        val row: Int,
        val col: Int,
        val value: Double,
        val format: String? = null,
    ) : WorkbookEdit

    /**
     * Applies an existing cell style of the same workbook to one cell.
     *
     * [xfIndex] is the XF record index, the same value as [org.cprime.xlsviewer.model.CellModel.styleId].
     * Reusing the record keeps every part of the formatting, including the parts the viewer does
     * not model (patterns, protection, diagonal borders).
     */
    data class SetCellFormat(
        override val sheetIndex: Int,
        val row: Int,
        val col: Int,
        val xfIndex: Int,
    ) : WorkbookEdit

    /**
     * Applies formatting described by the model to one cell.
     *
     * Used when a block is pasted from another workbook: the style has no XF record in this
     * workbook, so [WorkbookWriter] creates one from the description and reuses it for every
     * cell that asks for the same appearance.
     */
    data class SetCellStyle(
        override val sheetIndex: Int,
        val row: Int,
        val col: Int,
        val style: CellStyleModel,
    ) : WorkbookEdit

    /** Resets every cell in the range to the workbook default style, keeping values. */
    data class ClearFormat(
        override val sheetIndex: Int,
        val startRow: Int,
        val endRow: Int,
        val startCol: Int,
        val endCol: Int,
    ) : WorkbookEdit

    /** Removes values and formulas in the range, keeping the cell styles. */
    data class ClearValues(
        override val sheetIndex: Int,
        val startRow: Int,
        val endRow: Int,
        val startCol: Int,
        val endCol: Int,
    ) : WorkbookEdit

    data class InsertRows(
        override val sheetIndex: Int,
        val row: Int,
        val count: Int,
    ) : WorkbookEdit

    data class DeleteRows(
        override val sheetIndex: Int,
        val row: Int,
        val count: Int,
    ) : WorkbookEdit

    data class InsertColumns(
        override val sheetIndex: Int,
        val col: Int,
        val count: Int,
    ) : WorkbookEdit

    data class DeleteColumns(
        override val sheetIndex: Int,
        val col: Int,
        val count: Int,
    ) : WorkbookEdit

    /**
     * Sets the height of every listed row, or resets the listed rows to the workbook default
     * height when [heightPx] is `null`. The rows are written with POI's twips-based row height;
     * a reset only touches rows that exist in the workbook, because a missing row already has
     * the default height.
     */
    data class SetRowHeights(
        override val sheetIndex: Int,
        /** Unique, ascending row indexes within the target sheet. */
        val rows: List<Int>,
        /** Model px at 100% zoom; null = reset to the workbook default height. */
        val heightPx: Float?,
    ) : WorkbookEdit

    /**
     * Sets the width of every listed column, or resets the listed columns to the workbook default
     * width when [widthPx] is `null`. A reset writes the workbook default width explicitly,
     * because POI has no public way to drop a column's `COLINFO`/`<col>` record.
     */
    data class SetColumnWidths(
        override val sheetIndex: Int,
        /** Unique, ascending column indexes within the target sheet. */
        val columns: List<Int>,
        /** Model px at 100% zoom; null = reset to the workbook default width. */
        val widthPx: Float?,
    ) : WorkbookEdit

    /**
     * Freezes the [rows] top rows and the [cols] left columns, replacing any existing freeze or
     * split pane; `(0, 0)` removes the freeze. The clicked cell becomes the first unfrozen cell:
     * `rows` and `cols` are the click row and column, which is POI's
     * `createFreezePane(colSplit = cols, rowSplit = rows)`.
     */
    data class SetFreezePanes(
        override val sheetIndex: Int,
        val rows: Int,
        val cols: Int,
    ) : WorkbookEdit

    /**
     * Renames a worksheet. The name is validated by [SheetNames] before the edit is planned;
     * the writer validates it again against the workbook the journal is replayed on.
     */
    data class RenameSheet(
        override val sheetIndex: Int,
        val name: String,
    ) : WorkbookEdit

    /**
     * Creates an empty worksheet. [sheetIndex] is the position (and therefore the index) the
     * new sheet gets: the sheets after it move one index down.
     */
    data class InsertSheet(
        override val sheetIndex: Int,
        val name: String,
    ) : WorkbookEdit

    /** Removes a worksheet; the sheets after it move one index up. */
    data class DeleteSheet(override val sheetIndex: Int) : WorkbookEdit
}
