package org.cprime.xlsviewer.editor.save

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.openapi.vfs.VirtualFile
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.editor.XlsEditorPanel
import org.cprime.xlsviewer.editor.state.EditorPanelState
import org.cprime.xlsviewer.editor.ui.EditorChrome
import org.cprime.xlsviewer.edit.EditException
import org.cprime.xlsviewer.edit.FileContentWatcher
import org.cprime.xlsviewer.edit.WorkbookFileWriter
import org.cprime.xlsviewer.edit.WorkbookWriteNotifier
import org.cprime.xlsviewer.edit.WorkbookWriter
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.WorkbookParser

/**
 * Saving and external-write behaviour of [XlsEditorPanel]: the background and blocking save,
 * the write guard, the write notification and the external change watcher.
 */
internal class SaveController(
    private val host: XlsEditorPanel,
    private val state: EditorPanelState,
    private val chrome: EditorChrome,
    private val project: Project,
    private val file: VirtualFile,
) {
    private val settings = XlsViewerSettings.getInstance()
    private val LOG = Logger.getInstance(XlsEditorPanel::class.java)
    private val writeListener = WorkbookWriteNotifier.Listener { written, origin ->
        onWorkbookWrittenElsewhere(written, origin)
    }
    private val fileWatcher = FileContentWatcher(listOf(file)) { onFileChangedOnDisk() }

    fun install() {
        WorkbookWriteNotifier.addListener(writeListener)
    }

    fun dispose() {
        WorkbookWriteNotifier.removeListener(writeListener)
        fileWatcher.dispose()
    }

    /**
     * Another view of the file (the diff viewer, a second editor, the cache repair) replaced it.
     * Without unsaved changes the editor reloads at once; with unsaved changes the conflict is
     * shown in the status bar and the save dialog asks before the journal is written over it.
     */
    private fun onWorkbookWrittenElsewhere(written: VirtualFile, origin: Any?) {
        if (state.disposed || written != file || origin === host) return
        if (state.busy || state.saving) {
            state.externalWritePending = true
            return
        }
        if (state.isModified) {
            LOG.info("XLS editor: ${file.path} changed on disk, unsaved changes are kept")
            state.externalChangeOnDisk = true
            host.updateStatus()
        } else {
            LOG.info("XLS editor: reloading ${file.path} after an external write")
            reloadFromDisk()
        }
    }

    /**
     * The file was replaced outside this IDE: a revert in the Local Changes tool window, a
     * `git checkout` or another tool. The VFS event arrives after the refresh, so the editor
     * re-reads the new bytes; with unsaved changes the journal is kept and the conflict is shown
     * in the status bar (the next save asks before overwriting).
     */
    private fun onFileChangedOnDisk() {
        if (state.disposed) return
        if (state.busy || state.saving) {
            state.externalWritePending = true
            return
        }
        if (file.modificationStamp == state.loadedStamp) return
        if (state.isModified) {
            LOG.info("XLS editor: ${file.path} changed outside the IDE, unsaved changes are kept")
            state.externalChangeOnDisk = true
            host.updateStatus()
        } else {
            LOG.info("XLS editor: reloading ${file.path} after an external change")
            reloadFromDisk()
        }
    }

    /** Applies a write that arrived while a save or a structural render was running. */
    fun applyPendingExternalWrite() {
        if (!state.externalWritePending || state.disposed) return
        if (state.busy || state.saving) return
        state.externalWritePending = false
        if (state.isModified) {
            state.externalChangeOnDisk = true
            host.updateStatus()
        } else {
            reloadFromDisk()
        }
    }

    fun requestSave() {
        if (!state.editableNow()) return
        if (!chrome.grid.commitEdit()) return
        val session = state.editSession ?: return
        if (!session.isModified) return
        if (!confirmRewrite()) return
        if (!ensureWritable()) return
        if (!checkExternalChangeBeforeSave()) return

        val source = session.baselineBytes
        val edits = session.journalSnapshot()
        state.saving = true
        host.updateEditActions()
        object : Task.Backgroundable(project, XlsViewerBundle.message("edit.save.title"), false) {
            private var rendered: RenderedWorkbook? = null
            private var failure: Throwable? = null

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                try {
                    val bytes = WorkbookWriter.render(source, edits, state.locale)
                    val document = runCatching { WorkbookParser.open(bytes, state.locale) }.getOrNull()
                    rendered = RenderedWorkbook(bytes, document)
                } catch (canceled: ProcessCanceledException) {
                    throw canceled
                } catch (throwable: Throwable) {
                    failure = throwable
                }
            }

            override fun onSuccess() {
                state.saving = false
                if (state.disposed) return
                try {
                    val result = rendered
                    if (result == null) {
                        host.showEditError(failure)
                        host.updateEditActions()
                        return
                    }
                    if (!checkExternalChangeBeforeSave() || !writeBytes(result.bytes)) {
                        host.updateEditActions()
                        return
                    }
                    session.commitSave(result.bytes, result.document)
                    state.loadedStamp = file.modificationStamp
                    state.externalChangeOnDisk = false
                    state.externalWritePending = false
                    if (result.document != null) host.refreshSheet(session)
                    host.syncModifiedState()
                    host.updateEditActions()
                    host.updateStatus()
                } finally {
                    applyPendingExternalWrite()
                }
            }

            override fun onThrowable(error: Throwable) {
                state.saving = false
                if (!state.disposed) host.showEditError(error)
                host.updateEditActions()
                applyPendingExternalWrite()
            }
        }.queue()
    }

    /** Synchronous save used when the tab or project is being closed. */
    fun saveBlocking(): Boolean {
        if (state.readOnly || state.busy || state.saving) return false
        if (!chrome.grid.commitEdit()) return false
        val session = state.editSession ?: return true
        if (!session.isModified) return true
        if (!confirmRewrite()) return false
        if (!ensureWritable()) return false
        if (!checkExternalChangeBeforeSave()) return false

        val source = session.baselineBytes
        val edits = session.journalSnapshot()
        val result = try {
            ProgressManager.getInstance().runProcessWithProgressSynchronously(
                ThrowableComputable<RenderedWorkbook, RuntimeException> {
                    val bytes = WorkbookWriter.render(source, edits, state.locale)
                    RenderedWorkbook(bytes, runCatching { WorkbookParser.open(bytes, state.locale) }.getOrNull())
                },
                XlsViewerBundle.message("edit.save.title"),
                false,
                project,
            )
        } catch (throwable: Throwable) {
            host.showEditError(throwable)
            return false
        }

        if (!checkExternalChangeBeforeSave() || !writeBytes(result.bytes)) return false
        session.commitSave(result.bytes, result.document)
        state.loadedStamp = file.modificationStamp
        state.externalChangeOnDisk = false
        state.externalWritePending = false
        if (result.document != null) host.refreshSheet(session)
        host.syncModifiedState()
        host.updateEditActions()
        host.updateStatus()
        applyPendingExternalWrite()
        return true
    }

    private fun confirmRewrite(): Boolean {
        if (settings.state.warnedAboutRewrite) return true
        val choice = Messages.showOkCancelDialog(
            project,
            XlsViewerBundle.message("edit.rewrite.text"),
            XlsViewerBundle.message("edit.rewrite.title"),
            XlsViewerBundle.message("edit.save"),
            XlsViewerBundle.message("edit.cancel"),
            Messages.getWarningIcon(),
        )
        if (choice != Messages.OK) return false
        settings.state.warnedAboutRewrite = true
        return true
    }

    private fun ensureWritable(): Boolean {
        if (!file.isValid) {
            host.showEditError(EditException(XlsViewerBundle.message("edit.fileMissing")))
            return false
        }
        return ReadonlyStatusHandler.ensureFilesWritable(project, file)
    }

    private fun checkExternalChangeBeforeSave(): Boolean {
        if (file.modificationStamp == state.loadedStamp) return true
        val choice = Messages.showDialog(
            project,
            XlsViewerBundle.message("edit.external.text"),
            XlsViewerBundle.message("edit.external.title"),
            arrayOf(
                XlsViewerBundle.message("edit.overwrite"),
                XlsViewerBundle.message("edit.reload"),
                XlsViewerBundle.message("edit.cancel"),
            ),
            0,
            Messages.getWarningIcon(),
        )
        return when (choice) {
            0 -> true
            1 -> {
                host.load()
                false
            }

            else -> false
        }
    }

    private fun writeBytes(bytes: ByteArray): Boolean {
        val result = WorkbookFileWriter.write(file, bytes, host)
        return when (result) {
            WorkbookFileWriter.Result.Ok -> true
            WorkbookFileWriter.Result.Locked -> {
                showLockedMessage()
                false
            }

            is WorkbookFileWriter.Result.Failed -> {
                // The writer rolls the VFS content back on failure, so the cached copy still
                // matches the disk; a genuine failure is shown with its own message.
                LOG.warn("XLS editor save failed for ${file.path}", result.error)
                host.showEditError(result.error)
                false
            }
        }
    }

    private fun showLockedMessage() {
        Messages.showErrorDialog(
            project,
            XlsViewerBundle.message("edit.save.locked.text"),
            XlsViewerBundle.message("edit.save.locked.title"),
        )
    }

    /**
     * Reloads the workbook after it was rewritten outside this editor (for example by a revert
     * in the diff viewer). The caller guarantees that there are no unsaved changes.
     */
    fun reloadFromDisk() {
        if (state.disposed || state.busy || state.saving) return
        state.externalChangeOnDisk = false
        state.externalWritePending = false
        chrome.grid.cancelEdit()
        host.load()
    }

    fun reloadRequested() {
        if (state.busy || state.saving) return
        if (chrome.grid.isEditing && !chrome.grid.commitEdit()) return
        if (state.editSession?.isModified == true) {
            val choice = Messages.showYesNoDialog(
                project,
                XlsViewerBundle.message("edit.reload.discard"),
                XlsViewerBundle.message("edit.reload.title"),
                XlsViewerBundle.message("edit.discard"),
                XlsViewerBundle.message("edit.cancel"),
                Messages.getWarningIcon(),
            )
            if (choice != Messages.YES) return
        }
        host.load()
    }

    private data class RenderedWorkbook(val bytes: ByteArray, val document: XlsDocument?)
}
