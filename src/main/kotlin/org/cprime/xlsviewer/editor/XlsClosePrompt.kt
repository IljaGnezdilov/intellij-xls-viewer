package org.cprime.xlsviewer.editor

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.vfs.VirtualFile

/**
 * Applies the "unsaved changes on close" setting to the closes that bypass
 * [com.intellij.openapi.vfs.VirtualFilePreCloseCheck].
 *
 * A middle click on a tab, `Alt+click` "close others", dragging the tab out and `closeAllFiles`
 * close through `FileEditorManagerImpl.closeFile(..., runChecks = false)`, so the pre-close check
 * never runs there. `EditorWindow.closeFile` still publishes `beforeFileClosed` before it removes
 * the tab, which is the only hook these paths offer. The tab cannot be kept open afterwards, so a
 * failed save only reports the error.
 *
 * After the tab's close button the editors are already saved or discarded by the pre-close check,
 * so this listener finds nothing to do and never asks twice.
 */
class XlsClosePrompt : FileEditorManagerListener.Before {

    override fun beforeFileClosed(source: FileEditorManager, file: VirtualFile) {
        if (source.project.isDisposed) return
        // Only the editors of the window being closed: the same workbook can be open in another
        // project, and closing this tab must not touch that copy.
        XlsClosePolicy.apply(WorkbookEditors.withUnsavedChanges(file).filter { it.project === source.project })
    }
}
