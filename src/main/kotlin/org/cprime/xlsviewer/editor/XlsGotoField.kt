package org.cprime.xlsviewer.editor

import com.intellij.ui.JBColor
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import org.cprime.xlsviewer.XlsViewerBundle
import java.awt.BorderLayout
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.UIManager

/**
 * The "go to cell" input: a compact single-line field for a cell address in the canonical
 * `[Sheet]B5` form: one sheet block (a name, a one-based number or a quoted name) followed by a
 * bare coordinate token (row, column or a merged cell such as `B8`); square brackets are a sheet
 * selector only. The text is parsed by `GotoCellParser` (see its KDoc for the full grammar).
 *
 * The field owns no navigation state: the host wires [onSubmit] and [onCancel]. Enter in the
 * field calls [onSubmit] and Esc calls [onCancel]; the host calls [setText] to prefill an address
 * (the whole text is selected, so typing replaces it) and [focusField] to move the keyboard into
 * the field. The tooltip and the accessible name come from the `goto.tooltip` bundle key.
 */
class XlsGotoField : JPanel(BorderLayout()) {

    /** Enter in the field; the host parses [text] and jumps to the target. */
    var onSubmit: (() -> Unit)? = null

    /** Esc in the field; the host closes the field. */
    var onCancel: (() -> Unit)? = null

    internal val inputField = JBTextField()

    /** The current address text. */
    val text: String get() = inputField.text

    init {
        val borderColor = UIManager.getColor("Borders.color") ?: JBColor.GRAY
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, borderColor),
            JBUI.Borders.empty(4, 6),
        )

        inputField.columns = 20
        add(inputField, BorderLayout.CENTER)

        val tooltip = XlsViewerBundle.message("goto.tooltip")
        inputField.toolTipText = tooltip
        inputField.accessibleContext.accessibleName = tooltip

        bindKeys()
    }

    /** Fills the field and selects the whole text, so typing over the prefill replaces it. */
    fun setText(text: String) {
        inputField.text = text
        inputField.selectAll()
    }

    /** Moves the keyboard into the field; [selectAll] selects the whole text for typing over. */
    fun focusField(selectAll: Boolean = true) {
        inputField.requestFocusInWindow()
        if (selectAll) inputField.selectAll()
    }

    private fun bindKeys() {
        val inputMap = inputField.getInputMap(JComponent.WHEN_FOCUSED)
        val actionMap = inputField.actionMap
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "xls-goto-submit")
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "xls-goto-cancel")
        actionMap.put("xls-goto-submit", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) {
                onSubmit?.invoke()
            }
        })
        actionMap.put("xls-goto-cancel", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) {
                onCancel?.invoke()
            }
        })
    }
}
