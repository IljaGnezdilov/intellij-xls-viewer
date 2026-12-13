package org.cprime.xlsviewer.merge

import org.apache.poi.ss.usermodel.FormulaError
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.diff.DiffRevert
import org.cprime.xlsviewer.edit.CellValue
import org.cprime.xlsviewer.edit.WorkbookEdit
import org.cprime.xlsviewer.edit.WorkbookWriter
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellModel
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.XlsDocument
import java.util.Locale

/**
 * Turns the result of [MergeEngine] into a [WorkbookEdit] journal over the ours workbook.
 *
 * The journal is replayed strictly in order by [WorkbookWriter.render], so every edit carries
 * coordinates that are valid at the moment it is applied. The plan is built in three blocks:
 *
 *  1. everything inside a worksheet - the rename, the dropped lines and the inserted lines - on
 *     the *original* ours sheet indexes, because none of them changes the number or the order of
 *     the sheets;
 *  2. the dropped worksheets, by descending index, so a removal never invalidates a later one;
 *  3. the inserted worksheets, by ascending position in the merged order.
 *
 * Only cell values are merged: a kept line moves with the sheet content (POI shifts rows and
 * columns), and a value taken from theirs borrows its number format and date system through
 * [DiffRevert.appendValue], the same rule a diff revert follows. Formatting of the ours workbook
 * is never touched.
 */
object MergeWriter {

    /**
     * The journal that turns [ours] into the merged workbook. A pure function: nothing is read or
     * written here, [render] applies the journal to the original bytes.
     *
     * Conflicts must be resolved before the plan is built: an unresolved conflict keeps the ours
     * value, like [MergeDecision.OURS].
     *
     * @throws MergeException when the journal would exceed [MergeEngine.MAX_MERGE_EDITS].
     */
    fun plan(merged: MergedWorkbook, ours: XlsDocument, theirs: XlsDocument): List<WorkbookEdit> {
        val edits = ArrayList<WorkbookEdit>()

        // 1. In-sheet edits and renames, on the original ours sheet indexes.
        for (sheet in merged.sheets) {
            if (sheet.kind == MergedSheet.Kind.MERGED) planMergedSheet(edits, sheet, ours, theirs)
        }

        // 2. Dropped sheets, highest index first: a removal shifts every sheet above it down.
        for (index in merged.sheets.filter { it.isDropped }.mapNotNull { it.oursIndex }.distinct().sortedDescending()) {
            edits += WorkbookEdit.DeleteSheet(index)
        }

        // 3. Inserted sheets, in merged order: the position of an entry is its index in the
        //    result sequence (ours sheets minus the dropped ones, plus the inserted ones), which
        //    is a valid position at the moment the sheet is created.
        var position = 0
        for (sheet in merged.sheets) {
            if (sheet.isDropped) continue
            if (sheet.isInserted) planInsertedSheet(edits, sheet, position, ours, theirs)
            position++
        }

        if (edits.size > MergeEngine.MAX_MERGE_EDITS) {
            throw MergeException(
                // The numbers go as text: MessageFormat would group the digits ("200,000").
                XlsViewerBundle.message(
                    "merge.error.journal",
                    edits.size.toString(),
                    MergeEngine.MAX_MERGE_EDITS.toString(),
                ),
            )
        }
        return edits
    }

    /**
     * Renders [oursBytes] into the merged workbook. The caller validates the result (for example
     * with `WorkbookParser.open`) and writes it; this function only replays the journal.
     */
    fun render(
        oursBytes: ByteArray,
        merged: MergedWorkbook,
        ours: XlsDocument,
        theirs: XlsDocument,
        locale: Locale = Locale.getDefault(),
    ): ByteArray = WorkbookWriter.render(oursBytes, plan(merged, ours, theirs), locale)

    // ------------------------------------------------------------------ merged sheets

