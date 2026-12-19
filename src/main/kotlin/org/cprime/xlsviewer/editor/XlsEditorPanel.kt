package org.cprime.xlsviewer.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.editor.edit.EditController
import org.cprime.xlsviewer.editor.goto.GotoCellController
import org.cprime.xlsviewer.editor.load.LoadController
import org.cprime.xlsviewer.editor.menu.ContextMenus
import org.cprime.xlsviewer.editor.save.SaveController
import org.cprime.xlsviewer.editor.search.SearchController
import org.cprime.xlsviewer.editor.sheets.SheetController
import org.cprime.xlsviewer.editor.state.EditorPanelState
import org.cprime.xlsviewer.editor.ui.EditorChrome
import org.cprime.xlsviewer.edit.EditSession
import org.cprime.xlsviewer.edit.PasteMode
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.ui.XlsGridComponent
import org.cprime.xlsviewer.ui.XlsKeyBindings
import org.cprime.xlsviewer.ui.XlsSheetTabs
import org.cprime.xlsviewer.ui.cellAddress
import java.awt.BorderLayout
import java.awt.event.ActionEvent
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The main editor view: toolbar, spreadsheet grid, sheet tabs and the status bar.
 */
class XlsEditorPanel(
    private val project: Project,
    private val file: VirtualFile,
) : JPanel(BorderLayout()), Disposable {

    private val state = EditorPanelState()
    private val chrome = EditorChrome(this)
    private val search: SearchController = SearchController(
        keysHost = this,
        state = state,
        chrome = chrome,
        project = project,
        file = file,
        onSelectSheet = { sheet, row, col -> sheets.selectSheet(sheet, row, col) },
    )
    private val edits = EditController(
        host = this,
        state = state,
        chrome = chrome,
        project = project,
    )
    private val sheets: SheetController = SheetController(
        host = this,
        state = state,
        chrome = chrome,
        project = project,
        file = file,
        edits = edits,
        search = search,
    )
    private val goto: GotoCellController = GotoCellController(
        keysHost = this,
        state = state,
        chrome = chrome,
        onSelectSheet = { sheet, row, col ->
            // The goto target wins over a scoped search: the sheet hook would jump to the first
            // hit, so the switch runs without it and the marks are re-pointed without a jump.
            if (sheets.selectSheet(sheet, row, col, notifySearch = false)) {
                search.onShownSheetChanged(keepSelection = true)
            }
        },
    )
    private val loader = LoadController(
        host = this,
        state = state,
        chrome = chrome,
        project = project,
        file = file,
        search = search,
        sheets = sheets,
        goto = goto,
    )
    private val saver = SaveController(
        host = this,
        state = state,
        chrome = chrome,
        project = project,
        file = file,
    )
    private val menus = ContextMenus(
        state = state,
        chrome = chrome,
        edits = edits,
        sheets = sheets,
        saver = saver,
    )

    /**
     * Cell count at which the search switches to a background task. Tests lower it to exercise
     * that path without a huge fixture.
     */
    internal var backgroundSearchThreshold: Long
        get() = search.backgroundSearchThreshold
        set(value) {
            search.backgroundSearchThreshold = value
        }

    /** Test hook: called on the background thread when a search task starts, before it scans. */
    internal var backgroundSearchStartedForTests: ((ProgressIndicator) -> Unit)?
        get() = search.backgroundSearchStartedForTests
        set(value) {
            search.backgroundSearchStartedForTests = value
        }
    private val LOG = Logger.getInstance(XlsEditorPanel::class.java)
    private var lastModified = false

    /** Called by [XlsFileEditor] so the platform can update the tab's modified marker. */
    var onModifiedStateChanged: ((Boolean) -> Unit)? = null

    val isModified: Boolean get() = state.isModified

    val hasPendingEdit: Boolean get() = chrome.grid.isEditing

    internal fun currentSessionForTests(): EditSession? = state.editSession

    internal fun editCellForTests(row: Int, col: Int, text: String): Boolean = edits.commitCell(row, col, text)

    internal fun gridForTests(): XlsGridComponent = chrome.grid

    internal fun pasteForTests(): Boolean = edits.pasteFromClipboard()

    internal fun pasteValuesForTests(): Boolean = edits.pasteFromClipboard(PasteMode.VALUES_ONLY)

    internal fun pasteFormatForTests(): Boolean = edits.pasteFromClipboard(PasteMode.FORMAT_ONLY)

    internal fun clearFormattingForTests(): Boolean = edits.clearSelectionFormatting()

    internal fun clearContentsForTests(): Boolean = edits.clearSelectionContents()

    internal fun undoForTests() = edits.undo()

    /** Test hook: resizes one row to [px] model pixels, as a header border drag does. */
    internal fun resizeRowForTests(row: Int, px: Float): Boolean =
        edits.resizeLine(HeaderSelection.Axis.ROWS, row, px)

    /** Test hook: resizes one column to [px] model pixels, as a header border drag does. */
    internal fun resizeColumnForTests(col: Int, px: Float): Boolean =
        edits.resizeLine(HeaderSelection.Axis.COLUMNS, col, px)

    /** Test hook: resets one row to the sheet default height. */
    internal fun resetRowForTests(row: Int): Boolean = edits.resetLine(HeaderSelection.Axis.ROWS, row)

    /** Test hook: resets one column to the sheet default width. */
    internal fun resetColumnForTests(col: Int): Boolean = edits.resetLine(HeaderSelection.Axis.COLUMNS, col)

    internal fun tabsForTests(): XlsSheetTabs = chrome.tabs

    internal fun menusForTests(): ContextMenus = menus

    /** Status bar text, used to check the "changed on disk" conflict marker. */
    internal fun statusTextForTests(): String = chrome.statusLabel.text

    /** How many times the panel re-read the file; lets tests observe an external reload. */
    internal fun loadCountForTests(): Int = loader.loadCount

    /** Renames without the inline editor; the structural render runs in the background. */
    internal fun renameSheetForTests(index: Int, name: String): Boolean = sheets.renameSheet(index, name)

    /** Adds a sheet like the "+" tab does, including the rename that follows it. */
    internal fun addSheetForTests() = sheets.addSheet()

    /** Deletes a sheet without the confirmation dialog. */
    internal fun deleteSheetForTests(index: Int) = sheets.deleteSheet(index, confirm = false)

    internal fun fileForTests(): VirtualFile = file

    internal fun toolbarForTests(): JComponent = chrome.toolbarPanel

    internal fun searchBarForTests(): XlsSearchBar = chrome.searchBar

    internal fun openSearchForTests() = search.open()

    internal fun closeSearchForTests() = search.close()

    /** The hit count of the current search, or -1 when no result is stored. */
    internal fun searchCountForTests(): Int = search.count()

    internal fun currentSearchForTests(): Int = search.current()

    internal fun searchQueryForTests(): String = chrome.searchBar.query

    internal fun gotoFieldForTests(): XlsGotoField = chrome.gotoField

    internal fun openGotoForTests() = goto.open()

    internal fun closeGotoForTests() = goto.close()

    internal fun submitGotoForTests(): Boolean = goto.submit()

    init {
        chrome.grid.onSelectionChanged = { updateStatus() }
        chrome.grid.onCellEditCommitted = { row, col, text -> edits.commitCell(row, col, text) }
        chrome.grid.onClearSelection = { edits.clearSelectionContents() }
        chrome.grid.onPaste = { edits.pasteFromClipboard() }
        chrome.grid.onPasteValues = { edits.pasteFromClipboard(PasteMode.VALUES_ONLY) }
        chrome.grid.onPasteFormat = { edits.pasteFromClipboard(PasteMode.FORMAT_ONLY) }
        chrome.grid.onClipboardWarning = { edits.showClipboardLimit() }
        chrome.grid.onUndo = { edits.undo() }
        chrome.grid.onRedo = { edits.redo() }
        chrome.grid.onLineResize = { axis, index, sizePx -> edits.resizeLine(axis, index, sizePx) }
        chrome.grid.onPopup = { row, col, event -> menus.showCellMenu(row, col, event) }
        chrome.rowHeader.onPopup = { row, event ->
            chrome.grid.selectRowForMenu(row)
            updateStatus()
            menus.showRowMenu(row, event)
        }
        chrome.columnHeader.onPopup = { col, event ->
            chrome.grid.selectColumnForMenu(col)
            updateStatus()
            menus.showColumnMenu(col, event)
        }
        add(chrome.header, BorderLayout.NORTH)
        add(chrome.cards, BorderLayout.CENTER)
        add(chrome.tabs, BorderLayout.SOUTH)
        installSheetShortcuts()
        chrome.applySettings()
        updateEditActions()
        saver.install()
        load()
    }

    val preferredFocus: JComponent get() = chrome.grid

    private fun installSheetShortcuts() {
        val inputMap = getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        inputMap.put(XlsKeyBindings.nextSheetStroke, "xls-next-sheet")
        inputMap.put(XlsKeyBindings.previousSheetStroke, "xls-previous-sheet")
        actionMap.put("xls-next-sheet", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = selectRelativeSheet(1)
        })
        actionMap.put("xls-previous-sheet", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = selectRelativeSheet(-1)
        })
    }

    internal fun selectRelativeSheet(delta: Int) = sheets.selectRelativeSheet(delta)

    // ------------------------------------------------------------------ search

    /** Delegates the toolbar search button to [SearchController]. */
    internal fun openSearch() = search.open()

    // ------------------------------------------------------------------ loading

    internal fun load() = loader.load()

    internal fun repairStaleCopy() = loader.repairStaleCopy()

    internal fun copyLfsCommand() = loader.copyLfsCommand()

    // ------------------------------------------------------------------ sheets and zoom

    internal fun selectSheet(sheetIndex: Int, row: Int = 0, col: Int = 0) {
        sheets.selectSheet(sheetIndex, row, col)
    }

    internal fun refreshSheetList() = sheets.refreshSheetList()

    internal fun changeZoom(direction: Int) = sheets.changeZoom(direction)

    // ------------------------------------------------------------------ status and persistence

    internal fun updateStatus() {
        val cell = chrome.grid.activeCellModel()
        val address = cellAddress(chrome.grid.activeRow, chrome.grid.activeCol)
        chrome.statusLabel.text = if (cell == null) {
            address
        } else {
            buildString {
                append(address)
                append("  ")
                append(XlsViewerBundle.message("status.kind.${cell.kind.name}"))
                val value = cell.text.replace('\n', ' ')
                if (value.isNotEmpty()) {
                    append(": ")
                    append(if (value.length > 160) value.take(157) + "\u2026" else value)
                }
                val formula = cell.formula
                if (!formula.isNullOrEmpty()) {
                    append("   =")
                    append(formula)
                }
            }
        }
        val status = when {
            state.readOnlyBecauseOfSize -> XlsViewerBundle.message("status.readOnlyLarge")
            state.readOnly -> XlsViewerBundle.message("status.readOnly")
            isModified && state.externalChangeOnDisk -> XlsViewerBundle.message("status.modified.external")
            isModified -> XlsViewerBundle.message("status.modified")
            else -> null
        }
        if (status != null) {
            chrome.statusLabel.text = chrome.statusLabel.text + "   \u00b7   " + status
        }
        chrome.rowHeader.repaint()
        chrome.columnHeader.repaint()
        chrome.corner.repaint()
    }

    /** Applies a write that arrived while a save or a structural render was running. */
    internal fun applyPendingExternalWrite() = saver.applyPendingExternalWrite()

    // ------------------------------------------------------------------ editing

    fun commitPendingEdit() {
        if (chrome.grid.isEditing) chrome.grid.commitEdit()
    }

    fun discardChanges() = edits.discardChanges()

    fun requestSave() = saver.requestSave()

    /** Synchronous save used when the tab or project is being closed. */
    fun saveBlocking(): Boolean = saver.saveBlocking()

    internal fun undo() = edits.undo()

    internal fun redo() = edits.redo()

    internal fun refreshSheet(session: EditSession, structural: Boolean = true) {
        state.document = session.document
        val index = chrome.grid.sheet?.index ?: return
        val sheet = session.document.sheets.firstOrNull { it.index == index }
            ?: session.document.sheets.firstOrNull()
            ?: return
        // A cell written into the spare trailing row/column grows the sheet, so even a plain
        // value edit can change the geometry and the scroll extent.
        val shown = chrome.grid.sheet
        val resized = shown == null || shown.rowCount != sheet.rowCount || shown.colCount != sheet.colCount
        if (!structural && !resized) {
            chrome.grid.updateCellValues(sheet)
            updateStatus()
            search.onDocumentChanged()
            return
        }
        chrome.grid.updateSheet(sheet)
        // The preferred size of the grid changed, so the viewport extent (and the range of the
        // scroll bars) must be recalculated as well.
        chrome.scrollPane.revalidate()
        chrome.rowHeader.revalidate()
        chrome.columnHeader.revalidate()
        chrome.corner.revalidate()
        chrome.rowHeader.repaint()
        chrome.columnHeader.repaint()
        chrome.corner.repaint()
        chrome.tabs.repaint()
        updateStatus()
        search.onDocumentChanged()
    }

    /** Rebuilds grid geometry after a line resize without touching selection/headerSelection/scroll. */
    internal fun refreshAfterResize(session: EditSession) = refreshMetricsKeepingView(session)

    /** Rebuilds grid geometry after a freeze-pane edit without touching selection/headerSelection/scroll. */
    internal fun refreshAfterFreeze(session: EditSession) = refreshMetricsKeepingView(session)

    private fun refreshMetricsKeepingView(session: EditSession) {
        state.document = session.document
        val index = chrome.grid.sheet?.index ?: return
        val sheet = session.document.sheets.firstOrNull { it.index == index } ?: return
        chrome.grid.updateSheetMetrics(sheet)
        chrome.scrollPane.revalidate()
        chrome.rowHeader.revalidate()
        chrome.columnHeader.revalidate()
        chrome.corner.revalidate()
        chrome.rowHeader.repaint()
        chrome.columnHeader.repaint()
        chrome.corner.repaint()
        chrome.tabs.repaint()
        updateStatus()
        search.onDocumentChanged()
    }

    internal fun updateAfterEdit() {
        syncModifiedState()
        updateEditActions()
        updateStatus()
        persist()
    }

    internal fun syncModifiedState() {
        val modified = isModified
        if (modified != lastModified) {
            lastModified = modified
            onModifiedStateChanged?.invoke(modified)
        }
    }

    internal fun updateEditActions() {
        val session = state.editSession
        val editable = editableNow()
        chrome.grid.editingEnabled = editable
        chrome.undoButton.isEnabled = editable && session?.canUndo == true
        chrome.redoButton.isEnabled = editable && session?.canRedo == true
        chrome.saveButton.isEnabled = editable && session?.isModified == true
        chrome.searchButton.isEnabled = state.document != null
    }

    private fun editableNow(): Boolean = state.editableNow()

    /**
     * Reloads the workbook after it was rewritten outside this editor (for example by a revert
     * in the diff viewer). The caller guarantees that there are no unsaved changes.
     */
    fun reloadFromDisk() = saver.reloadFromDisk()

    internal fun reloadRequested() = saver.reloadRequested()

    internal fun showEditError(throwable: Throwable?) {
        LOG.warn("XLS editor edit failed", throwable)
        val text = throwable?.message ?: throwable?.javaClass?.simpleName
            ?: XlsViewerBundle.message("edit.error.unknown")
        Messages.showErrorDialog(project, text, XlsViewerBundle.message("edit.error.title"))
    }

    // ------------------------------------------------------------------ sheets

    internal fun addSheet() = sheets.addSheet()

    internal fun renameSheet(index: Int, name: String): Boolean = sheets.renameSheet(index, name)

    internal fun showSheetMenu(index: Int, event: MouseEvent) = menus.showSheetMenu(index, event)

    internal fun persist() = sheets.persist()

    fun captureState(): FileEditorState = sheets.captureState()

    fun restoreState(state: FileEditorState) = sheets.restoreState(state)

    internal fun openInSystem() {
        if (chrome.grid.isEditing && !chrome.grid.commitEdit()) return
        try {
            java.awt.Desktop.getDesktop().open(java.io.File(file.path))
        } catch (throwable: Exception) {
            Messages.showErrorDialog(
                project,
                throwable.message ?: throwable.javaClass.simpleName,
                XlsViewerBundle.message("toolbar.openInSystem"),
            )
        }
    }

    override fun dispose() {
        state.disposed = true
        saver.dispose()
        persist()
        chrome.dispose()
        chrome.grid.onSelectionChanged = null
        chrome.grid.onCellEditCommitted = null
        chrome.grid.onClearSelection = null
        chrome.grid.onPaste = null
        chrome.grid.onPasteValues = null
        chrome.grid.onPasteFormat = null
        chrome.grid.onClipboardWarning = null
        chrome.grid.onUndo = null
        chrome.grid.onRedo = null
        chrome.grid.onLineResize = null
        chrome.grid.onPopup = null
        chrome.rowHeader.onPopup = null
        chrome.columnHeader.onPopup = null
        chrome.tabs.onAddSheet = null
        chrome.tabs.onPopup = null
        chrome.tabs.onRenameCommitted = null
        search.dispose()
        goto.dispose()
        onModifiedStateChanged = null
    }
}
