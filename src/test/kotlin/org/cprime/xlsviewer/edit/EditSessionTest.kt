package org.cprime.xlsviewer.edit

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.DateUtil
import org.cprime.xlsviewer.model.BorderKind
import org.cprime.xlsviewer.model.BorderSide
import org.cprime.xlsviewer.model.Borders
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellModel
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.FontModel
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.model.StyleTable
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.LineMetrics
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
    fun `a structural plan carries a list of journal commands as one undo step`() {
        val bytes = buildRowsWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val edits = listOf(
            WorkbookEdit.DeleteRows(0, 4, 2),
            WorkbookEdit.DeleteRows(0, 1, 2),
        )

        val plan = session.planStructural(edits)!!
        assertEquals(edits, plan.newEdits)
        assertEquals(edits, plan.edits, "the journal was empty before the plan")

        val rendered = WorkbookParser.open(
            WorkbookWriter.render(session.baselineBytes, plan.edits, Locale.US),
            Locale.US,
        )
        session.commitStructural(plan, rendered)
        assertEquals(edits, session.journalSnapshot())
        assertEquals(
            listOf("r0", "r3", "r6"),
            session.document.sheets.single().let { sheet -> (0..2).map { sheet.cell(it, 0)?.text } },
        )

        val undo = session.planUndo() as EditSession.UndoPlan.Render
        assertTrue(undo.edits.isEmpty())
        val restored = WorkbookParser.open(
            WorkbookWriter.render(session.baselineBytes, undo.edits, Locale.US),
            Locale.US,
        )
        session.commitUndoRender(undo.entry, restored)
        assertTrue(session.journalSnapshot().isEmpty(), "one undo must remove both journal commands")
        assertFalse(session.canUndo)
        assertTrue(session.canRedo)
        assertEquals("r5", session.document.sheets.single().cell(5, 0)?.text)

        val redo = session.planRedo() as EditSession.RedoPlan.Render
        assertEquals(edits, redo.edits)
        val redone = WorkbookParser.open(
            WorkbookWriter.render(session.baselineBytes, redo.edits, Locale.US),
            Locale.US,
        )
        session.commitRedoRender(redo.entry, redone)
        assertEquals(edits, session.journalSnapshot())
        assertEquals(
            listOf("r0", "r3", "r6"),
            session.document.sheets.single().let { sheet -> (0..2).map { sheet.cell(it, 0)?.text } },
        )
    }

    @Test
    fun `a structural plan is rejected for an empty or invalid list`() {
        val bytes = buildRowsWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        assertNull(session.planStructural(emptyList()))
        assertNull(
            session.planStructural(
                listOf(
                    WorkbookEdit.DeleteRows(0, 1, 1),
                    WorkbookEdit.ClearValues(0, 0, 0, 0, 0),
                ),
            ),
        )
        assertNull(session.planStructural(listOf(WorkbookEdit.DeleteRows(0, 1, 1), WorkbookEdit.DeleteRows(0, 0, 0))))
    }

    @Test
    fun `clearing values over several ranges is one undo step`() {
        val bytes = buildTwoRowStyledWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val styleId = session.document.sheets.single().cell(0, 0)!!.styleId
        assertNotEquals(0, styleId)

        assertTrue(
            session.applyClearValues(
                0,
                listOf(CellRange(2, 0, 2, 0), CellRange(0, 0, 0, 0)),
            ),
        )
        val cleared = session.document.sheets.single()
        assertEquals(CellKind.BLANK, cleared.cell(0, 0)!!.kind)
        assertEquals(styleId, cleared.cell(0, 0)!!.styleId)
        assertEquals(CellKind.BLANK, cleared.cell(2, 0)!!.kind)
        assertEquals("plain", cleared.cell(1, 0)?.text, "a row outside the ranges stays")
        assertEquals(
            listOf(
                WorkbookEdit.ClearValues(0, 0, 0, 0, 0),
                WorkbookEdit.ClearValues(0, 2, 2, 0, 0),
            ),
            session.journalSnapshot(),
            "journal edits follow ascending coordinates whatever order the ranges came in",
        )

        val undo = session.planUndo() as EditSession.UndoPlan.Block
        assertTrue(session.commitUndoBlock(undo.entry))
        val restored = session.document.sheets.single()
        assertEquals("styled0", restored.cell(0, 0)!!.text)
        assertEquals("styled2", restored.cell(2, 0)!!.text)
        assertFalse(session.isModified)
        assertFalse(session.canUndo)
    }

    @Test
    fun `clearing values over several ranges records nothing when no range changes a cell`() {
        val bytes = buildTwoRowStyledWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        assertFalse(session.applyClearValues(0, listOf(CellRange(1, 1, 1, 1), CellRange(3, 0, 3, 0))))
        assertFalse(session.isModified)

        assertTrue(session.applyClearValues(0, listOf(CellRange(2, 1, 2, 1), CellRange(1, 0, 1, 0))))
        assertEquals(
            listOf(WorkbookEdit.ClearValues(0, 1, 1, 0, 0)),
            session.journalSnapshot(),
            "only the range that changes a cell is recorded",
        )
    }

    @Test
    fun `clearing formatting over several ranges is one undo step`() {
        val bytes = buildTwoRowStyledWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val styleId = session.document.sheets.single().cell(0, 0)!!.styleId
        assertNotEquals(0, styleId)

        assertTrue(
            session.applyClearFormat(
                0,
                listOf(CellRange(2, 0, 2, 0), CellRange(0, 0, 0, 0)),
            ),
        )
        val cleared = session.document.sheets.single()
        assertEquals(0, cleared.cell(0, 0)!!.styleId)
        assertEquals("styled0", cleared.cell(0, 0)!!.text)
        assertEquals(0, cleared.cell(2, 0)!!.styleId)
        assertEquals("styled2", cleared.cell(2, 0)!!.text)
        assertEquals(
            listOf(
                WorkbookEdit.ClearFormat(0, 0, 0, 0, 0),
                WorkbookEdit.ClearFormat(0, 2, 2, 0, 0),
            ),
            session.journalSnapshot(),
        )

        val undo = session.planUndo() as EditSession.UndoPlan.Block
        assertTrue(session.commitUndoBlock(undo.entry))
        val restored = session.document.sheets.single()
        assertEquals(styleId, restored.cell(0, 0)!!.styleId)
        assertEquals(styleId, restored.cell(2, 0)!!.styleId)
        assertFalse(session.canUndo)
    }

    @Test
    fun `clearing formatting over several plain ranges records nothing`() {
        val bytes = buildTwoRowStyledWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        assertFalse(session.applyClearFormat(0, listOf(CellRange(1, 0, 1, 0), CellRange(3, 0, 3, 0))))
        assertFalse(session.isModified)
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
        val result = session.applyPaste(0, 2, 0, block, sameWorkbook = true)!!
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
        session.applyPaste(0, 0, 0, block, sameWorkbook = false)

        val sheet = session.document.sheets.single()
        assertEquals("9", sheet.cell(0, 0)!!.text)
        assertEquals(styled.styleId, sheet.cell(0, 0)!!.styleId)
    }

    @Test
    fun `a block pasted at the end grows the sheet instead of being clipped`() {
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

        val start = sheet.rowCount - 1
        val result = session.applyPaste(0, start, 0, block, sameWorkbook = true)!!
        assertFalse(result.clipped)
        assertEquals(start + 1, result.range.endRow)
        assertEquals(2, result.range.rowCount)
        val after = session.document.sheets.single()
        assertEquals("a", after.cell(start, 0)!!.text)
        assertEquals("d", after.cell(start + 1, 1)!!.text)
        assertEquals(after.usedRows + 1, after.rowCount, "the sheet ends with one empty spare row")
        assertTrue(after.hasTrailingBlankRow)
    }

    @Test
    fun `a paste is clipped only by the container limit`() {
        val bytes = buildWorkbook()
        val parsed = WorkbookParser.open(bytes, Locale.US)
        val limited = XlsDocument(parsed.sheets, parsed.warnings, parsed.date1904, maxRows = 51, maxCols = 12)
        val session = EditSession(Locale.US, bytes, limited)
        val block = ClipboardBlock(
            session.id,
            listOf(
                listOf(ClipboardCell("a", CellKind.TEXT)),
                listOf(ClipboardCell("b", CellKind.TEXT)),
                listOf(ClipboardCell("c", CellKind.TEXT)),
            ),
        )

        val result = session.applyPaste(0, 50, 0, block, sameWorkbook = true)!!
        assertTrue(result.clipped)
        assertEquals(1, result.range.rowCount)
        assertEquals("a", session.document.sheets.single().cell(50, 0)!!.text)
        assertEquals(51, session.document.sheets.single().rowCount, "the limit is not exceeded")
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
        session.applyPaste(0, 2, 0, block, sameWorkbook = true)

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
        val result = session.applyPaste(1, 0, 0, block, sameWorkbook = true)!!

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

    @Test
    fun `writing into the spare row adds a real row and moves the spare one down`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val before = session.document.sheets.single()
        val row = before.rowCount - 1
        assertTrue(before.hasTrailingBlankRow)
        assertNull(before.cell(row, 0))

        session.applyCell(0, row, 0, CellValue.Text("added"))

        val after = session.document.sheets.single()
        assertEquals("added", after.cell(row, 0)!!.text)
        assertEquals(before.rowCount + 1, after.rowCount, "the sheet grew by one row")
        assertEquals(after.rowCount - 1, after.usedRows, "the new row is part of the used range")
        assertTrue(after.hasTrailingBlankRow, "the spare row moved one position down")
    }

    @Test
    fun `writing into the spare column adds a real column and moves the spare one right`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val before = session.document.sheets.single()
        val col = before.colCount - 1
        assertTrue(before.hasTrailingBlankCol)

        session.applyCell(0, 0, col, CellValue.Text("right"))

        val after = session.document.sheets.single()
        assertEquals("right", after.cell(0, col)!!.text)
        assertEquals(before.colCount + 1, after.colCount, "the sheet grew by one column")
        assertTrue(after.hasTrailingBlankCol, "the spare column moved one position right")
    }

    @Test
    fun `undoing an edit in the spare row removes the row it added`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val before = session.document.sheets.single()
        val row = before.rowCount - 1
        session.applyCell(0, row, 0, CellValue.Text("temporary"))
        assertEquals(before.rowCount + 1, session.document.sheets.single().rowCount)

        val undo = session.planUndo() as EditSession.UndoPlan.Cell
        assertTrue(session.commitUndoCell(undo.entry))

        val after = session.document.sheets.single()
        assertNull(after.cell(row, 0))
        assertEquals(before.rowCount, after.rowCount, "the row added for the edit is gone again")
        assertTrue(after.hasTrailingBlankRow)
        assertFalse(session.isModified)
    }

    @Test
    fun `clearing the last value removes the appended row again`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val before = session.document.sheets.single()
        val row = before.rowCount - 1
        session.applyCell(0, row, 0, CellValue.Text("temporary"))
        assertEquals(before.rowCount + 1, session.document.sheets.single().rowCount)

        session.applyCell(0, row, 0, CellValue.Blank)

        assertEquals(before.rowCount, session.document.sheets.single().rowCount)
        assertTrue(session.document.sheets.single().hasTrailingBlankRow)
    }

    @Test
    fun `undoing a paste at the end restores the original extent`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val before = session.document.sheets.single()
        val block = ClipboardBlock(
            session.id,
            listOf(
                listOf(ClipboardCell("a", CellKind.TEXT), ClipboardCell("b", CellKind.TEXT)),
                listOf(ClipboardCell("c", CellKind.TEXT), ClipboardCell("d", CellKind.TEXT)),
            ),
        )
        assertTrue(session.applyPaste(0, before.rowCount - 1, 0, block, sameWorkbook = true) != null)
        assertTrue(session.document.sheets.single().rowCount > before.rowCount)

        val undo = session.planUndo() as EditSession.UndoPlan.Block
        assertTrue(session.commitUndoBlock(undo.entry))

        assertEquals(before.rowCount, session.document.sheets.single().rowCount)
    }

    @Test
    fun `a formatted blank cell keeps its row in the extent`() {
        val sheet = WorkbookParser.open(buildStyledWorkbook(), Locale.US).sheets.single()
        val row = sheet.rowCount - 1
        val styled = sheet.cell(0, 0)!!
        val blank = CellModel(row, 0, CellKind.BLANK, "", styled.styleId)

        val padded = sheet.withCell(row, 0, blank).padded(65_536, 256)

        assertEquals(row + 1, padded.usedRows, "a formatted blank is part of the layout")
        assertEquals(row + 2, padded.rowCount, "the row stays, one spare row follows it")
    }

    @Test
    fun `a session without a spare tail keeps the exact sheet extent`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US), spareTail = false)
        val before = session.document.sheets.single()
        val row = before.rowCount - 1

        session.applyCell(0, row, 0, CellValue.Text("last"))

        val after = session.document.sheets.single()
        assertEquals(before.rowCount, after.rowCount, "nothing was appended")
        assertEquals(before.colCount, after.colCount)
    }

    @Test
    fun `a sheet at the container limit gets no spare row`() {
        val bytes = buildWorkbook()
        val parsed = WorkbookParser.open(bytes, Locale.US)
        val limited = XlsDocument(parsed.sheets, parsed.warnings, parsed.date1904, maxRows = 50, maxCols = 12)
        val session = EditSession(Locale.US, bytes, limited)

        session.applyCell(0, 49, 0, CellValue.Text("last"))

        val after = session.document.sheets.single()
        assertEquals(50, after.rowCount)
        assertEquals(12, after.colCount)
        assertEquals("last", after.cell(49, 0)!!.text)
    }

    @Test
    fun `a sheet filled to its last row gets one empty row on load`() {
        val bytes = buildFullWorkbook()
        val parsed = WorkbookParser.open(bytes, Locale.US)
        val parsedSheet = parsed.sheets.single()
        assertEquals(50, parsedSheet.rowCount)
        assertEquals(50, parsedSheet.usedRows)

        val session = EditSession(Locale.US, bytes, parsed)

        val sheet = session.document.sheets.single()
        assertEquals(51, sheet.rowCount, "the editor appended the spare row")
        assertEquals(50, sheet.usedRows, "the spare row is not content")
        assertTrue(sheet.hasTrailingBlankRow)
        assertFalse(session.isModified, "the spare row is not a journal entry")
    }

    @Test
    fun `pasting from another workbook carries the formatting`() {
        val source = WorkbookParser.open(buildStyledWorkbook(), Locale.US).sheets.single()
        val bold = source.styles[source.cell(0, 0)!!.styleId].copy(index = 0)
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val block = ClipboardBlock(
            "another-workbook",
            listOf(
                listOf(
                    ClipboardCell("copied", CellKind.TEXT, styleIndex = 0),
                    ClipboardCell("42", CellKind.NUMBER, numeric = 42.0),
                ),
            ),
            styles = listOf(bold),
        )

        val result = session.applyPaste(0, 1, 0, block, sameWorkbook = false)!!

        assertEquals(2, result.cellsChanged)
        val sheet = session.document.sheets.single()
        val pasted = sheet.cell(1, 0)!!
        assertEquals("copied", pasted.text)
        assertTrue(pasted.styleId >= StyleTable.PORTABLE_BASE, "a pasted style has no XF record yet")
        assertEquals(bold, sheet.styles[pasted.styleId])
        assertEquals(0, sheet.cell(1, 1)!!.styleId, "a cell without a style keeps the target formatting")

        val undo = session.planUndo() as EditSession.UndoPlan.Block
        assertTrue(session.commitUndoBlock(undo.entry))
        assertNull(session.document.sheets.single().cell(1, 0))

        val redo = session.planRedo() as EditSession.RedoPlan.Block
        assertTrue(session.commitRedoBlock(redo.entry))
        val restored = session.document.sheets.single()
        assertEquals(bold, restored.styles[restored.cell(1, 0)!!.styleId])
    }

    @Test
    fun `a pasted portable style reaches the saved workbook`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val style = CellStyleModel(
            index = 0,
            font = FontModel("Courier New", 13f, bold = true, color = 0xFFFF0000.toInt()),
            fillColor = 0xFFFFFF00.toInt(),
            borders = Borders(left = BorderSide(BorderKind.MEDIUM, 0)),
            dataFormat = "0.00",
        )
        val block = ClipboardBlock(
            "another-workbook",
            listOf(listOf(ClipboardCell("1.5", CellKind.NUMBER, numeric = 1.5, styleIndex = 0))),
            styles = listOf(style),
        )

        session.applyPaste(0, 4, 2, block, sameWorkbook = false)

        val rendered = WorkbookWriter.render(session.baselineBytes, session.journalSnapshot(), Locale.US)
        val saved = WorkbookParser.open(rendered, Locale.US).sheets.single()
        val cell = saved.cell(4, 2)!!
        assertEquals("1.50", cell.text)
        assertTrue(cell.styleId < StyleTable.PORTABLE_BASE, "the saved workbook has a real XF record")
        val written = saved.styles[cell.styleId]
        assertEquals("Courier New", written.font.name)
        assertTrue(written.font.bold)
        assertEquals(0xFFFF0000.toInt(), written.font.color)
        assertEquals(0xFFFFFF00.toInt(), written.fillColor)
        assertEquals(BorderKind.MEDIUM, written.borders.left.kind)
        assertEquals("0.00", written.dataFormat)
        assertEquals(4, cell.row)
        assertEquals(2, cell.col)
    }

    @Test
    fun `pasting values only keeps the target formatting`() {
        val bytes = buildStyledWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val targetStyle = session.document.sheets.single().cell(0, 0)!!.styleId
        val block = ClipboardBlock(
            "another-workbook",
            listOf(listOf(ClipboardCell("new", CellKind.TEXT, styleIndex = 0))),
            styles = listOf(CellStyleModel(0, FontModel("Arial", 10f), fillColor = 0xFFFFFF00.toInt())),
        )

        session.applyPaste(0, 0, 0, block, sameWorkbook = false, mode = PasteMode.VALUES_ONLY)

        val cell = session.document.sheets.single().cell(0, 0)!!
        assertEquals("new", cell.text)
        assertEquals(targetStyle, cell.styleId)
    }

    @Test
    fun `pasting formatting only keeps the values`() {
        val bytes = buildStyledWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val block = ClipboardBlock(
            "another-workbook",
            listOf(listOf(ClipboardCell("ignored", CellKind.TEXT, styleIndex = 0))),
            styles = listOf(CellStyleModel(0, FontModel("Arial", 10f), fillColor = 0xFFFFFF00.toInt())),
        )

        session.applyPaste(0, 0, 0, block, sameWorkbook = false, mode = PasteMode.FORMAT_ONLY)
        session.applyPaste(0, 1, 1, block, sameWorkbook = false, mode = PasteMode.FORMAT_ONLY)

        val sheet = session.document.sheets.single()
        val filled = sheet.cell(0, 0)!!
        assertEquals("styled", filled.text, "the target value stays")
        assertEquals(0xFFFFFF00.toInt(), sheet.styles[filled.styleId].fillColor)

        val blank = sheet.cell(1, 1)!!
        assertEquals(CellKind.BLANK, blank.kind, "pasting a format creates a formatted empty cell")
        assertEquals(0xFFFFFF00.toInt(), sheet.styles[blank.styleId].fillColor)
    }

    @Test
    fun `an html table is typed and formatted`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val table = HtmlClipboard.decode(
            "<table><tr>" +
                "<td style='background-color:#FFFF00;font-weight:700'>42</td>" +
                "<td>text</td>" +
                "</tr></table>",
            Locale.US,
        )!!

        val result = session.applyHtml(0, 1, 0, table)!!

        assertEquals(2, result.cellsChanged)
        val sheet = session.document.sheets.single()
        val first = sheet.cell(1, 0)!!
        assertEquals(CellKind.NUMBER, first.kind)
        assertEquals("42", first.text)
        val style = sheet.styles[first.styleId]
        assertTrue(style.font.bold)
        assertEquals(0xFFFFFF00.toInt(), style.fillColor)
        assertEquals("text", sheet.cell(1, 1)!!.text)
        assertEquals(0, sheet.cell(1, 1)!!.styleId, "a cell without css keeps the target formatting")
    }

    @Test
    fun `an html date keeps its number format`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val serial = 46387.0
        val expected = DateUtil.getLocalDateTime(serial, false).toLocalDate()
            .format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.US))
        val table = HtmlClipboard.decode(
            "<table><tr><td x:num=\"$serial\" style='mso-number-format:\"dd.MM.yyyy\"'>$expected</td></tr></table>",
            Locale.US,
        )!!

        session.applyHtml(0, 1, 0, table)

        val cell = session.document.sheets.single().cell(1, 0)!!
        assertEquals(CellKind.DATE, cell.kind)
        assertEquals(expected, cell.text)
        assertEquals(serial, cell.numericValue)
    }

    @Test
    fun `pasting a block of the same workbook reuses the style records`() {
        val bytes = buildStyledWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val sheet = session.document.sheets.single()
        val styled = sheet.cell(0, 0)!!
        val block = ClipboardBlock(
            session.id,
            listOf(listOf(ClipboardCell("again", CellKind.TEXT, styleId = styled.styleId, styleIndex = 0))),
            styles = listOf(sheet.styles[styled.styleId].copy(index = 0)),
        )

        session.applyPaste(0, 2, 0, block, sameWorkbook = true)

        val pasted = session.document.sheets.single().cell(2, 0)!!
        assertEquals(styled.styleId, pasted.styleId, "an XF record of this workbook is reused as is")
    }

    @Test
    fun `a second paste from another workbook also carries its formatting`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val first = CellStyleModel(0, FontModel("Arial", 10f), fillColor = 0xFFFFFF00.toInt())
        val second = CellStyleModel(0, FontModel("Courier New", 12f), fillColor = 0xFF00FF00.toInt())

        session.applyPaste(
            0,
            1,
            0,
            ClipboardBlock(
                "first",
                listOf(listOf(ClipboardCell("one", CellKind.TEXT, styleIndex = 0))),
                styles = listOf(first),
            ),
            sameWorkbook = false,
        )
        session.applyPaste(
            0,
            2,
            0,
            ClipboardBlock(
                "second",
                listOf(listOf(ClipboardCell("two", CellKind.TEXT, styleIndex = 0))),
                styles = listOf(second),
            ),
            sameWorkbook = false,
        )

        val sheet = session.document.sheets.single()
        assertEquals(first, sheet.styles[sheet.cell(1, 0)!!.styleId], "the first paste keeps its style")
        assertEquals(second, sheet.styles[sheet.cell(2, 0)!!.styleId], "the second paste keeps its style")
    }

    @Test
    fun `a block pasted into a multi row selection is unpacked onto the selected rows`() {
        val bytes = buildRowsWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val before = session.document.sheets.single()
        val row2 = before.cell(2, 0)!!.text
        val row3 = before.cell(3, 0)!!.text
        val row5 = before.cell(5, 0)!!.text
        val block = ClipboardBlock(
            session.id,
            listOf(
                listOf(
                    ClipboardCell("a", CellKind.TEXT),
                    ClipboardCell("b", CellKind.TEXT),
                    ClipboardCell("c", CellKind.TEXT),
                ),
                listOf(
                    ClipboardCell("d", CellKind.TEXT),
                    ClipboardCell("e", CellKind.TEXT),
                    ClipboardCell("f", CellKind.TEXT),
                ),
            ),
        )

        val result = session.applyPaste(
            0,
            PasteTargets(rows = listOf(1, 4), cols = listOf(0, 1, 2)),
            block,
            sameWorkbook = true,
        )!!

        assertEquals(6, result.cellsChanged)
        assertFalse(result.clipped)
        val sheet = session.document.sheets.single()
        assertEquals(listOf("a", "b", "c"), (0..2).map { sheet.cell(1, it)?.text })
        assertEquals(listOf("d", "e", "f"), (0..2).map { sheet.cell(4, it)?.text })
        assertEquals(row2, sheet.cell(2, 0)!!.text)
        assertEquals(row3, sheet.cell(3, 0)!!.text)
        assertEquals(row5, sheet.cell(5, 0)!!.text)
        assertEquals("r6", sheet.cell(6, 0)!!.text)
        assertNull(sheet.cell(2, 1))
        assertNull(sheet.cell(3, 1))
        assertNull(sheet.cell(5, 1))

        val undo = session.planUndo() as EditSession.UndoPlan.Block
        assertTrue(session.commitUndoBlock(undo.entry))
        val restored = session.document.sheets.single()
        assertEquals("r1", restored.cell(1, 0)?.text)
        assertEquals("r4", restored.cell(4, 0)?.text)
        assertNull(restored.cell(1, 1))
        assertNull(restored.cell(4, 1))
        assertFalse(session.isModified)
        assertFalse(session.canUndo)

        val redo = session.planRedo() as EditSession.RedoPlan.Block
        assertTrue(session.commitRedoBlock(redo.entry))
        assertEquals("f", session.document.sheets.single().cell(4, 2)?.text)
    }

    @Test
    fun `a block taller than a multi row selection ignores the extra rows`() {
        val bytes = buildRowsWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val block = ClipboardBlock(
            session.id,
            listOf(
                listOf(ClipboardCell("a", CellKind.TEXT)),
                listOf(ClipboardCell("b", CellKind.TEXT)),
                listOf(ClipboardCell("c", CellKind.TEXT)),
            ),
        )

        val result = session.applyPaste(
            0,
            PasteTargets(rows = listOf(1, 4), cols = listOf(0)),
            block,
            sameWorkbook = true,
        )!!

        assertEquals(2, result.cellsChanged)
        assertFalse(result.clipped, "ignoring block rows past the selection is not sheet clipping")
        val sheet = session.document.sheets.single()
        assertEquals("a", sheet.cell(1, 0)!!.text)
        assertEquals("b", sheet.cell(4, 0)!!.text)
        assertEquals("r2", sheet.cell(2, 0)!!.text)
        assertEquals("r3", sheet.cell(3, 0)!!.text)
        assertEquals("r5", sheet.cell(5, 0)!!.text)
        assertEquals("r6", sheet.cell(6, 0)!!.text)
    }

    @Test
    fun `a shorter block leaves the remaining selected rows untouched`() {
        val bytes = buildRowsWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val block = ClipboardBlock(
            session.id,
            listOf(listOf(ClipboardCell("only", CellKind.TEXT))),
        )

        val result = session.applyPaste(
            0,
            PasteTargets(rows = listOf(1, 4), cols = listOf(0)),
            block,
            sameWorkbook = true,
        )!!

        assertEquals(1, result.cellsChanged)
        val sheet = session.document.sheets.single()
        assertEquals("only", sheet.cell(1, 0)!!.text)
        assertEquals("r4", sheet.cell(4, 0)!!.text)
    }

    @Test
    fun `pasting values only into a multi row selection keeps each target formatting`() {
        val bytes = buildTwoRowStyledWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val before = session.document.sheets.single()
        val firstStyle = before.cell(0, 0)!!.styleId
        val secondStyle = before.cell(2, 0)!!.styleId
        val block = ClipboardBlock(
            "another-workbook",
            listOf(
                listOf(ClipboardCell("x", CellKind.TEXT, styleIndex = 0)),
                listOf(ClipboardCell("y", CellKind.TEXT, styleIndex = 0)),
            ),
            styles = listOf(CellStyleModel(0, FontModel("Arial", 10f), fillColor = 0xFFFFFF00.toInt())),
        )

        session.applyPaste(
            0,
            PasteTargets(rows = listOf(0, 2), cols = listOf(0)),
            block,
            sameWorkbook = false,
            mode = PasteMode.VALUES_ONLY,
        )

        val sheet = session.document.sheets.single()
        assertEquals("x", sheet.cell(0, 0)!!.text)
        assertEquals("y", sheet.cell(2, 0)!!.text)
        assertEquals(firstStyle, sheet.cell(0, 0)!!.styleId)
        assertEquals(secondStyle, sheet.cell(2, 0)!!.styleId)
        assertEquals("plain", sheet.cell(1, 0)!!.text)
    }

    @Test
    fun `pasting formatting only into a multi row selection keeps every target value`() {
        val bytes = buildTwoRowStyledWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val plainStyle = session.document.sheets.single().cell(1, 0)!!.styleId
        val block = ClipboardBlock(
            "another-workbook",
            listOf(
                listOf(ClipboardCell("ignored", CellKind.TEXT, styleIndex = 0)),
                listOf(ClipboardCell("ignored too", CellKind.TEXT, styleIndex = 0)),
            ),
            styles = listOf(CellStyleModel(0, FontModel("Arial", 10f), fillColor = 0xFFFFFF00.toInt())),
        )

        session.applyPaste(
            0,
            PasteTargets(rows = listOf(0, 2), cols = listOf(0)),
            block,
            sameWorkbook = false,
            mode = PasteMode.FORMAT_ONLY,
        )

        val sheet = session.document.sheets.single()
        assertEquals("styled0", sheet.cell(0, 0)!!.text)
        assertEquals("styled2", sheet.cell(2, 0)!!.text)
        assertEquals(0xFFFFFF00.toInt(), sheet.styles[sheet.cell(0, 0)!!.styleId].fillColor)
        assertEquals(0xFFFFFF00.toInt(), sheet.styles[sheet.cell(2, 0)!!.styleId].fillColor)
        assertEquals("plain", sheet.cell(1, 0)!!.text)
        assertEquals(plainStyle, sheet.cell(1, 0)!!.styleId)
    }

    @Test
    fun `a block pasted into a multi column selection is unpacked onto the selected columns`() {
        val bytes = buildRowsWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val before = session.document.sheets.single()
        val row2Col0 = before.cell(2, 0)!!.text
        assertNull(before.cell(0, 2))
        val block = ClipboardBlock(
            session.id,
            listOf(
                listOf(ClipboardCell("a", CellKind.TEXT), ClipboardCell("b", CellKind.TEXT)),
                listOf(ClipboardCell("c", CellKind.TEXT), ClipboardCell("d", CellKind.TEXT)),
            ),
        )

        val result = session.applyPaste(
            0,
            PasteTargets(rows = listOf(0, 1), cols = listOf(1, 4)),
            block,
            sameWorkbook = true,
        )!!

        assertEquals(4, result.cellsChanged)
        val sheet = session.document.sheets.single()
        assertEquals("a", sheet.cell(0, 1)!!.text)
        assertEquals("b", sheet.cell(0, 4)!!.text)
        assertEquals("c", sheet.cell(1, 1)!!.text)
        assertEquals("d", sheet.cell(1, 4)!!.text)
        assertNull(sheet.cell(0, 2))
        assertNull(sheet.cell(0, 3))
        assertNull(sheet.cell(1, 2))
        assertNull(sheet.cell(1, 3))
        assertNull(sheet.cell(2, 1))
        assertNull(sheet.cell(2, 4))
        assertEquals(row2Col0, sheet.cell(2, 0)!!.text)
    }

    @Test
    fun `typed values pasted into a multi row selection follow the targets`() {
        val bytes = buildRowsWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val result = session.applyValues(
            0,
            PasteTargets(rows = listOf(1, 4), cols = listOf(0, 1)),
            listOf(
                listOf(CellValue.Text("a"), CellValue.Text("b")),
                listOf(CellValue.Text("c"), CellValue.Text("d")),
            ),
        )!!

        assertEquals(4, result.cellsChanged)
        val sheet = session.document.sheets.single()
        assertEquals("a", sheet.cell(1, 0)!!.text)
        assertEquals("b", sheet.cell(1, 1)!!.text)
        assertEquals("c", sheet.cell(4, 0)!!.text)
        assertEquals("d", sheet.cell(4, 1)!!.text)
        assertEquals("r2", sheet.cell(2, 0)!!.text)
    }

    @Test
    fun `row heights are applied to the model and recorded as one journal command`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val after = LineMetrics.editableRowHeightPx(30f)

        assertTrue(session.applyRowHeights(0, listOf(1), 30f))

        assertEquals(after, session.document.sheets.single().rowHeights[1], 0.001f)
        assertEquals(
            listOf<WorkbookEdit>(WorkbookEdit.SetRowHeights(0, listOf(1), after)),
            session.journalSnapshot(),
        )
        assertTrue(session.isModified)
        assertTrue(session.canUndo)

        val undo = session.planUndo() as EditSession.UndoPlan.LineSize
        assertTrue(session.commitUndoLineSize(undo.entry))
        assertTrue(session.canRedo)
        assertTrue(session.applyRowHeights(0, listOf(1), 30f))
        assertFalse(session.canRedo, "a new edit clears the redo stack")
    }

    @Test
    fun `column widths are applied to the model and recorded as one journal command`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val after = LineMetrics.editableColumnWidthPx(120f)

        assertTrue(session.applyColumnWidths(0, listOf(2), 120f))

        assertEquals(after, session.document.sheets.single().colWidths[2], 0.001f)
        assertEquals(
            listOf<WorkbookEdit>(WorkbookEdit.SetColumnWidths(0, listOf(2), after)),
            session.journalSnapshot(),
        )
        assertTrue(session.isModified)
        assertTrue(session.canUndo)

        val undo = session.planUndo() as EditSession.UndoPlan.LineSize
        assertTrue(session.commitUndoLineSize(undo.entry))
        assertTrue(session.canRedo)
    }

    @Test
    fun `resetting a row height writes the sheet default`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val defaultHeight = session.document.sheets.single().defaultRowHeightPx
        val afterSet = LineMetrics.editableRowHeightPx(30f)
        assertTrue(session.applyRowHeights(0, listOf(0), 30f))

        assertTrue(session.applyRowHeights(0, listOf(0), null))

        assertEquals(defaultHeight, session.document.sheets.single().rowHeights[0], 0.001f)
        assertEquals(
            listOf(
                WorkbookEdit.SetRowHeights(0, listOf(0), afterSet),
                WorkbookEdit.SetRowHeights(0, listOf(0), null),
            ),
            session.journalSnapshot(),
        )

        val undo = session.planUndo() as EditSession.UndoPlan.LineSize
        assertTrue(session.commitUndoLineSize(undo.entry))
        assertEquals(afterSet, session.document.sheets.single().rowHeights[0], 0.001f)
        assertEquals(
            listOf<WorkbookEdit>(WorkbookEdit.SetRowHeights(0, listOf(0), afterSet)),
            session.journalSnapshot(),
        )
    }

    @Test
    fun `resetting a column width writes the sheet default`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val defaultWidth = session.document.sheets.single().defaultColWidthPx
        val afterSet = LineMetrics.editableColumnWidthPx(150f)
        assertTrue(session.applyColumnWidths(0, listOf(3), 150f))

        assertTrue(session.applyColumnWidths(0, listOf(3), null))

        assertEquals(defaultWidth, session.document.sheets.single().colWidths[3], 0.001f)
        assertEquals(
            listOf(
                WorkbookEdit.SetColumnWidths(0, listOf(3), afterSet),
                WorkbookEdit.SetColumnWidths(0, listOf(3), null),
            ),
            session.journalSnapshot(),
        )
    }

    @Test
    fun `a line size edit that changes nothing is a no-op`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val defaultWidth = session.document.sheets.single().defaultColWidthPx

        assertFalse(session.applyRowHeights(0, listOf(0), null), "an untouched row already has the default height")
        assertFalse(session.applyColumnWidths(0, listOf(0), null), "an untouched column already has the default width")
        assertFalse(session.isModified)
        assertFalse(session.canUndo)

        assertTrue(session.applyRowHeights(0, listOf(1), 30f))
        val journal = session.journalSnapshot()
        assertFalse(session.applyRowHeights(0, listOf(1), 30f), "the row already has that height")
        assertFalse(session.applyColumnWidths(0, listOf(1), defaultWidth), "the column already has that width")
        assertEquals(journal, session.journalSnapshot())
        assertTrue(session.canUndo)
        assertTrue(session.isModified)
    }

    @Test
    fun `line size indexes outside the sheet are dropped and duplicates collapse`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val sheet = session.document.sheets.single()
        val after = LineMetrics.editableRowHeightPx(24f)

        assertFalse(session.applyRowHeights(0, listOf(-1, sheet.rowCount, 999), 24f))
        assertFalse(session.applyColumnWidths(1, listOf(0), 100f), "there is no such sheet")
        assertFalse(session.isModified)
        assertFalse(session.canUndo)

        assertTrue(session.applyRowHeights(0, listOf(sheet.rowCount + 1, 2, -3, 1, 2), 24f))

        assertEquals(
            listOf<WorkbookEdit>(WorkbookEdit.SetRowHeights(0, listOf(1, 2), after)),
            session.journalSnapshot(),
            "only valid indexes are kept, deduplicated and sorted",
        )
        assertEquals(after, session.document.sheets.single().rowHeights[1], 0.001f)
        assertEquals(after, session.document.sheets.single().rowHeights[2], 0.001f)
    }

    @Test
    fun `a row height edit is undone and redone`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val before = session.document.sheets.single().rowHeights[1]
        val after = LineMetrics.editableRowHeightPx(30f)
        assertTrue(session.applyRowHeights(0, listOf(1), 30f))

        val undo = session.planUndo() as EditSession.UndoPlan.LineSize
        val entry = undo.entry
        assertEquals(0, entry.sheetIndex)
        assertEquals(HeaderSelection.Axis.ROWS, entry.axis)
        assertEquals(listOf(EditSession.LineChange(1, before, after)), entry.changes)
        assertTrue(session.commitUndoLineSize(entry))
        assertEquals(before, session.document.sheets.single().rowHeights[1], 0.001f)
        assertTrue(session.journalSnapshot().isEmpty())
        assertFalse(session.canUndo)
        assertFalse(session.isModified)
        assertTrue(session.canRedo)

        val redo = session.planRedo() as EditSession.RedoPlan.LineSize
        assertTrue(session.commitRedoLineSize(redo.entry))
        assertEquals(after, session.document.sheets.single().rowHeights[1], 0.001f)
        assertEquals(
            listOf<WorkbookEdit>(WorkbookEdit.SetRowHeights(0, listOf(1), after)),
            session.journalSnapshot(),
        )
        assertTrue(session.isModified)
        assertTrue(session.canUndo)
        assertFalse(session.canRedo)
    }

    @Test
    fun `a column width edit is undone and redone`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val before = session.document.sheets.single().colWidths[2]
        val after = LineMetrics.editableColumnWidthPx(120f)
        assertTrue(session.applyColumnWidths(0, listOf(2), 120f))

        val undo = session.planUndo() as EditSession.UndoPlan.LineSize
        assertEquals(HeaderSelection.Axis.COLUMNS, undo.entry.axis)
        assertTrue(session.commitUndoLineSize(undo.entry))
        assertEquals(before, session.document.sheets.single().colWidths[2], 0.001f)
        assertTrue(session.journalSnapshot().isEmpty())
        assertFalse(session.isModified)

        val redo = session.planRedo() as EditSession.RedoPlan.LineSize
        assertTrue(session.commitRedoLineSize(redo.entry))
        assertEquals(after, session.document.sheets.single().colWidths[2], 0.001f)
        assertEquals(
            listOf<WorkbookEdit>(WorkbookEdit.SetColumnWidths(0, listOf(2), after)),
            session.journalSnapshot(),
        )
    }

    @Test
    fun `several resized rows are one undo step`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val before = session.document.sheets.single().let { sheet -> (0..2).map { sheet.rowHeights[it] } }
        val after = LineMetrics.editableRowHeightPx(24f)

        assertTrue(session.applyRowHeights(0, listOf(2, 0, 1), 24f))
        assertEquals(listOf(after, after, after), (0..2).map { session.document.sheets.single().rowHeights[it] })

        val undo = session.planUndo() as EditSession.UndoPlan.LineSize
        assertEquals(3, undo.entry.changes.size)
        assertTrue(session.commitUndoLineSize(undo.entry))

        assertEquals(before, session.document.sheets.single().let { sheet -> (0..2).map { sheet.rowHeights[it] } })
        assertTrue(session.journalSnapshot().isEmpty())
        assertFalse(session.canUndo)
        assertFalse(session.isModified)
    }

    @Test
    fun `row and column sizes reach the saved workbook`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val height = LineMetrics.editableRowHeightPx(32f)
        val width = LineMetrics.editableColumnWidthPx(140f)
        assertTrue(session.applyRowHeights(0, listOf(1, 4), 32f))
        assertTrue(session.applyColumnWidths(0, listOf(2), 140f))

        val saved = WorkbookParser.open(
            WorkbookWriter.render(session.baselineBytes, session.journalSnapshot(), Locale.US),
            Locale.US,
        ).sheets.single()

        assertEquals(height, saved.rowHeights[1], 0.1f)
        assertEquals(height, saved.rowHeights[4], 0.1f)
        assertEquals(width, saved.colWidths[2], 0.1f)
    }

    @Test
    fun `resized lines and sheet defaults survive later edits`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val original = session.document.sheets.single()
        val defaultRow = original.defaultRowHeightPx
        val defaultCol = original.defaultColWidthPx
        val height = LineMetrics.editableRowHeightPx(28f)
        val width = LineMetrics.editableColumnWidthPx(130f)
        assertTrue(session.applyRowHeights(0, listOf(1), 28f))
        assertTrue(session.applyColumnWidths(0, listOf(2), 130f))

        session.applyCell(0, 0, 0, CellValue.Text("changed"))
        session.applyValues(0, 1, 0, listOf(listOf(CellValue.Text("a"), CellValue.Text("b"))))

        val sheet = session.document.sheets.single()
        assertEquals(height, sheet.rowHeights[1], 0.001f)
        assertEquals(width, sheet.colWidths[2], 0.001f)
        assertEquals(defaultRow, sheet.defaultRowHeightPx, 0f)
        assertEquals(defaultCol, sheet.defaultColWidthPx, 0f)
    }

    @Test
    fun `size commands keep their journal order with ascending indexes`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val height = LineMetrics.editableRowHeightPx(26f)
        val width = LineMetrics.editableColumnWidthPx(90f)

        assertTrue(session.applyRowHeights(0, listOf(3, 1), 26f))
        assertTrue(session.applyColumnWidths(0, listOf(4, 2), 90f))

        assertEquals(
            listOf(
                WorkbookEdit.SetRowHeights(0, listOf(1, 3), height),
                WorkbookEdit.SetColumnWidths(0, listOf(2, 4), width),
            ),
            session.journalSnapshot(),
        )
    }

    @Test
    fun `freeze panes are applied to the model and recorded as one journal command`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))

        assertTrue(session.applyFreezePanes(0, 1, 1))

        val sheet = session.document.sheets.single()
        assertEquals(1, sheet.freezeRows)
        assertEquals(1, sheet.freezeCols)
        assertEquals(
            listOf<WorkbookEdit>(WorkbookEdit.SetFreezePanes(0, 1, 1)),
            session.journalSnapshot(),
        )
        assertTrue(session.isModified)
        assertTrue(session.canUndo)
    }

    @Test
    fun `freeze panes replace the previous freeze`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))

        assertTrue(session.applyFreezePanes(0, 1, 1))
        assertTrue(session.applyFreezePanes(0, 0, 1))

        val sheet = session.document.sheets.single()
        assertEquals(0, sheet.freezeRows, "the previous row freeze must be replaced, not merged")
        assertEquals(1, sheet.freezeCols)
        assertEquals(
            listOf(
                WorkbookEdit.SetFreezePanes(0, 1, 1),
                WorkbookEdit.SetFreezePanes(0, 0, 1),
            ),
            session.journalSnapshot(),
        )
    }

    @Test
    fun `freeze panes with the current values are a no-op`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        assertTrue(session.applyFreezePanes(0, 1, 1))
        val journal = session.journalSnapshot()

        assertFalse(session.applyFreezePanes(0, 1, 1), "the sheet already has that freeze")
        assertEquals(journal, session.journalSnapshot())
        assertTrue(session.canUndo)
        assertTrue(session.isModified)

        val undo = session.planUndo() as EditSession.UndoPlan.Freeze
        assertTrue(session.commitUndoFreeze(undo.entry))
        assertTrue(session.canRedo)
        assertFalse(session.applyFreezePanes(0, 0, 0), "the sheet is already unfrozen")
        assertTrue(session.canRedo, "a no-op must not clear the redo stack")
        assertTrue(session.journalSnapshot().isEmpty())
        assertFalse(session.isModified)
    }

    @Test
    fun `freeze panes reject out-of-range values and missing sheets`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        val sheet = session.document.sheets.single()

        assertFalse(session.applyFreezePanes(0, sheet.rowCount, 0))
        assertFalse(session.applyFreezePanes(0, 0, sheet.colCount))
        assertFalse(session.applyFreezePanes(0, -1, 0))
        assertFalse(session.applyFreezePanes(0, 0, -1))
        assertFalse(session.applyFreezePanes(1, 1, 1), "there is no such sheet")
        assertTrue(session.journalSnapshot().isEmpty())
        assertFalse(session.isModified)
        assertFalse(session.canUndo)
        assertEquals(0, session.document.sheets.single().freezeRows)
        assertEquals(0, session.document.sheets.single().freezeCols)
    }

    @Test
    fun `undo and redo of a freeze edit`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        assertTrue(session.applyFreezePanes(0, 1, 1))

        val undo = session.planUndo() as EditSession.UndoPlan.Freeze
        assertEquals(0, undo.entry.sheetIndex)
        assertEquals(0, undo.entry.beforeRows)
        assertEquals(0, undo.entry.beforeCols)
        assertTrue(session.commitUndoFreeze(undo.entry))
        val restored = session.document.sheets.single()
        assertEquals(0, restored.freezeRows)
        assertEquals(0, restored.freezeCols)
        assertTrue(session.journalSnapshot().isEmpty())
        assertFalse(session.isModified)
        assertTrue(session.canRedo)

        val redo = session.planRedo() as EditSession.RedoPlan.Freeze
        assertTrue(session.commitRedoFreeze(redo.entry))
        val redone = session.document.sheets.single()
        assertEquals(1, redone.freezeRows)
        assertEquals(1, redone.freezeCols)
        assertEquals(
            listOf<WorkbookEdit>(WorkbookEdit.SetFreezePanes(0, 1, 1)),
            session.journalSnapshot(),
        )
        assertTrue(session.isModified)
        assertTrue(session.canUndo)
        assertFalse(session.canRedo)

        val secondUndo = session.planUndo() as EditSession.UndoPlan.Freeze
        assertTrue(session.commitUndoFreeze(secondUndo.entry))
        assertTrue(session.canRedo)
        assertTrue(session.applyFreezePanes(0, 1, 1))
        assertFalse(session.canRedo, "a new edit clears the redo stack")
    }

    @Test
    fun `freeze survives cell and row height edits`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        assertTrue(session.applyFreezePanes(0, 1, 1))

        assertTrue(session.applyCell(0, 0, 0, CellValue.Text("changed")) != null)
        assertTrue(session.applyRowHeights(0, listOf(1), 30f))

        val sheet = session.document.sheets.single()
        assertEquals("changed", sheet.cell(0, 0)!!.text)
        assertEquals(1, sheet.freezeRows)
        assertEquals(1, sheet.freezeCols)
    }

    @Test
    fun `unfreezing records (0,0)`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        assertTrue(session.applyFreezePanes(0, 1, 1))

        assertTrue(session.applyFreezePanes(0, 0, 0))

        val unfrozen = session.document.sheets.single()
        assertEquals(0, unfrozen.freezeRows)
        assertEquals(0, unfrozen.freezeCols)
        assertEquals(
            listOf(
                WorkbookEdit.SetFreezePanes(0, 1, 1),
                WorkbookEdit.SetFreezePanes(0, 0, 0),
            ),
            session.journalSnapshot(),
        )

        val undo = session.planUndo() as EditSession.UndoPlan.Freeze
        assertEquals(1, undo.entry.beforeRows)
        assertEquals(1, undo.entry.beforeCols)
        assertTrue(session.commitUndoFreeze(undo.entry))
        val restored = session.document.sheets.single()
        assertEquals(1, restored.freezeRows, "undo returns to the previous freeze, not just to unfrozen")
        assertEquals(1, restored.freezeCols)
    }

    @Test
    fun `a freeze undo is refused when its journal entry is not last`() {
        val bytes = buildWorkbook()
        val session = EditSession(Locale.US, bytes, WorkbookParser.open(bytes, Locale.US))
        assertTrue(session.applyFreezePanes(0, 1, 1))
        val undo = session.planUndo() as EditSession.UndoPlan.Freeze
        val entry = undo.entry
        assertTrue(session.applyCell(0, 0, 0, CellValue.Text("changed")) != null)

        assertFalse(
            session.planUndo() is EditSession.UndoPlan.Freeze,
            "the cell edit is on top of the freeze entry",
        )
        assertFalse(
            session.commitUndoFreeze(entry),
            "the freeze undo must be refused while another entry is last",
        )
        assertEquals(
            listOf(
                WorkbookEdit.SetFreezePanes(0, 1, 1),
                WorkbookEdit.SetCell(0, 0, 0, CellValue.Text("changed")),
            ),
            session.journalSnapshot(),
        )
        val sheet = session.document.sheets.single()
        assertEquals("changed", sheet.cell(0, 0)!!.text)
        assertEquals(1, sheet.freezeRows)
        assertEquals(1, sheet.freezeCols)
        assertFalse(session.canRedo)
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

    private fun buildRowsWorkbook(): ByteArray = HSSFWorkbook().use { workbook ->
        val sheet = workbook.createSheet("Data")
        for (row in 0..6) sheet.createRow(row).createCell(0).setCellValue("r$row")
        ByteArrayOutputStream().use { output ->
            workbook.write(output)
            output.toByteArray()
        }
    }

    private fun buildTwoRowStyledWorkbook(): ByteArray = HSSFWorkbook().use { workbook ->
        val sheet = workbook.createSheet("Data")
        val style = workbook.createCellStyle().apply {
            setFont(workbook.createFont().apply { bold = true })
        }
        for (rowIndex in listOf(0, 2)) {
            sheet.createRow(rowIndex).createCell(0).apply {
                setCellValue("styled$rowIndex")
                cellStyle = style
            }
        }
        sheet.createRow(1).createCell(0).setCellValue("plain")
        ByteArrayOutputStream().use { output ->
            workbook.write(output)
            output.toByteArray()
        }
    }

    /** A sheet whose content reaches the last row the parser shows (the minimum is 50). */
    private fun buildFullWorkbook(): ByteArray = HSSFWorkbook().use { workbook ->
        val sheet = workbook.createSheet("Data")
        for (row in 0 until 50) sheet.createRow(row).createCell(0).setCellValue(row.toDouble())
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
