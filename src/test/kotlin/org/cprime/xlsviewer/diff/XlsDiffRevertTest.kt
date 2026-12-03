package org.cprime.xlsviewer.diff

import com.intellij.diff.DiffContentFactory
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createCellChangePair
import org.cprime.xlsviewer.tools.createRowAddedPair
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

    private fun writeWorkbook(name: String, bytes: ByteArray): VirtualFile {
        val file = myFixture.tempDirFixture.createFile(name)
        ApplicationManager.getApplication().runWriteAction {
            file.setBinaryContent(bytes)
        }
        return file
    }

    private fun parse(file: VirtualFile): SheetModel {
        val bytes = ApplicationManager.getApplication()
            .runReadAction(Computable { file.contentsToByteArray() })
        return WorkbookParser.open(bytes, Locale.US).sheets.single()
    }
}
