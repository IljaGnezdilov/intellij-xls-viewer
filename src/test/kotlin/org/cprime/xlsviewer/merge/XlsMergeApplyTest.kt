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
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.parse.WorkbookParseException
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.ui.cellAddress
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Rectangle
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

    // ------------------------------------------------------------ source panes

    fun testThreeWaySourcePanesShowEachSide() {
        // Ours edits (1,1) and theirs edits (2,2) away from the base: (1,1) is a real conflict -
        // both sides moved it - and every source keeps its own value there.
        val panel = openPanel(baseWorkbook(), sourcePaneOurs(), sourcePaneTheirs())
        try {
            awaitLoaded(panel)
            assertTrue("a three-way merge must build the base pane", panel.hasBasePaneForTests())
            assertEquals(1, panel.conflictCountForTests())
            assertEquals("1", panel.paneCellTextForTests(MergeSide.BASE, 1, 1))
            assertEquals("1o", panel.paneCellTextForTests(MergeSide.OURS, 1, 1))
            assertEquals("1t", panel.paneCellTextForTests(MergeSide.THEIRS, 1, 1))
        } finally {
            panel.dispose()
        }
    }

    fun testAutoTheirsSourceShowsItsOwnValue() {
        // (2,2) only theirs edited, so the result takes their value while every source pane
        // keeps showing what its own side holds at the aligned position.
        val panel = openPanel(baseWorkbook(), sourcePaneOurs(), sourcePaneTheirs())
        try {
            awaitLoaded(panel)
            assertEquals("q", panel.paneCellTextForTests(MergeSide.BASE, 2, 2))
            assertEquals("q", panel.paneCellTextForTests(MergeSide.OURS, 2, 2))
            assertEquals("q2", panel.paneCellTextForTests(MergeSide.THEIRS, 2, 2))
            assertEquals("q2", panel.cellTextForTests(2, 2))
        } finally {
            panel.dispose()
        }
    }

    fun testTwoWayMergeHasNoBasePane() {
        val ours = baseWorkbook()
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val panel = openPanelWithoutBase(ours, theirs)
        try {
            awaitLoaded(panel)
            assertFalse("a two-way merge must not build the base pane", panel.hasBasePaneForTests())
            assertNull(
                "a base lookup on a two-way merge must be null",
                panel.paneCellTextForTests(MergeSide.BASE, 1, 1),
            )
            assertEquals("1", panel.paneCellTextForTests(MergeSide.OURS, 1, 1))
            assertEquals("1t", panel.paneCellTextForTests(MergeSide.THEIRS, 1, 1))
        } finally {
            panel.dispose()
        }
    }

    fun testResolutionChangesTheResultButNotTheSourcePanes() {
        val panel = openPanel(baseWorkbook(), sourcePaneOurs(), sourcePaneTheirs())
        try {
            awaitLoaded(panel)
            panel.selectCellForTests(1, 1)
            panel.resolveSelectionForTests(MergeDecision.THEIRS)
            assertEquals(0, panel.conflictCountForTests())
            assertEquals("1t", panel.cellTextForTests(1, 1))
            // The sources are read-only witnesses: resolving must not touch what they show.
            assertEquals("1", panel.paneCellTextForTests(MergeSide.BASE, 1, 1))
            assertEquals("1o", panel.paneCellTextForTests(MergeSide.OURS, 1, 1))
            assertEquals("1t", panel.paneCellTextForTests(MergeSide.THEIRS, 1, 1))
        } finally {
            panel.dispose()
        }
    }

    fun testStatusAlwaysDescribesTheResultCell() {
        // (1,1) is the conflict cell of the fixture: ours "1o", theirs "1t", the unresolved
        // result "1o". Clicking the theirs pane must leave the status bar on the RESULT cell -
        // a status that read the clicked source would show its "1t" there.
        val panel = openPanel(baseWorkbook(), conflictOurs(), conflictTheirs())
        try {
            awaitLoaded(panel)
            panel.selectPaneCellForTests(MergeSide.THEIRS, 1, 1)
            val status = panel.statusTextForTests()
            assertTrue(
                "the status must show the result cell ${cellAddress(1, 1)}, got: $status",
                status.contains(cellAddress(1, 1)),
            )
            assertTrue("the status must show the result value `1o`, got: $status", status.contains("1o"))
            assertFalse("the status must not show the clicked source value `1t`, got: $status", status.contains("1t"))
        } finally {
            panel.dispose()
        }
    }

    fun testSourcePanesAreReadOnlyAndOnlyResultCarriesAMenu() {
        val threeWay = openPanel(baseWorkbook(), sourcePaneOurs(), sourcePaneTheirs())
        try {
            awaitLoaded(threeWay)
            assertPaneInteractivity(threeWay, withBase = true)
        } finally {
            threeWay.dispose()
        }
        // The same invariants on a two-way merge, which builds no base pane at all.
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val twoWay = openPanelWithoutBase(baseWorkbook(), theirs)
        try {
            awaitLoaded(twoWay)
            assertPaneInteractivity(twoWay, withBase = false)
        } finally {
            twoWay.dispose()
        }
    }

    fun testHeaderSelectionIsDisabledInEveryPane() {
        val panel = openPanel(baseWorkbook(), sourcePaneOurs(), sourcePaneTheirs())
        try {
            awaitLoaded(panel)
            for (side in listOf(null, MergeSide.BASE, MergeSide.OURS, MergeSide.THEIRS)) {
                val grid = panel.paneGridForTests(side)
                assertNotNull("the $side pane must exist", grid)
                assertFalse("header selection must be off in the $side pane", grid!!.headerSelectionEnabled)
                grid.selectCell(1, 1)
                val before = grid.selection
                grid.selectAllCells()
                grid.headerPressed(HeaderSelection.Axis.ROWS, 2, shift = false, toggle = false)
                grid.headerPressed(HeaderSelection.Axis.COLUMNS, 2, shift = false, toggle = false)
                assertNull("the $side pane must keep no header selection", grid.headerSelection)
                assertEquals("selectAllCells must be a no-op in the $side pane", before, grid.selection)
                assertEquals(1, grid.activeRow)
                assertEquals(1, grid.activeCol)
            }
        } finally {
            panel.dispose()
        }
    }

    // ------------------------------------------------------------ selection/scroll sync

    fun testSelectionSyncsFromResultToSources() {
        val panel = openPanel(baseWorkbook(), sourcePaneOurs(), sourcePaneTheirs())
        try {
            awaitLoaded(panel)
            // The conflict cell (1,1): selecting it in the result must reach every source pane,
            // because all four panes share one geometry.
            panel.selectCellForTests(1, 1)
            assertEquals(Pair(1, 1), panel.paneActiveCellForTests(null))
            assertEquals(Pair(1, 1), panel.paneActiveCellForTests(MergeSide.BASE))
            assertEquals(Pair(1, 1), panel.paneActiveCellForTests(MergeSide.OURS))
            assertEquals(Pair(1, 1), panel.paneActiveCellForTests(MergeSide.THEIRS))
        } finally {
            panel.dispose()
        }
    }

    fun testSourceClickMovesResult() {
        val panel = openPanel(baseWorkbook(), sourcePaneOurs(), sourcePaneTheirs())
        try {
            awaitLoaded(panel)
            // A click on a source pane (the auto-theirs cell) moves the result and the other
            // sources to the same cell: the sync is two-way.
            panel.selectPaneCellForTests(MergeSide.OURS, 2, 2)
            assertEquals(Pair(2, 2), panel.paneActiveCellForTests(null))
            assertEquals(Pair(2, 2), panel.paneActiveCellForTests(MergeSide.BASE))
            assertEquals(Pair(2, 2), panel.paneActiveCellForTests(MergeSide.OURS))
            assertEquals(Pair(2, 2), panel.paneActiveCellForTests(MergeSide.THEIRS))
        } finally {
            panel.dispose()
        }
    }

    fun testScrollSyncsAcrossPanes() {
        // A tall/wide sheet so the distant cell (30, 8) exists, and a small panel so every
        // viewport is smaller than the grid: selecting it really scrolls and the scroll has to
        // mirror to all four panes.
        val large = largeWorkbook()
        val panel = openPanel(large, large, large)
        try {
            awaitLoaded(panel)
            layoutPanel(panel, Dimension(300, 220))
            panel.selectCellForTests(30, 8)
            val result = panel.paneViewPositionForTests(null)
            assertNotNull("the result pane must report a view position", result)
            assertTrue(
                "selecting the distant cell must actually scroll, got $result",
                result!!.x != 0 || result.y != 0,
            )
            assertEquals(result, panel.paneViewPositionForTests(MergeSide.BASE))
            assertEquals(result, panel.paneViewPositionForTests(MergeSide.OURS))
            assertEquals(result, panel.paneViewPositionForTests(MergeSide.THEIRS))
        } finally {
            panel.dispose()
        }
    }

    fun testScrollToTheEndReachesTheLastRowAndColumnInEveryPane() {
        // A 313-row sheet in the merge window: the result bar can reach its end while the sources
        // still keep a few rows - and most of their width - of empty space under the last cell,
        // because the panes share one offset but not one viewport size (the sources row is about
        // 45 % of the split height and a third of its width). At the ends the edges must line up.
        val large = tallWideWorkbook()
        val panel = openPanel(large, large, large)
        try {
            awaitLoaded(panel)
            layoutPanel(panel, Dimension(1200, 800))
            val sheet = panel.paneGridForTests(null)?.sheet
            assertNotNull("the result grid must show the merged sheet", sheet)
            assertEquals("the fixture must span the reported 313 rows", 313, sheet!!.rowCount)
            val sides = listOf(null, MergeSide.BASE, MergeSide.OURS, MergeSide.THEIRS)
            // A drag of the result's scroll bars to the very end, as a user reaches the last cell.
            scrollToEnd(panel, null)
            for (side in sides) assertShowsTheSheetEnd(panel, side)
            // The same from a source pane: its own end must bring the other panes to theirs.
            scrollToEnd(panel, MergeSide.OURS)
            for (side in sides) assertShowsTheSheetEnd(panel, side)
        } finally {
            panel.dispose()
        }
    }

    fun testSyncDoesNotLoop() {
        val panel = openPanel(baseWorkbook(), sourcePaneOurs(), sourcePaneTheirs())
        try {
            awaitLoaded(panel)
            // Wrap every pane's selection callback with a counter, keeping the sync itself: one
            // user click must fire each pane's callback exactly once. A missing guard would
            // bounce A→B→A until the stack overflows; a broken guard shows up as a count above
            // one.
            val fired = linkedMapOf<String, Int>()
            val sides = listOf(
                "result" to null,
                "base" to MergeSide.BASE,
                "ours" to MergeSide.OURS,
                "theirs" to MergeSide.THEIRS,
            )
            for ((label, side) in sides) {
                val grid = panel.paneGridForTests(side)
                assertNotNull("pane $label must exist", grid)
                val original = grid!!.onSelectionChanged
                fired[label] = 0
                grid.onSelectionChanged = { range ->
                    fired[label] = fired.getValue(label) + 1
                    original?.invoke(range)
                }
            }
            panel.selectCellForTests(1, 1)
            for ((label, count) in fired) {
                assertEquals("pane $label must fire its selection callback exactly once", 1, count)
            }
        } finally {
            panel.dispose()
        }
    }

    fun testSelectionAndScrollSyncWorkWithoutBasePane() {
        // The same sync on a two-way merge: only the two sources and the result take part, and a
        // BASE lookup stays null everywhere.
        val ours = baseWorkbook()
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val panel = openPanelWithoutBase(ours, theirs)
        try {
            awaitLoaded(panel)
            assertFalse(panel.hasBasePaneForTests())
            panel.selectPaneCellForTests(MergeSide.THEIRS, 1, 1)
            assertEquals(Pair(1, 1), panel.paneActiveCellForTests(null))
            assertEquals(Pair(1, 1), panel.paneActiveCellForTests(MergeSide.OURS))
            assertEquals(Pair(1, 1), panel.paneActiveCellForTests(MergeSide.THEIRS))
            assertNull("a base lookup on a two-way merge must be null", panel.paneActiveCellForTests(MergeSide.BASE))
            val result = panel.paneViewPositionForTests(null)
            assertNotNull(result)
            assertEquals(result, panel.paneViewPositionForTests(MergeSide.OURS))
            assertEquals(result, panel.paneViewPositionForTests(MergeSide.THEIRS))
        } finally {
            panel.dispose()
        }
    }

    // ------------------------------------------------------------ narrow layout

    fun testNarrowEditorKeepsEveryPaneVisibleWithoutOverlap() {
        val panel = openPanel(baseWorkbook(), sourcePaneOurs(), sourcePaneTheirs())
        try {
            awaitLoaded(panel)
            assertBoundsSane(panel.paneBoundsForTests(600, 400), "600x400", 4)
            assertBoundsSane(panel.paneBoundsForTests(1200, 800), "1200x800", 4)
        } finally {
            panel.dispose()
        }
    }

    fun testTwoWayNarrowLayoutStaysUsable() {
        val ours = baseWorkbook()
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val panel = openPanelWithoutBase(ours, theirs)
        try {
            awaitLoaded(panel)
            val bounds = panel.paneBoundsForTests(600, 400)
            assertEquals("a two-way merge lays out the two sources and the result", 3, bounds.size)
            assertFalse("a two-way merge must not have a BASE pane", bounds.containsKey(MergeSide.BASE))
            assertBoundsSane(bounds, "600x400 two-way", 3)
        } finally {
            panel.dispose()
        }
    }

    /**
     * Every pane keeps a positive width and height, no two panes overlap, and the result spans
     * the sources row: the GridLayout cells add up to exactly the row width, so the sum of the
     * source widths is the sourcesRow width; a couple of pixels of tolerance cover rounding.
     */
    private fun assertBoundsSane(bounds: Map<MergeSide?, Rectangle>, label: String, expectedPanes: Int) {
        assertEquals("$label: unexpected pane count", expectedPanes, bounds.size)
        val panes = bounds.entries.toList()
        for ((side, rect) in panes) {
            val name = side?.name ?: "result"
            assertTrue("the $name pane must keep a width at $label, got $rect", rect.width > 0)
            assertTrue("the $name pane must keep a height at $label, got $rect", rect.height > 0)
        }
        for (i in panes.indices) {
            for (j in i + 1 until panes.size) {
                val (sideA, rectA) = panes[i]
                val (sideB, rectB) = panes[j]
                val nameA = sideA?.name ?: "result"
                val nameB = sideB?.name ?: "result"
                assertFalse(
                    "the $nameA and $nameB panes must not overlap at $label: $rectA vs $rectB",
                    rectA.intersects(rectB),
                )
            }
        }
        val result = bounds.getValue(null)
        val sourcesWidth = MergeSide.entries.sumOf { bounds[it]?.width ?: 0 }
        assertTrue(
            "the result pane must span the sources row at $label: result $result vs sources $sourcesWidth",
            result.width + 2 >= sourcesWidth,
        )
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

    /** A panel for a two-way merge: no base side at all, so no base pane is built. */
    private fun openPanelWithoutBase(ours: ByteArray, theirs: ByteArray): XlsMergePanel {
        val input = MergeInput(
            oursBytes = ours,
            baseBytes = null,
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

    /**
     * The interactivity invariants of a merge panel: every source pane is a read-only witness
     * (no cell editing, no context menu), and only the result grid keeps the conflict menu.
     * [withBase] picks the fixture: a two-way merge builds no base pane.
     */
    private fun assertPaneInteractivity(panel: XlsMergePanel, withBase: Boolean) {
        val sources = if (withBase) {
            listOf(MergeSide.BASE, MergeSide.OURS, MergeSide.THEIRS)
        } else {
            listOf(MergeSide.OURS, MergeSide.THEIRS)
        }
        for (side in sources) {
            val grid = panel.paneGridForTests(side)
            assertNotNull("the $side pane must exist", grid)
            assertFalse("the $side pane must not allow cell editing", grid!!.editingEnabled)
            assertNull("the $side pane must have no context menu", grid.onPopup)
        }
        val result = panel.paneGridForTests(null)
        assertNotNull("the result pane must exist", result)
        assertFalse("the result pane must not allow cell editing", result!!.editingEnabled)
        assertNotNull("the result pane must keep its conflict context menu", result.onPopup)
    }

    /**
     * Sizes [panel] and lays it out recursively so every scroll pane gets a real viewport and the
     * grid its preferred size, which is what makes a selected distant cell actually scroll.
     */
    private fun layoutPanel(panel: XlsMergePanel, size: Dimension) {
        panel.size = size
        fun layoutTree(component: Component) {
            if (component is Container) {
                component.doLayout()
                for (child in component.components) layoutTree(child)
            }
        }
        layoutTree(panel)
    }

    /** Drags both scroll bars of one pane to their maximum, as a user reaches the last cell. */
    private fun scrollToEnd(panel: XlsMergePanel, side: MergeSide?) {
        val name = side?.name ?: "result"
        for (vertical in listOf(true, false)) {
            val bar = panel.paneScrollBarForTests(side, vertical)
            assertNotNull("the $name pane must have a scroll bar", bar)
            bar!!.value = bar.maximum
        }
    }

    /**
     * The pane shows the bottom-right corner of its grid: no unscrolled tail is left after the
     * last row and column, whatever the viewport size of that pane is.
     */
    private fun assertShowsTheSheetEnd(panel: XlsMergePanel, side: MergeSide?) {
        val name = side?.name ?: "result"
        val grid = panel.paneGridForTests(side)
        assertNotNull("the $name pane must exist", grid)
        val visible = grid!!.visibleRect
        val height = grid.height
        val width = grid.width
        assertTrue(
            "the $name pane must reach the last row, visible $visible in a ${width}x$height grid",
            visible.y + visible.height >= height - 1,
        )
        assertTrue(
            "the $name pane must reach the last column, visible $visible in a ${width}x$height grid",
            visible.x + visible.width >= width - 1,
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

    /**
     * A single tall/wide sheet (40 rows × 12 columns), so a distant cell like (30, 8) exists and
     * the grid is larger than any test viewport: selecting it really scrolls.
     */
    private fun largeWorkbook(): ByteArray {
        val rows = (0 until 40).map { row -> (0 until 12).map { col -> "$row,$col" } }
        return xls("Data" to rows)
    }

    /**
     * A tall, wide sheet (313 rows × 30 columns): neither the vertical nor the horizontal end is
     * reachable without real scrolling in every pane.
     */
    private fun tallWideWorkbook(): ByteArray {
        val rows = (0 until 313).map { row -> (0 until 30).map { col -> "$row,$col" } }
        return xls("Data" to rows)
    }

    private fun conflictOurs(): ByteArray =
        xls("Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ), "Notes" to notesRows)

    private fun conflictTheirs(): ByteArray =
        xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)

    /** Ours of the source-pane fixture: the conflict at (1,1), (2,2) untouched from the base. */
    private fun sourcePaneOurs(): ByteArray =
        xls(
            "Data" to listOf(header, listOf("x", "1o", "p"), listOf("y", "2", "q"), rowZ),
            "Notes" to notesRows,
        )

    /** Theirs of the source-pane fixture: the conflict at (1,1) plus an auto-theirs edit at (2,2). */
    private fun sourcePaneTheirs(): ByteArray =
        xls(
            "Data" to listOf(header, listOf("x", "1t", "p"), listOf("y", "2", "q2"), rowZ),
            "Notes" to notesRows,
        )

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