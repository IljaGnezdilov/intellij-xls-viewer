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

    @Test
    fun `find falls back to the platform modifier shortcut`() {
        assertEquals(listOf(stroke(KeyEvent.VK_F, ctrl)), XlsKeyBindings.forMenuMask(ctrl).find)
        assertEquals(listOf(stroke(KeyEvent.VK_F, meta)), XlsKeyBindings.forMenuMask(meta).find)
    }

    @Test
    fun `a rebound find shortcut is honoured`() {
        val bindings = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId == IdeActions.ACTION_FIND) listOf(shortcut(KeyEvent.VK_G, ctrl)) else emptyList()
        }

        assertEquals(listOf(stroke(KeyEvent.VK_G, ctrl)), bindings.find)
    }

    @Test
    fun `alt based and two stroke find shortcuts fall back to the platform shortcut`() {
        val bindings = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId != IdeActions.ACTION_FIND) {
                emptyList()
            } else {
                listOf(
                    shortcut(KeyEvent.VK_F, InputEvent.ALT_DOWN_MASK),
                    KeyboardShortcut(stroke(KeyEvent.VK_F, ctrl), stroke(KeyEvent.VK_G, ctrl)),
                )
            }
        }

        assertEquals(listOf(stroke(KeyEvent.VK_F, ctrl)), bindings.find)
    }

    @Test
    fun `find drops a stroke another grid command already uses`() {
        // the user bound Find to the copy stroke
        val collideCopy = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId == IdeActions.ACTION_FIND) listOf(shortcut(KeyEvent.VK_C, ctrl)) else emptyList()
        }
        assertTrue(collideCopy.find.isEmpty(), "find must not shadow the grid copy")

        // the derived "paste values" stroke (Ctrl+Shift+V) is taken too
        val collidePaste = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId == IdeActions.ACTION_FIND) {
                listOf(shortcut(KeyEvent.VK_V, ctrl or InputEvent.SHIFT_DOWN_MASK))
            } else {
                emptyList()
            }
        }
        assertTrue(collidePaste.find.isEmpty(), "find must not shadow the paste variants")
        assertEquals(
            listOf(stroke(KeyEvent.VK_V, ctrl or InputEvent.SHIFT_DOWN_MASK)),
            collidePaste.pasteValues,
        )
    }

    @Test
    fun `find next and previous fall back to F3 and Shift+F3`() {
        val windows = XlsKeyBindings.forMenuMask(ctrl)
        assertEquals(listOf(stroke(KeyEvent.VK_F3)), windows.findNext)
        assertEquals(listOf(stroke(KeyEvent.VK_F3, InputEvent.SHIFT_DOWN_MASK)), windows.findPrevious)

        val mac = XlsKeyBindings.forMenuMask(meta)
        assertEquals(listOf(stroke(KeyEvent.VK_F3)), mac.findNext)
        assertEquals(listOf(stroke(KeyEvent.VK_F3, InputEvent.SHIFT_DOWN_MASK)), mac.findPrevious)
    }

    @Test
    fun `a rebound find next and previous shortcut is honoured`() {
        val bindings = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            when (actionId) {
                IdeActions.ACTION_FIND_NEXT -> listOf(shortcut(KeyEvent.VK_N, ctrl))
                IdeActions.ACTION_FIND_PREVIOUS -> listOf(shortcut(KeyEvent.VK_P, ctrl))
                else -> emptyList()
            }
        }

        assertEquals(listOf(stroke(KeyEvent.VK_N, ctrl)), bindings.findNext)
        assertEquals(listOf(stroke(KeyEvent.VK_P, ctrl)), bindings.findPrevious)
    }

    @Test
    fun `alt based and two stroke find next shortcuts fall back to F3`() {
        val bindings = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId != IdeActions.ACTION_FIND_NEXT) {
                emptyList()
            } else {
                listOf(
                    shortcut(KeyEvent.VK_F3, InputEvent.ALT_DOWN_MASK),
                    KeyboardShortcut(stroke(KeyEvent.VK_G, ctrl), stroke(KeyEvent.VK_N, ctrl)),
                )
            }
        }

        assertEquals(listOf(stroke(KeyEvent.VK_F3)), bindings.findNext)
    }

    @Test
    fun `find next and previous drop a stroke another command already uses`() {
        // the user bound FindNext to the copy stroke
        val collideCopy = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId == IdeActions.ACTION_FIND_NEXT) listOf(shortcut(KeyEvent.VK_C, ctrl)) else emptyList()
        }
        assertTrue(collideCopy.findNext.isEmpty(), "find next must not shadow the grid copy")

        // FindPrevious bound to the find stroke
        val collideFind = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId == IdeActions.ACTION_FIND_PREVIOUS) listOf(shortcut(KeyEvent.VK_F, ctrl)) else emptyList()
        }
        assertEquals(listOf(stroke(KeyEvent.VK_F, ctrl)), collideFind.find)
        assertTrue(collideFind.findPrevious.isEmpty(), "find previous must not shadow find")

        // FindPrevious bound to the same stroke as FindNext
        val collideNext = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId == IdeActions.ACTION_FIND_NEXT || actionId == IdeActions.ACTION_FIND_PREVIOUS) {
                listOf(shortcut(KeyEvent.VK_G, ctrl))
            } else {
                emptyList()
            }
        }
        assertEquals(listOf(stroke(KeyEvent.VK_G, ctrl)), collideNext.findNext)
        assertTrue(collideNext.findPrevious.isEmpty(), "find previous must not reuse the find next stroke")
    }

    @Test
    fun `goto cell falls back to the platform G shortcut`() {
        assertEquals("GotoLine", XlsKeyBindings.ACTION_GOTO_LINE)
        assertEquals(listOf(stroke(KeyEvent.VK_G, ctrl)), XlsKeyBindings.forMenuMask(ctrl).gotoCell)
        assertEquals(listOf(stroke(KeyEvent.VK_G, meta)), XlsKeyBindings.forMenuMask(meta).gotoCell)
    }

    @Test
    fun `a rebound goto shortcut is honoured`() {
        val bindings = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId == XlsKeyBindings.ACTION_GOTO_LINE) {
                listOf(shortcut(KeyEvent.VK_L, meta))
            } else {
                emptyList()
            }
        }

        assertEquals(listOf(stroke(KeyEvent.VK_L, meta)), bindings.gotoCell)
    }

    @Test
    fun `alt based and two stroke goto shortcuts fall back to G`() {
        val bindings = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId != XlsKeyBindings.ACTION_GOTO_LINE) {
                emptyList()
            } else {
                listOf(
                    shortcut(KeyEvent.VK_G, InputEvent.ALT_DOWN_MASK),
                    KeyboardShortcut(stroke(KeyEvent.VK_G, ctrl), stroke(KeyEvent.VK_L, ctrl)),
                )
            }
        }

        assertEquals(listOf(stroke(KeyEvent.VK_G, ctrl)), bindings.gotoCell)
    }

    @Test
    fun `goto cell drops a stroke another command already uses`() {
        // the user bound GotoLine to the copy stroke
        val collideCopy = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId == XlsKeyBindings.ACTION_GOTO_LINE) {
                listOf(shortcut(KeyEvent.VK_C, ctrl))
            } else {
                emptyList()
            }
        }
        assertTrue(collideCopy.gotoCell.isEmpty(), "goto must not shadow the grid copy")

        // GotoLine bound to the find stroke
        val collideFind = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            if (actionId == XlsKeyBindings.ACTION_GOTO_LINE) {
                listOf(shortcut(KeyEvent.VK_F, ctrl))
            } else {
                emptyList()
            }
        }
        assertEquals(listOf(stroke(KeyEvent.VK_F, ctrl)), collideFind.find)
        assertTrue(collideFind.gotoCell.isEmpty(), "goto must not shadow find")
    }

    @Test
    fun `sheet navigation strokes are dropped from every derived binding`() {
        // The editor panel binds Ctrl+PgDn / Ctrl+PgUp to the next/previous sheet itself, so a
        // keymap that moves Find, FindNext, FindPrevious or GotoLine onto those strokes must
        // lose the derived bindings instead of shadowing the panel shortcuts.
        val bindings = XlsKeyBindings.forMenuMask(ctrl) { actionId ->
            when (actionId) {
                IdeActions.ACTION_FIND -> listOf(shortcut(KeyEvent.VK_PAGE_DOWN, ctrl))
                IdeActions.ACTION_FIND_NEXT -> listOf(shortcut(KeyEvent.VK_PAGE_DOWN, ctrl))
                IdeActions.ACTION_FIND_PREVIOUS -> listOf(shortcut(KeyEvent.VK_PAGE_UP, ctrl))
                XlsKeyBindings.ACTION_GOTO_LINE -> listOf(shortcut(KeyEvent.VK_PAGE_DOWN, ctrl))
                else -> emptyList()
            }
        }

        assertTrue(bindings.find.isEmpty(), "find must not shadow the sheet navigation shortcut")
        assertTrue(bindings.findNext.isEmpty(), "find next must not shadow the sheet navigation shortcut")
        assertTrue(bindings.findPrevious.isEmpty(), "find previous must not shadow the sheet navigation shortcut")
        assertTrue(bindings.gotoCell.isEmpty(), "goto must not shadow the sheet navigation shortcut")
        // The primary editing commands are NOT filtered against the sheet strokes: the panel
        // keeps undo, redo, copy and paste as they are.
        assertEquals(listOf(stroke(KeyEvent.VK_Z, ctrl)), bindings.undo)
    }

    @Test
    fun `sheet navigation stroke constants match the panel shortcuts`() {
        // The shared constants are exactly the strokes the editor panel binds itself in
        // installSheetShortcuts, and the default binding set never puts a derived command
        // (find, find next/previous, goto cell) on them.
        val nextSheet = stroke(KeyEvent.VK_PAGE_DOWN, ctrl)
        val previousSheet = stroke(KeyEvent.VK_PAGE_UP, ctrl)

        assertEquals(nextSheet, XlsKeyBindings.nextSheetStroke)
        assertEquals(previousSheet, XlsKeyBindings.previousSheetStroke)
        assertEquals(listOf(nextSheet, previousSheet), XlsKeyBindings.sheetStrokes)

        val bindings = XlsKeyBindings.forMenuMask(ctrl)
        val derived = listOf(
            "find" to bindings.find,
            "find next" to bindings.findNext,
            "find previous" to bindings.findPrevious,
            "goto cell" to bindings.gotoCell,
        )
        for ((name, strokes) in derived) {
            for (sheetStroke in XlsKeyBindings.sheetStrokes) {
                assertFalse(
                    sheetStroke in strokes,
                    "$name must not use the sheet navigation stroke $sheetStroke",
                )
            }
        }
    }
}
