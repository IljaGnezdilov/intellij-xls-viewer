package org.cprime.xlsviewer.editor

import com.intellij.ide.lightEdit.LightEditCompatible
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.DumbAware
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Delegating wrapper around the platform `SaveAll` action that also saves the open workbooks.
 *
 * Workbook changes live in a journal, not in a [com.intellij.openapi.editor.Document], so the
 * platform never saves them by itself. This used to be done from
 * `FileDocumentManagerListener.beforeAllDocumentsSaving`, but that callback also fires for
 * background saves: `SaveAndSyncHandlerImpl` calls `saveAllDocuments(false)` when the IDE frame is
 * deactivated ("Save files on frame deactivation" is on by default) and when the IDE is idle, and
 * VCS operations and run configurations call it as well. `saveAllDocuments` does not tell its
 * listeners whether the save was explicit, so writing from there silently rewrote a workbook the
 * user had not asked to save. Only an explicit Save All reaches this action.
 *
 * Every other context behaves exactly like the platform action: `update`, the presentation (so the
 * main toolbar button, the menu and the Ctrl+S binding keep working) and the marker interfaces are
 * forwarded to the original instance.
 */
class XlsSaveAllAction internal constructor(
    private val original: AnAction,
    /** Editors Save All saves; a seam for tests, which have no platform editor manager. */
    private val editors: () -> List<XlsFileEditor> = WorkbookEditors::allOpen,
) : AnAction(), DumbAware, LightEditCompatible {

    init {
        templatePresentation.copyFrom(original.templatePresentation)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = original.actionUpdateThread

    override fun update(event: AnActionEvent) {
        original.update(event)
    }

    override fun actionPerformed(event: AnActionEvent) {
        // `requestSave` commits the cell editor first, so a half-typed value is not lost.
        for (editor in editors()) {
            editor.requestSave()
        }
        original.actionPerformed(event)
    }

    companion object {
        private const val ACTION_ID = "SaveAll"

        private val installed = AtomicBoolean(false)

        /** Installs the wrapper once; safe to call repeatedly and from a background thread. */
        fun install() {
            val application = ApplicationManager.getApplication() ?: return
            if (installed.get()) return
            val replace = Runnable {
                // `replaceAction` runs on the EDT, so the guard cannot be passed twice.
                if (!installed.compareAndSet(false, true)) return@Runnable
                val manager = ActionManager.getInstance()
                val original = manager.getAction(ACTION_ID) ?: return@Runnable
                if (original is XlsSaveAllAction) return@Runnable
                manager.replaceAction(ACTION_ID, XlsSaveAllAction(original))
            }
            if (application.isDispatchThread) replace.run() else application.invokeAndWait(replace)
        }
    }
}
