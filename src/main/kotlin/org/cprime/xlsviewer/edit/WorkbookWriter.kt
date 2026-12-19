package org.cprime.xlsviewer.edit

import org.apache.poi.hssf.usermodel.HSSFCell
import org.apache.poi.hssf.usermodel.HSSFCellStyle
import org.apache.poi.hssf.usermodel.HSSFComment
import org.apache.poi.hssf.usermodel.HSSFHyperlink
import org.apache.poi.hssf.usermodel.HSSFRichTextString
import org.apache.poi.hssf.usermodel.HSSFRow
import org.apache.poi.hssf.usermodel.HSSFSheet
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellStyle
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.Date1904Support
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.ss.usermodel.FormulaError
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.SheetVisibility
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.ss.util.CellRangeAddress
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.parse.CellFormatting
import org.cprime.xlsviewer.parse.LineMetrics
import org.cprime.xlsviewer.parse.WorkbookFormat
import org.cprime.xlsviewer.parse.WorkbookParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class EditException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Replays the editor journal against the bytes that were loaded from disk. POI performs the
 * actual workbook changes, so formulas, merged regions, hyperlinks, conditional formatting and
 * all untouched workbook parts are handled by the same library that reads them.
 */
object WorkbookWriter {

    fun render(source: ByteArray, edits: List<WorkbookEdit>, locale: Locale = Locale.getDefault()): ByteArray {
        if (edits.isEmpty()) return source
        val format = WorkbookParser.formatOf(source)
        val workbook = openWorkbook(source, format)
        return workbook.use { book ->
            val styleCache = HashMap<StyleKey, CellStyle>()
            val portableStyles = PortableStyles(book)
            for (edit in edits) {
                applyEdit(book, edit, styleCache, portableStyles)
            }
            recalculateFormulas(book)
            ByteArrayOutputStream().use { output ->
                book.write(output)
                output.toByteArray()
            }
        }
    }

    private fun openWorkbook(source: ByteArray, format: WorkbookFormat): Workbook = try {
        when (format) {
            WorkbookFormat.XLS -> HSSFWorkbook(ByteArrayInputStream(source))
            WorkbookFormat.XLSX -> XSSFWorkbook(ByteArrayInputStream(source))
        }
    } catch (throwable: Throwable) {
        throw EditException("Cannot open the workbook for editing: ${throwable.message ?: throwable.javaClass.simpleName}", throwable)
    }

    private fun applyEdit(
        workbook: Workbook,
        edit: WorkbookEdit,
        styleCache: MutableMap<StyleKey, CellStyle>,
        portableStyles: PortableStyles,
    ) {
        try {
            when (edit) {
                is WorkbookEdit.InsertSheet -> insertSheet(workbook, edit)
                is WorkbookEdit.DeleteSheet -> deleteSheet(workbook, edit)
                is WorkbookEdit.RenameSheet -> renameSheet(workbook, edit)
                is WorkbookEdit.SetCell,
                is WorkbookEdit.SetNumber,
                is WorkbookEdit.SetCellFormat,
                is WorkbookEdit.SetCellStyle,
                is WorkbookEdit.ClearFormat,
                is WorkbookEdit.ClearValues,
                is WorkbookEdit.InsertRows,
                is WorkbookEdit.DeleteRows,
                is WorkbookEdit.InsertColumns,
                is WorkbookEdit.DeleteColumns,
                is WorkbookEdit.SetRowHeights,
                is WorkbookEdit.SetColumnWidths,
                is WorkbookEdit.SetFreezePanes,
                -> {
                    val sheet = runCatching { workbook.getSheetAt(edit.sheetIndex) }.getOrNull()
                        ?: throw EditException("Sheet #${edit.sheetIndex + 1} does not exist")
                    applySheetEdit(sheet, edit, styleCache, portableStyles)
                }
            }
        } catch (editFailure: EditException) {
            throw editFailure
        } catch (throwable: Throwable) {
            throw EditException("Cannot apply the change: ${throwable.message ?: throwable.javaClass.simpleName}", throwable)
        }
    }

    private fun applySheetEdit(
        sheet: Sheet,
        edit: WorkbookEdit,
        styleCache: MutableMap<StyleKey, CellStyle>,
        portableStyles: PortableStyles,
    ) {
        when (edit) {
            is WorkbookEdit.SetCell -> applySetCell(sheet, edit, styleCache)
            is WorkbookEdit.SetNumber -> applySetNumber(sheet, edit, styleCache)
            is WorkbookEdit.SetCellFormat -> applyCellFormat(sheet, edit)
            is WorkbookEdit.SetCellStyle -> applyCellStyle(sheet, edit, portableStyles)
            is WorkbookEdit.ClearFormat -> clearFormat(sheet, edit)
            is WorkbookEdit.ClearValues -> clearValues(sheet, edit)
            is WorkbookEdit.InsertRows -> insertRows(sheet, edit.row, edit.count)
            is WorkbookEdit.DeleteRows -> deleteRows(sheet, edit.row, edit.count)
            is WorkbookEdit.InsertColumns -> insertColumns(sheet, edit.col, edit.count)
            is WorkbookEdit.DeleteColumns -> deleteColumns(sheet, edit.col, edit.count)
            is WorkbookEdit.SetRowHeights -> setRowHeights(sheet, edit)
            is WorkbookEdit.SetColumnWidths -> setColumnWidths(sheet, edit)
            is WorkbookEdit.SetFreezePanes -> setFreezePanes(sheet, edit)
            is WorkbookEdit.InsertSheet, is WorkbookEdit.DeleteSheet, is WorkbookEdit.RenameSheet -> Unit
        }
    }

    // ------------------------------------------------------------------ sheets

