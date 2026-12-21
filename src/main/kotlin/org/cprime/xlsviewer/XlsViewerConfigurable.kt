package org.cprime.xlsviewer

import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.UIUtil
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Settings | Tools | XLS Viewer: what closing a tab or a project does with an unsaved workbook,
 * and which formats a copy puts on the clipboard.
 *
 * The platform saves only text documents by itself, workbooks keep their changes in a journal, so
 * the viewer has to decide. The setting covers every close path (see `XlsClosePolicy`) and never
 * affects the IDE's background saves.
 */
class XlsViewerConfigurable : SearchableConfigurable {

    private val closeAction = JComboBox(CloseAction.entries.toTypedArray())

    /** One short line under the combo; a long right-column label does not wrap and is clipped. */
    private val comment = JBLabel(XlsViewerBundle.message("settings.closeAction.comment")).apply {
        foreground = UIUtil.getContextHelpForeground()
    }

    private val rtf = JCheckBox(XlsViewerBundle.message("settings.rtfClipboard"))

    private val rtfComment = JBLabel(XlsViewerBundle.message("settings.rtfClipboard.comment")).apply {
        foreground = UIUtil.getContextHelpForeground()
    }

    private val mergeTool = JCheckBox(XlsViewerBundle.message("settings.mergeTool"))

    private val mergeToolComment = JBLabel(XlsViewerBundle.message("settings.mergeTool.comment")).apply {
        foreground = UIUtil.getContextHelpForeground()
    }

    private val panel = FormBuilder.createFormBuilder()
        // The label is long, so it takes the whole row and the combo goes below it.
        .addLabeledComponent(JBLabel(XlsViewerBundle.message("settings.closeAction")), closeAction, true)
        .addComponent(comment)
        .addSeparator()
        .addComponent(rtf)
        .addComponent(rtfComment)
        .addComponent(mergeTool)
        .addComponent(mergeToolComment)
        .addComponentFillVertically(JPanel(), 0)
        .panel

    init {
        // `SimpleListCellRenderer.create` is deprecated for removal in 2026.2+; the Kotlin UI DSL
        // renderer is available in 2025.1 as well and paints the selection the way the platform does.
        closeAction.renderer = textListCellRenderer<CloseAction> { action ->
            XlsViewerBundle.message("settings.closeAction.${action.name}")
        }
    }

    override fun getId(): String = ID

    override fun getDisplayName(): String = XlsViewerBundle.message("settings.title")

    override fun createComponent(): JComponent = panel

    override fun isModified(): Boolean {
        val state = XlsViewerSettings.getInstance().state
        return closeAction.selectedItem != state.closeAction ||
            rtf.isSelected != state.rtfClipboard ||
            mergeTool.isSelected != state.mergeToolEnabled
    }

    override fun apply() {
        val action = closeAction.selectedItem as? CloseAction ?: return
        val state = XlsViewerSettings.getInstance().state
        state.closeAction = action
        state.rtfClipboard = rtf.isSelected
        state.mergeToolEnabled = mergeTool.isSelected
    }

    override fun reset() {
        val state = XlsViewerSettings.getInstance().state
        closeAction.selectedItem = state.closeAction
        rtf.isSelected = state.rtfClipboard
        mergeTool.isSelected = state.mergeToolEnabled
    }

    internal fun selectForTests(action: CloseAction) {
        closeAction.selectedItem = action
    }

    internal fun selectedForTests(): CloseAction? = closeAction.selectedItem as? CloseAction

    internal fun setRtfForTests(enabled: Boolean) {
        rtf.isSelected = enabled
    }

    internal fun rtfForTests(): Boolean = rtf.isSelected

    internal fun setMergeToolForTests(enabled: Boolean) {
        mergeTool.isSelected = enabled
    }

    internal fun mergeToolForTests(): Boolean = mergeTool.isSelected

    companion object {
        const val ID: String = "org.cprime.xlsviewer.settings"
    }
}
