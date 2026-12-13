package org.cprime.xlsviewer.merge

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.editor.XlsFileEditor
import org.cprime.xlsviewer.editor.XlsFileEditorProvider
import org.cprime.xlsviewer.parse.WorkbookParseException
import org.cprime.xlsviewer.parse.WorkbookParser
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Merge panel tests: the three sides are parsed and merged in the background, then the result
 * grid, the sheet tabs and the conflict counter are built on the EDT. Resolution tests drive the
 * selection and the resolution hooks directly; the write tests drive [XlsMergePanel.applyForTests]
 * over a real temp file and re-parse what landed on disk.
 */
class XlsMergeApplyTest : BasePlatformTestCase() {

    private val header = listOf("A", "B", "C")
    private val rowX = listOf("x", "1", "p")
    private val rowY = listOf("y", "2", "q")
    private val rowZ = listOf("z", "3", "r")
    private val gridRows = listOf(header, rowX, rowY, rowZ)
    private val notesRows = listOf(listOf("N"), listOf("n1"))

    fun testLoadsTheThreeSidesAndShowsTheMergedSheet() {
        val panel = openPanel(baseWorkbook(), conflictOurs(), conflictTheirs())
        try {
            awaitLoaded(panel)
            assertTrue(panel.isLoadedForTests())
            assertNull(panel.failureForTests())
        } finally {
            panel.dispose()
        }
    }

    fun testCountsTheUnresolvedConflicts() {
        // Both sides edited (1,1) away from the base in different directions: one conflict.
        val panel = openPanel(baseWorkbook(), conflictOurs(), conflictTheirs())
        try {
            awaitLoaded(panel)
            assertEquals(1, panel.conflictCountForTests())
        } finally {
            panel.dispose()
        }
    }

    fun testSheetLabelsCoverRenamedInsertedAndDroppedSheets() {
        // Ours is the base; theirs renames Data to Main, deletes Notes and adds Extra.
        val theirs = xls("Main" to gridRows, "Extra" to listOf(listOf("e"), listOf("e1")))
        val panel = openPanel(baseWorkbook(), baseWorkbook(), theirs)
        try {
            awaitLoaded(panel)
            val labels = panel.sheetLabelsForTests()
            assertTrue(
                "the renamed sheet keeps the `old → new` label: $labels",
                labels.contains(XlsViewerBundle.message("diff.sheet.rename", "Data", "Main")),
            )
            assertTrue("the inserted sheet is listed: $labels", labels.contains("Extra"))
            assertTrue("the dropped sheet is listed: $labels", labels.contains("Notes"))
        } finally {
            panel.dispose()
        }
    }

    fun testBrokenBytesShowTheErrorCard() {
        val panel = openPanel(brokenBytes(), baseWorkbook(), conflictTheirs())
        try {
            PlatformTestUtil.waitWithEventsDispatching(
                { "the merge panel did not fail on broken bytes" },
                { panel.failureForTests() != null },
                10,
                null,
            )
            assertFalse(panel.isLoadedForTests())
            assertNotNull(panel.failureForTests())
        } finally {
            panel.dispose()
        }
    }

    fun testEmptyWorkbookShowsTheErrorCard() {
        // A workbook without a single worksheet must show the error card instead of coercing a
        // sheet index into an empty range, which used to throw on the EDT and leave the loading
        // card up forever.
        val empty = emptyWorkbook()
        val (panel, file) = openPanelWithOutput(empty, empty, empty)
        try {
            PlatformTestUtil.waitWithEventsDispatching(
                { "the merge panel did not fail on the empty workbook" },
                { panel.failureForTests() != null },
                10,
                null,
            )
            // The failure must come from the empty-sheet branch of onLoaded and not from an
            // earlier parse step: the zero-sheet fixture has to reach onLoaded with an empty
            // merged sheet list.
            val failure = panel.failureForTests()
            assertTrue(
                "expected the empty-workbook error, got: $failure",
                failure is WorkbookParseException &&
                    failure.message == XlsViewerBundle.message("error.empty"),
            )
            assertFalse(panel.isLoadedForTests())
            assertFalse("apply stays locked without a loaded merge", panel.applyAction.isEnabled)
            assertFalse(panel.applyForTests())
            // Nothing was written over the ours file.
            val onDisk =
                ApplicationManager.getApplication().runReadAction(Computable { file.contentsToByteArray() })
            assertTrue("the ours file must not be written", empty.contentEquals(onDisk))
        } finally {
            panel.dispose()
        }
    }

