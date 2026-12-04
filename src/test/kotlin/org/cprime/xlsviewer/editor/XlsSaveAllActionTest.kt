package org.cprime.xlsviewer.editor

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createFormattingSample
import java.util.Locale

/**
 * Saving a workbook must happen only when the user asked for it.
 *
 * The platform calls `FileDocumentManager.saveAllDocuments()` on frame deactivation ("Save files
 * on frame deactivation" is on by default), when the IDE is idle, before VCS operations and before
 * run configurations. `FileDocumentManagerListener.beforeAllDocumentsSaving` used to save every
 * modified workbook from that callback, so a workbook was rewritten behind the user's back; the
 * save path now lives in the replaced `SaveAll` action ([XlsSaveAllAction]).
 */
class XlsSaveAllActionTest : BasePlatformTestCase() {

    private var warnedAboutRewrite = false

    override fun setUp() {
        super.setUp()
        warnedAboutRewrite = XlsViewerSettings.getInstance().state.warnedAboutRewrite
    }

    override fun tearDown() {
        try {
            XlsViewerSettings.getInstance().state.warnedAboutRewrite = warnedAboutRewrite
        } finally {
            super.tearDown()
        }
    }

    fun testBackgroundSaveDoesNotWriteTheWorkbook() {
        val file = writeSample("background-save.xls")
        val panel = XlsEditorPanel(project, file)
        try {
            awaitSession(panel)
            assertTrue(panel.editCellForTests(0, 0, "typed but not saved"))
            val stamp = file.modificationStamp

            // Exactly what `SaveAndSyncHandlerImpl` does when the IDE frame is deactivated.
            FileDocumentManager.getInstance().saveAllDocuments()
            waitForBackgroundSaves()

            assertEquals(
                "an implicit save must not rewrite the workbook",
                stamp,
                file.modificationStamp,
            )
            assertTrue("the edit must still be unsaved", panel.isModified)
        } finally {
            panel.dispose()
        }
    }

    fun testSaveAllSavesTheEditedWorkbook() {
        val file = writeSample("save-all.xls")
        val editor = XlsFileEditor(project, file)
        val panel = editor.panelForTests()
        try {
            awaitSession(panel)
            XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
            assertTrue(panel.editCellForTests(0, 0, "saved by Save All"))

            val action = XlsSaveAllAction(
                object : AnAction() {
                    override fun actionPerformed(event: AnActionEvent) {}
                },
            ) { listOf(editor) }
            action.actionPerformed(TestActionEvent.createTestEvent(action))

            PlatformTestUtil.waitWithEventsDispatching(
                { "Save All did not write the workbook" },
                { !panel.isModified },
                30,
                null,
            )
            assertEquals("saved by Save All", firstCellText(file))
        } finally {
            panel.dispose()
        }
    }

    fun testInstallReplacesThePlatformSaveAllAction() {
        val platform = ActionManager.getInstance().getAction("SaveAll")
        assertNotNull("the platform Save All action is missing", platform)
        val text = platform!!.templatePresentation.text
        val icon = platform.templatePresentation.icon

        XlsSaveAllAction.install()

        val wrapped = ActionManager.getInstance().getAction("SaveAll")
        assertTrue("the platform Save All action must be wrapped: ${wrapped?.javaClass}", wrapped is XlsSaveAllAction)
        assertEquals("the toolbar button must keep its text", text, wrapped!!.templatePresentation.text)
        assertEquals("the toolbar button must keep its icon", icon, wrapped.templatePresentation.icon)

        // A second install must not wrap the wrapper: Save All would write the same workbook twice.
        XlsSaveAllAction.install()
        assertSame("installing twice must keep one wrapper", wrapped, ActionManager.getInstance().getAction("SaveAll"))
    }

    private fun writeSample(name: String): VirtualFile {
        val file = myFixture.tempDirFixture.createFile(name)
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(createFormattingSample())
        }
        return file
    }

    private fun awaitSession(panel: XlsEditorPanel) {
        PlatformTestUtil.waitWithEventsDispatching(
            { "the workbook was not loaded" },
            { panel.currentSessionForTests() != null },
            10,
            null,
        )
    }

    /**
     * The save of a workbook renders in a background task, so a negative assertion has to give it
     * time: pump the EDT in small steps while the pooled thread could still be working.
     */
    private fun waitForBackgroundSaves() {
        val deadline = System.currentTimeMillis() + 1_000
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        }
    }

    private fun firstCellText(file: VirtualFile): String? {
        val bytes = ApplicationManager.getApplication()
            .runReadAction(Computable { file.contentsToByteArray() })
        return WorkbookParser.open(bytes, Locale.US).sheets.first().cell(0, 0)?.text
    }
}
