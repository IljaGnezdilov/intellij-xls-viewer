package org.cprime.xlsviewer.merge

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.parse.WorkbookParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Pure-logic tests of the three-way merge. Fixtures are built on the fly with HSSF, parsed with
 * [WorkbookParser] and merged with [MergeEngine]; no IDE platform is involved.
 *
 * The standard fixture is a "Data" sheet with a header row (A, B, C) and three data rows plus a
 * one-column "Notes" sheet, so column and row alignment of the differ is deterministic.
 */
class MergeEngineTest {

    private val header = listOf("A", "B", "C")
    private val rowX = listOf("x", "1", "p")
    private val rowY = listOf("y", "2", "q")
    private val rowZ = listOf("z", "3", "r")
    private val gridRows = listOf(header, rowX, rowY, rowZ)
    private val notesRows = listOf(listOf("N"), listOf("n1"))
    private val extraRow: List<String> = listOf("w", "4", "s")

    // ------------------------------------------------------------ cell merges

    @Test
    fun `an edit on ours only is kept as AUTO_OURS`() {
        val ours = xls("Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ), "Notes" to notesRows)
        val merged = merge(baseWorkbook(), ours, baseWorkbook())

        val sheet = merged.sheet("Data")
        assertEquals(MergedSheet.Kind.MERGED, sheet.kind)
        assertEquals(0, merged.conflicts)
        assertEquals(0, merged.structuralConflicts)

        val decision = sheet.cell(1, 1)
        assertNotNull(decision)
        assertEquals(CellState.AUTO_OURS, decision!!.state)
        assertEquals("1o", decision.ours!!.text)
        assertEquals("1", decision.theirs!!.text)
    }

    @Test
    fun `an edit on theirs only is taken as AUTO_THEIRS`() {
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val merged = merge(baseWorkbook(), baseWorkbook(), theirs)

        val decision = merged.sheet("Data").cell(1, 1)
        assertNotNull(decision)
        assertEquals(CellState.AUTO_THEIRS, decision!!.state)
        assertEquals("1t", decision.theirs!!.text)
        assertEquals("1", decision.ours!!.text)
        assertEquals(0, merged.conflicts)
    }

    @Test
    fun `the same edit on both sides does not conflict`() {
        val edited = xls("Data" to listOf(header, listOf("x", "both", "p"), rowY, rowZ), "Notes" to notesRows)
        val merged = merge(baseWorkbook(), edited, edited)

        val decision = merged.sheet("Data").cell(1, 1)
        assertNotNull(decision)
        // Both sides changed the cell to the same value: no journal edit, no conflict.
        assertEquals(CellState.AUTO_OURS, decision!!.state)
        assertEquals(0, merged.conflicts)
        assertFalse(merged.hasConflicts)
    }

    @Test
    fun `different edits of one cell conflict`() {
        val ours = xls("Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ), "Notes" to notesRows)
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val merged = merge(baseWorkbook(), ours, theirs)

        val sheet = merged.sheet("Data")
        assertEquals(1, sheet.conflicts)
        assertEquals(1, merged.conflicts)
        assertTrue(merged.hasConflicts)

        val decision = sheet.cell(1, 1)!!
        assertEquals(CellState.CONFLICT, decision.state)
        assertTrue(decision.isConflict)
        assertFalse(decision.isResolved)
        assertEquals("1o", decision.ours!!.text)
        assertEquals("1t", decision.theirs!!.text)
    }

    // ------------------------------------------------------------ row deletions

    @Test
    fun `theirs deleting a row drops it`() {
        val theirs = xls("Data" to listOf(header, rowY, rowZ), "Notes" to notesRows)
        val merged = merge(baseWorkbook(), baseWorkbook(), theirs)

        val sheet = merged.sheet("Data")
        assertEquals(0, merged.conflicts)
        assertEquals(0, merged.structuralConflicts)
        assertTrue(sheet.rows[0] is KeptLine)
        assertTrue(sheet.rows[1] is DroppedLine)
        assertEquals(1, (sheet.rows[1] as DroppedLine).ours)
        assertTrue(sheet.rows[2] is KeptLine)
    }

    @Test
    fun `ours deleting a row removes it from the result`() {
        val ours = xls("Data" to listOf(header, rowY, rowZ), "Notes" to notesRows)
        val merged = merge(baseWorkbook(), ours, baseWorkbook())

        val sheet = merged.sheet("Data")
        assertEquals(0, merged.conflicts)
        assertEquals(0, merged.structuralConflicts)
        // The base row ours deleted is gone; ours' remaining rows are all kept, re-anchored.
        assertEquals(3, sheet.rows.size)
        assertTrue(sheet.rows.all { it is KeptLine })
        assertEquals(listOf<Int?>(0, 2, 3), sheet.rows.map { it.base })
        assertEquals(listOf<Int?>(0, 1, 2), sheet.rows.map { it.ours })
    }

    @Test
    fun `ours deleting a row that theirs edited is a structural conflict`() {
        val ours = xls("Data" to listOf(header, rowY, rowZ), "Notes" to notesRows)
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ), "Notes" to notesRows)
        val merged = merge(baseWorkbook(), ours, theirs)

        val sheet = merged.sheet("Data")
        // Ours wins: the base row is gone, the theirs edit inside it is reported as a structural conflict.
        assertEquals(1, sheet.structuralConflicts)
        assertEquals(1, merged.structuralConflicts)
        assertEquals(0, merged.conflicts)
        assertTrue(sheet.rows.all { it is KeptLine })
        assertEquals(listOf<Int?>(0, 2, 3), sheet.rows.map { it.base })
    }

