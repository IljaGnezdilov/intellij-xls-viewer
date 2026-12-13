package org.cprime.xlsviewer.merge

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import org.cprime.xlsviewer.XlsViewerBundle
import javax.swing.Action
import javax.swing.JComponent

/**
 * Hosts the merge panel for the standalone "Merge Workbooks…" flow. There is no second write
 * path and no OK button here: the panel's Apply action (its toolbar) is the only way to write -
 * it goes through [org.cprime.xlsviewer.edit.WorkbookFileWriter] with every guard the editor
 * uses - and [XlsMergePanel]'s `onApplied` only closes the dialog. `createActions` therefore
 * offers Close alone; the panel toolbar stays the single place of the apply decision, exactly
 * like in the VCS merge window.
 */
class XlsMergeResultDialog(project: Project?, input: MergeInput) : DialogWrapper(project, true) {

    private val panel = XlsMergePanel(project, input) { doOKAction() }

    init {
        title = XlsViewerBundle.message("merge.dialog.title", input.outputFile?.name.orEmpty())
        init()
        setSize(1200, 800)
    }

    override fun createCenterPanel(): JComponent = panel

    override fun getPreferredFocusedComponent(): JComponent = panel.preferredFocus

    /** Only Close: Apply is the panel's own toolbar action and must not be duplicated here. */
    override fun createActions(): Array<Action> = arrayOf(cancelAction)

    internal fun panelForTests(): XlsMergePanel = panel

    override fun dispose() {
        panel.dispose()
        super.dispose()
    }
}