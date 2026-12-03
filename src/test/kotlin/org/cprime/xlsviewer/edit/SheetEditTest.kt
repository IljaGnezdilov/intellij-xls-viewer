package org.cprime.xlsviewer.edit

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.WorkbookParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Sheet-level journal commands: rename, insert and delete, replayed by POI on both containers.
 * The editor runs every one of them through the same render/reparse pipeline as row and column
 * edits, so these tests work on bytes exactly like the save path.
 */
class SheetEditTest {

    @Test
    fun `renames a sheet in both containers`() {
        for (bytes in containers()) {
            val rendered = render(bytes, WorkbookEdit.RenameSheet(1, "Отчёты"))
            val document = parse(rendered)
            assertEquals(listOf("Data", "Отчёты", "Third"), document.sheets.map { it.name })
            assertEquals("second", document.sheets[1].cell(0, 0)?.text)
            assertEquals("third", document.sheets[2].cell(0, 0)?.text)
        }
    }

    @Test
    fun `renaming to the same name changes nothing`() {
        for (bytes in containers()) {
            val rendered = render(bytes, WorkbookEdit.RenameSheet(1, "Second"))
            assertEquals(listOf("Data", "Second", "Third"), parse(rendered).sheets.map { it.name })
        }
    }

    @Test
    fun `inserts a sheet at a position and at the end`() {
        for (bytes in containers()) {
            val inserted = parse(render(bytes, WorkbookEdit.InsertSheet(1, "Inserted")))
            assertEquals(listOf("Data", "Inserted", "Second", "Third"), inserted.sheets.map { it.name })
            assertEquals("second", inserted.sheets[2].cell(0, 0)?.text)

            val appended = parse(render(bytes, WorkbookEdit.InsertSheet(3, "Last")))
            assertEquals(listOf("Data", "Second", "Third", "Last"), appended.sheets.map { it.name })
            assertNull(appended.sheets[3].cell(0, 0))
        }
    }

    @Test
    fun `deletes a sheet and shifts the following ones`() {
        for (bytes in containers()) {
            val document = parse(render(bytes, WorkbookEdit.DeleteSheet(1)))
            assertEquals(listOf("Data", "Third"), document.sheets.map { it.name })
            assertEquals(1, document.sheets[1].index)
            assertEquals("third", document.sheets[1].cell(0, 0)?.text)
        }
    }

    @Test
    fun `refuses to delete the last sheet`() {
        for (workbook in listOf<Workbook>(HSSFWorkbook(), XSSFWorkbook())) {
            val bytes = singleSheetWorkbook(workbook)
            assertThrows(EditException::class.java) { render(bytes, WorkbookEdit.DeleteSheet(0)) }
        }
    }

    @Test
    fun `refuses to delete the last visible sheet`() {
        for (workbook in listOf<Workbook>(HSSFWorkbook(), XSSFWorkbook())) {
            val bytes = hiddenSheetWorkbook(workbook)
            assertThrows(EditException::class.java) { render(bytes, WorkbookEdit.DeleteSheet(0)) }
            // The hidden sheet itself may go: the visible one is not touched.
            assertEquals(
                listOf("Visible"),
                parse(render(bytes, WorkbookEdit.DeleteSheet(1))).sheets.map { it.name },
            )
        }
    }

    @Test
    fun `rejects invalid and duplicate sheet names`() {
        val bytes = containers().first()
        val invalid = listOf("", "   ", "a/b", "a:b", "a[b]", "'quoted", "quoted'", "History", "x".repeat(32))
        for (name in invalid) {
            assertThrows(EditException::class.java, { render(bytes, WorkbookEdit.RenameSheet(0, name)) }, "rename to '$name'")
            assertThrows(EditException::class.java, { render(bytes, WorkbookEdit.InsertSheet(3, name)) }, "insert '$name'")
        }
        assertThrows(EditException::class.java) { render(bytes, WorkbookEdit.RenameSheet(0, "second")) }
        assertThrows(EditException::class.java) { render(bytes, WorkbookEdit.InsertSheet(3, "Data")) }
        // A rename may change only the case of its own name.
        assertEquals("data", parse(render(bytes, WorkbookEdit.RenameSheet(0, "data"))).sheets[0].name)
    }

    @Test
    fun `formulas follow a rename in both containers`() {
        // BIFF8 stores sheet references in the extern sheet table, so the formula text follows
        // the new name as well; the `.xlsx` writer rewrites the references explicitly.
        for (workbook in listOf<Workbook>(HSSFWorkbook(), XSSFWorkbook())) {
            val renamed = parse(render(formulaWorkbook(workbook), WorkbookEdit.RenameSheet(0, "Inputs")))
            assertEquals("Inputs!A1", renamed.sheets[1].cell(0, 0)?.formula)
        }
    }

