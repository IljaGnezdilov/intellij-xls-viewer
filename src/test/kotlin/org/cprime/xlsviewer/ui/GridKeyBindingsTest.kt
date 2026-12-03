package org.cprime.xlsviewer.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.JComponent
import javax.swing.KeyStroke

class GridKeyBindingsTest {

    @Test
    fun `editing shortcuts come from the resolved bindings`() {
        val grid = XlsGridComponent()
        var undone = 0
        grid.onUndo = { undone++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.META_DOWN_MASK))

        val inputMap = grid.getInputMap(JComponent.WHEN_FOCUSED)
        val undoKey = inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.META_DOWN_MASK))
        assertNotNull(undoKey)
        assertNull(inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK)))

        val action = grid.actionMap.get(undoKey)
        assertNotNull(action)
        action!!.actionPerformed(ActionEvent(grid, ActionEvent.ACTION_PERFORMED, "undo"))
        assertEquals(1, undone)
    }

    @Test
    fun `reinstalling removes the previous keymap strokes`() {
        val grid = XlsGridComponent()
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.META_DOWN_MASK))
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))

        val inputMap = grid.getInputMap(JComponent.WHEN_FOCUSED)
        assertNull(inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.META_DOWN_MASK)))
        assertNotNull(inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK)))
    }

    @Test
    fun `copy and paste are bound from the resolved bindings`() {
        val grid = XlsGridComponent()
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.META_DOWN_MASK))

        val inputMap = grid.getInputMap(JComponent.WHEN_FOCUSED)
        assertNotNull(inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_C, InputEvent.META_DOWN_MASK)))
        assertNotNull(inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_V, InputEvent.META_DOWN_MASK)))
        assertNull(inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_C, InputEvent.CTRL_DOWN_MASK)))
    }
}
