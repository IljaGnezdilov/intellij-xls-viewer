package org.cprime.xlsviewer.editor.edit

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.editor.XlsEditorPanel
import org.cprime.xlsviewer.editor.menu.LineSizeDialog
import org.cprime.xlsviewer.editor.state.EditorPanelState
import org.cprime.xlsviewer.editor.ui.EditorChrome
import org.cprime.xlsviewer.edit.CellParseResult
import org.cprime.xlsviewer.edit.CellValue
import org.cprime.xlsviewer.edit.CellValueParser
import org.cprime.xlsviewer.edit.ClipboardBlock
import org.cprime.xlsviewer.edit.EditSession
import org.cprime.xlsviewer.edit.EditSession.RedoPlan
import org.cprime.xlsviewer.edit.EditSession.UndoPlan
import org.cprime.xlsviewer.edit.HtmlClipboard
import org.cprime.xlsviewer.edit.PasteMode
import org.cprime.xlsviewer.edit.PasteTargets
import org.cprime.xlsviewer.edit.TsvCodec
import org.cprime.xlsviewer.edit.WorkbookEdit
import org.cprime.xlsviewer.edit.WorkbookWriter
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.LineMetrics
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.ui.XlsClipboard

/**
 * Editing behaviour of [XlsEditorPanel]: cell commits, clearing, paste, undo/redo, structural
 * renders and discarding the journal.
 */