    fun testTakeOurValueResolvesTheConflict() {
        val panel = openPanel(baseWorkbook(), conflictOurs(), conflictTheirs())
        try {
            awaitLoaded(panel)
            panel.selectCellForTests(1, 1)
            panel.resolveSelectionForTests(MergeDecision.OURS)
            assertEquals(0, panel.conflictCountForTests())
            assertEquals("1o", panel.cellTextForTests(1, 1))
        } finally {
            panel.dispose()
        }
    }

    fun testTakeTheirValueResolvesTheConflict() {
        val panel = openPanel(baseWorkbook(), conflictOurs(), conflictTheirs())
        try {
            awaitLoaded(panel)
            panel.selectCellForTests(1, 1)
            panel.resolveSelectionForTests(MergeDecision.THEIRS)
            assertEquals(0, panel.conflictCountForTests())
            assertEquals("1t", panel.cellTextForTests(1, 1))
        } finally {
            panel.dispose()
        }
    }

    fun testAllOursResolvesTheConflictsOfEverySheet() {
        // Two conflicts in two worksheets; the bulk button is workbook-wide.
        val panel = openPanel(baseWorkbook(), twoConflictsOurs(), twoConflictsTheirs())
        try {
            awaitLoaded(panel)
            assertEquals(2, panel.conflictCountForTests())
            panel.resolveAllForTests(MergeDecision.OURS)
            assertEquals(0, panel.conflictCountForTests())
            assertEquals("1o", panel.cellTextForTests(1, 1))
        } finally {
            panel.dispose()
        }
    }

    fun testAllTheirsResolvesTheConflictsOfEverySheet() {
        val panel = openPanel(baseWorkbook(), twoConflictsOurs(), twoConflictsTheirs())
        try {
            awaitLoaded(panel)
            assertEquals(2, panel.conflictCountForTests())
            panel.resolveAllForTests(MergeDecision.THEIRS)
            assertEquals(0, panel.conflictCountForTests())
            assertEquals("1t", panel.cellTextForTests(1, 1))
        } finally {
            panel.dispose()
        }
    }

    fun testConflictNavigationKeepsTheCounter() {
        val panel = openPanel(baseWorkbook(), conflictOurs(), conflictTheirs())
        try {
            awaitLoaded(panel)
            panel.selectCellForTests(0, 0)
            panel.navigateConflictForTests(1)
            panel.navigateConflictForTests(-1)
            assertEquals(1, panel.conflictCountForTests())
        } finally {
            panel.dispose()
        }
    }

    // ------------------------------------------------------------ write path

    fun testCleanMergeWritesTheMergedResult() {
        // Ours is the base; theirs changes one cell away from it: no conflict, the value is taken.
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val (panel, file) = openPanelWithOutput(baseWorkbook(), baseWorkbook(), theirs)
        try {
            awaitLoaded(panel)
            assertEquals(0, panel.conflictCountForTests())
            assertTrue(panel.applyAction.isEnabled)
            assertTrue(panel.applyForTests())
            assertEquals("1t", cellText(file, "Data", 1, 1))
        } finally {
            panel.dispose()
        }
    }

    fun testUnresolvedConflictBlocksApply() {
        val (panel, file) = openPanelWithOutput(baseWorkbook(), conflictOurs(), conflictTheirs())
        try {
            awaitLoaded(panel)
            assertEquals(1, panel.conflictCountForTests())
            assertFalse("apply stays locked while a conflict is unresolved", panel.applyAction.isEnabled)
            assertFalse(panel.applyForTests())
            assertEquals("1o", cellText(file, "Data", 1, 1))
        } finally {
            panel.dispose()
        }
    }