    @Test
    fun `sheet operations are journaled and undone without losing content`() {
        val bytes = containers().first()
        val session = EditSession(Locale.US, bytes, parse(bytes))

        val plan = session.planStructural(WorkbookEdit.InsertSheet(3, "Fourth"))!!
        session.commitStructural(plan, parse(render(bytes, plan.edits)))
        assertEquals(4, session.document.sheets.size)
        assertTrue(session.isModified)
        assertTrue(session.canUndo)

        val undo = session.planUndo() as EditSession.UndoPlan.Render
        assertTrue(undo.edits.isEmpty())
        session.commitUndoRender(undo.entry, parse(render(bytes, undo.edits)))
        assertEquals(3, session.document.sheets.size)
        assertFalse(session.isModified)

        val redo = session.planRedo() as EditSession.RedoPlan.Render
        session.commitRedoRender(redo.entry, parse(render(bytes, redo.edits)))
        assertEquals(4, session.document.sheets.size)
        assertTrue(session.isModified)

        val delete = session.planStructural(WorkbookEdit.DeleteSheet(0))!!
        session.commitStructural(delete, parse(render(bytes, delete.edits)))
        assertEquals(listOf("Second", "Third", "Fourth"), session.document.sheets.map { it.name })
    }

    @Test
    fun `plans reject a duplicate name and the last sheet`() {
        val bytes = containers().first()
        val session = EditSession(Locale.US, bytes, parse(bytes))
        assertNull(session.planStructural(WorkbookEdit.RenameSheet(0, "Second")))
        assertNull(session.planStructural(WorkbookEdit.RenameSheet(0, "Data")))
        assertNull(session.planStructural(WorkbookEdit.InsertSheet(0, "third")))
        assertNull(session.planStructural(WorkbookEdit.InsertSheet(0, "  ")))

        val single = singleSheetWorkbook(HSSFWorkbook())
        val singleSession = EditSession(Locale.US, single, parse(single))
        assertNull(singleSession.planStructural(WorkbookEdit.DeleteSheet(0)))
    }

    @Test
    fun `generates free sheet names`() {
        assertEquals("Sheet1", SheetNames.uniqueName("Sheet", emptyList()))
        assertEquals("Sheet3", SheetNames.uniqueName("Sheet", listOf("sheet1", "Sheet2")))
        assertEquals("Лист1", SheetNames.uniqueName("Лист", listOf("Данные")))
    }

    // ------------------------------------------------------------------ helpers

    private fun containers(): List<ByteArray> = listOf(workbook(HSSFWorkbook()), workbook(XSSFWorkbook()))

    private fun workbook(workbook: Workbook): ByteArray = try {
        workbook.createSheet("Data").createRow(0).createCell(0).setCellValue("first")
        workbook.createSheet("Second").createRow(0).createCell(0).setCellValue("second")
        workbook.createSheet("Third").createRow(0).createCell(0).setCellValue("third")
        writeOut(workbook)
    } finally {
        workbook.close()
    }

    private fun singleSheetWorkbook(workbook: Workbook): ByteArray = try {
        workbook.createSheet("Only").createRow(0).createCell(0).setCellValue("value")
        writeOut(workbook)
    } finally {
        workbook.close()
    }

    private fun hiddenSheetWorkbook(workbook: Workbook): ByteArray = try {
        workbook.createSheet("Visible").createRow(0).createCell(0).setCellValue("value")
        workbook.createSheet("Hidden").createRow(0).createCell(0).setCellValue("value")
        workbook.setSheetHidden(1, true)
        writeOut(workbook)
    } finally {
        workbook.close()
    }

    private fun formulaWorkbook(workbook: Workbook): ByteArray = try {
        workbook.createSheet("Data").createRow(0).createCell(0).setCellValue(1.0)
        workbook.createSheet("Calc").createRow(0).createCell(0).cellFormula = "Data!A1"
        writeOut(workbook)
    } finally {
        workbook.close()
    }

    private fun writeOut(workbook: Workbook): ByteArray = ByteArrayOutputStream().use { output ->
        workbook.write(output)
        output.toByteArray()
    }

    private fun render(bytes: ByteArray, edit: WorkbookEdit): ByteArray =
        WorkbookWriter.render(bytes, listOf(edit), Locale.US)

    private fun render(bytes: ByteArray, edits: List<WorkbookEdit>): ByteArray =
        WorkbookWriter.render(bytes, edits, Locale.US)

    private fun parse(bytes: ByteArray): XlsDocument = WorkbookParser.open(bytes, Locale.US)
}
