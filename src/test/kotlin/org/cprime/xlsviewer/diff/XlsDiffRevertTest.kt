package org.cprime.xlsviewer.diff

import com.intellij.diff.DiffContentFactory
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.editor.XlsEditorPanel
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.model.HeaderSelection.Axis
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createCellChangePair
import org.cprime.xlsviewer.tools.createDeletedSheetPair
import org.cprime.xlsviewer.tools.createRenamedSheetPair
import org.cprime.xlsviewer.tools.createRowAddedPair
import java.io.ByteArrayOutputStream
import java.util.Locale

class XlsDiffRevertTest : BasePlatformTestCase() {

    private var warnedAboutRewrite = false

    override fun setUp() {
        super.setUp()
        warnedAboutRewrite = XlsViewerSettings.getInstance().state.warnedAboutRewrite
        XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
    }

    override fun tearDown() {
        try {
            XlsViewerSettings.getInstance().state.warnedAboutRewrite = warnedAboutRewrite
        } finally {
            super.tearDown()
        }
    }

    fun testRevertChangedCellWritesTheWorkingCopy() {
        val (oldBytes, newBytes) = createCellChangePair()
        val left = writeWorkbook("revert-before.xls", oldBytes)
        val right = writeWorkbook("revert-after.xls", newBytes)
        val panel = openPanel(left, right)
        try {
            awaitLoaded(panel)
            assertTrue(panel.canRevertForTests(DiffSide.RIGHT))
            val plan = panel.cellRevertForTests(DiffSide.RIGHT, 30, 2)
            assertNotNull(plan)
            assertEquals(RevertPlan.Kind.CELLS, plan!!.kind)

            assertTrue(panel.revertForTests(DiffSide.RIGHT, plan))
            assertEquals("45", parse(right).cell(30, 2)!!.text)
        } finally {
            panel.dispose()
        }
    }

    fun testRevertAddedRowRemovesItFromTheWorkingCopy() {
        val (oldBytes, newBytes) = createRowAddedPair()
        val left = writeWorkbook("rows-before.xls", oldBytes)
        val right = writeWorkbook("rows-after.xls", newBytes)
        val panel = openPanel(left, right)
        try {
            awaitLoaded(panel)
            val plan = panel.rowRevertForTests(DiffSide.RIGHT, 3)
            assertNotNull(plan)
            assertEquals(RevertPlan.Kind.ADDED_LINE, plan!!.kind)

            assertTrue(panel.revertForTests(DiffSide.RIGHT, plan))
            val sheet = parse(right)
            assertNull(sheet.cell(3, 0))
            assertEquals("a2", sheet.cell(2, 0)!!.text)
        } finally {
            panel.dispose()
        }
    }

    fun testEditorSaveReloadsTheOpenDiff() {
        val (oldBytes, newBytes) = createCellChangePair()
        val left = writeWorkbook("sync-before.xls", oldBytes)
        val right = writeWorkbook("sync-after.xls", newBytes)
        val diff = openPanel(left, right)
        val editor = XlsEditorPanel(project, right)
        try {
            awaitLoaded(diff)
            awaitEditor(editor)
            XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
            val before = diff.reloadCounterForTests()

            assertTrue(editor.editCellForTests(0, 0, "saved by the editor"))
            assertTrue(editor.saveBlocking())

            PlatformTestUtil.waitWithEventsDispatching(
                { "the diff did not reload after the editor save" },
                { diff.reloadCounterForTests() > before },
                30,
                null,
            )
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            assertEquals(
                "the save must reload the diff once, not twice",
                before + 1,
                diff.reloadCounterForTests(),
            )
        } finally {
            editor.dispose()
            diff.dispose()
        }
    }

    fun testWriteOutsideTheIdeReloadsTheOpenDiff() {
        val (oldBytes, newBytes) = createCellChangePair()
        val left = writeWorkbook("external-before.xls", oldBytes)
        val right = writeWorkbook("external-after.xls", newBytes)
        val panel = openPanel(left, right)
        try {
            awaitLoaded(panel)
            assertEquals("the pair has exactly one changed cell", 1, panel.changedCellsForTests())
            val reloads = panel.reloadCounterForTests()

            // What a revert in Local Changes does: the file is rewritten and refreshed, no notification.
            ApplicationManager.getApplication().runWriteAction {
                right.setBinaryContent(oldBytes)
            }

            PlatformTestUtil.waitWithEventsDispatching(
                { "the diff did not re-read a file changed outside the IDE" },
                { panel.reloadCounterForTests() > reloads },
                30,
                null,
            )
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            assertEquals("the external write reverted the change", 0, panel.changedCellsForTests())
            assertEquals("one reload per external write", reloads + 1, panel.reloadCounterForTests())
        } finally {
            panel.dispose()
        }
    }