    /**
     * Adds an empty worksheet at the requested position. POI always appends a new sheet, so it
     * is moved afterwards; the name is validated against the workbook being written, which may
     * differ from the model the journal was planned on if the file changed unexpectedly.
     */
    private fun insertSheet(workbook: Workbook, edit: WorkbookEdit.InsertSheet) {
        val count = workbook.numberOfSheets
        if (edit.sheetIndex !in 0..count) {
            throw EditException("Sheet position ${edit.sheetIndex + 1} is outside the workbook")
        }
        val name = checkedSheetName(workbook, edit.name, exceptIndex = -1)
        val sheet = workbook.createSheet(name)
        if (edit.sheetIndex < workbook.numberOfSheets - 1) {
            workbook.setSheetOrder(sheet.sheetName, edit.sheetIndex)
        }
    }

    /**
     * Removes a worksheet. A workbook needs at least one sheet, and Excel refuses to open one
     * without a single visible sheet, so deleting the last visible sheet is refused as well.
     */
    private fun deleteSheet(workbook: Workbook, edit: WorkbookEdit.DeleteSheet) {
        if (edit.sheetIndex !in 0 until workbook.numberOfSheets) {
            throw EditException("Sheet #${edit.sheetIndex + 1} does not exist")
        }
        if (workbook.numberOfSheets <= 1) {
            throw EditException(XlsViewerBundle.message("edit.error.lastSheet"))
        }
        val deletingVisible = runCatching {
            workbook.getSheetVisibility(edit.sheetIndex) == SheetVisibility.VISIBLE
        }.getOrDefault(true)
        if (deletingVisible) {
            val visible = (0 until workbook.numberOfSheets).count { index ->
                runCatching { workbook.getSheetVisibility(index) == SheetVisibility.VISIBLE }.getOrDefault(true)
            }
            if (visible <= 1) throw EditException(XlsViewerBundle.message("edit.error.lastVisibleSheet"))
        }
        workbook.removeSheetAt(edit.sheetIndex)
    }

    private fun renameSheet(workbook: Workbook, edit: WorkbookEdit.RenameSheet) {
        if (edit.sheetIndex !in 0 until workbook.numberOfSheets) {
            throw EditException("Sheet #${edit.sheetIndex + 1} does not exist")
        }
        if (workbook.getSheetName(edit.sheetIndex) == edit.name) return
        val name = checkedSheetName(workbook, edit.name, exceptIndex = edit.sheetIndex)
        workbook.setSheetName(edit.sheetIndex, name)
    }

    private fun checkedSheetName(workbook: Workbook, name: String, exceptIndex: Int): String {
        val others = (0 until workbook.numberOfSheets)
            .filter { it != exceptIndex }
            .mapNotNull { index -> runCatching { workbook.getSheetName(index) }.getOrNull() }
        SheetNames.problem(name, others)?.let { throw EditException(it) }
        return name
    }

    // ------------------------------------------------------------------ cell values

    private fun applySetNumber(sheet: Sheet, edit: WorkbookEdit.SetNumber, styleCache: MutableMap<StyleKey, CellStyle>) {
        val maxRows = sheet.workbook.spreadsheetVersion.lastRowIndex
        val maxCols = sheet.workbook.spreadsheetVersion.lastColumnIndex
        if (edit.row !in 0..maxRows || edit.col !in 0..maxCols) {
            throw EditException("Cell ${edit.row + 1}:${edit.col + 1} is outside the sheet")
        }
        val row = sheet.getRow(edit.row) ?: sheet.createRow(edit.row)
        val cell = row.getCell(edit.col) ?: row.createCell(edit.col)
        cell.setBlank()
        cell.setCellValue(edit.value)
        val format = edit.format ?: return
        applyDateFormat(sheet.workbook, cell, format, styleCache)
    }

    private fun applySetCell(sheet: Sheet, edit: WorkbookEdit.SetCell, styleCache: MutableMap<StyleKey, CellStyle>) {
        val maxRows = sheet.workbook.spreadsheetVersion.lastRowIndex
        val maxCols = sheet.workbook.spreadsheetVersion.lastColumnIndex
        if (edit.row !in 0..maxRows || edit.col !in 0..maxCols) {
            throw EditException("Cell ${edit.row + 1}:${edit.col + 1} is outside the sheet")
        }
        val row = sheet.getRow(edit.row) ?: sheet.createRow(edit.row)
        val cell = row.getCell(edit.col) ?: row.createCell(edit.col)
        // Clearing first removes a formula; setting a value on a formula cell is not reliable.
        cell.setBlank()
        when (val value = edit.value) {
            CellValue.Blank -> Unit
            is CellValue.Text -> cell.setCellValue(value.value)
            is CellValue.Number -> cell.setCellValue(value.value)
            is CellValue.BooleanValue -> cell.setCellValue(value.value)
            is CellValue.DateValue -> {
                applyDateFormat(sheet.workbook, cell, value.format, styleCache)
                cell.setCellValue(DateUtil.getExcelDate(value.value, uses1904Dates(sheet.workbook)))
            }

            is CellValue.ErrorValue -> cell.setCellErrorValue(value.code)
        }
    }

    /**
     * Applies an existing style record to one cell. The index comes from the same workbook
     * (the viewer only copies formatting inside one workbook); an unknown index falls back to
     * the default style instead of failing the whole save.
     */
    private fun applyCellFormat(sheet: Sheet, edit: WorkbookEdit.SetCellFormat) {
        val maxRows = sheet.workbook.spreadsheetVersion.lastRowIndex
        val maxCols = sheet.workbook.spreadsheetVersion.lastColumnIndex
        if (edit.row !in 0..maxRows || edit.col !in 0..maxCols) {
            throw EditException("Cell ${edit.row + 1}:${edit.col + 1} is outside the sheet")
        }
        val row = sheet.getRow(edit.row) ?: sheet.createRow(edit.row)
        val cell = row.getCell(edit.col) ?: row.createCell(edit.col)
        cell.cellStyle = cellStyleAt(sheet.workbook, edit.xfIndex)
    }

