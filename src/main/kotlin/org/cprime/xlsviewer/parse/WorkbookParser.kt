package org.cprime.xlsviewer.parse

import org.apache.poi.EncryptedDocumentException
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.openxml4j.exceptions.NotOfficeXmlFileException
import org.apache.poi.poifs.filesystem.FileMagic
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.Date1904Support
import org.apache.poi.ss.usermodel.Row
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.SheetVisibility
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellModel
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.RowModel
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.StyleTable
import org.cprime.xlsviewer.model.XlsDocument
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.zip.ZipInputStream

open class WorkbookParseException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class WorkbookEncryptedException(message: String, cause: Throwable? = null) : WorkbookParseException(message, cause)

class NotAnExcelFileException(message: String, cause: Throwable? = null) : WorkbookParseException(message, cause)

/**
 * The bytes look like an Excel container but cannot be read: the file is truncated or damaged,
 * or the IDE holds a stale copy of it after a failed save. Distinct from
 * [NotAnExcelFileException], which means "this is not a workbook at all".
 */
class WorkbookDamagedException(message: String, cause: Throwable? = null) :
    WorkbookParseException(message, cause)

/** Workbook container formats we can read. The format is detected from the content, not the name. */
internal enum class WorkbookFormat { XLS, XLSX }

/**
 * Reads Excel workbooks into an immutable, UI-friendly model.
 *
 * Legacy `.xls` (BIFF8, OLE2) files are read with HSSF, `.xlsx` (OOXML) files with XSSF.
 * The whole workbook is converted eagerly on the calling thread, which is expected to be
 * a background thread. POI resources are closed before this method returns.
 */
object WorkbookParser {
    private const val MAX_ROWS_XLS = 65_536
    private const val MAX_COLS_XLS = 256
    private const val MAX_ROWS_XLSX = 1_048_576
    private const val MAX_COLS_XLSX = 16_384
    private const val MIN_ROWS = 50
    private const val MIN_COLS = 12

    /**
     * A workbook with more materialised cells than this is truncated. `.xlsx` files may
     * legitimately contain millions of empty-but-styled cells; keeping them all would
     * exhaust the heap of the IDE.
     */
    private const val MAX_CELLS = 5_000_000

    fun open(
        bytes: ByteArray,
        locale: Locale = Locale.getDefault(),
        onProgress: ((String) -> Unit)? = null,
    ): XlsDocument {
        if (bytes.isEmpty()) throw WorkbookParseException("The file is empty")

        LfsPointer.detect(bytes)?.let { throw it }

        val format = detectFormat(bytes)
        val workbook = openWorkbook(bytes, format)
        return workbook.use { parseWorkbook(it, format, locale, onProgress) }
    }

    /**
     * True when the bytes start like an OLE2 (BIFF8) or OOXML (ZIP) container. Used by the
     * diff tool to reject sides that cannot be a workbook at all; the actual format
     * validation happens in [open].
     */
    fun isWorkbookContent(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        val magic = runCatching { FileMagic.valueOf(bytes) }.getOrNull() ?: return false
        return magic == FileMagic.OLE2 || magic == FileMagic.OOXML
    }

    private fun detectFormat(bytes: ByteArray): WorkbookFormat {
        val magic = runCatching { FileMagic.valueOf(bytes) }
            .getOrElse { throw WorkbookParseException("Cannot read the file: ${it.message ?: it.javaClass.simpleName}", it) }
        return when (magic) {
            FileMagic.OLE2 -> WorkbookFormat.XLS
            FileMagic.OOXML -> WorkbookFormat.XLSX
            else -> throw NotAnExcelFileException("The content is not an Excel workbook")
        }
    }

    private fun openWorkbook(bytes: ByteArray, format: WorkbookFormat): Workbook = when (format) {
        WorkbookFormat.XLS -> openHssf(bytes)
        WorkbookFormat.XLSX -> openXssf(bytes)
    }