internal class EditController(
    private val host: XlsEditorPanel,
    private val state: EditorPanelState,
    private val chrome: EditorChrome,
    private val project: Project,
) {
    private val LOG = Logger.getInstance(XlsEditorPanel::class.java)

    fun discardChanges() {
        chrome.grid.cancelEdit()
        val session = state.editSession ?: return
        state.document = session.discardChanges()
        state.externalChangeOnDisk = false
        state.externalWritePending = false
        host.refreshSheet(session)
        host.refreshSheetList()
        host.syncModifiedState()
        host.updateEditActions()
        host.updateStatus()
    }

    fun commitCell(row: Int, col: Int, text: String): Boolean {
        val session = state.editSession ?: return false
        if (!editableNow()) return false
        val sheet = chrome.grid.sheet ?: return false
        val current = sheet.cell(row, col)
        // An unchanged formula cell must not be replaced by its displayed value.
        if (current?.formula != null && text == current.text) return true
        val style = sheet.styles[current?.styleId ?: 0]
        return when (val result = CellValueParser(state.locale).parse(text, style)) {
            is CellParseResult.Success -> {
                session.applyCell(sheet.index, row, col, result.value)
                host.refreshSheet(session, structural = false)
                host.updateAfterEdit()
                true
            }

            CellParseResult.FormulaNotSupported -> {
                Messages.showWarningDialog(
                    project,
                    XlsViewerBundle.message("edit.formula.notSupported"),
                    XlsViewerBundle.message("edit.title"),
                )
                false
            }
        }
    }

    fun clearSelectionContents(): Boolean {
        if (!editableNow()) return false
        if (!chrome.grid.commitEdit()) return false
        val session = state.editSession ?: return false
        val sheet = chrome.grid.sheet ?: return false
        val changed = session.applyClearValues(sheet.index, chrome.grid.selectionRanges())
        if (changed) {
            host.refreshSheet(session, structural = false)
            host.updateAfterEdit()
        }
        return changed
    }

    fun clearSelectionFormatting(): Boolean {
        if (!editableNow()) return false
        if (!chrome.grid.commitEdit()) return false
        val session = state.editSession ?: return false
        val sheet = chrome.grid.sheet ?: return false
        val changed = session.applyClearFormat(sheet.index, chrome.grid.selectionRanges())
        if (changed) {
            host.refreshSheet(session, structural = false)
            host.updateAfterEdit()
        }
        return changed
    }

    /**
     * Indexes a resize of line [index] applies to: every line of the header selection on the same
     * axis when that selection contains [index], otherwise only [index]. The virtual spare row
     * or column is never included.
     */
    internal fun resizeTargets(axis: HeaderSelection.Axis, index: Int): List<Int> {
        val sheet = chrome.grid.sheet ?: return emptyList()
        val count = when (axis) {
            HeaderSelection.Axis.ROWS -> sheet.rowCount
            HeaderSelection.Axis.COLUMNS -> sheet.colCount
        }
        val header = chrome.grid.headerSelection
        val candidates = if (header != null && header.axis == axis && header.contains(index)) {
            header.indices().toList()
        } else {
            listOf(index)
        }
        return candidates.filter { it in 0 until count && !isSpare(axis, it) }
    }

    /** Sets the size of line [index] (and its selected header range) in model pixels. */
    fun resizeLine(axis: HeaderSelection.Axis, index: Int, sizePx: Float): Boolean =
        applyLineSize(axis, index, sizePx)

    /** Resets line [index] (and its selected header range) to the sheet default size. */
    fun resetLine(axis: HeaderSelection.Axis, index: Int): Boolean = applyLineSize(axis, index, null)

    /**
     * Asks the user for a new size of line [index] (and its selected header range) in Excel's
     * user-facing units and applies it: points for rows, characters for columns. The field starts
     * from the line's own stored size, even when the line is hidden.
     */
    fun promptLineSize(axis: HeaderSelection.Axis, index: Int) {
        if (!editableNow()) return
        if (!chrome.grid.commitEdit()) return
        val sheet = chrome.grid.sheet ?: return
        val targets = resizeTargets(axis, index)
        if (targets.isEmpty()) return
        val currentPx = when (axis) {
            HeaderSelection.Axis.ROWS -> sheet.rowHeights.getOrElse(index) { sheet.defaultRowHeightPx }
            HeaderSelection.Axis.COLUMNS -> sheet.colWidths.getOrElse(index) { sheet.defaultColWidthPx }
        }
        val initial = when (axis) {
            HeaderSelection.Axis.ROWS -> LineMetrics.rowHeightPoints(currentPx).toDouble()
            HeaderSelection.Axis.COLUMNS -> LineMetrics.columnWidthChars(currentPx).toDouble()
        }
        val size = LineSizeDialog(project, axis, initial, targets.size).showAndGetSize() ?: return
        if (!editableNow()) return
        val sizePx = when (axis) {
            HeaderSelection.Axis.ROWS -> LineMetrics.rowHeightPxFromPoints(size)
            HeaderSelection.Axis.COLUMNS -> LineMetrics.columnWidthPxFromChars(size)
        }
        resizeLine(axis, index, sizePx)
    }

    /** Shared body of [resizeLine] and [resetLine]; a `null` size resets to the sheet default. */
    private fun applyLineSize(axis: HeaderSelection.Axis, index: Int, sizePx: Float?): Boolean {
        if (!editableNow()) return false
        if (!chrome.grid.commitEdit()) return false
        val session = state.editSession ?: return false
        val sheet = chrome.grid.sheet ?: return false
        val targets = resizeTargets(axis, index)
        if (targets.isEmpty()) return false
        val changed = when (axis) {
            HeaderSelection.Axis.ROWS -> session.applyRowHeights(sheet.index, targets, sizePx)
            HeaderSelection.Axis.COLUMNS -> session.applyColumnWidths(sheet.index, targets, sizePx)
        }
        if (changed) {
            host.refreshAfterResize(session)
            host.updateAfterEdit()
        }
        return changed
    }

    private fun isSpare(axis: HeaderSelection.Axis, index: Int): Boolean = when (axis) {
        HeaderSelection.Axis.ROWS -> chrome.grid.isSpareRow(index)
        HeaderSelection.Axis.COLUMNS -> chrome.grid.isSpareColumn(index)
    }

    /**
     * Freezes everything above and to the left of the cell [row], [col]: the clicked cell becomes
     * the first unfrozen cell and any existing freeze is replaced. `(0, 0)` removes the freeze.
     */
    fun freezeAt(row: Int, col: Int): Boolean {
        if (!editableNow()) return false
        if (!chrome.grid.commitEdit()) return false
        val session = state.editSession ?: return false
        val sheet = chrome.grid.sheet ?: return false
        val changed = session.applyFreezePanes(sheet.index, row, col)
        if (changed) {
            host.refreshAfterFreeze(session)
            host.updateAfterEdit()
        }
        return changed
    }

    /**
     * Pastes the clipboard at the selection: a plain cell block at the top-left corner of its
     * range, a row or column header selection range by range (the packed block is unpacked back
     * onto the selected rows or columns, and block rows/columns beyond the selection are ignored).
     *
     * [PasteMode.ALL] takes values and formatting: a block copied from this workbook reuses its
     * style records, a block from another workbook (or from Excel, LibreOffice, Google Sheets)
     * carries its formatting as an HTML table or as a portable description. [PasteMode.VALUES_ONLY]
     * keeps the target formatting, [PasteMode.FORMAT_ONLY] keeps the target values.
     */
    fun pasteFromClipboard(mode: PasteMode = PasteMode.ALL): Boolean {
        if (!editableNow()) return false
        if (!chrome.grid.commitEdit()) return false
        val session = state.editSession ?: return false
        val sheet = chrome.grid.sheet ?: return false
        val block = XlsClipboard.readBlock()
        val result = if (block != null) {
            val sameWorkbook = block.workbookId != null && block.workbookId == session.id
            session.applyPaste(
                sheet.index,
                pasteTargets(block.rowCount, block.colCount),
                block,
                sameWorkbook,
                mode,
            )
        } else {
            val html = XlsClipboard.readHtml()
            val table = html?.let { HtmlClipboard.decode(it, state.locale) }
            if (html != null && table == null) {
                LOG.debug("XLS viewer: the clipboard HTML could not be parsed (${html.length} chars)")
            } else if (table != null && table.rows.all { row -> row.all { it.style == null } }) {
                // A table without any styling is legitimate (plain HTML), so this is a hint for
                // debugging an unexpected result rather than a warning.
                LOG.debug("XLS viewer: the clipboard HTML has no cell formatting: ${html?.take(500)}")
            }
            if (table != null) {
                session.applyHtml(sheet.index, pasteTargets(table.rowCount, table.colCount), table, mode)
            } else {
                if (mode == PasteMode.FORMAT_ONLY) return false
                val text = XlsClipboard.readText() ?: return false
                pasteText(session, sheet.index, text)
            }
        } ?: return false

        host.refreshSheet(session, structural = false)
        chrome.grid.selectArea(result.range)
        host.updateAfterEdit()
        if (result.clipped) {
            Messages.showWarningDialog(
                project,
                XlsViewerBundle.message("edit.paste.clipped"),
                XlsViewerBundle.message("edit.title"),
            )
        }
        return true
    }

    /**
     * Maps the rows and columns of a pasted block onto the sheet. A header selection unpacks the
     * packed block back onto the selected rows or columns: the block row (column) at offset `i`
     * goes to the `i`-th selected row (column) and the other dimension starts at 0. A plain cell
     * block keeps its top-left anchor. Offsets past the target list are ignored by the session.
     */
    private fun pasteTargets(rowCount: Int, colCount: Int): PasteTargets {
        val grid = chrome.grid
        val header = grid.headerSelection
        if (header != null) {
            return when (header.axis) {
                HeaderSelection.Axis.ROWS -> PasteTargets(
                    header.indices().toList(),
                    (0 until colCount).toList(),
                )

                HeaderSelection.Axis.COLUMNS -> PasteTargets(
                    (0 until rowCount).toList(),
                    header.indices().toList(),
                )
            }
        }
        val row = grid.selection.startRow
        val col = grid.selection.startCol
        return PasteTargets(
            (row until row + rowCount).toList(),
            (col until col + colCount).toList(),
        )
    }

    private fun pasteText(
        session: EditSession,
        sheetIndex: Int,
        text: String,
    ): EditSession.PasteResult? {
        val rows = TsvCodec.decode(text)
        if (rows.isEmpty()) return null
        val width = rows.maxOf { it.size }
        if (width <= 0) return null
        if (rows.size.toLong() * width > ClipboardBlock.MAX_CELLS) {
            showClipboardLimit()
            return null
        }
        val targets = pasteTargets(rows.size, width)
        val sheet = session.document.sheets.firstOrNull { it.index == sheetIndex } ?: return null
        val parser = CellValueParser(state.locale)
        var rejectedFormula = false
        val values = rows.mapIndexed { rowOffset, cells ->
            cells.mapIndexed { colOffset, cellText ->
                val row = targets.rows.getOrNull(rowOffset)
                val col = targets.cols.getOrNull(colOffset)
                val existing = if (row != null && col != null) sheet.cell(row, col) else null
                val style = sheet.styles[existing?.styleId ?: 0]
                when (val parsed = parser.parsePasted(cellText, style)) {
                    is CellParseResult.Success -> parsed.value
                    CellParseResult.FormulaNotSupported -> {
                        rejectedFormula = true
                        CellValue.Text(cellText)
                    }
                }
            }
        }
        if (rejectedFormula) {
            Messages.showWarningDialog(
                project,
                XlsViewerBundle.message("edit.paste.formula"),
                XlsViewerBundle.message("edit.title"),
            )
        }
        return session.applyValues(sheetIndex, targets, values)
    }

    fun showClipboardLimit() {
        Messages.showWarningDialog(
            project,
            XlsViewerBundle.message("edit.paste.tooLarge", ClipboardBlock.MAX_CELLS),
            XlsViewerBundle.message("edit.title"),
        )
    }

    fun undo() {
        if (!editableNow()) return
        if (!chrome.grid.commitEdit()) return
        val session = state.editSession ?: return
        when (val plan = session.planUndo()) {
            null -> return
            is UndoPlan.Cell -> {
                if (session.commitUndoCell(plan.entry)) {
                    host.refreshSheet(session, structural = false)
                    host.updateAfterEdit()
                }
            }

            is UndoPlan.Block -> {
                if (session.commitUndoBlock(plan.entry)) {
                    host.refreshSheet(session, structural = false)
                    host.updateAfterEdit()
                }
            }

            is UndoPlan.LineSize -> {
                if (session.commitUndoLineSize(plan.entry)) {
                    host.refreshAfterResize(session)
                    host.updateAfterEdit()
                }
            }

            is UndoPlan.Freeze -> {
                if (session.commitUndoFreeze(plan.entry)) {
                    host.refreshAfterFreeze(session)
                    host.updateAfterEdit()
                }
            }

            is UndoPlan.Render -> renderInBackground(
                plan.edits,
                XlsViewerBundle.message("edit.undo.title"),
            ) { newDocument ->
                session.commitUndoRender(plan.entry, newDocument)
                host.refreshSheet(session)
                if (plan.entry.edits.any { it.isSheetEdit() }) host.refreshSheetList()
                host.updateAfterEdit()
            }
        }
    }

    fun redo() {
        if (!editableNow()) return
        if (!chrome.grid.commitEdit()) return
        val session = state.editSession ?: return
        when (val plan = session.planRedo()) {
            null -> return
            is RedoPlan.Cell -> {
                if (session.commitRedoCell(plan.entry)) {
                    host.refreshSheet(session, structural = false)
                    host.updateAfterEdit()
                }
            }

            is RedoPlan.Block -> {
                if (session.commitRedoBlock(plan.entry)) {
                    host.refreshSheet(session, structural = false)
                    host.updateAfterEdit()
                }
            }

            is RedoPlan.LineSize -> {
                if (session.commitRedoLineSize(plan.entry)) {
                    host.refreshAfterResize(session)
                    host.updateAfterEdit()
                }
            }

            is RedoPlan.Freeze -> {
                if (session.commitRedoFreeze(plan.entry)) {
                    host.refreshAfterFreeze(session)
                    host.updateAfterEdit()
                }
            }

            is RedoPlan.Render -> renderInBackground(
                plan.edits,
                XlsViewerBundle.message("edit.redo.title"),
            ) { newDocument ->
                session.commitRedoRender(plan.entry, newDocument)
                host.refreshSheet(session)
                if (plan.entry.edits.any { it.isSheetEdit() }) host.refreshSheetList()
                host.updateAfterEdit()
            }
        }
    }

    fun applyStructural(edit: WorkbookEdit, onApplied: (() -> Unit)? = null) {
        applyStructural(listOf(edit), onApplied)
    }

    /**
     * Applies a list of structural journal commands as one undo step: the writer replays the
     * whole journal in list order, so the caller is responsible for ordering overlapping edits
     * (row/column deletes run bottom-up).
     */
    fun applyStructural(edits: List<WorkbookEdit>, onApplied: (() -> Unit)? = null) {
        if (!editableNow()) return
        if (!chrome.grid.commitEdit()) return
        val session = state.editSession ?: return
        val plan = session.planStructural(edits)
        if (plan == null) {
            Messages.showWarningDialog(
                project,
                XlsViewerBundle.message("edit.invalidChange"),
                XlsViewerBundle.message("edit.title"),
            )
            return
        }
        renderInBackground(plan.edits, XlsViewerBundle.message("edit.update.title")) { newDocument ->
            session.commitStructural(plan, newDocument)
            host.refreshSheet(session)
            // Row and column edits keep the set of worksheets, so the tab strip is rebuilt only
            // when the edit itself changed it (and may have changed a name or the count).
            if (edits.any { it.isSheetEdit() }) {
                host.refreshSheetList()
            }
            host.updateAfterEdit()
            onApplied?.invoke()
        }
    }

    /** Sheet operations change the tab strip itself, not just the cells of one sheet. */
    private fun WorkbookEdit.isSheetEdit(): Boolean =
        this is WorkbookEdit.RenameSheet || this is WorkbookEdit.InsertSheet || this is WorkbookEdit.DeleteSheet

    private fun renderInBackground(
        edits: List<WorkbookEdit>,
        title: String,
        onRendered: (XlsDocument) -> Unit,
    ) {
        if (!editableNow()) return
        val session = state.editSession ?: return
        val source = session.baselineBytes
        state.busy = true
        host.updateEditActions()
        object : Task.Modal(project, title, false) {
            private var rendered: XlsDocument? = null
            private var failure: Throwable? = null

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                try {
                    indicator.text = XlsViewerBundle.message("edit.rendering")
                    val bytes = WorkbookWriter.render(source, edits, state.locale)
                    indicator.text = XlsViewerBundle.message("edit.parsing")
                    rendered = WorkbookParser.open(bytes, state.locale)
                } catch (canceled: ProcessCanceledException) {
                    throw canceled
                } catch (throwable: Throwable) {
                    failure = throwable
                }
            }

            override fun onSuccess() {
                state.busy = false
                if (state.disposed) return
                val document = rendered
                if (document != null) onRendered(document) else host.showEditError(failure)
                host.updateEditActions()
                host.applyPendingExternalWrite()
            }

            override fun onThrowable(error: Throwable) {
                state.busy = false
                if (!state.disposed) host.showEditError(error)
                host.updateEditActions()
                host.applyPendingExternalWrite()
            }
        }.queue()
    }

    private fun editableNow(): Boolean = state.editableNow()
}
