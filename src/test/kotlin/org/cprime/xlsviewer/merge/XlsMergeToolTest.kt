package org.cprime.xlsviewer.merge

import com.intellij.diff.DiffManagerEx
import com.intellij.diff.contents.DiffContent
import com.intellij.diff.contents.FileContent
import com.intellij.diff.merge.BinaryMergeRequest
import com.intellij.diff.merge.MergeContext
import com.intellij.diff.merge.MergeResult
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.parse.WorkbookParser
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * The merge tool registration and its [com.intellij.diff.merge.MergeTool.canShow] gate, with the
 * same request/context/file helpers the platform merge tests use: only public diff API
 * ([BinaryMergeRequest], [FileContent], [MergeContext]) is exercised. The wiring test drives
 * `createComponent` end to end - resolve all conflicts, apply through the panel and check that
 * the merge context receives [MergeResult.RESOLVED] and the merged workbook lands on disk.
 */
class XlsMergeToolTest : BasePlatformTestCase() {

    private val header = listOf("A", "B", "C")
    private val rowY = listOf("y", "2", "q")
    private val rowZ = listOf("z", "3", "r")

    fun testToolIsRegisteredBeforeTheBuiltInMergeViewers() {
        val tools = DiffManagerEx.getInstance().mergeTools
        val names = tools.map { it.javaClass.name }
        val ours = tools.indexOfFirst { it is XlsMergeTool }
        assertTrue("XlsMergeTool is not registered: $names", ours >= 0)

        val text = tools.indexOfFirst { it.javaClass.name.endsWith("TextMergeTool") }
        assertTrue("Built-in TextMergeTool is missing, the test cannot verify the order: $names", text >= 0)
        val binary = tools.indexOfFirst { it.javaClass.name.endsWith("BinaryMergeTool") }
        assertTrue("Built-in BinaryMergeTool is missing, the test cannot verify the order: $names", binary >= 0)
        assertTrue("XlsMergeTool must be selected before TextMergeTool: $names", ours < text)
        assertTrue("XlsMergeTool must be selected before BinaryMergeTool: $names", ours < binary)
    }

    fun testClaimsWorkbookConflict() {
        val file = myFixture.tempDirFixture.createFile("conflict.xls")
        val request = TestMergeRequest(listOf(baseWorkbook(), baseWorkbook(), baseWorkbook()), TestFileContent(file))
        assertTrue(XlsMergeTool().canShow(TestMergeContext(project), request))
    }

    fun testIgnoresNonWorkbookConflict() {
        val file = myFixture.tempDirFixture.createFile("notes.txt")
        val text = "hello".encodeToByteArray()
        val request = TestMergeRequest(listOf(text, text, text), TestFileContent(file))
        assertFalse(XlsMergeTool().canShow(TestMergeContext(project), request))
    }

    fun testIgnoresLfsPointerSide() {
        val file = myFixture.tempDirFixture.createFile("conflict.xls")
        val pointer = "version https://git-lfs.github.com/spec/v1\noid sha256:abc\nsize 100".encodeToByteArray()
        val request = TestMergeRequest(listOf(pointer, baseWorkbook(), baseWorkbook()), TestFileContent(file))
        assertFalse(XlsMergeTool().canShow(TestMergeContext(project), request))
    }

    fun testSettingReleasesTheConflict() {
        val file = myFixture.tempDirFixture.createFile("conflict.xls")
        val request = TestMergeRequest(listOf(baseWorkbook(), baseWorkbook(), baseWorkbook()), TestFileContent(file))
        val settings = XlsViewerSettings.getInstance()
        val previous = settings.state.mergeToolEnabled
        try {
            settings.state.mergeToolEnabled = false
            assertFalse(XlsMergeTool().canShow(TestMergeContext(project), request))
        } finally {
            settings.state.mergeToolEnabled = previous
        }
    }