    /**
     * Applies formatting that was copied from another workbook. The style has no XF record here,
     * so one is created from the description - once per distinct appearance, because
     * [PortableStyles] caches what it built.
     */
    private fun applyCellStyle(sheet: Sheet, edit: WorkbookEdit.SetCellStyle, portableStyles: PortableStyles) {
        val maxRows = sheet.workbook.spreadsheetVersion.lastRowIndex
        val maxCols = sheet.workbook.spreadsheetVersion.lastColumnIndex
        if (edit.row !in 0..maxRows || edit.col !in 0..maxCols) {
            throw EditException("Cell ${edit.row + 1}:${edit.col + 1} is outside the sheet")
        }
        val row = sheet.getRow(edit.row) ?: sheet.createRow(edit.row)
        val cell = row.getCell(edit.col) ?: row.createCell(edit.col)
        cell.cellStyle = portableStyles.cellStyle(edit.style)
    }

    private fun clearFormat(sheet: Sheet, edit: WorkbookEdit.ClearFormat) {
        for (row in sheet) {
            if (row.rowNum < edit.startRow || row.rowNum > edit.endRow) continue
            val last = min(row.lastCellNum.toInt() - 1, edit.endCol)
            for (col in max(edit.startCol, 0)..last) {
                val cell = row.getCell(col) ?: continue
                // null removes the cell-level style completely, so the cell falls back to the
                // workbook (and row/column) default instead of an arbitrary XF index.
                cell.cellStyle = null
            }
        }
    }

    private fun clearValues(sheet: Sheet, edit: WorkbookEdit.ClearValues) {
        for (row in sheet) {
            if (row.rowNum < edit.startRow || row.rowNum > edit.endRow) continue
            val last = min(row.lastCellNum.toInt() - 1, edit.endCol)
            for (col in max(edit.startCol, 0)..last) {
                // setBlank keeps the style of the cell, which is what "clear contents" means.
                row.getCell(col)?.setBlank()
            }
        }
    }

    private fun cellStyleAt(workbook: Workbook, index: Int): CellStyle =
        if (index in 0 until workbook.numCellStyles) {
            workbook.getCellStyleAt(index)
        } else {
            workbook.getCellStyleAt(0)
        }

    private fun applyDateFormat(
        workbook: Workbook,
        cell: Cell,
        format: String,
        styleCache: MutableMap<StyleKey, CellStyle>,
    ) {
        val base = cell.cellStyle ?: return
        val currentFormat = runCatching { base.dataFormatString }.getOrDefault("General")
        if (currentFormat == format && CellFormatting.isDateFormat(base.dataFormat.toInt(), currentFormat)) return
        val key = StyleKey(base.index.toInt(), format)
        val style = styleCache.getOrPut(key) {
            workbook.createCellStyle().apply {
                cloneStyleFrom(base)
                dataFormat = workbook.createDataFormat().getFormat(format)
            }
        }
        cell.cellStyle = style
    }

    // ------------------------------------------------------------------ rows

    private fun insertRows(sheet: Sheet, row: Int, count: Int) {
        verifyCount(count)
        val maxRow = sheet.workbook.spreadsheetVersion.lastRowIndex
        if (row !in 0..maxRow) throw EditException("Row ${row + 1} is outside the sheet")
        if (row + count > maxRow + 1) throw EditException("The sheet cannot hold another $count row(s)")
        val regions = takeMergedRegions(sheet)
        val lastRow = lastRowToShift(sheet, regions)
        if (lastRow >= row) {
            if (lastRow + count > maxRow) {
                // Pass the number as text: MessageFormat would group the digits ("65,536").
                throw EditException(XlsViewerBundle.message("edit.error.noRoomForRows", "${lastRow + 1}"))
            }
            val layout = (sheet as? HSSFSheet)?.let { rowLayout(it, lastRow) }
            sheet.shiftRows(row, lastRow, count, false, false)
            if (sheet is HSSFSheet && layout != null) {
                restoreRowLayout(sheet, layout, row, count, lastRow, insert = true)
            }
        }
        restoreMergedRegions(sheet, regions.mapNotNull { shiftRegionRows(it, row, count, insert = true) })
        adjustFreezePaneForRows(sheet, row, count, insert = true)
        ensureInsertedRowsVisible(sheet, row + count - 1)
    }

    private fun deleteRows(sheet: Sheet, row: Int, count: Int) {
        verifyCount(count)
        val maxRow = sheet.workbook.spreadsheetVersion.lastRowIndex
        if (row !in 0..maxRow) throw EditException("Row ${row + 1} is outside the sheet")
        val regions = takeMergedRegions(sheet)
        val lastRow = lastRowToShift(sheet, regions)
        val end = row + count - 1
        if (end < lastRow) {
            val layout = (sheet as? HSSFSheet)?.let { rowLayout(it, lastRow) }
            sheet.shiftRows(end + 1, lastRow, -count)
            // With fewer rows below the deleted range than its length, the moved rows do not
            // overwrite every deleted row; the rest would keep their old cells.
            val leftover = lastRow - count + 1
            if (leftover <= end) {
                for (index in leftover..end) {
                    sheet.getRow(index)?.let { sheet.removeRow(it) }
                }
            }
            if (sheet is HSSFSheet && layout != null) {
                restoreRowLayout(sheet, layout, row, count, lastRow, insert = false)
            }
        } else if (row <= lastRow) {
            for (index in min(end, lastRow) downTo row) {
                sheet.getRow(index)?.let { sheet.removeRow(it) }
            }
        }
        restoreMergedRegions(sheet, regions.mapNotNull { shiftRegionRows(it, row, count, insert = false) })
        adjustFreezePaneForRows(sheet, row, count, insert = false)
    }