    @Test
    fun `theirs deleting a row that ours edited keeps the row and conflicts`() {
        val ours = xls("Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ), "Notes" to notesRows)
        val theirs = xls("Data" to listOf(header, rowY, rowZ), "Notes" to notesRows)
        val merged = merge(baseWorkbook(), ours, theirs)

        val sheet = merged.sheet("Data")
        assertEquals(1, sheet.structuralConflicts)
        assertEquals(1, merged.conflicts)

        val row = sheet.rows[1]
        assertTrue(row is KeptLine)
        assertNull((row as KeptLine).theirs)
        assertEquals(CellState.CONFLICT, sheet.cell(1, 1)!!.state)
    }

    // ------------------------------------------------------------ insertion above a deletion (marks by base anchor)

    @Test
    fun `an ours edit under an ours row insertion survives a theirs row deletion`() {
        // Ours inserted a row above, so the aligned position of the edited base row no longer
        // matches its base index: the mark must be found through the base anchor, not the index.
        val ours = xls(
            "Data" to listOf(extraRow, header, rowX, listOf("y", "2o", "q"), rowZ),
            "Notes" to notesRows,
        )
        val theirs = xls("Data" to listOf(header, rowX, rowZ), "Notes" to notesRows)
        val merged = merge(baseWorkbook(), ours, theirs)

        val sheet = merged.sheet("Data")
        assertEquals(1, sheet.structuralConflicts)
        assertEquals(1, merged.structuralConflicts)
        // The ours edit against the theirs-deleted row is both: a structural conflict resolved
        // to ours and the cell conflict of the edited value against the missing theirs row.
        assertEquals(1, merged.conflicts)
        assertTrue(sheet.rows.none { it is DroppedLine })
        val editedRow = sheet.rows[3]
        assertTrue(editedRow is KeptLine)
        assertNull((editedRow as KeptLine).theirs)
        assertEquals(3, editedRow.ours)
        assertEquals(2, editedRow.base)
        // The ours edit against the theirs-deleted row is a cell conflict.
        assertEquals(CellState.CONFLICT, sheet.cell(3, 1)!!.state)
    }

    @Test
    fun `an ours edit under an ours column insertion survives a theirs column deletion`() {
        val ours = xls(
            "Data" to listOf(
                listOf("W", "A", "B", "C"),
                listOf("wx", "x", "1", "p"),
                listOf("wy", "y", "2o", "q"),
                listOf("wz", "z", "3", "r"),
            ),
            "Notes" to notesRows,
        )
        val theirs = xls(
            "Data" to listOf(
                listOf("A", "C"),
                listOf("x", "p"),
                listOf("y", "q"),
                listOf("z", "r"),
            ),
            "Notes" to notesRows,
        )
        val merged = merge(baseWorkbook(), ours, theirs)

        val sheet = merged.sheet("Data")
        assertEquals(1, sheet.structuralConflicts)
        assertEquals(1, merged.structuralConflicts)
        // The ours edit against the theirs-deleted column is both a structural conflict
        // resolved to ours and the cell conflict of the edited value.
        assertEquals(1, merged.conflicts)
        assertTrue(sheet.cols.none { it is DroppedLine })
        val editedCol = sheet.cols[2]
        assertTrue(editedCol is KeptLine)
        assertNull((editedCol as KeptLine).theirs)
        assertEquals(2, editedCol.ours)
        assertEquals(1, editedCol.base)
        assertEquals(CellState.CONFLICT, sheet.cell(2, 2)!!.state)
    }

    // ------------------------------------------------------------ sheet deletions

    @Test
    fun `theirs deleting a sheet drops it`() {
        val theirs = xls("Data" to gridRows)
        val merged = merge(baseWorkbook(), baseWorkbook(), theirs)

        assertEquals(MergedSheet.Kind.MERGED, merged.sheet("Data").kind)
        val notes = merged.sheets.single { it.key == "Notes" }
        assertEquals(MergedSheet.Kind.DROPPED, notes.kind)
        assertTrue(notes.isDropped)
        assertEquals(0, merged.conflicts)
        assertEquals(0, merged.structuralConflicts)
    }

    @Test
    fun `ours deleting a sheet wins silently`() {
        val ours = xls("Data" to gridRows)
        val merged = merge(baseWorkbook(), ours, baseWorkbook())

        assertEquals(1, merged.sheets.size)
        assertEquals("Data", merged.sheets.single().key)
        assertEquals(0, merged.structuralConflicts)
    }

    @Test
    fun `ours deleting a sheet that theirs edited is a structural conflict`() {
        val ours = xls("Data" to gridRows)
        val theirs = xls("Data" to gridRows, "Notes" to listOf(listOf("N"), listOf("n1t")))
        val merged = merge(baseWorkbook(), ours, theirs)

        // Ours wins: the sheet is gone, the theirs edit is one structural conflict resolved to ours.
        assertEquals(1, merged.sheets.size)
        assertEquals(1, merged.structuralConflicts)
        assertEquals(0, merged.conflicts)
    }

    @Test
    fun `theirs deleting a sheet that ours edited keeps ours`() {
        val ours = xls("Data" to gridRows, "Notes" to listOf(listOf("N"), listOf("n1o")))
        val theirs = xls("Data" to gridRows)
        val merged = merge(baseWorkbook(), ours, theirs)

        val notes = merged.sheets.single { it.key == "Notes" }
        assertEquals(MergedSheet.Kind.MERGED, notes.kind)
        assertNull(notes.theirsIndex)
        assertEquals(1, notes.structuralConflicts)
        assertEquals(1, merged.structuralConflicts)
        assertEquals(0, merged.conflicts)
    }

    // ------------------------------------------------------------ insertions

    @Test
    fun `theirs inserting a row adds it to the result`() {
        val theirs = xls("Data" to listOf(header, rowX, rowY, rowZ, extraRow), "Notes" to notesRows)
        val merged = merge(baseWorkbook(), baseWorkbook(), theirs)

        val sheet = merged.sheet("Data")
        assertEquals(0, merged.conflicts)
        val inserted = sheet.rows[4]
        assertTrue(inserted is InsertedLine)
        assertEquals(4, (inserted as InsertedLine).theirs)
        // The new row's values come from theirs.
        assertTrue(sheet.cells.values.all { it.state == CellState.AUTO_THEIRS })
    }

    @Test
    fun `ours inserting a row is kept`() {
        val ours = xls("Data" to listOf(header, rowX, rowY, rowZ, extraRow), "Notes" to notesRows)
        val merged = merge(baseWorkbook(), ours, baseWorkbook())

        val sheet = merged.sheet("Data")
        assertEquals(0, merged.conflicts)
        val kept = sheet.rows[4]
        assertTrue(kept is KeptLine)
        assertNull((kept as KeptLine).base)
        assertNull(kept.theirs)
    }

    @Test
    fun `theirs inserting a column is added to the result`() {
        val theirs = xls(
            "Data" to listOf(header + "D", rowX + "4", rowY + "5", rowZ + "6"),
            "Notes" to notesRows,
        )
        val merged = merge(baseWorkbook(), baseWorkbook(), theirs)

        val sheet = merged.sheet("Data")
        assertEquals(0, merged.conflicts)
        val inserted = sheet.cols[3]
        assertTrue(inserted is InsertedLine)
        assertEquals(3, (inserted as InsertedLine).theirs)
        // The header of the new column comes from theirs.
        assertEquals(CellState.AUTO_THEIRS, sheet.cell(0, 3)!!.state)
        assertEquals("D", sheet.cell(0, 3)!!.theirs!!.text)
    }

    @Test
    fun `theirs adding a sheet inserts it`() {
        val theirs = xls("Data" to gridRows, "New" to listOf(listOf("n"), listOf("v1")))
        val merged = merge(baseWorkbook(), baseWorkbook(), theirs)

        val inserted = merged.sheets.single { it.kind == MergedSheet.Kind.INSERTED }
        assertEquals("New", inserted.key)
        assertEquals("New", inserted.name)
        assertEquals(1, inserted.theirsIndex)
        assertNull(inserted.oursIndex)
        assertTrue(inserted.isInserted)
        assertEquals(0, merged.conflicts)
    }

    // ------------------------------------------------------------ base index

    @Test
    fun `a three-way sheet carries the index of its base sheet`() {
        val merged = merge(baseWorkbook(), baseWorkbook(), baseWorkbook())

        assertEquals(0, merged.sheet("Data").baseIndex)
        assertEquals(1, merged.sheet("Notes").baseIndex)
    }

    @Test
    fun `a renamed sheet still points at its base sheet`() {
        // Theirs renames "Data" to "Main": the differ pairs the two sheets, so the base anchor
        // survives the rename (the pairing is the engine's, not a name lookup).
        val theirs = xls("Main" to gridRows, "Notes" to notesRows)
        val merged = merge(baseWorkbook(), baseWorkbook(), theirs)

        val sheet = merged.sheet("Data")
        assertEquals("Main", sheet.name)
        assertEquals(0, sheet.baseIndex)
    }

    @Test
    fun `an inserted sheet has no base index`() {
        val theirs = xls("Data" to gridRows, "New" to listOf(listOf("n"), listOf("v1")))
        val merged = merge(baseWorkbook(), baseWorkbook(), theirs)

        val inserted = merged.sheets.single { it.isInserted }
        assertEquals("New", inserted.key)
        assertNull(inserted.baseIndex)
        // The sheets anchored in the base keep theirs.
        assertEquals(0, merged.sheet("Data").baseIndex)
    }

    @Test
    fun `an ours-only leftover sheet has no base index`() {
        // "Local" exists only in ours; the base does not know it, so there is no base anchor.
        val ours = xls("Data" to gridRows, "Notes" to notesRows, "Local" to listOf(listOf("l")))
        val merged = merge(baseWorkbook(), ours, baseWorkbook())

        assertNull(merged.sheet("Local").baseIndex)
        assertEquals(0, merged.sheet("Data").baseIndex)
        assertEquals(1, merged.sheet("Notes").baseIndex)
    }

    @Test
    fun `a sheet theirs deleted but ours edited keeps its base index`() {
        val ours = xls("Data" to gridRows, "Notes" to listOf(listOf("N"), listOf("n1o")))
        val theirs = xls("Data" to gridRows)
        val merged = merge(baseWorkbook(), ours, theirs)

        val notes = merged.sheets.single { it.key == "Notes" }
        assertEquals(MergedSheet.Kind.MERGED, notes.kind)
        assertEquals(1, notes.baseIndex)
    }

    @Test
    fun `a dropped sheet carries the index of its base sheet`() {
        val theirs = xls("Data" to gridRows)
        val merged = merge(baseWorkbook(), baseWorkbook(), theirs)

        val notes = merged.sheets.single { it.key == "Notes" }
        assertEquals(MergedSheet.Kind.DROPPED, notes.kind)
        assertEquals(1, notes.baseIndex)
    }

    @Test
    fun `a two-way merge has no base index anywhere`() {
        val ours = xls("Data" to gridRows, "Notes" to notesRows)
        val theirs = xls("Data" to gridRows, "Notes" to notesRows, "Extra" to listOf(listOf("e")))
        val merged = MergeEngine.merge(null, parse(ours), parse(theirs))

        assertEquals(3, merged.sheets.size)
        assertTrue(merged.sheets.all { it.baseIndex == null })
    }

    // ------------------------------------------------------------ renames

    @Test
    fun `a sheet renamed by theirs keeps the new name`() {
        val theirs = xls("Main" to gridRows)
        val merged = merge(baseWorkbook(), baseWorkbook(), theirs)

        val sheet = merged.sheet("Data")
        assertEquals("Data", sheet.key)
        assertEquals("Main", sheet.name)
        assertEquals(MergedSheet.Kind.MERGED, sheet.kind)
        assertEquals(0, merged.conflicts)
    }

    @Test
    fun `a sheet renamed by ours keeps our name as the key`() {
        val ours = xls("Local" to gridRows, "Notes" to notesRows)
        val merged = merge(baseWorkbook(), ours, baseWorkbook())

        val sheet = merged.sheet("Local")
        assertEquals("Local", sheet.key)
        // A rename only ours made is kept: the result name is the ours name, not the base one.
        assertEquals("Local", sheet.name)
        assertEquals(MergedSheet.Kind.MERGED, sheet.kind)
        assertEquals(0, merged.conflicts)
        assertEquals(0, merged.structuralConflicts)
    }

    @Test
    fun `two different renames keep the ours name and report a conflict`() {
        val ours = xls("Local" to gridRows, "Notes" to notesRows)
        val theirs = xls("Other" to gridRows)
        val merged = merge(baseWorkbook(), ours, theirs)

        val sheet = merged.sheet("Local")
        assertEquals("Local", sheet.key)
        // Ours wins the double rename; the difference is one structural conflict.
        assertEquals("Local", sheet.name)
        assertEquals(1, sheet.structuralConflicts)
        assertEquals(1, merged.structuralConflicts)
    }

    @Test
    fun `two identical renames agree without a conflict`() {
        val ours = xls("Shared" to gridRows, "Notes" to notesRows)
        val theirs = xls("Shared" to gridRows, "Notes" to notesRows)
        val merged = merge(baseWorkbook(), ours, theirs)

        val sheet = merged.sheet("Shared")
        assertEquals("Shared", sheet.key)
        assertEquals("Shared", sheet.name)
        assertEquals(0, sheet.structuralConflicts)
        assertEquals(0, merged.structuralConflicts)
    }

    // ------------------------------------------------------------ two-way merge

    @Test
    fun `a two-way merge conflicts only on different non-empty values`() {
        val ours = xls("Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ))
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ))
        val merged = MergeEngine.merge(null, parse(ours), parse(theirs))

        val sheet = merged.sheet("Data")
        assertEquals(1, sheet.conflicts)
        assertEquals(CellState.CONFLICT, sheet.cell(1, 1)!!.state)
        // Identical non-empty cells never conflict; in two-way mode (no base) they are AUTO_OURS:
        // ours is the base of the result, so nothing has to be written.
        assertEquals(CellState.AUTO_OURS, sheet.cell(2, 1)!!.state)
    }

