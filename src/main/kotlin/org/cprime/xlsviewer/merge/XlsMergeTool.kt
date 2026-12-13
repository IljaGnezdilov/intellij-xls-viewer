package org.cprime.xlsviewer.merge

import com.intellij.diff.merge.BinaryMergeRequest
import com.intellij.diff.merge.MergeContext
import com.intellij.diff.merge.MergeRequest
import com.intellij.diff.merge.MergeResult
import com.intellij.diff.merge.MergeTool
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.edit.WorkbookFileWriter
import org.cprime.xlsviewer.parse.LfsPointer
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.parse.isWorkbookExtension
import javax.swing.Action
import javax.swing.JComponent

/**
 * VCS conflict resolver for `.xls`/`.xlsx` workbooks, registered declaratively as a
 * `com.intellij.diff.merge.MergeTool` extension with `order="first"`. The platform collects the
 * XML extensions in EP order and appends the built-in `TextMergeTool` and `BinaryMergeTool`
 * *last* (`DiffManagerImpl.getMergeTools`), so `order="first"` puts this tool in front of the
 * patch merge tool for every request that [canShow] claims - no programmatic registrar is needed
 * (unlike the diff tool, whose built-in counterpart is registered before plugins).
 *
 * [canShow] claims a conflict only when every side is a real workbook (extension or content),
 * none of the sides is a Git LFS pointer and the output file is small enough to rewrite;
 * anything else - text conflicts, LFS stubs, huge files - is left to the built-in tools.
 *
 * The viewer resolves through [XlsMergePanel], which writes the merged result with
 * [org.cprime.xlsviewer.edit.WorkbookFileWriter] (lock probe, rollback, external-change check)
 * and only then reports [MergeResult.RESOLVED] to the [MergeContext]. `RESOLVED` deliberately
 * writes nothing itself: `BinaryMergeRequestImpl.applyResult(RESOLVED)` leaves the content alone
 * and only runs the VCS callback, so the guarded write is the only write. The other results are
 * the opposite - `applyResult(LEFT/RIGHT/CANCEL)` rewrites the output with a raw
 * `setBinaryContent` - so the viewer offers no resolve action for them; they stay the
 * "discard/cancel" path of the merge window.
 */
class XlsMergeTool : MergeTool {

    override fun canShow(context: MergeContext, request: MergeRequest): Boolean {
        if (!XlsViewerSettings.getInstance().state.mergeToolEnabled) return false
        val binary = request as? BinaryMergeRequest ?: return false
        if (!looksLikeWorkbook(binary)) return false
        val sides = binary.byteContents
        if (sides.size != 3) return false
        if (sides.any { LfsPointer.detect(it) != null }) return false
        val file = binary.outputContent.file
        if (file.length > WorkbookFileWriter.MAX_EDITABLE_BYTES) return false
        return sides.any { it.isNotEmpty() && WorkbookParser.isWorkbookContent(it) }
    }

    override fun createComponent(context: MergeContext, request: MergeRequest): MergeTool.MergeViewer {
        val binary = request as? BinaryMergeRequest
            ?: throw IllegalArgumentException("Unsupported merge request: ${request.javaClass.name}")
        return XlsMergeViewer(context, MergeInput.fromRequest(binary))
    }

    /** Extension or content type of the output side looks like a workbook (as in the diff tool). */
    private fun looksLikeWorkbook(request: BinaryMergeRequest): Boolean {
        val file = request.outputContent.file
        if (isWorkbookExtension(file.extension)) return true
        return isWorkbookExtension(request.outputContent.contentType?.defaultExtension)
    }
}

/**
 * The merge window body: the read-only merge panel wired to the [MergeContext]. Apply writes the
 * workbook itself and then finishes the merge with [MergeResult.RESOLVED], which the platform
 * forwards to the VCS without writing the file again.
 */
internal class XlsMergeViewer(
    private val context: MergeContext,
    input: MergeInput,
) : MergeTool.MergeViewer {

    private val panel = XlsMergePanel(context.project, input) {
        context.finishMerge(MergeResult.RESOLVED)
    }

    override fun getComponent(): JComponent = panel

    override fun getPreferredFocusedComponent(): JComponent = panel.preferredFocus

    /**
     * Only the RESOLVED action is offered: it writes through the panel and finishes the merge.
     * LEFT/RIGHT/CANCEL would make the platform rewrite the output with a raw `setBinaryContent`,
     * bypassing every write guard, so they have no action here.
     */
    override fun getResolveAction(result: MergeResult): Action? =
        if (result == MergeResult.RESOLVED) panel.applyAction else null

    override fun init(): MergeTool.ToolbarComponents = MergeTool.ToolbarComponents()

    override fun dispose() {
        panel.dispose()
    }
}
