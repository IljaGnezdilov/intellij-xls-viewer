package org.cprime.xlsviewer.ui

import org.cprime.xlsviewer.model.SheetModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.JPanel
import javax.swing.JTextField

class XlsUndoKeyDispatcherTest {

    private fun keyEvent(
        source: Component,
        id: Int,
        keyCode: Int,
        modifiers: Int,
    ): KeyEvent = KeyEvent(source, id, System.currentTimeMillis(), modifiers, keyCode, KeyEvent.CHAR_UNDEFINED)

    private fun keyPressed(grid: XlsGridComponent, keyCode: Int, modifiers: Int): KeyEvent =
        keyEvent(grid, KeyEvent.KEY_PRESSED, keyCode, modifiers)

    @Test
    fun `undo stroke invokes onUndo and consumes the event`() {
        val grid = XlsGridComponent()
        var undone = 0
        grid.onUndo = { undone++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))

        val consumed = XlsUndoKeyDispatcher().dispatch(keyPressed(grid, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK))

        assertTrue(consumed)
        assertEquals(1, undone)
    }

    @Test
    fun `redo strokes invoke onRedo and consume the event`() {
        val grid = XlsGridComponent()
        var redone = 0
        grid.onRedo = { redone++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))
        val dispatcher = XlsUndoKeyDispatcher()

        assertTrue(dispatcher.dispatch(keyPressed(grid, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK)))
        assertTrue(dispatcher.dispatch(keyPressed(grid, KeyEvent.VK_Y, InputEvent.CTRL_DOWN_MASK)))

        assertEquals(2, redone)
    }

    @Test
    fun `a stroke that is not undo or redo is not consumed`() {
        val grid = XlsGridComponent()
        var undone = 0
        var redone = 0
        grid.onUndo = { undone++ }
        grid.onRedo = { redone++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))

        val consumed = XlsUndoKeyDispatcher().dispatch(keyPressed(grid, KeyEvent.VK_C, InputEvent.CTRL_DOWN_MASK))

        assertFalse(consumed)
        assertEquals(0, undone)
        assertEquals(0, redone)
    }

    @Test
    fun `an event whose component is not the grid is not consumed`() {
        val grid = XlsGridComponent()
        var undone = 0
        grid.onUndo = { undone++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))
        val dispatcher = XlsUndoKeyDispatcher()

        for (source in listOf(JPanel(), JTextField())) {
            val consumed = dispatcher.dispatch(keyEvent(source, KeyEvent.KEY_PRESSED, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK))
            assertFalse(consumed, "an event from ${source.javaClass.simpleName} must not be consumed")
        }
        assertEquals(0, undone)
    }

    @Test
    fun `key released and key typed events are not consumed`() {
        val grid = XlsGridComponent()
        var undone = 0
        grid.onUndo = { undone++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))
        val dispatcher = XlsUndoKeyDispatcher()

        assertFalse(dispatcher.dispatch(keyEvent(grid, KeyEvent.KEY_RELEASED, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK)))
        // KEY_TYPED carries a key char and no key code; an undo stroke cannot be typed.
        val typed = KeyEvent(grid, KeyEvent.KEY_TYPED, System.currentTimeMillis(), 0, KeyEvent.VK_UNDEFINED, 'z')
        assertFalse(dispatcher.dispatch(typed))
        assertEquals(0, undone)
    }

    @Test
    fun `a grid without callbacks still consumes the undo stroke`() {
        val grid = XlsGridComponent()
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))

        val consumed = XlsUndoKeyDispatcher().dispatch(keyPressed(grid, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK))

        assertTrue(consumed)
    }

    @Test
    fun `an open cell editor keeps the key`() {
        val grid = XlsGridComponent()
        grid.editingEnabled = true
        grid.setSheet(SheetModel.empty(), 1f)
        var undone = 0
        grid.onUndo = { undone++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))
        grid.beginEdit(0, 0)
        assertTrue(grid.isEditing)

        val consumed = XlsUndoKeyDispatcher().dispatch(keyPressed(grid, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK))

        assertFalse(consumed)
        assertEquals(0, undone)
    }

    @Test
    fun `the strokes follow the last installKeyBindings call`() {
        val grid = XlsGridComponent()
        var undone = 0
        grid.onUndo = { undone++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.META_DOWN_MASK))
        val dispatcher = XlsUndoKeyDispatcher()

        assertFalse(dispatcher.dispatch(keyPressed(grid, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK)))
        assertTrue(dispatcher.dispatch(keyPressed(grid, KeyEvent.VK_Z, InputEvent.META_DOWN_MASK)))
        assertEquals(1, undone)

        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))

        assertFalse(dispatcher.dispatch(keyPressed(grid, KeyEvent.VK_Z, InputEvent.META_DOWN_MASK)))
        assertTrue(dispatcher.dispatch(keyPressed(grid, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK)))
        assertEquals(2, undone)
    }

    @Test
    fun `a grid in a read-only state still consumes the stroke`() {
        val grid = XlsGridComponent()
        grid.editingEnabled = false
        var undone = 0
        grid.onUndo = { undone++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))

        val consumed = XlsUndoKeyDispatcher().dispatch(keyPressed(grid, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK))

        assertTrue(consumed)
        assertEquals(1, undone)
    }

    @Test
    fun `an event from a descendant of the grid resolves to the grid`() {
        val grid = XlsGridComponent()
        val child = JTextField()
        grid.add(child)
        var undone = 0
        grid.onUndo = { undone++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))

        val consumed = XlsUndoKeyDispatcher().dispatch(keyEvent(child, KeyEvent.KEY_PRESSED, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK))

        assertTrue(consumed)
        assertEquals(1, undone)
    }

    @Test
    fun `resolveUndoGrid falls back to a focus owner inside the grid`() {
        val container = JPanel()
        val grid = XlsGridComponent()
        val child = JTextField()
        grid.add(child)
        container.add(grid)

        // The live IDE hands the frame (an ancestor of the grid, not a descendant) as the
        // event's component; the focus owner chain decides.
        assertSame(grid, resolveUndoGrid(container, child))
        assertSame(grid, resolveUndoGrid(JPanel(), grid))
        assertSame(grid, resolveUndoGrid(grid, null))
    }

    @Test
    fun `resolveUndoGrid returns null when neither chain reaches a grid`() {
        val container = JPanel()
        val grid = XlsGridComponent()
        container.add(grid)

        // The component chain only walks up: an ancestor of the grid is not the grid.
        assertNull(resolveUndoGrid(container, null))
        assertNull(resolveUndoGrid(JPanel(), JTextField()))
        assertNull(resolveUndoGrid(null, null))
        val dispatcher = XlsUndoKeyDispatcher()
        var undone = 0
        grid.onUndo = { undone++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))
        // A non-grid component with no focus inside any grid (pure JVM: focusOwner is null).
        assertFalse(dispatcher.dispatch(keyEvent(JPanel(), KeyEvent.KEY_PRESSED, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK)))
        assertEquals(0, undone)
    }

    @Test
    fun `dispatchWithFocusOwner resolves the grid through a non-grid event component`() {
        val container = JPanel()
        val grid = XlsGridComponent()
        container.add(grid)
        var undone = 0
        grid.onUndo = { undone++ }
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))
        val dispatcher = XlsUndoKeyDispatcher()
        // The live IDE hands the frame (an ancestor of the grid) as the event's component; the
        // injected focus owner is the one that has to resolve the grid.
        val event = keyEvent(container, KeyEvent.KEY_PRESSED, KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK)

        assertTrue(dispatcher.dispatchWithFocusOwner(event, grid))
        assertEquals(1, undone)

        assertFalse(dispatcher.dispatchWithFocusOwner(event, JPanel()))
        assertEquals(1, undone)
    }
}
