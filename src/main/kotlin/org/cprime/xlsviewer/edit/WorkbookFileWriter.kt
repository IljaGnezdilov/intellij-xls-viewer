package org.cprime.xlsviewer.edit

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/**
 * Writes rendered workbook bytes back to the file. Both the editor and the diff viewer use this
 * path, so the guards are identical:
 *
 * - a write-only probe catches files locked by Excel/LibreOffice before the VFS stores content;
 * - the bytes are written inside a write action through [VirtualFile.setBinaryContent];
 * - a failed write is rolled back: `setBinaryContent` stores the content *before* it writes the
 *   disk, so a failure otherwise leaves the VFS serving the new bytes cut to the old length (the
 *   damaged-document state the "Try to repair" action exists for). The previous content is
 *   restored so a failure leaves both the disk and the VFS unchanged;
 * - every successful write notifies the other views of the file ([WorkbookWriteNotifier]), and the
 *   file is marked as being written while the VFS event of that write fires, so
 *   [FileContentWatcher] does not report it as an external change.
 */
object WorkbookFileWriter {

    private val LOG = Logger.getInstance(WorkbookFileWriter::class.java)

    /** Files larger than this are view-only: rewriting them with POI would need too much memory. */
    const val MAX_EDITABLE_BYTES: Long = 50L * 1024 * 1024

    sealed interface Result {
        data object Ok : Result

        /** The OS refuses to write the file: it is locked or write-protected. */
        data object Locked : Result

        data class Failed(val error: Throwable) : Result
    }

    /**
     * Writes [bytes] to [file] and tells the other views about it. [origin] is the component that
     * performs the write; it receives its own notification and must ignore it.
     */
    fun write(file: VirtualFile, bytes: ByteArray, origin: Any? = null): Result {
        if (isWriteDenied(file)) {
            LOG.info("XLS write denied by the file system: ${file.path}")
            return Result.Locked
        }
        val previous = readContent(file)
        val result = writeNow(file, bytes, previous)
        if (result is Result.Ok) {
            LOG.info("XLS write: ${file.path}, ${bytes.size} B")
            WorkbookWriteNotifier.fire(file, origin)
        } else {
            val failure = (result as? Result.Failed)?.error
            LOG.warn(
                "XLS write failed: ${file.path}, ${bytes.size} B, previous ${previous?.size ?: "?"} B, result $result",
                failure,
            )
        }
        return result
    }

    private fun writeNow(file: VirtualFile, bytes: ByteArray, previous: ByteArray?): Result = try {
        WorkbookWriteNotifier.beginWrite(file)
        try {
            ApplicationManager.getApplication().runWriteAction {
                file.setBinaryContent(bytes)
            }
        } finally {
            WorkbookWriteNotifier.endWrite(file)
        }
        if (file.length != bytes.size.toLong()) {
            // The VFS stored the content but the disk write did not go through completely.
            rollBack(file, previous)
            Result.Failed(IOException("The workbook was not written completely (${file.length} of ${bytes.size} bytes)"))
        } else {
            Result.Ok
        }
    } catch (throwable: Throwable) {
        rollBack(file, previous)
        if (throwable is IOException) Result.Locked else Result.Failed(throwable)
    }

    /**
     * Puts the previous content back into the VFS. The disk still holds it (the failed write did
     * not replace it), so the cached copy matches the file again and a later "Try to repair" is
     * not needed.
     */
    private fun rollBack(file: VirtualFile, previous: ByteArray?) {
        if (previous == null || !file.isValid) return
        try {
            // The views already show these bytes; the VFS event of the rollback must not reload them.
            WorkbookWriteNotifier.beginWrite(file)
            try {
                ApplicationManager.getApplication().runWriteAction {
                    file.setBinaryContent(previous)
                }
            } finally {
                WorkbookWriteNotifier.endWrite(file)
            }
            LOG.info("XLS write rolled back: ${file.path} restored to ${previous.size} B")
        } catch (throwable: Throwable) {
            LOG.warn("XLS write rollback failed for ${file.path}", throwable)
        }
    }

    private fun readContent(file: VirtualFile): ByteArray? {
        // The rollback source is the file as it is on disk: the cached copy may already be
        // stale (the very state a failure creates), and restoring it would keep the damage.
        if (file.isInLocalFileSystem) {
            val path = runCatching { file.toNioPath() }.getOrNull()
            if (path != null) {
                runCatching { Files.readAllBytes(path) }.getOrNull()?.let { return it }
            }
        }
        return runCatching {
            ApplicationManager.getApplication().runReadAction(Computable { file.contentsToByteArray() })
        }.getOrNull()
    }

    /**
     * True when the OS refuses to open [file] for writing, e.g. because Excel or LibreOffice has
     * it open or the file is write-protected. Opening without TRUNCATE_EXISTING does not change
     * the file and turns a doomed [VirtualFile.setBinaryContent] - which leaves the VFS with a
     * half-applied content write - into a plain "cannot save" message.
     */
    fun isWriteDenied(file: VirtualFile): Boolean {
        if (!file.isValid || !file.isInLocalFileSystem) return false
        val path = runCatching { file.toNioPath() }.getOrNull() ?: return false
        return try {
            FileChannel.open(path, StandardOpenOption.WRITE).use { }
            false
        } catch (e: IOException) {
            true
        }
    }
}
