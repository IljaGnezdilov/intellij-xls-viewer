package org.cprime.xlsviewer.editor.menu

import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.editor.edit.EditController
import org.cprime.xlsviewer.editor.save.SaveController
import org.cprime.xlsviewer.editor.sheets.SheetController
import org.cprime.xlsviewer.editor.state.EditorPanelState
import org.cprime.xlsviewer.editor.ui.EditorChrome
import org.cprime.xlsviewer.edit.PasteMode
import org.cprime.xlsviewer.edit.WorkbookEdit
import org.cprime.xlsviewer.ui.XlsClipboard
import org.cprime.xlsviewer.ui.XlsKeyBindings
import java.awt.event.MouseEvent
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.KeyStroke
import kotlin.math.min

/**
 * Context menus of the editor grid, its row and column headers and the sheet tabs. Every item
 * delegates to the controllers; the popup holds no state between showings.
 */
internal class ContextMenus(
    private val state: EditorPanelState,
    private val chrome: EditorChrome,
    private val edits: EditController,
    private val sheets: SheetController,
    private val saver: SaveController,
) {

    fun showRowMenu(row: Int, event: MouseEvent) {
        val sheet = chrome.grid.sheet ?: return
        val maxRows = state.editSession?.document?.maxRows ?: Int.MAX_VALUE
        // An explicit insert on the empty spare row would only produce the row typing already
        // creates, at the price of a full workbook rewrite; the same for deleting it.
        val spare = chrome.grid.isSpareRow(row)
        val menu = JPopupMenu()
        addClipboardItems(menu)
        menu.addSeparator()
        val above = menuItem("edit.menu.insertRowAbove") {
            edits.applyStructural(WorkbookEdit.InsertRows(sheet.index, row, 1))
        }
        val below = menuItem("edit.menu.insertRowBelow") {
            edits.applyStructural(WorkbookEdit.InsertRows(sheet.index, min(row + 1, maxRows - 1), 1))
        }
        below.isEnabled = editableNow() && !spare && row + 1 < maxRows
        above.isEnabled = editableNow() && !spare
        menu.add(above)
        menu.add(below)
        menu.addSeparator()
        val delete = menuItem("edit.menu.deleteRows") { deleteSelectedRows() }
        delete.isEnabled = editableNow() && !spare
        menu.add(delete)
        menu.show(event.component, event.x, event.y)
    }

    fun showColumnMenu(col: Int, event: MouseEvent) {
        val sheet = chrome.grid.sheet ?: return
        val maxCols = state.editSession?.document?.maxCols ?: Int.MAX_VALUE
        val spare = chrome.grid.isSpareColumn(col)
        val menu = JPopupMenu()
        addClipboardItems(menu)
        menu.addSeparator()
        val left = menuItem("edit.menu.insertColumnLeft") {
            edits.applyStructural(WorkbookEdit.InsertColumns(sheet.index, col, 1))
        }
        val right = menuItem("edit.menu.insertColumnRight") {
            edits.applyStructural(WorkbookEdit.InsertColumns(sheet.index, min(col + 1, maxCols - 1), 1))
        }
        left.isEnabled = editableNow() && !spare
        right.isEnabled = editableNow() && !spare && col + 1 < maxCols
        menu.add(left)
        menu.add(right)
        menu.addSeparator()
        val delete = menuItem("edit.menu.deleteColumns") { deleteSelectedColumns() }
        delete.isEnabled = editableNow() && !spare
        menu.add(delete)
        menu.show(event.component, event.x, event.y)
    }

    fun showCellMenu(row: Int, col: Int, event: MouseEvent) {
        val sheet = chrome.grid.sheet ?: return
        val maxRows = state.editSession?.document?.maxRows ?: Int.MAX_VALUE
        val maxCols = state.editSession?.document?.maxCols ?: Int.MAX_VALUE
        val spareRow = chrome.grid.isSpareRow(row)
        val spareCol = chrome.grid.isSpareColumn(col)
        val menu = JPopupMenu()
        val editCell = menuItem("edit.menu.editCell") { chrome.grid.beginEdit(row, col) }
        editCell.isEnabled = editableNow()
        menu.add(editCell)
        addClipboardItems(menu)
        menu.addSeparator()

        val rowAbove = menuItem("edit.menu.insertRowAbove") {
            edits.applyStructural(WorkbookEdit.InsertRows(sheet.index, row, 1))
        }
        val rowBelow = menuItem("edit.menu.insertRowBelow") {
            edits.applyStructural(WorkbookEdit.InsertRows(sheet.index, min(row + 1, maxRows - 1), 1))
        }
        rowAbove.isEnabled = editableNow() && !spareRow
        rowBelow.isEnabled = editableNow() && !spareRow && row + 1 < maxRows
        menu.add(rowAbove)
        menu.add(rowBelow)
        val deleteRows = menuItem("edit.menu.deleteRows") { deleteSelectedRows() }
        val selection = chrome.grid.selection
        val onlySpareRow = spareRow && selection.startRow == selection.endRow
        val onlySpareCol = spareCol && selection.startCol == selection.endCol
        deleteRows.isEnabled = editableNow() && !onlySpareRow
        menu.add(deleteRows)
        menu.addSeparator()

        val colLeft = menuItem("edit.menu.insertColumnLeft") {
            edits.applyStructural(WorkbookEdit.InsertColumns(sheet.index, col, 1))
        }
        val colRight = menuItem("edit.menu.insertColumnRight") {
            edits.applyStructural(WorkbookEdit.InsertColumns(sheet.index, min(col + 1, maxCols - 1), 1))
        }
        colLeft.isEnabled = editableNow() && !spareCol
        colRight.isEnabled = editableNow() && !spareCol && col + 1 < maxCols
        menu.add(colLeft)
        menu.add(colRight)
        val deleteCols = menuItem("edit.menu.deleteColumns") { deleteSelectedColumns() }
        deleteCols.isEnabled = editableNow() && !onlySpareCol
        menu.add(deleteCols)
        menu.addSeparator()

        val undoItem = menuItem("toolbar.undo") { edits.undo() }
        undoItem.isEnabled = editableNow() && state.editSession?.canUndo == true
        val redoItem = menuItem("toolbar.redo") { edits.redo() }
        redoItem.isEnabled = editableNow() && state.editSession?.canRedo == true
        val saveItem = menuItem("toolbar.save") { saver.requestSave() }
        saveItem.isEnabled = editableNow() && state.editSession?.isModified == true
        menu.add(undoItem)
        menu.add(redoItem)
        menu.add(saveItem)
        menu.show(event.component, event.x, event.y)
    }

    fun showSheetMenu(index: Int, event: MouseEvent) {
        val session = state.editSession ?: return
        val sheet = session.document.sheets.firstOrNull { it.index == index } ?: return
        val menu = JPopupMenu()
        val rename = menuItem("edit.menu.renameSheet") { chrome.tabs.beginRename(index) }
        rename.isEnabled = editableNow() && !sheet.hidden
        menu.add(rename)
        val delete = menuItem("edit.menu.deleteSheet") { sheets.deleteSheet(index) }
        delete.isEnabled = editableNow() && sheets.canDelete(session.document, sheet)
        menu.add(delete)
        menu.show(event.component, event.x, event.y)
    }

    private fun deleteSelectedRows() {
        val sheet = chrome.grid.sheet ?: return
        val selection = chrome.grid.selection
        edits.applyStructural(WorkbookEdit.DeleteRows(sheet.index, selection.startRow, selection.rowCount))
    }

    private fun deleteSelectedColumns() {
        val sheet = chrome.grid.sheet ?: return
        val selection = chrome.grid.selection
        edits.applyStructural(WorkbookEdit.DeleteColumns(sheet.index, selection.startCol, selection.colCount))
    }

    /** Copy / paste / clear entries shared by the cell, row and column context menus. */
    private fun addClipboardItems(menu: JPopupMenu) {
        val shortcuts = XlsKeyBindings.fromPlatform()
        val copy = menuItem("edit.menu.copy", shortcuts.copy.firstOrNull()) {
            chrome.grid.copySelection()
        }
        copy.isEnabled = chrome.grid.sheet != null
        val paste = menuItem("edit.menu.paste", shortcuts.paste.firstOrNull()) {
            edits.pasteFromClipboard()
        }
        paste.isEnabled = editableNow() && XlsClipboard.hasContent()
        menu.add(copy)
        menu.add(paste)
        val pasteValues = menuItem("edit.menu.pasteValues", shortcuts.pasteValues.firstOrNull()) {
            edits.pasteFromClipboard(PasteMode.VALUES_ONLY)
        }
        pasteValues.isEnabled = editableNow() && XlsClipboard.hasContent()
        menu.add(pasteValues)
        val pasteFormat = menuItem("edit.menu.pasteFormat", shortcuts.pasteFormat.firstOrNull()) {
            edits.pasteFromClipboard(PasteMode.FORMAT_ONLY)
        }
        pasteFormat.isEnabled = editableNow() && canPasteFormatting()
        menu.add(pasteFormat)
        val clear = menuItem("edit.menu.clear") { edits.clearSelectionContents() }
        clear.isEnabled = editableNow()
        menu.add(clear)
        val clearFormat = menuItem("edit.menu.clearFormat") { edits.clearSelectionFormatting() }
        clearFormat.isEnabled = editableNow()
        menu.add(clearFormat)
    }

    /**
     * "Paste formatting only" needs a description of the formatting: the portable styles of a
     * copied block, the style records of this very workbook, or an HTML table. Plain text carries
     * none.
     */
    private fun canPasteFormatting(): Boolean {
        val block = XlsClipboard.readBlock()
        if (block != null) {
            return block.hasStyles || (block.workbookId != null && block.workbookId == state.editSession?.id)
        }
        return XlsClipboard.readHtml() != null
    }

    private fun menuItem(key: String, accelerator: KeyStroke? = null, action: () -> Unit): JMenuItem {
        val item = JMenuItem(XlsViewerBundle.message(key))
        if (accelerator != null) item.accelerator = accelerator
        item.addActionListener { action() }
        return item
    }

    private fun editableNow(): Boolean = state.editableNow()
}
