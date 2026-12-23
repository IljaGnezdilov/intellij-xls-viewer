package org.cprime.xlsviewer.ui

import com.intellij.ide.IdeEventQueue
import java.awt.AWTEvent
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent

/**
 * Preempts the IDE keymap dispatcher for the grid's undo/redo keystrokes.
 *
 * The platform's keymap dispatcher runs `$Undo`/`$Redo` before the key reaches the input map
 * of a focused [XlsGridComponent] whenever `UndoManager` holds any global undo group - for
 * example `FileUndoProvider` records a file deleted by an IDE command as a
 * `GlobalUndoableAction` in the project's global stack, `isUndoAvailable(FileEditor)` for our
 * document-less `XlsFileEditor` falls back onto that stack and the user gets the platform's
 * undo-confirmation dialog instead of the grid's undo. [IdeEventQueue] calls custom dispatchers
 * before the keymap dispatcher, so consuming the event here keeps Ctrl+Z / `⌘Z` on the workbook
 * inside the editor window.
 *
 * The live IDE delivers a key event with the frame as its component even when the grid owns the
 * focus: routing to the focused component happens only after the custom dispatchers ran, so
 * [dispatch] resolves the grid from the focus owner chain as a second chance.
 * [dispatchWithFocusOwner] is the internal seam that takes the focus owner as a parameter, so
 * tests can pin that resolution without a real AWT focus.
 *
 * Registered through the `com.intellij.ideEventQueueDispatcher` extension point because
 * `IdeEventQueue.addDispatcher`/`removeDispatcher` are deprecated since 2026.2 (the Verifier
 * fails on `DEPRECATED_API_USAGES`), while the EP exists from 2025.1 through 2026.3. The
 * `NonLockedEventDispatcher` / `nonLockedIdeEventQueueDispatcher` alternative does not exist in
 * 2025.1.
 *
 * Stateless: one application-level instance, no `Disposable`; the grid owns the current strokes
 * and callbacks ([XlsGridComponent.installKeyBindings], [XlsGridComponent.consumeUndoRedoKey]).
 * `dispatch` runs on the EDT inside a write-intent read action in every supported IDE
 * generation: 2025.1 wraps each dispatcher call at the call site, and 2026.3 dropped that
 * preventive wrapper (IJPL-177735) while still running legacy `ideEventQueueDispatcher`
 * entries under their own write-intent lock (only `NonLockedEventDispatcher` skips it).
 * The undo path needs no lock of its own: it only touches the in-memory sheet model and
 * Swing components.
 */
class XlsUndoKeyDispatcher : IdeEventQueue.EventDispatcher {

    override fun dispatch(e: AWTEvent): Boolean {
        if (e !is KeyEvent || e.id != KeyEvent.KEY_PRESSED) return false
        val focusOwner: Component? = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
        return dispatchWithFocusOwner(e, focusOwner)
    }

    internal fun dispatchWithFocusOwner(e: AWTEvent, focusOwner: Component?): Boolean {
        if (e !is KeyEvent || e.id != KeyEvent.KEY_PRESSED) return false
        val grid = resolveUndoGrid(e.component, focusOwner)
        return if (grid == null) false else grid.consumeUndoRedoKey(e)
    }
}

/**
 * Resolves the grid an undo/redo key event belongs to: the event's component chain first (a
 * key event from a descendant of the grid), the focus owner chain second (the live IDE event
 * carries the frame as its component while the grid holds the focus, and the in-place cell
 * editor is a descendant of the grid). `null` means the key did not come from a grid and must
 * fall through to the platform.
 */
internal fun resolveUndoGrid(component: Component?, focusOwner: Component?): XlsGridComponent? =
    gridInChain(component) ?: gridInChain(focusOwner)

private fun gridInChain(component: Component?): XlsGridComponent? {
    var c = component
    while (c != null) {
        if (c is XlsGridComponent) return c
        c = c.parent
    }
    return null
}
