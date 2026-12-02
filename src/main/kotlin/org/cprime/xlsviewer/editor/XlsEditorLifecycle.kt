package org.cprime.xlsviewer.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.VetoableProjectManagerListener
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFilePreCloseCheck
import org.cprime.xlsviewer.XlsViewerBundle
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Handles unsaved workbook changes when a tab or a project is closed. The platform does not
 * prompt for binary editors itself, so both paths ask the same Save/Discard/Cancel question.
 */
class XlsFilePreCloseCheck : VirtualFilePreCloseCheck {

    override fun canCloseFile(file: VirtualFile): Boolean {
        val editors = editorsFor(file)
        return confirmClose(editors)
    }

    private fun editorsFor(file: VirtualFile): List<XlsFileEditor> {
        val result = ArrayList<XlsFileEditor>()
        for (project in ProjectManager.getInstance().openProjects) {
            if (project.isDisposed) continue
            for (editor in FileEditorManager.getInstance(project).getAllEditors(file)) {
                if (editor is XlsFileEditor && (editor.isModified() || editor.hasPendingEdit)) result += editor
            }
        }
        return result
    }
}

/** Registers a project-close veto once per application. */
class XlsEditorStartup : ProjectActivity {

    override suspend fun execute(project: Project) {
        XlsProjectCloseVeto.install()
    }
}

private object XlsProjectCloseVeto : VetoableProjectManagerListener {

    private val installed = AtomicBoolean(false)

    fun install() {
        if (!installed.compareAndSet(false, true)) return
        val application = ApplicationManager.getApplication() ?: return
        application.invokeAndWait {
            ProjectManager.getInstance().addProjectManagerListener(this)
        }
    }

    override fun canClose(project: Project): Boolean {
        if (project.isDisposed) return true
        val editors = FileEditorManager.getInstance(project).allEditors
            .filterIsInstance<XlsFileEditor>()
            .filter { it.isModified() || it.hasPendingEdit }
        return confirmClose(editors)
    }
}

private fun confirmClose(editors: List<XlsFileEditor>): Boolean {
    if (editors.isEmpty()) return true
    val project = editors.first().project
    val choice = Messages.showDialog(
        project,
        XlsViewerBundle.message("edit.close.message"),
        XlsViewerBundle.message("edit.close.title"),
        arrayOf(
            XlsViewerBundle.message("edit.save"),
            XlsViewerBundle.message("edit.discard"),
            XlsViewerBundle.message("edit.cancel"),
        ),
        0,
        Messages.getQuestionIcon(),
    )
    return when (choice) {
        0 -> editors.all { it.saveBlocking() }
        1 -> {
            editors.forEach { it.discardChanges() }
            true
        }

        else -> false
    }
}