    private fun openHssf(bytes: ByteArray): Workbook {
        try {
            return HSSFWorkbook(ByteArrayInputStream(bytes))
        } catch (e: EncryptedDocumentException) {
            throw WorkbookEncryptedException("The workbook is password protected", e)
        } catch (e: Throwable) {
            when (ole2Kind(bytes)) {
                // Excel stores encrypted OOXML workbooks as an OLE2 container with an
                // EncryptedPackage stream; without this check the user would see a
                // misleading "not an Excel file" message.
                Ole2Kind.ENCRYPTED -> throw WorkbookEncryptedException("The workbook is password protected", e)
                Ole2Kind.NOT_A_WORKBOOK -> throw NotAnExcelFileException("The content is not an Excel workbook", e)
                // The OLE2 header is there but POIFS cannot even open the container, or the
                // Workbook stream is unreadable: damaged, truncated or a stale cached copy.
                Ole2Kind.WORKBOOK, Ole2Kind.UNREADABLE -> throw WorkbookDamagedException(
                    "The workbook content is damaged or incomplete",
                    e,
                )
            }
        }
    }

    private fun openXssf(bytes: ByteArray): Workbook {
        try {
            return XSSFWorkbook(ByteArrayInputStream(bytes))
        } catch (e: EncryptedDocumentException) {
            throw WorkbookEncryptedException("The workbook is password protected", e)
        } catch (e: NotOfficeXmlFileException) {
            // An OLE2 document renamed to .xlsx.
            throw NotAnExcelFileException("The content is not an Excel workbook", e)
        } catch (e: Throwable) {
            // A plain ZIP (or another OPC package) without the OOXML content-types part.
            if (!hasContentTypesPart(bytes)) {
                throw NotAnExcelFileException("The content is not an Excel workbook", e)
            }
            throw WorkbookDamagedException(
                "The workbook content is damaged or incomplete: ${e.message ?: e.javaClass.simpleName}",
                e,
            )
        }
    }

    private enum class Ole2Kind { WORKBOOK, ENCRYPTED, NOT_A_WORKBOOK, UNREADABLE }

