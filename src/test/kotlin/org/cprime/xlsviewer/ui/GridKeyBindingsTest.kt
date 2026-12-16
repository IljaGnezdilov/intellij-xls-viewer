package org.cprime.xlsviewer.ui

import org.cprime.xlsviewer.model.SheetModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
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
        grid.onFind = {} // the find stroke follows the same lifecycle as the others
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.META_DOWN_MASK))
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))

        val inputMap = grid.getInputMap(JComponent.WHEN_FOCUSED)
        assertNull(inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.META_DOWN_MASK)))
        assertNotNull(inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK)))
        // the find stroke follows the same lifecycle
        assertNull(inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_F, InputEvent.META_DOWN_MASK)))
        assertNotNull(inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_F, InputEvent.CTRL_DOWN_MASK)))
    }

    @Test
    fun `the find stroke appears with onFind and disappears with null`() {
        val grid = XlsGridComponent()
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))
        val inputMap = grid.getInputMap(JComponent.WHEN_FOCUSED)
        // The setter reads the active keymap, so the expected stroke comes from the same source.
        val findStroke = XlsKeyBindings.fromPlatform().find.first()
        assertNull(inputMap.get(findStroke), "a grid without an owner must not swallow the find stroke")

        grid.onFind = {}
        assertNotNull(inputMap.get(findStroke), "setting the listener binds the stroke right away")
        assertNotNull(grid.actionMap["xls-find-0"])

        grid.onFind = null
        assertNull(inputMap.get(findStroke), "clearing the listener unbinds the stroke")
        assertNull(grid.actionMap["xls-find-0"])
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

    @Test
    fun `the find stroke is bound and invokes onFind`() {
        val grid = XlsGridComponent()
        var finds = 0
        grid.onFind = { finds++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))

        val inputMap = grid.getInputMap(JComponent.WHEN_FOCUSED)
        val findKey = inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_F, InputEvent.CTRL_DOWN_MASK))
        assertNotNull(findKey)

        val action = grid.actionMap.get(findKey)
        assertNotNull(action)
        action!!.actionPerformed(ActionEvent(grid, ActionEvent.ACTION_PERFORMED, "find"))
        assertEquals(1, finds)
    }

    @Test
    fun `the grid leaves the find next stroke free`() {
        val grid = XlsGridComponent()
        grid.onFind = {}
        grid.installKeyBindings(XlsKeyBindings.fromPlatform())

        val inputMap = grid.getInputMap(JComponent.WHEN_FOCUSED)
        val bindings = XlsKeyBindings.fromPlatform()
        for (stroke in bindings.findNext + bindings.findPrevious) {
            assertNull(inputMap.get(stroke), "the grid must not swallow $stroke")
        }
    }

    @Test
    fun `the grid leaves the goto cell strokes free`() {
        val grid = XlsGridComponent()
        grid.installKeyBindings(XlsKeyBindings.fromPlatform())

        val inputMap = grid.getInputMap(JComponent.WHEN_FOCUSED)
        for (stroke in XlsKeyBindings.fromPlatform().gotoCell) {
            assertNull(inputMap.get(stroke), "the grid must not swallow $stroke")
        }
    }

    @Test
    fun `find does not fire while a cell is being edited`() {
        val grid = XlsGridComponent()
        grid.editingEnabled = true
        grid.setSheet(SheetModel.empty(), 1f)
        var finds = 0
        grid.onFind = { finds++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))
        grid.beginEdit(0, 0)
        assertTrue(grid.isEditing)

        val inputMap = grid.getInputMap(JComponent.WHEN_FOCUSED)
        val action = grid.actionMap.get(inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_F, InputEvent.CTRL_DOWN_MASK)))
        assertNotNull(action)
        action!!.actionPerformed(ActionEvent(grid, ActionEvent.ACTION_PERFORMED, "find"))
        assertEquals(0, finds, "the in-place editor owns the keystroke while it is open")
    }
}
