package org.cprime.xlsviewer.editor.goto

import org.cprime.xlsviewer.editor.state.EditorPanelState
import org.cprime.xlsviewer.editor.ui.EditorChrome
import org.cprime.xlsviewer.ui.XlsKeyBindings
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.FocusListener
import javax.swing.AbstractAction
import javax.swing.JComponent
import javax.swing.KeyStroke
import javax.swing.SwingUtilities

/**
 * "Go to cell" behaviour of the editor panel: the overlay field callbacks, the parse-and-navigate
 * submit and the `Ctrl+G` binding.
 *
 * The field is opened only when a document and a sheet are loaded and the in-place cell editor
 * is closed (the grid action carries the same `isEditing` guard, so the shortcut never fires
 * while a cell is being edited). Submitting resolves the address with [GotoCellParser]; an
 * unparseable address returns `false`, keeps the field open and focused, and leaves the
 * selection alone. A valid target hides the field and either selects the target sheet through
 * [onSelectSheet] or moves the cursor in the shown one.
 *
 * The lifecycle mirrors `SearchController`: the shortcut is installed on the panel input map,
 * the active keymap is re-read whenever the grid or the field gains focus, and [reset] hides the
 * field without touching the selection. Navigation only - nothing is written to the workbook or
 * to the edit session.
 */
internal class GotoCellController(
    private val keysHost: JComponent,
    private val state: EditorPanelState,
    private val chrome: EditorChrome,
    private val onSelectSheet: (sheet: Int, row: Int, col: Int) -> Unit,
) {
    private var gotoStrokes: List<KeyStroke> = emptyList()
    private var focusListener: FocusListener? = null

    init {
        chrome.gotoField.onSubmit = { submit() }
        chrome.gotoField.onCancel = { close() }
        keysHost.actionMap.put("xls-open-goto", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) {
                if (!chrome.grid.isEditing) open()
            }
        })
        installGotoKeys()
        // The active keymap can change while the editor is open; re-reading the goto strokes
        // when the grid or the field gets its focus back keeps the panel binding in step. The
        // panel itself never becomes the focus owner, so the listener lives on both components
        // that can hold the focus inside it.
        val focusListener = object : FocusAdapter() {
            override fun focusGained(event: FocusEvent) {
                installGotoKeys()
            }

            override fun focusLost(event: FocusEvent) {
                // Close only when the focus leaves the field's subtree: opening the field moves
                // the focus from the grid to the field itself, and that grid event must not
                // close the field it just opened. A click outside leaves the subtree and closes.
                val outside = event.oppositeComponent == null ||
                    !SwingUtilities.isDescendingFrom(event.oppositeComponent, chrome.gotoField)
                if (outside && chrome.gotoField.isVisible) close()
            }
        }
        this.focusListener = focusListener
        chrome.grid.addFocusListener(focusListener)
        chrome.gotoField.inputField.addFocusListener(focusListener)
    }

    /** Shows the field and prefills the active address; an open field only takes the focus back. */
    fun open() {
        if (state.document == null || chrome.grid.sheet == null || chrome.grid.isEditing) return
        if (chrome.gotoField.isVisible) {
            // Keep the text the user already typed instead of overwriting it with the active cell.
            chrome.gotoField.focusField(selectAll = true)
            return
        }
        val sheet = chrome.grid.sheet ?: return
        chrome.gotoField.setText(GotoCellParser.format(sheet.name, chrome.grid.activeRow, chrome.grid.activeCol))
        chrome.setGotoFieldVisible(true)
        chrome.gotoField.focusField()
    }

    /**
     * Parses the field text and selects the target. Returns `false` when the text is not a valid
     * address: the field stays open with its focus and the selection is unchanged.
     */
    fun submit(): Boolean {
        val doc = state.document ?: return false
        val sheet = chrome.grid.sheet ?: return false
        val target = GotoCellParser.parse(
            chrome.gotoField.text,
            sheet.index,
            chrome.grid.activeRow,
            chrome.grid.activeCol,
            doc.sheets,
        ) ?: return false
        chrome.setGotoFieldVisible(false)
        if (target.sheetIndex != sheet.index) {
            onSelectSheet(target.sheetIndex, target.row, target.col)
        } else {
            chrome.grid.selectCell(target.row, target.col)
        }
        chrome.grid.requestFocusInWindow()
        return true
    }

    /** Hides the field before moving the focus back to the grid, so focusLost sees it hidden. */
    fun close() {
        reset()
        chrome.grid.requestFocusInWindow()
    }

    /** Hides the field without moving the focus; used by close and by document reloads. */
    fun reset() {
        chrome.setGotoFieldVisible(false)
    }

    /**
     * Binds the IDE goto-cell strokes on the panel; re-installing removes the previous ones
     * first. The strokes are always installed on the whole editor - unlike the search
     * next/previous strokes they do not depend on a visible bar. The keymap is re-read on every
     * call, which is why the grid and the field re-install it when they gain focus.
     */
    private fun installGotoKeys() {
        val inputMap = keysHost.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        for (stroke in gotoStrokes) inputMap.remove(stroke)
        val bindings = XlsKeyBindings.fromPlatform()
        gotoStrokes = bindings.gotoCell
        for (stroke in gotoStrokes) inputMap.put(stroke, "xls-open-goto")
    }

    fun dispose() {
        reset()
        chrome.gotoField.onSubmit = null
        chrome.gotoField.onCancel = null
        focusListener?.let {
            chrome.grid.removeFocusListener(it)
            chrome.gotoField.inputField.removeFocusListener(it)
        }
        focusListener = null
        val inputMap = keysHost.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        for (stroke in gotoStrokes) inputMap.remove(stroke)
        gotoStrokes = emptyList()
    }
}
