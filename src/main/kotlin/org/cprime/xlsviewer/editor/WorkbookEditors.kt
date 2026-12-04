package org.cprime.xlsviewer.editor

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.vfs.VirtualFile

/**
 * Finds the workbook editors of one file.
 *
 * Every open project is searched: the same workbook can be open in two windows, and a diff
 * request does not always carry a project (`DiffContext.project` is nullable). Looking only in
 * the diff's project used to make the diff miss a modified editor, so a revert was applied while
 * the editor had unsaved changes, and the editor was never reloaded afterwards.
 */
internal object WorkbookEditors {

    fun all(file: VirtualFile): List<XlsFileEditor> {
        val result = ArrayList<XlsFileEditor>()
        for (project in ProjectManager.getInstance().openProjects) {
            if (project.isDisposed) continue
            for (editor in FileEditorManager.getInstance(project).getAllEditors(file)) {
                if (editor is XlsFileEditor) result += editor
            }
        }
        return result
    }

    /** Editors that would lose something if the file were rewritten right now. */
    fun withUnsavedChanges(file: VirtualFile): List<XlsFileEditor> =
        all(file).filter { it.isModified() || it.hasPendingEdit }

    /** Every workbook editor of every open project; Save All saves all of them. */
    fun allOpen(): List<XlsFileEditor> {
        val result = ArrayList<XlsFileEditor>()
        for (project in ProjectManager.getInstance().openProjects) {
            if (project.isDisposed) continue
            for (editor in FileEditorManager.getInstance(project).allEditors) {
                if (editor is XlsFileEditor) result += editor
            }
        }
        return result
    }
}
