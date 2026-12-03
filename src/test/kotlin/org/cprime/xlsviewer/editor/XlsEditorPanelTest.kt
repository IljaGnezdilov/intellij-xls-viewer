package org.cprime.xlsviewer.editor

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.JBUI
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.edit.TsvCodec
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createFormattingSample
import org.cprime.xlsviewer.ui.XlsClipboard
import org.cprime.xlsviewer.ui.XlsToolbarButton
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.datatransfer.StringSelection
import java.awt.event.InputEvent
import java.util.Locale
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent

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

    fun testPanelPastesTextFromClipboard() {
        val panel = loadFormattingPanel("paste-text.xls")
        val grid = panel.gridForTests()
        grid.selectCell(4, 0)

        CopyPasteManager.getInstance().setContents(StringSelection("1\t2\r\n3\t4"))
        assertTrue(panel.pasteForTests())

        val sheet = panel.currentSessionForTests()!!.document.sheets.first()
        assertEquals("1", sheet.cell(4, 0)?.text)
        assertEquals("4", sheet.cell(5, 1)?.text)
        assertEquals(CellRange(4, 0, 5, 1), grid.selection)
        assertTrue(panel.isModified)
        panel.dispose()
    }

    fun testPanelPastesBlockWithFormatting() {
        val panel = loadFormattingPanel("paste-block.xls")
        val grid = panel.gridForTests()
        grid.selectCell(2, 2)
        val block = grid.selectionBlock()!!
        val sourceStyleId = block.rows[0][0].styleId
        assertTrue("the sample cell must be formatted", sourceStyleId != 0)
        val sourceFormat = panel.currentSessionForTests()!!.document.sheets.first().styles[sourceStyleId].dataFormat

        XlsClipboard.copy(block, TsvCodec.encode(block.rows.map { row -> row.map { it.text } }))
        grid.selectCell(4, 5)
        assertTrue(panel.pasteForTests())

        val pasted = panel.currentSessionForTests()!!.document.sheets.first().cell(4, 5)!!
        assertEquals(sourceStyleId, pasted.styleId)
        assertEquals(block.rows[0][0].text, pasted.text)

        XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
        assertTrue(panel.saveBlocking())
        val saved = WorkbookParser.open(panel.fileForTests().contentsToByteArray(), Locale.getDefault()).sheets.first()
        val savedCell = saved.cell(4, 5)!!
        assertEquals(block.rows[0][0].text, savedCell.text)
        assertEquals(sourceFormat, saved.styles[savedCell.styleId].dataFormat)
        panel.dispose()
    }

    fun testPanelClearsFormattingOverSelection() {
        val panel = loadFormattingPanel("clear-format.xls")
        val grid = panel.gridForTests()
        grid.selectArea(CellRange(2, 2, 2, 3))
        val session = panel.currentSessionForTests()!!
        val originalStyleId = session.document.sheets.first().cell(2, 2)!!.styleId
        assertTrue(originalStyleId != 0)

        assertTrue(panel.clearFormattingForTests())

        val cleared = session.document.sheets.first().cell(2, 2)!!
        assertEquals(0, cleared.styleId)
        assertEquals("12990", cleared.text)
        assertTrue(panel.isModified)

        panel.undoForTests()
        assertEquals(
            originalStyleId,
            panel.currentSessionForTests()!!.document.sheets.first().cell(2, 2)!!.styleId,
        )
        panel.dispose()
    }

    fun testPanelClearsContentsOverSelection() {
        val panel = loadFormattingPanel("clear-contents.xls")
        val grid = panel.gridForTests()
        grid.selectArea(CellRange(2, 0, 2, 1))
        val session = panel.currentSessionForTests()!!
        val textStyle = session.document.sheets.first().cell(2, 0)!!.styleId

        assertTrue(panel.clearContentsForTests())

        val sheet = session.document.sheets.first()
        assertEquals(CellKind.BLANK, sheet.cell(2, 0)!!.kind)
        assertEquals(textStyle, sheet.cell(2, 0)!!.styleId)
        assertNull(sheet.cell(2, 1))

        panel.undoForTests()
        assertEquals("3", panel.currentSessionForTests()!!.document.sheets.first().cell(2, 1)?.text)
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
            assertTrue("$key must be a flat header button", button is XlsToolbarButton)
            assertSame("$key icon", icon, button.icon)
            assertTrue("$key must be icon-only, text was '${button.text}'", button.text.isNullOrEmpty())
            assertFalse("$key must not paint the LAF background", button.isContentAreaFilled)
            assertFalse("$key must not paint the LAF border", button.isBorderPainted)
            assertNotNull("$key needs a greyed-out icon when disabled", button.disabledIcon)
            assertEquals("$key must be square", button.preferredSize.height, button.preferredSize.width)
        }
        panel.dispose()
    }

    fun testToolbarZoomButtonsAreSquare() {
        val panel = loadFormattingPanel("zoom-buttons.xls")
        val buttons = buttonsByTooltip(panel)
        for (key in listOf("toolbar.zoomIn", "toolbar.zoomOut")) {
            val button = buttons.getValue(XlsViewerBundle.message(key))
            assertTrue("$key must be a flat header button", button is XlsToolbarButton)
            assertEquals("$key must be square", button.preferredSize.height, button.preferredSize.width)
        }
        panel.dispose()
    }

    fun testToolbarWrapsInsteadOfOverlappingTheSheetCombo() {
        val panel = loadFormattingPanel("narrow-header.xls")
        val header = panel.getComponent(0) as JComponent

        header.size = Dimension(JBUI.scale(480), JBUI.scale(200))
        header.doLayout()
        val combo = header.components.filterIsInstance<JComboBox<*>>().first()
        val undo = buttonsByTooltip(header).getValue(XlsViewerBundle.message("toolbar.undo"))
        assertFalse("the actions must not cover the sheet picker", combo.bounds.intersects(undo.bounds))
        assertTrue("the actions must move below the sheet picker", undo.y >= combo.y + combo.height)

        header.size = Dimension(JBUI.scale(1400), JBUI.scale(200))
        header.doLayout()
        assertFalse("the wide header must keep the groups apart", combo.bounds.intersects(undo.bounds))
        assertTrue("the actions must return to the first row", undo.y < combo.y + combo.height)

        panel.dispose()
    }

    fun testGridBindsTheIdeKeymapShortcuts() {
        val panel = loadFormattingPanel("keymap.xls")
        val undoStrokes = KeymapManager.getInstance().activeKeymap
            .getShortcuts(IdeActions.ACTION_UNDO)
            .filterIsInstance<KeyboardShortcut>()
            .map { it.firstKeyStroke }
            .filter { (it.modifiers and (InputEvent.ALT_DOWN_MASK or InputEvent.ALT_GRAPH_DOWN_MASK)) == 0 }
        assertFalse("the test keymap must bind \$Undo", undoStrokes.isEmpty())

        val inputMap = panel.gridForTests().getInputMap(JComponent.WHEN_FOCUSED)
        for (stroke in undoStrokes) {
            assertNotNull("$stroke must undo in the grid", inputMap.get(stroke))
        }
        panel.dispose()
    }

    private fun loadFormattingPanel(name: String): XlsEditorPanel {
        val file = myFixture.tempDirFixture.createFile(name)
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
        return panel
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
