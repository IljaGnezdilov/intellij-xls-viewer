package org.cprime.xlsviewer

import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.UIUtil
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Settings | Tools | XLS Viewer: what closing a tab or a project does with an unsaved workbook.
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

    private val panel = FormBuilder.createFormBuilder()
        // The label is long, so it takes the whole row and the combo goes below it.
        .addLabeledComponent(JBLabel(XlsViewerBundle.message("settings.closeAction")), closeAction, true)
        .addComponent(comment)
        .addComponentFillVertically(JPanel(), 0)
        .panel

    init {
        // `SimpleListCellRenderer.create` is deprecated for removal in 2026.2+; the Kotlin UI DSL
        // renderer exists since 2025.2 and paints the selection the way the platform does.
        closeAction.renderer = textListCellRenderer<CloseAction> { action ->
            XlsViewerBundle.message("settings.closeAction.${action.name}")
        }
    }

    override fun getId(): String = ID

    override fun getDisplayName(): String = XlsViewerBundle.message("settings.title")

    override fun createComponent(): JComponent = panel

    override fun isModified(): Boolean =
        closeAction.selectedItem != XlsViewerSettings.getInstance().state.closeAction

    override fun apply() {
        val action = closeAction.selectedItem as? CloseAction ?: return
        XlsViewerSettings.getInstance().state.closeAction = action
    }

    override fun reset() {
        closeAction.selectedItem = XlsViewerSettings.getInstance().state.closeAction
    }

    internal fun selectForTests(action: CloseAction) {
        closeAction.selectedItem = action
    }

    internal fun selectedForTests(): CloseAction? = closeAction.selectedItem as? CloseAction

    companion object {
        const val ID: String = "org.cprime.xlsviewer.settings"
    }
}
