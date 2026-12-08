package org.cprime.xlsviewer.edit

import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.ss.usermodel.FormulaError
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellModel
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.CellFormatting
import java.util.Locale
import java.util.UUID
import kotlin.math.min

/**
 * In-memory state of one opened workbook: the current document, the journal of applied changes
 * and the undo/redo stacks. Cell values are applied to the model immediately; structural changes
 * are rendered by [WorkbookWriter] and the caller passes the reparsed document back.
 */
class EditSession(
    val locale: Locale,
    initialBytes: ByteArray,
    initialDocument: XlsDocument,
    /**
     * Keeps one empty spare row and column beyond the parsed extent and the content, so the
     * editor can offer a place to type a new row/column without a structural edit. The editor
     * turns this on for writable workbooks; parsing, the diff and read-only views keep the exact
     * file extent. The extent is recomputed after every change, so clearing or undoing the last
     * value removes the appended row/column again.
     */
    private val spareTail: Boolean = true,
) {
    /**
     * Identity of the workbook this session edits. Copied cells remember it, so a paste can
     * reuse the XF records of the same workbook and falls back to plain values elsewhere.
     */
    val id: String = UUID.randomUUID().toString()

    var document: XlsDocument = initialDocument.withTail()
        private set

    private var baseline = initialBytes
    private var baselineDocument = document
    private val journal = ArrayList<WorkbookEdit>()
    private val undoStack = ArrayList<AppliedEdit>()
    private val redoStack = ArrayList<AppliedEdit>()

    val baselineBytes: ByteArray get() = baseline

    val isModified: Boolean get() = journal.isNotEmpty()

    val canUndo: Boolean get() = undoStack.isNotEmpty()

    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun journalSnapshot(): List<WorkbookEdit> = journal.toList()

    /** Replaces the document and re-applies the editor's spare-tail invariant. */
    private fun assign(value: XlsDocument) {
        document = value.withTail()
    }

    private fun XlsDocument.withTail(): XlsDocument = if (spareTail) padded() else this

    /**
     * Applies a typed value to the model and records it in the journal. Returns the cell that is
     * now displayed, or `null` when the edit was a no-op or outside the sheet.
     */
    fun applyCell(sheetIndex: Int, row: Int, col: Int, value: CellValue): CellModel? {
        val sheet = sheetAt(sheetIndex) ?: return null
        if (row !in 0 until sheet.rowCount || col !in 0 until sheet.colCount) return null
        val existing = sheet.cell(row, col)
        val updated = buildCell(sheet, row, col, existing, value)
        if (existing == null && updated == null) return null
        if (existing != null && updated != null && sameCell(existing, updated)) return existing

        assign(document.replaceSheet(sheetIndex, sheet.withCell(row, col, updated)))
        val edit = WorkbookEdit.SetCell(sheetIndex, row, col, value)
        journal += edit
        undoStack += AppliedEdit.Cell(edit, existing, updated)
        redoStack.clear()
        return updated
    }

    /**
     * Pastes a copied block. Formatting is only applied when [block] was copied from this very
     * workbook; otherwise the cells are pasted as values into the existing formatting.
     */
    fun applyPaste(
        sheetIndex: Int,
        targetRow: Int,
        targetCol: Int,
        block: ClipboardBlock,
        applyFormatting: Boolean,
    ): PasteResult? {
        val sheet = grownToFit(
            sheetAt(sheetIndex) ?: return null,
            targetRow,
            targetCol,
            block.rowCount,
            block.colCount,
        ) ?: return null
        val range = pastedRange(sheet, targetRow, targetCol, block.rowCount, block.colCount) ?: return null
        val clipped = range.rowCount < block.rowCount || range.colCount < block.colCount
        val changes = ArrayList<BlockChange>()
        val edits = ArrayList<WorkbookEdit>()
        for (row in range.startRow..range.endRow) {
            val sourceRow = block.rows.getOrNull(row - targetRow) ?: continue
            for (col in range.startCol..range.endCol) {
                if (isMergeCovered(sheet, row, col)) continue
                val source = sourceRow.getOrNull(col - targetCol) ?: continue
                val value = clipboardValue(source, block, applyFormatting) ?: continue
                val existing = sheet.cell(row, col)
                val seed = if (applyFormatting) {
                    CellModel(
                        row = row,
                        col = col,
                        kind = source.kind,
                        text = source.text,
                        styleId = source.styleId,
                        formatOverride = source.formatOverride,
                        numericValue = source.numeric,
                    )
                } else {
                    existing
                }
                val updated = buildCell(sheet, row, col, seed, value)
                if (existing == null && updated == null) continue
                if (existing != null && updated != null && sameCell(existing, updated)) continue
                if (applyFormatting) {
                    edits += WorkbookEdit.SetCellFormat(sheetIndex, row, col, source.styleId)
                }
                edits += WorkbookEdit.SetCell(sheetIndex, row, col, value)
                changes += BlockChange(row, col, existing, updated)
            }
        }
        commitBlock(sheetIndex, sheet, changes, edits)
        return PasteResult(range, clipped, changes.size)
    }

    /** Pastes values as if they were typed into the cells: the target formatting is kept. */
    fun applyValues(
        sheetIndex: Int,
        targetRow: Int,
        targetCol: Int,
        values: List<List<CellValue>>,
    ): PasteResult? {
        val colCount = values.maxOfOrNull { it.size } ?: 0
        if (values.isEmpty() || colCount == 0) return null
        val sheet = grownToFit(
            sheetAt(sheetIndex) ?: return null,
            targetRow,
            targetCol,
            values.size,
            colCount,
        ) ?: return null
        val range = pastedRange(sheet, targetRow, targetCol, values.size, colCount) ?: return null
        val clipped = range.rowCount < values.size || range.colCount < colCount
        val changes = ArrayList<BlockChange>()
        val edits = ArrayList<WorkbookEdit>()
        for (row in range.startRow..range.endRow) {
            val sourceRow = values[row - targetRow]
            for (col in range.startCol..range.endCol) {
                if (isMergeCovered(sheet, row, col)) continue
                val value = sourceRow.getOrNull(col - targetCol) ?: continue
                val existing = sheet.cell(row, col)
                val updated = buildCell(sheet, row, col, existing, value)
                if (existing == null && updated == null) continue
                if (existing != null && updated != null && sameCell(existing, updated)) continue
                edits += WorkbookEdit.SetCell(sheetIndex, row, col, value)
                changes += BlockChange(row, col, existing, updated)
            }
        }
        commitBlock(sheetIndex, sheet, changes, edits)
        return PasteResult(range, clipped, changes.size)
    }

    /**
     * Clears formatting of every cell in the range: the cells get the workbook default style,
     * values and formulas stay. Returns false when there was nothing to clear.
     */
    fun applyClearFormat(sheetIndex: Int, startRow: Int, endRow: Int, startCol: Int, endCol: Int): Boolean {
        val sheet = sheetAt(sheetIndex) ?: return false
        val r0 = startRow.coerceIn(0, sheet.rowCount - 1)
        val r1 = endRow.coerceIn(r0, sheet.rowCount - 1)
        val c0 = startCol.coerceIn(0, sheet.colCount - 1)
        val c1 = endCol.coerceIn(c0, sheet.colCount - 1)
        val changes = ArrayList<BlockChange>()
        for (row in r0..r1) {
            val rowModel = sheet.rows.getOrNull(row) ?: continue
            val last = min(c1, rowModel.cells.size - 1)
            if (last < c0) continue
            for (col in c0..last) {
                val cell = rowModel.cellAt(col) ?: continue
                val isDefault = sheet.styles[cell.styleId].sameAppearance(sheet.styles.default)
                if (isDefault && cell.formatOverride == null) continue
                changes += BlockChange(row, col, cell, clearCellFormat(sheet, row, col, cell))
            }
        }
        if (changes.isEmpty()) return false
        commitBlock(
            sheetIndex,
            sheet,
            changes,
            listOf(WorkbookEdit.ClearFormat(sheetIndex, r0, r1, c0, c1)),
        )
        return true
    }

    /** Clears values and formulas in the range, keeping the cell styles. */
    fun applyClearValues(sheetIndex: Int, startRow: Int, endRow: Int, startCol: Int, endCol: Int): Boolean {
        val sheet = sheetAt(sheetIndex) ?: return false
        val r0 = startRow.coerceIn(0, sheet.rowCount - 1)
        val r1 = endRow.coerceIn(r0, sheet.rowCount - 1)
        val c0 = startCol.coerceIn(0, sheet.colCount - 1)
        val c1 = endCol.coerceIn(c0, sheet.colCount - 1)
        val changes = ArrayList<BlockChange>()
        for (row in r0..r1) {
            val rowModel = sheet.rows.getOrNull(row) ?: continue
            val last = min(c1, rowModel.cells.size - 1)
            if (last < c0) continue
            for (col in c0..last) {
                val cell = rowModel.cellAt(col) ?: continue
                if (cell.kind == CellKind.BLANK && cell.formula == null) continue
                val cleared = if (sheet.styles[cell.styleId].sameAppearance(sheet.styles.default)) {
                    null
                } else {
                    CellModel(row, col, CellKind.BLANK, "", cell.styleId)
                }
                changes += BlockChange(row, col, cell, cleared)
            }
        }
        if (changes.isEmpty()) return false
        commitBlock(
            sheetIndex,
            sheet,
            changes,
            listOf(WorkbookEdit.ClearValues(sheetIndex, r0, r1, c0, c1)),
        )
        return true
    }

    fun planStructural(edit: WorkbookEdit): Plan.Structural? {
        if (!validStructuralEdit(edit)) return null
        return Plan.Structural(edit, journal + edit)
    }

    fun planUndo(): UndoPlan? {
        val entry = undoStack.lastOrNull() ?: return null
        return when (entry) {
            is AppliedEdit.Cell -> UndoPlan.Cell(entry)
            is AppliedEdit.Structural -> UndoPlan.Render(entry, journal.dropLast(1))
            is AppliedEdit.Block -> UndoPlan.Block(entry)
        }
    }

    fun planRedo(): RedoPlan? {
        val entry = redoStack.lastOrNull() ?: return null
        return when (entry) {
            is AppliedEdit.Cell -> RedoPlan.Cell(entry)
            is AppliedEdit.Structural -> RedoPlan.Render(entry, journal + entry.edit)
            is AppliedEdit.Block -> RedoPlan.Block(entry)
        }
    }

    fun commitStructural(plan: Plan.Structural, newDocument: XlsDocument) {
        journal += plan.edit
        undoStack += AppliedEdit.Structural(plan.edit)
        redoStack.clear()
        assign(newDocument)
    }

    fun commitUndoCell(entry: AppliedEdit.Cell): Boolean {
        val sheet = sheetAt(entry.edit.sheetIndex) ?: return false
        assign(
            document.replaceSheet(
                entry.edit.sheetIndex,
                sheet.withCell(entry.edit.row, entry.edit.col, entry.before),
            ),
        )
        journal.removeLast()
        undoStack.removeLast()
        redoStack += entry
        return true
    }

    fun commitRedoCell(entry: AppliedEdit.Cell): Boolean {
        val sheet = sheetAt(entry.edit.sheetIndex) ?: return false
        assign(
            document.replaceSheet(
                entry.edit.sheetIndex,
                sheet.withCell(entry.edit.row, entry.edit.col, entry.after),
            ),
        )
        journal += entry.edit
        undoStack += entry
        redoStack.removeLast()
        return true
    }

    fun commitUndoBlock(entry: AppliedEdit.Block): Boolean {
        val sheet = sheetAt(entry.sheetIndex) ?: return false
        if (journal.size < entry.edits.size) return false
        repeat(entry.edits.size) { journal.removeAt(journal.size - 1) }
        undoStack.removeLast()
        redoStack += entry
        assign(document.replaceSheet(entry.sheetIndex, sheet.withCells(blockChanges(entry, before = true))))
        return true
    }

    fun commitRedoBlock(entry: AppliedEdit.Block): Boolean {
        val sheet = sheetAt(entry.sheetIndex) ?: return false
        journal += entry.edits
        undoStack += entry
        redoStack.removeLast()
        assign(document.replaceSheet(entry.sheetIndex, sheet.withCells(blockChanges(entry, before = false))))
        return true
    }

    fun commitUndoRender(entry: AppliedEdit.Structural, newDocument: XlsDocument) {
        journal.removeLast()
        undoStack.removeLast()
        redoStack += entry
        assign(newDocument)
    }

    fun commitRedoRender(entry: AppliedEdit.Structural, newDocument: XlsDocument) {
        journal += entry.edit
        undoStack += entry
        redoStack.removeLast()
        assign(newDocument)
    }

    fun commitSave(savedBytes: ByteArray, savedDocument: XlsDocument? = null) {
        baseline = savedBytes
        if (savedDocument != null) assign(savedDocument)
        baselineDocument = document
        journal.clear()
        undoStack.clear()
        redoStack.clear()
    }

    /** Drops all unsaved changes and returns the document that corresponds to the baseline bytes. */
    fun discardChanges(): XlsDocument {
        assign(baselineDocument)
        journal.clear()
        undoStack.clear()
        redoStack.clear()
        return document
    }

    // ------------------------------------------------------------------ helpers

    private fun sheetAt(sheetIndex: Int): SheetModel? =
        document.sheets.firstOrNull { it.index == sheetIndex }

    /**
     * The sheet a paste writes into, extended so the whole block fits (up to the container limit).
     * A block that starts in the empty spare row/column, or one that is simply taller than the
     * area the sheet currently shows, grows the sheet instead of being clipped: typing and pasting
     * are the cheap way to add rows and columns, a structural edit is not.
     */
    private fun grownToFit(
        sheet: SheetModel,
        targetRow: Int,
        targetCol: Int,
        rowCount: Int,
        colCount: Int,
    ): SheetModel? {
        if (targetRow !in 0 until document.maxRows || targetCol !in 0 until document.maxCols) return null
        if (rowCount <= 0 || colCount <= 0) return null
        val neededRows = min(targetRow.toLong() + rowCount, document.maxRows.toLong()).toInt()
        val neededCols = min(targetCol.toLong() + colCount, document.maxCols.toLong()).toInt()
        return sheet.extendedTo(neededRows, neededCols, document.maxRows, document.maxCols)
    }

    private fun pastedRange(
        sheet: SheetModel,
        targetRow: Int,
        targetCol: Int,
        rowCount: Int,
        colCount: Int,
    ): CellRange? {
        if (targetRow !in 0 until sheet.rowCount || targetCol !in 0 until sheet.colCount) return null
        if (rowCount <= 0 || colCount <= 0) return null
        val rows = min(rowCount, sheet.rowCount - targetRow)
        val cols = min(colCount, sheet.colCount - targetCol)
        if (rows <= 0 || cols <= 0) return null
        return CellRange(targetRow, targetCol, targetRow + rows - 1, targetCol + cols - 1)
    }

    private fun isMergeCovered(sheet: SheetModel, row: Int, col: Int): Boolean {
        val region = sheet.regionAt(row, col) ?: return false
        return region.startRow != row || region.startCol != col
    }

    private fun commitBlock(
        sheetIndex: Int,
        sheet: SheetModel,
        changes: List<BlockChange>,
        edits: List<WorkbookEdit>,
    ) {
        if (changes.isEmpty()) return
        val updated = sheet.withCells(changes.associate { CellRange.keyOf(it.row, it.col) to it.after })
        assign(document.replaceSheet(sheetIndex, updated))
        journal += edits
        undoStack += AppliedEdit.Block(sheetIndex, edits, changes)
        redoStack.clear()
    }

    private fun blockChanges(entry: AppliedEdit.Block, before: Boolean): Map<Long, CellModel?> =
        entry.cells.associate { CellRange.keyOf(it.row, it.col) to (if (before) it.before else it.after) }

    private fun clipboardValue(cell: ClipboardCell, block: ClipboardBlock, sameWorkbook: Boolean): CellValue? {
        return when (cell.kind) {
            CellKind.BLANK -> CellValue.Blank
            CellKind.TEXT -> CellValue.Text(cell.text)
            CellKind.BOOLEAN -> CellValue.BooleanValue(cell.text.equals("TRUE", ignoreCase = true))
            CellKind.ERROR -> runCatching { FormulaError.forString(cell.text) }.getOrNull()
                ?.let { CellValue.ErrorValue(it.code) }
                ?: CellValue.Text(cell.text)

            CellKind.NUMBER -> CellValue.Number(cell.numeric ?: cell.text.toDoubleOrNull() ?: return null)
            CellKind.DATE -> {
                val serial = cell.numeric ?: cell.text.toDoubleOrNull() ?: return null
                if (sameWorkbook) {
                    val override = cell.formatOverride
                    if (override != null) {
                        val date = runCatching { DateUtil.getLocalDateTime(serial, block.date1904).toLocalDate() }
                            .getOrNull()
                        if (date != null) CellValue.DateValue(date, override) else CellValue.Number(serial)
                    } else {
                        CellValue.Number(serial)
                    }
                } else {
                    // Different workbook: the serial may belong to the other date system.
                    val date = runCatching { DateUtil.getLocalDateTime(serial, block.date1904).toLocalDate() }
                        .getOrNull() ?: return CellValue.Number(serial)
                    CellValue.Number(DateUtil.getExcelDate(date, document.date1904))
                }
            }
        }
    }

    /**
     * Rebuilds a cell after its style was reset to the workbook default. A date cell without a
     * date format becomes a number, exactly like Excel's "Clear Formats".
     */
    private fun clearCellFormat(sheet: SheetModel, row: Int, col: Int, cell: CellModel): CellModel? {
        val value = valueOf(cell)
        val updated = if (value == null) {
            CellModel(row, col, cell.kind, cell.text, 0)
        } else {
            val seed = CellModel(
                row = row,
                col = col,
                kind = cell.kind,
                text = cell.text,
                styleId = 0,
                numericValue = cell.numericValue,
            )
            buildCell(sheet, row, col, seed, value)
        }
        if (updated == null) return null
        val formula = cell.formula ?: return updated
        return CellModel(
            row = updated.row,
            col = updated.col,
            kind = updated.kind,
            text = updated.text,
            styleId = updated.styleId,
            formula = formula,
            formatOverride = updated.formatOverride,
            numericValue = updated.numericValue,
        )
    }

    private fun valueOf(cell: CellModel): CellValue? = when (cell.kind) {
        CellKind.BLANK -> CellValue.Blank
        CellKind.TEXT -> CellValue.Text(cell.text)
        CellKind.BOOLEAN -> CellValue.BooleanValue(cell.text.equals("TRUE", ignoreCase = true))
        CellKind.NUMBER, CellKind.DATE ->
            (cell.numericValue ?: cell.text.toDoubleOrNull())?.let { CellValue.Number(it) }

        CellKind.ERROR -> null
    }

    private fun buildCell(
        sheet: SheetModel,
        row: Int,
        col: Int,
        existing: CellModel?,
        value: CellValue,
    ): CellModel? {
        val styleId = existing?.styleId ?: 0
        val style = sheet.styles[styleId]
        val currentFormat = existing?.formatOverride ?: style.dataFormat
        val currentFormatIndex = if (currentFormat == style.dataFormat) style.dataFormatIndex else 0
        val styleIsDate = CellFormatting.isDateFormat(style.dataFormatIndex, style.dataFormat) ||
            (existing?.formatOverride?.let { CellFormatting.isDateFormat(0, it) } == true)

        return when (value) {
            CellValue.Blank -> if (style.sameAppearance(sheet.styles.default)) {
                null
            } else {
                CellModel(row, col, CellKind.BLANK, "", styleId)
            }

            is CellValue.Text -> CellModel(row, col, CellKind.TEXT, value.value, styleId)

            is CellValue.BooleanValue -> CellModel(
                row,
                col,
                CellKind.BOOLEAN,
                if (value.value) "TRUE" else "FALSE",
                styleId,
            )

            is CellValue.ErrorValue -> CellModel(
                row,
                col,
                CellKind.ERROR,
                runCatching { FormulaError.forInt(value.code).string }.getOrDefault("#ERROR"),
                styleId,
            )

            is CellValue.Number -> {
                val text = CellFormatting.formatNumber(
                    value.value,
                    currentFormatIndex,
                    currentFormat,
                    document.date1904,
                    locale,
                )
                CellModel(
                    row,
                    col,
                    if (styleIsDate) CellKind.DATE else CellKind.NUMBER,
                    text,
                    styleId,
                    formatOverride = existing?.formatOverride,
                    numericValue = value.value,
                )
            }

            is CellValue.DateValue -> {
                val serial = DateUtil.getExcelDate(value.value, document.date1904)
                val text = CellFormatting.formatNumber(serial, 0, value.format, document.date1904, locale)
                CellModel(
                    row,
                    col,
                    CellKind.DATE,
                    text,
                    styleId,
                    formatOverride = value.format,
                    numericValue = serial,
                )
            }
        }
    }

    private fun sameCell(first: CellModel, second: CellModel): Boolean =
        first.kind == second.kind &&
            first.text == second.text &&
            first.formula == second.formula &&
            first.styleId == second.styleId &&
            first.formatOverride == second.formatOverride &&
            first.numericValue == second.numericValue

    private fun validStructuralEdit(edit: WorkbookEdit): Boolean {
        val maxRows = document.maxRows
        val maxCols = document.maxCols
        val sheet = sheetAt(edit.sheetIndex)
        return when (edit) {
            is WorkbookEdit.SetCell -> sheet != null && edit.row in 0..<maxRows && edit.col in 0..<maxCols
            is WorkbookEdit.InsertRows -> sheet != null && edit.count > 0 && edit.row in 0..<maxRows &&
                edit.row.toLong() + edit.count <= maxRows
            is WorkbookEdit.DeleteRows -> sheet != null && edit.count > 0 && edit.row in 0..<maxRows
            is WorkbookEdit.InsertColumns -> sheet != null && edit.count > 0 && edit.col in 0..<maxCols &&
                edit.col.toLong() + edit.count <= maxCols
            is WorkbookEdit.DeleteColumns -> sheet != null && edit.count > 0 && edit.col in 0..<maxCols
            is WorkbookEdit.SetCellFormat, is WorkbookEdit.ClearFormat, is WorkbookEdit.ClearValues -> false
            is WorkbookEdit.SetNumber -> false
            is WorkbookEdit.InsertSheet -> edit.sheetIndex in 0..document.sheets.size &&
                SheetNames.problem(edit.name, document.sheets.map { it.name }) == null
            is WorkbookEdit.DeleteSheet -> sheet != null && canDeleteSheet(sheet)
            is WorkbookEdit.RenameSheet -> sheet != null && edit.name != sheet.name &&
                SheetNames.problem(
                    edit.name,
                    document.sheets.filter { it.index != edit.sheetIndex }.map { it.name },
                ) == null
        }
    }

    /** A workbook must keep one sheet, and at least one of them visible for Excel. */
    private fun canDeleteSheet(sheet: SheetModel): Boolean {
        if (document.sheets.size <= 1) return false
        if (sheet.hidden) return true
        return document.sheets.count { !it.hidden } > 1
    }

    /** Result of a paste: the area that was affected and whether the block did not fit. */
    data class PasteResult(
        val range: CellRange,
        val clipped: Boolean,
        val cellsChanged: Int,
    )

    /** One cell replaced by a block edit; [before] and [after] are needed to undo and redo it. */
    data class BlockChange(
        val row: Int,
        val col: Int,
        val before: CellModel?,
        val after: CellModel?,
    )

    sealed interface AppliedEdit {
        data class Cell(
            val edit: WorkbookEdit.SetCell,
            val before: CellModel?,
            val after: CellModel?,
        ) : AppliedEdit

        data class Structural(val edit: WorkbookEdit) : AppliedEdit

        data class Block(
            val sheetIndex: Int,
            val edits: List<WorkbookEdit>,
            val cells: List<BlockChange>,
        ) : AppliedEdit
    }

    sealed interface Plan {
        val edits: List<WorkbookEdit>

        data class Structural(
            val edit: WorkbookEdit,
            override val edits: List<WorkbookEdit>,
        ) : Plan
    }

    sealed interface UndoPlan {
        data class Cell(val entry: AppliedEdit.Cell) : UndoPlan

        data class Render(
            val entry: AppliedEdit.Structural,
            val edits: List<WorkbookEdit>,
        ) : UndoPlan

        data class Block(val entry: AppliedEdit.Block) : UndoPlan
    }

    sealed interface RedoPlan {
        data class Cell(val entry: AppliedEdit.Cell) : RedoPlan

        data class Render(
            val entry: AppliedEdit.Structural,
            val edits: List<WorkbookEdit>,
        ) : RedoPlan

        data class Block(val entry: AppliedEdit.Block) : RedoPlan
    }
}
