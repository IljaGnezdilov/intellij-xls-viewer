package org.cprime.xlsviewer.editor

import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.ProjectManager

/**
 * Save All (Ctrl+S) saves text documents through the platform. Workbook editors keep their
 * changes in a journal, so they have to be flushed from the same notification.
 */
class XlsSaveListener : FileDocumentManagerListener {

    override fun beforeAllDocumentsSaving() {
        for (project in ProjectManager.getInstance().openProjects) {
            if (project.isDisposed) continue
            for (editor in FileEditorManager.getInstance(project).allEditors) {
                if (editor !is XlsFileEditor) continue
                editor.commitPendingEdit()
                editor.requestSave()
            }
        }
    }
}