    /**
     * Snapshot of the explicit row height and hidden flag of every row record in `0..lastRow`,
     * used to repair the HSSF row layout after a row shift. Missing row records carry the sheet
     * default height and are not hidden. Only HSSF needs this: XSSF `shiftRows` moves the whole
     * `CTRow` including `ht`, `customHeight` and `hidden`, while HSSF's
     * `shiftRows(..., copyRowHeight = false, ...)` moves only the cell records and leaves the
     * `RowRecord` height and hidden flag at their old indexes.
     */
    private data class RowLayout(val heights: ShortArray, val zeroHeight: BooleanArray)

    private fun rowLayout(sheet: HSSFSheet, lastRow: Int): RowLayout {
        val heights = ShortArray(lastRow + 1) { sheet.defaultRowHeight }
        val zeroHeight = BooleanArray(lastRow + 1)
        for (index in 0..lastRow) {
            val row = sheet.getRow(index) ?: continue
            heights[index] = row.height
            zeroHeight[index] = row.zeroHeight
        }
        return RowLayout(heights, zeroHeight)
    }

    /**
     * Rewrites the height and hidden flag of the rows affected by a row shift from [layout]:
     * - insert at `row`: rows from `row` on move `count` positions down and the new rows in
     *   `row until row + count` get the default height and are shown;
     * - delete at `row`: rows after the deleted range move `count` positions up and the empty
     *   records left behind at the tail are reset to the default height and shown.
     *
     * A row with the sheet default height is restored with `setHeight(-1)` so it stays a
     * standard-height row instead of becoming a custom-height record. XSSF is not handled here:
     * its `shiftRows` already moves the `CTRow` sizes itself.
     */
    private fun restoreRowLayout(
        sheet: HSSFSheet,
        layout: RowLayout,
        row: Int,
        count: Int,
        lastRow: Int,
        insert: Boolean,
    ) {
        val defaultHeight = sheet.defaultRowHeight
        val maxRow = sheet.workbook.spreadsheetVersion.lastRowIndex
        val limit = if (insert) min(lastRow + count, maxRow) else lastRow
        for (index in row..limit) {
            val source = if (insert) {
                when {
                    index < row + count -> -1
                    else -> index - count
                }
            } else {
                when {
                    index <= lastRow - count -> index + count
                    else -> -1
                }
            }
            val target = sheet.getRow(index) ?: continue
            if (source in 0..lastRow) {
                val height = layout.heights[source]
                if (height == defaultHeight) target.setHeight((-1).toShort()) else target.setHeight(height)
                target.zeroHeight = layout.zeroHeight[source]
            } else {
                target.setHeight((-1).toShort())
                target.zeroHeight = false
            }
        }
    }

    /**
     * Applies row heights from the model's pixels. A `null` height resets each listed row to the
     * workbook default height: `Row.setHeight(-1)` makes HSSF mark the row as standard height and
     * XSSF remove its cached height and custom-height flag, while a row that does not exist yet
     * already has the default height and is left alone.
     */
    private fun setRowHeights(sheet: Sheet, edit: WorkbookEdit.SetRowHeights) {
        val maxRow = sheet.workbook.spreadsheetVersion.lastRowIndex
        for (row in edit.rows) {
            if (row !in 0..maxRow) throw EditException("Row ${row + 1} is outside the sheet")
            val twips = edit.heightPx?.let { LineMetrics.rowHeightTwips(it) }
            if (twips == null) {
                sheet.getRow(row)?.setHeight((-1).toShort())
            } else {
                val rowObj = sheet.getRow(row) ?: sheet.createRow(row)
                rowObj.setHeight(twips.toShort())
            }
        }
    }

    /**
     * Last row a row shift has to touch: a row that has a cell record - a formatted blank cell
     * counts, it is part of the sheet layout - or a merged region.
     *
     * `Sheet.lastRowNum` is not that row. Some writers keep empty row records down to the very
     * last row of the sheet (a 300-row `.xls` from such an exporter reports row 65536 as its last
     * row), and those records hold no cell at all. They used to make every row insert fail with
     * "the sheet cannot hold another row" and turned a row delete into a 65k-row rewrite, because
     * POI's row shifter materialises every record in the range it is given. Only the rows that
     * carry something have to move; the empty tail stays where it is.
     */
    private fun lastRowToShift(sheet: Sheet, regions: List<CellRangeAddress>): Int {
        var last = lastRowWithCells(sheet)
        for (region in regions) {
            if (region.lastRow > last) last = region.lastRow
        }
        return last
    }

    /**
     * Last row that has at least one cell record, or -1 for a sheet with no cells at all.
     * `lastRowNum` is the upper bound, and for a normal sheet the walk stops at once; a sheet
     * whose empty row records reach the bottom of the file is walked down to its real content.
     */
    private fun lastRowWithCells(sheet: Sheet): Int {
        var index = sheet.lastRowNum
        while (index >= 0 && (sheet.getRow(index)?.physicalNumberOfCells ?: 0) == 0) index--
        return index
    }

    private fun shiftRegionRows(
        region: CellRangeAddress,
        row: Int,
        count: Int,
        insert: Boolean,
    ): CellRangeAddress? {
        val start = region.firstRow
        val end = region.lastRow
        if (insert) {
            return when {
                end < row -> copy(region)
                start >= row -> CellRangeAddress(start + count, end + count, region.firstColumn, region.lastColumn)
                else -> CellRangeAddress(start, end + count, region.firstColumn, region.lastColumn)
            }
        }

        val deletedEnd = row + count - 1
        if (end < row) return copy(region)
        if (start > deletedEnd) {
            return CellRangeAddress(start - count, end - count, region.firstColumn, region.lastColumn)
        }
        val newStart = if (start < row) start else max(row, start - count)
        val newEnd = if (end > deletedEnd) end - count else row - 1
        if (newStart > newEnd) return null
        val shifted = CellRangeAddress(newStart, newEnd, region.firstColumn, region.lastColumn)
        return shifted.takeUnless { it.firstRow == it.lastRow && it.firstColumn == it.lastColumn }
    }

