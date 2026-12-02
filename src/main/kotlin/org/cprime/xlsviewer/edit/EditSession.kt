package org.cprime.xlsviewer.edit

import org.apache.poi.ss.usermodel.DateUtil
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellModel
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.CellFormatting
import java.util.Locale

/**
 * In-memory state of one opened workbook: the current document, the journal of applied changes
 * and the undo/redo stacks. Cell values are applied to the model immediately; structural changes
 * are rendered by [WorkbookWriter] and the caller passes the reparsed document back.
 */
class EditSession(
    val locale: Locale,
    initialBytes: ByteArray,
    initialDocument: XlsDocument,
) {
    var document: XlsDocument = initialDocument
        private set

    private var baseline = initialBytes
    private var baselineDocument = initialDocument
    private val journal = ArrayList<WorkbookEdit>()
    private val undoStack = ArrayList<AppliedEdit>()
    private val redoStack = ArrayList<AppliedEdit>()

    val baselineBytes: ByteArray get() = baseline

    val isModified: Boolean get() = journal.isNotEmpty()

    val canUndo: Boolean get() = undoStack.isNotEmpty()

    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun journalSnapshot(): List<WorkbookEdit> = journal.toList()

    /**
     * Applies a typed value to the model and records it in the journal. Returns the cell that is
     * now displayed, or `null` when the edit was a no-op or outside the sheet.
     */
    fun applyCell(sheetIndex: Int, row: Int, col: Int, value: CellValue): CellModel? {
        val sheet = document.sheets.firstOrNull { it.index == sheetIndex } ?: return null
        if (row !in 0 until sheet.rowCount || col !in 0 until sheet.colCount) return null
        val existing = sheet.cell(row, col)
        val updated = buildCell(sheet, row, col, existing, value)
        if (existing == null && updated == null) return null
        if (existing != null && updated != null && sameCell(existing, updated)) return existing

        document = document.replaceSheet(sheetIndex, sheet.withCell(row, col, updated))
        val edit = WorkbookEdit.SetCell(sheetIndex, row, col, value)
        journal += edit
        undoStack += AppliedEdit.Cell(edit, existing, updated)
        redoStack.clear()
        return updated
    }

    fun planStructural(edit: WorkbookEdit): Plan.Structural? {
        val sheet = document.sheets.firstOrNull { it.index == edit.sheetIndex } ?: return null
        if (!validStructuralEdit(edit, sheet)) return null
        return Plan.Structural(edit, journal + edit)
    }

    fun planUndo(): UndoPlan? {
        val entry = undoStack.lastOrNull() ?: return null
        return when (entry) {
            is AppliedEdit.Cell -> UndoPlan.Cell(entry)
            is AppliedEdit.Structural -> UndoPlan.Render(entry, journal.dropLast(1))
        }
    }

    fun planRedo(): RedoPlan? {
        val entry = redoStack.lastOrNull() ?: return null
        return when (entry) {
            is AppliedEdit.Cell -> RedoPlan.Cell(entry)
            is AppliedEdit.Structural -> RedoPlan.Render(entry, journal + entry.edit)
        }
    }

    fun commitStructural(plan: Plan.Structural, newDocument: XlsDocument) {
        journal += plan.edit
        undoStack += AppliedEdit.Structural(plan.edit)
        redoStack.clear()
        document = newDocument
    }

    fun commitUndoCell(entry: AppliedEdit.Cell): Boolean {
        val sheet = document.sheets.firstOrNull { it.index == entry.edit.sheetIndex } ?: return false
        document = document.replaceSheet(entry.edit.sheetIndex, sheet.withCell(entry.edit.row, entry.edit.col, entry.before))
        journal.removeLast()
        undoStack.removeLast()
        redoStack += entry
        return true
    }

    fun commitRedoCell(entry: AppliedEdit.Cell): Boolean {
        val sheet = document.sheets.firstOrNull { it.index == entry.edit.sheetIndex } ?: return false
        document = document.replaceSheet(entry.edit.sheetIndex, sheet.withCell(entry.edit.row, entry.edit.col, entry.after))
        journal += entry.edit
        undoStack += entry
        redoStack.removeLast()
        return true
    }

    fun commitUndoRender(entry: AppliedEdit.Structural, newDocument: XlsDocument) {
        journal.removeLast()
        undoStack.removeLast()
        redoStack += entry
        document = newDocument
    }

    fun commitRedoRender(entry: AppliedEdit.Structural, newDocument: XlsDocument) {
        journal += entry.edit
        undoStack += entry
        redoStack.removeLast()
        document = newDocument
    }

    fun commitSave(savedBytes: ByteArray, savedDocument: XlsDocument? = null) {
        baseline = savedBytes
        if (savedDocument != null) document = savedDocument
        baselineDocument = document
        journal.clear()
        undoStack.clear()
        redoStack.clear()
    }

    /** Drops all unsaved changes and returns the document that corresponds to the baseline bytes. */
    fun discardChanges(): XlsDocument {
        document = baselineDocument
        journal.clear()
        undoStack.clear()
        redoStack.clear()
        return document
    }

    // ------------------------------------------------------------------ helpers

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
            CellValue.Blank -> if (styleId == 0) {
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

    private fun validStructuralEdit(edit: WorkbookEdit, sheet: SheetModel): Boolean {
        val maxRows = document.maxRows
        val maxCols = document.maxCols
        return when (edit) {
            is WorkbookEdit.SetCell -> edit.row in 0..<maxRows && edit.col in 0..<maxCols
            is WorkbookEdit.InsertRows -> edit.count > 0 && edit.row in 0..<maxRows &&
                edit.row.toLong() + edit.count <= maxRows
            is WorkbookEdit.DeleteRows -> edit.count > 0 && edit.row in 0..<maxRows
            is WorkbookEdit.InsertColumns -> edit.count > 0 && edit.col in 0..<maxCols &&
                edit.col.toLong() + edit.count <= maxCols
            is WorkbookEdit.DeleteColumns -> edit.count > 0 && edit.col in 0..<maxCols
        }
    }

    sealed interface AppliedEdit {
        val edit: WorkbookEdit

        data class Cell(
            override val edit: WorkbookEdit.SetCell,
            val before: CellModel?,
            val after: CellModel?,
        ) : AppliedEdit

        data class Structural(override val edit: WorkbookEdit) : AppliedEdit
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
    }

    sealed interface RedoPlan {
        data class Cell(val entry: AppliedEdit.Cell) : RedoPlan

        data class Render(
            val entry: AppliedEdit.Structural,
            val edits: List<WorkbookEdit>,
        ) : RedoPlan
    }
}