    fun testReadOnlyWorkingCopyIsNotRevertible() {
        val (oldBytes, newBytes) = createCellChangePair()
        val left = writeWorkbook("readonly-before.xls", oldBytes)
        val right = writeWorkbook("readonly-after.xls", newBytes)
        val panel = openPanel(left, right)
        try {
            awaitLoaded(panel)
            ApplicationManager.getApplication().runWriteAction { right.isWritable = false }
            assertFalse(panel.canRevertForTests(DiffSide.RIGHT))
        } finally {
            ApplicationManager.getApplication().runWriteAction { right.isWritable = true }
            panel.dispose()
        }
    }

    fun testRevertSheetRenameWritesTheWorkingCopy() {
        val (oldBytes, newBytes) = createRenamedSheetPair()
        val left = writeWorkbook("rename-before.xls", oldBytes)
        val right = writeWorkbook("rename-after.xls", newBytes)
        val panel = openPanel(left, right)
        try {
            awaitLoaded(panel)
            assertEquals(
                listOf("Data", XlsViewerBundle.message("diff.sheet.rename", "Notes", "Заметки")),
                panel.sheetLabelsForTests(),
            )
            val plan = panel.sheetRenamePlanForTests(DiffSide.RIGHT, 1)
            assertNotNull(plan)
            assertEquals(RevertPlan.Kind.RENAMED_SHEET, plan!!.kind)

            assertTrue(panel.revertForTests(DiffSide.RIGHT, plan))
            assertEquals(listOf("Data", "Notes"), sheetNames(right))
            // Only the name was reverted; the edited cell of the first sheet is still there.
            assertEquals("2", parseSheet(right, "Data").cell(1, 1)?.text)
        } finally {
            panel.dispose()
        }
    }

    fun testRevertWholeDeletedSheetRestoresItsValues() {
        val (oldBytes, newBytes) = createDeletedSheetPair()
        val left = writeWorkbook("sheet-before.xls", oldBytes)
        val right = writeWorkbook("sheet-after.xls", newBytes)
        val panel = openPanel(left, right)
        try {
            awaitLoaded(panel)
            val plan = panel.sheetPlanForTests(DiffSide.RIGHT, 1)
            assertNotNull(plan)
            assertEquals(RevertPlan.Kind.DELETED_SHEET, plan!!.kind)

            assertTrue(panel.sheetRevertForTests(DiffSide.RIGHT, 1))
            assertEquals(listOf("Data", "Archive"), sheetNames(right))
            val restored = parseSheet(right, "Archive")
            assertEquals("kept", restored.cell(0, 0)?.text)
            assertEquals("42", restored.cell(0, 1)?.text)
        } finally {
            panel.dispose()
        }
    }

    fun testRowHeaderSelectionMirrorsAcrossBothGrids() {
        val (oldBytes, newBytes) = createCellChangePair()
        val left = writeWorkbook("multi-before.xls", oldBytes)
        val right = writeWorkbook("multi-after.xls", newBytes)
        val panel = openPanel(left, right)
        try {
            awaitLoaded(panel)
            val leftGrid = panel.gridForTests(DiffSide.LEFT)
            val rightGrid = panel.gridForTests(DiffSide.RIGHT)

            leftGrid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
            leftGrid.headerDragged(Axis.ROWS, 3)
            leftGrid.headerReleased()
            val dragged = HeaderSelection.span(Axis.ROWS, 1, 3)
            assertEquals(dragged, leftGrid.headerSelection)
            assertEquals(dragged, rightGrid.headerSelection)

            leftGrid.headerPressed(Axis.ROWS, 5, shift = false, toggle = true)
            val toggled = HeaderSelection(Axis.ROWS, listOf(1..3, 5..5))
            assertEquals(toggled, leftGrid.headerSelection)
            assertEquals(toggled, rightGrid.headerSelection)

            leftGrid.headerPressed(Axis.COLUMNS, 2, shift = false, toggle = false)
            val column = HeaderSelection.single(Axis.COLUMNS, 2)
            assertEquals(column, leftGrid.headerSelection)
            assertEquals(column, rightGrid.headerSelection)

            leftGrid.selectAllCells()
            assertNull(leftGrid.headerSelection)
            assertNull(rightGrid.headerSelection)
            val sheet = leftGrid.sheet!!
            val all = CellRange(0, 0, sheet.rowCount - 1, sheet.colCount - 1)
            assertEquals(all, leftGrid.selection)
            assertEquals(all, rightGrid.selection)
        } finally {
            panel.dispose()
        }
    }

