package org.cprime.xlsviewer.editor

import org.cprime.xlsviewer.XlsViewerBundle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import javax.swing.JComponent
import javax.swing.KeyStroke

/**
 * The "go to cell" field in isolation: the submit and cancel keys, the prefill selection and the
 * bundle-driven tooltip and accessible name.
 */
class XlsGotoFieldTest {

    @Test
    fun `Enter submits and Esc cancels`() {
        val field = XlsGotoField()
        var submitted = 0
        var cancelled = 0
        field.onSubmit = { submitted++ }
        field.onCancel = { cancelled++ }
        fireGotoKey(field, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0))
        fireGotoKey(field, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0))
        assertEquals(1, submitted)
        assertEquals(1, cancelled)
    }

    @Test
    fun `setText fills the field and selects the whole text`() {
        val field = XlsGotoField()
        field.setText("[Sheet1]B5")
        assertEquals("[Sheet1]B5", field.text)
        assertEquals("[Sheet1]B5", field.inputField.text)
        assertEquals("[Sheet1]B5", field.inputField.selectedText)
        assertEquals(0, field.inputField.selectionStart)
        assertEquals(field.text.length, field.inputField.selectionEnd)
    }

    @Test
    fun `the tooltip and the accessible name come from the bundle`() {
        val field = XlsGotoField()
        val tooltip = XlsViewerBundle.message("goto.tooltip")
        assertTrue(tooltip.isNotEmpty())
        assertEquals(tooltip, field.inputField.toolTipText)
        assertEquals(tooltip, field.inputField.accessibleContext.accessibleName)
    }

    private fun fireGotoKey(field: XlsGotoField, stroke: KeyStroke) {
        val inputMap = field.inputField.getInputMap(JComponent.WHEN_FOCUSED)
        val action = field.inputField.actionMap[inputMap[stroke]]
        checkNotNull(action) { "the goto field must bind $stroke" }
        action.actionPerformed(ActionEvent(field, ActionEvent.ACTION_PERFORMED, stroke.toString()))
    }
}
