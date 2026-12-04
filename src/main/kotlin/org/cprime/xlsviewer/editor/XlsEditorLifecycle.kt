package org.cprime.xlsviewer.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.VetoableProjectManagerListener
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFilePreCloseCheck
import org.cprime.xlsviewer.CloseAction
import org.cprime.xlsviewer.XlsViewerSettings
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Handles unsaved workbook changes when a tab is closed. The platform does not save binary editors
 * itself, so the configured [org.cprime.xlsviewer.CloseAction] is applied here.
 */
class XlsFilePreCloseCheck : VirtualFilePreCloseCheck {

    override fun canCloseFile(file: VirtualFile): Boolean =
        XlsClosePolicy.apply(WorkbookEditors.withUnsavedChanges(file))
}

/** Registers the application-wide hooks: the Save All wrapper, the project-close veto, close prompt. */
class XlsEditorStartup : ProjectActivity {

    override suspend fun execute(project: Project) {
        XlsProjectCloseVeto.install()
        XlsSaveAllAction.install()
        project.messageBus.connect(project)
            .subscribe(FileEditorManagerListener.Before.FILE_EDITOR_MANAGER, XlsClosePrompt())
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
        // Discarding needs no veto: the close prompt does it per file, after every listener agreed.
        if (XlsViewerSettings.getInstance().state.closeAction != CloseAction.SAVE) return true
        val editors = FileEditorManager.getInstance(project).allEditors
            .filterIsInstance<XlsFileEditor>()
            .filter { it.isModified() || it.hasPendingEdit }
        return XlsClosePolicy.apply(editors)
    }
}