    // ------------------------------------------------------------------ columns

    private fun insertColumns(sheet: Sheet, col: Int, count: Int) {
        verifyCount(count)
        val maxCol = sheet.workbook.spreadsheetVersion.lastColumnIndex
        if (col !in 0..maxCol) throw EditException("Column ${col + 1} is outside the sheet")
        if (col + count > maxCol + 1) throw EditException("The sheet cannot hold another $count column(s)")
        val regions = takeMergedRegions(sheet)
        val lastCellCol = lastUsedColumn(sheet)
        val layoutLastCol = max(lastCellCol, regions.maxOfOrNull { it.lastColumn } ?: -1)
        if (layoutLastCol >= col) {
            if (layoutLastCol + count > maxCol) throw EditException("The sheet cannot hold another $count column(s)")
            val widths = columnLayout(sheet, layoutLastCol)
            if (lastCellCol >= col) shiftColumnsRight(sheet, col, lastCellCol, count)
            restoreColumnLayout(sheet, widths, col, count, layoutLastCol, insert = true)
        }
        restoreMergedRegions(sheet, regions.mapNotNull { shiftRegionColumns(it, col, count, insert = true) })
        adjustFreezePaneForColumns(sheet, col, count, insert = true)
        ensureInsertedColumnsVisible(sheet, col + count - 1)
    }

    private fun deleteColumns(sheet: Sheet, col: Int, count: Int) {
        verifyCount(count)
        val maxCol = sheet.workbook.spreadsheetVersion.lastColumnIndex
        if (col !in 0..maxCol) throw EditException("Column ${col + 1} is outside the sheet")
        val regions = takeMergedRegions(sheet)
        val lastCellCol = lastUsedColumn(sheet)
        val layoutLastCol = max(lastCellCol, regions.maxOfOrNull { it.lastColumn } ?: -1)
        if (layoutLastCol >= col) {
            val widths = columnLayout(sheet, layoutLastCol)
            val deletedEnd = col + count - 1
            if (lastCellCol >= col) {
                if (deletedEnd < lastCellCol) {
                    shiftColumnsLeft(sheet, col + count, lastCellCol, count, col)
                    // Same as row deletes: when the columns below the deleted range are fewer
                    // than its length, part of the range is not overwritten and keeps its cells.
                    val leftover = lastCellCol - count + 1
                    if (leftover <= deletedEnd) {
                        for (row in sheet) {
                            for (index in leftover..deletedEnd) {
                                row.getCell(index)?.let { row.removeCell(it) }
                            }
                        }
                    }
                } else {
                    for (row in sheet) {
                        for (index in col..lastCellCol) {
                            row.getCell(index)?.let { row.removeCell(it) }
                        }
                    }
                }
            }
            restoreColumnLayout(sheet, widths, col, count, layoutLastCol, insert = false)
        }
        restoreMergedRegions(sheet, regions.mapNotNull { shiftRegionColumns(it, col, count, insert = false) })
        adjustFreezePaneForColumns(sheet, col, count, insert = false)
    }

    /**
     * Applies column widths from the model's pixels. A `null` width resets each listed column to
     * the workbook default width by writing that width explicitly: POI has no public API to drop
     * a column's `COLINFO`/`<col>` record.
     */
    private fun setColumnWidths(sheet: Sheet, edit: WorkbookEdit.SetColumnWidths) {
        val maxCol = sheet.workbook.spreadsheetVersion.lastColumnIndex
        for (col in edit.columns) {
            if (col !in 0..maxCol) throw EditException("Column ${col + 1} is outside the sheet")
            val units = edit.widthPx?.let { LineMetrics.columnWidthUnits(it) }
                ?: defaultColumnWidth(sheet).coerceIn(0, 255 * 256)
            sheet.setColumnWidth(col, units.coerceIn(0, 255 * 256))
        }
    }

    private fun shiftColumnsRight(sheet: Sheet, col: Int, last: Int, count: Int) {
        if (sheet !is HSSFSheet) {
            sheet.shiftColumns(col, last, count)
            return
        }
        val blankCells = takeBlankCells(sheet)
        val affectedRows = affectedRows(sheet, col)
        sheet.shiftColumns(col, last, count)
        rebuildRows(sheet, affectedRows)
        restoreBlankCells(sheet, blankCells) { column -> if (column >= col) column + count else column }
    }

    /**
     * POI's HSSF column shifter writes into `HSSFRow.cells` without extending the array. A
     * workbook may legally have rows with different last columns, so a global shift range makes
     * short rows fail with `ArrayIndexOutOfBoundsException`. `HSSFRow.createCell` extends the
     * backing array; removing the cell again leaves the array extended but adds no value record,
     * which is exactly enough for the shifter without leaving temporary cells in the workbook.
     *
     * HSSF also does not move the low-level records of formatted blank cells; the cells are moved
     * only in the high-level row and then written back at their old columns. Take them out before
     * the shift and recreate them at the new columns afterwards.
     */
    private fun shiftColumnsLeft(sheet: Sheet, first: Int, last: Int, count: Int, deletedCol: Int) {
        if (sheet !is HSSFSheet) {
            sheet.shiftColumns(first, last, -count)
            return
        }

        val blankCells = takeBlankCells(sheet)
        val affectedRows = affectedRows(sheet, deletedCol)
        for (row in sheet) {
            val hssfRow = row as? HSSFRow ?: continue
            // A row can be shorter than the global shift range. Extending its backing array
            // prevents HSSFRow.shiftCellsLeft from indexing past the end.
            if (hssfRow.getCell(last) == null) {
                val temporary = hssfRow.createCell(last)
                hssfRow.removeCell(temporary)
            }
        }

        sheet.shiftColumns(first, last, -count)
        rebuildRows(sheet, affectedRows)
        val deletedEnd = deletedCol + count - 1
        restoreBlankCells(sheet, blankCells) { column ->
            when {
                column < deletedCol -> column
                column > deletedEnd -> column - count
                else -> -1
            }
        }
    }

