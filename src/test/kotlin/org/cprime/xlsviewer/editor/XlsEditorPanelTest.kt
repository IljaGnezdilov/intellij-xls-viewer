package org.cprime.xlsviewer.editor

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createFormattingSample
import java.awt.Component
import java.awt.Container
import java.util.Locale
import javax.swing.JButton

class XlsEditorPanelTest : BasePlatformTestCase() {

    override fun tearDown() {
        XlsViewerSettings.getInstance().state.warnedAboutRewrite = false
        super.tearDown()
    }

    fun testPanelLoadsWorkbookEditsAndDiscards() {
        val file = myFixture.tempDirFixture.createFile("sample.xls")
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(createFormattingSample())
        }
        val panel = XlsEditorPanel(project, file)

        PlatformTestUtil.waitWithEventsDispatching(
            { "the workbook was not loaded" },
            { panel.currentSessionForTests() != null },
            10,
            null,
        )

        assertFalse(panel.isModified)
        assertTrue(panel.editCellForTests(0, 0, "edited"))
        assertTrue(panel.isModified)

        panel.discardChanges()
        assertFalse(panel.isModified)
        panel.dispose()
    }

    fun testPanelSavesWorkbook() {
        val file = myFixture.tempDirFixture.createFile("saved.xls")
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(createFormattingSample())
        }
        val panel = XlsEditorPanel(project, file)
        PlatformTestUtil.waitWithEventsDispatching(
            { "the workbook was not loaded" },
            { panel.currentSessionForTests() != null },
            10,
            null,
        )

        XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
        assertTrue(panel.editCellForTests(0, 0, "saved value"))
        assertTrue(panel.saveBlocking())
        assertFalse(panel.isModified)

        val saved = WorkbookParser.open(file.contentsToByteArray(), Locale.US).sheets.first()
        assertEquals("saved value", saved.cell(0, 0)?.text)
        panel.dispose()
    }

    fun testPanelSavesInBackground() {
        val file = myFixture.tempDirFixture.createFile("async-save.xls")
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(createFormattingSample())
        }
        val panel = XlsEditorPanel(project, file)
        PlatformTestUtil.waitWithEventsDispatching(
            { "the workbook was not loaded" },
            { panel.currentSessionForTests() != null },
            10,
            null,
        )

        XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
        assertTrue(panel.editCellForTests(0, 0, "async value"))
        panel.requestSave()
        PlatformTestUtil.waitWithEventsDispatching(
            { "the workbook was not saved" },
            { !panel.isModified },
            20,
            null,
        )

        val saved = WorkbookParser.open(file.contentsToByteArray(), Locale.US).sheets.first()
        assertEquals("async value", saved.cell(0, 0)?.text)
        panel.dispose()
    }

    fun testToolbarUsesStandardIcons() {
        val file = myFixture.tempDirFixture.createFile("icons.xls")
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(createFormattingSample())
        }
        val panel = XlsEditorPanel(project, file)
        PlatformTestUtil.waitWithEventsDispatching(
            { "the workbook was not loaded" },
            { panel.currentSessionForTests() != null },
            10,
            null,
        )

        val buttons = buttonsByTooltip(panel)
        val expected = mapOf(
            "toolbar.undo" to AllIcons.Actions.Undo,
            "toolbar.redo" to AllIcons.Actions.Redo,
            "toolbar.save" to AllIcons.Actions.MenuSaveall,
            "toolbar.reload" to AllIcons.Actions.Refresh,
        )
        for ((key, icon) in expected) {
            val button = buttons.getValue(XlsViewerBundle.message(key))
            assertSame("$key icon", icon, button.icon)
            assertTrue("$key must be icon-only, text was '${button.text}'", button.text.isNullOrEmpty())
            assertEquals("toolbar", button.getClientProperty("JButton.buttonType"))
        }
        panel.dispose()
    }

    private fun buttonsByTooltip(root: Container): Map<String, JButton> {
        val result = HashMap<String, JButton>()
        fun visit(component: Component) {
            if (component is JButton) {
                component.toolTipText?.let { result[it] = component }
            }
            if (component is Container) component.components.forEach(::visit)
        }
        visit(root)
        return result
    }
}
