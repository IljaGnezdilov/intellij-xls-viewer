package org.cprime.xlsviewer.merge

import com.intellij.diff.merge.BinaryMergeRequest
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.parse.LfsPointer
import org.cprime.xlsviewer.parse.WorkbookParser
import java.io.IOException

/**
 * Immutable input of the merge panel: the three workbook sides as raw bytes, the titles shown on
 * the panes, the file the merged result is written to and a snapshot of the ours file.
 *
 * The sides follow the fixed order **[ours, base, theirs]**: `ours` is the working copy being
 * edited, `theirs` the incoming revision and `base` their common ancestor. [baseBytes] is null for
 * a two-way merge - either there is no ancestor, or the ancestor side is empty or is not a
 * workbook - so [MergeEngine] aligns ours and theirs directly instead of anchoring on a base.
 *
 * [stamp] is a modification-stamp snapshot of the ours file taken when the input is built. The
 * panel compares it with the file right before writing, so a change made outside the IDE while the
 * user resolves conflicts is detected instead of being silently overwritten. [outputFile] is null
 * for a preview-only merge, where the result is never written back.
 */
class MergeInput(
    val oursBytes: ByteArray,
    val baseBytes: ByteArray?,
    val theirsBytes: ByteArray,
    val oursTitle: String,
    val baseTitle: String,
    val theirsTitle: String,
    val outputFile: VirtualFile?,
    val stamp: Long,
) {

    companion object {

        /**
         * Builds the input of a binary merge request. [BinaryMergeRequest.getByteContents] returns
         * the sides in the order [ours, base, theirs]; the base side becomes null when it is empty
         * or is not a workbook, which turns the merge two-way. The titles come from the bundle, not
         * from the request, so they stay stable across VCS providers.
         */
        fun fromRequest(request: BinaryMergeRequest): MergeInput {
            val sides = request.byteContents
            val base = sides.getOrNull(1)?.takeIf { it.isNotEmpty() && WorkbookParser.isWorkbookContent(it) }
            val outputFile = request.outputContent?.file
            return MergeInput(
                oursBytes = sides[0],
                baseBytes = base,
                theirsBytes = sides[2],
                oursTitle = XlsViewerBundle.message("merge.ours"),
                baseTitle = XlsViewerBundle.message("merge.base"),
                theirsTitle = XlsViewerBundle.message("merge.theirs"),
                outputFile = outputFile,
                stamp = modificationStampOf(outputFile),
            )
        }

        /**
         * Builds the input from three files, reading each side the way the diff does (content bytes,
         * Git LFS detection, workbook validation). Returns null when a required side - ours or
         * theirs - cannot be read; an absent or unreadable base simply makes the merge two-way. The
         * result is written to [ours], so its modification stamp is the snapshot.
         */
        fun ofFiles(project: Project?, ours: VirtualFile, base: VirtualFile?, theirs: VirtualFile): MergeInput? {
            val oursBytes = readSide(ours) ?: return null
            val theirsBytes = readSide(theirs) ?: return null
            val baseBytes = base?.let { readSide(it) }
            return MergeInput(
                oursBytes = oursBytes,
                baseBytes = baseBytes,
                theirsBytes = theirsBytes,
                oursTitle = ours.name,
                baseTitle = base?.name.orEmpty(),
                theirsTitle = theirs.name,
                outputFile = ours,
                stamp = modificationStampOf(ours),
            )
        }

        /**
         * Reads one side the way `XlsDiffContents.readBytes` does - the file content, a Git LFS
         * check and a workbook validation - or null when the file cannot be read or is not a
         * workbook. `FileContent` is an interface in the current platform with no public
         * constructor, so the bytes are read straight from the `VirtualFile`.
         */
        private fun readSide(file: VirtualFile): ByteArray? {
            val bytes = try {
                ApplicationManager.getApplication().runReadAction(Computable {
                    if (file.isValid) file.contentsToByteArray() else null
                })
            } catch (e: IOException) {
                null
            }
            if (bytes == null) return null
            if (LfsPointer.detect(bytes) != null) return null
            if (!WorkbookParser.isWorkbookContent(bytes)) return null
            return bytes
        }

        /** The modification stamp of [file] for the pre-write check, or 0 when there is no file. */
        private fun modificationStampOf(file: VirtualFile?): Long {
            if (file == null) return 0L
            return ApplicationManager.getApplication().runReadAction(Computable {
                if (file.isValid) file.modificationStamp else 0L
            })
        }
    }
}