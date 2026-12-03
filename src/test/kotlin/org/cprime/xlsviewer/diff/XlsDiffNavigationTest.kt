package org.cprime.xlsviewer.diff

import com.intellij.diff.DiffContentFactory
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.cprime.xlsviewer.tools.createDiffPair

class XlsDiffNavigationTest : BasePlatformTestCase() {

    fun testChangeBlocksAreNavigatedInReadingOrder() {
        val (oldBytes, newBytes) = createDiffPair()
        val left = writeWorkbook("before.xls", oldBytes)
        val right = writeWorkbook("after.xls", newBytes)
        val factory = DiffContentFactory.getInstance()
        val panel = XlsDiffPanel(
            project,
            factory.create(project, left),
            factory.create(project, right),
            "before",
            "after",
        )
        try {
            PlatformTestUtil.waitWithEventsDispatching(
                { "the diff was not loaded" },
                { panel.isLoadedForTests() },
                10,
                null,
            )
            // Changed price (2,3), added column (0,1), deleted row (3,0), added row (6,0).
            assertEquals(4, panel.changeBlocksForTests().size)
            assertEquals(2 to 3, panel.activeCellForTests())

            assertTrue(panel.navigateChange(1))
            assertEquals(3 to 0, panel.activeCellForTests())
            assertTrue(panel.navigateChange(1))
            assertEquals(6 to 0, panel.activeCellForTests())
            assertTrue(panel.navigateChange(1))
            assertEquals(0 to 1, panel.activeCellForTests())
            assertTrue(panel.navigateChange(1))
            assertEquals(2 to 3, panel.activeCellForTests())

            assertTrue(panel.navigateChange(-1))
            assertEquals(0 to 1, panel.activeCellForTests())

            // The same navigation is reachable through the replaced platform action.
            XlsDiffNavigationActions.install()
            val action = ActionManager.getInstance().getAction("NextDiff") as XlsDiffNavigationAction
            val context = SimpleDataContext.getSimpleContext(PlatformCoreDataKeys.CONTEXT_COMPONENT, panel)
            val event = AnActionEvent.createEvent(
                action,
                context,
                Presentation(),
                "test",
                ActionUiKind.TOOLBAR,
                null,
            )
            action.update(event)
            assertTrue(event.presentation.isVisible)
            assertTrue(event.presentation.isEnabled)
            action.actionPerformed(event)
            assertEquals(2 to 3, panel.activeCellForTests())
        } finally {
            panel.dispose()
        }
    }

    fun testPlatformActionsAreReplaced() {
        XlsDiffNavigationActions.install()
        val manager = ActionManager.getInstance()
        assertTrue(manager.getAction("NextDiff") is XlsDiffNavigationAction)
        assertTrue(manager.getAction("PreviousDiff") is XlsDiffNavigationAction)
    }

    fun testWrapperDelegatesOutsideXlsDiff() {
        var updates = 0
        var performed = 0
        val original = object : AnAction() {
            override fun update(event: AnActionEvent) {
                updates++
            }

            override fun actionPerformed(event: AnActionEvent) {
                performed++
            }
        }
        val wrapper = XlsDiffNavigationAction(original, 1)
        val event = AnActionEvent.createEvent(
            wrapper,
            DataContext.EMPTY_CONTEXT,
            Presentation(),
            "test",
            ActionUiKind.NONE,
            null,
        )

        wrapper.update(event)
        wrapper.actionPerformed(event)
        assertNull(wrapper.suppress(listOf(wrapper), DataContext.EMPTY_CONTEXT))

        assertEquals(1, updates)
        assertEquals(1, performed)
    }

    private fun writeWorkbook(name: String, bytes: ByteArray): VirtualFile {
        val file = myFixture.tempDirFixture.createFile(name)
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(bytes)
        }
        return file
    }
}
