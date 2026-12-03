package org.cprime.xlsviewer.diff

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPromoter
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.project.DumbAware
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Replaces the platform `NextDiff` / `PreviousDiff` actions with delegating wrappers, so the
 * standard diff toolbar arrows and `F7` / `Shift+F7` walk the change blocks of an XLS sheet.
 *
 * The platform navigation API (`DiffDataKeys.PREV_NEXT_DIFFERENCE_ITERABLE` and
 * `PrevNextDifferenceIterable`) is marked `@ApiStatus.Internal`, so a custom `FrameDiffTool`
 * cannot plug into it without failing `verifyPlugin`. Replacing the actions through the public
 * [ActionManager] is safe for every other diff viewer: outside an XLS diff the wrapper only
 * forwards `update` / `actionPerformed` to the original action.
 */
internal object XlsDiffNavigationActions {
    private const val NEXT_ID = "NextDiff"
    private const val PREVIOUS_ID = "PreviousDiff"

    private val installed = AtomicBoolean(false)

    /** Installed from [XlsDiffViewer.init], before the diff toolbar collects its actions. */
    fun install() {
        if (!installed.compareAndSet(false, true)) return
        val manager = ActionManager.getInstance()
        replace(manager, NEXT_ID, 1)
        replace(manager, PREVIOUS_ID, -1)
    }

    private fun replace(manager: ActionManager, actionId: String, delta: Int) {
        val original = manager.getAction(actionId) ?: return
        if (original is XlsDiffNavigationAction) return
        manager.replaceAction(actionId, XlsDiffNavigationAction(original, delta))
    }
}

/**
 * Wrapper around the platform action: inside [XlsDiffPanel] it navigates change blocks, in any
 * other context it behaves exactly like the original platform action.
 */
internal class XlsDiffNavigationAction(
    private val original: AnAction,
    /** `1` for next, `-1` for previous. */
    private val delta: Int,
) : AnAction(), DumbAware, ActionPromoter {

    init {
        templatePresentation.copyFrom(original.templatePresentation)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(event: AnActionEvent) {
        val panel = findPanel(event.dataContext)
        if (panel == null) {
            original.update(event)
            return
        }
        event.presentation.isVisible = panel.hasDiff
        event.presentation.isEnabled = panel.canNavigateChange()
    }

    override fun actionPerformed(event: AnActionEvent) {
        val panel = findPanel(event.dataContext)
        if (panel != null && panel.navigateChange(delta)) return
        original.actionPerformed(event)
    }

    /**
     * Keeps this wrapper in the candidate list and lets the original action suppress the same
     * actions it usually suppresses, so remote/text diffs do not lose their `F7` handling.
     */
    override fun suppress(actions: List<AnAction>, context: DataContext): List<AnAction>? {
        val others = actions.filter { it !== this }
        if (findPanel(context)?.hasDiff == true) return others
        val promoter = original as? ActionPromoter ?: return null
        return promoter.suppress(others, context)
    }

    private fun findPanel(context: DataContext): XlsDiffPanel? {
        findPanel(context.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT))?.let { return it }
        return findPanel(KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner)
    }

    private fun findPanel(component: Component?): XlsDiffPanel? {
        var current = component
        while (current != null) {
            if (current is XlsDiffPanel) return current
            current = current.parent
        }
        return null
    }
}
