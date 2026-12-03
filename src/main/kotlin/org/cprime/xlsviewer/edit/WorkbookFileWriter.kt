package org.cprime.xlsviewer.edit

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.vfs.VirtualFile
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Writes rendered workbook bytes back to the file. Both the editor and the diff viewer use this
 * path, so the guards are identical:
 *
 * - a write-only probe catches files locked by Excel/LibreOffice before the VFS stores content;
 * - the bytes are written inside a write action through [VirtualFile.setBinaryContent];
 * - an [IOException] means "cannot write", everything else is a genuine failure.
 */
object WorkbookFileWriter {

    /** Files larger than this are view-only: rewriting them with POI would need too much memory. */
    const val MAX_EDITABLE_BYTES: Long = 50L * 1024 * 1024

    sealed interface Result {
        data object Ok : Result

        /** The OS refuses to write the file: it is locked or write-protected. */
        data object Locked : Result

        data class Failed(val error: Throwable) : Result
    }

    fun write(file: VirtualFile, bytes: ByteArray): Result {
        if (isWriteDenied(file)) return Result.Locked
        return try {
            ApplicationManager.getApplication().runWriteAction {
                file.setBinaryContent(bytes)
            }
            Result.Ok
        } catch (throwable: Throwable) {
            if (throwable is IOException) Result.Locked else Result.Failed(throwable)
        }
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
