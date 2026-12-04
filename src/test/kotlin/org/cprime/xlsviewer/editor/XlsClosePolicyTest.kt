package org.cprime.xlsviewer.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.cprime.xlsviewer.CloseAction
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createFormattingSample
import java.util.Locale

/**
 * Closing a tab or a project applies the configured [CloseAction]: the workbook is either written
 * to disk or the changes are dropped, and every close path goes through the same policy.
 */
class XlsClosePolicyTest : BasePlatformTestCase() {

    private var closeAction = CloseAction.SAVE
    private var warnedAboutRewrite = false

    override fun setUp() {
        super.setUp()
        closeAction = XlsViewerSettings.getInstance().state.closeAction
        warnedAboutRewrite = XlsViewerSettings.getInstance().state.warnedAboutRewrite
    }

    override fun tearDown() {
        try {
            XlsViewerSettings.getInstance().state.closeAction = closeAction
            XlsViewerSettings.getInstance().state.warnedAboutRewrite = warnedAboutRewrite
        } finally {
            super.tearDown()
        }
    }

    fun testSaveWritesTheWorkbook() {
        withCloseAction(CloseAction.SAVE) {
            val file = writeSample("close-save.xls")
            val editor = XlsFileEditor(project, file)
            val panel = editor.panelForTests()
            try {
                awaitSession(panel)
                XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
                assertTrue(panel.editCellForTests(0, 0, "saved on close"))

                assertTrue("the close must proceed", XlsClosePolicy.apply(listOf(editor)))

                assertFalse("the saved workbook must not look modified", panel.isModified)
                assertEquals("saved on close", firstCellText(file))
            } finally {
                panel.dispose()
            }
        }
    }

    fun testDiscardKeepsTheFileAsItIs() {
        withCloseAction(CloseAction.DISCARD) {
            val file = writeSample("close-discard.xls")
            val editor = XlsFileEditor(project, file)
            val panel = editor.panelForTests()
            try {
                awaitSession(panel)
                assertTrue(panel.editCellForTests(0, 0, "dropped on close"))

                assertTrue("the close must proceed", XlsClosePolicy.apply(listOf(editor)))

                assertFalse(panel.isModified)
                assertEquals("Отчёт по продажам за 2026 год", firstCellText(file))
            } finally {
                panel.dispose()
            }
        }
    }

    fun testUnmodifiedWorkbookIsLeftAlone() {
        withCloseAction(CloseAction.DISCARD) {
            val file = writeSample("close-clean.xls")
            val editor = XlsFileEditor(project, file)
            val panel = editor.panelForTests()
            try {
                awaitSession(panel)
                val stamp = file.modificationStamp

                assertTrue(XlsClosePolicy.apply(listOf(editor)))

                assertEquals("nothing to write", stamp, file.modificationStamp)
                assertFalse(panel.isModified)
            } finally {
                panel.dispose()
            }
        }
    }

    fun testPromptIgnoresFilesWithoutWorkbookEditors() {
        val file = writeSample("close-prompt.xls")
        // The platform calls this listener for every closed file; a non-workbook file must be a no-op.
        XlsClosePrompt().beforeFileClosed(FileEditorManager.getInstance(project), file)
    }

    private fun withCloseAction(action: CloseAction, body: () -> Unit) {
        val settings = XlsViewerSettings.getInstance()
        val previous = settings.state.closeAction
        settings.state.closeAction = action
        try {
            body()
        } finally {
            settings.state.closeAction = previous
        }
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

    private fun firstCellText(file: VirtualFile): String? {
        val bytes = ApplicationManager.getApplication()
            .runReadAction(Computable { file.contentsToByteArray() })
        return WorkbookParser.open(bytes, Locale.US).sheets.first().cell(0, 0)?.text
    }
}
