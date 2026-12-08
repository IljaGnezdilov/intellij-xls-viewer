package org.cprime.xlsviewer.ui

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.Shortcut
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.KeyStroke

class XlsKeyBindingsTest {

    private val ctrl = InputEvent.CTRL_DOWN_MASK
    private val meta = InputEvent.META_DOWN_MASK

    private fun stroke(keyCode: Int, modifiers: Int = 0): KeyStroke = KeyStroke.getKeyStroke(keyCode, modifiers)

    private fun shortcut(keyCode: Int, modifiers: Int = 0): KeyboardShortcut =
        KeyboardShortcut(stroke(keyCode, modifiers), null)

    @Test
    fun `windows fallback uses control`() {
        val bindings = XlsKeyBindings.forMenuMask(ctrl)

        assertEquals(listOf(stroke(KeyEvent.VK_Z, ctrl)), bindings.undo)
        assertEquals(
            listOf(stroke(KeyEvent.VK_Z, ctrl or InputEvent.SHIFT_DOWN_MASK), stroke(KeyEvent.VK_Y, ctrl)),
            bindings.redo,
        )
        assertEquals(listOf(stroke(KeyEvent.VK_C, ctrl)), bindings.copy)
        assertEquals(listOf(stroke(KeyEvent.VK_V, ctrl)), bindings.paste)
    }

    @Test
    fun `mac fallback uses command and never command Y`() {
        val bindings = XlsKeyBindings.forMenuMask(meta)

        assertEquals(listOf(stroke(KeyEvent.VK_Z, meta)), bindings.undo)
        assertEquals(listOf(stroke(KeyEvent.VK_Z, meta or InputEvent.SHIFT_DOWN_MASK)), bindings.redo)
        assertFalse(bindings.redo.any { it.keyCode == KeyEvent.VK_Y })
        assertFalse(bindings.undo.any { it.modifiers == ctrl })
        assertEquals(listOf(stroke(KeyEvent.VK_C, meta)), bindings.copy)
        assertEquals(listOf(stroke(KeyEvent.VK_V, meta)), bindings.paste)
    }

    @Test
    fun `ide keymap shortcuts win over the fallback`() {
        val bindings = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId == IdeActions.ACTION_UNDO) listOf(shortcut(KeyEvent.VK_U, ctrl)) else emptyList()
        }

        assertEquals(listOf(stroke(KeyEvent.VK_U, ctrl)), bindings.undo)
        assertFalse(stroke(KeyEvent.VK_Z, ctrl) in bindings.undo)
        // the other commands still fall back to the platform modifier
        assertEquals(listOf(stroke(KeyEvent.VK_C, ctrl)), bindings.copy)
    }

    @Test
    fun `mac keymap shortcuts are used on any platform`() {
        val bindings = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            when (actionId) {
                IdeActions.ACTION_COPY -> listOf(shortcut(KeyEvent.VK_C, meta))
                IdeActions.ACTION_PASTE -> listOf(shortcut(KeyEvent.VK_V, meta))
                else -> emptyList()
            }
        }

        assertEquals(listOf(stroke(KeyEvent.VK_C, meta)), bindings.copy)
        assertEquals(listOf(stroke(KeyEvent.VK_V, meta)), bindings.paste)
    }

    @Test
    fun `alt based and two stroke shortcuts are ignored`() {
        val bindings = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId != IdeActions.ACTION_UNDO) {
                emptyList()
            } else {
                listOf(
                    shortcut(KeyEvent.VK_BACK_SPACE, InputEvent.ALT_DOWN_MASK),
                    KeyboardShortcut(stroke(KeyEvent.VK_U, ctrl), stroke(KeyEvent.VK_Z, ctrl)),
                )
            }
        }

        assertEquals(listOf(stroke(KeyEvent.VK_Z, ctrl)), bindings.undo)
    }

    @Test
    fun `control Y is an extra redo that the keymap does not duplicate`() {
        val bindings = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId == IdeActions.ACTION_REDO) {
                listOf<Shortcut>(
                    shortcut(KeyEvent.VK_Z, ctrl or InputEvent.SHIFT_DOWN_MASK),
                    shortcut(KeyEvent.VK_Y, ctrl),
                )
            } else {
                emptyList()
            }
        }

        assertEquals(
            listOf(stroke(KeyEvent.VK_Z, ctrl or InputEvent.SHIFT_DOWN_MASK), stroke(KeyEvent.VK_Y, ctrl)),
            bindings.redo,
        )
    }

    @Test
    fun `paste variants add shift and alt to the paste shortcut`() {
        val shift = InputEvent.SHIFT_DOWN_MASK
        val alt = InputEvent.ALT_DOWN_MASK

        val windows = XlsKeyBindings.forMenuMask(ctrl)
        assertEquals(listOf(stroke(KeyEvent.VK_V, ctrl or shift)), windows.pasteValues)
        assertEquals(listOf(stroke(KeyEvent.VK_V, ctrl or alt)), windows.pasteFormat)

        val mac = XlsKeyBindings.forMenuMask(meta)
        assertEquals(listOf(stroke(KeyEvent.VK_V, meta or shift)), mac.pasteValues)
        assertEquals(listOf(stroke(KeyEvent.VK_V, meta or alt)), mac.pasteFormat)
    }

    @Test
    fun `paste variants follow a rebound paste shortcut`() {
        val bindings = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId == IdeActions.ACTION_PASTE) listOf(shortcut(KeyEvent.VK_B, ctrl)) else emptyList()
        }

        assertEquals(listOf(stroke(KeyEvent.VK_B, ctrl)), bindings.paste)
        assertEquals(listOf(stroke(KeyEvent.VK_B, ctrl or InputEvent.SHIFT_DOWN_MASK)), bindings.pasteValues)
        assertEquals(listOf(stroke(KeyEvent.VK_B, ctrl or InputEvent.ALT_DOWN_MASK)), bindings.pasteFormat)
    }

    @Test
    fun `a paste variant that is already taken is dropped`() {
        // the keymap pastes with Ctrl+Shift+V, so "paste values" would collide with it
        val bindings = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId == IdeActions.ACTION_PASTE) {
                listOf(shortcut(KeyEvent.VK_V, ctrl or InputEvent.SHIFT_DOWN_MASK))
            } else {
                emptyList()
            }
        }

        assertEquals(listOf(stroke(KeyEvent.VK_V, ctrl or InputEvent.SHIFT_DOWN_MASK)), bindings.paste)
        assertTrue(bindings.pasteValues.isEmpty())
    }
}
