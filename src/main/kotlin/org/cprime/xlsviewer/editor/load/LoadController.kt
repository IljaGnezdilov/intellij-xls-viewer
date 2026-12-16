package org.cprime.xlsviewer.editor.load

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.editor.XlsEditorPanel
import org.cprime.xlsviewer.editor.goto.GotoCellController
import org.cprime.xlsviewer.editor.search.SearchController
import org.cprime.xlsviewer.editor.sheets.SheetController
import org.cprime.xlsviewer.editor.state.EditorPanelState
import org.cprime.xlsviewer.editor.ui.EditorChrome
import org.cprime.xlsviewer.edit.EditSession
import org.cprime.xlsviewer.edit.WorkbookFileWriter
import org.cprime.xlsviewer.edit.WorkbookWriteNotifier
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.LfsPointer
import org.cprime.xlsviewer.parse.NotAnExcelFileException
import org.cprime.xlsviewer.parse.WorkbookDamagedException
import org.cprime.xlsviewer.parse.WorkbookEncryptedException
import org.cprime.xlsviewer.parse.WorkbookParseException
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.parse.XlsLfsPointerException
import java.awt.datatransfer.StringSelection
import java.nio.file.Files

/**
 * Workbook loading and error-reporting behaviour of [XlsEditorPanel]: the background read of
 * the file, the stale-cache repair, the error card text and the LFS fetch command.
 */