    @Test
    fun `a two-way merge takes the filled side when the other is empty`() {
        val ours = xls(
            "S1" to listOf(header, listOf("x", "1o"), rowY),
            "S2" to listOf(header, rowX, listOf("y")),
        )
        val theirs = xls(
            "S1" to listOf(header, listOf("x"), rowY),
            "S2" to listOf(header, rowX, listOf("y", "2")),
        )
        val merged = MergeEngine.merge(null, parse(ours), parse(theirs))

        // Ours filled, theirs empty: ours is kept.
        assertEquals(CellState.AUTO_OURS, merged.sheet("S1").cell(1, 1)!!.state)
        // Ours empty, theirs filled: theirs wins.
        assertEquals(CellState.AUTO_THEIRS, merged.sheet("S2").cell(2, 1)!!.state)
        assertEquals(0, merged.conflicts)
    }

    // ------------------------------------------------------------ empty sides

    @Test
    fun `both sides adding the same sheet on an empty base merges it`() {
        val ours = xls("Data" to listOf(header, listOf("x", "1o", "p"), rowY, rowZ))
        val theirs = xls("Data" to listOf(header, listOf("x", "1t", "p"), rowY, rowZ))
        val merged = merge(emptyWorkbook(), ours, theirs)

        val sheet = merged.sheets.single()
        assertEquals("Data", sheet.key)
        assertEquals(MergedSheet.Kind.MERGED, sheet.kind)
        assertEquals(1, merged.conflicts)
        assertEquals(CellState.CONFLICT, sheet.cell(1, 1)!!.state)
    }

