package org.cprime.xlsviewer.edit

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.parse.WorkbookParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.Locale

class EditSessionTest {

    @Test
    fun `cell edits can be undone and redone`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        assertFalse(session.isModified)

        session.applyCell(0, 0, 0, CellValue.Number(9.0))
        assertTrue(session.isModified)
        assertTrue(session.canUndo)
        assertEquals("9", session.document.sheets.single().cell(0, 0)!!.text)
        assertEquals(CellKind.NUMBER, session.document.sheets.single().cell(0, 0)!!.kind)

        val undo = session.planUndo() as EditSession.UndoPlan.Cell
        assertTrue(session.commitUndoCell(undo.entry))
        assertEquals("1", session.document.sheets.single().cell(0, 0)!!.text)
        assertFalse(session.isModified)
        assertTrue(session.canRedo)

        val redo = session.planRedo() as EditSession.RedoPlan.Cell
        assertTrue(session.commitRedoCell(redo.entry))
        assertEquals("9", session.document.sheets.single().cell(0, 0)!!.text)
        assertTrue(session.isModified)

        session.commitSave(session.baselineBytes)
        assertFalse(session.isModified)
        assertFalse(session.canUndo)
        assertFalse(session.canRedo)
    }

    @Test
    fun `structural edits re-render the workbook and can be undone`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val plan = session.planStructural(WorkbookEdit.InsertRows(0, 0, 1))!!
        val rendered = WorkbookWriter.render(session.baselineBytes, plan.edits, Locale.US)
        val afterInsert = WorkbookParser.open(rendered, Locale.US)
        session.commitStructural(plan, afterInsert)

        assertTrue(session.isModified)
        assertEquals(null, session.document.sheets.single().cell(0, 0))
        assertEquals("1", session.document.sheets.single().cell(1, 0)?.text)

        val undo = session.planUndo() as EditSession.UndoPlan.Render
        val restored = WorkbookParser.open(
            WorkbookWriter.render(session.baselineBytes, undo.edits, Locale.US),
            Locale.US,
        )
        session.commitUndoRender(undo.entry, restored)
        assertEquals("1", session.document.sheets.single().cell(0, 0)?.text)
        assertFalse(session.isModified)
        assertTrue(session.canRedo)
    }

    @Test
    fun `unchanged value is a no-op`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        session.applyCell(0, 0, 0, CellValue.Number(1.0))
        assertFalse(session.isModified)
        assertFalse(session.canUndo)
    }

    private fun buildWorkbook(): ByteArray = HSSFWorkbook().use { workbook ->
        val sheet = workbook.createSheet("Data")
        sheet.createRow(0).createCell(0).setCellValue(1.0)
        sheet.getRow(0).createCell(1).setCellValue("text")
        ByteArrayOutputStream().use { output ->
            workbook.write(output)
            output.toByteArray()
        }
    }
}
