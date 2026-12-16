package org.cprime.xlsviewer.editor.edit

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.editor.XlsEditorPanel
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
import org.cprime.xlsviewer.edit.TsvCodec
import org.cprime.xlsviewer.edit.WorkbookEdit
import org.cprime.xlsviewer.edit.WorkbookWriter
import org.cprime.xlsviewer.model.XlsDocument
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
        val selection = chrome.grid.selection
        val changed = session.applyClearValues(
            sheet.index,
            selection.startRow,
            selection.endRow,
            selection.startCol,
            selection.endCol,
        )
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
        val selection = chrome.grid.selection
        val changed = session.applyClearFormat(
            sheet.index,
            selection.startRow,
            selection.endRow,
            selection.startCol,
            selection.endCol,
        )
        if (changed) {
            host.refreshSheet(session, structural = false)
            host.updateAfterEdit()
        }
        return changed
    }

    /**
     * Pastes the clipboard at the top-left corner of the selection.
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
        val targetRow = chrome.grid.selection.startRow
        val targetCol = chrome.grid.selection.startCol
        val block = XlsClipboard.readBlock()
        val result = if (block != null) {
            val sameWorkbook = block.workbookId != null && block.workbookId == session.id
            session.applyPaste(sheet.index, targetRow, targetCol, block, sameWorkbook, mode)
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
                session.applyHtml(sheet.index, targetRow, targetCol, table, mode)
            } else {
                if (mode == PasteMode.FORMAT_ONLY) return false
                val text = XlsClipboard.readText() ?: return false
                pasteText(session, sheet.index, targetRow, targetCol, text)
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

    private fun pasteText(
        session: EditSession,
        sheetIndex: Int,
        targetRow: Int,
        targetCol: Int,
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
        val sheet = session.document.sheets.firstOrNull { it.index == sheetIndex } ?: return null
        val parser = CellValueParser(state.locale)
        var rejectedFormula = false
        val values = rows.mapIndexed { rowOffset, cells ->
            cells.mapIndexed { colOffset, cellText ->
                val existing = sheet.cell(targetRow + rowOffset, targetCol + colOffset)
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
        return session.applyValues(sheetIndex, targetRow, targetCol, values)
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

            is UndoPlan.Render -> renderInBackground(
                plan.edits,
                XlsViewerBundle.message("edit.undo.title"),
            ) { newDocument ->
                session.commitUndoRender(plan.entry, newDocument)
                host.refreshSheet(session)
                if (plan.entry.edit.isSheetEdit()) host.refreshSheetList()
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

            is RedoPlan.Render -> renderInBackground(
                plan.edits,
                XlsViewerBundle.message("edit.redo.title"),
            ) { newDocument ->
                session.commitRedoRender(plan.entry, newDocument)
                host.refreshSheet(session)
                if (plan.entry.edit.isSheetEdit()) host.refreshSheetList()
                host.updateAfterEdit()
            }
        }
    }

    fun applyStructural(edit: WorkbookEdit, onApplied: (() -> Unit)? = null) {
        if (!editableNow()) return
        if (!chrome.grid.commitEdit()) return
        val session = state.editSession ?: return
        val plan = session.planStructural(edit)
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
            if (edit.isSheetEdit()) {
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
