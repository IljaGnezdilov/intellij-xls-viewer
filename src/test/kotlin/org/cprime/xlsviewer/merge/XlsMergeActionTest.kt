package org.cprime.xlsviewer.merge

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.XlsViewerSettings
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

/**
 * The standalone merge flow: [MergeInput.ofFiles] over real temp workbooks, the registration and
 * the setting gate of [XlsMergeAction], the typed-path resolution of [XlsMergeFilesDialog] and
 * the hosting of [XlsMergePanel] by [XlsMergeResultDialog] - which must not write anything
 * before the panel's Apply.
 */
class XlsMergeActionTest : BasePlatformTestCase() {

    private val gridRows = listOf(
        listOf("A", "B", "C"),
        listOf("x", "1", "p"),
        listOf("y", "2", "q"),
        listOf("z", "3", "r"),
    )

    fun testOfFilesBuildsTheInputFromThreeFiles() {
        val ours = createWorkbook("ours.xls")
        val base = createWorkbook("base.xls")
        val theirs = createWorkbook("theirs.xls")

        val input = MergeInput.ofFiles(project, ours, base, theirs)

        assertNotNull(input)
        assertSame("the result is written to ours", ours, input!!.outputFile)
        assertNotNull("the base side is read", input.baseBytes)
        assertEquals(ours.name, input.oursTitle)
        assertEquals(base.name, input.baseTitle)
        assertEquals(theirs.name, input.theirsTitle)
        val stamp = ApplicationManager.getApplication().runReadAction(Computable { ours.modificationStamp })
        assertEquals(stamp, input.stamp)
    }

    fun testOfFilesWithoutBaseIsTwoWay() {
        val ours = createWorkbook("ours.xls")
        val theirs = createWorkbook("theirs.xls")

        val input = MergeInput.ofFiles(project, ours, null, theirs)

        assertNotNull(input)
        assertNull(input!!.baseBytes)
    }

    fun testOfFilesRejectsANonWorkbook() {
        val ours = myFixture.tempDirFixture.createFile("notes.txt")
        ApplicationManager.getApplication().runWriteAction {
            ours.setBinaryContent("hello".encodeToByteArray())
        }
        val theirs = createWorkbook("theirs.xls")

        assertNull(MergeInput.ofFiles(project, ours, null, theirs))
    }

    fun testActionIsRegisteredInTools() {
        val action = ActionManager.getInstance().getAction("org.cprime.xlsviewer.merge.MergeWorkbooks")

        assertNotNull("the merge action is not registered", action)
        assertTrue("the merge action is not XlsMergeAction: $action", action is XlsMergeAction)
        assertEquals(
            "the action text must be resolved from the bundle, not the raw key",
            XlsViewerBundle.message("merge.action.title"),
            action!!.templatePresentation.text,
        )
    }

    fun testActionIsDisabledWhenTheMergeToolIsOff() {
        val settings = XlsViewerSettings.getInstance()
        val previous = settings.state.mergeToolEnabled
        try {
            settings.state.mergeToolEnabled = false
            assertFalse(XlsMergeAction().isEnabledNow())
        } finally {
            settings.state.mergeToolEnabled = previous
        }
    }

    fun testFilesDialogBuildsTheInputFromTypedPaths() {
        // Real files on the local filesystem: the dialog resolves a typed path through the VFS,
        // and the temp-dir fixture lives on a non-local filesystem that has no NIO path.
        val ours = createLocalWorkbook()
        val base = createLocalWorkbook()
        val theirs = createLocalWorkbook()
        val missing = ours.parentFile.toPath().resolve("no-such-workbook.xls").toString()
        val dialog = XlsMergeFilesDialog(project)
        try {
            dialog.setPathsForTests(ours.absolutePath, base.absolutePath, theirs.absolutePath)
            val input = dialog.buildInputForTests()
            assertNotNull(input)
            assertEquals(ours.name, input!!.oursTitle)
            assertNotNull("the base side is read", input.baseBytes)

            dialog.setPathsForTests(ours.absolutePath, "", missing)
            assertNull(dialog.buildInputForTests())
        } finally {
            dialog.disposeIfNeeded()
        }
    }

    fun testDoValidateKeepsTheDialogOpenOnAnInvalidPath() {
        // Real files on the local filesystem: doValidate resolves a typed path through the VFS,
        // and the temp-dir fixture lives on a non-local filesystem that has no NIO path.
        val ours = createLocalWorkbook()
        val theirs = createLocalWorkbook()
        val missing = ours.parentFile.toPath().resolve("no-such-workbook.xls").toString()
        val dialog = XlsMergeFilesDialog(project)
        try {
            // An unresolvable base path: doValidate must report the error and collect no input, so
            // the dialog stays open instead of closing on a broken selection (the old showAndGet
            // loop disposed the wrapper and crashed on the next showAndGet).
            dialog.setPathsForTests(ours.absolutePath, "", missing)
            assertNotNull("an unresolvable base path must be invalid", dialog.validateForTests())
            assertNull("no input may be collected while invalid", dialog.inputForTests)

            // Valid paths: doValidate succeeds and stores the input for showAndGetInput to return.
            dialog.setPathsForTests(ours.absolutePath, "", theirs.absolutePath)
            assertNull("valid paths must validate", dialog.validateForTests())
            assertNotNull("the input must be collected when valid", dialog.inputForTests)
            assertEquals(ours.name, dialog.inputForTests!!.oursTitle)
        } finally {
            dialog.disposeIfNeeded()
        }
    }

    fun testResultDialogHostsThePanelWithoutWriting() {
        val oursBytes = xls(gridRows)
        val ours = myFixture.tempDirFixture.createFile("merge-dialog.xls")
        ApplicationManager.getApplication().runWriteAction { ours.setBinaryContent(oursBytes) }
        val theirs = createWorkbook("theirs.xls")
        val input = MergeInput.ofFiles(project, ours, null, theirs)
        assertNotNull(input)

        val dialog = XlsMergeResultDialog(project, input!!)
        try {
            val panel = dialog.panelForTests()
            PlatformTestUtil.waitWithEventsDispatching(
                { "the merge panel was not loaded" },
                { panel.isLoadedForTests() },
                10,
                null,
            )
            assertTrue(panel.isLoadedForTests())
            val onDisk = ApplicationManager.getApplication().runReadAction(Computable { ours.contentsToByteArray() })
            assertTrue("opening the dialog must not write", oursBytes.contentEquals(onDisk))
        } finally {
            dialog.disposeIfNeeded()
        }
    }

    // ------------------------------------------------------------ helpers

    /** A temp `.xls` holding [gridRows], written through the VFS like the panel tests do. */
    private fun createWorkbook(name: String): VirtualFile {
        val file = myFixture.tempDirFixture.createFile(name)
        val bytes = xls(gridRows)
        ApplicationManager.getApplication().runWriteAction { file.setBinaryContent(bytes) }
        return file
    }

    /** A real `.xls` on the local filesystem, so the merge dialog can resolve it by its typed path. */
    private fun createLocalWorkbook(): File {
        val file = Files.createTempFile("xls-merge-", ".xls").toFile()
        file.deleteOnExit()
        file.writeBytes(xls(gridRows))
        return file
    }

    private fun xls(rows: List<List<String>>): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Data")
            rows.forEachIndexed { rowIndex, cells ->
                val row = sheet.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            val out = ByteArrayOutputStream()
            workbook.write(out)
            return out.toByteArray()
        } finally {
            workbook.close()
        }
    }
}