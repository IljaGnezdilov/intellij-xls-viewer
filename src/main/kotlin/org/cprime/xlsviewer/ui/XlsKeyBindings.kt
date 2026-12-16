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
 * Undo, redo, copy, paste and find follow the active IDE keymap, so Command-based shortcuts work on
 * macOS and a keymap override is honoured. "Paste values only" and "paste formatting only" are
 * derived from the paste shortcut by adding Shift or Alt: `Ctrl+Shift+V` / `Ctrl+Alt+V` on
 * Windows and Linux, `⌘⇧V` / `⌘⌥V` on macOS, and the same letters if the user rebound paste.
 * Find falls back to `Ctrl+F` (`⌘F` on macOS) and is dropped when another grid command already
 * uses its stroke. Find next and find previous follow the keymap's `FindNext` / `FindPrevious`
 * actions and fall back to `F3` / `Shift+F3` (the default on Windows, Linux and macOS, so the
 * fallback ignores the platform menu modifier) and are dropped when another grid command or find
 * already uses the stroke; find previous additionally never reuses the stroke of find next.
 * Go to cell follows the keymap's `GotoLine` action (`Ctrl+G` on Windows and Linux, `⌘L` on
 * macOS) and falls back to `Ctrl+G` (`⌘G` on macOS) when the action has no single-stroke binding;
 * it is dropped when any grid command or find command already uses the stroke. Find, find
 * next/previous and go to cell are also dropped when the active keymap puts them on the sheet
 * navigation strokes (`Ctrl+PgDn`/`Ctrl+PgUp`, [sheetStrokes]) the editor panel binds itself.
 * Without a platform (plain unit tests) or without a binding for an action, the fallback is used.
 */
internal class XlsKeyBindings(
    val undo: List<KeyStroke>,
    val redo: List<KeyStroke>,
    val copy: List<KeyStroke>,
    val paste: List<KeyStroke>,
    val pasteValues: List<KeyStroke>,
    val pasteFormat: List<KeyStroke>,
    val find: List<KeyStroke>,
    val findNext: List<KeyStroke>,
    val findPrevious: List<KeyStroke>,
    val gotoCell: List<KeyStroke>,
) {
    companion object {
        const val ACTION_GOTO_LINE = "GotoLine"
        val nextSheetStroke: KeyStroke = KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_DOWN, InputEvent.CTRL_DOWN_MASK)
        val previousSheetStroke: KeyStroke = KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_UP, InputEvent.CTRL_DOWN_MASK)
        val sheetStrokes: List<KeyStroke> = listOf(nextSheetStroke, previousSheetStroke)

        fun fromPlatform(): XlsKeyBindings = forMenuMask(menuShortcutMask()) { actionId ->
            if (ApplicationManager.getApplication() == null) {
                emptyList()
            } else {
                KeymapManager.getInstance().activeKeymap.getShortcuts(actionId).toList()
            }
        }

        /**
         * [menuMask] is the primary modifier of the platform. [reserved] are strokes the panel
         * binds itself (the sheet navigation strokes by default) and are kept free of every
         * derived binding. [ideShortcuts] supplies the shortcuts of an IDE action (empty when the
         * platform is not available); it is a parameter so both a Windows and a mac-style layout
         * can be tested anywhere.
         */
        fun forMenuMask(
            menuMask: Int,
            reserved: Collection<KeyStroke> = sheetStrokes,
            ideShortcuts: (String) -> List<Shortcut> = { emptyList() },
        ): XlsKeyBindings {
            val keymapUndo = singleStrokes(ideShortcuts(IdeActions.ACTION_UNDO))
            val keymapRedo = singleStrokes(ideShortcuts(IdeActions.ACTION_REDO))
            val keymapCopy = singleStrokes(ideShortcuts(IdeActions.ACTION_COPY))
            val keymapPaste = singleStrokes(ideShortcuts(IdeActions.ACTION_PASTE))
            val keymapFind = singleStrokes(ideShortcuts(IdeActions.ACTION_FIND))
            val keymapFindNext = singleStrokes(ideShortcuts(IdeActions.ACTION_FIND_NEXT))
            val keymapFindPrevious = singleStrokes(ideShortcuts(IdeActions.ACTION_FIND_PREVIOUS))
            val keymapGoto = singleStrokes(ideShortcuts(ACTION_GOTO_LINE))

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
            val findBase = keymapFind.ifEmpty { listOf(KeyStroke.getKeyStroke(KeyEvent.VK_F, menuMask)) }
            val occupied = (undo + redo + copy + paste).toSet() + reserved
            val pasteValues = derive(paste, InputEvent.SHIFT_DOWN_MASK, occupied)
            val pasteFormat = derive(paste, InputEvent.ALT_DOWN_MASK, occupied)
            val allOccupied = occupied + pasteValues + pasteFormat
            val find = findBase.filter { it !in allOccupied }.distinct()
            val occupiedFind = allOccupied + find
            val findNextBase = keymapFindNext.ifEmpty { listOf(KeyStroke.getKeyStroke(KeyEvent.VK_F3, 0)) }
            val findNext = findNextBase.filter { it !in occupiedFind }.distinct()
            val findPreviousBase = keymapFindPrevious.ifEmpty {
                listOf(KeyStroke.getKeyStroke(KeyEvent.VK_F3, InputEvent.SHIFT_DOWN_MASK))
            }
            val findPrevious = findPreviousBase.filter { it !in occupiedFind && it !in findNext }.distinct()
            val gotoBase = keymapGoto.ifEmpty { listOf(KeyStroke.getKeyStroke(KeyEvent.VK_G, menuMask)) }
            val occupiedGoto = occupiedFind + findNext + findPrevious
            val gotoCell = gotoBase.filter { it !in occupiedGoto }.distinct()

            return XlsKeyBindings(
                undo, redo, copy, paste, pasteValues, pasteFormat, find, findNext, findPrevious, gotoCell,
            )
        }

        /** Paste with one more modifier, skipping combinations another grid command already uses. */
        private fun derive(paste: List<KeyStroke>, modifier: Int, occupied: Set<KeyStroke>): List<KeyStroke> =
            paste.mapNotNull { stroke ->
                if (stroke.keyCode == KeyEvent.VK_UNDEFINED) return@mapNotNull null
                val derived = KeyStroke.getKeyStroke(
                    stroke.keyCode,
                    stroke.modifiers or modifier,
                    stroke.isOnKeyRelease,
                )
                derived.takeUnless { it in occupied }
            }.distinct()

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