    fun testResolveAllTheirsThenApplyWritesTheirValue() {
        val (panel, file) = openPanelWithOutput(baseWorkbook(), conflictOurs(), conflictTheirs())
        try {
            awaitLoaded(panel)
            panel.resolveAllForTests(MergeDecision.THEIRS)
            assertEquals(0, panel.conflictCountForTests())
            assertTrue(panel.applyAction.isEnabled)
            assertTrue(panel.applyForTests())
            assertEquals("1t", cellText(file, "Data", 1, 1))
        } finally {
            panel.dispose()
        }
    }

    fun testFileChangedOutsideBlocksApply() {
        // Two-way merge (no base) over the ours file; the input carries a stamp the file no longer
        // has, as if it changed on disk after the merge was opened.
        val ours = baseWorkbook()
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val file = myFixture.tempDirFixture.createFile("merge-stale.xls")
        ApplicationManager.getApplication().runWriteAction { file.setBinaryContent(ours) }
        val stamp = ApplicationManager.getApplication().runReadAction(Computable { file.modificationStamp })
        val panel = XlsMergePanel(
            project,
            MergeInput(ours, null, theirs, "ours", "base", "theirs", file, stamp + 1),
        ) {}
        try {
            awaitLoaded(panel)
            assertFalse("a file changed after the merge was opened must block apply", panel.applyForTests())
            assertEquals("1", cellText(file, "Data", 1, 1))
        } finally {
            panel.dispose()
        }
    }