    fun testRevertSelectedRowsWritesTheWorkingCopy() {
        val left = writeWorkbook("rows-multi-before.xls", twoChangedRowsWorkbook(changed = false))
        val right = writeWorkbook("rows-multi-after.xls", twoChangedRowsWorkbook(changed = true))
        val panel = openPanel(left, right)
        try {
            awaitLoaded(panel)
            val rightGrid = panel.gridForTests(DiffSide.RIGHT)
            rightGrid.headerPressed(Axis.ROWS, 1, shift = false, toggle = false)
            rightGrid.headerPressed(Axis.ROWS, 3, shift = false, toggle = true)
            assertEquals(HeaderSelection(Axis.ROWS, listOf(1..1, 3..3)), rightGrid.headerSelection)
            assertTrue(panel.canRevertForTests(DiffSide.RIGHT))

            val plan = panel.rowsRevertForTests(DiffSide.RIGHT, rightGrid.selectedRowRanges())
            assertNotNull(plan)
            assertEquals(RevertPlan.Kind.CELLS, plan!!.kind)
            assertEquals(2, plan.edits.size)

            assertTrue(panel.revertForTests(DiffSide.RIGHT, plan))
            val sheet = parse(right)
            assertEquals("old1", sheet.cell(1, 1)?.text)
            assertEquals("same2", sheet.cell(2, 1)?.text)
            assertEquals("old3", sheet.cell(3, 1)?.text)
            assertFalse(
                "the reverted workbook must match the other side",
                WorkbookDiffer.compare(document(left), document(right)).sheets.single().hasChanges,
            )
        } finally {
            panel.dispose()
        }
    }

    private fun openPanel(left: VirtualFile, right: VirtualFile): XlsDiffPanel {
        val factory = DiffContentFactory.getInstance()
        return XlsDiffPanel(
            project,
            factory.create(project, left),
            factory.create(project, right),
            "before",
            "after",
        )
    }

    private fun awaitLoaded(panel: XlsDiffPanel) {
        PlatformTestUtil.waitWithEventsDispatching(
            { "the diff was not loaded" },
            { panel.isLoadedForTests() },
            10,
            null,
        )
    }

    private fun awaitEditor(panel: XlsEditorPanel) {
        PlatformTestUtil.waitWithEventsDispatching(
            { "the workbook editor was not loaded" },
            { panel.currentSessionForTests() != null },
            20,
            null,
        )
    }

    private fun twoChangedRowsWorkbook(changed: Boolean): ByteArray = HSSFWorkbook().use { workbook ->
        val sheet = workbook.createSheet("Rows")
        val rows = listOf(
            listOf("H", "V"),
            listOf("r1", if (changed) "new1" else "old1"),
            listOf("r2", "same2"),
            listOf("r3", if (changed) "new3" else "old3"),
            listOf("r4", "same4"),
        )
        rows.forEachIndexed { rowIndex, values ->
            val row = sheet.createRow(rowIndex)
            values.forEachIndexed { col, text -> row.createCell(col).setCellValue(text) }
        }
        ByteArrayOutputStream().use { output ->
            workbook.write(output)
            output.toByteArray()
        }
    }

    private fun writeWorkbook(name: String, bytes: ByteArray): VirtualFile {
        val file = myFixture.tempDirFixture.createFile(name)
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(bytes)
        }
        return file
    }

    private fun parse(file: VirtualFile): SheetModel = document(file).sheets.single()

    private fun parseSheet(file: VirtualFile, name: String): SheetModel =
        document(file).sheets.first { it.name == name }

    private fun sheetNames(file: VirtualFile): List<String> = document(file).sheets.map { it.name }

    private fun document(file: VirtualFile): XlsDocument {
        val bytes = ApplicationManager.getApplication()
            .runReadAction(Computable { file.contentsToByteArray() })
        return WorkbookParser.open(bytes, Locale.US)
    }
}