    fun testCreateComponentBuildsThePanelAndAppliesThroughTheMergeContext() {
        // Ours and theirs both edit (1,1) away from the base: one conflict, resolved to theirs.
        val base = baseWorkbook()
        val ours = conflictWorkbook("1o")
        val theirs = conflictWorkbook("1t")
        val file = myFixture.tempDirFixture.createFile("merge-tool.xls")
        ApplicationManager.getApplication().runWriteAction { file.setBinaryContent(ours) }

        val context = TestMergeContext(project)
        val request = TestMergeRequest(listOf(ours, base, theirs), TestFileContent(file))
        val viewer = XlsMergeTool().createComponent(context, request)
        try {
            // LEFT/RIGHT/CANCEL have no resolve action: the platform would rewrite the output
            // with a raw setBinaryContent, bypassing the write guards.
            assertNull(viewer.getResolveAction(MergeResult.LEFT))
            assertNull(viewer.getResolveAction(MergeResult.RIGHT))
            assertNull(viewer.getResolveAction(MergeResult.CANCEL))
            assertNotNull(viewer.getResolveAction(MergeResult.RESOLVED))

            val panel = viewer.getComponent() as XlsMergePanel
            PlatformTestUtil.waitWithEventsDispatching(
                { "the merge panel was not loaded" },
                { panel.isLoadedForTests() },
                10,
                null,
            )
            panel.resolveAllForTests(MergeDecision.THEIRS)
            assertTrue(panel.applyForTests())

            assertEquals(MergeResult.RESOLVED, context.finished)
            assertEquals("1t", cellText(file, "Data", 1, 1))
        } finally {
            viewer.dispose()
        }
    }

    fun testDisposeReleasesThePanel() {
        val file = myFixture.tempDirFixture.createFile("dispose.xls")
        val request = TestMergeRequest(listOf(baseWorkbook(), baseWorkbook(), baseWorkbook()), TestFileContent(file))
        val viewer = XlsMergeTool().createComponent(TestMergeContext(project), request)
        val panel = viewer.getComponent() as XlsMergePanel
        PlatformTestUtil.waitWithEventsDispatching(
            { "the merge panel was not loaded" },
            { panel.isLoadedForTests() },
            10,
            null,
        )
        viewer.dispose()
        viewer.dispose()
    }

    // ------------------------------------------------------------ helpers

    /** The displayed text of one cell of the file as it is on disk after a write. */
    private fun cellText(file: VirtualFile, sheetName: String, row: Int, col: Int): String? {
        val bytes = ApplicationManager.getApplication().runReadAction(Computable { file.contentsToByteArray() })
        val document = WorkbookParser.open(bytes, Locale.getDefault())
        val sheet = document.sheets.first { it.name == sheetName }
        return sheet.cell(row, col)?.text
    }

    private fun conflictWorkbook(value: String): ByteArray =
        xls("Data" to listOf(header, listOf("x", value, "p"), rowY, rowZ))

    private fun baseWorkbook(): ByteArray =
        xls("Data" to listOf(header, listOf("x", "1", "p"), rowY, rowZ))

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

    /** Minimal [FileContent]: the output side of a binary merge request. */
    private class TestFileContent(private val file: VirtualFile) : FileContent, UserDataHolderBase() {
        override fun getFile(): VirtualFile = file
        override fun getContentType() = file.fileType
    }

    /**
     * Minimal [BinaryMergeRequest] over the three sides and the output content; [applyResult]
     * only records the result, like the platform implementation does for [MergeResult.RESOLVED].
     */
    private class TestMergeRequest(
        private val sides: List<ByteArray>,
        private val output: FileContent,
    ) : BinaryMergeRequest() {
        var applied: MergeResult? = null
            private set

        override fun getByteContents(): List<ByteArray> = sides
        override fun getOutputContent(): FileContent = output
        override fun getContents(): List<DiffContent> = emptyList()
        override fun getContentTitles(): List<String> = listOf("ours", "base", "theirs")
        override fun getTitle(): String? = null
        override fun applyResult(result: MergeResult) {
            applied = result
        }
    }

    /** Minimal [MergeContext]: records the result the viewer finishes the merge with. */
    private class TestMergeContext(project: Project?) : MergeContext() {
        var finished: MergeResult? = null
            private set

        private val myProject = project

        override fun getProject(): Project? = myProject
        override fun finishMerge(result: MergeResult) {
            finished = result
        }

        override fun isFocusedInWindow(): Boolean = false
        override fun requestFocusInWindow() {}
    }
}