    /** An OOXML package always starts with the `[Content_Types].xml` part. */
    private fun hasContentTypesPart(bytes: ByteArray): Boolean = runCatching {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "[Content_Types].xml") return@use true
                entry = zip.nextEntry
            }
            false
        }
    }.getOrDefault(false)

    private fun ole2Kind(bytes: ByteArray): Ole2Kind = try {
        POIFSFileSystem(ByteArrayInputStream(bytes)).use { fileSystem ->
            val root = fileSystem.root
            when {
                root.hasEntry("EncryptedPackage") -> Ole2Kind.ENCRYPTED
                root.hasEntry("Workbook") || root.hasEntry("Book") -> Ole2Kind.WORKBOOK
                else -> Ole2Kind.NOT_A_WORKBOOK
            }
        }
    } catch (_: Throwable) {
        // The OLE2 header is valid (detectFormat said so) but the container cannot be opened:
        // truncated or damaged, or a stale copy of a longer file kept by the IDE.
        Ole2Kind.UNREADABLE
    }

    private fun parseWorkbook(
        workbook: Workbook,
        format: WorkbookFormat,
        locale: Locale,
        onProgress: ((String) -> Unit)?,
    ): XlsDocument {
        val colors: StyleColors = when (workbook) {
            is HSSFWorkbook -> HssfStyleColors(workbook)
            is XSSFWorkbook -> XssfStyleColors(workbook)
            else -> NoStyleColors
        }
        val styles = StyleTableBuilder(workbook, colors).build()
        val date1904 = uses1904Dates(workbook)
        val formatter = CellTextFormatter(
            locale = locale,
            date1904 = date1904,
        )

        val sheets = ArrayList<SheetModel>()
        val warnings = ArrayList<String>()
        val budget = CellBudget(MAX_CELLS)
        var truncationReported = false
        val sheetCount = runCatching { workbook.numberOfSheets }.getOrDefault(0)

        for (index in 0 until sheetCount) {
            if (budget.exhausted) break
            val sheet = runCatching { workbook.getSheetAt(index) }.getOrNull()
            if (sheet == null) {
                warnings += "Sheet #${index + 1} cannot be read"
                continue
            }
            onProgress?.invoke(runCatching { sheet.sheetName }.getOrDefault("#${index + 1}"))
            val name = runCatching { sheet.sheetName }.getOrDefault("#${index + 1}")
            runCatching { parseSheet(workbook, sheet, index, format, styles, formatter, colors, budget) }
                .onFailure { warnings += "Sheet \"$name\": ${it.message ?: it.javaClass.simpleName}" }
                .getOrNull()
                ?.let { sheets += it }
            if (budget.exhausted && !truncationReported) {
                warnings += "The workbook is too large: only the first $MAX_CELLS cells are shown"
                truncationReported = true
            }
        }

        return XlsDocument(
            sheets = sheets,
            warnings = warnings,
            date1904 = date1904,
            maxRows = when (format) {
                WorkbookFormat.XLS -> MAX_ROWS_XLS
                WorkbookFormat.XLSX -> MAX_ROWS_XLSX
            },
            maxCols = when (format) {
                WorkbookFormat.XLS -> MAX_COLS_XLS
                WorkbookFormat.XLSX -> MAX_COLS_XLSX
            },
        )
    }

    /** Container format of already validated workbook bytes. */
    internal fun formatOf(bytes: ByteArray): WorkbookFormat = detectFormat(bytes)

    private fun parseSheet(
        workbook: Workbook,
        sheet: Sheet,
        index: Int,
        format: WorkbookFormat,
        styles: StyleTable,
        formatter: CellTextFormatter,
        colors: StyleColors,
        budget: CellBudget,
    ): SheetModel {
        val maxRows = if (format == WorkbookFormat.XLS) MAX_ROWS_XLS else MAX_ROWS_XLSX
        val maxCols = if (format == WorkbookFormat.XLS) MAX_COLS_XLS else MAX_COLS_XLSX

        val merged = runCatching { sheet.mergedRegions }.getOrDefault(emptyList())
            .map { CellRange(it.firstRow, it.firstColumn, it.lastRow, it.lastColumn) }

        val rawRows = ArrayList<Row>()
        runCatching { for (row in sheet) rawRows.add(row) }

        var maxRowIndex = -1
        var maxColExclusive = 0
        for (row in rawRows) {
            val lastCell = runCatching { row.lastCellNum.toInt() }.getOrDefault(0)
            // A row record without a single cell is exporter noise: it must not stretch the sheet
            // to its last row. WorkbookWriter.lastRowToShift uses the same rule for shifts; a
            // formatted blank cell still counts, because it is part of the layout.
            if (lastCell <= 0) continue
            if (row.rowNum > maxRowIndex) maxRowIndex = row.rowNum
            if (lastCell > maxColExclusive) maxColExclusive = lastCell
        }
        for (region in merged) {
            if (region.endRow > maxRowIndex) maxRowIndex = region.endRow
            if (region.endCol + 1 > maxColExclusive) maxColExclusive = region.endCol + 1
        }
        if (maxRowIndex >= maxRows) maxRowIndex = maxRows - 1

        val rowCount = (maxRowIndex + 1).coerceAtLeast(MIN_ROWS).coerceAtMost(maxRows)
        val colCount = maxColExclusive.coerceAtLeast(MIN_COLS).coerceAtMost(maxCols)

        // The sheet's own default line sizes: what Excel shows for a line that was never resized.
        val defaultRowHeightPx = LineMetrics.rowHeightPx(
            runCatching { sheet.defaultRowHeightInPoints }.getOrDefault(12.75f),
        )
        val defaultColWidthPx = LineMetrics.parseColumnWidthPx(defaultColumnUnits(sheet))
        val rowHeights = FloatArray(rowCount) { defaultRowHeightPx }
        val hiddenRows = BooleanArray(rowCount)
        val rows = arrayOfNulls<RowModel>(rowCount)

        rows@ for (row in rawRows) {
            if (budget.exhausted) break@rows
            val rowIndex = row.rowNum
            if (rowIndex !in 0 until rowCount) continue

            val hidden = runCatching { row.zeroHeight }.getOrDefault(false)
            hiddenRows[rowIndex] = hidden
            val heightPx = LineMetrics.rowHeightPx(
                runCatching { row.heightInPoints }.getOrDefault(defaultRowHeightPx / LineMetrics.PX_PER_POINT),
            )
            rowHeights[rowIndex] = heightPx

            val rowCellCount = runCatching { row.lastCellNum.toInt() }.getOrDefault(0).coerceIn(0, colCount)
            val cells = arrayOfNulls<CellModel>(rowCellCount)
            var hasCells = false
            for (cell in row) {
                if (budget.exhausted) break@rows
                val col = cell.columnIndex
                if (col !in 0 until colCount || col >= cells.size) continue
                val model = convertCell(cell, formatter, rowIndex, col) ?: continue
                cells[col] = model
                hasCells = true
                budget.consume()
            }
            if (hasCells) {
                rows[rowIndex] = RowModel(rowIndex, heightPx, hidden, cells)
            }
        }

        val colWidths = FloatArray(colCount) { col -> columnWidthPx(sheet, col) }
        val hiddenCols = BooleanArray(colCount) { col ->
            runCatching { sheet.isColumnHidden(col) }.getOrDefault(false)
        }

        val pane = runCatching { sheet.paneInformation }.getOrNull()
        val frozen = pane != null && pane.isFreezePane
        // POI names these fields counter-intuitively: the "vertical" split is the column split.
        val freezeRows = if (frozen) pane.horizontalSplitPosition.toInt().coerceIn(0, rowCount) else 0
        val freezeCols = if (frozen) pane.verticalSplitPosition.toInt().coerceIn(0, colCount) else 0

        return SheetModel(
            index = index,
            name = runCatching { sheet.sheetName }.getOrDefault("#${index + 1}"),
            hidden = runCatching {
                workbook.getSheetVisibility(index) != SheetVisibility.VISIBLE
            }.getOrDefault(false),
            tabColor = runCatching { colors.tab(sheet) }.getOrNull(),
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
            showGridlines = runCatching { sheet.isDisplayGridlines }.getOrDefault(true),
            rtl = runCatching { sheet.isRightToLeft }.getOrDefault(false),
            styles = styles,
            usedRows = (maxRowIndex + 1).coerceAtLeast(0),
            usedCols = maxColExclusive.coerceAtLeast(0),
            defaultRowHeightPx = defaultRowHeightPx,
            defaultColWidthPx = defaultColWidthPx,
        )
    }

    private fun uses1904Dates(workbook: Workbook): Boolean = when (workbook) {
        is Date1904Support -> runCatching { workbook.isDate1904() }.getOrDefault(false)
        // HSSF does not implement Date1904Support; BIFF8 has the same workbook flag.
        is HSSFWorkbook -> runCatching { workbook.workbook.isUsing1904DateWindowing }.getOrDefault(false)
        else -> false
    }

    private fun convertCell(
        cell: Cell,
        formatter: CellTextFormatter,
        row: Int,
        col: Int,
    ): CellModel? {
        val kind = runCatching { formatter.kind(cell) }.getOrDefault(CellKind.BLANK)
        val styleId = runCatching { cell.cellStyle.index.toInt() }.getOrDefault(0)
        if (kind == CellKind.BLANK && styleId == 0) return null
        val text = runCatching { formatter.text(cell) }.getOrDefault("")
        val formula = if (runCatching { cell.cellType }.getOrNull() == CellType.FORMULA) {
            runCatching { cell.cellFormula }.getOrNull()
        } else {
            null
        }
        val numericValue = if (kind == CellKind.NUMBER || kind == CellKind.DATE) {
            runCatching { cell.numericCellValue }.getOrNull()
        } else {
            null
        }
        return CellModel(row, col, kind, text, styleId, formula, numericValue = numericValue)
    }

    private fun columnWidthPx(sheet: Sheet, col: Int): Float {
        val widthIn256 = runCatching { sheet.getColumnWidth(col) }.getOrDefault(2048)
        return LineMetrics.parseColumnWidthPx(widthIn256)
    }

    /** Default column width of [sheet] in 1/256 character units, 2048 (8 characters) on failure. */
    private fun defaultColumnUnits(sheet: Sheet): Int =
        runCatching { sheet.defaultColumnWidth }.getOrDefault(8) * 256

    private class CellBudget(private val limit: Int) {
        private var remaining = limit
        val exhausted: Boolean get() = remaining <= 0

        fun consume() {
            if (remaining > 0) remaining--
        }
    }
}
