package org.cprime.xlsviewer.diff

import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.cprime.xlsviewer.edit.CellValue
import org.cprime.xlsviewer.edit.WorkbookEdit
import org.cprime.xlsviewer.edit.WorkbookWriter
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.tools.createCellChangePair
import org.cprime.xlsviewer.tools.createColumnAddedPair
import org.cprime.xlsviewer.tools.createDeletedSheetPair
import org.cprime.xlsviewer.tools.createDiffPair
import org.cprime.xlsviewer.tools.createEmptyCellsPair
import org.cprime.xlsviewer.tools.createMixedPair
import org.cprime.xlsviewer.tools.createRenamedSheetPair
import org.cprime.xlsviewer.tools.createRowAddedPair
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.sql.Date
import java.time.LocalDate
import java.util.Locale

class DiffRevertTest {

    @Test
    fun `reverts a realistic table with added deleted rows and columns`() {
        val (oldBytes, newBytes) = createDiffPair()
        val oldSheet = WorkbookParser.open(oldBytes, Locale.US).sheets.first { it.name == "Данные" }
        var bytes = newBytes
        for (attempt in 0 until 30) {
            val current = WorkbookParser.open(bytes, Locale.US)
            val newSheet = current.sheets.first { it.name == "Данные" }
            val diff = SheetDiffer.compare("Данные", oldSheet, newSheet)
            val plan = firstPlan(diff) ?: break
            bytes = WorkbookWriter.render(bytes, plan.edits, Locale.US)
        }
        val reverted = WorkbookParser.open(bytes, Locale.US).sheets.first { it.name == "Данные" }
        val rows = maxOf(oldSheet.usedRows, reverted.usedRows)
        val cols = maxOf(oldSheet.usedCols, reverted.usedCols)
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                assertEquals(
                    oldSheet.cell(row, col)?.text,
                    reverted.cell(row, col)?.text,
                    "cell ${row + 1}:${col + 1}",
                )
            }
        }
    }

    @Test
    fun `a selection reverts every changed cell inside it`() {
        val oldBytes = gridWorkbook(listOf(1.0, 2.0, 3.0, 4.0))
        val newBytes = gridWorkbook(listOf(9.0, 8.0, 3.0, 7.0))
        val diff = compareSheets(oldBytes, newBytes)
        assertEquals(3, diff.changedCellCount)

        val selection = DiffRevert.cellPlan(diff, DiffSide.RIGHT, CellRange(0, 0, 1, 1), false, false)
        assertEquals(RevertPlan.Kind.CELLS, selection.kind)
        assertEquals(3, selection.edits.size)

        val clipped = DiffRevert.cellPlan(diff, DiffSide.RIGHT, CellRange(0, 1, 1, 1), false, false)
        assertEquals(2, clipped.edits.size)

        assertEquals(2, DiffRevert.rowPlan(diff, DiffSide.RIGHT, 0, false, false).edits.size)
        assertEquals(2, DiffRevert.columnPlan(diff, DiffSide.RIGHT, 1, false, false).edits.size)
    }

    @Test
    fun `reverts a changed cell on the right side`() {
        val (oldBytes, newBytes) = createCellChangePair()
        val old = WorkbookParser.open(oldBytes, Locale.US)
        val new = WorkbookParser.open(newBytes, Locale.US)
        val diff = WorkbookDiffer.compare(old, new).sheets.single()
        val key = diff.changedCells.keys.single()
        val row = rowOf(key)
        val col = colOf(key)

        val plan = DiffRevert.cellPlan(diff, DiffSide.RIGHT, CellRange.single(row, col), false, false)
        assertEquals(RevertPlan.Kind.CELLS, plan.kind)
        assertTrue(plan.edits.single() is WorkbookEdit.SetNumber)

        val reverted = WorkbookParser.open(WorkbookWriter.render(newBytes, plan.edits, Locale.US), Locale.US)
        assertEquals(old.sheets.single().cell(row, col)!!.text, reverted.sheets.single().cell(row, col)!!.text)
    }

    @Test
    fun `removes an added row`() {
        val (oldBytes, newBytes) = createRowAddedPair()
        val diff = compareSheets(oldBytes, newBytes)
        assertEquals(RevertPlan.Kind.ADDED_LINE, DiffRevert.rowPlan(diff, DiffSide.RIGHT, 3, false, false).kind)
        assertEquals(RevertPlan.Kind.NONE, DiffRevert.rowPlan(diff, DiffSide.RIGHT, 1, false, false).kind)

        val reverted = revertAll(oldBytes, newBytes)
        assertFalse(WorkbookDiffer.compare(WorkbookParser.open(oldBytes, Locale.US), reverted).sheets.single().hasChanges)
    }

    @Test
    fun `removes an added column`() {
        val (oldBytes, newBytes) = createColumnAddedPair()
        val diff = compareSheets(oldBytes, newBytes)
        val plan = DiffRevert.columnPlan(diff, DiffSide.RIGHT, 1, false, false)
        assertEquals(RevertPlan.Kind.ADDED_LINE, plan.kind)
        assertEquals(WorkbookEdit.DeleteColumns(0, 1, 1), plan.edits.single())

        val reverted = revertAll(oldBytes, newBytes)
        assertFalse(WorkbookDiffer.compare(WorkbookParser.open(oldBytes, Locale.US), reverted).sheets.single().hasChanges)
    }

    @Test
    fun `restores a deleted row with its values`() {
        val (oldBytes, newBytes) = createRowAddedPair()
        val diff = compareSheets(oldBytes, newBytes)
        val plan = DiffRevert.rowPlan(diff, DiffSide.LEFT, 3, false, false)
        assertEquals(RevertPlan.Kind.DELETED_LINE, plan.kind)
        assertTrue(plan.edits.first() is WorkbookEdit.InsertRows)

        val reverted = WorkbookParser.open(WorkbookWriter.render(oldBytes, plan.edits, Locale.US), Locale.US)
            .sheets.single()
        assertEquals("a3", reverted.cell(3, 0)!!.text)
        assertEquals("b3", reverted.cell(3, 1)!!.text)
        assertEquals("c3", reverted.cell(3, 2)!!.text)
    }

    @Test
    fun `restores a deleted column with its values`() {
        val (oldBytes, newBytes) = createColumnAddedPair()
        val diff = compareSheets(oldBytes, newBytes)
        val plan = DiffRevert.columnPlan(diff, DiffSide.LEFT, 1, false, false)
        assertEquals(RevertPlan.Kind.DELETED_LINE, plan.kind)
        assertTrue(plan.edits.first() is WorkbookEdit.InsertColumns)

        val reverted = WorkbookParser.open(WorkbookWriter.render(oldBytes, plan.edits, Locale.US), Locale.US)
            .sheets.single()
        assertEquals("X", reverted.cell(0, 1)!!.text)
        assertEquals("x1", reverted.cell(1, 1)!!.text)
    }

    @Test
    fun `reverting every change makes the workbooks equal`() {
        val pairs = listOf(
            createCellChangePair(),
            createRowAddedPair(),
            createColumnAddedPair(),
            createMixedPair(changed = true),
        )
        for ((oldBytes, newBytes) in pairs) {
            val old = WorkbookParser.open(oldBytes, Locale.US)
            val result = revertAll(oldBytes, newBytes)
            val diff = WorkbookDiffer.compare(old, result).sheets.single()
            assertFalse(diff.hasChanges, "the reverted workbook still differs")
            assertEquals(0, diff.changedCellCount)
        }
    }

    @Test
    fun `a formatting-only cell has nothing to revert`() {
        val (oldBytes, newBytes) = createEmptyCellsPair()
        val old = WorkbookParser.open(oldBytes, Locale.US)
        val new = WorkbookParser.open(newBytes, Locale.US)
        val diff = WorkbookDiffer.compare(old, new, ignoreEmptyChanges = false).sheets.single()

        // (1,1) is a formatting-only cell against a missing one; (2,1) is whitespace-only text.
        val formattingOnly = DiffRevert.cellPlan(diff, DiffSide.RIGHT, CellRange.single(1, 1), false, false)
        assertEquals(RevertPlan.Kind.NONE, formattingOnly.kind)
        val whitespace = DiffRevert.cellPlan(diff, DiffSide.RIGHT, CellRange.single(2, 1), false, false)
        assertEquals(RevertPlan.Kind.CELLS, whitespace.kind)
    }

    @Test
    fun `dates keep their serial and number format`() {
        val oldBytes = dateWorkbook(LocalDate.of(2026, 1, 2))
        val newBytes = dateWorkbook(LocalDate.of(2026, 2, 3))
        val old = WorkbookParser.open(oldBytes, Locale.US).sheets.single()
        val diff = WorkbookDiffer.compare(WorkbookParser.open(oldBytes, Locale.US), WorkbookParser.open(newBytes, Locale.US))
            .sheets.single()
        assertEquals(setOf(CellRange.keyOf(0, 0)), diff.changedCells.keys)

        val plan = DiffRevert.cellPlan(diff, DiffSide.RIGHT, CellRange.single(0, 0), false, false)
        val edit = plan.edits.single() as WorkbookEdit.SetNumber
        assertEquals("dd.MM.yyyy", edit.format)

        val reverted = WorkbookParser.open(WorkbookWriter.render(newBytes, plan.edits, Locale.US), Locale.US)
            .sheets.single()
        assertEquals(CellKind.DATE, reverted.cell(0, 0)!!.kind)
        assertEquals("02.01.2026", reverted.cell(0, 0)!!.text)
        assertEquals(old.cell(0, 0)!!.numericValue!!, reverted.cell(0, 0)!!.numericValue!!, 0.0001)
    }

    @Test
    fun `a changed number format is reverted with the value`() {
        val oldBytes = numberWorkbook(format = "0.00")
        val newBytes = numberWorkbook(format = "General")
        val old = WorkbookParser.open(oldBytes, Locale.US).sheets.single()
        val diff = WorkbookDiffer.compare(WorkbookParser.open(oldBytes, Locale.US), WorkbookParser.open(newBytes, Locale.US))
            .sheets.single()
        assertEquals("1.50", old.cell(0, 0)!!.text)
        assertEquals(setOf(CellRange.keyOf(0, 0)), diff.changedCells.keys)

        val plan = DiffRevert.cellPlan(diff, DiffSide.RIGHT, CellRange.single(0, 0), false, false)
        val reverted = WorkbookParser.open(WorkbookWriter.render(newBytes, plan.edits, Locale.US), Locale.US)
            .sheets.single()
        assertEquals("1.50", reverted.cell(0, 0)!!.text)
        assertEquals(1.5, reverted.cell(0, 0)!!.numericValue!!, 0.0001)
    }

    @Test
    fun `serials move between the 1900 and 1904 date systems`() {
        val oldBytes = dateWorkbook(LocalDate.of(2026, 1, 2))
        val newBytes = dateWorkbook(LocalDate.of(2026, 2, 3))
        val old = WorkbookParser.open(oldBytes, Locale.US).sheets.single()
        val diff = WorkbookDiffer.compare(WorkbookParser.open(oldBytes, Locale.US), WorkbookParser.open(newBytes, Locale.US))
            .sheets.single()

        val plan = DiffRevert.cellPlan(diff, DiffSide.RIGHT, CellRange.single(0, 0), left1904 = false, right1904 = true)
        val edit = plan.edits.single() as WorkbookEdit.SetNumber
        assertEquals(old.cell(0, 0)!!.numericValue!! - 1462.0, edit.value, 0.0001)
    }

    @Test
    fun `a one-sided sheet cannot be reverted cell by cell`() {
        val (oldBytes, newBytes) = createDiffPair()
        val old = WorkbookParser.open(oldBytes, Locale.US)
        val new = WorkbookParser.open(newBytes, Locale.US)
        val diff = WorkbookDiffer.compare(old, new)
        val addedSheet = diff.sheets.first { it.left == null }
        val deletedSheet = diff.sheets.first { it.right == null }
        assertFalse(DiffRevert.isRevertible(addedSheet))
        assertFalse(DiffRevert.isRevertible(deletedSheet))
        assertEquals(RevertPlan.Kind.NONE, DiffRevert.rowPlan(addedSheet, DiffSide.RIGHT, 0, false, false).kind)
        assertTrue(diff.sheets.filter { it.left != null && it.right != null }.all { DiffRevert.isRevertible(it) })
    }

    @Test
    fun `reverts a sheet rename on either side`() {
        val (oldBytes, newBytes) = createRenamedSheetPair()
        val diff = WorkbookDiffer.compare(document(oldBytes), document(newBytes)).sheets[1]
        assertTrue(diff.renamed)

        val right = DiffRevert.renamePlan(diff, DiffSide.RIGHT)
        assertEquals(RevertPlan.Kind.RENAMED_SHEET, right.kind)
        assertEquals("Notes", document(WorkbookWriter.render(newBytes, right.edits, Locale.US)).sheets[1].name)

        val left = DiffRevert.renamePlan(diff, DiffSide.LEFT)
        assertEquals("Заметки", document(WorkbookWriter.render(oldBytes, left.edits, Locale.US)).sheets[1].name)

        val unchanged = WorkbookDiffer.compare(document(oldBytes), document(oldBytes)).sheets[1]
        assertEquals(RevertPlan.Kind.NONE, DiffRevert.renamePlan(unchanged, DiffSide.RIGHT).kind)
    }

    @Test
    fun `a whole sheet revert converges and keeps the rename separate`() {
        val (oldBytes, newBytes) = createRenamedSheetPair()
        val old = document(oldBytes)

        var bytes = revertSheet(old, newBytes, 0)
        assertFalse(WorkbookDiffer.compare(old, document(bytes)).sheets[0].hasChanges, "the cell changes must be gone")
        assertTrue(WorkbookDiffer.compare(old, document(bytes)).sheets[1].renamed, "the rename is a separate step")

        val rename = DiffRevert.renamePlan(WorkbookDiffer.compare(old, document(bytes)).sheets[1], DiffSide.RIGHT)
        bytes = WorkbookWriter.render(bytes, rename.edits, Locale.US)
        assertFalse(WorkbookDiffer.compare(old, document(bytes)).sheets.any { it.hasChanges })
    }

    @Test
    fun `deletes an added sheet and restores a deleted one`() {
        val (oldBytes, newBytes) = createDeletedSheetPair()
        val old = document(oldBytes)
        val new = document(newBytes)

        val deleted = WorkbookDiffer.compare(old, new).sheets.single { it.right == null }
        val restore = DiffRevert.sheetPlan(deleted, DiffSide.RIGHT, false, false, new.sheets.size)
        assertEquals(RevertPlan.Kind.DELETED_SHEET, restore.kind)
        assertTrue(restore.edits.first() is WorkbookEdit.InsertSheet)
        val restored = document(WorkbookWriter.render(newBytes, restore.edits, Locale.US))
        assertEquals(listOf("Data", "Archive"), restored.sheets.map { it.name })
        assertEquals("kept", restored.sheets[1].cell(0, 0)?.text)
        assertEquals("42", restored.sheets[1].cell(0, 1)?.text)
        assertEquals("more", restored.sheets[1].cell(1, 0)?.text)

        val added = WorkbookDiffer.compare(old, new).sheets.single { it.right == null }
        val delete = DiffRevert.sheetPlan(added, DiffSide.LEFT, false, false, old.sheets.size)
        assertEquals(RevertPlan.Kind.ADDED_SHEET, delete.kind)
        assertEquals(
            listOf("Data"),
            document(WorkbookWriter.render(oldBytes, delete.edits, Locale.US)).sheets.map { it.name },
        )
    }

    @Test
    fun `a sheet revert deletes an added sheet from the working copy`() {
        val (oldBytes, newBytes) = createDiffPair()
        val old = document(oldBytes)
        val new = document(newBytes)
        val added = WorkbookDiffer.compare(old, new).sheets.single { it.left == null }

        val plan = DiffRevert.sheetPlan(added, DiffSide.RIGHT, false, false, new.sheets.size)
        assertEquals(RevertPlan.Kind.ADDED_SHEET, plan.kind)
        val reverted = document(WorkbookWriter.render(newBytes, plan.edits, Locale.US))
        assertTrue(reverted.sheets.none { it.name == added.name })
    }

    @Test
    fun `a whole sheet revert converges for added and deleted rows and columns`() {
        val (oldBytes, newBytes) = createDiffPair()
        val old = document(oldBytes)

        val bytes = revertSheet(old, newBytes, 0)
        val data = WorkbookDiffer.compare(old, document(bytes)).sheets[0]
        assertFalse(data.hasChanges, "the cells and the row/column structure must match the other side")
        assertEquals(0, data.changedCellCount)
    }

    @Test
    fun `a rename-only sheet leaves the sheet changes plan empty`() {
        val (oldBytes, newBytes) = createRenamedSheetPair()
        val diff = WorkbookDiffer.compare(document(oldBytes), document(newBytes)).sheets[1]

        assertEquals(RevertPlan.Kind.NONE, DiffRevert.sheetPlan(diff, DiffSide.RIGHT, false, false, 2).kind)
        assertEquals(RevertPlan.Kind.RENAMED_SHEET, DiffRevert.renamePlan(diff, DiffSide.RIGHT).kind)
    }

    @Test
    fun `cellsPlan reverts several disconnected ranges without shifts`() {
        val oldBytes = gridWorkbook(listOf(1.0, 2.0, 3.0, 4.0))
        val newBytes = gridWorkbook(listOf(9.0, 8.0, 3.0, 7.0))
        val old = WorkbookParser.open(oldBytes, Locale.US).sheets.single()
        val diff = compareSheets(oldBytes, newBytes)

        val plan = DiffRevert.cellsPlan(
            diff,
            DiffSide.RIGHT,
            listOf(CellRange.single(0, 0), CellRange.single(1, 1)),
            false,
            false,
        )
        assertEquals(RevertPlan.Kind.CELLS, plan.kind)
        assertEquals(2, plan.edits.size)
        assertTrue(plan.edits.all { it is WorkbookEdit.SetNumber || it is WorkbookEdit.SetCell })

        val reverted = WorkbookParser.open(WorkbookWriter.render(newBytes, plan.edits, Locale.US), Locale.US)
            .sheets.single()
        assertEquals(old.cell(0, 0)!!.numericValue!!, reverted.cell(0, 0)!!.numericValue!!, 0.0001)
        assertEquals(old.cell(1, 1)!!.numericValue!!, reverted.cell(1, 1)!!.numericValue!!, 0.0001)
        assertEquals(8.0, reverted.cell(0, 1)!!.numericValue!!, 0.0001)
    }

    @Test
    fun `rowsPlan combines two changed rows into one cells plan`() {
        val oldBytes = gridWorkbook(listOf(1.0, 2.0, 3.0, 4.0))
        val newBytes = gridWorkbook(listOf(9.0, 8.0, 3.0, 7.0))
        val old = WorkbookParser.open(oldBytes, Locale.US)
        val diff = compareSheets(oldBytes, newBytes)

        val plan = DiffRevert.rowsPlan(diff, DiffSide.RIGHT, listOf(0..1), false, false)
        assertEquals(RevertPlan.Kind.CELLS, plan.kind)
        assertEquals(3, plan.edits.size)

        val reverted = document(WorkbookWriter.render(newBytes, plan.edits, Locale.US))
        assertFalse(WorkbookDiffer.compare(old, reverted).sheets.single().hasChanges)
    }

    @Test
    fun `rowsPlan reverts changed added and deleted rows together`() {
        val (oldBytes, newBytes) = rowsMixPair()
        val old = document(oldBytes)
        val diff = compareSheets(oldBytes, newBytes)
        // Aligned: 1 changed, 2 added, 3 unchanged, 4 deleted, 5 unchanged, 6 changed.
        val plan = DiffRevert.rowsPlan(diff, DiffSide.RIGHT, listOf(1..6), false, false)
        assertEquals(RevertPlan.Kind.CELLS, plan.kind)
        assertTrue(plan.edits.any { it is WorkbookEdit.DeleteRows })
        assertTrue(plan.edits.any { it is WorkbookEdit.InsertRows })

        val reverted = document(WorkbookWriter.render(newBytes, plan.edits, Locale.US))
        assertFalse(
            WorkbookDiffer.compare(old, reverted).sheets.single().hasChanges,
            "the reverted side must match the other side",
        )
        val sheet = reverted.sheets.single()
        assertEquals("d1", sheet.cell(3, 0)?.text)
        assertEquals("deleted", sheet.cell(3, 1)?.text)
        assertEquals("old2", sheet.cell(5, 1)?.text)
        assertEquals(old.sheets.single().usedRows, sheet.usedRows)
    }

    @Test
    fun `rowsPlan restores consecutive deleted rows in their original order`() {
        val (oldBytes, newBytes) = consecutiveDeletedRowsPair()
        val old = document(oldBytes)
        val diff = compareSheets(oldBytes, newBytes)

        val plan = DiffRevert.rowsPlan(diff, DiffSide.RIGHT, listOf(1..2), false, false)
        assertEquals(RevertPlan.Kind.CELLS, plan.kind)

        val reverted = document(WorkbookWriter.render(newBytes, plan.edits, Locale.US))
        assertFalse(WorkbookDiffer.compare(old, reverted).sheets.single().hasChanges)
        val sheet = reverted.sheets.single()
        assertEquals("del1", sheet.cell(1, 0)?.text)
        assertEquals("del2", sheet.cell(2, 0)?.text)
        assertEquals("M", sheet.cell(3, 0)?.text)
    }

    @Test
    fun `columnsPlan reverts changed added and deleted columns together`() {
        val (oldBytes, newBytes) = columnsMixPair()
        val old = document(oldBytes)
        val diff = compareSheets(oldBytes, newBytes)
        // Aligned: 1 changed, 2 added, 3 unchanged, 4 deleted, 5 unchanged, 6 changed.
        val plan = DiffRevert.columnsPlan(diff, DiffSide.RIGHT, listOf(1..6), false, false)
        assertEquals(RevertPlan.Kind.CELLS, plan.kind)
        assertTrue(plan.edits.any { it is WorkbookEdit.DeleteColumns })
        assertTrue(plan.edits.any { it is WorkbookEdit.InsertColumns })

        val reverted = document(WorkbookWriter.render(newBytes, plan.edits, Locale.US))
        assertFalse(
            WorkbookDiffer.compare(old, reverted).sheets.single().hasChanges,
            "the reverted side must match the other side",
        )
        val sheet = reverted.sheets.single()
        assertEquals("G1", sheet.cell(0, 3)?.text)
        assertEquals("gone1", sheet.cell(1, 3)?.text)
        assertEquals("old2", sheet.cell(1, 5)?.text)
    }

    @Test
    fun `columnsPlan restores consecutive deleted columns in their original order`() {
        val (oldBytes, newBytes) = consecutiveDeletedColumnsPair()
        val old = document(oldBytes)
        val diff = compareSheets(oldBytes, newBytes)

        val plan = DiffRevert.columnsPlan(diff, DiffSide.RIGHT, listOf(1..2), false, false)
        assertEquals(RevertPlan.Kind.CELLS, plan.kind)

        val reverted = document(WorkbookWriter.render(newBytes, plan.edits, Locale.US))
        assertFalse(WorkbookDiffer.compare(old, reverted).sheets.single().hasChanges)
        val sheet = reverted.sheets.single()
        assertEquals("D1", sheet.cell(0, 1)?.text)
        assertEquals("D2", sheet.cell(0, 2)?.text)
        assertEquals("M0", sheet.cell(0, 3)?.text)
    }

    @Test
    fun `single row plans keep the old kinds and edits`() {
        val (addedOld, addedNew) = createRowAddedPair()
        val added = compareSheets(addedOld, addedNew)
        assertLinePlan(
            RevertPlan.Kind.ADDED_LINE,
            listOf(WorkbookEdit.DeleteRows(0, 3, 1)),
            DiffRevert.rowPlan(added, DiffSide.RIGHT, 3, false, false),
            DiffRevert.rowsPlan(added, DiffSide.RIGHT, listOf(3..3), false, false),
            "added row",
        )
        assertLinePlan(
            RevertPlan.Kind.DELETED_LINE,
            listOf(
                WorkbookEdit.InsertRows(0, 3, 1),
                WorkbookEdit.SetCell(0, 3, 0, CellValue.Text("a3")),
                WorkbookEdit.SetCell(0, 3, 1, CellValue.Text("b3")),
                WorkbookEdit.SetCell(0, 3, 2, CellValue.Text("c3")),
            ),
            DiffRevert.rowPlan(added, DiffSide.LEFT, 3, false, false),
            DiffRevert.rowsPlan(added, DiffSide.LEFT, listOf(3..3), false, false),
            "deleted row",
        )

        val (mixOld, mixNew) = rowsMixPair()
        val mixed = compareSheets(mixOld, mixNew)
        // Aligned rows: 0 unchanged, 1 changed, 2 added, 3 unchanged, 4 deleted, 5 unchanged,
        // 6 changed, 7 unchanged.
        assertLinePlan(
            RevertPlan.Kind.CHANGED_LINE,
            listOf(WorkbookEdit.SetCell(0, 1, 1, CellValue.Text("old1"))),
            DiffRevert.rowPlan(mixed, DiffSide.RIGHT, 1, false, false),
            DiffRevert.rowsPlan(mixed, DiffSide.RIGHT, listOf(1..1), false, false),
            "changed row on the right",
        )
        assertLinePlan(
            RevertPlan.Kind.CHANGED_LINE,
            listOf(WorkbookEdit.SetCell(0, 1, 1, CellValue.Text("new1"))),
            DiffRevert.rowPlan(mixed, DiffSide.LEFT, 1, false, false),
            DiffRevert.rowsPlan(mixed, DiffSide.LEFT, listOf(1..1), false, false),
            "changed row on the left",
        )
        assertLinePlan(
            RevertPlan.Kind.ADDED_LINE,
            listOf(WorkbookEdit.DeleteRows(0, 2, 1)),
            DiffRevert.rowPlan(mixed, DiffSide.RIGHT, 2, false, false),
            DiffRevert.rowsPlan(mixed, DiffSide.RIGHT, listOf(2..2), false, false),
            "added row in the mix",
        )
        assertLinePlan(
            RevertPlan.Kind.DELETED_LINE,
            listOf(
                WorkbookEdit.InsertRows(0, 4, 1),
                WorkbookEdit.SetCell(0, 4, 0, CellValue.Text("d1")),
                WorkbookEdit.SetCell(0, 4, 1, CellValue.Text("deleted")),
            ),
            DiffRevert.rowPlan(mixed, DiffSide.RIGHT, 4, false, false),
            DiffRevert.rowsPlan(mixed, DiffSide.RIGHT, listOf(4..4), false, false),
            "deleted row in the mix",
        )

        // A changed row with two changed numbers reverts only those cells, in column order.
        val grid = compareSheets(
            gridWorkbook(listOf(1.0, 2.0, 3.0, 4.0)),
            gridWorkbook(listOf(9.0, 8.0, 3.0, 7.0)),
        )
        assertLinePlan(
            RevertPlan.Kind.CHANGED_LINE,
            listOf(
                WorkbookEdit.SetNumber(0, 0, 0, 1.0),
                WorkbookEdit.SetNumber(0, 0, 1, 2.0),
            ),
            DiffRevert.rowPlan(grid, DiffSide.RIGHT, 0, false, false),
            DiffRevert.rowsPlan(grid, DiffSide.RIGHT, listOf(0..0), false, false),
            "changed row with two numbers",
        )
    }

    @Test
    fun `single column plans keep the old kinds and edits`() {
        val (addedOld, addedNew) = createColumnAddedPair()
        val added = compareSheets(addedOld, addedNew)
        assertLinePlan(
            RevertPlan.Kind.ADDED_LINE,
            listOf(WorkbookEdit.DeleteColumns(0, 1, 1)),
            DiffRevert.columnPlan(added, DiffSide.RIGHT, 1, false, false),
            DiffRevert.columnsPlan(added, DiffSide.RIGHT, listOf(1..1), false, false),
            "added column",
        )
        assertLinePlan(
            RevertPlan.Kind.DELETED_LINE,
            listOf(
                WorkbookEdit.InsertColumns(0, 1, 1),
                WorkbookEdit.SetCell(0, 0, 1, CellValue.Text("X")),
                WorkbookEdit.SetCell(0, 1, 1, CellValue.Text("x1")),
                WorkbookEdit.SetCell(0, 2, 1, CellValue.Text("x2")),
                WorkbookEdit.SetCell(0, 3, 1, CellValue.Text("x3")),
            ),
            DiffRevert.columnPlan(added, DiffSide.LEFT, 1, false, false),
            DiffRevert.columnsPlan(added, DiffSide.LEFT, listOf(1..1), false, false),
            "deleted column",
        )

        val (mixOld, mixNew) = columnsMixPair()
        val mixed = compareSheets(mixOld, mixNew)
        // Aligned columns: 0 unchanged, 1 changed, 2 added, 3 unchanged, 4 deleted,
        // 5 unchanged, 6 changed, 7 unchanged.
        assertLinePlan(
            RevertPlan.Kind.CHANGED_LINE,
            listOf(WorkbookEdit.SetCell(0, 1, 1, CellValue.Text("old1"))),
            DiffRevert.columnPlan(mixed, DiffSide.RIGHT, 1, false, false),
            DiffRevert.columnsPlan(mixed, DiffSide.RIGHT, listOf(1..1), false, false),
            "changed column on the right",
        )
        assertLinePlan(
            RevertPlan.Kind.CHANGED_LINE,
            listOf(WorkbookEdit.SetCell(0, 1, 1, CellValue.Text("new1"))),
            DiffRevert.columnPlan(mixed, DiffSide.LEFT, 1, false, false),
            DiffRevert.columnsPlan(mixed, DiffSide.LEFT, listOf(1..1), false, false),
            "changed column on the left",
        )
        assertLinePlan(
            RevertPlan.Kind.ADDED_LINE,
            listOf(WorkbookEdit.DeleteColumns(0, 2, 1)),
            DiffRevert.columnPlan(mixed, DiffSide.RIGHT, 2, false, false),
            DiffRevert.columnsPlan(mixed, DiffSide.RIGHT, listOf(2..2), false, false),
            "added column in the mix",
        )
        assertLinePlan(
            RevertPlan.Kind.DELETED_LINE,
            listOf(
                WorkbookEdit.InsertColumns(0, 4, 1),
                WorkbookEdit.SetCell(0, 0, 4, CellValue.Text("G1")),
                WorkbookEdit.SetCell(0, 1, 4, CellValue.Text("gone1")),
            ),
            DiffRevert.columnPlan(mixed, DiffSide.RIGHT, 4, false, false),
            DiffRevert.columnsPlan(mixed, DiffSide.RIGHT, listOf(4..4), false, false),
            "deleted column in the mix",
        )
        assertLinePlan(
            RevertPlan.Kind.CHANGED_LINE,
            listOf(WorkbookEdit.SetCell(0, 1, 5, CellValue.Text("old2"))),
            DiffRevert.columnPlan(mixed, DiffSide.RIGHT, 6, false, false),
            DiffRevert.columnsPlan(mixed, DiffSide.RIGHT, listOf(6..6), false, false),
            "changed last column on the right",
        )
    }

    @Test
    fun `empty or unchanged line selections plan nothing`() {
        val (oldBytes, newBytes) = rowsMixPair()
        val diff = compareSheets(oldBytes, newBytes)
        // Aligned row 0 is the unchanged header on both sides.
        assertEquals(RevertPlan.Kind.NONE, DiffRevert.rowsPlan(diff, DiffSide.RIGHT, emptyList(), false, false).kind)
        assertEquals(RevertPlan.Kind.NONE, DiffRevert.rowsPlan(diff, DiffSide.RIGHT, listOf(0..0), false, false).kind)
        assertEquals(RevertPlan.Kind.NONE, DiffRevert.columnsPlan(diff, DiffSide.RIGHT, emptyList(), false, false).kind)
        assertEquals(RevertPlan.Kind.NONE, DiffRevert.columnsPlan(diff, DiffSide.RIGHT, listOf(0..0), false, false).kind)
    }

    // ------------------------------------------------------------------ helpers

    /** Runs the in-memory revert loop the diff panel uses for one worksheet. */
    private fun revertSheet(old: XlsDocument, newBytes: ByteArray, index: Int): ByteArray {
        var bytes = newBytes
        repeat(50) {
            val current = document(bytes)
            val diff = WorkbookDiffer.compare(old, current).sheets.getOrNull(index) ?: return bytes
            val plan = DiffRevert.sheetPlan(diff, DiffSide.RIGHT, false, false, current.sheets.size)
            if (plan.isNoop) return bytes
            bytes = WorkbookWriter.render(bytes, plan.edits, Locale.US)
        }
        error("the sheet revert did not converge")
    }

    private fun document(bytes: ByteArray): XlsDocument = WorkbookParser.open(bytes, Locale.US)


    private fun compareSheets(oldBytes: ByteArray, newBytes: ByteArray): SheetDiff =
        WorkbookDiffer.compare(WorkbookParser.open(oldBytes, Locale.US), WorkbookParser.open(newBytes, Locale.US))
            .sheets.single()

    /** Asserts an explicit kind and edit list on both the single-line call and a one-line list call. */
    private fun assertLinePlan(
        kind: RevertPlan.Kind,
        edits: List<WorkbookEdit>,
        single: RevertPlan,
        multi: RevertPlan,
        message: String,
    ) {
        assertPlan(kind, edits, single, "$message (single line)")
        assertPlan(kind, edits, multi, "$message (line list)")
    }

    private fun assertPlan(kind: RevertPlan.Kind, edits: List<WorkbookEdit>, plan: RevertPlan, message: String) {
        assertEquals(kind, plan.kind, "$message: kind")
        assertEquals(edits, plan.edits, "$message: edits")
    }

    /**
     * Reverts every change of the new workbook to the old one, one context-menu action at a time:
     * each step renders, writes and re-parses before the next plan is computed.
     */
    private fun revertAll(oldBytes: ByteArray, newBytes: ByteArray): XlsDocument {
        val old = WorkbookParser.open(oldBytes, Locale.US)
        var bytes = newBytes
        repeat(200) {
            val current = WorkbookParser.open(bytes, Locale.US)
            val diff = WorkbookDiffer.compare(old, current).sheets.single()
            val plan = firstPlan(diff) ?: return current
            assertFalse(plan.edits.isEmpty())
            bytes = WorkbookWriter.render(bytes, plan.edits, Locale.US)
        }
        error("the revert did not converge")
    }

    private fun firstPlan(diff: SheetDiff): RevertPlan? {
        for (row in diff.rows.indices) {
            val plan = DiffRevert.rowPlan(diff, DiffSide.RIGHT, row, false, false)
            if (!plan.isNoop) return plan
        }
        for (column in diff.cols.indices) {
            val plan = DiffRevert.columnPlan(diff, DiffSide.RIGHT, column, false, false)
            if (!plan.isNoop) return plan
        }
        val range = CellRange(0, 0, diff.rows.size - 1, diff.cols.size - 1)
        val plan = DiffRevert.cellPlan(diff, DiffSide.RIGHT, range, false, false)
        return plan.takeUnless { it.isNoop }
    }

    private fun workbookOf(rows: List<List<String>>): ByteArray = XSSFWorkbook().use { workbook ->
        val sheet = workbook.createSheet("Sheet")
        rows.forEachIndexed { rowIndex, values ->
            val row = sheet.createRow(rowIndex)
            values.forEachIndexed { col, text -> row.createCell(col).setCellValue(text) }
        }
        write(workbook)
    }

    /** Left and right differ by changed, added, deleted and changed rows around shared anchors. */
    private fun rowsMixPair(): Pair<ByteArray, ByteArray> = workbookOf(
        listOf(
            listOf("H", "header"),
            listOf("c1", "old1"),
            listOf("m1", "anchor"),
            listOf("d1", "deleted"),
            listOf("m2", "anchor"),
            listOf("c2", "old2"),
            listOf("m3", "anchor"),
        ),
    ) to workbookOf(
        listOf(
            listOf("H", "header"),
            listOf("c1", "new1"),
            listOf("a1", "added"),
            listOf("m1", "anchor"),
            listOf("m2", "anchor"),
            listOf("c2", "new2"),
            listOf("m3", "anchor"),
        ),
    )

    private fun consecutiveDeletedRowsPair(): Pair<ByteArray, ByteArray> = workbookOf(
        listOf(
            listOf("H", "header"),
            listOf("del1", "one"),
            listOf("del2", "two"),
            listOf("M", "anchor"),
        ),
    ) to workbookOf(
        listOf(
            listOf("H", "header"),
            listOf("M", "anchor"),
        ),
    )

    /** Left and right differ by changed, added, deleted and changed columns around shared anchors. */
    private fun columnsMixPair(): Pair<ByteArray, ByteArray> = workbookOf(
        listOf(
            listOf("K0", "C1", "M1", "G1", "M2", "C2", "M3"),
            listOf("k", "old1", "m1", "gone1", "m2", "old2", "m3"),
        ),
    ) to workbookOf(
        listOf(
            listOf("K0", "C1", "N1", "M1", "M2", "C2", "M3"),
            listOf("k", "new1", "newcol", "m1", "m2", "new2", "m3"),
        ),
    )

    private fun consecutiveDeletedColumnsPair(): Pair<ByteArray, ByteArray> = workbookOf(
        listOf(
            listOf("H0", "D1", "D2", "M0"),
            listOf("a", "d1", "d2", "m"),
        ),
    ) to workbookOf(
        listOf(
            listOf("H0", "M0"),
            listOf("a", "m"),
        ),
    )

    private fun dateWorkbook(date: LocalDate): ByteArray = XSSFWorkbook().use { workbook ->
        val sheet = workbook.createSheet("Dates")
        val style = workbook.createCellStyle()
        style.dataFormat = workbook.createDataFormat().getFormat("dd.MM.yyyy")
        sheet.createRow(0).createCell(0).apply {
            setCellValue(DateUtil.getExcelDate(Date.valueOf(date)))
            cellStyle = style
        }
        write(workbook)
    }

    private fun numberWorkbook(format: String): ByteArray = XSSFWorkbook().use { workbook ->        val sheet = workbook.createSheet("Numbers")
        val style = workbook.createCellStyle()
        style.dataFormat = workbook.createDataFormat().getFormat(format)
        sheet.createRow(0).createCell(0).apply {
            setCellValue(1.5)
            cellStyle = style
        }
        write(workbook)
    }

    private fun gridWorkbook(values: List<Double>): ByteArray = XSSFWorkbook().use { workbook ->
        val sheet = workbook.createSheet("Grid")
        for (row in 0..1) {
            val model = sheet.createRow(row)
            for (col in 0..1) model.createCell(col).setCellValue(values[row * 2 + col])
        }
        write(workbook)
    }

    private fun write(workbook: XSSFWorkbook): ByteArray = ByteArrayOutputStream().use { output ->
        workbook.write(output)
        output.toByteArray()
    }

    private fun rowOf(key: Long): Int = (key ushr 32).toInt()

    private fun colOf(key: Long): Int = (key and 0xFFFF_FFFFL).toInt()
}