    @Test
    fun `merging against an empty workbook keeps the other side`() {
        val merged = MergeEngine.merge(null, parse(xls("Data" to gridRows)), parse(emptyWorkbook()))

        val sheet = merged.sheets.single()
        assertEquals("Data", sheet.key)
        assertEquals(MergedSheet.Kind.MERGED, sheet.kind)
        assertNull(sheet.theirsIndex)
        assertEquals(0, merged.conflicts)
    }

    // ------------------------------------------------------------ empty changes

    @Test
    fun `formatting-only and whitespace changes are not conflicts`() {
        val ours = workbookWithFormattingAndWhitespace()
        val merged = merge(baseWorkbook(), ours, baseWorkbook())

        val sheet = merged.sheet("Data")
        // A bold restyle of the same value and a whitespace-only cell stay invisible to the merge.
        assertEquals(0, merged.conflicts)
        assertEquals(0, sheet.conflicts)
        assertTrue(sheet.cells.isEmpty())
        assertTrue(sheet.cells.values.none { it.isConflict })
    }

    // ------------------------------------------------------------ fixtures

    private fun baseWorkbook(): ByteArray = xls("Data" to gridRows, "Notes" to notesRows)

    /** Our "Data" sheet with (1,1) bold at the same value and a whitespace-only cell at (2,3). */
    private fun workbookWithFormattingAndWhitespace(): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            val sheet = workbook.createSheet("Data")
            gridRows.forEachIndexed { rowIndex, cells ->
                val row = sheet.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            val bold = workbook.createCellStyle().apply {
                setFont(workbook.createFont().apply { bold = true })
            }
            sheet.getRow(1).getCell(1).cellStyle = bold
            sheet.getRow(2).createCell(3).setCellValue("   ")

            val notes = workbook.createSheet("Notes")
            notesRows.forEachIndexed { rowIndex, cells ->
                val row = notes.createRow(rowIndex)
                cells.forEachIndexed { colIndex, text -> row.createCell(colIndex).setCellValue(text) }
            }
            return write(workbook)
        } finally {
            workbook.close()
        }
    }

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
            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    private fun emptyWorkbook(): ByteArray {
        val workbook = HSSFWorkbook()
        try {
            return write(workbook)
        } finally {
            workbook.close()
        }
    }

    private fun write(workbook: HSSFWorkbook): ByteArray {
        val out = ByteArrayOutputStream()
        workbook.write(out)
        return out.toByteArray()
    }

    private fun parse(bytes: ByteArray) = WorkbookParser.open(bytes, Locale.US)

    private fun merge(base: ByteArray?, ours: ByteArray, theirs: ByteArray): MergedWorkbook =
        MergeEngine.merge(base?.let(::parse), parse(ours), parse(theirs))

    private fun MergedWorkbook.sheet(key: String): MergedSheet = sheets.single { it.key == key }

    private fun MergedSheet.cell(row: Int, col: Int): CellDecision? = cells[CellRange.keyOf(row, col)]
}