    private data class BlankCell(
        val rowNumber: Int,
        val column: Int,
        val style: HSSFCellStyle,
        val comment: HSSFComment?,
        val hyperlink: HSSFHyperlink?,
    )

    private fun takeBlankCells(sheet: HSSFSheet): List<BlankCell> {
        val result = ArrayList<BlankCell>()
        for (row in sheet) {
            val hssfRow = row as? HSSFRow ?: continue
            val lastKnown = hssfRow.lastCellNum.toInt()
            for (index in 0 until lastKnown) {
                val cell = hssfRow.getCell(index) ?: continue
                if (cell.cellType != CellType.BLANK) continue
                result += BlankCell(
                    rowNumber = hssfRow.rowNum,
                    column = index,
                    style = cell.cellStyle,
                    comment = runCatching { cell.cellComment }.getOrNull(),
                    hyperlink = runCatching { cell.hyperlink }.getOrNull(),
                )
            }
        }
        for (blank in result) {
            val row = sheet.getRow(blank.rowNumber) ?: continue
            row.getCell(blank.column)?.let { row.removeCell(it) }
        }
        return result
    }

    private fun restoreBlankCells(sheet: HSSFSheet, blankCells: List<BlankCell>, newColumn: (Int) -> Int) {
        for (blank in blankCells) {
            val column = newColumn(blank.column)
            if (column < 0) continue
            val row = sheet.getRow(blank.rowNumber) ?: continue
            val cell = row.createCell(column)
            cell.setBlank()
            cell.cellStyle = blank.style
            blank.comment?.let { runCatching { cell.cellComment = it } }
            blank.hyperlink?.let { runCatching { cell.hyperlink = it } }
        }
    }

    private fun affectedRows(sheet: HSSFSheet, startColumn: Int): Set<Int> {
        val result = HashSet<Int>()
        for (row in sheet) {
            val hssfRow = row as? HSSFRow ?: continue
            val lastKnown = hssfRow.lastCellNum.toInt()
            for (index in startColumn until lastKnown) {
                val cell = hssfRow.getCell(index) ?: continue
                if (cell.cellType != CellType.BLANK) {
                    result += hssfRow.rowNum
                    break
                }
            }
        }
        return result
    }

    /**
     * HSSF `shiftCells*` updates the high-level row but leaves the low-level value records at
     * their old keys. Recreating affected rows makes the serialized cell records match the new
     * columns; otherwise a moved value can be replaced by a restored blank or written back at the
     * old position.
     */
    private fun rebuildRows(sheet: HSSFSheet, rowNumbers: Set<Int>) {
        if (rowNumbers.isEmpty()) return
        val snapshots = ArrayList<RowSnapshot>(rowNumbers.size)
        for (rowNumber in rowNumbers) {
            val row = sheet.getRow(rowNumber) as? HSSFRow ?: continue
            snapshots += snapshotRow(row)
        }
        for (snapshot in snapshots) {
            (sheet.getRow(snapshot.rowNumber) as? HSSFRow)?.let { sheet.removeRow(it) }
        }
        for (snapshot in snapshots) {
            val row = sheet.createRow(snapshot.rowNumber)
            row.height = snapshot.height
            row.zeroHeight = snapshot.hidden
            snapshot.rowStyle?.let { row.rowStyle = it }
            for (cell in snapshot.cells) restoreCell(row, cell)
        }
    }

    private fun snapshotRow(row: HSSFRow): RowSnapshot {
        val cells = ArrayList<CellSnapshot>()
        val lastKnown = row.lastCellNum.toInt()
        for (index in 0 until lastKnown) {
            val cell = row.getCell(index) as? HSSFCell ?: continue
            if (cell.cellType == CellType.BLANK) continue
            cells += CellSnapshot(
                column = index,
                type = cell.cellType,
                numeric = if (cell.cellType == CellType.NUMERIC) cell.numericCellValue else 0.0,
                string = if (cell.cellType == CellType.STRING) cell.stringCellValue else null,
                rich = if (cell.cellType == CellType.STRING) {
                    runCatching { cell.richStringCellValue }.getOrNull()
                } else {
                    null
                },
                boolean = cell.cellType == CellType.BOOLEAN && cell.booleanCellValue,
                error = if (cell.cellType == CellType.ERROR) cell.errorCellValue else 0,
                formula = if (cell.cellType == CellType.FORMULA) {
                    runCatching { cell.cellFormula }.getOrNull()
                } else {
                    null
                },
                style = cell.cellStyle,
                comment = runCatching { cell.cellComment }.getOrNull(),
                hyperlink = runCatching { cell.hyperlink }.getOrNull(),
            )
        }
        return RowSnapshot(
            rowNumber = row.rowNum,
            height = row.height,
            hidden = row.zeroHeight,
            rowStyle = runCatching { row.rowStyle }.getOrNull(),
            cells = cells,
        )
    }