    private fun planMergedSheet(
        edits: MutableList<WorkbookEdit>,
        sheet: MergedSheet,
        ours: XlsDocument,
        theirs: XlsDocument,
    ) {
        val sheetIndex = sheet.oursIndex ?: return
        val oursSheet = ours.sheets.getOrNull(sheetIndex) ?: return

        // Rename first: it does not move any sheet, so the index stays valid for everything below.
        if (sheet.name != oursSheet.name) edits += WorkbookEdit.RenameSheet(sheetIndex, sheet.name)

        // Dropped lines: every DeleteRows/DeleteColumns makes POI shift the whole tail and take
        // every merged region out and back, so a run of adjacent dropped lines becomes a single
        // deletion instead of one edit per line. Runs are applied highest first, so a deletion
        // never shifts the indexes of a run below it.
        for ((start, count) in droppedRuns(sheet.rows).sortedByDescending { it.first }) {
            edits += WorkbookEdit.DeleteRows(sheetIndex, start, count)
        }
        for ((start, count) in droppedRuns(sheet.cols).sortedByDescending { it.first }) {
            edits += WorkbookEdit.DeleteColumns(sheetIndex, start, count)
        }

        // Inserted lines, bottom-most first. A target is the number of kept lines before the
        // insertion in the result: after the deletions the grid holds exactly the kept lines in
        // result order, so the insertion lands between them. Insertions that share a target keep
        // their relative order by being applied from the bottom of the list upwards.
        val rowInsertions = insertionPositions(sheet.rows)
        for ((target, _) in rowInsertions) edits += WorkbookEdit.InsertRows(sheetIndex, target, 1)
        val colInsertions = insertionPositions(sheet.cols)
        for ((target, _) in colInsertions) edits += WorkbookEdit.InsertColumns(sheetIndex, target, 1)

        // Cell values. The engine keys a decision by the position in the full result list, which
        // counts the dropped lines too; the physical grid is packed without them, so the edit
        // goes to the compacted position: the number of surviving lines before it.
        val rowTargets = compactedPositions(sheet.rows)
        val colTargets = compactedPositions(sheet.cols)
        val theirsSheet = sheet.theirsIndex?.let { theirs.sheets.getOrNull(it) }
        for ((key, decision) in sheet.cells) {
            val rowPos = (key ushr 32).toInt()
            val colPos = (key and 0xFFFF_FFFFL).toInt()
            if (sheet.rows.getOrNull(rowPos) is DroppedLine) continue
            if (sheet.cols.getOrNull(colPos) is DroppedLine) continue
            val row = rowTargets[rowPos]
            val col = colTargets[colPos]
            if (decision.isConflict && decision.resolution == MergeDecision.EDITED) {
                // An edited value has no style id of its own: it must not go through appendValue,
                // which would look the format up in the theirs style table. It keeps the format
                // of the ours cell at this position (see appendEditedValue). EDITED without a
                // value behaves like OURS: nothing is written and the ours cell stays.
                val edited = decision.editedValue
                if (edited != null) appendEditedValue(edits, sheetIndex, oursSheet, decision.ours, row, col, edited)
                continue
            }
            val writes = decision.state == CellState.AUTO_THEIRS ||
                (decision.isConflict && decision.resolution == MergeDecision.THEIRS)
            if (!writes) continue
            DiffRevert.appendValue(
                edits,
                sheetIndex,
                theirsSheet ?: oursSheet,
                theirs.date1904,
                ours.date1904,
                row,
                col,
                decision.resolvedCell(),
            )
        }
    }

