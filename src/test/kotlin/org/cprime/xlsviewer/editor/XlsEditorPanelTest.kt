package org.cprime.xlsviewer.editor

import com.intellij.icons.AllIcons
import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.undo.DocumentReferenceManager
import com.intellij.openapi.command.undo.GlobalUndoableAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.JBUI
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.edit.ClipboardBlock
import org.cprime.xlsviewer.edit.ClipboardCell
import org.cprime.xlsviewer.edit.EditSession
import org.cprime.xlsviewer.edit.TsvCodec
import org.cprime.xlsviewer.edit.WorkbookEdit
import org.cprime.xlsviewer.editor.goto.GotoCellParser
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.model.HeaderSelection.Axis
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createFormattingSample
import org.cprime.xlsviewer.ui.XlsClipboard
import org.cprime.xlsviewer.ui.XlsKeyBindings
import org.cprime.xlsviewer.ui.XlsToolbarButton
import org.cprime.xlsviewer.ui.XlsUndoKeyDispatcher
import org.junit.Assume
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.event.ActionEvent
import java.awt.event.FocusEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.KeyStroke
import kotlin.math.abs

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

    /**
     * Copies a block of the sample, pretends it came from another workbook and pastes it back.
     * The whole path runs: portable styles, the writer, the save and the re-parse.
     */
    fun testPanelPastesBlockFromAnotherWorkbook() {
        val panel = loadFormattingPanel("paste-foreign.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val sheet = session.document.sheets.first()
        val source = sheet.cell(1, 0)!!
        assertTrue("the sample cell must be formatted", source.styleId != 0)
        val expected = sheet.styles[source.styleId]
        assertTrue("the sample cell must be bold", expected.font.bold)

        grid.selectCell(1, 0)
        val block = grid.selectionBlock()!!.copy(workbookId = "another-workbook")
        assertTrue(block.hasStyles)
        XlsClipboard.copy(block, TsvCodec.encode(block.rows.map { row -> row.map { it.text } }))
        grid.selectCell(6, 6)
        assertTrue(panel.pasteForTests())

        val pasted = session.document.sheets.first().cell(6, 6)!!
        assertEquals(source.text, pasted.text)
        assertTrue(expected.sameAppearance(session.document.sheets.first().styles[pasted.styleId]))

        XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
        assertTrue(panel.saveBlocking())

        val saved = WorkbookParser.open(panel.fileForTests().contentsToByteArray(), Locale.US).sheets.first()
        val savedCell = saved.cell(6, 6)!!
        assertEquals(source.text, savedCell.text)
        val savedStyle = saved.styles[savedCell.styleId]
        assertTrue("the pasted formatting reached the file", savedStyle.font.bold)
        assertEquals(expected.fillColor, savedStyle.fillColor)
        assertEquals(expected.hAlign, savedStyle.hAlign)
        panel.dispose()
    }

    /**
     * A clipboard that carries the HTML of another application and no block flavor at all: the
     * paste must go through the HTML reader and restore the formatting.
     */
    fun testPanelPastesHtmlFromAnotherApplication() {
        val panel = loadFormattingPanel("paste-html.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val html = """
            <table><tr>
              <td bgcolor="#FFFF00" align="center" sdval="42.5" sdnum="1033;0;0.00"><b>42.50</b></td>
              <td>text</td>
            </tr></table>
        """.trimIndent()
        val documentFlavor = DataFlavor("text/html;document=all;class=java.lang.String;charset=unicode")
        CopyPasteManager.getInstance().setContents(object : Transferable {
            private val flavors = arrayOf(documentFlavor, DataFlavor.stringFlavor)

            override fun getTransferDataFlavors(): Array<DataFlavor> = flavors.copyOf()

            override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavors.contains(flavor)

            override fun getTransferData(flavor: DataFlavor): Any =
                if (flavor == documentFlavor) html else "42.50\ttext"
        })

        grid.selectCell(6, 0)
        assertTrue(panel.pasteForTests())

        val sheet = session.document.sheets.first()
        val number = sheet.cell(6, 0)!!
        assertEquals(CellKind.NUMBER, number.kind)
        assertEquals(42.5, number.numericValue)
        val style = sheet.styles[number.styleId]
        assertTrue("the fill of the foreign cell is kept", style.fillColor == 0xFFFFFF00.toInt())
        assertTrue("the bold font of the foreign cell is kept", style.font.bold)
        assertEquals("text", sheet.cell(6, 1)!!.text)
        // The grid draws from its own sheet model; it must see the same style table.
        val shown = grid.sheet?.cell(6, 0)!!
        assertTrue("the grid shows the pasted fill", grid.sheet?.styles?.get(shown.styleId)?.fillColor == 0xFFFFFF00.toInt())
        panel.dispose()
    }

    /**
     * The platform clipboard sometimes hands out the data of the system clipboard without a
     * usable HTML flavor. The paste must then fall back to the AWT clipboard instead of silently
     * dropping the formatting.
     */
    fun testPanelFallsBackToTheSystemClipboardForHtml() {
        val panel = loadFormattingPanel("paste-html-fallback.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val html = """<table><tr><td bgcolor="#FFFF00"><b>42</b></td></tr></table>"""
        val documentFlavor = DataFlavor("text/html;document=all;class=java.lang.String;charset=unicode")
        val clipboard = runCatching { Toolkit.getDefaultToolkit().getSystemClipboard() }.getOrNull()
            ?: return
        val previous = runCatching { clipboard.getContents(null) }.getOrNull()

        fun transferable(htmlValue: (() -> Any)?): Transferable = object : Transferable {
            private val flavors = arrayOf(documentFlavor, DataFlavor.stringFlavor)

            override fun getTransferDataFlavors(): Array<DataFlavor> = flavors.copyOf()

            override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavors.contains(flavor)

            override fun getTransferData(flavor: DataFlavor): Any = when {
                flavor == documentFlavor -> htmlValue?.invoke() ?: throw IllegalStateException("clipboard is busy")
                else -> "42"
            }
        }

        try {
            clipboard.setContents(transferable { html }, null)
            // The platform clipboard claims the same text but its HTML flavor cannot be read.
            CopyPasteManager.getInstance().setContents(transferable(null))

            grid.selectCell(6, 0)
            assertTrue(panel.pasteForTests())

            val sheet = session.document.sheets.first()
            val cell = sheet.cell(6, 0)!!
            assertEquals(42.0, cell.numericValue)
            assertTrue("the fallback keeps the fill", sheet.styles[cell.styleId].fillColor == 0xFFFFFF00.toInt())
        } finally {
            if (previous != null) runCatching { clipboard.setContents(previous, null) }
            panel.dispose()
        }
    }

    /**
     * The whole path with the markup LibreOffice really puts on the clipboard, including the
     * CF_HTML header and the `<style>` block in the head.
     */
    fun testPanelPastesTheRealLibreOfficePayload() {
        val panel = loadFormattingPanel("paste-lo-real.xls")
        val grid = panel.gridForTests()
        val html = javaClass.classLoader.getResourceAsStream("clipboard/libreoffice.html")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: return
        val documentFlavor = DataFlavor("text/html;document=all;class=java.lang.String;charset=unicode")
        CopyPasteManager.getInstance().setContents(object : Transferable {
            private val flavors = arrayOf(documentFlavor, DataFlavor.stringFlavor)

            override fun getTransferDataFlavors(): Array<DataFlavor> = flavors.copyOf()

            override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavors.contains(flavor)

            override fun getTransferData(flavor: DataFlavor): Any = if (flavor == documentFlavor) html else "+"
        })

        grid.selectCell(6, 0)
        assertTrue(panel.pasteForTests())

        // What the user sees is the grid, so read the style from the grid's sheet.
        val shown = grid.sheet?.cell(6, 0)!!
        assertEquals("+", shown.text)
        assertEquals("Liberation Serif", grid.sheet?.styles?.get(shown.styleId)?.font?.name)
        panel.dispose()
    }

    /**
     * Two foreign pastes in one session: the merged style table of the first one must not hide
     * the styles registered by the second (the grid draws from its own sheet model).
     */
    fun testPanelPastesTwoForeignRangesInARow() {
        val panel = loadFormattingPanel("paste-two-foreign.xls")
        val grid = panel.gridForTests()
        val documentFlavor = DataFlavor("text/html;document=all;class=java.lang.String;charset=unicode")

        fun copyFixture(name: String, text: String): Boolean {
            val html = javaClass.classLoader.getResourceAsStream("clipboard/$name")
                ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return false
            CopyPasteManager.getInstance().setContents(object : Transferable {
                private val flavors = arrayOf(documentFlavor, DataFlavor.stringFlavor)

                override fun getTransferDataFlavors(): Array<DataFlavor> = flavors.copyOf()

                override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavors.contains(flavor)

                override fun getTransferData(flavor: DataFlavor): Any = if (flavor == documentFlavor) html else text
            })
            return true
        }

        if (!copyFixture("libreoffice.html", "+")) return
        grid.selectCell(6, 0)
        assertTrue(panel.pasteForTests())

        if (!copyFixture("excel.html", "286 038")) return
        grid.selectCell(10, 0)
        assertTrue(panel.pasteForTests())

        val shown = grid.sheet!!
        val libreOffice = shown.cell(6, 0)!!
        assertEquals("Liberation Serif", shown.styles[libreOffice.styleId].font.name)
        val excel = shown.cell(10, 0)!!
        val excelStyle = shown.styles[excel.styleId]
        assertEquals(
            "the second foreign paste keeps the fill of its own payload",
            0xFFFF8080.toInt(),
            excelStyle.fillColor,
        )
        assertTrue("and its borders", excelStyle.borders.visible)
        panel.dispose()
    }

    fun testPanelPastesValuesOnlyAndFormattingOnly() {
        val panel = loadFormattingPanel("paste-modes.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val source = session.document.sheets.first().cell(1, 0)!!
        assertTrue(session.document.sheets.first().styles[source.styleId].font.bold)

        grid.selectCell(1, 0)
        val block = grid.selectionBlock()!!.copy(workbookId = "another-workbook")
        XlsClipboard.copy(block, TsvCodec.encode(block.rows.map { row -> row.map { it.text } }))

        // values only: the target keeps its own (plain) style
        grid.selectCell(20, 0)
        assertTrue(panel.pasteValuesForTests())
        val values = session.document.sheets.first().cell(20, 0)!!
        assertEquals(source.text, values.text)
        assertEquals(0, values.styleId)

        // formatting only: the target keeps its own value, but not its style
        assertTrue(panel.editCellForTests(21, 0, "target"))
        grid.selectCell(21, 0)
        assertTrue(panel.pasteFormatForTests())
        val formatted = session.document.sheets.first().cell(21, 0)!!
        assertEquals("target", formatted.text)
        assertTrue(session.document.sheets.first().styles[formatted.styleId].font.bold)
        panel.dispose()
    }

    fun testPanelPublishesRtfOnlyWhenTheSettingIsOn() {
        val settings = XlsViewerSettings.getInstance().state
        val previous = settings.rtfClipboard
        val rtfFlavor = DataFlavor("text/rtf;class=java.io.InputStream")
        val htmlDocumentFlavor = DataFlavor("text/html;document=all;class=java.lang.String;charset=unicode")
        try {
            val panel = loadFormattingPanel("clipboard-rtf.xls")
            val grid = panel.gridForTests()
            grid.selectCell(1, 0)
            val block = grid.selectionBlock()!!
            val text = TsvCodec.encode(block.rows.map { row -> row.map { it.text } })

            settings.rtfClipboard = false
            XlsClipboard.copy(block, text)
            val without = CopyPasteManager.getInstance().contents!!
            assertFalse("RTF must stay off by default", without.isDataFlavorSupported(rtfFlavor))
            assertTrue("the Windows HTML payload is always published", without.isDataFlavorSupported(htmlDocumentFlavor))

            settings.rtfClipboard = true
            XlsClipboard.copy(block, text)
            val with = CopyPasteManager.getInstance().contents!!
            assertTrue("the RTF flavor appears when enabled", with.isDataFlavorSupported(rtfFlavor))
            val rtf = String(
                (with.getTransferData(rtfFlavor) as java.io.InputStream).use { it.readBytes() },
                Charsets.UTF_8,
            )
            assertTrue("the RTF payload is a table", rtf.startsWith("{\\rtf1") && rtf.contains("\\cellx"))
            panel.dispose()
        } finally {
            settings.rtfClipboard = previous
        }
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

    fun testPanelWritesTheSpareRowAndSavesIt() {
        val panel = loadFormattingPanel("spare-row.xls")
        val grid = panel.gridForTests()
        val before = grid.sheet!!
        val row = before.rowCount - 1
        assertTrue("the editor must keep a spare row", before.hasTrailingBlankRow)

        assertTrue(panel.editCellForTests(row, 0, "below the data"))

        val grown = grid.sheet!!
        assertEquals("the spare row moved one position down", before.rowCount + 1, grown.rowCount)
        assertEquals("below the data", grown.cell(row, 0)?.text)
        assertTrue(grown.hasTrailingBlankRow)

        XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
        assertTrue(panel.saveBlocking())

        val saved = WorkbookParser.open(panel.fileForTests().contentsToByteArray(), Locale.US).sheets.first()
        assertEquals("below the data", saved.cell(row, 0)?.text)
        assertEquals("the saved sheet ends at the new row", row + 1, saved.usedRows)
        panel.dispose()
    }

    fun testPanelPastesIntoTheSpareRow() {
        val panel = loadFormattingPanel("paste-spare-row.xls")
        val grid = panel.gridForTests()
        val before = grid.sheet!!
        val row = before.rowCount - 1
        grid.selectCell(row, 0)

        CopyPasteManager.getInstance().setContents(StringSelection("a\tb\r\nc\td"))
        assertTrue(panel.pasteForTests())

        val after = grid.sheet!!
        assertEquals("a", after.cell(row, 0)?.text)
        assertEquals("d", after.cell(row + 1, 1)?.text)
        assertEquals(CellRange(row, 0, row + 1, 1), grid.selection)
        assertTrue("the paste must grow the sheet", after.rowCount > before.rowCount)
        assertTrue("the spare row moved below the pasted block", after.hasTrailingBlankRow)
        panel.dispose()
    }

    fun testPanelUndoesTheSpareRowEdit() {
        val panel = loadFormattingPanel("undo-spare-row.xls")
        val grid = panel.gridForTests()
        val before = grid.sheet!!.rowCount
        assertTrue(panel.editCellForTests(before - 1, 0, "temporary"))
        assertEquals("the row must be added first", before + 1, grid.sheet!!.rowCount)

        panel.undoForTests()

        assertEquals("undo removes the added row again", before, grid.sheet!!.rowCount)
        assertTrue(grid.sheet!!.hasTrailingBlankRow)
        panel.dispose()
    }

    fun testPanelClearContentsRemovesTheAddedRow() {
        val panel = loadFormattingPanel("clear-spare-row.xls")
        val grid = panel.gridForTests()
        val before = grid.sheet!!.rowCount
        assertTrue(panel.editCellForTests(before - 1, 0, "temporary"))
        assertEquals("the row must be added first", before + 1, grid.sheet!!.rowCount)

        grid.selectCell(before - 1, 0)
        assertTrue(panel.clearContentsForTests())

        assertEquals("clearing the value removes the added row", before, grid.sheet!!.rowCount)
        panel.dispose()
    }

    fun testPanelMarksTheSpareRowAndColumn() {
        val panel = loadFormattingPanel("spare-marker.xls")
        val grid = panel.gridForTests()
        val sheet = grid.sheet!!

        assertEquals("+", grid.rowHeaderLabel(sheet.rowCount - 1))
        assertEquals("+", grid.columnHeaderLabel(sheet.colCount - 1))
        assertEquals("the panel passes the .xls row limit", 65_536, grid.spareTailMaxRows)
        assertEquals("the panel passes the .xls column limit", 256, grid.spareTailMaxCols)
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
            "toolbar.search" to AllIcons.Actions.Find,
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
        val header = panel.toolbarForTests()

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

    fun testSheetTabsAreWiredForAddingRenamingAndDeleting() {
        val panel = loadFormattingPanel("sheet-tabs.xls")
        val tabs = panel.tabsForTests()
        assertNotNull("the + tab must be wired", tabs.onAddSheet)
        assertNotNull("tabs must open a context menu", tabs.onPopup)
        assertNotNull("tabs must accept a typed name", tabs.onRenameCommitted)
        assertTrue("a writable workbook allows sheet editing", tabs.editingEnabled)

        tabs.size = Dimension(JBUI.scale(420), tabs.preferredSize.height)
        assertNotNull("the + tab follows the sheets", tabs.addTabBoundsForTests())
        assertNotNull(tabs.tabBoundsForTests(0))

        tabs.beginRename(0)
        assertTrue(tabs.isRenaming)
        tabs.cancelRename()
        panel.dispose()
    }

    fun testReadOnlyWorkbookDoesNotOfferSheetEditing() {
        val file = myFixture.tempDirFixture.createFile("readonly-tabs.xls")
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(createFormattingSample())
            file.isWritable = false
        }
        val panel = XlsEditorPanel(project, file)
        PlatformTestUtil.waitWithEventsDispatching(
            { "the workbook was not loaded" },
            { panel.currentSessionForTests() != null },
            10,
            null,
        )
        assertFalse("a read-only workbook must not offer sheet editing", panel.tabsForTests().editingEnabled)
        panel.dispose()
    }

    fun testRenameSheetPersistsThroughThePanel() {
        val panel = loadFormattingPanel("panel-rename.xls")
        XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
        val originalName = panel.currentSessionForTests()!!.document.sheets.first().name

        assertTrue(panel.renameSheetForTests(0, "Отчёты"))
        PlatformTestUtil.waitWithEventsDispatching(
            { "the sheet was not renamed" },
            { panel.currentSessionForTests()?.document?.sheets?.first()?.name == "Отчёты" },
            30,
            null,
        )
        assertTrue("the rename must mark the workbook as modified", panel.isModified)
        assertTrue(panel.saveBlocking())

        val saved = WorkbookParser.open(panel.fileForTests().contentsToByteArray(), Locale.US)
        assertEquals("Отчёты", saved.sheets.first().name)
        assertTrue("the content must survive", saved.sheets.first().cell(0, 0)?.text?.isNotEmpty() == true)
        assertTrue(originalName != "Отчёты")
        panel.dispose()
    }

    fun testAddSheetThroughThePanel() {
        val panel = loadFormattingPanel("panel-add.xls")
        XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
        val before = panel.currentSessionForTests()!!.document.sheets.size

        panel.addSheetForTests()
        PlatformTestUtil.waitWithEventsDispatching(
            { "the sheet was not added" },
            { panel.currentSessionForTests()?.document?.sheets?.size == before + 1 },
            30,
            null,
        )
        val added = panel.currentSessionForTests()!!.document.sheets.last()
        assertEquals("the new sheet must be empty", 0, added.usedRows)
        assertEquals("the new sheet must be selected", added.index, panel.gridForTests().sheet?.index)
        assertTrue("the new sheet must start renaming", panel.tabsForTests().isRenaming)
        panel.tabsForTests().cancelRename()
        panel.dispose()
    }

    fun testDeleteSheetThroughThePanel() {
        val panel = loadFormattingPanel("panel-delete.xls")
        XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
        val count = panel.currentSessionForTests()!!.document.sheets.size
        val remaining = panel.currentSessionForTests()!!.document.sheets[1].name

        panel.deleteSheetForTests(0)
        PlatformTestUtil.waitWithEventsDispatching(
            { "the sheet was not deleted" },
            { panel.currentSessionForTests()?.document?.sheets?.size == count - 1 },
            30,
            null,
        )
        assertEquals("the next sheet must be selected", 0, panel.gridForTests().sheet?.index)
        assertEquals("the next sheet must be shown", remaining, panel.gridForTests().sheet?.name)
        assertTrue(panel.saveBlocking())

        val saved = WorkbookParser.open(panel.fileForTests().contentsToByteArray(), Locale.US)
        assertEquals(count - 1, saved.sheets.size)
        assertTrue(saved.sheets.none { it.name == "Форматирование" })
        panel.dispose()
    }

    fun testUndoRestoresADeletedSheetAndItsTab() {
        val panel = loadFormattingPanel("panel-undo-sheet.xls")
        XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
        val document = panel.currentSessionForTests()!!.document
        val count = document.sheets.size
        val name = document.sheets.first().name

        panel.deleteSheetForTests(0)
        PlatformTestUtil.waitWithEventsDispatching(
            { "the sheet was not deleted" },
            { panel.currentSessionForTests()?.document?.sheets?.size == count - 1 },
            30,
            null,
        )
        assertEquals(count - 1, panel.tabsForTests().sheets.size)

        panel.undoForTests()
        PlatformTestUtil.waitWithEventsDispatching(
            { "the sheet was not restored" },
            { panel.currentSessionForTests()?.document?.sheets?.size == count },
            30,
            null,
        )
        assertEquals(name, panel.currentSessionForTests()!!.document.sheets.first().name)
        assertEquals("the tab strip must be rebuilt by the undo", count, panel.tabsForTests().sheets.size)
        assertFalse(panel.isModified)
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

    fun testGridUndoIsNotTakenByAnIdeGlobalUndo() {
        val panel = loadFormattingPanel("global-undo.xls")
        val grid = panel.gridForTests()
        val deleted = myFixture.tempDirFixture.createFile("deleted.txt")
        CommandProcessor.getInstance().executeCommand(project, {
            val ref = DocumentReferenceManager.getInstance().create(deleted)
            UndoManager.getInstance(project).undoableActionPerformed(object : GlobalUndoableAction(ref) {
                override fun undo() {}
                override fun redo() {}
            })
        }, "Delete", null)
        ApplicationManager.getApplication().runWriteAction {
            assertTrue(
                "the IDE must have a global undo pending",
                UndoManager.getInstance(project).isUndoAvailable(null),
            )
        }

        val before = panel.currentSessionForTests()!!.document.sheets.first().cell(0, 0)?.text
        assertTrue(panel.editCellForTests(0, 0, "changed"))
        assertTrue(
            "the edit must change the cell",
            panel.currentSessionForTests()!!.document.sheets.first().cell(0, 0)?.text != before,
        )

        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))
        assertTrue(
            XlsUndoKeyDispatcher().dispatch(
                KeyEvent(
                    grid,
                    KeyEvent.KEY_PRESSED,
                    System.currentTimeMillis(),
                    InputEvent.CTRL_DOWN_MASK,
                    KeyEvent.VK_Z,
                    KeyEvent.CHAR_UNDEFINED,
                ),
            ),
        )
        assertEquals(before, panel.currentSessionForTests()!!.document.sheets.first().cell(0, 0)?.text)
        assertFalse(panel.isModified)
        panel.dispose()
    }

    /**
     * Drives the undo keystroke through the real event queue instead of calling
     * `XlsUndoKeyDispatcher.dispatch` directly, proving the extension point registration
     * consumes the key and leaves the IDE global undo untouched.
     */
    fun testGridUndoKeyThroughRealIdeEventQueue() {
        val queue = Toolkit.getDefaultToolkit().systemEventQueue
        Assume.assumeTrue(
            "the test AWT event queue must be an IdeEventQueue (was ${queue.javaClass.name})",
            queue is IdeEventQueue,
        )
        val ideQueue = queue as IdeEventQueue
        val panel = loadFormattingPanel("queue-undo.xls")
        val grid = panel.gridForTests()
        val deleted = myFixture.tempDirFixture.createFile("deleted-queue.txt")
        CommandProcessor.getInstance().executeCommand(project, {
            val ref = DocumentReferenceManager.getInstance().create(deleted)
            UndoManager.getInstance(project).undoableActionPerformed(object : GlobalUndoableAction(ref) {
                override fun undo() {}
                override fun redo() {}
            })
        }, "Delete", null)
        ApplicationManager.getApplication().runWriteAction {
            assertTrue(
                "the IDE must have a global undo pending",
                UndoManager.getInstance(project).isUndoAvailable(null),
            )
        }

        val before = panel.currentSessionForTests()!!.document.sheets.first().cell(0, 0)?.text
        assertTrue(panel.editCellForTests(0, 0, "changed"))
        assertTrue(
            "the edit must change the cell",
            panel.currentSessionForTests()!!.document.sheets.first().cell(0, 0)?.text != before,
        )

        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))
        val savedUndo = grid.onUndo
        var undoCalls = 0
        grid.onUndo = { undoCalls++; savedUndo?.invoke() }
        val event = KeyEvent(
            grid,
            KeyEvent.KEY_PRESSED,
            System.currentTimeMillis(),
            InputEvent.CTRL_DOWN_MASK,
            KeyEvent.VK_Z,
            KeyEvent.CHAR_UNDEFINED,
        )
        runInEdtAndWait { ideQueue.dispatchEvent(event) }

        assertEquals(before, panel.currentSessionForTests()!!.document.sheets.first().cell(0, 0)?.text)
        assertFalse(panel.isModified)
        ApplicationManager.getApplication().runWriteAction {
            assertTrue(
                "the grid undo must leave the IDE global undo untouched",
                UndoManager.getInstance(project).isUndoAvailable(null),
            )
        }
        assertEquals("the event must trigger exactly one undo", 1, undoCalls)
        panel.dispose()
    }

    /**
     * Live-IDE regression: the platform hands the key event of Ctrl+Z with the frame as its
     * component even while the grid holds the focus (routing to the focused component happens
     * after the custom dispatchers ran). The dispatcher must resolve the grid through the focus
     * owner chain instead of `e.component`, and leave the IDE global undo untouched. The focus
     * owner is injected through the internal seam, so the case is pinned deterministically
     * without depending on the real AWT focus of the test harness.
     */
    fun testGridUndoResolvesThroughFocusOwnerWithNonGridEventComponent() {
        val panel = loadFormattingPanel("focus-undo.xls")
        val grid = panel.gridForTests()
        val deleted = myFixture.tempDirFixture.createFile("deleted-focus.txt")
        CommandProcessor.getInstance().executeCommand(project, {
            val ref = DocumentReferenceManager.getInstance().create(deleted)
            UndoManager.getInstance(project).undoableActionPerformed(object : GlobalUndoableAction(ref) {
                override fun undo() {}
                override fun redo() {}
            })
        }, "Delete", null)
        ApplicationManager.getApplication().runWriteAction {
            assertTrue(
                "the IDE must have a global undo pending",
                UndoManager.getInstance(project).isUndoAvailable(null),
            )
        }

        val before = panel.currentSessionForTests()!!.document.sheets.first().cell(0, 0)?.text
        assertTrue(panel.editCellForTests(0, 0, "changed"))
        val edited = panel.currentSessionForTests()!!.document.sheets.first().cell(0, 0)?.text
        assertTrue("the edit must change the cell", edited != before)
        grid.installKeyBindings(XlsKeyBindings.forMenuMask(InputEvent.CTRL_DOWN_MASK))

        // The panel is an ancestor of the grid, like the frame in the live IDE.
        val consumed = XlsUndoKeyDispatcher().dispatchWithFocusOwner(
            KeyEvent(
                panel,
                KeyEvent.KEY_PRESSED,
                System.currentTimeMillis(),
                InputEvent.CTRL_DOWN_MASK,
                KeyEvent.VK_Z,
                KeyEvent.CHAR_UNDEFINED,
            ),
            grid,
        )

        assertTrue("the focus owner chain must resolve the grid", consumed)
        assertEquals(before, panel.currentSessionForTests()!!.document.sheets.first().cell(0, 0)?.text)
        assertFalse(panel.isModified)
        ApplicationManager.getApplication().runWriteAction {
            assertTrue(
                "the grid undo must leave the IDE global undo untouched",
                UndoManager.getInstance(project).isUndoAvailable(null),
            )
        }
        panel.dispose()
    }

    fun testSearchButtonAndFindShortcutOpenTheBar() {
        val panel = loadFormattingPanel("search-open.xls")
        val bar = panel.searchBarForTests()
        assertFalse("the bar must start hidden", bar.isVisible)

        val button = buttonsByTooltip(panel)[XlsViewerBundle.message("toolbar.search")]
        assertNotNull("the toolbar must carry the Find button", button)
        assertTrue("Find must be a flat header button", button is XlsToolbarButton)
        button!!.doClick()
        assertTrue("the toolbar Find must open the bar", bar.isVisible)
        val activeText = panel.gridForTests().activeCellModel()?.text
        assertEquals("an occupied active cell prefills the query", activeText, panel.searchQueryForTests())
        assertEquals("the prefilled query must match its own cell", 1, panel.searchCountForTests())
        assertEquals(0, panel.currentSearchForTests())

        // A bar that is already open keeps the typed query when it is opened again.
        bar.setQuery("Монитор")
        panel.openSearchForTests()
        assertEquals("Монитор", panel.searchQueryForTests())

        // An empty active cell does not overwrite the query either.
        panel.closeSearchForTests()
        panel.gridForTests().selectCell(11, 0)
        assertNull(panel.gridForTests().activeCellModel())
        panel.openSearchForTests()
        assertEquals("Монитор", panel.searchQueryForTests())
        assertEquals(1, panel.searchCountForTests())
        assertEquals("the search jumps to the first match", 3, panel.gridForTests().activeRow)

        // The IDE find stroke opens the bar through the panel action.
        panel.closeSearchForTests()
        val findStrokes = KeymapManager.getInstance().activeKeymap
            .getShortcuts(IdeActions.ACTION_FIND)
            .filterIsInstance<KeyboardShortcut>()
            .map { it.firstKeyStroke }
            .filter { (it.modifiers and (InputEvent.ALT_DOWN_MASK or InputEvent.ALT_GRAPH_DOWN_MASK)) == 0 }
        assertFalse("the test keymap must bind Find", findStrokes.isEmpty())
        val inputMap = panel.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        for (stroke in findStrokes) {
            assertEquals("$stroke must open the search", "xls-open-search", inputMap.get(stroke))
        }
        val action = panel.actionMap[inputMap[findStrokes.first()]]
        assertNotNull(action)
        action!!.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "find"))
        assertTrue("the find stroke must open the bar", bar.isVisible)
        panel.dispose()
    }

    fun testSearchMatchCaseToggle() {
        val panel = loadFormattingPanel("search-case.xls")
        val bar = panel.searchBarForTests()
        panel.openSearchForTests()
        bar.queryField.text = "товар"
        assertEquals("the case-insensitive search finds the Товар header", 1, panel.searchCountForTests())
        assertEquals("typing jumps to the match", 1, panel.gridForTests().activeRow)

        bar.matchCase = true
        assertEquals("no cell contains the lowercase 'товар'", 0, panel.searchCountForTests())
        assertEquals(-1, panel.currentSearchForTests())
        assertTrue(panel.gridForTests().searchMatches.isEmpty())

        bar.matchCase = false
        assertEquals(1, panel.searchCountForTests())
        panel.dispose()
    }

    fun testSearchWholeBookCoversHiddenSheetsAndNavigates() {
        val panel = loadFormattingPanel("search-book.xls")
        val bar = panel.searchBarForTests()
        panel.openSearchForTests()
        bar.queryField.text = "Excel"
        assertEquals("the scoped search must not see the hidden sheet", 0, panel.searchCountForTests())

        bar.entireBook = true
        assertEquals(1, panel.searchCountForTests())
        assertEquals("the jump selects the hidden sheet", 2, panel.gridForTests().sheet?.index)
        assertEquals(0, panel.gridForTests().activeRow)

        // Two hits on two sheets: the navigation cycles between them.
        bar.queryField.text = "лист"
        assertEquals(2, panel.searchCountForTests())
        assertEquals("the cursor on the hidden sheet anchors the last hit", 1, panel.currentSearchForTests())
        bar.prevButton.doClick()
        assertEquals(0, panel.currentSearchForTests())
        assertEquals(1, panel.gridForTests().sheet?.index)
        assertEquals(0, panel.gridForTests().activeRow)
        bar.nextButton.doClick()
        assertEquals(1, panel.currentSearchForTests())
        assertEquals(2, panel.gridForTests().sheet?.index)

        // A scoped search follows the shown sheet.
        bar.entireBook = false
        assertEquals("sheet 2 also holds 'лист'", 1, panel.searchCountForTests())
        bar.queryField.text = "пояснения"
        assertEquals(0, panel.searchCountForTests())
        panel.tabsForTests().onSelect?.invoke(1)
        assertEquals("the scoped search re-runs on the newly shown sheet", 1, panel.searchCountForTests())
        assertEquals(1, panel.gridForTests().sheet?.index)
        panel.dispose()
    }

    fun testSearchCloseRemovesTheMarksAndTheEscapeBinding() {
        val panel = loadFormattingPanel("search-close.xls")
        val bar = panel.searchBarForTests()
        panel.openSearchForTests()
        bar.queryField.text = "товар"
        assertTrue(panel.gridForTests().searchMatches.isNotEmpty())
        assertEquals(0, panel.currentSearchForTests())

        val escStroke = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0)
        val inputMap = panel.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        assertEquals("Esc must close the open bar", "xls-search-close", inputMap.get(escStroke))
        val action = panel.actionMap[inputMap[escStroke]]
        assertNotNull(action)
        action!!.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "close"))

        assertFalse("the close must hide the bar", bar.isVisible)
        assertTrue("the close must drop the marks", panel.gridForTests().searchMatches.isEmpty())
        assertNull(panel.gridForTests().currentSearchMatch)
        assertEquals(-1, panel.searchCountForTests())
        assertNull("Esc must be unbound after the close", inputMap.get(escStroke))
        panel.closeSearchForTests()
        panel.dispose()
    }

    fun testExternalWriteResetsTheSearch() {
        val file = myFixture.tempDirFixture.createFile("search-external.xls")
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
        val bar = panel.searchBarForTests()
        panel.openSearchForTests()
        bar.queryField.text = "товар"
        assertEquals(1, panel.searchCountForTests())

        // A plain VFS write without the notifier, like a revert in the Local Changes window.
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(simpleWorkbook("the rewritten workbook"))
        }
        PlatformTestUtil.waitWithEventsDispatching(
            { "the viewer did not re-read the file" },
            {
                panel.currentSessionForTests()?.document?.sheets?.firstOrNull()?.cell(0, 0)?.text ==
                    "the rewritten workbook"
            },
            30,
            null,
        )
        assertFalse("the reload must hide the bar", bar.isVisible)
        assertTrue("the reload must drop the marks", panel.gridForTests().searchMatches.isEmpty())
        assertEquals(-1, panel.searchCountForTests())
        panel.dispose()
    }

    fun testCellEditRecomputesTheSearchWithoutMovingTheSelection() {
        val panel = loadFormattingPanel("search-edit.xls")
        val bar = panel.searchBarForTests()
        panel.openSearchForTests()
        bar.queryField.text = "товар"
        assertEquals(1, panel.searchCountForTests())
        assertEquals("typing jumps to the match", 1, panel.gridForTests().activeRow)

        assertTrue(panel.editCellForTests(1, 0, "Изделие"))
        assertEquals("the edited cell must leave no match", 0, panel.searchCountForTests())
        assertEquals("the recompute must not move the selection", 1, panel.gridForTests().activeRow)

        panel.undoForTests()
        assertEquals("undo must bring the match back", 1, panel.searchCountForTests())
        assertEquals(1, panel.gridForTests().activeRow)
        panel.dispose()
    }

    fun testARecomputeKeepsTheCurrentMatchWhenAnEarlierOneDisappears() {
        val panel = loadFormattingPanel("search-keep.xls")
        val bar = panel.searchBarForTests()
        panel.openSearchForTests()
        bar.queryField.text = "Logitech"
        assertEquals(3, panel.searchCountForTests())

        // Walk to the middle match (the Logitech cell in row 5).
        bar.nextButton.doClick()
        assertEquals(1, panel.currentSearchForTests())
        assertEquals(5, panel.gridForTests().activeRow)

        // An edit removes the match BEFORE the current one. Reading the old index against the
        // new array would keep whatever sits at that index now - an unrelated hit - instead of
        // the match the selection is still on.
        assertTrue(panel.editCellForTests(4, 0, "Клавиатура"))
        assertEquals(2, panel.searchCountForTests())
        assertEquals(
            "the current match must stay on the cell that survived",
            0,
            panel.currentSearchForTests(),
        )
        assertEquals("the recompute must not move the selection", 5, panel.gridForTests().activeRow)
        panel.dispose()
    }

    fun testANewQueryCancelsTheBackgroundSearchAndItsResults() {
        val panel = loadFormattingPanel("search-bg.xls")
        // Every search goes through the background path without a huge fixture.
        panel.backgroundSearchThreshold = 1L
        val bar = panel.searchBarForTests()
        panel.openSearchForTests() // starts a background search for the prefilled title
        bar.queryField.text = "пояснения" // a newer generation replaces it before it can apply

        val notFound = XlsViewerBundle.message("search.notFound")
        PlatformTestUtil.waitWithEventsDispatching(
            { "the replacement background search did not finish" },
            { bar.counterLabel.text == notFound },
            30,
            null,
        )
        assertEquals(
            "the stale result of the first query must never be applied",
            "пояснения",
            panel.searchQueryForTests(),
        )
        assertEquals(
            "the only match of the new query sits on another sheet",
            0,
            panel.searchCountForTests(),
        )
        assertTrue("the stale marks must be gone", panel.gridForTests().searchMatches.isEmpty())
        panel.dispose()
    }

    fun testSearchNextAndPreviousKeysAreBoundOnlyWhileTheBarIsOpen() {
        val panel = loadFormattingPanel("search-next.xls")
        val bar = panel.searchBarForTests()
        val inputMap = panel.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        val bindings = XlsKeyBindings.fromPlatform()
        val nextStroke = bindings.findNext.first()
        val previousStroke = bindings.findPrevious.first()
        assertNull("the find next stroke must stay free while the bar is closed", inputMap.get(nextStroke))
        assertNull(
            "the find previous stroke must stay free while the bar is closed",
            inputMap.get(previousStroke),
        )

        panel.openSearchForTests()
        bar.queryField.text = "Logitech"
        assertEquals(3, panel.searchCountForTests())
        assertEquals(0, panel.currentSearchForTests())
        assertEquals("xls-search-next", inputMap.get(nextStroke))
        assertEquals("xls-search-previous", inputMap.get(previousStroke))

        val nextAction = panel.actionMap[inputMap[nextStroke]]
        assertNotNull(nextAction)
        nextAction!!.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "next"))
        assertEquals(1, panel.currentSearchForTests())
        assertEquals(5, panel.gridForTests().activeRow)

        val previousAction = panel.actionMap[inputMap[previousStroke]]
        assertNotNull(previousAction)
        previousAction!!.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "previous"))
        assertEquals(0, panel.currentSearchForTests())
        assertEquals(4, panel.gridForTests().activeRow)

        panel.closeSearchForTests()
        assertNull("closing the bar unbinds find next", inputMap.get(nextStroke))
        assertNull("closing the bar unbinds find previous", inputMap.get(previousStroke))

        panel.openSearchForTests()
        assertEquals("reopening the bar restores find next", "xls-search-next", inputMap.get(nextStroke))
        assertEquals(
            "reopening the bar restores find previous",
            "xls-search-previous",
            inputMap.get(previousStroke),
        )
        panel.closeSearchForTests()
        panel.dispose()
    }

    fun testSearchNextAndPreviousKeysDoNotFireWhileACellIsBeingEdited() {
        // A distinct file name: the last viewed position is persisted per file path, and a
        // re-used fixture name would leak the caret of a previous test into this load.
        val panel = loadFormattingPanel("search-edit-guard.xls")
        val grid = panel.gridForTests()
        panel.openSearchForTests()
        panel.searchBarForTests().queryField.text = "Logitech"
        assertEquals(3, panel.searchCountForTests())
        assertEquals(0, panel.currentSearchForTests())
        assertEquals("the search must land on the first match", 4, grid.activeRow)

        val inputMap = panel.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        val bindings = XlsKeyBindings.fromPlatform()
        val nextAction = panel.actionMap[inputMap[bindings.findNext.first()]]
        val previousAction = panel.actionMap[inputMap[bindings.findPrevious.first()]]
        assertNotNull(nextAction)
        assertNotNull(previousAction)

        grid.beginEdit(grid.activeRow, grid.activeCol)
        assertTrue("the cell editor must be open for the guard", grid.isEditing)

        nextAction!!.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "next"))
        previousAction!!.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "previous"))
        assertEquals(
            "find next must not move while a cell is being edited",
            0,
            panel.currentSearchForTests(),
        )
        assertEquals("find previous must not move either", 4, grid.activeRow)

        grid.cancelEdit()
        assertFalse(grid.isEditing)
        nextAction.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "next"))
        assertEquals("the editing guard was the only barrier", 1, panel.currentSearchForTests())
        assertEquals(5, grid.activeRow)

        panel.closeSearchForTests()
        panel.dispose()
    }

    fun testDisposeWithTheSearchOpenDoesNotThrow() {
        val panel = loadFormattingPanel("search-dispose.xls")
        panel.openSearchForTests()
        panel.searchBarForTests().queryField.text = "товар"
        assertEquals(1, panel.searchCountForTests())
        panel.dispose()
    }

    fun testGotoCellShortcutIsBoundOnTheWholeEditor() {
        val panel = loadFormattingPanel("goto-shortcut.xls")
        val field = panel.gotoFieldForTests()
        assertFalse(field.isVisible)

        val bindings = XlsKeyBindings.fromPlatform()
        assertFalse("the test keymap must provide a goto stroke", bindings.gotoCell.isEmpty())
        val inputMap = panel.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        for (stroke in bindings.gotoCell) {
            assertEquals("$stroke must open the goto field", "xls-open-goto", inputMap.get(stroke))
        }
        val action = panel.actionMap[inputMap[bindings.gotoCell.first()]]
        assertNotNull(action)
        action!!.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "goto"))
        assertTrue("the goto stroke must show the field", field.isVisible)
        panel.dispose()
    }

    fun testGotoFieldDoesNotCloseWhileTheGridLosesFocusToIt() {
        val panel = loadFormattingPanel("goto-focus.xls")
        val grid = panel.gridForTests()
        val field = panel.gotoFieldForTests()
        panel.openGotoForTests()
        assertTrue("the field must open", field.isVisible)

        // Opening the field moves the focus from the grid to the input: the grid gets a
        // focusLost whose opposite component is inside the field, and that must not close it.
        assertTrue("the grid must carry the goto focus listener", grid.focusListeners.isNotEmpty())
        for (listener in grid.focusListeners) {
            listener.focusLost(FocusEvent(grid, FocusEvent.FOCUS_LOST, false, field.inputField))
        }
        assertTrue("focus moving from the grid into the field must keep it open", field.isVisible)

        // A focusLost without an opposite component leaves the field subtree as well.
        for (listener in grid.focusListeners) {
            listener.focusLost(FocusEvent(grid, FocusEvent.FOCUS_LOST, false, null))
        }
        assertFalse("focus lost to nowhere must close the field", field.isVisible)

        // A click outside moves the focus from the input to the grid: the field closes.
        panel.openGotoForTests()
        assertTrue(field.isVisible)
        assertTrue("the input must carry the goto focus listener", field.inputField.focusListeners.isNotEmpty())
        for (listener in field.inputField.focusListeners) {
            listener.focusLost(FocusEvent(field.inputField, FocusEvent.FOCUS_LOST, false, grid))
        }
        assertFalse("focus leaving the field must close it", field.isVisible)

        // A move inside the field subtree (wrapper or child) keeps it open.
        panel.openGotoForTests()
        assertTrue(field.isVisible)
        for (listener in field.inputField.focusListeners) {
            listener.focusLost(FocusEvent(field.inputField, FocusEvent.FOCUS_LOST, false, field))
        }
        assertTrue("focus moving inside the field subtree must keep it open", field.isVisible)
        panel.dispose()
    }

    fun testGotoFieldPrefillsTheActiveCellAddress() {
        val panel = loadFormattingPanel("goto-prefill.xls")
        val grid = panel.gridForTests()
        grid.selectCell(4, 2)
        panel.openGotoForTests()
        val field = panel.gotoFieldForTests()
        assertTrue(field.isVisible)
        val expected = GotoCellParser.format(grid.sheet!!.name, 4, 2)
        assertEquals(expected, field.text)
        assertEquals(field.text, field.inputField.selectedText)
        panel.dispose()
    }

    fun testGotoReopenKeepsTheTypedText() {
        val panel = loadFormattingPanel("goto-reopen.xls")
        val field = panel.gotoFieldForTests()
        panel.openGotoForTests()
        field.setText("[zzz]")
        panel.openGotoForTests()
        assertTrue(field.isVisible)
        assertEquals("a reopen must not overwrite the typed text", "[zzz]", field.text)
        panel.dispose()
    }

    fun testGotoSubmitMovesTheSelectionAndHidesTheField() {
        val panel = loadFormattingPanel("goto-submit.xls")
        val grid = panel.gridForTests()
        val field = panel.gotoFieldForTests()
        val sheetIndex = grid.sheet!!.index
        panel.openGotoForTests()
        field.setText("D10")
        assertTrue(panel.submitGotoForTests())
        assertFalse("a valid address hides the field", field.isVisible)
        assertEquals(9, grid.activeRow)
        assertEquals(3, grid.activeCol)
        assertEquals("the current sheet must not change", sheetIndex, grid.sheet!!.index)
        assertTrue("the status line reports the target cell", panel.statusTextForTests().startsWith("D10"))
        panel.dispose()
    }

    fun testGotoSubmitKeepsTheFieldOpenOnInvalidInput() {
        val panel = loadFormattingPanel("goto-invalid.xls")
        val grid = panel.gridForTests()
        val field = panel.gotoFieldForTests()
        grid.selectCell(2, 1)
        panel.openGotoForTests()

        field.setText("[NoSuch]A1")
        assertFalse("an unknown sheet is rejected", panel.submitGotoForTests())
        assertTrue("invalid input keeps the field open", field.isVisible)
        assertEquals(2, grid.activeRow)
        assertEquals(1, grid.activeCol)

        field.setText("тотальный мусор")
        assertFalse("junk is rejected", panel.submitGotoForTests())
        assertTrue(field.isVisible)
        assertEquals(2, grid.activeRow)
        assertEquals(1, grid.activeCol)
        panel.dispose()
    }

    fun testGotoEscClosesWithoutMoving() {
        val panel = loadFormattingPanel("goto-esc.xls")
        val grid = panel.gridForTests()
        val field = panel.gotoFieldForTests()
        grid.selectCell(3, 2)
        panel.openGotoForTests()
        field.setText("D10")
        panel.closeGotoForTests()
        assertFalse("Esc hides the field", field.isVisible)
        assertEquals(3, grid.activeRow)
        assertEquals(2, grid.activeCol)
        panel.dispose()
    }

    fun testGotoJumpToAnotherSheetByNameAndNumber() {
        val panel = loadFormattingPanel("goto-sheets.xls")
        val grid = panel.gridForTests()
        val field = panel.gotoFieldForTests()

        panel.openGotoForTests()
        field.setText("[пРиМеЧаНиЯ]A1")
        assertTrue(panel.submitGotoForTests())
        assertEquals("the sheet name is matched case-insensitively", 1, grid.sheet!!.index)
        assertEquals(0, grid.activeRow)
        assertEquals(0, grid.activeCol)

        // The hidden third sheet still counts in the one-based numbering.
        panel.openGotoForTests()
        field.setText("[3]A1")
        assertTrue(panel.submitGotoForTests())
        assertEquals(2, grid.sheet!!.index)
        assertEquals(0, grid.activeRow)
        assertEquals(0, grid.activeCol)
        panel.dispose()
    }

    fun testGotoClampsOutOfRangeAndKeepsSheetOnlyAsymmetry() {
        val panel = loadFormattingPanel("goto-clamp.xls")
        val grid = panel.gridForTests()
        val field = panel.gotoFieldForTests()
        val sheet = grid.sheet!!

        // The fixture gives every sheet the same 50x12 padded extent, so the sheet-only
        // asymmetry (A1 only when the active cell does not fit a smaller sheet) stays covered by
        // GotoCellParserTest; here only the clamp of explicit coordinates is exercised.
        panel.openGotoForTests()
        field.setText("ZZZ999999")
        assertTrue(panel.submitGotoForTests())
        assertEquals("an out-of-range row clamps to the last row", sheet.rowCount - 1, grid.activeRow)
        assertEquals("an out-of-range column clamps to the last column", sheet.colCount - 1, grid.activeCol)
        panel.dispose()
    }

    fun testGotoMergedTargetSelectsTheAnchor() {
        val panel = loadFormattingPanel("goto-merged.xls")
        val grid = panel.gridForTests()
        val field = panel.gotoFieldForTests()
        panel.openGotoForTests()
        // B11 lies inside the merged A11:C11 range of the formatting fixture.
        field.setText("[Форматирование]B11")
        assertTrue(panel.submitGotoForTests())
        assertEquals("a merged target snaps to its anchor row", 10, grid.activeRow)
        assertEquals("a merged target snaps to its anchor column", 0, grid.activeCol)
        panel.dispose()
    }

    fun testGotoSubmitAcceptsBareMergedToken() {
        val panel = loadFormattingPanel("goto-bare-token.xls")
        val grid = panel.gridForTests()
        val field = panel.gotoFieldForTests()
        val sheetIndex = grid.sheet!!.index
        panel.openGotoForTests()
        field.setText("C7")
        assertTrue(panel.submitGotoForTests())
        assertFalse("a valid address hides the field", field.isVisible)
        assertEquals(6, grid.activeRow)
        assertEquals(2, grid.activeCol)
        assertEquals("the current sheet must not change", sheetIndex, grid.sheet!!.index)
        panel.dispose()
    }

    fun testGotoSubmitResolvesWrongLayoutSheetName() {
        val panel = loadFormattingPanel("goto-layout-sheet.xls")
        val grid = panel.gridForTests()
        val field = panel.gotoFieldForTests()
        panel.openGotoForTests()
        // "ghbvtxfybz" is "Примечания" typed on the QWERTY layout for the Russian one.
        field.setText("[ghbvtxfybz]A1")
        assertTrue(panel.submitGotoForTests())
        assertEquals("the swapped sheet name resolves to Примечания", 1, grid.sheet!!.index)
        assertEquals(0, grid.activeRow)
        assertEquals(0, grid.activeCol)
        panel.dispose()
    }

    fun testGotoDisposedWithOpenFieldDoesNotThrow() {
        val panel = loadFormattingPanel("goto-dispose.xls")
        panel.openGotoForTests()
        assertTrue(panel.gotoFieldForTests().isVisible)
        panel.dispose()
        assertFalse("dispose hides the open field", panel.gotoFieldForTests().isVisible)
    }

    fun testGotoShortcutDoesNotFireWhileACellIsBeingEdited() {
        val panel = loadFormattingPanel("goto-edit-guard.xls")
        val grid = panel.gridForTests()
        val field = panel.gotoFieldForTests()
        assertFalse(field.isVisible)

        // A distinct file name: the last viewed position is persisted per file path, and a
        // re-used fixture name would leak the caret of a previous test into this load.
        val bindings = XlsKeyBindings.fromPlatform()
        val inputMap = panel.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        val action = panel.actionMap[inputMap[bindings.gotoCell.first()]]
        assertNotNull(action)

        // The stroke is bound on the whole editor, so the isEditing guard must live in the action.
        grid.beginEdit(grid.activeRow, grid.activeCol)
        assertTrue("the cell editor must be open for the guard", grid.isEditing)
        action!!.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "goto"))
        assertFalse("the guarded shortcut must not open the field while a cell is edited", field.isVisible)

        // open() carries the same guard on its own, so a direct call is refused too.
        panel.openGotoForTests()
        assertFalse("open() must refuse to open while a cell is edited", field.isVisible)

        grid.cancelEdit()
        assertFalse(grid.isEditing)
        action!!.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "goto"))
        assertTrue("after the edit is cancelled the field opens", field.isVisible)
        panel.dispose()
    }

    fun testGotoFieldResetsOnReload() {
        val file = myFixture.tempDirFixture.createFile("goto-reload.xls")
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
        val grid = panel.gridForTests()
        val field = panel.gotoFieldForTests()

        // (1, 1) exists in both the big fixture (every sheet is padded to at least 2x2) and the
        // single-cell sheet the reload brings in, so the clamp of a smaller sheet cannot hide a
        // selection regression. persist() stores it, and the reload restores the persisted view.
        grid.selectCell(1, 1)
        panel.persist()
        panel.openGotoForTests()
        assertTrue("the field must open", field.isVisible)

        // A plain VFS write without the notifier, like a revert in the Local Changes window.
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(simpleWorkbook("the rewritten workbook"))
        }
        PlatformTestUtil.waitWithEventsDispatching(
            { "the viewer did not re-read the file" },
            {
                panel.currentSessionForTests()?.document?.sheets?.firstOrNull()?.cell(0, 0)?.text ==
                    "the rewritten workbook"
            },
            30,
            null,
        )
        assertFalse("the reload must hide the open field", field.isVisible)
        assertEquals("the reload must restore the caret row", 1, grid.activeRow)
        assertEquals("the reload must restore the caret column", 1, grid.activeCol)
        panel.dispose()
    }

    // ------------------------------------------------- PR #2 acceptance tests (review fixes)

    /**
     * Major 1 (review fix): the find shortcut and [XlsEditorPanel.openSearch] must be ignored
     * while the in-place cell editor is open - the bar stays hidden and the edit is neither
     * committed nor cancelled. The panel action carries the guard from the start; open() alone
     * must refuse too.
     */
    fun testSearchShortcutAndToolbarDoNotOpenTheBarWhileACellIsBeingEdited() {
        val panel = loadFormattingPanel("search-edit-open-guard.xls")
        val grid = panel.gridForTests()
        val bar = panel.searchBarForTests()
        assertFalse("the bar must start hidden", bar.isVisible)

        val findStrokes = KeymapManager.getInstance().activeKeymap
            .getShortcuts(IdeActions.ACTION_FIND)
            .filterIsInstance<KeyboardShortcut>()
            .map { it.firstKeyStroke }
            .filter { (it.modifiers and (InputEvent.ALT_DOWN_MASK or InputEvent.ALT_GRAPH_DOWN_MASK)) == 0 }
        assertFalse("the test keymap must bind Find", findStrokes.isEmpty())
        val inputMap = panel.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        val action = panel.actionMap[inputMap[findStrokes.first()]]
        assertNotNull(action)

        grid.beginEdit(grid.activeRow, grid.activeCol)
        assertTrue("the cell editor must be open for the guard", grid.isEditing)

        action!!.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "find"))
        assertFalse("the find shortcut must not open the bar while a cell is edited", bar.isVisible)

        panel.openSearchForTests()
        assertFalse("open() must refuse to open the bar while a cell is edited", bar.isVisible)
        assertTrue("the refused open must not close the cell editor", grid.isEditing)
        assertFalse("the refused open must not commit the edit", panel.isModified)

        grid.cancelEdit()
        assertFalse(grid.isEditing)
        action.actionPerformed(ActionEvent(panel, ActionEvent.ACTION_PERFORMED, "find"))
        assertTrue("after the edit is cancelled the find shortcut opens the bar", bar.isVisible)
        panel.closeSearchForTests()
        panel.dispose()
    }

    /**
     * Major 1 (review fix): the ‹ › buttons, the toggles and a new query of the open search bar
     * are ignored while the in-place cell editor is open - no navigation, no recompute and no
     * selection move. Navigation resumes once the edit is cancelled.
     */
    fun testSearchBarButtonsAndTogglesDoNotFireWhileACellIsBeingEdited() {
        val panel = loadFormattingPanel("search-edit-buttons-guard.xls")
        val grid = panel.gridForTests()
        val bar = panel.searchBarForTests()
        panel.openSearchForTests()
        bar.queryField.text = "Logitech"
        assertEquals(3, panel.searchCountForTests())
        assertEquals(0, panel.currentSearchForTests())
        assertEquals("the search must land on the first match", 4, grid.activeRow)

        grid.beginEdit(4, 0)
        assertTrue("the cell editor must be open for the guard", grid.isEditing)

        bar.nextButton.doClick()
        assertEquals("find next must not move while a cell is being edited", 0, panel.currentSearchForTests())
        assertEquals("find next must not move the selection", 4, grid.activeRow)

        bar.prevButton.doClick()
        assertEquals("find previous must not move while a cell is being edited", 0, panel.currentSearchForTests())
        assertEquals(4, grid.activeRow)

        bar.matchCase = true
        assertEquals("the toggle must not restart the search", 3, panel.searchCountForTests())
        bar.matchCase = false
        assertEquals(3, panel.searchCountForTests())
        bar.entireBook = true
        assertEquals("the whole-book toggle must not restart the search", 3, panel.searchCountForTests())
        bar.entireBook = false
        assertEquals(3, panel.searchCountForTests())

        bar.queryField.text = "товар"
        assertEquals("a new query must not restart the search while a cell is edited", 3, panel.searchCountForTests())
        assertTrue("the ignored query must keep the old marks", grid.searchMatches.isNotEmpty())
        assertTrue("the ignored query must not close the cell editor", grid.isEditing)
        assertEquals("the ignored query must not move the selection", 4, grid.activeRow)

        grid.cancelEdit()
        assertFalse(grid.isEditing)

        bar.nextButton.doClick()
        assertEquals("navigation works again after the edit is cancelled", 1, panel.currentSearchForTests())
        assertEquals(5, grid.activeRow)

        panel.closeSearchForTests()
        panel.dispose()
    }

    /**
     * The original PR #2 complaint: a user editing a cell clicks the "whole book" toggle and
     * sees it switch on while the search keeps running in the old mode (stale marks and counter).
     * A REAL click (doClick, not the programmatic setter) on either toggle while the in-place
     * cell editor is open must be refused by the bar itself: both toggles keep isSelected, the
     * search state and the marks stay from the old mode, the edit is neither committed nor
     * cancelled, and the same clicks act normally again once the edit is cancelled.
     */
    fun testToggleClicksAreIgnoredWhileACellIsBeingEdited() {
        val panel = loadFormattingPanel("search-edit-toggle-guard.xls")
        val grid = panel.gridForTests()
        val bar = panel.searchBarForTests()
        panel.openSearchForTests()
        bar.queryField.text = "Logitech"
        assertEquals(3, panel.searchCountForTests())
        assertEquals(0, panel.currentSearchForTests())
        val marksBefore = grid.searchMatches.copyOf()
        assertTrue("the first search must leave marks", marksBefore.isNotEmpty())

        grid.beginEdit(4, 0)
        assertTrue("the cell editor must be open for the guard", grid.isEditing)

        // A real click reaches the toggle model, which swaps isSelected BEFORE the action
        // fires: the refused guard has to swap it back inside the same EDT dispatch.
        bar.scopeToggle.doClick()
        bar.matchCaseToggle.doClick()

        assertFalse("the refused scope click must leave the toggle as it was", bar.scopeToggle.isSelected)
        assertFalse("the refused match-case click must leave the toggle as it was", bar.matchCaseToggle.isSelected)
        assertEquals("the refused toggles must not restart the search", 3, panel.searchCountForTests())
        assertEquals("the refused toggles must not move the current hit", 0, panel.currentSearchForTests())
        assertEquals("the refused toggles must keep the old marks", marksBefore.toList(), grid.searchMatches.toList())
        assertTrue("the refused toggles must not close the cell editor", grid.isEditing)
        assertFalse("the refused toggles must not commit the edit", panel.isModified)
        assertEquals("the refused toggles must not move the selection", 4, grid.activeRow)

        grid.cancelEdit()
        assertFalse(grid.isEditing)
        assertFalse("cancelling the untouched edit must not modify the panel", panel.isModified)

        // The same clicks act normally again. The query switches to one only the notes and the
        // hidden sheet answer, so the whole-book mode has an observable effect.
        bar.queryField.text = "лист"
        assertEquals("the scoped search must not see the notes sheet", 0, panel.searchCountForTests())
        bar.scopeToggle.doClick()
        assertTrue("the scope click must work after the edit is cancelled", bar.scopeToggle.isSelected)
        assertEquals("the whole-book search must find the notes and hidden sheet hits", 2, panel.searchCountForTests())
        assertEquals("the jump must land on the first match of the notes sheet", 1, grid.sheet!!.index)

        // Match case resumes the same way: the lowercase query only matches "MX Keys"
        // case-insensitively, so the switch to the case-sensitive mode empties the result.
        bar.queryField.text = "mx keys"
        assertEquals(1, panel.searchCountForTests())
        bar.matchCaseToggle.doClick()
        assertTrue("the match-case click must work after the edit is cancelled", bar.matchCaseToggle.isSelected)
        assertEquals("the case-sensitive search must drop the 'MX Keys' hit", 0, panel.searchCountForTests())
        assertEquals(-1, panel.currentSearchForTests())

        panel.closeSearchForTests()
        panel.dispose()
    }

    /**
     * Major 2 (review fix): switching to another sheet by a goto submit under an open scoped
     * search must keep the goto target selected - the search re-points at the new sheet without
     * a jump (the target wins over the first hit), so the selection is NOT yanked to (0,0).
     */
    fun testGotoToAnotherSheetKeepsTheTargetUnderAScopedSearch() {
        val panel = loadFormattingPanel("goto-scoped-search.xls")
        val grid = panel.gridForTests()
        val bar = panel.searchBarForTests()
        val field = panel.gotoFieldForTests()

        panel.openSearchForTests()
        bar.queryField.text = "пояснения"
        assertEquals("the scoped search must not see the notes sheet", 0, panel.searchCountForTests())

        panel.openGotoForTests()
        field.setText("[Примечания]C5")
        assertTrue(panel.submitGotoForTests())

        assertEquals(1, grid.sheet!!.index)
        assertEquals("the goto target must keep its row", 4, grid.activeRow)
        assertEquals("the goto target must keep its column", 2, grid.activeCol)
        assertEquals("the search must have re-run on the new sheet", 1, panel.searchCountForTests())
        assertTrue("the marks must point at the new sheet", grid.searchMatches.isNotEmpty())
        assertEquals(0, panel.currentSearchForTests())
        panel.dispose()
    }

    /**
     * Regression guard for Major 2: a whole-book search only re-points its marks on a sheet
     * switch, so a goto to another sheet already keeps its target - the fix must not change it.
     */
    fun testGotoToAnotherSheetKeepsTheTargetUnderAWholeBookSearch() {
        val panel = loadFormattingPanel("goto-wholebook-search.xls")
        val grid = panel.gridForTests()
        val bar = panel.searchBarForTests()
        val field = panel.gotoFieldForTests()

        panel.openSearchForTests()
        bar.queryField.text = "пояснения"
        bar.entireBook = true
        assertEquals("the whole-book search finds the notes sheet", 1, panel.searchCountForTests())
        assertEquals("the jump selects the notes sheet", 1, grid.sheet!!.index)
        assertEquals(0, grid.activeRow)

        panel.openGotoForTests()
        field.setText("[Форматирование]C5")
        assertTrue(panel.submitGotoForTests())

        assertEquals(0, grid.sheet!!.index)
        assertEquals("the goto target must keep its row", 4, grid.activeRow)
        assertEquals("the goto target must keep its column", 2, grid.activeCol)
        assertEquals("the whole-book result must survive the sheet switch", 1, panel.searchCountForTests())
        panel.dispose()
    }

    /** Regression guard for Major 2: a plain tab switch still re-runs the scoped search and jumps. */
    fun testTabSwitchStillJumpsToTheFirstMatchOfAScopedSearch() {
        val panel = loadFormattingPanel("tab-switch-jump.xls")
        val bar = panel.searchBarForTests()
        val grid = panel.gridForTests()
        panel.openSearchForTests()
        bar.queryField.text = "товар"
        assertEquals(1, panel.searchCountForTests())
        assertEquals("typing jumps to the match on the shown sheet", 1, grid.activeRow)

        panel.tabsForTests().onSelect?.invoke(1)
        assertEquals("the scoped search finds nothing on the notes sheet", 0, panel.searchCountForTests())

        panel.tabsForTests().onSelect?.invoke(0)
        assertEquals("switching back re-runs the scoped search", 1, panel.searchCountForTests())
        assertEquals("the jump to the first match must survive the tab switch", 1, grid.activeRow)
        assertEquals(0, grid.sheet!!.index)
        panel.dispose()
    }

    /**
     * Minor 3 (review fix): the sheet navigation strokes stay bound to the sheet actions while
     * the search and goto bindings come and go (installSearchKeys/installGotoKeys remove and
     * re-put only their own strokes).
     */
    fun testSheetShortcutsUseTheSharedStrokesAndSurviveSearchAndGoto() {
        val panel = loadFormattingPanel("sheet-strokes.xls")
        val inputMap = panel.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        val nextSheet = KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_DOWN, InputEvent.CTRL_DOWN_MASK)
        val previousSheet = KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_UP, InputEvent.CTRL_DOWN_MASK)
        assertEquals("Ctrl+PgDn must switch to the next sheet", "xls-next-sheet", inputMap.get(nextSheet))
        assertEquals(
            "Ctrl+PgUp must switch to the previous sheet",
            "xls-previous-sheet",
            inputMap.get(previousSheet),
        )

        panel.openSearchForTests()
        panel.closeSearchForTests()
        assertEquals("closing the search must keep the next-sheet shortcut", "xls-next-sheet", inputMap.get(nextSheet))
        assertEquals(
            "closing the search must keep the previous-sheet shortcut",
            "xls-previous-sheet",
            inputMap.get(previousSheet),
        )

        panel.openGotoForTests()
        assertTrue("the goto field must open", panel.gotoFieldForTests().isVisible)
        assertEquals("opening the goto field must keep the next-sheet shortcut", "xls-next-sheet", inputMap.get(nextSheet))
        assertEquals(
            "opening the goto field must keep the previous-sheet shortcut",
            "xls-previous-sheet",
            inputMap.get(previousSheet),
        )
        panel.dispose()
    }

    /**
     * Minor 4 seam (review fix): a background search result that lands late must not move the
     * selection while the in-place cell editor is open - the result, its marks and the counter
     * are applied, but the jump is ignored (the edit is neither committed nor cancelled).
     *
     * In unit-test mode `queue()` runs the task - and applies its result - synchronously on the
     * calling thread, so the search is triggered from a helper thread and the hook holds the
     * scan until the cell editor is open; the result then lands while the edit is in progress,
     * exactly like a late background completion in a real IDE.
     */
    fun testALateBackgroundResultDoesNotMoveTheSelectionWhileACellIsBeingEdited() {
        val panel = loadFormattingPanel("search-bg-late-result.xls")
        // Every search goes through the background path without a huge fixture.
        panel.backgroundSearchThreshold = 1L
        val grid = panel.gridForTests()
        val bar = panel.searchBarForTests()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            panel.backgroundSearchStartedForTests = {
                started.countDown()
                assertTrue(
                    "the test must release the blocked background search",
                    release.await(30, TimeUnit.SECONDS),
                )
            }
            val opener = Thread({ panel.openSearchForTests() }, "search-opener")
            opener.isDaemon = true
            opener.start()
            assertTrue("the background search must start", started.await(30, TimeUnit.SECONDS))
            assertEquals(
                "the scan must stay blocked until the test releases it",
                XlsViewerBundle.message("search.searching"),
                bar.counterLabel.text,
            )

            grid.beginEdit(0, 1)
            assertTrue("the cell editor must be open for the guard", grid.isEditing)
            val rowWhileEditing = grid.activeRow
            val colWhileEditing = grid.activeCol

            // Let the blocked scan finish: the result lands while the editor is still open.
            release.countDown()
            val searching = XlsViewerBundle.message("search.searching")
            PlatformTestUtil.waitWithEventsDispatching(
                { "the late background result was not applied" },
                { bar.counterLabel.text != searching && bar.counterLabel.text.isNotEmpty() },
                30,
                null,
            )

            assertTrue("the late result must not close the cell editor", grid.isEditing)
            assertEquals("the late result must not move the selection", rowWhileEditing, grid.activeRow)
            assertEquals("the late result must not move the selection", colWhileEditing, grid.activeCol)
            assertEquals(
                "the late result must still update the counter (the prefill matches its own cell)",
                XlsViewerBundle.message("search.counter", 1, 1),
                bar.counterLabel.text,
            )
            assertEquals("the late result must still be recorded", 1, panel.searchCountForTests())
            assertFalse("the late result must still mark the hit", grid.searchMatches.isEmpty())
        } finally {
            panel.backgroundSearchStartedForTests = null
            release.countDown() // never leave the opener thread blocked
        }
        grid.cancelEdit()
        assertFalse(grid.isEditing)
        panel.dispose()
    }

    /**
     * Minor 4 (review fix): cancelling a running background search must clear the "Searching…"
     * status - empty counter, disabled ‹ › navigation and no stored result - while the query
     * text stays in the field and the next query runs and reports as usual.
     *
     * In unit-test mode the queued task runs to completion inside `queue()`, so the test hook
     * cancels the indicator at the moment the task publishes it (before the scan starts) -
     * exactly what the task's cancel button does - and the status the bar showed at that point
     * is captured from the hook itself.
     */
    fun testCancellingTheBackgroundSearchClearsTheSearchingStatus() {
        val panel = loadFormattingPanel("search-cancel-bg.xls")
        // Every search goes through the background path without a huge fixture.
        panel.backgroundSearchThreshold = 1L
        val bar = panel.searchBarForTests()
        val started = CountDownLatch(1)
        val statusOnStart = AtomicReference<String>()
        try {
            panel.backgroundSearchStartedForTests = { progress ->
                statusOnStart.set(bar.counterLabel.text)
                started.countDown()
                // Cancel like the task's cancel button does, before the scan starts.
                progress.cancel()
            }

            panel.openSearchForTests()
            assertTrue("the background search must start", started.await(30, TimeUnit.SECONDS))
            assertEquals(
                "the bar must show the searching status while the task runs",
                XlsViewerBundle.message("search.searching"),
                statusOnStart.get(),
            )
            val prefilled = panel.searchQueryForTests()

            PlatformTestUtil.waitWithEventsDispatching(
                { "the cancelled search did not clear the searching status" },
                { bar.counterLabel.text.isEmpty() },
                30,
                null,
            )

            assertEquals("a cancelled search stores no result", -1, panel.searchCountForTests())
            assertFalse("the cancel must disable the previous-match button", bar.prevButton.isEnabled)
            assertFalse("the cancel must disable the next-match button", bar.nextButton.isEnabled)
            assertEquals("the cancel must keep the query text", prefilled, panel.searchQueryForTests())
        } finally {
            panel.backgroundSearchStartedForTests = null
        }

        // A new query after the cancel runs and reports its own counter (hook already removed).
        bar.queryField.text = "товар"
        PlatformTestUtil.waitWithEventsDispatching(
            { "the new background search did not finish" },
            { panel.searchCountForTests() == 1 },
            30,
            null,
        )
        assertEquals(
            "the new query must report its own counter",
            XlsViewerBundle.message("search.counter", 1, 1),
            bar.counterLabel.text,
        )
        panel.dispose()
    }

    fun testRowMenuKeepsInsertEnabledForASingleRow() {
        val panel = loadFormattingPanel("menu-single-row.xls")
        val grid = panel.gridForTests()
        grid.selectRowForMenu(2)
        assertFalse(grid.hasMultiHeaderSelection)

        val menu = panel.menusForTests().rowMenu(2)
        assertTrue(menuItem(menu, "edit.menu.insertRowAbove").isEnabled)
        assertTrue(menuItem(menu, "edit.menu.insertRowBelow").isEnabled)
        assertTrue(menuItem(menu, "edit.menu.deleteRows").isEnabled)
        panel.dispose()
    }

    fun testRowMenuDisablesInsertButKeepsDeleteForAMultiRowSelection() {
        val panel = loadFormattingPanel("menu-multi-row.xls")
        val grid = panel.gridForTests()
        grid.selectRowForMenu(2)
        grid.headerPressed(Axis.ROWS, 4, shift = false, toggle = true)
        assertTrue(grid.hasMultiHeaderSelection)

        val menu = panel.menusForTests().rowMenu(2)
        assertFalse(menuItem(menu, "edit.menu.insertRowAbove").isEnabled)
        assertFalse(menuItem(menu, "edit.menu.insertRowBelow").isEnabled)
        assertTrue(menuItem(menu, "edit.menu.deleteRows").isEnabled)

        val cellMenu = panel.menusForTests().cellMenu(2, 0)
        assertFalse(menuItem(cellMenu, "edit.menu.insertRowAbove").isEnabled)
        assertFalse(menuItem(cellMenu, "edit.menu.insertRowBelow").isEnabled)
        assertFalse(menuItem(cellMenu, "edit.menu.insertColumnLeft").isEnabled)
        assertFalse(menuItem(cellMenu, "edit.menu.insertColumnRight").isEnabled)
        assertTrue(menuItem(cellMenu, "edit.menu.deleteRows").isEnabled)
        assertFalse(menuItem(cellMenu, "edit.menu.deleteColumns").isEnabled)
        panel.dispose()
    }

    fun testColumnMenuDisablesInsertButKeepsDeleteForAMultiColumnSelection() {
        val panel = loadFormattingPanel("menu-multi-column.xls")
        val grid = panel.gridForTests()
        grid.selectColumnForMenu(1)
        grid.headerPressed(Axis.COLUMNS, 3, shift = false, toggle = true)
        assertTrue(grid.hasMultiHeaderSelection)

        val menu = panel.menusForTests().columnMenu(1)
        assertFalse(menuItem(menu, "edit.menu.insertColumnLeft").isEnabled)
        assertFalse(menuItem(menu, "edit.menu.insertColumnRight").isEnabled)
        assertTrue(menuItem(menu, "edit.menu.deleteColumns").isEnabled)

        val cellMenu = panel.menusForTests().cellMenu(0, 1)
        assertFalse(menuItem(cellMenu, "edit.menu.insertRowAbove").isEnabled)
        assertFalse(menuItem(cellMenu, "edit.menu.insertColumnLeft").isEnabled)
        assertTrue(menuItem(cellMenu, "edit.menu.deleteColumns").isEnabled)
        assertFalse(menuItem(cellMenu, "edit.menu.deleteRows").isEnabled)
        panel.dispose()
    }

    fun testDeleteRowsIsDisabledWhileOnlyColumnsAreSelected() {
        val panel = loadFormattingPanel("menu-column-delete-rows.xls")
        val grid = panel.gridForTests()
        grid.selectColumnForMenu(2)

        val cellMenu = panel.menusForTests().cellMenu(0, 2)
        assertFalse("a column selection must not delete every row", menuItem(cellMenu, "edit.menu.deleteRows").isEnabled)
        assertTrue(menuItem(cellMenu, "edit.menu.deleteColumns").isEnabled)
        assertTrue(menuItem(cellMenu, "edit.menu.insertRowAbove").isEnabled)
        assertTrue(menuItem(cellMenu, "edit.menu.insertColumnLeft").isEnabled)
        panel.dispose()
    }

    fun testDeleteIsDisabledForASpareOnlySelection() {
        val panel = loadFormattingPanel("menu-spare.xls")
        val grid = panel.gridForTests()
        val sheet = grid.sheet!!
        val spareRow = sheet.rowCount - 1
        val spareCol = sheet.colCount - 1
        assertTrue(grid.isSpareRow(spareRow))
        assertTrue(grid.isSpareColumn(spareCol))

        grid.selectRowForMenu(spareRow)
        val rowMenu = panel.menusForTests().rowMenu(spareRow)
        assertFalse(menuItem(rowMenu, "edit.menu.insertRowAbove").isEnabled)
        assertFalse(menuItem(rowMenu, "edit.menu.insertRowBelow").isEnabled)
        assertFalse(menuItem(rowMenu, "edit.menu.deleteRows").isEnabled)
        assertFalse(menuItem(panel.menusForTests().cellMenu(spareRow, 0), "edit.menu.deleteRows").isEnabled)

        grid.selectColumnForMenu(spareCol)
        val columnMenu = panel.menusForTests().columnMenu(spareCol)
        assertFalse(menuItem(columnMenu, "edit.menu.insertColumnLeft").isEnabled)
        assertFalse(menuItem(columnMenu, "edit.menu.insertColumnRight").isEnabled)
        assertFalse(menuItem(columnMenu, "edit.menu.deleteColumns").isEnabled)
        assertFalse(menuItem(panel.menusForTests().cellMenu(0, spareCol), "edit.menu.deleteColumns").isEnabled)
        panel.dispose()
    }

    fun testMultiRowDeleteThroughTheMenuIsOneUndoStep() {
        val panel = loadFormattingPanel("multi-delete-rows.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val before = session.document.sheets.first()
        val row2 = before.cell(2, 0)!!.text
        val row3 = before.cell(3, 0)!!.text
        val row4 = before.cell(4, 0)!!.text
        val row5 = before.cell(5, 0)!!.text

        grid.selectRowForMenu(2)
        grid.headerPressed(Axis.ROWS, 4, shift = false, toggle = true)
        val deleteRows = menuItem(panel.menusForTests().rowMenu(2), "edit.menu.deleteRows")
        assertTrue(deleteRows.isEnabled)
        deleteRows.doClick(0)

        PlatformTestUtil.waitWithEventsDispatching(
            { "the selected rows were not deleted" },
            { session.document.sheets.first().cell(2, 0)?.text == row3 },
            30,
            null,
        )
        val after = session.document.sheets.first()
        assertEquals("row 2 and the later row 4 were deleted", row3, after.cell(2, 0)?.text)
        assertEquals(row5, after.cell(3, 0)?.text)
        assertNull("a structural edit resets the header selection", grid.headerSelection)

        panel.undoForTests()
        PlatformTestUtil.waitWithEventsDispatching(
            { "one undo did not restore both deleted rows" },
            { panel.currentSessionForTests()?.document?.sheets?.first()?.cell(2, 0)?.text == row2 },
            30,
            null,
        )
        val restored = panel.currentSessionForTests()!!.document.sheets.first()
        assertEquals(row2, restored.cell(2, 0)?.text)
        assertEquals(row4, restored.cell(4, 0)?.text)
        assertFalse("one undo removes the whole list", panel.isModified)
        panel.dispose()
    }

    fun testMultiRowClearContentsIsOneUndoStep() {
        val panel = loadFormattingPanel("multi-clear-rows.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val before = session.document.sheets.first()
        val row2 = before.cell(2, 0)!!.text
        val row4 = before.cell(4, 0)!!.text

        grid.selectRowForMenu(2)
        grid.headerPressed(Axis.ROWS, 4, shift = false, toggle = true)
        assertTrue(grid.hasMultiHeaderSelection)

        assertTrue(panel.clearContentsForTests())
        val cleared = session.document.sheets.first()
        assertEquals(CellKind.BLANK, cleared.cell(2, 0)?.kind)
        assertEquals(CellKind.BLANK, cleared.cell(4, 0)?.kind)
        assertEquals("a row outside the selection stays", before.cell(3, 0)!!.text, cleared.cell(3, 0)!!.text)

        panel.undoForTests()
        val restored = panel.currentSessionForTests()!!.document.sheets.first()
        assertEquals(row2, restored.cell(2, 0)?.text)
        assertEquals(row4, restored.cell(4, 0)?.text)
        assertFalse("one undo must restore both cleared rows", panel.isModified)
        panel.dispose()
    }

    fun testMultiRowPasteUnpacksTheBlockOntoTheSelectedRows() {
        val panel = loadFormattingPanel("multi-paste-rows.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val before = session.document.sheets.first()
        val row2Col0 = before.cell(2, 0)!!.text
        val row3Col0 = before.cell(3, 0)!!.text
        val row3Col1 = before.cell(3, 1)!!.text
        val row4Col0 = before.cell(4, 0)!!.text
        val row5Col0 = before.cell(5, 0)!!.text
        val row5Col3 = before.cell(5, 3)!!.text
        val block = ClipboardBlock(
            session.id,
            listOf(
                listOf(
                    ClipboardCell("a", CellKind.TEXT),
                    ClipboardCell("b", CellKind.TEXT),
                    ClipboardCell("c", CellKind.TEXT),
                ),
                listOf(
                    ClipboardCell("d", CellKind.TEXT),
                    ClipboardCell("e", CellKind.TEXT),
                    ClipboardCell("f", CellKind.TEXT),
                ),
            ),
        )
        XlsClipboard.copy(block, TsvCodec.encode(block.rows.map { row -> row.map { it.text } }))

        grid.selectRowForMenu(2)
        grid.headerPressed(Axis.ROWS, 5, shift = false, toggle = true)
        assertEquals(
            listOf(
                CellRange(2, 0, 2, before.colCount - 1),
                CellRange(5, 0, 5, before.colCount - 1),
            ),
            grid.selectionRanges(),
        )

        assertTrue(panel.pasteForTests())

        val after = session.document.sheets.first()
        assertEquals(listOf("a", "b", "c"), (0..2).map { after.cell(2, it)?.text })
        assertEquals(listOf("d", "e", "f"), (0..2).map { after.cell(5, it)?.text })
        assertEquals("row 3 is not selected and keeps its content", row3Col0, after.cell(3, 0)!!.text)
        assertEquals(row3Col1, after.cell(3, 1)!!.text)
        assertEquals(row4Col0, after.cell(4, 0)!!.text)
        assertEquals(row5Col3, after.cell(5, 3)!!.text)

        panel.undoForTests()
        val restored = panel.currentSessionForTests()!!.document.sheets.first()
        assertEquals(row2Col0, restored.cell(2, 0)!!.text)
        assertEquals(row5Col0, restored.cell(5, 0)!!.text)
        assertFalse("one undo must remove the whole multi-row paste", panel.isModified)
        panel.dispose()
    }

    fun testDeletingASelectionEndingAtTheSpareRowRemovesOnlyTheRealRow() {
        val panel = loadFormattingPanel("menu-spare-range-rows.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val sheetIndex = session.document.sheets.first().index
        val spareRow = grid.sheet!!.rowCount - 1
        val realRow = spareRow - 1
        assertTrue(grid.isSpareRow(spareRow))
        // Filling the line right above the spare row gives the test a real value to delete.
        assertTrue(panel.editCellForTests(realRow, 0, "last"))
        assertTrue(grid.isSpareRow(spareRow))

        grid.headerPressed(Axis.ROWS, realRow, shift = false, toggle = false)
        grid.headerPressed(Axis.ROWS, spareRow, shift = true, toggle = false)
        assertEquals(listOf(realRow..spareRow), grid.selectedRowRanges())

        val deleteRows = menuItem(panel.menusForTests().rowMenu(realRow), "edit.menu.deleteRows")
        assertTrue(deleteRows.isEnabled)
        deleteRows.doClick(0)

        PlatformTestUtil.waitWithEventsDispatching(
            { "the selected real row was not deleted" },
            {
                grid.headerSelection == null &&
                    session.journalSnapshot().any { it is WorkbookEdit.DeleteRows }
            },
            30,
            null,
        )
        val deletes = session.journalSnapshot().filterIsInstance<WorkbookEdit.DeleteRows>()
        assertEquals(
            "only the real row is deleted, never the spare row",
            listOf(WorkbookEdit.DeleteRows(sheetIndex, realRow, 1)),
            deletes,
        )
        val after = session.document.sheets.first()
        assertNull("a structural edit resets the header selection", grid.headerSelection)
        assertTrue("the sheet keeps its spare row", grid.isSpareRow(after.rowCount - 1))
        assertNull("the real row and its value are gone", after.cell(realRow, 0))
        panel.dispose()
    }

    fun testDeletingASelectionEndingAtTheSpareColumnRemovesOnlyTheRealColumn() {
        val panel = loadFormattingPanel("menu-spare-range-columns.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val sheetIndex = session.document.sheets.first().index
        val spareCol = grid.sheet!!.colCount - 1
        val realCol = spareCol - 1
        assertTrue(grid.isSpareColumn(spareCol))
        // Filling the column right before the spare one gives the test a real value to delete.
        assertTrue(panel.editCellForTests(1, realCol, "last"))
        assertTrue(grid.isSpareColumn(spareCol))

        grid.headerPressed(Axis.COLUMNS, realCol, shift = false, toggle = false)
        grid.headerPressed(Axis.COLUMNS, spareCol, shift = true, toggle = false)
        assertEquals(listOf(realCol..spareCol), grid.selectedColumnRanges())

        val deleteColumns = menuItem(panel.menusForTests().columnMenu(realCol), "edit.menu.deleteColumns")
        assertTrue(deleteColumns.isEnabled)
        deleteColumns.doClick(0)

        PlatformTestUtil.waitWithEventsDispatching(
            { "the selected real column was not deleted" },
            {
                grid.headerSelection == null &&
                    session.journalSnapshot().any { it is WorkbookEdit.DeleteColumns }
            },
            30,
            null,
        )
        val deletes = session.journalSnapshot().filterIsInstance<WorkbookEdit.DeleteColumns>()
        assertEquals(
            "only the real column is deleted, never the spare column",
            listOf(WorkbookEdit.DeleteColumns(sheetIndex, realCol, 1)),
            deletes,
        )
        val after = session.document.sheets.first()
        assertNull("a structural edit resets the header selection", grid.headerSelection)
        assertTrue("the sheet keeps its spare column", grid.isSpareColumn(after.colCount - 1))
        assertNull("the real column and its value are gone", after.cell(1, realCol))
        panel.dispose()
    }

    fun testMultiColumnPasteUnpacksTheBlockOntoTheSelectedColumns() {
        val panel = loadFormattingPanel("multi-paste-columns.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val before = session.document.sheets.first()
        val row1Col0 = before.cell(1, 0)!!.text
        val row1Col2 = before.cell(1, 2)!!.text
        val row1Col3 = before.cell(1, 3)!!.text
        val row3Col1 = before.cell(3, 1)!!.text
        val row3Col4 = before.cell(3, 4)!!.text
        val block = ClipboardBlock(
            session.id,
            listOf(
                listOf(ClipboardCell("s1", CellKind.TEXT), ClipboardCell("s2", CellKind.TEXT)),
                listOf(ClipboardCell("c", CellKind.TEXT), ClipboardCell("d", CellKind.TEXT)),
                listOf(ClipboardCell("e", CellKind.TEXT), ClipboardCell("f", CellKind.TEXT)),
            ),
        )
        XlsClipboard.copy(block, TsvCodec.encode(block.rows.map { row -> row.map { it.text } }))

        grid.selectColumnForMenu(1)
        grid.headerPressed(Axis.COLUMNS, 4, shift = false, toggle = true)
        assertTrue(panel.pasteForTests())

        val after = session.document.sheets.first()
        // Row 0 is one merged title cell, so its packed cells are skipped as merge-covered.
        assertEquals("c", after.cell(1, 1)!!.text)
        assertEquals("d", after.cell(1, 4)!!.text)
        assertEquals("e", after.cell(2, 1)!!.text)
        assertEquals("f", after.cell(2, 4)!!.text)
        assertEquals(row1Col0, after.cell(1, 0)!!.text)
        assertEquals(row1Col2, after.cell(1, 2)!!.text)
        assertEquals(row1Col3, after.cell(1, 3)!!.text)
        assertEquals("row 3 is outside the block and keeps its content", row3Col1, after.cell(3, 1)!!.text)
        assertEquals(row3Col4, after.cell(3, 4)!!.text)
        panel.dispose()
    }

    // ------------------------------------------------- line size (resize, reset, dialog)

    fun testRowAndColumnMenusOfferLineSizeItemsButCellMenuDoesNot() {
        val panel = loadFormattingPanel("menu-line-size-items.xls")
        val grid = panel.gridForTests()
        val sheet = grid.sheet!!
        val spareRow = sheet.rowCount - 1
        val spareCol = sheet.colCount - 1

        grid.selectRowForMenu(2)
        val rowMenu = panel.menusForTests().rowMenu(2)
        assertTrue(menuItem(rowMenu, "edit.menu.rowHeight").isEnabled)
        assertTrue(menuItem(rowMenu, "edit.menu.resetRowHeight").isEnabled)

        grid.selectColumnForMenu(1)
        val columnMenu = panel.menusForTests().columnMenu(1)
        assertTrue(menuItem(columnMenu, "edit.menu.columnWidth").isEnabled)
        assertTrue(menuItem(columnMenu, "edit.menu.resetColumnWidth").isEnabled)

        val cellMenu = panel.menusForTests().cellMenu(2, 1)
        assertFalse(hasMenuItem(cellMenu, "edit.menu.rowHeight"))
        assertFalse(hasMenuItem(cellMenu, "edit.menu.resetRowHeight"))
        assertFalse(hasMenuItem(cellMenu, "edit.menu.columnWidth"))
        assertFalse(hasMenuItem(cellMenu, "edit.menu.resetColumnWidth"))

        grid.selectRowForMenu(spareRow)
        val spareRowMenu = panel.menusForTests().rowMenu(spareRow)
        assertFalse(menuItem(spareRowMenu, "edit.menu.rowHeight").isEnabled)
        assertFalse(menuItem(spareRowMenu, "edit.menu.resetRowHeight").isEnabled)

        grid.selectColumnForMenu(spareCol)
        val spareColumnMenu = panel.menusForTests().columnMenu(spareCol)
        assertFalse(menuItem(spareColumnMenu, "edit.menu.columnWidth").isEnabled)
        assertFalse(menuItem(spareColumnMenu, "edit.menu.resetColumnWidth").isEnabled)
        panel.dispose()
    }

    fun testResetRowHeightThroughTheMenuIsUndone() {
        val panel = loadFormattingPanel("resize-reset-row-menu.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val original = session.document.sheets.first().rowHeights[2]
        grid.selectRowForMenu(2)
        val headerBefore = grid.headerSelection
        val selectionBefore = grid.selection
        assertEquals(HeaderSelection.single(Axis.ROWS, 2), headerBefore)

        val reset = menuItem(panel.menusForTests().rowMenu(2), "edit.menu.resetRowHeight")
        assertTrue(reset.isEnabled)
        reset.doClick(0)

        val sheet = session.document.sheets.first()
        assertEquals(sheet.defaultRowHeightPx.toDouble(), sheet.rowHeights[2].toDouble(), 0.1)
        assertTrue(panel.isModified)
        assertEquals("a resize keeps the header selection", headerBefore, grid.headerSelection)
        assertEquals("a resize keeps the selection", selectionBefore, grid.selection)

        panel.undoForTests()
        val restored = session.document.sheets.first()
        assertEquals(original.toDouble(), restored.rowHeights[2].toDouble(), 0.1)
        assertFalse("undoing the only edit makes the panel clean", panel.isModified)
        assertEquals(headerBefore, grid.headerSelection)
        assertEquals(selectionBefore, grid.selection)
        panel.dispose()
    }

    fun testMultiRowResetThroughTheMenuIsOneJournalEntryAndOneUndoStep() {
        val panel = loadFormattingPanel("resize-multi-reset.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val sheetIndex = session.document.sheets.first().index
        val before = session.document.sheets.first()
        val row2Before = before.rowHeights[2]
        val row4Before = before.rowHeights[4]
        assertTrue("row 2 must start non-default", abs(row2Before - before.defaultRowHeightPx) > 0.1f)
        assertTrue("row 4 must start non-default", abs(row4Before - before.defaultRowHeightPx) > 0.1f)

        grid.selectRowForMenu(2)
        grid.headerPressed(Axis.ROWS, 4, shift = false, toggle = true)
        assertEquals(HeaderSelection(Axis.ROWS, listOf(2..2, 4..4)), grid.headerSelection)

        val reset = menuItem(panel.menusForTests().rowMenu(2), "edit.menu.resetRowHeight")
        assertTrue(reset.isEnabled)
        reset.doClick(0)

        val after = session.document.sheets.first()
        assertEquals(after.defaultRowHeightPx.toDouble(), after.rowHeights[2].toDouble(), 0.1)
        assertEquals(after.defaultRowHeightPx.toDouble(), after.rowHeights[4].toDouble(), 0.1)
        assertEquals(
            "a row outside the selection keeps its height",
            before.rowHeights[3].toDouble(),
            after.rowHeights[3].toDouble(),
            0.01,
        )
        assertEquals(
            "the whole multi reset is one journal command",
            listOf<WorkbookEdit>(WorkbookEdit.SetRowHeights(sheetIndex, listOf(2, 4), null)),
            session.journalSnapshot(),
        )
        assertTrue(panel.isModified)
        assertEquals(
            "a resize keeps the multi-row header selection",
            HeaderSelection(Axis.ROWS, listOf(2..2, 4..4)),
            grid.headerSelection,
        )

        panel.undoForTests()
        val restored = session.document.sheets.first()
        assertEquals(row2Before.toDouble(), restored.rowHeights[2].toDouble(), 0.01)
        assertEquals(row4Before.toDouble(), restored.rowHeights[4].toDouble(), 0.01)
        assertTrue("one undo must remove the whole journal entry", session.journalSnapshot().isEmpty())
        assertFalse(panel.isModified)
        assertEquals(HeaderSelection(Axis.ROWS, listOf(2..2, 4..4)), grid.headerSelection)
        panel.dispose()
    }

    fun testResizeHooksUpdateTheModelGeometrySelectionAndSearch() {
        val panel = loadFormattingPanel("resize-hooks.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val bar = panel.searchBarForTests()
        panel.openSearchForTests()
        bar.queryField.text = "Logitech"
        assertEquals(3, panel.searchCountForTests())
        assertEquals(0, panel.currentSearchForTests())
        val marksBefore = grid.searchMatches.toList()
        assertTrue("the search must leave marks", marksBefore.isNotEmpty())

        grid.selectRowForMenu(3)
        val headerBefore = grid.headerSelection
        val selectionBefore = grid.selection
        assertEquals(3, grid.activeRow)
        val sizeBefore = grid.preferredSize
        val rowHeightBefore = grid.geometry.rowHeight(3)

        assertTrue(panel.resizeRowForTests(3, 40f))

        val resizedRow = session.document.sheets.first()
        assertEquals(40.0, resizedRow.rowHeights[3].toDouble(), 0.1)
        assertEquals(
            Math.round(resizedRow.rowHeights[3] * grid.zoom),
            grid.geometry.rowHeight(3),
        )
        assertTrue("the row resize must change the geometry height", grid.geometry.rowHeight(3) != rowHeightBefore)
        val sizeAfterRow = grid.preferredSize
        assertTrue("the row resize must change the preferred height", sizeAfterRow.height != sizeBefore.height)
        assertEquals(grid.geometry.totalHeight, sizeAfterRow.height)
        assertEquals("the resize keeps the header selection", headerBefore, grid.headerSelection)
        assertEquals("the resize keeps the selection", selectionBefore, grid.selection)
        assertEquals(3, grid.activeRow)
        assertEquals("the resize restores the search marks", marksBefore, grid.searchMatches.toList())
        assertEquals(3, panel.searchCountForTests())
        assertEquals(0, panel.currentSearchForTests())

        grid.selectColumnForMenu(5)
        val columnHeaderBefore = grid.headerSelection
        val columnSelectionBefore = grid.selection
        val colWidthBefore = grid.geometry.colWidth(5)

        assertTrue(panel.resizeColumnForTests(5, 100f))

        val resizedColumn = session.document.sheets.first()
        assertEquals(100.0, resizedColumn.colWidths[5].toDouble(), 0.1)
        assertEquals(
            Math.round(resizedColumn.colWidths[5] * grid.zoom),
            grid.geometry.colWidth(5),
        )
        assertTrue("the column resize must change the geometry width", grid.geometry.colWidth(5) != colWidthBefore)
        val sizeAfterColumn = grid.preferredSize
        assertTrue("the column resize must change the preferred width", sizeAfterColumn.width != sizeAfterRow.width)
        assertEquals(grid.geometry.totalWidth, sizeAfterColumn.width)
        assertEquals("the resize keeps the column header selection", columnHeaderBefore, grid.headerSelection)
        assertEquals("the resize keeps the column selection", columnSelectionBefore, grid.selection)
        assertEquals(5, grid.activeCol)
        assertEquals("the resize restores the search marks", marksBefore, grid.searchMatches.toList())
        assertEquals(3, panel.searchCountForTests())
        assertEquals(0, panel.currentSearchForTests())
        panel.dispose()
    }

    fun testResizeCommitsAPendingCellEditBeforeApplyingTheSize() {
        val panel = loadFormattingPanel("resize-pending-edit.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        grid.beginEdit(2, 0, initialText = "pending value")
        assertTrue("the cell editor must be open", grid.isEditing)

        assertTrue(panel.resizeColumnForTests(1, 100f))

        assertFalse("the resize must close the cell editor", grid.isEditing)
        val sheet = session.document.sheets.first()
        assertEquals("pending value", sheet.cell(2, 0)?.text)
        assertEquals(100.0, sheet.colWidths[1].toDouble(), 0.1)
        val journal = session.journalSnapshot()
        assertEquals(2, journal.size)
        assertTrue("the cell value must be committed first", journal[0] is WorkbookEdit.SetCell)
        assertTrue("the size must be applied after the value", journal[1] is WorkbookEdit.SetColumnWidths)
        panel.dispose()
    }

    fun testResizeAndResetSurviveSaveAndReopen() {
        val panel = loadFormattingPanel("resize-save-reopen.xls")
        val session = panel.currentSessionForTests()!!
        XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
        assertTrue(panel.resizeRowForTests(2, 40f))
        assertTrue(panel.resizeColumnForTests(1, 100f))
        val resized = session.document.sheets.first()
        val height = resized.rowHeights[2]
        val width = resized.colWidths[1]
        assertTrue(panel.saveBlocking())
        assertFalse(panel.isModified)

        val reopened = WorkbookParser.open(panel.fileForTests().contentsToByteArray(), Locale.US).sheets.first()
        assertEquals(height.toDouble(), reopened.rowHeights[2].toDouble(), 0.1)
        assertEquals(width.toDouble(), reopened.colWidths[1].toDouble(), 0.1)

        assertTrue(panel.resetRowForTests(2))
        assertTrue(panel.resetColumnForTests(1))
        assertTrue(panel.saveBlocking())
        assertFalse(panel.isModified)

        val reset = WorkbookParser.open(panel.fileForTests().contentsToByteArray(), Locale.US).sheets.first()
        assertEquals(reset.defaultRowHeightPx.toDouble(), reset.rowHeights[2].toDouble(), 0.1)
        assertEquals(
            "a reset row must match an untouched row of the same sheet",
            reset.rowHeights[11].toDouble(),
            reset.rowHeights[2].toDouble(),
            0.1,
        )
        assertEquals(reset.defaultColWidthPx.toDouble(), reset.colWidths[1].toDouble(), 0.1)
        panel.dispose()
    }

    fun testUndoAfterAStructuralInsertRestoresTheResizeInOrder() {
        val panel = loadFormattingPanel("resize-structural-undo.xls")
        val session = panel.currentSessionForTests()!!
        val sheetIndex = session.document.sheets.first().index
        val original = session.document.sheets.first().rowHeights[2]

        assertTrue(panel.resizeRowForTests(2, 40f))
        val resizedHeight = session.document.sheets.first().rowHeights[2]
        assertEquals(40.0, resizedHeight.toDouble(), 0.1)
        val resizeEdit = WorkbookEdit.SetRowHeights(sheetIndex, listOf(2), resizedHeight)
        assertEquals(listOf<WorkbookEdit>(resizeEdit), session.journalSnapshot())

        val insert = menuItem(panel.menusForTests().rowMenu(2), "edit.menu.insertRowAbove")
        assertTrue(insert.isEnabled)
        insert.doClick(0)
        PlatformTestUtil.waitWithEventsDispatching(
            { "the row was not inserted" },
            { session.journalSnapshot().any { it is WorkbookEdit.InsertRows } },
            30,
            null,
        )
        val insertEdit = WorkbookEdit.InsertRows(sheetIndex, 2, 1)
        assertEquals(listOf<WorkbookEdit>(resizeEdit, insertEdit), session.journalSnapshot())
        val afterInsert = session.document.sheets.first()
        assertEquals(
            "the new row gets the default height",
            afterInsert.defaultRowHeightPx.toDouble(),
            afterInsert.rowHeights[2].toDouble(),
            0.1,
        )
        assertEquals(
            "the resized old row moved down with its height",
            resizedHeight.toDouble(),
            afterInsert.rowHeights[3].toDouble(),
            0.1,
        )

        panel.undoForTests()
        PlatformTestUtil.waitWithEventsDispatching(
            { "the insert undo did not finish" },
            { session.journalSnapshot().size == 1 },
            30,
            null,
        )
        assertEquals(listOf<WorkbookEdit>(resizeEdit), session.journalSnapshot())
        val afterUndoInsert = session.document.sheets.first()
        assertEquals(resizedHeight.toDouble(), afterUndoInsert.rowHeights[2].toDouble(), 0.1)

        panel.undoForTests()
        assertTrue("the whole journal must be undone", session.journalSnapshot().isEmpty())
        val restored = session.document.sheets.first()
        assertEquals(original.toDouble(), restored.rowHeights[2].toDouble(), 0.1)
        assertFalse(panel.isModified)
        panel.dispose()
    }

    fun testResetKeepsAHiddenLineHidden() {
        val panel = loadPanel("resize-hidden-lines.xls", hiddenLineWorkbook())
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val before = session.document.sheets.first()
        assertTrue("the fixture row must be hidden", before.isHidden(2))
        assertTrue("the fixture column must be hidden", before.isHiddenColumn(2))
        assertEquals(0, grid.geometry.rowHeight(2))
        assertEquals(0, grid.geometry.colWidth(2))
        assertNull("a hidden row has no resize handle", grid.lineResizeEdgeAt(Axis.ROWS, grid.geometry.rowY[3]))
        assertNull("a hidden column has no resize handle", grid.lineResizeEdgeAt(Axis.COLUMNS, grid.geometry.colX[3]))

        grid.selectRowForMenu(2)
        val resetRow = menuItem(panel.menusForTests().rowMenu(2), "edit.menu.resetRowHeight")
        assertTrue("a hidden row can still be reset", resetRow.isEnabled)
        resetRow.doClick(0)
        grid.selectColumnForMenu(2)
        val resetColumn = menuItem(panel.menusForTests().columnMenu(2), "edit.menu.resetColumnWidth")
        assertTrue("a hidden column can still be reset", resetColumn.isEnabled)
        resetColumn.doClick(0)

        val after = session.document.sheets.first()
        assertTrue("resetting must keep the row hidden", after.isHidden(2))
        assertTrue("resetting must keep the column hidden", after.isHiddenColumn(2))
        assertEquals(after.defaultRowHeightPx.toDouble(), after.rowHeights[2].toDouble(), 0.1)
        assertEquals(after.defaultColWidthPx.toDouble(), after.colWidths[2].toDouble(), 0.1)
        assertEquals(0, grid.geometry.rowHeight(2))
        assertEquals(0, grid.geometry.colWidth(2))
        assertNull("a hidden row still has no resize handle", grid.lineResizeEdgeAt(Axis.ROWS, grid.geometry.rowY[3]))
        assertNull(
            "a hidden column still has no resize handle",
            grid.lineResizeEdgeAt(Axis.COLUMNS, grid.geometry.colX[3]),
        )
        panel.dispose()
    }

    fun testCellMenuFreezesRowsAndColumnsAboveAndToTheLeft() {
        val panel = loadPanel("menu-freeze.xls", plainWorkbook())
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val sheetIndex = session.document.sheets.first().index
        grid.selectCell(2, 1)
        val selectionBefore = grid.selection
        val activeBefore = grid.activeRow to grid.activeCol

        val freeze = menuItem(panel.menusForTests().cellMenu(2, 1), "edit.menu.freeze")
        assertTrue(freeze.isEnabled)
        freeze.doClick(0)

        val sheet = session.document.sheets.first()
        assertEquals(2, sheet.freezeRows)
        assertEquals(1, sheet.freezeCols)
        assertEquals("the grid must show the updated sheet", 2, grid.sheet!!.freezeRows)
        assertEquals(1, grid.sheet!!.freezeCols)
        assertEquals(
            listOf<WorkbookEdit>(WorkbookEdit.SetFreezePanes(sheetIndex, 2, 1)),
            session.journalSnapshot(),
        )
        assertTrue(panel.isModified)
        assertEquals("freezing must keep the selection", selectionBefore, grid.selection)
        assertEquals("freezing must keep the active cell", activeBefore, grid.activeRow to grid.activeCol)

        panel.undoForTests()
        val restored = session.document.sheets.first()
        assertEquals(0, restored.freezeRows)
        assertEquals(0, restored.freezeCols)
        assertEquals(0, grid.sheet!!.freezeRows)
        assertFalse(panel.isModified)

        panel.redo()
        val redone = session.document.sheets.first()
        assertEquals(2, redone.freezeRows)
        assertEquals(1, redone.freezeCols)
        assertEquals(2, grid.sheet!!.freezeRows)
        panel.dispose()
    }

    fun testCellMenuFreezeIsDisabledOnTheCurrentFreezeBoundary() {
        val panel = loadFormattingPanel("menu-freeze-boundary.xls")
        val sheet = panel.gridForTests().sheet!!
        assertEquals(2, sheet.freezeRows)
        assertEquals(1, sheet.freezeCols)

        val boundaryFreeze = menuItem(panel.menusForTests().cellMenu(2, 1), "edit.menu.freeze")
        assertFalse("the current freeze position must not be offered as a change", boundaryFreeze.isEnabled)
        assertTrue(menuItem(panel.menusForTests().cellMenu(1, 3), "edit.menu.freeze").isEnabled)

        val a1 = panel.menusForTests().cellMenu(0, 0)
        assertTrue(menuItem(a1, "edit.menu.unfreeze").isEnabled)
        assertFalse(hasMenuItem(a1, "edit.menu.freeze"))
        panel.dispose()
    }

    fun testCellMenuUnfreezeIsOfferedAtA1OnlyWhenFrozenAndRemovesTheFreeze() {
        val panel = loadFormattingPanel("menu-unfreeze.xls")
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!

        val unfreeze = menuItem(panel.menusForTests().cellMenu(0, 0), "edit.menu.unfreeze")
        assertTrue(unfreeze.isEnabled)
        assertFalse(hasMenuItem(panel.menusForTests().cellMenu(0, 0), "edit.menu.freeze"))
        unfreeze.doClick(0)

        val after = session.document.sheets.first()
        assertEquals(0, after.freezeRows)
        assertEquals(0, after.freezeCols)
        assertEquals(0, grid.sheet!!.freezeRows)
        assertTrue(panel.isModified)

        val a1Unfrozen = panel.menusForTests().cellMenu(0, 0)
        assertFalse(hasMenuItem(a1Unfrozen, "edit.menu.unfreeze"))
        assertFalse(hasMenuItem(a1Unfrozen, "edit.menu.freeze"))
        panel.dispose()

        val plain = loadPanel("menu-a1-unfrozen.xls", plainWorkbook())
        val plainMenu = plain.menusForTests().cellMenu(0, 0)
        assertFalse(hasMenuItem(plainMenu, "edit.menu.unfreeze"))
        assertFalse(hasMenuItem(plainMenu, "edit.menu.freeze"))
        plain.dispose()
    }

    fun testCellMenuFreezeReplacesAnExistingFreeze() {
        val panel = loadFormattingPanel("menu-freeze-replace.xls")
        val session = panel.currentSessionForTests()!!
        assertEquals(2, session.document.sheets.first().freezeRows)
        assertEquals(1, session.document.sheets.first().freezeCols)

        val freeze = menuItem(panel.menusForTests().cellMenu(1, 3), "edit.menu.freeze")
        assertTrue(freeze.isEnabled)
        freeze.doClick(0)

        val sheet = session.document.sheets.first()
        assertEquals(1, sheet.freezeRows)
        assertEquals(3, sheet.freezeCols)
        panel.dispose()
    }

    fun testCellMenuFreezeIsDisabledWhenNotEditable() {
        val plain = loadReadOnlyPanel("menu-freeze-readonly-plain.xls", plainWorkbook())
        val plainFreeze = menuItem(plain.menusForTests().cellMenu(2, 1), "edit.menu.freeze")
        assertFalse(plainFreeze.isEnabled)
        val plainA1 = plain.menusForTests().cellMenu(0, 0)
        assertFalse(hasMenuItem(plainA1, "edit.menu.unfreeze"))
        assertFalse(hasMenuItem(plainA1, "edit.menu.freeze"))
        plain.dispose()

        val frozen = loadReadOnlyPanel("menu-freeze-readonly-frozen.xls", createFormattingSample())
        val unfreeze = menuItem(frozen.menusForTests().cellMenu(0, 0), "edit.menu.unfreeze")
        assertFalse(unfreeze.isEnabled)
        frozen.dispose()
    }

    fun testFreezeThroughTheMenuIsSavedAndReadBack() {
        val fixtures = listOf(
            "menu-freeze-save.xls" to plainWorkbook(),
            "menu-freeze-save.xlsx" to plainWorkbook(xlsx = true),
        )
        for ((name, bytes) in fixtures) {
            val panel = loadPanel(name, bytes)
            XlsViewerSettings.getInstance().state.warnedAboutRewrite = true

            val freeze = menuItem(panel.menusForTests().cellMenu(2, 1), "edit.menu.freeze")
            assertTrue(freeze.isEnabled)
            freeze.doClick(0)
            assertTrue(panel.isModified)
            assertTrue(panel.saveBlocking())

            val saved = WorkbookParser.open(panel.fileForTests().contentsToByteArray(), Locale.US).sheets.first()
            assertEquals("saved freeze rows of $name", 2, saved.freezeRows)
            assertEquals("saved freeze cols of $name", 1, saved.freezeCols)
            panel.dispose()
        }
    }

    fun testFreezeKeepsSelectionAndGeometry() {
        val panel = loadPanel("menu-freeze-selection.xls", plainWorkbook())
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        grid.selectRowForMenu(2)
        val headerBefore = grid.headerSelection
        val selectionBefore = grid.selection
        val rowCountBefore = grid.geometry.rowCount
        val colCountBefore = grid.geometry.colCount
        val rowYBefore = grid.geometry.rowY.toList()
        val colXBefore = grid.geometry.colX.toList()

        val freeze = menuItem(panel.menusForTests().cellMenu(2, 1), "edit.menu.freeze")
        assertTrue(freeze.isEnabled)
        freeze.doClick(0)

        val sheet = session.document.sheets.first()
        assertEquals(2, sheet.freezeRows)
        assertEquals(1, sheet.freezeCols)
        assertEquals("freezing must keep the header selection", headerBefore, grid.headerSelection)
        assertEquals(selectionBefore, grid.selection)
        assertEquals(rowCountBefore, grid.geometry.rowCount)
        assertEquals(colCountBefore, grid.geometry.colCount)
        assertEquals(rowYBefore, grid.geometry.rowY.toList())
        assertEquals(colXBefore, grid.geometry.colX.toList())
        panel.dispose()
    }

    fun testFreezeCommitsAPendingCellEditBeforeApplyingTheFreeze() {
        val panel = loadPanel("menu-freeze-pending-edit.xls", plainWorkbook())
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val sheetIndex = session.document.sheets.first().index
        grid.beginEdit(2, 0, initialText = "pending value")
        assertTrue("the cell editor must be open", grid.isEditing)

        val freeze = menuItem(panel.menusForTests().cellMenu(2, 1), "edit.menu.freeze")
        assertTrue(freeze.isEnabled)
        freeze.doClick(0)

        assertFalse("the freeze must close the cell editor", grid.isEditing)
        val sheet = session.document.sheets.first()
        assertEquals("pending value", sheet.cell(2, 0)?.text)
        assertEquals(2, sheet.freezeRows)
        assertEquals(1, sheet.freezeCols)
        assertEquals("the grid must show the updated sheet", 2, grid.sheet!!.freezeRows)
        assertEquals(1, grid.sheet!!.freezeCols)
        val journal = session.journalSnapshot()
        assertEquals(2, journal.size)
        assertTrue("the cell value must be committed first", journal[0] is WorkbookEdit.SetCell)
        assertEquals(WorkbookEdit.SetFreezePanes(sheetIndex, 2, 1), journal[1])
        panel.dispose()
    }

    fun testFreezeIsNotAppliedWhenThePendingCellEditIsRejected() {
        val panel = loadPanel("menu-freeze-rejected-edit.xls", plainWorkbook())
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        grid.onCellEditCommitted = { _, _, _ -> false }
        grid.beginEdit(2, 0, initialText = "=1+1")
        assertTrue("the cell editor must be open", grid.isEditing)

        val freeze = menuItem(panel.menusForTests().cellMenu(2, 1), "edit.menu.freeze")
        assertTrue(freeze.isEnabled)
        freeze.doClick(0)

        assertTrue("a rejected commit must keep the cell editor open", grid.isEditing)
        assertTrue("the journal must stay empty", session.journalSnapshot().isEmpty())
        val sheet = session.document.sheets.first()
        assertEquals(0, sheet.freezeRows)
        assertEquals(0, sheet.freezeCols)
        assertEquals(0, grid.sheet!!.freezeRows)
        assertEquals(0, grid.sheet!!.freezeCols)
        assertFalse(panel.isModified)
        panel.dispose()
    }

    fun testUndoAfterAStructuralInsertRestoresTheFreezeInOrder() {
        val panel = loadPanel("freeze-structural-undo.xls", plainWorkbook())
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val sheetIndex = session.document.sheets.first().index
        grid.selectCell(2, 1)

        val freeze = menuItem(panel.menusForTests().cellMenu(2, 1), "edit.menu.freeze")
        assertTrue(freeze.isEnabled)
        freeze.doClick(0)
        val freezeEdit = WorkbookEdit.SetFreezePanes(sheetIndex, 2, 1)
        assertEquals(listOf<WorkbookEdit>(freezeEdit), session.journalSnapshot())
        val freezeEntry = (session.planUndo() as EditSession.UndoPlan.Freeze).entry

        val insert = menuItem(panel.menusForTests().rowMenu(2), "edit.menu.insertRowAbove")
        assertTrue(insert.isEnabled)
        insert.doClick(0)
        PlatformTestUtil.waitWithEventsDispatching(
            { "the row was not inserted" },
            { session.journalSnapshot().any { it is WorkbookEdit.InsertRows } },
            30,
            null,
        )
        val insertEdit = WorkbookEdit.InsertRows(sheetIndex, 2, 1)
        assertEquals(listOf<WorkbookEdit>(freezeEdit, insertEdit), session.journalSnapshot())
        val afterInsert = session.document.sheets.first()
        assertEquals("the freeze must survive the structural insert", 2, afterInsert.freezeRows)
        assertEquals(1, afterInsert.freezeCols)
        assertEquals(2, grid.sheet!!.freezeRows)
        assertFalse(
            "the freeze undo must be refused while the structural edit is last",
            session.commitUndoFreeze(freezeEntry),
        )
        assertEquals(listOf<WorkbookEdit>(freezeEdit, insertEdit), session.journalSnapshot())

        panel.undoForTests()
        PlatformTestUtil.waitWithEventsDispatching(
            { "the insert undo did not finish" },
            { session.journalSnapshot().size == 1 },
            30,
            null,
        )
        assertEquals(listOf<WorkbookEdit>(freezeEdit), session.journalSnapshot())
        val afterUndoInsert = session.document.sheets.first()
        assertEquals("the freeze is restored with the row extent", 2, afterUndoInsert.freezeRows)
        assertEquals(1, afterUndoInsert.freezeCols)
        assertEquals(2, grid.sheet!!.freezeRows)
        assertEquals(1, grid.sheet!!.freezeCols)
        assertTrue(panel.isModified)

        panel.undoForTests()
        assertTrue("the whole journal must be undone", session.journalSnapshot().isEmpty())
        val restored = session.document.sheets.first()
        assertEquals(0, restored.freezeRows)
        assertEquals(0, restored.freezeCols)
        assertEquals(0, grid.sheet!!.freezeRows)
        assertEquals(0, grid.sheet!!.freezeCols)
        assertFalse(panel.isModified)
        panel.dispose()
    }

    fun testStructuralInsertAfterUndoingAFreezeKeepsTheFreezeRemoved() {
        val panel = loadPanel("freeze-undo-structural.xls", plainWorkbook())
        val grid = panel.gridForTests()
        val session = panel.currentSessionForTests()!!
        val sheetIndex = session.document.sheets.first().index
        grid.selectCell(2, 1)

        val freeze = menuItem(panel.menusForTests().cellMenu(2, 1), "edit.menu.freeze")
        assertTrue(freeze.isEnabled)
        freeze.doClick(0)
        assertEquals(2, session.document.sheets.first().freezeRows)

        panel.undoForTests()
        assertTrue(session.journalSnapshot().isEmpty())
        assertEquals(0, session.document.sheets.first().freezeRows)
        assertEquals(0, grid.sheet!!.freezeRows)
        assertFalse(panel.isModified)

        val insert = menuItem(panel.menusForTests().rowMenu(2), "edit.menu.insertRowAbove")
        assertTrue(insert.isEnabled)
        insert.doClick(0)
        PlatformTestUtil.waitWithEventsDispatching(
            { "the row was not inserted" },
            { session.journalSnapshot().any { it is WorkbookEdit.InsertRows } },
            30,
            null,
        )
        assertEquals(
            listOf<WorkbookEdit>(WorkbookEdit.InsertRows(sheetIndex, 2, 1)),
            session.journalSnapshot(),
        )
        val afterInsert = session.document.sheets.first()
        assertEquals("the undone freeze must not come back", 0, afterInsert.freezeRows)
        assertEquals(0, afterInsert.freezeCols)
        assertEquals(0, grid.sheet!!.freezeRows)
        assertEquals(0, grid.sheet!!.freezeCols)

        panel.undoForTests()
        PlatformTestUtil.waitWithEventsDispatching(
            { "the insert undo did not finish" },
            { session.journalSnapshot().isEmpty() },
            30,
            null,
        )
        assertEquals(0, session.document.sheets.first().freezeRows)
        assertEquals(0, grid.sheet!!.freezeRows)
        assertFalse(panel.isModified)
        panel.dispose()
    }

    private fun plainWorkbook(xlsx: Boolean = false): ByteArray {
        val workbook: Workbook = if (xlsx) XSSFWorkbook() else HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Data")
            for (row in 0 until 5) {
                val sheetRow = sheet.createRow(row)
                for (col in 0 until 4) sheetRow.createCell(col).setCellValue("r${row}c$col")
            }
            val buffer = ByteArrayOutputStream()
            workbook.write(buffer)
            return buffer.toByteArray()
        } finally {
            workbook.close()
        }
    }

    private fun loadReadOnlyPanel(name: String, bytes: ByteArray): XlsEditorPanel {
        val file = myFixture.tempDirFixture.createFile(name)
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(bytes)
            file.isWritable = false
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

    private fun menuItem(menu: JPopupMenu, key: String): JMenuItem {
        val label = XlsViewerBundle.message(key)
        return menu.components.filterIsInstance<JMenuItem>().firstOrNull { it.text == label }
            ?: error("no menu item '$label'")
    }

    private fun hasMenuItem(menu: JPopupMenu, key: String): Boolean {
        val label = XlsViewerBundle.message(key)
        return menu.components.filterIsInstance<JMenuItem>().any { it.text == label }
    }

    private fun simpleWorkbook(text: String): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            workbook.createSheet("Data").createRow(0).createCell(0).setCellValue(text)
            val buffer = ByteArrayOutputStream()
            workbook.write(buffer)
            return buffer.toByteArray()
        } finally {
            workbook.close()
        }
    }

    private fun loadFormattingPanel(name: String): XlsEditorPanel = loadPanel(name, createFormattingSample())

    private fun hiddenLineWorkbook(): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Hidden")
            for (index in 0 until 4) {
                sheet.createRow(index).createCell(0).setCellValue("r$index")
            }
            sheet.getRow(2).heightInPoints = 30f
            sheet.getRow(2).zeroHeight = true
            for (col in 0 until 4) sheet.setColumnWidth(col, (10 + col) * 256)
            sheet.setColumnHidden(2, true)
            val buffer = ByteArrayOutputStream()
            workbook.write(buffer)
            return buffer.toByteArray()
        } finally {
            workbook.close()
        }
    }

    private fun loadPanel(name: String, bytes: ByteArray): XlsEditorPanel {
        val file = myFixture.tempDirFixture.createFile(name)
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(bytes)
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
