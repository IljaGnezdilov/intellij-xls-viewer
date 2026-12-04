package org.cprime.xlsviewer.edit

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.editor.XlsEditorPanel
import org.cprime.xlsviewer.tools.createFormattingSample
import java.io.ByteArrayOutputStream
import java.nio.file.Files

/**
 * The write path shared by the editor and the diff viewer: a locked file is not touched, a
 * successful write notifies the other views, and an editor with unsaved changes does not reload
 * behind the user's back.
 */
class WorkbookFileWriterTest : BasePlatformTestCase() {

    override fun tearDown() {
        XlsViewerSettings.getInstance().state.warnedAboutRewrite = false
        super.tearDown()
    }

    fun testSuccessfulWriteNotifiesListeners() {
        val file = writeSample("notify.xls")
        val events = ArrayList<String>()
        val listener = WorkbookWriteNotifier.Listener { written, origin ->
            events += "${written.name}|${origin ?: "none"}"
        }
        WorkbookWriteNotifier.addListener(listener)
        try {
            val bytes = file.contentsToByteArray()
            assertEquals(WorkbookFileWriter.Result.Ok, WorkbookFileWriter.write(file, bytes, "origin"))
            assertEquals(listOf("notify.xls|origin"), events)
        } finally {
            WorkbookWriteNotifier.removeListener(listener)
        }
    }

    fun testLockedFileIsNotWrittenAndDoesNotNotify() {
        val ioFile = Files.createTempFile("xls-viewer-locked", ".xls").toFile()
        ioFile.deleteOnExit()
        ioFile.writeBytes(createFormattingSample())
        try {
            val file = ApplicationManager.getApplication().runWriteAction(
                Computable { LocalFileSystem.getInstance().refreshAndFindFileByIoFile(ioFile) },
            )
            assertNotNull(file)
            assertTrue("the test file must become read-only", ioFile.setWritable(false))

            val events = ArrayList<String>()
            val listener = WorkbookWriteNotifier.Listener { written, _ -> events += written.name }
            WorkbookWriteNotifier.addListener(listener)
            try {
                val result = WorkbookFileWriter.write(file!!, byteArrayOf(1, 2, 3))
                assertEquals(WorkbookFileWriter.Result.Locked, result)
                assertEquals(
                    "the locked file must keep its content",
                    createFormattingSample().size,
                    ioFile.length().toInt(),
                )
                assertTrue("a refused write must not notify", events.isEmpty())
            } finally {
                WorkbookWriteNotifier.removeListener(listener)
            }
        } finally {
            ioFile.setWritable(true)
        }
    }

    fun testSavingOneEditorReloadsAnotherOnTheSameFile() {
        val file = writeSample("shared.xls")
        val first = XlsEditorPanel(project, file)
        val second = XlsEditorPanel(project, file)
        try {
            awaitSession(first)
            awaitSession(second)
            XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
            val loadsBeforeSave = second.loadCountForTests()

            assertTrue(first.editCellForTests(0, 0, "changed by the first panel"))
            assertTrue(first.saveBlocking())

            PlatformTestUtil.waitWithEventsDispatching(
                { "the second panel did not reload the saved file" },
                {
                    second.currentSessionForTests()?.document?.sheets?.first()?.cell(0, 0)?.text ==
                        "changed by the first panel"
                },
                30,
                null,
            )
            assertFalse("the reloaded panel must not look modified", second.isModified)
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            assertEquals(
                "the write must reload the neighbour once, not twice",
                loadsBeforeSave + 1,
                second.loadCountForTests(),
            )
        } finally {
            first.dispose()
            second.dispose()
        }
    }

    fun testWriteOutsideTheIdeReloadsTheViewer() {
        val file = writeSample("external.xls")
        val panel = XlsEditorPanel(project, file)
        try {
            awaitSession(panel)
            val loadsBeforeWrite = panel.loadCountForTests()

            // What a revert in Local Changes does: `git checkout` and a VFS refresh, no notification.
            writeOutsideTheIde(file, workbookBytes("reverted outside the IDE"))

            PlatformTestUtil.waitWithEventsDispatching(
                { "the viewer did not re-read a file changed outside the IDE" },
                {
                    panel.currentSessionForTests()?.document?.sheets?.firstOrNull()?.cell(0, 0)?.text ==
                        "reverted outside the IDE"
                },
                30,
                null,
            )
            assertFalse("the reloaded panel must not look modified", panel.isModified)
            assertEquals(loadsBeforeWrite + 1, panel.loadCountForTests())
        } finally {
            panel.dispose()
        }
    }

    fun testAnEditorWithUnsavedChangesKeepsThemWhenTheFileChangesOutsideTheIde() {
        val file = writeSample("external-modified.xls")
        val panel = XlsEditorPanel(project, file)
        try {
            awaitSession(panel)
            assertTrue(panel.editCellForTests(0, 0, "still editing"))
            val loadsBeforeWrite = panel.loadCountForTests()

            writeOutsideTheIde(file, workbookBytes("reverted outside the IDE"))

            PlatformTestUtil.waitWithEventsDispatching(
                { "the conflict did not appear in the status bar" },
                { panel.statusTextForTests().contains(XlsViewerBundle.message("status.modified.external")) },
                30,
                null,
            )
            assertTrue("the unsaved edit must survive", panel.isModified)
            assertEquals("the editor must not reload behind the user", loadsBeforeWrite, panel.loadCountForTests())
        } finally {
            panel.dispose()
        }
    }

    fun testAnEditorWithUnsavedChangesDoesNotReloadBehindTheUser() {
        val file = writeSample("modified.xls")
        val panel = XlsEditorPanel(project, file)
        try {
            awaitSession(panel)
            assertTrue(panel.editCellForTests(0, 0, "still editing"))

            val bytes = file.contentsToByteArray()
            assertEquals(WorkbookFileWriter.Result.Ok, WorkbookFileWriter.write(file, bytes, "another view"))

            assertTrue("the unsaved edit must survive", panel.isModified)
            assertTrue(
                "the conflict must be visible in the status bar",
                panel.statusTextForTests().contains(XlsViewerBundle.message("status.modified.external")),
            )
        } finally {
            panel.dispose()
        }
    }

    private fun writeSample(name: String): VirtualFile {
        val file = myFixture.tempDirFixture.createFile(name)
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(createFormattingSample())
        }
        return file
    }

    /** A plain VFS write: no [WorkbookFileWriter], no [WorkbookWriteNotifier] — like a VCS revert. */
    private fun writeOutsideTheIde(file: VirtualFile, bytes: ByteArray) {
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(bytes)
        }
    }

    private fun workbookBytes(text: String): ByteArray {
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

    private fun awaitSession(panel: XlsEditorPanel) {
        PlatformTestUtil.waitWithEventsDispatching(
            { "the workbook was not loaded" },
            { panel.currentSessionForTests() != null },
            10,
            null,
        )
    }
}