    private fun restoreCell(row: HSSFRow, snapshot: CellSnapshot) {
        val cell = row.createCell(snapshot.column)
        cell.cellStyle = snapshot.style
        when (snapshot.type) {
            CellType.STRING -> {
                val rich = snapshot.rich
                if (rich != null) cell.setCellValue(rich) else cell.setCellValue(snapshot.string ?: "")
            }

            CellType.NUMERIC -> cell.setCellValue(snapshot.numeric)
            CellType.BOOLEAN -> cell.setCellValue(snapshot.boolean)
            CellType.ERROR -> cell.setCellErrorValue(FormulaError.forInt(snapshot.error.toInt()))
            CellType.FORMULA -> snapshot.formula?.let { cell.cellFormula = it }
            CellType.BLANK, CellType._NONE -> cell.setBlank()
        }
        snapshot.comment?.let { runCatching { cell.cellComment = it } }
        snapshot.hyperlink?.let { runCatching { cell.hyperlink = it } }
    }

    private data class RowSnapshot(
        val rowNumber: Int,
        val height: Short,
        val hidden: Boolean,
        val rowStyle: HSSFCellStyle?,
        val cells: List<CellSnapshot>,
    )

    private data class CellSnapshot(
        val column: Int,
        val type: CellType,
        val numeric: Double,
        val string: String?,
        val rich: HSSFRichTextString?,
        val boolean: Boolean,
        val error: Byte,
        val formula: String?,
        val style: HSSFCellStyle,
        val comment: HSSFComment?,
        val hyperlink: HSSFHyperlink?,
    )

    private fun shiftRegionColumns(
        region: CellRangeAddress,
        col: Int,
        count: Int,
        insert: Boolean,
    ): CellRangeAddress? {
        val start = region.firstColumn
        val end = region.lastColumn
        if (insert) {
            return when {
                end < col -> copy(region)
                start >= col -> CellRangeAddress(region.firstRow, region.lastRow, start + count, end + count)
                else -> CellRangeAddress(region.firstRow, region.lastRow, start, end + count)
            }
        }

        val deletedEnd = col + count - 1
        if (end < col) return copy(region)
        if (start > deletedEnd) {
            return CellRangeAddress(region.firstRow, region.lastRow, start - count, end - count)
        }
        val newStart = if (start < col) start else max(col, start - count)
        val newEnd = if (end > deletedEnd) end - count else col - 1
        if (newStart > newEnd) return null
        val shifted = CellRangeAddress(region.firstRow, region.lastRow, newStart, newEnd)
        return shifted.takeUnless { it.firstRow == it.lastRow && it.firstColumn == it.lastColumn }
    }

    /** Last column with a cell (including blank but formatted cells), ignoring merges. */
    private fun lastUsedColumn(sheet: Sheet): Int {
        var last = -1
        for (row in sheet) {
            val lastCell = row.lastCellNum.toInt() - 1
            if (lastCell > last) last = lastCell
        }
        return last
    }

    /**
     * An insert past the last cell does not shift any data, so the reparsed sheet would keep its
     * old size and the viewer could not scroll to the new column. A single unstyled blank cell
     * extends `lastCellNum` without adding visible content: the parser keeps it at most as an
     * empty formatting-only cell (HSSF's default XF is not index 0), but always counts it when
     * it computes the sheet dimensions.
     *
     * The marker goes into the last row that holds a cell, never into the empty record tail an
     * exporter may keep down to the bottom of the sheet: a cell in row 65535 turns the whole tail
     * into the sheet extent and the viewer suddenly shows 65 536 rows after "insert column right"
     * on any column past the last filled one. [ensureInsertedRowsVisible] applies the same rule.
     */
    private fun ensureInsertedColumnsVisible(sheet: Sheet, endCol: Int) {
        val lastKnown = max(
            lastUsedColumn(sheet),
            sheet.mergedRegions.maxOfOrNull { it.lastColumn } ?: -1,
        )
        if (lastKnown >= endCol) return
        val rowIndex = lastRowWithCells(sheet).coerceAtLeast(0)
        val row = sheet.getRow(rowIndex) ?: sheet.createRow(rowIndex)
        row.createCell(endCol).setBlank()
    }

    /** Row counterpart of [ensureInsertedColumnsVisible]. */
    private fun ensureInsertedRowsVisible(sheet: Sheet, endRow: Int) {
        // `lastRowNum` may sit far below the last cell on a sheet with an empty record tail: the
        // inserted row has to stretch the sheet from the last row that actually holds a cell.
        val lastKnown = max(
            lastRowWithCells(sheet),
            sheet.mergedRegions.maxOfOrNull { it.lastRow } ?: -1,
        )
        if (lastKnown >= endRow) return
        sheet.createRow(endRow).createCell(0).setBlank()
    }

    private data class ColumnLayout(val widths: IntArray, val hidden: BooleanArray)

    private fun columnLayout(sheet: Sheet, lastCol: Int): ColumnLayout {
        val widths = IntArray(lastCol + 1)
        val hidden = BooleanArray(lastCol + 1)
        for (index in 0..lastCol) {
            widths[index] = runCatching { sheet.getColumnWidth(index) }.getOrDefault(defaultColumnWidth(sheet))
            hidden[index] = runCatching { sheet.isColumnHidden(index) }.getOrDefault(false)
        }
        return ColumnLayout(widths, hidden)
    }

    private fun restoreColumnLayout(
        sheet: Sheet,
        layout: ColumnLayout,
        col: Int,
        count: Int,
        lastCol: Int,
        insert: Boolean,
    ) {
        val default = defaultColumnWidth(sheet)
        val maxCol = sheet.workbook.spreadsheetVersion.lastColumnIndex
        val limit = if (insert) min(lastCol + count, maxCol) else lastCol
        for (index in 0..limit) {
            val isInserted = insert && index in col until col + count
            val source = if (insert) {
                when {
                    index < col -> index
                    isInserted -> col.coerceAtMost(lastCol)
                    else -> index - count
                }
            } else {
                when {
                    index < col -> index
                    index + count <= lastCol -> index + count
                    else -> -1
                }
            }
            val width = if (source in 0..lastCol) layout.widths[source] else default
            // An inserted column is visible even when the column it took its width from is hidden.
            val hidden = if (isInserted) false else if (source in 0..lastCol) layout.hidden[source] else false
            runCatching { sheet.setColumnWidth(index, width.coerceIn(0, 255 * 256)) }
            runCatching { sheet.setColumnHidden(index, hidden) }
        }
    }

