package org.cprime.xlsviewer.editor

import org.cprime.xlsviewer.CloseAction
import org.cprime.xlsviewer.XlsViewerSettings

/**
 * Applies the "unsaved changes on close" setting: save the workbook or drop the changes.
 *
 * The same policy is used by every close path, because the platform asks plugins about closing in
 * two different ways:
 *
 * - [XlsFilePreCloseCheck] is consulted by `closeFileWithChecks` (the tab's close button and
 *   `Ctrl+F4`) and by the project-close veto, both of which can still cancel the close;
 * - [XlsClosePrompt] catches the paths that never ask: a middle click on the tab, `Alt+click`
 *   "close others", dragging the tab out and `closeAllFiles`. `EditorWindow.closeFile` removes the
 *   tab after `beforeFileClosed` returns, so a failed save cannot keep it there.
 */
internal object XlsClosePolicy {

    /** Returns true when the close may proceed (a failed or cancelled save vetoes it). */
    fun apply(editors: List<XlsFileEditor>): Boolean {
        if (editors.isEmpty()) return true
        return when (XlsViewerSettings.getInstance().state.closeAction) {
            CloseAction.SAVE -> editors.all { it.saveBlocking() }
            CloseAction.DISCARD -> {
                editors.forEach { it.discardChanges() }
                true
            }
        }
    }
}
