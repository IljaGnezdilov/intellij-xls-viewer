package org.cprime.xlsviewer.edit

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent

/**
 * Reports workbooks whose bytes were replaced by something other than this plugin: a revert in the
 * Local Changes tool window, a `git checkout` in a terminal, another editor, or the VFS refresh
 * that notices such a change.
 *
 * Plugin writes go through [WorkbookFileWriter], which marks the file as being written
 * ([WorkbookWriteNotifier.beginWrite]) and then publishes [WorkbookWriteNotifier]; the VFS event of
 * that very write is filtered out, otherwise every view would re-parse the same bytes right after
 * it reloaded through the notifier.
 *
 * [onChanged] is called on the EDT after the write that changed the file has finished.
 */
class FileContentWatcher(
    private val files: List<VirtualFile>,
    private val onChanged: (VirtualFile) -> Unit,
) : Disposable {

    @Volatile
    private var disposed = false

    private val connection =
        if (files.isEmpty()) null else ApplicationManager.getApplication().messageBus.connect()

    init {
        connection?.subscribe(
            VirtualFileManager.VFS_CHANGES,
            object : BulkFileListener {
                override fun after(events: List<VFileEvent>) {
                    if (disposed) return
                    val changed = LinkedHashSet<VirtualFile>()
                    for (event in events) {
                        if (event !is VFileContentChangeEvent) continue
                        val file = event.file
                        if (files.none { it == file }) continue
                        if (WorkbookWriteNotifier.isWriting(file)) continue
                        changed += file
                    }
                    if (changed.isEmpty()) return
                    ApplicationManager.getApplication().invokeLater {
                        if (disposed) return@invokeLater
                        changed.forEach { onChanged(it) }
                    }
                }
            },
        )
    }

    override fun dispose() {
        disposed = true
        connection?.disconnect()
    }
}
