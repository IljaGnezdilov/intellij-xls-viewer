package org.cprime.xlsviewer.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vcs.FileStatusManager
import com.intellij.openapi.vfs.VirtualFile
import java.beans.PropertyChangeListener
import java.beans.PropertyChangeSupport
import javax.swing.JComponent

/**
 * Read-only spreadsheet editor for a single `.xls` or `.xlsx` file.
 */
class XlsFileEditor(
    val project: Project,
    private val file: VirtualFile,
) : UserDataHolderBase(), FileEditor, DumbAware {

    private val panel = XlsEditorPanel(project, file)
    private val listeners = PropertyChangeSupport(this)
    private var modified = false

    init {
        panel.onModifiedStateChanged = { isModified ->
            val previous = modified
            modified = isModified
            listeners.firePropertyChange(FileEditor.getPropModified(), previous, isModified)
            refreshFileStatus()
        }
    }

    override fun getComponent(): JComponent = panel

    override fun getFile(): VirtualFile = file

    override fun getPreferredFocusedComponent(): JComponent = panel.preferredFocus

    override fun getName(): String = "XLS Viewer"

    override fun getState(level: FileEditorStateLevel): FileEditorState = panel.captureState()

    override fun setState(state: FileEditorState) = panel.restoreState(state)

    override fun isModified(): Boolean = modified

    override fun isValid(): Boolean = file.isValid

    val hasPendingEdit: Boolean get() = panel.hasPendingEdit

    /** The editable view of this editor; used by tests that drive cells directly. */
    internal fun panelForTests(): XlsEditorPanel = panel

    /** Commits the active cell editor, so Save All sees the latest value. */
    fun commitPendingEdit() = panel.commitPendingEdit()

    fun requestSave() = panel.requestSave()

    fun saveBlocking(): Boolean = panel.saveBlocking()

    fun discardChanges() = panel.discardChanges()

    /** Reloads the file after it was rewritten outside this editor; only when nothing is pending. */
    fun reload() = panel.reloadFromDisk()

    override fun addPropertyChangeListener(listener: PropertyChangeListener) {
        listeners.addPropertyChangeListener(listener)
    }

    override fun removePropertyChangeListener(listener: PropertyChangeListener) {
        listeners.removePropertyChangeListener(listener)
    }

    override fun dispose() {
        panel.dispose()
        // Re-check the status after the editor is really gone: some close paths dispose the editor
        // before the editor manager drops it from its bookkeeping. Otherwise the cached status of a
        // closed tab would stay "modified" in the project view.
        ApplicationManager.getApplication().invokeLater { refreshFileStatus() }
    }

    /**
     * Tells the platform that the file status may have changed, i.e. that the tab title has to be
     * repainted. The blue "modified" title of a tab comes from the file status, not from
     * [isModified] (see [XlsFileStatusProvider]); without this call the cached status would stay
     * `NOT_CHANGED` until some unrelated VCS refresh. The manager is not created just to post a
     * notification.
     */
    private fun refreshFileStatus() {
        if (project.isDisposed) return
        project.getServiceIfCreated(FileStatusManager::class.java)?.fileStatusChanged(file)
    }
}