    fun testModifiedOpenEditorBlocksApply() {
        // A clean merge (ours is the base) over a file that is open in the XLS editor with an
        // unsaved edit: the merge must refuse to write, exactly like the diff revert does, or the
        // editor would lose its journal to a result computed without it and overwrite the merge on
        // its next save.
        FileEditorProvider.EP_FILE_EDITOR_PROVIDER.point
            .registerExtension(XlsFileEditorProvider(), testRootDisposable)
        val ours = baseWorkbook()
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val file = myFixture.tempDirFixture.createFile("merge-modified-editor.xls")
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(ours)
            // The platform's test editor manager opens a non-text editor only through this key.
            file.putUserData(FileEditorProvider.KEY, XlsFileEditorProvider())
        }
        val editor = openInEditor(file)
        try {
            assertTrue(
                "the editor cell edit must succeed",
                editor.panelForTests().editCellForTests(0, 0, "unsaved"),
            )
            // The edit lives in the editor journal; the disk and its stamp are untouched, so the
            // merge input's stamp still matches and only the open-editor guard can block Apply.
            val stamp = ApplicationManager.getApplication().runReadAction(Computable { file.modificationStamp })
            // base == ours keeps the merge conflict-free (theirs alone changed one cell), so Apply
            // reaches the open-editor guard instead of stopping at the unresolved-conflict check.
            val panel = XlsMergePanel(
                project,
                MergeInput(ours, ours, theirs, "ours", "base", "theirs", file, stamp),
            ) {}
            try {
                awaitLoaded(panel)
                assertEquals(0, panel.conflictCountForTests())
                assertFalse("an open editor with unsaved changes must block apply", panel.applyForTests())
                // The disk still holds the ours bytes: nothing was written over the open editor.
                assertEquals("1", cellText(file, "Data", 1, 1))
            } finally {
                panel.dispose()
            }
        } finally {
            closeEditor(file)
        }
    }

    // ------------------------------------------------------------ helpers

    private fun openPanel(base: ByteArray, ours: ByteArray, theirs: ByteArray): XlsMergePanel {
        val input = MergeInput(
            oursBytes = ours,
            baseBytes = base,
            theirsBytes = theirs,
            oursTitle = "ours",
            baseTitle = "base",
            theirsTitle = "theirs",
            outputFile = null,
            stamp = 0L,
        )
        return XlsMergePanel(project, input) {}
    }

    /**
     * A panel whose merge writes back to a real temp file holding the ours bytes, with the input
     * stamp taken from the file right after it was written.
     */
    private fun openPanelWithOutput(
        base: ByteArray,
        ours: ByteArray,
        theirs: ByteArray,
    ): Pair<XlsMergePanel, VirtualFile> {
        val file = myFixture.tempDirFixture.createFile("merge-output.xls")
        ApplicationManager.getApplication().runWriteAction { file.setBinaryContent(ours) }
        val stamp = ApplicationManager.getApplication().runReadAction(Computable { file.modificationStamp })
        val input = MergeInput(
            oursBytes = ours,
            baseBytes = base,
            theirsBytes = theirs,
            oursTitle = "ours",
            baseTitle = "base",
            theirsTitle = "theirs",
            outputFile = file,
            stamp = stamp,
        )
        return XlsMergePanel(project, input) {} to file
    }

    /** The displayed text of one cell of the file as it is on disk after a write. */
    private fun cellText(file: VirtualFile, sheetName: String, row: Int, col: Int): String? {
        val bytes = ApplicationManager.getApplication().runReadAction(Computable { file.contentsToByteArray() })
        val document = WorkbookParser.open(bytes, Locale.getDefault())
        val sheet = document.sheets.first { it.name == sheetName }
        return sheet.cell(row, col)?.text
    }

    /** Opens [file] in the XLS editor through the platform and waits until its workbook is loaded. */
    private fun openInEditor(file: VirtualFile): XlsFileEditor {
        val editors = FileEditorManager.getInstance(project).openFile(file, true)
        val editor = editors.filterIsInstance<XlsFileEditor>().firstOrNull()
        assertNotNull(
            "the workbook was not opened in the XLS editor: ${editors.map { it.javaClass.simpleName }}",
            editor,
        )
        PlatformTestUtil.waitWithEventsDispatching(
            { "the workbook was not loaded" },
            { editor!!.panelForTests().currentSessionForTests() != null },
            10,
            null,
        )
        return editor!!
    }

    /** Closes the XLS editor of [file] if the platform still tracks one. */
    private fun closeEditor(file: VirtualFile) {
        val manager = FileEditorManager.getInstance(project)
        // Not `isFileOpen`: the platform's test editor manager tracks only text editors there.
        if (manager.getAllEditors(file).isNotEmpty()) manager.closeFile(file)
    }

    private fun awaitLoaded(panel: XlsMergePanel) {
        PlatformTestUtil.waitWithEventsDispatching(
            { "the merge panel was not loaded" },
            { panel.isLoadedForTests() },
            10,
            null,
        )
    }

    /** Bytes that start like no container at all, so the first parse fails. */
    private fun brokenBytes(): ByteArray = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)

    /** A valid workbook without a single worksheet, so the merge result has an empty sheet list. */
    private fun emptyWorkbook(): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val out = ByteArrayOutputStream()
            workbook.write(out)
            return out.toByteArray()
        } finally {
            workbook.close()
        }
    }

    private fun baseWorkbook(): ByteArray = xls("Data" to gridRows, "Notes" to notesRows)

    private fun conflictOurs(): ByteArray =
        xls("Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ), "Notes" to notesRows)

    private fun conflictTheirs(): ByteArray =
        xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)

    private fun twoConflictsOurs(): ByteArray =
        xls(
            "Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ),
            "Notes" to listOf(listOf("N"), listOf("n1o")),
        )

    private fun twoConflictsTheirs(): ByteArray =
        xls(
            "Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ),
            "Notes" to listOf(listOf("N"), listOf("n1t")),
        )

    private fun xls(vararg sheets: Pair<String, List<List<String>>>): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            for ((name, rows) in sheets) {
                val sheet = workbook.createSheet(name)
                rows.forEachIndexed { rowIndex, cells ->
                    val row = sheet.createRow(rowIndex)
                    cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
                }
            }
            val out = ByteArrayOutputStream()
            workbook.write(out)
            return out.toByteArray()
        } finally {
            workbook.close()
        }
    }
}