    private fun defaultColumnWidth(sheet: Sheet): Int =
        runCatching { sheet.defaultColumnWidth * 256 }.getOrDefault(2048)

    private fun uses1904Dates(workbook: Workbook): Boolean = when (workbook) {
        is Date1904Support -> runCatching { workbook.isDate1904() }.getOrDefault(false)
        is HSSFWorkbook -> runCatching { workbook.workbook.isUsing1904DateWindowing }.getOrDefault(false)
        else -> false
    }

    /**
     * Replaces the sheet's freeze or split pane with a freeze of the top [WorkbookEdit.SetFreezePanes.rows]
     * rows and the left [WorkbookEdit.SetFreezePanes.cols] columns; `(0, 0)` removes the pane.
     *
     * The two-argument `createFreezePane(colSplit, rowSplit)` is deliberate: it resets the
     * top-left unfrozen cell to the split position. The four-argument form keeps the old
     * top-left cell, which would leave a previous freeze or split position in place.
     */
    private fun setFreezePanes(sheet: Sheet, edit: WorkbookEdit.SetFreezePanes) {
        val maxRows = sheet.workbook.spreadsheetVersion.lastRowIndex
        val maxCols = sheet.workbook.spreadsheetVersion.lastColumnIndex
        if (edit.rows !in 0..maxRows || edit.cols !in 0..maxCols) {
            throw EditException("Freeze position ${edit.rows + 1}:${edit.cols + 1} is outside the sheet")
        }
        sheet.createFreezePane(edit.cols, edit.rows)
    }

    private fun adjustFreezePaneForRows(sheet: Sheet, row: Int, count: Int, insert: Boolean) {
        val pane = runCatching { sheet.paneInformation }.getOrNull() ?: return
        if (!pane.isFreezePane) return
        val oldRows = pane.horizontalSplitPosition.toInt()
        val newRows = adjustPaneIndex(oldRows, row, count, insert)
            .coerceIn(0, sheet.workbook.spreadsheetVersion.lastRowIndex)
        if (newRows == oldRows) return
        val cols = pane.verticalSplitPosition.toInt()
        sheet.createFreezePane(
            cols,
            newRows,
            max(pane.verticalSplitLeftColumn.toInt(), cols),
            max(pane.horizontalSplitTopRow.toInt(), newRows),
        )
    }

    private fun adjustFreezePaneForColumns(sheet: Sheet, col: Int, count: Int, insert: Boolean) {
        val pane = runCatching { sheet.paneInformation }.getOrNull() ?: return
        if (!pane.isFreezePane) return
        val oldCols = pane.verticalSplitPosition.toInt()
        val newCols = adjustPaneIndex(oldCols, col, count, insert)
            .coerceIn(0, sheet.workbook.spreadsheetVersion.lastColumnIndex)
        if (newCols == oldCols) return
        val rows = pane.horizontalSplitPosition.toInt()
        sheet.createFreezePane(
            newCols,
            rows,
            max(pane.verticalSplitLeftColumn.toInt(), newCols),
            max(pane.horizontalSplitTopRow.toInt(), rows),
        )
    }

    private fun adjustPaneIndex(index: Int, start: Int, count: Int, insert: Boolean): Int {
        if (insert) return if (start < index) index + count else index
        val end = start + count - 1
        val adjusted = when {
            end < index -> index - count
            start >= index -> index
            else -> start
        }
        return adjusted.coerceAtLeast(0)
    }

    // ------------------------------------------------------------------ helpers

    private fun takeMergedRegions(sheet: Sheet): List<CellRangeAddress> {
        val result = ArrayList<CellRangeAddress>(sheet.numMergedRegions)
        for (index in 0 until sheet.numMergedRegions) {
            val region = sheet.getMergedRegion(index)
            result += CellRangeAddress(region.firstRow, region.lastRow, region.firstColumn, region.lastColumn)
        }
        for (index in sheet.numMergedRegions - 1 downTo 0) {
            sheet.removeMergedRegion(index)
        }
        return result
    }

    private fun restoreMergedRegions(sheet: Sheet, regions: List<CellRangeAddress>) {
        for (region in regions) {
            if (region.firstRow < 0 || region.firstColumn < 0) continue
            if (region.firstRow == region.lastRow && region.firstColumn == region.lastColumn) continue
            runCatching { sheet.addMergedRegion(region) }
        }
    }

    private fun copy(region: CellRangeAddress): CellRangeAddress =
        CellRangeAddress(region.firstRow, region.lastRow, region.firstColumn, region.lastColumn)

    private fun verifyCount(count: Int) {
        if (count <= 0) throw EditException("The number of inserted or deleted rows/columns must be positive")
    }

    private data class StyleKey(val baseIndex: Int, val format: String)

    private fun recalculateFormulas(workbook: Workbook) {
        runCatching { workbook.forceFormulaRecalculation = true }
        val evaluator = runCatching { workbook.creationHelper.createFormulaEvaluator() }.getOrNull() ?: return
        var evaluated = 0
        for (sheetIndex in 0 until workbook.numberOfSheets) {
            val sheet = runCatching { workbook.getSheetAt(sheetIndex) }.getOrNull() ?: continue
            for (row in sheet) {
                for (cell in row) {
                    if (cell.cellType != CellType.FORMULA) continue
                    if (evaluated >= MAX_FORMULA_CELLS) return
                    runCatching { evaluator.evaluateFormulaCell(cell) }
                    evaluated++
                }
            }
        }
    }

    private const val MAX_FORMULA_CELLS = 50_000
}