internal class LoadController(
    private val host: XlsEditorPanel,
    private val state: EditorPanelState,
    private val chrome: EditorChrome,
    private val project: Project,
    private val file: VirtualFile,
    private val search: SearchController,
    private val goto: GotoCellController,
    private val sheets: SheetController,
) {
    private val LOG = Logger.getInstance(XlsEditorPanel::class.java)
    private var loadGeneration = 0

    /** How many times the panel re-read the file; lets tests observe an external reload. */
    val loadCount: Int get() = loadGeneration

    fun load() {
        val generation = ++loadGeneration
        search.reset()
        // Hide the goto field on a reload or an external write: its prefilled coordinates and the
        // shown sheet may belong to the previous document.
        goto.reset()
        state.editSession = null
        state.document = null
        chrome.grid.workbookId = null
        chrome.grid.spareTail = false
        chrome.grid.editingEnabled = false
        chrome.tabs.editingEnabled = false
        host.syncModifiedState()
        host.updateEditActions()
        chrome.showCard(EditorChrome.CARD_LOADING)
        object : Task.Backgroundable(project, XlsViewerBundle.message("task.reading"), false) {
            private var result: XlsDocument? = null
            private var source: ByteArray? = null
            private var failure: Throwable? = null
            private var staleCopy = false

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                val startedAt = System.nanoTime()
                try {
                    val bytes = readSource()
                    val readAt = System.nanoTime()
                    try {
                        result = parseWorkbook(bytes, indicator)
                    } catch (first: Throwable) {
                        if (!canBeStaleCopy(first)) throw first
                        // A failed save can leave the VFS with the new content and the old
                        // length, and neither a refresh nor "Reload All from Disk" drops that
                        // copy. Check the file on disk: when it parses, only the IDE copy is
                        // stale, and the user can repair it from the error card. The plugin only
                        // ever saves files it may edit, so larger workbooks are not diagnosed.
                        val diskBytes = if (bytes.size.toLong() <= WorkbookFileWriter.MAX_EDITABLE_BYTES) readSourceFromDisk() else null
                        if (diskBytes == null) throw first
                        try {
                            parseWorkbook(diskBytes, indicator)
                        } catch (canceled: ProcessCanceledException) {
                            throw canceled
                        } catch (second: Throwable) {
                            throw first
                        }
                        LOG.info("XLS editor: the cached copy of ${file.path} is stale, the disk copy is fine")
                        staleCopy = true
                        return
                    }
                    source = bytes
                    val parsedAt = System.nanoTime()
                    LOG.info(
                        "XLS editor: ${file.path}, ${bytes.size} B, read ${(readAt - startedAt) / 1_000_000} ms, " +
                            "parsed ${(parsedAt - readAt) / 1_000_000} ms, ${result?.sheets?.size ?: 0} sheet(s)",
                    )
                } catch (throwable: Throwable) {
                    failure = throwable
                    LOG.warn("XLS editor failed to read ${file.path}", throwable)
                }
            }

            override fun onSuccess() {
                if (state.disposed || generation != loadGeneration) return
                if (staleCopy) {
                    showStaleCache()
                    return
                }
                val loaded = result
                val bytes = source
                val error = failure
                if (loaded != null && bytes != null) {
                    onDocumentLoaded(loaded, bytes)
                } else if (error != null) {
                    showError(error)
                }
            }
        }.queue()
    }

    private fun readSource(): ByteArray =
        ApplicationManager.getApplication().runReadAction(Computable { file.contentsToByteArray() })

    /**
     * Reads the file straight from the local file system, bypassing the VFS content cache. The
     * cache can keep the bytes of a failed save cut to the previous length, and a plain refresh
     * keeps that copy: the failed write resets the recorded timestamp to the disk one, so the
     * refresh sees no change. Returns null for non-local files and on I/O errors.
     */
    private fun readSourceFromDisk(): ByteArray? {
        val path = ApplicationManager.getApplication().runReadAction(Computable {
            if (file.isValid && file.isInLocalFileSystem) runCatching { file.toNioPath() }.getOrNull() else null
        }) ?: return null
        return runCatching { Files.readAllBytes(path) }
            .onFailure { LOG.info("XLS editor: cannot read ${file.path} from disk: ${it.message}") }
            .getOrNull()
    }

    private fun parseWorkbook(bytes: ByteArray, indicator: ProgressIndicator): XlsDocument =
        WorkbookParser.open(bytes, state.locale) { name ->
            indicator.text = XlsViewerBundle.message("task.sheet", name)
        }

    /**
     * A parse failure may come from a stale VFS copy: when a content write fails halfway, the
     * VFS can keep the new bytes together with the previous length. Encrypted workbooks and Git
     * LFS pointers are recognised by their content and cannot be fixed by re-reading the file.
     */
    private fun canBeStaleCopy(error: Throwable): Boolean =
        error is WorkbookParseException &&
            error !is WorkbookEncryptedException &&
            error !is XlsLfsPointerException

    /**
     * Repairs the stale VFS copy the way a manual "copy the file over itself" does: writing the
     * disk bytes through [VirtualFile.setBinaryContent] replaces the cached content, and the VFS
     * then takes the length and timestamp from the file on disk. The disk may still be locked, in
     * which case only the cached copy is rewritten; [load] tells whether that was enough.
     */
    fun repairStaleCopy() {
        if (state.busy || state.saving || state.disposed) return
        state.busy = true
        chrome.repairButton.isEnabled = false
        host.updateEditActions()
        object : Task.Backgroundable(project, XlsViewerBundle.message("task.repairing"), false) {
            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                val bytes = readSourceFromDisk() ?: return
                try {
                    // This is a VFS write of our own, not an external change.
                    WorkbookWriteNotifier.beginWrite(file)
                    try {
                        ApplicationManager.getApplication().runWriteAction {
                            file.setBinaryContent(bytes)
                        }
                    } finally {
                        WorkbookWriteNotifier.endWrite(file)
                    }
                    LOG.info("XLS editor: rewrote ${file.path} to repair the cached copy")
                } catch (throwable: Throwable) {
                    // The disk write may fail again (read-only or locked), but the cached content
                    // is replaced before the write, so the repair may still have succeeded.
                    LOG.info("XLS editor: repair write of ${file.path} failed: ${throwable.message}")
                }
            }

            override fun onSuccess() {
                state.busy = false
                if (state.disposed) return
                load()
            }

            override fun onThrowable(error: Throwable) {
                state.busy = false
                if (state.disposed) return
                LOG.warn("XLS editor: cannot repair the cached copy of ${file.path}", error)
                load()
            }
        }.queue()
    }

    private fun onDocumentLoaded(loaded: XlsDocument, bytes: ByteArray) {
        state.externalChangeOnDisk = false
        state.externalWritePending = false
        state.loadedStamp = file.modificationStamp
        val truncated = loaded.warnings.any { it.contains("too large", ignoreCase = true) }
        state.readOnlyBecauseOfSize = bytes.size > WorkbookFileWriter.MAX_EDITABLE_BYTES || truncated
        state.readOnly = !canEdit(file) || state.readOnlyBecauseOfSize
        // The session keeps one empty spare row and column at the end of every sheet, so a new
        // row or column can be typed or pasted in place instead of running a structural edit.
        // Read-only workbooks keep the exact extent of the file.
        state.editSession = EditSession(state.locale, bytes, loaded, spareTail = !state.readOnly)
        state.document = state.editSession?.document ?: loaded
        chrome.grid.workbookId = state.editSession?.id
        chrome.grid.date1904 = loaded.date1904
        chrome.grid.spareTail = !state.readOnly
        chrome.grid.spareTailMaxRows = loaded.maxRows
        chrome.grid.spareTailMaxCols = loaded.maxCols
        chrome.grid.editingEnabled = !state.readOnly
        sheets.refreshSheetList()

        if (loaded.sheets.isEmpty()) {
            showError(WorkbookParseException(XlsViewerBundle.message("error.empty")))
            return
        }

        sheets.applyLoadedView(loaded)
        chrome.showCard(EditorChrome.CARD_GRID)
        host.syncModifiedState()
        host.updateEditActions()
    }

    private fun showError(throwable: Throwable) {
        resetDocumentAfterFailure()
        chrome.copyCommandButton.isVisible = throwable is XlsLfsPointerException
        chrome.repairButton.isVisible = false
        val (title, text) = describeError(throwable)
        LOG.warn("XLS editor error: ${throwable.message}", throwable)
        chrome.errorTitle.text = title
        chrome.errorText.text = text
        chrome.errorText.caretPosition = 0
        chrome.showCard(EditorChrome.CARD_ERROR)
        host.updateEditActions()
    }

    /**
     * The workbook on disk is fine, but the VFS serves a stale copy of it, which a normal refresh
     * cannot drop. Offer the explicit repair instead of silently reading from disk.
     */
    private fun showStaleCache() {
        resetDocumentAfterFailure()
        chrome.copyCommandButton.isVisible = false
        chrome.repairButton.isVisible = true
        chrome.repairButton.isEnabled = true
        chrome.errorTitle.text = XlsViewerBundle.message("error.staleCache.title")
        chrome.errorText.text = XlsViewerBundle.message("error.staleCache.text")
        chrome.errorText.caretPosition = 0
        chrome.showCard(EditorChrome.CARD_ERROR)
        host.updateEditActions()
    }

    private fun resetDocumentAfterFailure() {
        state.editSession = null
        chrome.grid.workbookId = null
        chrome.grid.spareTail = false
        chrome.grid.editingEnabled = false
        chrome.tabs.editingEnabled = false
        state.readOnly = true
        state.readOnlyBecauseOfSize = false
    }

    fun copyLfsCommand() {
        CopyPasteManager.getInstance().setContents(StringSelection(LfsPointer.FETCH_COMMAND))
    }

    private fun describeError(throwable: Throwable): Pair<String, String> = when (throwable) {
        is XlsLfsPointerException -> XlsViewerBundle.message("error.lfs.title") to
            XlsViewerBundle.message(
                "error.lfs.text",
                throwable.oid ?: "?",
                throwable.size?.toString() ?: "?",
            )

        is WorkbookEncryptedException -> XlsViewerBundle.message("error.encrypted.title") to
            XlsViewerBundle.message("error.encrypted.text")

        is WorkbookDamagedException -> XlsViewerBundle.message("error.damaged.title") to
            XlsViewerBundle.message("error.damaged.text")

        is NotAnExcelFileException -> XlsViewerBundle.message("error.notExcel.title") to
            XlsViewerBundle.message("error.notExcel.text")

        else -> XlsViewerBundle.message("error.generic.title") to
            (throwable.message ?: throwable.javaClass.simpleName)
    }

    private fun canEdit(file: VirtualFile): Boolean =
        file.isValid && !file.fileSystem.isReadOnly && file.isWritable
}
