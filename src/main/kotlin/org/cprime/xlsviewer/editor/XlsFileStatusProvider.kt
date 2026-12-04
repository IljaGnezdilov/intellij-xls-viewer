package org.cprime.xlsviewer.editor

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.impl.FileStatusProvider
import com.intellij.openapi.vfs.VirtualFile
import org.cprime.xlsviewer.parse.isWorkbookExtension

/**
 * Marks the tab of a workbook with unsaved edits as modified, the same way the platform marks an
 * edited text file.
 *
 * The blue title of a modified tab is taken from [com.intellij.openapi.vcs.FileStatusManager], not
 * from [com.intellij.openapi.fileEditor.FileEditor.isModified]:
 * `EditorTabColorProviderImpl` asks for the file status, and `FileStatusManagerImpl` only knows
 * about modified documents and VCS state. A workbook lives in an in-memory journal and has no
 * document, so without this provider the tab of an edited workbook stays unmarked. The platform's
 * own settings editor does exactly the same (`SettingsFileEditorProvider`).
 *
 * Registered as `com.intellij.vcs.fileStatusProvider` in `plugin.xml`; the editor refreshes the
 * status through [com.intellij.openapi.vcs.FileStatusManager.fileStatusChanged] whenever its dirty
 * state changes.
 */
class XlsFileStatusProvider(private val project: Project) : FileStatusProvider {

    override fun getFileStatus(virtualFile: VirtualFile): FileStatus? {
        if (project.isDisposed) return null
        if (virtualFile.isDirectory || !isWorkbookExtension(virtualFile.extension)) return null
        // Not `FileEditorManager.getInstance`: a status query must not create the editor manager,
        // and without it no editor is open anyway.
        val manager = project.getServiceIfCreated(FileEditorManager::class.java) ?: return null
        val modified = manager.getAllEditors(virtualFile).any { it is XlsFileEditor && it.isModified() }
        // `null` means "no opinion", so a clean workbook keeps its VCS status. Returning
        // `NOT_CHANGED` here would hide "modified in VCS" for every .xls/.xlsx file.
        return if (modified) FileStatus.MODIFIED else null
    }
}
