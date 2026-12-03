package org.cprime.xlsviewer.ui

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.Shortcut
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.keymap.KeymapManager
import java.awt.Toolkit
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.KeyStroke

/**
 * Keystrokes of the editing commands of the grid.
 *
 * Undo, redo, copy and paste follow the active IDE keymap, so Command-based shortcuts work on
 * macOS and a keymap override is honoured. Without a platform (plain unit tests) or without a
 * binding for the action, the platform menu modifier is used: Command on macOS, Control
 * elsewhere.
 */
internal class XlsKeyBindings(
    val undo: List<KeyStroke>,
    val redo: List<KeyStroke>,
    val copy: List<KeyStroke>,
    val paste: List<KeyStroke>,
) {
    companion object {
        fun fromPlatform(): XlsKeyBindings = forMenuMask(menuShortcutMask()) { actionId ->
            if (ApplicationManager.getApplication() == null) {
                emptyList()
            } else {
                KeymapManager.getInstance().activeKeymap.getShortcuts(actionId).toList()
            }
        }

        /**
         * [menuMask] is the primary modifier of the platform. [ideShortcuts] supplies the
         * shortcuts of an IDE action (empty when the platform is not available); it is a
         * parameter so both a Windows and a mac-style layout can be tested anywhere.
         */
        fun forMenuMask(
            menuMask: Int,
            ideShortcuts: (String) -> List<Shortcut> = { emptyList() },
        ): XlsKeyBindings {
            val keymapUndo = singleStrokes(ideShortcuts(IdeActions.ACTION_UNDO))
            val keymapRedo = singleStrokes(ideShortcuts(IdeActions.ACTION_REDO))
            val keymapCopy = singleStrokes(ideShortcuts(IdeActions.ACTION_COPY))
            val keymapPaste = singleStrokes(ideShortcuts(IdeActions.ACTION_PASTE))

            val undo = keymapUndo.ifEmpty { listOf(KeyStroke.getKeyStroke(KeyEvent.VK_Z, menuMask)) }
            val redo = buildList {
                if (keymapRedo.isEmpty()) {
                    add(KeyStroke.getKeyStroke(KeyEvent.VK_Z, menuMask or InputEvent.SHIFT_DOWN_MASK))
                } else {
                    addAll(keymapRedo)
                }
                // Excel and Visual Studio redo on Windows and Linux. On macOS Command+Y is
                // QuickImplementations, so it must never be added there.
                if (menuMask != InputEvent.META_DOWN_MASK) {
                    add(KeyStroke.getKeyStroke(KeyEvent.VK_Y, InputEvent.CTRL_DOWN_MASK))
                }
            }.distinct()
            val copy = keymapCopy.ifEmpty { listOf(KeyStroke.getKeyStroke(KeyEvent.VK_C, menuMask)) }
            val paste = keymapPaste.ifEmpty { listOf(KeyStroke.getKeyStroke(KeyEvent.VK_V, menuMask)) }

            return XlsKeyBindings(undo, redo, copy, paste)
        }

        /**
         * Single-stroke shortcuts of an action list. A Swing input map cannot express a
         * two-stroke sequence, and Alt-based variants are skipped: the Windows keymap undoes
         * with `Alt+Backspace`, while Backspace clears the selection in the grid.
         */
        private fun singleStrokes(shortcuts: List<Shortcut>): List<KeyStroke> = shortcuts
            .filterIsInstance<KeyboardShortcut>()
            .filter { it.secondKeyStroke == null }
            .map { it.firstKeyStroke }
            .filter { (it.modifiers and (InputEvent.ALT_DOWN_MASK or InputEvent.ALT_GRAPH_DOWN_MASK)) == 0 }
            .distinct()
    }
}

/** Command on macOS, Control on Windows and Linux. */
internal fun menuShortcutMask(): Int = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()
