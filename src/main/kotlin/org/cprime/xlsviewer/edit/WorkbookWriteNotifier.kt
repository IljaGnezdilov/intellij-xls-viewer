package org.cprime.xlsviewer.edit

import com.intellij.openapi.vfs.VirtualFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Tells the other views of a workbook that its bytes were just replaced.
 *
 * The editor and the diff viewer can be open on the same file at the same time. Without this
 * notification the editor keeps a journal built on stale bytes (and still looks modified) after
 * a revert in the diff, while the diff keeps showing the previous content after a save in the
 * editor.
 *
 * [origin] identifies the component that performed the write (the panel itself). A listener must
 * ignore its own events, otherwise it would reload in a loop.
 */
object WorkbookWriteNotifier {

    fun interface Listener {
        fun workbookWritten(file: VirtualFile, origin: Any?)
    }

    private val listeners = CopyOnWriteArrayList<Listener>()

    /**
     * Files this process is writing right now. The VFS publishes the content change of
     * `setBinaryContent` synchronously, from inside the write action, so the watcher of every view
     * sees that event before the write returns; without the mark it would mistake the write for an
     * external change and parse the same bytes again (a diff would re-read both sides).
     */
    private val writing = ConcurrentHashMap.newKeySet<String>()

    fun addListener(listener: Listener) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    /** Called on the EDT right after a successful write of [file]; [origin] wrote it. */
    fun fire(file: VirtualFile, origin: Any?) {
        for (listener in listeners) {
            runCatching { listener.workbookWritten(file, origin) }
        }
    }

    /** Marks [file] as being written by this process; every write must be followed by [endWrite]. */
    fun beginWrite(file: VirtualFile) {
        writing += file.path
    }

    fun endWrite(file: VirtualFile) {
        writing -= file.path
    }

    /** True while this process writes [file], i.e. the VFS event of that write is not external. */
    fun isWriting(file: VirtualFile): Boolean = writing.contains(file.path)
}