    /**
     * Writes an [MergeDecision.EDITED] value. The value was typed by the user, so its style id
     * relates to no workbook: its number format is the [CellModel.formatOverride] the UI set
     * explicitly or, failing that, the format of the ours cell at this position (the "the
     * formatting comes from ours" contract) - never a lookup in the theirs style table. A date
     * serial typed into the merge UI is already in the ours date system and is written as is.
     */
    private fun appendEditedValue(
        edits: MutableList<WorkbookEdit>,
        sheetIndex: Int,
        oursSheet: SheetModel,
        oursCell: CellModel?,
        row: Int,
        col: Int,
        value: CellModel,
    ) {
        val format = value.formatOverride ?: oursCell?.let { DiffRevert.numberFormat(oursSheet, it) }
        when (value.kind) {
            CellKind.BLANK -> edits += WorkbookEdit.SetCell(sheetIndex, row, col, CellValue.Blank)
            CellKind.TEXT -> edits += WorkbookEdit.SetCell(sheetIndex, row, col, CellValue.Text(value.text))
            CellKind.BOOLEAN -> edits += WorkbookEdit.SetCell(
                sheetIndex,
                row,
                col,
                CellValue.BooleanValue(value.text.equals("TRUE", ignoreCase = true)),
            )

            CellKind.ERROR -> {
                val error = runCatching { FormulaError.forString(value.text) }.getOrNull()
                edits += if (error != null) {
                    WorkbookEdit.SetCell(sheetIndex, row, col, CellValue.ErrorValue(error.code))
                } else {
                    WorkbookEdit.SetCell(sheetIndex, row, col, CellValue.Text(value.text))
                }
            }

            CellKind.NUMBER, CellKind.DATE -> {
                val number = value.numericValue ?: value.text.toDoubleOrNull()
                edits += if (number == null) {
                    WorkbookEdit.SetCell(sheetIndex, row, col, CellValue.Text(value.text))
                } else {
                    WorkbookEdit.SetNumber(sheetIndex, row, col, number, format)
                }
            }
        }
    }

    /** (start, count) of every run of adjacent physical lines, in ascending start order. */
    private fun droppedRuns(lines: List<LineEntry>): List<Pair<Int, Int>> {
        val result = ArrayList<Pair<Int, Int>>()
        for (entry in lines.filterIsInstance<DroppedLine>().sortedBy { it.ours }) {
            val last = result.lastOrNull()
            if (last != null && last.first + last.second == entry.ours) {
                result[result.lastIndex] = last.first to last.second + 1
            } else {
                result += entry.ours to 1
            }
        }
        return result
    }

    /**
     * The physical position of every line after the dropped ones are removed: the number of
     * surviving lines strictly before it. Insertions land on this scale too (their target is the
     * number of kept lines before them), so a cell edit and the lines around it agree.
     */
    private fun compactedPositions(lines: List<LineEntry>): IntArray {
        val result = IntArray(lines.size)
        var count = 0
        for ((position, entry) in lines.withIndex()) {
            result[position] = count
            if (entry !is DroppedLine) count++
        }
        return result
    }

    /** (target, list position) of every insertion, bottom-most first; ties keep list order. */
    private fun insertionPositions(lines: List<LineEntry>): List<Pair<Int, Int>> {
        val result = ArrayList<Pair<Int, Int>>()
        var keptBefore = 0
        for ((position, entry) in lines.withIndex()) {
            when (entry) {
                is KeptLine -> keptBefore++
                is InsertedLine -> result += keptBefore to position
                is DroppedLine -> Unit // dropped lines are removed before the insertions and never count
            }
        }
        return result.sortedWith(compareByDescending<Pair<Int, Int>> { it.first }.thenByDescending { it.second })
    }

    // ------------------------------------------------------------------ inserted sheets

    private fun planInsertedSheet(
        edits: MutableList<WorkbookEdit>,
        sheet: MergedSheet,
        position: Int,
        ours: XlsDocument,
        theirs: XlsDocument,
    ) {
        edits += WorkbookEdit.InsertSheet(position, sheet.name)
        val theirsSheet = sheet.theirsIndex?.let { theirs.sheets.getOrNull(it) } ?: return
        // The same rule that recreates a deleted sheet in the diff: values only, no formatting.
        for (row in 0 until theirsSheet.usedRows) {
            val rowModel = theirsSheet.rows.getOrNull(row) ?: continue
            for (col in 0 until rowModel.cells.size) {
                val cell = rowModel.cellAt(col) ?: continue
                if (cell.kind == CellKind.BLANK) continue
                DiffRevert.appendValue(edits, position, theirsSheet, theirs.date1904, ours.date1904, row, col, cell)
            }
        }
    }
}
