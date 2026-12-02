package org.cprime.xlsviewer.edit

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
}
