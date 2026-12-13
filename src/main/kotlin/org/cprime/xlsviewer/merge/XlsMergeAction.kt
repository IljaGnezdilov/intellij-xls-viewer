package org.cprime.xlsviewer.merge

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAware
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.XlsViewerSettings

/**
 * Tools | Merge Workbooks…: merges three workbook files outside version control. The action only
 * collects the three sides - [XlsMergeFilesDialog] resolves the typed paths and builds the
 * [MergeInput] - while the merge, the conflict resolution and the single guarded write path
 * belong to the shared [XlsMergePanel], exactly like the VCS merge tool; [XlsMergeResultDialog]
 * only hosts that panel and its Apply writes the ours file through
 * [org.cprime.xlsviewer.edit.WorkbookFileWriter].
 *
 * The action is disabled, not hidden, while the `mergeToolEnabled` setting is off - the same gate
 * as [XlsMergeTool.canShow].
 *
 * The title and the description come from the bundle in the constructor, not from the `text` /
 * `description` attributes of the `<action>` element in plugin.xml: the platform resolves those
 * attributes through the key `action.<id>.text`, not through the attribute value, so a plugin
 * bundle key would need that awkward name. With no `text` attribute in the XML the constructor
 * text survives (`ActionStub` copies template properties only where the action left them unset).
 */
class XlsMergeAction : AnAction(
    XlsViewerBundle.message("merge.action.title"),
    XlsViewerBundle.message("merge.action.description"),
    null,
), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        event.presentation.isEnabled = isEnabledNow()
    }

    override fun actionPerformed(event: AnActionEvent) {
        if (!isEnabledNow()) return
        val input = XlsMergeFilesDialog(event.project).showAndGetInput() ?: return
        XlsMergeResultDialog(event.project, input).show()
    }

    /** The gate shared with the VCS merge tool: one setting, both merge paths. */
    internal fun isEnabledNow(): Boolean = XlsViewerSettings.getInstance().state.mergeToolEnabled
}