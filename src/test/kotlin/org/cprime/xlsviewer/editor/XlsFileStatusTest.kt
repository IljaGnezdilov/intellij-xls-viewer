package org.cprime.xlsviewer.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.FileStatusManager
import com.intellij.openapi.vcs.impl.FileStatusProvider
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.tools.createFormattingSample

/**
 * A workbook with unsaved edits must mark its tab modified (blue title), exactly like an edited
 * text file, and must drop the mark once the edits are saved or discarded.
 *
 * The platform takes the tab color from [FileStatusManager], not from
 * [com.intellij.openapi.fileEditor.FileEditor.isModified], so the plugin registers a
 * [FileStatusProvider] and refreshes the status on every dirty state change. Nothing here writes
 * the workbook except the explicit save in [testTabStatusFollowsTheDirtyState].
 */
class XlsFileStatusTest : BasePlatformTestCase() {

    private var warnedAboutRewrite = false

    override fun setUp() {
        super.setUp()
        warnedAboutRewrite = XlsViewerSettings.getInstance().state.warnedAboutRewrite
        // The platform test framework does not load plugin.xml, so the two extensions are
        // registered by hand: the editor provider opens the workbook through the platform, and the
        // status provider is what the tab color is derived from.
        FileEditorProvider.EP_FILE_EDITOR_PROVIDER.point
            .registerExtension(XlsFileEditorProvider(), testRootDisposable)
        FileStatusProvider.EP_NAME.getPoint(project)
            .registerExtension(XlsFileStatusProvider(project), testRootDisposable)
    }

    override fun tearDown() {
        try {
            XlsViewerSettings.getInstance().state.warnedAboutRewrite = warnedAboutRewrite
        } finally {
            super.tearDown()
        }
    }

    fun testCleanWorkbookKeepsItsVcsStatus() {
        val (file, _) = openWorkbook("status-clean.xls")
        try {
            assertNull(
                "a clean workbook must not claim a status, otherwise the VCS status is masked",
                XlsFileStatusProvider(project).getFileStatus(file),
            )
            assertNull(
                "files of other types must be left alone",
                XlsFileStatusProvider(project)
                    .getFileStatus(myFixture.tempDirFixture.createFile("status-clean.txt")),
            )
        } finally {
            close(file)
        }
    }

    fun testProviderMarksAnEditedWorkbook() {
        val (file, editor) = openWorkbook("status-edited.xls")
        try {
            assertTrue(editor.panelForTests().editCellForTests(0, 0, "edited"))

            assertSame(
                "an edited workbook must report MODIFIED",
                FileStatus.MODIFIED,
                XlsFileStatusProvider(project).getFileStatus(file),
            )
        } finally {
            close(file)
        }
    }

    fun testTabStatusFollowsTheDirtyState() {
        val (file, editor) = openWorkbook("status-tab.xls")
        try {
            val manager = FileStatusManager.getInstance(project)
            // Cache the clean status first: after the edit only the notification can invalidate it.
            assertSame(FileStatus.NOT_CHANGED, manager.getStatus(file))

            assertTrue(editor.panelForTests().editCellForTests(0, 0, "edited"))
            waitForStatus(manager, file, FileStatus.MODIFIED)

            XlsViewerSettings.getInstance().state.warnedAboutRewrite = true
            assertTrue("the workbook must be saved", editor.saveBlocking())
            waitForStatus(manager, file, FileStatus.NOT_CHANGED)
        } finally {
            close(file)
        }
    }

    fun testDiscardingTheEditsDropsTheModifiedStatus() {
        val (file, editor) = openWorkbook("status-discard.xls")
        try {
            val manager = FileStatusManager.getInstance(project)
            assertSame(FileStatus.NOT_CHANGED, manager.getStatus(file))

            assertTrue(editor.panelForTests().editCellForTests(0, 0, "dropped"))
            waitForStatus(manager, file, FileStatus.MODIFIED)

            editor.discardChanges()
            waitForStatus(manager, file, FileStatus.NOT_CHANGED)
        } finally {
            close(file)
        }
    }

    fun testClosingAnEditedWorkbookDropsTheModifiedStatus() {
        val (file, editor) = openWorkbook("status-close.xls")
        try {
            val manager = FileStatusManager.getInstance(project)
            assertSame(FileStatus.NOT_CHANGED, manager.getStatus(file))

            assertTrue(editor.panelForTests().editCellForTests(0, 0, "closed"))
            waitForStatus(manager, file, FileStatus.MODIFIED)
        } finally {
            close(file)
        }
        waitForStatus(FileStatusManager.getInstance(project), file, FileStatus.NOT_CHANGED)
    }

    private fun openWorkbook(name: String): Pair<VirtualFile, XlsFileEditor> {
        val file = myFixture.tempDirFixture.createFile(name)
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(createFormattingSample())
            // The platform's test editor manager opens a non-text editor only through this key;
            // without it the file is opened as text and a binary workbook has no document.
            file.putUserData(FileEditorProvider.KEY, XlsFileEditorProvider())
        }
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
        return file to editor!!
    }

    private fun waitForStatus(manager: FileStatusManager, file: VirtualFile, expected: FileStatus) {
        PlatformTestUtil.waitWithEventsDispatching(
            { "the status of ${file.name} did not become $expected" },
            { manager.getStatus(file) === expected },
            30,
            null,
        )
    }

    private fun close(file: VirtualFile) {
        val manager = FileEditorManager.getInstance(project)
        // Not `isFileOpen`: the platform's test editor manager tracks only text editors there.
        if (manager.getAllEditors(file).isNotEmpty()) manager.closeFile(file)
    }
}
