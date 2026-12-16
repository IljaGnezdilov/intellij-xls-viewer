package org.cprime.xlsviewer.editor.sheets

import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.editor.XlsEditorPanel
import org.cprime.xlsviewer.editor.XlsEditorState
import org.cprime.xlsviewer.editor.edit.EditController
import org.cprime.xlsviewer.editor.search.SearchController
import org.cprime.xlsviewer.editor.state.EditorPanelState
import org.cprime.xlsviewer.editor.ui.EditorChrome
import org.cprime.xlsviewer.edit.SheetNames
import org.cprime.xlsviewer.edit.WorkbookEdit
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.SheetTab
import org.cprime.xlsviewer.model.XlsDocument
import java.awt.Point

/**
 * Sheet navigation and zoom behaviour of [XlsEditorPanel]: the shown worksheet and caret, zoom
 * steps, worksheet operations (add, rename, delete) and the persisted editor state.
 */
internal class SheetController(
    private val host: XlsEditorPanel,
    private val state: EditorPanelState,
    private val chrome: EditorChrome,
    private val project: Project,
    private val file: VirtualFile,
    private val edits: EditController,
    private val search: SearchController,
) {
    private val settings = XlsViewerSettings.getInstance()
    private var zoom = 1f
    private var pendingState: XlsEditorState? = null

    /**
     * Shows the worksheet [sheetIndex] with the caret at ([row], [col]). Returns true when the
     * sheet is shown and false on an early exit (the pending cell edit could not be committed,
     * no document is loaded yet or there is no such sheet). With [notifySearch] off the search
     * is not told about the switch, so the caller can re-point it without a jump (the goto
     * path keeps its target).
     */
    fun selectSheet(sheetIndex: Int, row: Int = 0, col: Int = 0, notifySearch: Boolean = true): Boolean {
        if (chrome.grid.isEditing && !chrome.grid.commitEdit()) return false
        val loaded = state.document ?: run {
            pendingState = XlsEditorState(sheetIndex, row, col, zoom)
            return false
        }
        val sheet = loaded.sheets.firstOrNull { it.index == sheetIndex } ?: return false
        chrome.scrollPane.viewport.viewPosition = Point(0, 0)
        chrome.grid.setSheet(sheet, zoom)
        chrome.grid.gridlinesOverride = null
        chrome.grid.setTheme(chrome.currentTheme())
        chrome.rowHeader.revalidate()
        chrome.columnHeader.revalidate()
        chrome.corner.revalidate()
        chrome.grid.selectCell(row, col)
        syncTabs(sheet.index)
        chrome.syncGridlines()
        host.updateStatus()
        chrome.rowHeader.repaint()
        chrome.columnHeader.repaint()
        chrome.tabs.repaint()
        persist()
        if (notifySearch) search.onShownSheetChanged()
        return true
    }

    private fun syncTabs(index: Int) {
        chrome.tabs.selectedIndex = index
        chrome.selectSheetItem(index)
    }

    /**
     * Rebuilds the sheet tabs and the sheet picker after the set of worksheets changed. The
     * caller selects the sheet to show afterwards; [XlsSheetTabs] keeps its own scroll offset
     * and cancels an open rename, because both refer to the old sheet indexes.
     */
    fun refreshSheetList() {
        val loaded = state.document ?: return
        chrome.setSheetItems(loaded.sheets)
        chrome.tabs.sheets = loaded.sheets.map { SheetTab(it.index, it.name, it.hidden, tabColor = it.tabColor) }
        chrome.tabs.editingEnabled = !state.readOnly
        chrome.tabs.theme = chrome.currentTheme()
        // Rebuilding the combo resets its selection; keep it on the sheet the grid shows.
        chrome.grid.sheet?.let { syncTabs(it.index) }
    }

    fun selectRelativeSheet(delta: Int) {
        val loaded = state.document ?: return
        val visible = loaded.sheets.filter { !it.hidden }
        if (visible.isEmpty()) return
        val current = visible.indexOfFirst { it.index == chrome.grid.sheet?.index }.let { if (it < 0) 0 else it }
        val next = Math.floorMod(current + delta, visible.size)
        selectSheet(visible[next].index)
    }

    fun changeZoom(direction: Int) {
        val current = ZOOM_LEVELS.indexOfFirst { it == zoom }.let { if (it >= 0) it else ZOOM_LEVELS.indexOfFirst { it == 1f } }
        val next = (current + direction).coerceIn(0, ZOOM_LEVELS.size - 1)
        zoom = ZOOM_LEVELS[next]
        chrome.grid.setZoom(zoom)
        chrome.updateZoomLabel(zoom)
        chrome.rowHeader.revalidate()
        chrome.columnHeader.revalidate()
        chrome.corner.revalidate()
        chrome.rowHeader.repaint()
        chrome.columnHeader.repaint()
        persist()
    }

    fun addSheet() {
        if (!state.editableNow()) return
        if (!chrome.grid.commitEdit()) return
        val session = state.editSession ?: return
        val name = SheetNames.uniqueName(
            XlsViewerBundle.message("sheet.newName"),
            session.document.sheets.map { it.name },
        )
        val index = session.document.sheets.size
        edits.applyStructural(WorkbookEdit.InsertSheet(index, name)) {
            selectSheet(index)
            chrome.tabs.beginRename(index)
        }
    }

    /**
     * Renames the sheet behind the tab. Returns false when the inline editor has to stay open
     * because the name is invalid; the reason is shown in a dialog.
     */
    fun renameSheet(index: Int, name: String): Boolean {
        val session = state.editSession ?: return false
        if (!state.editableNow()) return false
        val sheet = session.document.sheets.firstOrNull { it.index == index } ?: return false
        if (name == sheet.name) return true
        val others = session.document.sheets.filter { it.index != index }.map { it.name }
        val problem = SheetNames.problem(name, others)
        if (problem != null) {
            Messages.showWarningDialog(
                project,
                problem,
                XlsViewerBundle.message("edit.sheet.rename.title"),
            )
            return false
        }
        edits.applyStructural(WorkbookEdit.RenameSheet(index, name))
        return true
    }

    fun deleteSheet(index: Int, confirm: Boolean = true) {
        if (!state.editableNow()) return
        if (!chrome.grid.commitEdit()) return
        val session = state.editSession ?: return
        val document = session.document
        val sheet = document.sheets.firstOrNull { it.index == index } ?: return
        if (!canDelete(document, sheet)) {
            val key = if (document.sheets.size <= 1) "edit.error.lastSheet" else "edit.error.lastVisibleSheet"
            Messages.showWarningDialog(project, XlsViewerBundle.message(key), XlsViewerBundle.message("edit.title"))
            return
        }
        if (confirm && hasContent(sheet) && !confirmDeleteSheet(sheet.name)) return
        val next = sheetToSelectAfterDelete(document, index)
        edits.applyStructural(WorkbookEdit.DeleteSheet(index)) { selectSheet(next) }
    }

    fun canDelete(document: XlsDocument, sheet: SheetModel): Boolean =
        document.sheets.size > 1 && (sheet.hidden || document.sheets.count { !it.hidden } > 1)

    /** A sheet with formatted but never used cells does not need a confirmation. */
    private fun hasContent(sheet: SheetModel): Boolean = sheet.usedRows > 0 && sheet.usedCols > 0

    /**
     * Sheet to show after [index] was removed. Sheets after it move one index up, so the index
     * of the following visible sheet is one less than before the deletion.
     */
    private fun sheetToSelectAfterDelete(document: XlsDocument, index: Int): Int {
        val visible = document.sheets.filter { !it.hidden }
        if (visible.isEmpty()) return document.firstVisibleSheet
        val position = visible.indexOfFirst { it.index == index }
        val candidate = if (position >= 0) {
            visible.getOrNull(position + 1) ?: visible.getOrNull(position - 1)
        } else {
            visible.firstOrNull { it.index > index } ?: visible.lastOrNull { it.index < index }
        } ?: visible.first()
        return if (candidate.index > index) candidate.index - 1 else candidate.index
    }

    private fun confirmDeleteSheet(name: String): Boolean =
        Messages.showYesNoDialog(
            project,
            XlsViewerBundle.message("edit.sheet.delete.text", name),
            XlsViewerBundle.message("edit.sheet.delete.title"),
            XlsViewerBundle.message("edit.delete"),
            XlsViewerBundle.message("edit.cancel"),
            Messages.getWarningIcon(),
        ) == Messages.YES

    // ------------------------------------------------------------------ persistence

    fun persist() {
        val sheetIndex = chrome.grid.sheet?.index ?: return
        settings.updateFile(file.path, sheetIndex, chrome.grid.activeRow, chrome.grid.activeCol, zoom)
    }

    fun captureState(): FileEditorState =
        XlsEditorState(chrome.grid.sheet?.index ?: 0, chrome.grid.activeRow, chrome.grid.activeCol, zoom)

    fun restoreState(state: FileEditorState) {
        if (state !is XlsEditorState) return
        zoom = state.zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        chrome.updateZoomLabel(zoom)
        if (this.state.document == null) {
            pendingState = state
        } else {
            selectSheet(state.sheet, state.row, state.col)
        }
    }

    /**
     * Applies the persisted view (sheet, caret, zoom) once a document is loaded: the editor
     * state restored before the load wins over the last view stored in the settings.
     */
    fun applyLoadedView(loaded: XlsDocument) {
        val saved = settings.fileState(file.path)
        val pending = pendingState
        zoom = (pending?.zoom ?: saved?.zoom ?: 1f).coerceIn(MIN_ZOOM, MAX_ZOOM)
        chrome.updateZoomLabel(zoom)
        val savedSheet = (pending?.sheet ?: saved?.sheet)?.takeIf { candidate ->
            loaded.sheets.any { it.index == candidate }
        }
        selectSheet(
            savedSheet ?: loaded.firstVisibleSheet,
            pending?.row ?: saved?.row ?: 0,
            pending?.col ?: saved?.col ?: 0,
        )
        pendingState = null
    }

    private companion object {
        const val MIN_ZOOM = 0.5f
        const val MAX_ZOOM = 3f

        val ZOOM_LEVELS = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
    }
}
