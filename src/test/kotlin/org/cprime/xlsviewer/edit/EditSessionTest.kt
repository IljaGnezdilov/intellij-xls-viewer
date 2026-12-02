package org.cprime.xlsviewer.edit

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.DateUtil
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.parse.WorkbookParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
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

    @Test
    fun `pasting a block applies values and formatting as one undo step`() {
        val bytes = buildStyledWorkbook()
        val document = WorkbookParser.open(bytes, Locale.US)
        val session = EditSession(Locale.US, bytes, document)
        val styled = document.sheets.single().cell(0, 0)!!
        assertNotEquals(0, styled.styleId)

        val block = ClipboardBlock(
            session.id,
            listOf(
                listOf(
                    ClipboardCell("copied", CellKind.TEXT, styleId = styled.styleId),
                    ClipboardCell("42", CellKind.NUMBER, numeric = 42.0, styleId = styled.styleId),
                ),
            ),
        )
        val result = session.applyPaste(0, 2, 0, block, applyFormatting = true)!!
        assertEquals(CellRange(2, 0, 2, 1), result.range)
        assertEquals(2, result.cellsChanged)
        assertFalse(result.clipped)

        val sheet = session.document.sheets.single()
        assertEquals("copied", sheet.cell(2, 0)!!.text)
        assertEquals("42", sheet.cell(2, 1)!!.text)
        assertEquals(styled.styleId, sheet.cell(2, 0)!!.styleId)
        assertEquals(styled.styleId, sheet.cell(2, 1)!!.styleId)
        assertTrue(session.isModified)

        val undo = session.planUndo() as EditSession.UndoPlan.Block
        assertTrue(session.commitUndoBlock(undo.entry))
        assertNull(session.document.sheets.single().cell(2, 0))
        assertNull(session.document.sheets.single().cell(2, 1))
        assertFalse(session.isModified)

        val redo = session.planRedo() as EditSession.RedoPlan.Block
        assertTrue(session.commitRedoBlock(redo.entry))
        assertEquals(styled.styleId, session.document.sheets.single().cell(2, 0)!!.styleId)
        assertEquals("copied", session.document.sheets.single().cell(2, 0)!!.text)
    }

    @Test
    fun `pasting from another workbook keeps the target formatting`() {
        val bytes = buildStyledWorkbook()
        val document = WorkbookParser.open(bytes, Locale.US)
        val session = EditSession(Locale.US, bytes, document)
        val styled = document.sheets.single().cell(0, 0)!!

        val block = ClipboardBlock(
            "another-workbook",
            listOf(listOf(ClipboardCell("9", CellKind.NUMBER, numeric = 9.0, styleId = 0))),
        )
        session.applyPaste(0, 0, 0, block, applyFormatting = false)

        val sheet = session.document.sheets.single()
        assertEquals("9", sheet.cell(0, 0)!!.text)
        assertEquals(styled.styleId, sheet.cell(0, 0)!!.styleId)
    }

    @Test
    fun `a block that does not fit is clipped`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val sheet = session.document.sheets.single()
        val block = ClipboardBlock(
            session.id,
            listOf(
                listOf(ClipboardCell("a", CellKind.TEXT), ClipboardCell("b", CellKind.TEXT)),
                listOf(ClipboardCell("c", CellKind.TEXT), ClipboardCell("d", CellKind.TEXT)),
            ),
        )

        val result = session.applyPaste(0, sheet.rowCount - 1, 0, block, applyFormatting = true)!!
        assertTrue(result.clipped)
        assertEquals(sheet.rowCount - 1, result.range.endRow)
        assertEquals(1, result.range.rowCount)
        assertEquals("a", session.document.sheets.single().cell(sheet.rowCount - 1, 0)!!.text)
        assertEquals(null, session.document.sheets.single().cell(sheet.rowCount, 0))
    }

    @Test
    fun `pasting a date without a date style keeps its per-cell format`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val serial = DateUtil.getExcelDate(LocalDate.of(2026, 12, 1))
        val block = ClipboardBlock(
            session.id,
            listOf(
                listOf(
                    ClipboardCell(
                        "01.12.2026",
                        CellKind.DATE,
                        numeric = serial,
                        styleId = 0,
                        formatOverride = "dd.MM.yyyy",
                    ),
                ),
            ),
        )
        session.applyPaste(0, 2, 0, block, applyFormatting = true)

        val pasted = session.document.sheets.single().cell(2, 0)!!
        assertEquals(CellKind.DATE, pasted.kind)
        assertEquals("01.12.2026", pasted.text)
        assertEquals("dd.MM.yyyy", pasted.formatOverride)

        // Saving replays the journal, so the date must survive the round trip.
        val saved = WorkbookParser.open(
            WorkbookWriter.render(session.baselineBytes, session.journalSnapshot(), Locale.US),
            Locale.US,
        ).sheets.single().cell(2, 0)!!
        assertEquals(CellKind.DATE, saved.kind)
        assertEquals("01.12.2026", saved.text)
    }

    @Test
    fun `pasting into another sheet of the same workbook keeps formatting`() {
        val bytes = buildTwoSheetWorkbook()
        val document = WorkbookParser.open(bytes, Locale.US)
        val session = EditSession(Locale.US, bytes, document)
        val styled = document.sheets.first().cell(0, 0)!!
        assertEquals(2, document.sheets.size)

        val block = ClipboardBlock(
            session.id,
            listOf(listOf(ClipboardCell("copied", CellKind.TEXT, styleId = styled.styleId))),
        )
        val result = session.applyPaste(1, 0, 0, block, applyFormatting = true)!!

        val second = session.document.sheets[1]
        assertEquals(CellRange(0, 0, 0, 0), result.range)
        assertEquals("copied", second.cell(0, 0)!!.text)
        assertEquals(styled.styleId, second.cell(0, 0)!!.styleId)
    }

    @Test
    fun `clearing formatting keeps the value and can be undone`() {
        val bytes = buildStyledWorkbook()
        val document = WorkbookParser.open(bytes, Locale.US)
        val session = EditSession(Locale.US, bytes, document)
        val styled = document.sheets.single().cell(0, 0)!!

        assertTrue(session.applyClearFormat(0, 0, 0, 0, 0))
        val cleared = session.document.sheets.single().cell(0, 0)!!
        assertEquals("styled", cleared.text)
        assertEquals(0, cleared.styleId)
        assertTrue(session.isModified)

        val undo = session.planUndo() as EditSession.UndoPlan.Block
        assertTrue(session.commitUndoBlock(undo.entry))
        assertEquals(styled.styleId, session.document.sheets.single().cell(0, 0)!!.styleId)
        assertFalse(session.isModified)
    }

    @Test
    fun `clearing formatting is a no-op for default cells`() {
        val bytes = buildStyledWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        assertFalse(session.applyClearFormat(0, 0, 0, 1, 1))
        assertFalse(session.isModified)
    }

    @Test
    fun `clearing values over a range keeps formatting`() {
        val bytes = buildStyledWorkbook()
        val document = WorkbookParser.open(bytes, Locale.US)
        val session = EditSession(Locale.US, bytes, document)
        val styled = document.sheets.single().cell(0, 0)!!

        assertTrue(session.applyClearValues(0, 0, 0, 0, 1))
        val sheet = session.document.sheets.single()
        assertEquals(CellKind.BLANK, sheet.cell(0, 0)!!.kind)
        assertEquals(styled.styleId, sheet.cell(0, 0)!!.styleId)
        assertNull(sheet.cell(0, 1))

        val undo = session.planUndo() as EditSession.UndoPlan.Block
        assertTrue(session.commitUndoBlock(undo.entry))
        assertEquals("styled", session.document.sheets.single().cell(0, 0)!!.text)
        assertEquals("plain", session.document.sheets.single().cell(0, 1)!!.text)
    }

    @Test
    fun `values can be pasted into a range`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val result = session.applyValues(
            0,
            1,
            1,
            listOf(listOf(CellValue.Text("a"), CellValue.Number(2.0))),
        )!!
        assertEquals(CellRange(1, 1, 1, 2), result.range)
        assertEquals("a", session.document.sheets.single().cell(1, 1)!!.text)
        assertEquals("2", session.document.sheets.single().cell(1, 2)!!.text)

        val undo = session.planUndo() as EditSession.UndoPlan.Block
        assertTrue(session.commitUndoBlock(undo.entry))
        assertNull(session.document.sheets.single().cell(1, 1))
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

    private fun buildStyledWorkbook(): ByteArray = HSSFWorkbook().use { workbook ->
        val sheet = workbook.createSheet("Data")
        val style = workbook.createCellStyle().apply {
            setFont(workbook.createFont().apply { bold = true })
        }
        sheet.createRow(0).createCell(0).apply {
            setCellValue("styled")
            cellStyle = style
        }
        sheet.getRow(0).createCell(1).setCellValue("plain")
        ByteArrayOutputStream().use { output ->
            workbook.write(output)
            output.toByteArray()
        }
    }

    private fun buildTwoSheetWorkbook(): ByteArray = HSSFWorkbook().use { workbook ->
        val first = workbook.createSheet("First")
        val style = workbook.createCellStyle().apply {
            setFont(workbook.createFont().apply { bold = true })
        }
        first.createRow(0).createCell(0).apply {
            setCellValue("styled")
            cellStyle = style
        }
        workbook.createSheet("Second").createRow(0).createCell(0).setCellValue("plain")
        ByteArrayOutputStream().use { output ->
            workbook.write(output)
            output.toByteArray()
        }
    }
}
