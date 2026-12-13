package org.cprime.xlsviewer.merge

import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.FormBuilder
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.edit.WorkbookFileWriter
import java.nio.file.InvalidPathException
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The "Merge Workbooks…" file picker: three [TextFieldWithBrowseButton]s for the sides of the
 * merge - ours, the optional common ancestor and theirs. The dialog only collects the paths and
 * validates them; the merge, the conflict resolution and the single guarded write path belong to
 * [XlsMergePanel] (hosted by [XlsMergeResultDialog]).
 *
 * [showAndGetInput] returns the collected input once the three paths resolve to readable
 * workbooks, or null when the user cancels. Validation lives in [doValidate]: an invalid
 * selection keeps the dialog open and shows the reason under the fields instead of closing it.
 */
class XlsMergeFilesDialog(private val project: Project?) : DialogWrapper(project) {

    private val oursField = TextFieldWithBrowseButton()
    private val baseField = TextFieldWithBrowseButton()
    private val theirsField = TextFieldWithBrowseButton()

    /** Bundle key of the last validation failure; null while the typed paths are valid. */
    private var lastError: String? = null

    /** The input collected by a successful [doValidate]; read by [showAndGetInput] after OK. */
    private var input: MergeInput? = null

    private val panel = FormBuilder.createFormBuilder()
        .addLabeledComponent(JBLabel(XlsViewerBundle.message("merge.ours")), oursField)
        .addLabeledComponent(JBLabel(XlsViewerBundle.message("merge.files.base.optional")), baseField)
        .addLabeledComponent(JBLabel(XlsViewerBundle.message("merge.theirs")), theirsField)
        .addComponentFillVertically(JPanel(), 0)
        .panel

    init {
        title = XlsViewerBundle.message("merge.action.title")
        val descriptor = FileChooserDescriptorFactory.singleFile()
            .withTitle(XlsViewerBundle.message("merge.files.choose"))
            .withExtensionFilter(XlsViewerBundle.message("merge.files.filter"), "xls", "xlsx")
        oursField.addBrowseFolderListener(project, descriptor)
        baseField.addBrowseFolderListener(project, descriptor)
        theirsField.addBrowseFolderListener(project, descriptor)
        init()
    }

    override fun createCenterPanel(): JComponent = panel

    /**
     * Shows the dialog and returns the input collected by a successful [doValidate], or null when
     * the user cancels. An invalid selection never reaches here: [doValidate] keeps the dialog open
     * instead of closing and reopening it. If the platform ever closes the dialog without running
     * [doValidate], the input is rebuilt from the fields instead of silently returning null.
     */
    fun showAndGetInput(): MergeInput? {
        input = null
        return if (showAndGet()) input ?: buildInput() else null
    }

    /**
     * Validates the typed paths on OK: builds the input and, when a side does not resolve to a
     * workbook (or ours is too large to rewrite), returns the reason as an inline error that keeps
     * the dialog open rather than closing it. Valid paths store the input for [showAndGetInput].
     */
    override fun doValidate(): ValidationInfo? {
        val built = buildInput()
        if (built == null) {
            input = null
            return ValidationInfo(failureText())
        }
        input = built
        return null
    }

    internal fun setPathsForTests(ours: String, base: String, theirs: String) {
        oursField.text = ours
        baseField.text = base
        theirsField.text = theirs
    }

    internal fun buildInputForTests(): MergeInput? = buildInput()

    /** Runs [doValidate] and returns its result, for validation tests. */
    internal fun validateForTests(): ValidationInfo? = doValidate()

    /** The input collected by the last successful [doValidate]; null while the paths are invalid. */
    internal val inputForTests: MergeInput? get() = input

    /**
     * Resolves the three typed paths and builds the input, or null with [lastError] set. Ours and
     * theirs are required; the base is optional - an empty field means a two-way merge, a
     * non-empty one that does not resolve is an error like the other sides.
     */
    private fun buildInput(): MergeInput? {
        lastError = null
        val ours = resolveFile(oursField.text)
        val theirs = resolveFile(theirsField.text)
        val baseText = baseField.text.trim()
        val base = if (baseText.isEmpty()) null else resolveFile(baseText)
        if (ours == null || theirs == null || (baseText.isNotEmpty() && base == null)) {
            lastError = ERROR_NOT_WORKBOOK
            return null
        }
        if (ours.length > WorkbookFileWriter.MAX_EDITABLE_BYTES) {
            lastError = ERROR_TOO_BIG
            return null
        }
        val input = MergeInput.ofFiles(project, ours, base, theirs)
        if (input == null) {
            lastError = ERROR_NOT_WORKBOOK
        }
        return input
    }

    /** The failure text of [lastError]; the size limit is filled from the writer constant. */
    private fun failureText(): String {
        val key = lastError ?: ERROR_NOT_WORKBOOK
        return if (key == ERROR_TOO_BIG) {
            XlsViewerBundle.message(key, WorkbookFileWriter.MAX_EDITABLE_BYTES / (1024 * 1024))
        } else {
            XlsViewerBundle.message(key)
        }
    }

    /**
     * The file at [path] as a VFS entry, or null when the path is blank, missing or a directory.
     * The lookup refreshes the VFS first: a workbook saved outside the IDE is not in the VFS yet,
     * and a plain [VirtualFileManager.findFileByNioPath] would miss it and report "not a workbook".
     */
    private fun resolveFile(path: String): VirtualFile? {
        if (path.isBlank()) return null
        val nioPath = try {
            Path.of(path.trim())
        } catch (e: InvalidPathException) {
            return null
        }
        val file = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(nioPath) ?: return null
        return if (file.isDirectory) null else file
    }

    private companion object {
        const val ERROR_NOT_WORKBOOK = "merge.files.notWorkbook"
        const val ERROR_TOO_BIG = "merge.files.tooBig"
    }
}