package org.cprime.xlsviewer.edit

import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.ss.usermodel.FormulaError
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellModel
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.StyleTable
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.CellFormatting
import org.cprime.xlsviewer.parse.LineMetrics
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.min

/**
 * In-memory state of one opened workbook: the current document, the journal of applied changes
 * and the undo/redo stacks. Cell values are applied to the model immediately; structural changes
 * are rendered by [WorkbookWriter] and the caller passes the reparsed document back.
 */
class EditSession(
    val locale: Locale,
    initialBytes: ByteArray,
    initialDocument: XlsDocument,
    /**
     * Keeps one empty spare row and column beyond the parsed extent and the content, so the
     * editor can offer a place to type a new row/column without a structural edit. The editor
     * turns this on for writable workbooks; parsing, the diff and read-only views keep the exact
     * file extent. The extent is recomputed after every change, so clearing or undoing the last
     * value removes the appended row/column again.
     */
    private val spareTail: Boolean = true,
) {
    /**
     * Identity of the workbook this session edits. Copied cells remember it, so a paste can
     * reuse the XF records of the same workbook and falls back to plain values elsewhere.
     */
    val id: String = UUID.randomUUID().toString()

    var document: XlsDocument = initialDocument.withTail()
        private set

    private var baseline = initialBytes
    private var baselineDocument = document
    private val journal = ArrayList<WorkbookEdit>()
    private val undoStack = ArrayList<AppliedEdit>()
    private val redoStack = ArrayList<AppliedEdit>()

    /**
     * Formatting pasted from other workbooks, keyed by the style id this session assigned to it.
     * Those ids start at [StyleTable.PORTABLE_BASE] and have no XF record: the grid renders them
     * from this map, and [WorkbookEdit.SetCellStyle] makes POI create the record on save.
     */
    private val portableStyles = HashMap<Int, CellStyleModel>()
    private val portableIds = HashMap<CellStyleModel, Int>()

    /** Last table handed to the sheets, so a merged table is not rebuilt on every edit. */
    private var mergedTable: StyleTable? = null
    private var nextPortableStyle = StyleTable.PORTABLE_BASE
    private var stylesRegistered = false

    val baselineBytes: ByteArray get() = baseline

    val isModified: Boolean get() = journal.isNotEmpty()

    val canUndo: Boolean get() = undoStack.isNotEmpty()

    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun journalSnapshot(): List<WorkbookEdit> = journal.toList()

    /** Replaces the document and re-applies the editor's invariants. */
    private fun assign(value: XlsDocument) {
        document = value.withTail().withPortableStyles()
    }

    private fun XlsDocument.withTail(): XlsDocument = if (spareTail) padded() else this

    /**
     * Adds the formatting pasted from other workbooks to every style table of [this] document.
     * The parser builds one table per workbook, so the merged table has to be installed once and
     * then reused: rebuilding it per cell edit would copy the whole style map on every keystroke.
     */
    private fun XlsDocument.withPortableStyles(): XlsDocument {
        if (portableStyles.isEmpty()) return this
        val current = sheets.firstOrNull()?.styles ?: return this
        if (mergedTable === current) return this
        val merged = current.withStyles(portableStyles)
        mergedTable = merged
        return withStyleTable(merged)
    }

    /**
     * Registers formatting copied from another workbook and returns the style id of this
     * session. Equal appearances share one id, so a pasted block adds at most a handful of
     * styles no matter how many cells it has.
     */
    private fun registerStyle(style: CellStyleModel): Int {
        val normalized = style.copy(index = 0)
        portableIds[normalized]?.let { return it }
        val id = nextPortableStyle++
        portableIds[normalized] = id
        portableStyles[id] = normalized
        // The table the sheets reference was merged from the styles known at that moment; a new
        // id is not in it yet, so the next assign has to build it again. Without this only the
        // first cross-workbook paste of a session shows its formatting: the later cells point at
        // ids the table does not hold and fall back to the workbook default.
        mergedTable = null
        stylesRegistered = true
        return id
    }

    private fun clearPortableStyles() {
        portableStyles.clear()
        portableIds.clear()
        mergedTable = null
        stylesRegistered = false
    }

    /**
     * Applies a typed value to the model and records it in the journal. Returns the cell that is
     * now displayed, or `null` when the edit was a no-op or outside the sheet.
     */
    fun applyCell(sheetIndex: Int, row: Int, col: Int, value: CellValue): CellModel? {
        val sheet = sheetAt(sheetIndex) ?: return null
        if (row !in 0 until sheet.rowCount || col !in 0 until sheet.colCount) return null
        val existing = sheet.cell(row, col)
        val updated = buildCell(sheet, row, col, existing, value)
        if (existing == null && updated == null) return null
        if (existing != null && updated != null && sameCell(existing, updated)) return existing

        assign(document.replaceSheet(sheetIndex, sheet.withCell(row, col, updated)))
        val edit = WorkbookEdit.SetCell(sheetIndex, row, col, value)
        journal += edit
        undoStack += AppliedEdit.Cell(edit, existing, updated)
        redoStack.clear()
        return updated
    }

    /**
     * Pastes a copied block.
     *
     * Formatting travels two ways. A block copied from this very workbook reuses the XF records
     * of its style ids ([WorkbookEdit.SetCellFormat]), which keeps the parts of the appearance
     * the viewer does not model. A block from another workbook carries a portable description of
     * every style instead, and [WorkbookEdit.SetCellStyle] makes the saved workbook build them.
     * Without any formatting hint the cells are pasted as values into the existing formatting.
     */
    fun applyPaste(
        sheetIndex: Int,
        targetRow: Int,
        targetCol: Int,
        block: ClipboardBlock,
        sameWorkbook: Boolean,
        mode: PasteMode = PasteMode.ALL,
    ): PasteResult? = applyPaste(
        sheetIndex,
        PasteTargets.at(targetRow, targetCol, block.rowCount, block.colCount),
        block,
        sameWorkbook,
        mode,
    )

    /**
     * Pastes a copied block at explicit [targets], the same rules as the anchor overload with
     * every block row and column mapped onto the sheet by [PasteTargets]. A block row or column
     * without a target (a selection smaller than the block) is skipped.
     */
    fun applyPaste(
        sheetIndex: Int,
        targets: PasteTargets,
        block: ClipboardBlock,
        sameWorkbook: Boolean,
        mode: PasteMode = PasteMode.ALL,
    ): PasteResult? {
        if (block.rowCount <= 0 || block.colCount <= 0) return null
        return pasteCells(sheetIndex, targets, block.rowCount, block.colCount) { row, col ->
            val cell = block.rows.getOrNull(row)?.getOrNull(col) ?: return@pasteCells null
            val style = when {
                mode == PasteMode.VALUES_ONLY -> null
                sameWorkbook && cell.styleId < StyleTable.PORTABLE_BASE -> PasteStyle.Record(cell.styleId)
                else -> block.styleOf(cell)?.let { PasteStyle.Portable(registerStyle(it), it.copy(index = 0)) }
            }
            when (mode) {
                PasteMode.FORMAT_ONLY -> PasteSource(style) { existing -> formattedValue(existing) }
                else -> {
                    val value = clipboardValue(cell, block)
                    PasteSource(style) { value }
                }
            }
        }
    }

    /**
     * Pastes a table read from an HTML fragment of Excel, LibreOffice or Google Sheets. The
     * cells are already typed by [CellValueParser]; the styles are portable descriptions, just
     * like those of a block copied from another workbook.
     */
    fun applyHtml(
        sheetIndex: Int,
        targetRow: Int,
        targetCol: Int,
        table: HtmlTable,
        mode: PasteMode = PasteMode.ALL,
    ): PasteResult? = applyHtml(
        sheetIndex,
        PasteTargets.at(targetRow, targetCol, table.rowCount, table.colCount),
        table,
        mode,
    )

    /** Pastes an HTML table at explicit [targets], like [applyPaste]. */
    fun applyHtml(
        sheetIndex: Int,
        targets: PasteTargets,
        table: HtmlTable,
        mode: PasteMode = PasteMode.ALL,
    ): PasteResult? {
        if (table.rowCount <= 0 || table.colCount <= 0) return null
        val base = sheetAt(sheetIndex)?.styles?.default ?: HtmlStyle.NEUTRAL
        return pasteCells(sheetIndex, targets, table.rowCount, table.colCount) { row, col ->
            val cell = table.rows.getOrNull(row)?.getOrNull(col) ?: return@pasteCells null
            val style = if (mode == PasteMode.VALUES_ONLY) {
                null
            } else {
                cell.style?.let { description ->
                    val resolved = description.resolve(base)
                    PasteStyle.Portable(registerStyle(resolved), resolved)
                }
            }
            when (mode) {
                PasteMode.FORMAT_ONLY -> PasteSource(style) { existing -> formattedValue(existing) }
                else -> PasteSource(style) { cell.value }
            }
        }
    }

    /**
     * The single paste loop: resolves the style and the value of every cell, applies the value to
     * the model and records the journal entries. [source] is called before anything is written,
     * because registering a portable style has to reach the style table first.
     */
    private fun pasteCells(
        sheetIndex: Int,
        targets: PasteTargets,
        rowCount: Int,
        colCount: Int,
        source: (rowOffset: Int, colOffset: Int) -> PasteSource?,
    ): PasteResult? {
        sheetAt(sheetIndex) ?: return null
        val sources = ArrayList<Array<PasteSource?>>(rowCount)
        for (row in 0 until rowCount) {
            sources += Array(colCount) { col -> source(row, col) }
        }
        if (stylesRegistered) {
            stylesRegistered = false
            assign(document)
        }
        val sheet = grownToFit(
            sheetAt(sheetIndex) ?: return null,
            targets,
            rowCount,
            colCount,
        ) ?: return null
        val range = pastedRange(sheet, targets, rowCount, colCount) ?: return null
        val clipped = isClipped(targets, rowCount, colCount)
        val changes = ArrayList<BlockChange>()
        val edits = ArrayList<WorkbookEdit>()
        for (rowOffset in 0 until rowCount) {
            val row = targets.rows.getOrNull(rowOffset) ?: continue
            if (row !in 0 until sheet.rowCount) continue
            val sourceRow = sources[rowOffset]
            for (colOffset in 0 until colCount) {
                val col = targets.cols.getOrNull(colOffset) ?: continue
                if (col !in 0 until sheet.colCount) continue
                if (isMergeCovered(sheet, row, col)) continue
                val cell = sourceRow.getOrNull(colOffset) ?: continue
                val existing = sheet.cell(row, col)
                val styleId = when (val style = cell.style) {
                    null -> null
                    is PasteStyle.Record -> style.index
                    is PasteStyle.Portable -> style.id
                }
                val value = cell.value(existing)
                val updated = if (value != null) {
                    val seed = styleId?.let { CellModel(row, col, CellKind.BLANK, "", it) } ?: existing
                    buildCell(sheet, row, col, seed, value)
                } else {
                    restyleCell(sheet, row, col, existing, styleId)
                }
                if (existing == null && updated == null) continue
                if (existing != null && updated != null && sameCell(existing, updated)) continue
                if (styleId != null) {
                    val portable = cell.style as? PasteStyle.Portable
                    edits += if (portable != null) {
                        WorkbookEdit.SetCellStyle(sheetIndex, row, col, portable.model)
                    } else {
                        WorkbookEdit.SetCellFormat(sheetIndex, row, col, styleId)
                    }
                }
                if (value != null) edits += WorkbookEdit.SetCell(sheetIndex, row, col, value)
                changes += BlockChange(row, col, existing, updated)
            }
        }
        commitBlock(sheetIndex, sheet, changes, edits)
        return PasteResult(range, clipped, changes.size)
    }

    /** The value an already filled cell keeps when only its formatting is pasted. */
    private fun formattedValue(existing: CellModel?): CellValue? = when {
        existing == null -> CellValue.Blank
        // A formula and an error value survive "paste formatting": only the style is rewritten.
        existing.formula != null -> null
        existing.kind == CellKind.ERROR -> null
        existing.kind == CellKind.BLANK -> CellValue.Blank
        existing.kind == CellKind.TEXT -> CellValue.Text(existing.text)
        existing.kind == CellKind.BOOLEAN -> CellValue.BooleanValue(existing.text.equals("TRUE", ignoreCase = true))
        else -> existing.numericValue?.let { CellValue.Number(it) }
    }

    /**
     * Re-applies only the formatting of a cell whose value cannot be rewritten, i.e. a formula.
     * The display text of a numeric result is recomputed with the new number format, so the grid
     * does not wait for the next parse to show it.
     */
    private fun restyleCell(
        sheet: SheetModel,
        row: Int,
        col: Int,
        existing: CellModel?,
        styleId: Int?,
    ): CellModel? {
        if (existing == null) return styleId?.let { CellModel(row, col, CellKind.BLANK, "", it) }
        if (styleId == null) return existing
        val style = sheet.styles[styleId]
        val numeric = existing.numericValue
        if (numeric == null) {
            return CellModel(row, col, existing.kind, existing.text, styleId, formula = existing.formula)
        }
        val text = CellFormatting.formatNumber(
            numeric,
            style.dataFormatIndex,
            style.dataFormat,
            document.date1904,
            locale,
        )
        val isDate = CellFormatting.isDateFormat(style.dataFormatIndex, style.dataFormat)
        return CellModel(
            row,
            col,
            if (isDate) CellKind.DATE else CellKind.NUMBER,
            text,
            styleId,
            formula = existing.formula,
            numericValue = numeric,
        )
    }

    /** Pastes values as if they were typed into the cells: the target formatting is kept. */
    fun applyValues(
        sheetIndex: Int,
        targetRow: Int,
        targetCol: Int,
        values: List<List<CellValue>>,
    ): PasteResult? {
        val colCount = values.maxOfOrNull { it.size } ?: 0
        if (values.isEmpty() || colCount == 0) return null
        return applyValues(
            sheetIndex,
            PasteTargets.at(targetRow, targetCol, values.size, colCount),
            values,
        )
    }

    /** Pastes typed [values] at explicit [targets], like [applyPaste]. */
    fun applyValues(
        sheetIndex: Int,
        targets: PasteTargets,
        values: List<List<CellValue>>,
    ): PasteResult? {
        val colCount = values.maxOfOrNull { it.size } ?: 0
        if (values.isEmpty() || colCount == 0) return null
        val sheet = grownToFit(
            sheetAt(sheetIndex) ?: return null,
            targets,
            values.size,
            colCount,
        ) ?: return null
        val range = pastedRange(sheet, targets, values.size, colCount) ?: return null
        val clipped = isClipped(targets, values.size, colCount)
        val changes = ArrayList<BlockChange>()
        val edits = ArrayList<WorkbookEdit>()
        for (rowOffset in values.indices) {
            val row = targets.rows.getOrNull(rowOffset) ?: continue
            if (row !in 0 until sheet.rowCount) continue
            val sourceRow = values[rowOffset]
            for (colOffset in 0 until colCount) {
                val col = targets.cols.getOrNull(colOffset) ?: continue
                if (col !in 0 until sheet.colCount) continue
                if (isMergeCovered(sheet, row, col)) continue
                val value = sourceRow.getOrNull(colOffset) ?: continue
                val existing = sheet.cell(row, col)
                val updated = buildCell(sheet, row, col, existing, value)
                if (existing == null && updated == null) continue
                if (existing != null && updated != null && sameCell(existing, updated)) continue
                edits += WorkbookEdit.SetCell(sheetIndex, row, col, value)
                changes += BlockChange(row, col, existing, updated)
            }
        }
        commitBlock(sheetIndex, sheet, changes, edits)
        return PasteResult(range, clipped, changes.size)
    }

    /**
     * Clears formatting of every cell in the range: the cells get the workbook default style,
     * values and formulas stay. Returns false when there was nothing to clear.
     */
    fun applyClearFormat(sheetIndex: Int, startRow: Int, endRow: Int, startCol: Int, endCol: Int): Boolean =
        applyClearFormat(sheetIndex, listOf(CellRange(startRow, startCol, endRow, endCol)))

    /**
     * Clears formatting over several ranges as one undo step.
     *
     * One journal edit is recorded per range that actually changes a cell, ordered by their
     * coordinates so the journal replay is deterministic regardless of the order [ranges] come
     * in. When ranges overlap, their shared cells are changed once.
     */
    fun applyClearFormat(sheetIndex: Int, ranges: List<CellRange>): Boolean {
        val sheet = sheetAt(sheetIndex) ?: return false
        val changes = ArrayList<BlockChange>()
        val edits = ArrayList<WorkbookEdit>()
        val seen = HashSet<Long>()
        for (range in sortedRanges(ranges)) {
            val r0 = range.startRow.coerceIn(0, sheet.rowCount - 1)
            val r1 = range.endRow.coerceIn(r0, sheet.rowCount - 1)
            val c0 = range.startCol.coerceIn(0, sheet.colCount - 1)
            val c1 = range.endCol.coerceIn(c0, sheet.colCount - 1)
            var changed = false
            for (row in r0..r1) {
                val rowModel = sheet.rows.getOrNull(row) ?: continue
                val last = min(c1, rowModel.cells.size - 1)
                if (last < c0) continue
                for (col in c0..last) {
                    val cell = rowModel.cellAt(col) ?: continue
                    val isDefault = sheet.styles[cell.styleId].sameAppearance(sheet.styles.default)
                    if (isDefault && cell.formatOverride == null) continue
                    changed = true
                    if (!seen.add(CellRange.keyOf(row, col))) continue
                    changes += BlockChange(row, col, cell, clearCellFormat(sheet, row, col, cell))
                }
            }
            if (changed) edits += WorkbookEdit.ClearFormat(sheetIndex, r0, r1, c0, c1)
        }
        if (changes.isEmpty()) return false
        commitBlock(sheetIndex, sheet, changes, edits)
        return true
    }

    /** Clears values and formulas in the range, keeping the cell styles. */
    fun applyClearValues(sheetIndex: Int, startRow: Int, endRow: Int, startCol: Int, endCol: Int): Boolean =
        applyClearValues(sheetIndex, listOf(CellRange(startRow, startCol, endRow, endCol)))

    /**
     * Clears values and formulas over several ranges as one undo step; styles stay. The journal
     * edits are ordered by their coordinates, one per range that actually changes a cell, so the
     * replay does not depend on the order [ranges] come in.
     */
    fun applyClearValues(sheetIndex: Int, ranges: List<CellRange>): Boolean {
        val sheet = sheetAt(sheetIndex) ?: return false
        val changes = ArrayList<BlockChange>()
        val edits = ArrayList<WorkbookEdit>()
        val seen = HashSet<Long>()
        for (range in sortedRanges(ranges)) {
            val r0 = range.startRow.coerceIn(0, sheet.rowCount - 1)
            val r1 = range.endRow.coerceIn(r0, sheet.rowCount - 1)
            val c0 = range.startCol.coerceIn(0, sheet.colCount - 1)
            val c1 = range.endCol.coerceIn(c0, sheet.colCount - 1)
            var changed = false
            for (row in r0..r1) {
                val rowModel = sheet.rows.getOrNull(row) ?: continue
                val last = min(c1, rowModel.cells.size - 1)
                if (last < c0) continue
                for (col in c0..last) {
                    val cell = rowModel.cellAt(col) ?: continue
                    if (cell.kind == CellKind.BLANK && cell.formula == null) continue
                    changed = true
                    if (!seen.add(CellRange.keyOf(row, col))) continue
                    val cleared = if (sheet.styles[cell.styleId].sameAppearance(sheet.styles.default)) {
                        null
                    } else {
                        CellModel(row, col, CellKind.BLANK, "", cell.styleId)
                    }
                    changes += BlockChange(row, col, cell, cleared)
                }
            }
            if (changed) edits += WorkbookEdit.ClearValues(sheetIndex, r0, r1, c0, c1)
        }
        if (changes.isEmpty()) return false
        commitBlock(sheetIndex, sheet, changes, edits)
        return true
    }

    /**
     * Sets the height of every listed row, or resets them to the sheet default height when
     * [heightPx] is `null`. The indexes are clipped to the sheet, deduplicated and sorted, so one
     * call records one journal command. Returns false when nothing changed: the sheet does not
     * exist, the list holds no row of the sheet, or every listed row already has that height.
     */
    fun applyRowHeights(sheetIndex: Int, rows: List<Int>, heightPx: Float?): Boolean =
        applyLineSizes(sheetIndex, rows, heightPx, HeaderSelection.Axis.ROWS)

    /**
     * Sets the width of every listed column, or resets them to the sheet default width when
     * [widthPx] is `null`. Same rules as [applyRowHeights].
     */
    fun applyColumnWidths(sheetIndex: Int, columns: List<Int>, widthPx: Float?): Boolean =
        applyLineSizes(sheetIndex, columns, widthPx, HeaderSelection.Axis.COLUMNS)

    /**
     * The single row/column size edit. The requested size is normalised through [LineMetrics]
     * (a reset takes the sheet default), so the model holds exactly what a re-parse after saving
     * returns; a line whose current size differs by less than 0.001 px is left alone. Returns
     * false and records nothing when no line changes.
     */
    private fun applyLineSizes(
        sheetIndex: Int,
        lines: List<Int>,
        sizePx: Float?,
        axis: HeaderSelection.Axis,
    ): Boolean {
        val sheet = sheetAt(sheetIndex) ?: return false
        val rows = axis == HeaderSelection.Axis.ROWS
        val lineCount = if (rows) sheet.rowCount else sheet.colCount
        val indexes = lines.filter { it in 0 until lineCount }.distinct().sorted()
        if (indexes.isEmpty()) return false
        val default = if (rows) sheet.defaultRowHeightPx else sheet.defaultColWidthPx
        val after = when {
            sizePx == null -> default
            rows -> LineMetrics.editableRowHeightPx(sizePx)
            else -> LineMetrics.editableColumnWidthPx(sizePx)
        }
        val current = if (rows) sheet.rowHeights else sheet.colWidths
        val changes = indexes.mapNotNull { index ->
            val before = current.getOrElse(index) { default }
            if (abs(before - after) < 0.001f) null else LineChange(index, before, after)
        }
        if (changes.isEmpty()) return false
        val sizes = changes.associate { it.index to it.after }
        assign(document.replaceSheet(sheetIndex, sheet.withLineSizes(axis, sizes)))
        val changed = changes.map { it.index }
        val edit = if (rows) {
            WorkbookEdit.SetRowHeights(sheetIndex, changed, if (sizePx == null) null else after)
        } else {
            WorkbookEdit.SetColumnWidths(sheetIndex, changed, if (sizePx == null) null else after)
        }
        journal += edit
        undoStack += AppliedEdit.LineSize(sheetIndex, axis, edit, changes)
        redoStack.clear()
        return true
    }

    /** Applies sizes to one axis of the sheet, ignoring indexes outside the sheet. */
    private fun SheetModel.withLineSizes(axis: HeaderSelection.Axis, sizes: Map<Int, Float>): SheetModel =
        if (axis == HeaderSelection.Axis.ROWS) withRowHeights(sizes) else withColumnWidths(sizes)

    /**
     * Freezes the top [rows] rows and the left [cols] columns of the sheet, replacing any
     * existing freeze; `(0, 0)` removes it. Returns false when the sheet does not exist, the
     * indexes are outside the sheet, or the freeze already is that position - nothing is
     * recorded in the journal then.
     */
    fun applyFreezePanes(sheetIndex: Int, rows: Int, cols: Int): Boolean {
        val sheet = sheetAt(sheetIndex) ?: return false
        if (rows !in 0 until sheet.rowCount || cols !in 0 until sheet.colCount) return false
        val updated = sheet.withFreezePanes(rows, cols)
        if (updated === sheet) return false
        assign(document.replaceSheet(sheetIndex, updated))
        val edit = WorkbookEdit.SetFreezePanes(sheetIndex, rows, cols)
        journal += edit
        undoStack += AppliedEdit.Freeze(sheetIndex, edit, sheet.freezeRows, sheet.freezeCols)
        redoStack.clear()
        return true
    }

    /** Ranges sorted so the journal edits built from them are in ascending coordinate order. */
    private fun sortedRanges(ranges: List<CellRange>): List<CellRange> =
        ranges.sortedWith(
            compareBy<CellRange>({ it.startRow }, { it.startCol }, { it.endRow }, { it.endCol }),
        )

    /** Plans one structural journal command; kept for callers that edit a single thing. */
    fun planStructural(edit: WorkbookEdit): Plan.Structural? = planStructural(listOf(edit))

    /**
     * Plans a list of structural journal commands replayed in order. Returns `null` when the
     * list is empty or any command is not valid against the current document.
     */
    fun planStructural(edits: List<WorkbookEdit>): Plan.Structural? {
        if (edits.isEmpty()) return null
        if (edits.any { !validStructuralEdit(it) }) return null
        return Plan.Structural(edits, journal + edits)
    }

    fun planUndo(): UndoPlan? {
        val entry = undoStack.lastOrNull() ?: return null
        return when (entry) {
            is AppliedEdit.Cell -> UndoPlan.Cell(entry)
            is AppliedEdit.Structural -> UndoPlan.Render(entry, journal.dropLast(entry.edits.size))
            is AppliedEdit.Block -> UndoPlan.Block(entry)
            is AppliedEdit.LineSize -> UndoPlan.LineSize(entry)
            is AppliedEdit.Freeze -> UndoPlan.Freeze(entry)
        }
    }

    fun planRedo(): RedoPlan? {
        val entry = redoStack.lastOrNull() ?: return null
        return when (entry) {
            is AppliedEdit.Cell -> RedoPlan.Cell(entry)
            is AppliedEdit.Structural -> RedoPlan.Render(entry, journal + entry.edits)
            is AppliedEdit.Block -> RedoPlan.Block(entry)
            is AppliedEdit.LineSize -> RedoPlan.LineSize(entry)
            is AppliedEdit.Freeze -> RedoPlan.Freeze(entry)
        }
    }

    fun commitStructural(plan: Plan.Structural, newDocument: XlsDocument) {
        journal += plan.newEdits
        undoStack += AppliedEdit.Structural(plan.newEdits)
        redoStack.clear()
        assign(newDocument)
    }

    fun commitUndoCell(entry: AppliedEdit.Cell): Boolean {
        val sheet = sheetAt(entry.edit.sheetIndex) ?: return false
        assign(
            document.replaceSheet(
                entry.edit.sheetIndex,
                sheet.withCell(entry.edit.row, entry.edit.col, entry.before),
            ),
        )
        journal.removeLast()
        undoStack.removeLast()
        redoStack += entry
        return true
    }

    fun commitRedoCell(entry: AppliedEdit.Cell): Boolean {
        val sheet = sheetAt(entry.edit.sheetIndex) ?: return false
        assign(
            document.replaceSheet(
                entry.edit.sheetIndex,
                sheet.withCell(entry.edit.row, entry.edit.col, entry.after),
            ),
        )
        journal += entry.edit
        undoStack += entry
        redoStack.removeLast()
        return true
    }

    fun commitUndoBlock(entry: AppliedEdit.Block): Boolean {
        val sheet = sheetAt(entry.sheetIndex) ?: return false
        if (journal.size < entry.edits.size) return false
        repeat(entry.edits.size) { journal.removeAt(journal.size - 1) }
        undoStack.removeLast()
        redoStack += entry
        assign(document.replaceSheet(entry.sheetIndex, sheet.withCells(blockChanges(entry, before = true))))
        return true
    }

    fun commitRedoBlock(entry: AppliedEdit.Block): Boolean {
        val sheet = sheetAt(entry.sheetIndex) ?: return false
        journal += entry.edits
        undoStack += entry
        redoStack.removeLast()
        assign(document.replaceSheet(entry.sheetIndex, sheet.withCells(blockChanges(entry, before = false))))
        return true
    }

    /**
     * Undoes one row/column size edit by restoring the [LineChange.before] sizes in the model.
     * The journal command has to be the last journal entry, otherwise the undo is refused without
     * touching anything.
     */
    fun commitUndoLineSize(entry: AppliedEdit.LineSize): Boolean {
        val sheet = sheetAt(entry.sheetIndex) ?: return false
        if (journal.lastOrNull() != entry.edit) return false
        journal.removeLast()
        undoStack.removeLast()
        redoStack += entry
        val before = entry.changes.associate { it.index to it.before }
        assign(document.replaceSheet(entry.sheetIndex, sheet.withLineSizes(entry.axis, before)))
        return true
    }

    /** Redoes one row/column size edit: re-applies the [LineChange.after] sizes and the command. */
    fun commitRedoLineSize(entry: AppliedEdit.LineSize): Boolean {
        val sheet = sheetAt(entry.sheetIndex) ?: return false
        journal += entry.edit
        undoStack += entry
        redoStack.removeLast()
        val after = entry.changes.associate { it.index to it.after }
        assign(document.replaceSheet(entry.sheetIndex, sheet.withLineSizes(entry.axis, after)))
        return true
    }

    /**
     * Undoes one freeze edit by restoring the [AppliedEdit.Freeze.beforeRows] and
     * [AppliedEdit.Freeze.beforeCols] freeze in the model. The journal command has to be the
     * last journal entry, otherwise the undo is refused without touching anything.
     */
    fun commitUndoFreeze(entry: AppliedEdit.Freeze): Boolean {
        val sheet = sheetAt(entry.sheetIndex) ?: return false
        if (journal.lastOrNull() != entry.edit) return false
        journal.removeLast()
        undoStack.removeLast()
        redoStack += entry
        assign(document.replaceSheet(entry.sheetIndex, sheet.withFreezePanes(entry.beforeRows, entry.beforeCols)))
        return true
    }

    /** Redoes one freeze edit: re-applies the [WorkbookEdit.SetFreezePanes] position and the command. */
    fun commitRedoFreeze(entry: AppliedEdit.Freeze): Boolean {
        val sheet = sheetAt(entry.sheetIndex) ?: return false
        journal += entry.edit
        undoStack += entry
        redoStack.removeLast()
        assign(document.replaceSheet(entry.sheetIndex, sheet.withFreezePanes(entry.edit.rows, entry.edit.cols)))
        return true
    }

    fun commitUndoRender(entry: AppliedEdit.Structural, newDocument: XlsDocument) {
        repeat(entry.edits.size) { journal.removeLast() }
        undoStack.removeLast()
        redoStack += entry
        assign(newDocument)
    }

    fun commitRedoRender(entry: AppliedEdit.Structural, newDocument: XlsDocument) {
        journal += entry.edits
        undoStack += entry
        redoStack.removeLast()
        assign(newDocument)
    }

    fun commitSave(savedBytes: ByteArray, savedDocument: XlsDocument? = null) {
        baseline = savedBytes
        if (savedDocument != null) {
            // The saved workbook carries real XF records now, so the pasted styles are gone.
            clearPortableStyles()
            assign(savedDocument)
        }
        baselineDocument = document
        journal.clear()
        undoStack.clear()
        redoStack.clear()
    }

    /** Drops all unsaved changes and returns the document that corresponds to the baseline bytes. */
    fun discardChanges(): XlsDocument {
        clearPortableStyles()
        assign(baselineDocument)
        journal.clear()
        undoStack.clear()
        redoStack.clear()
        return document
    }

    // ------------------------------------------------------------------ helpers

    private fun sheetAt(sheetIndex: Int): SheetModel? =
        document.sheets.firstOrNull { it.index == sheetIndex }

    /**
     * The sheet a paste writes into, extended so the whole block fits (up to the container limit).
     * A block that starts in the empty spare row/column, or one that is simply taller than the
     * area the sheet currently shows, grows the sheet instead of being clipped: typing and pasting
     * are the cheap way to add rows and columns, a structural edit is not.
     */
    private fun grownToFit(
        sheet: SheetModel,
        targets: PasteTargets,
        rowCount: Int,
        colCount: Int,
    ): SheetModel? {
        val rows = targets.rows.take(rowCount).filter { it in 0 until document.maxRows }
        val cols = targets.cols.take(colCount).filter { it in 0 until document.maxCols }
        if (rows.isEmpty() || cols.isEmpty()) return null
        val neededRows = min(rows.max().toLong() + 1, document.maxRows.toLong()).toInt()
        val neededCols = min(cols.max().toLong() + 1, document.maxCols.toLong()).toInt()
        return sheet.extendedTo(neededRows, neededCols, document.maxRows, document.maxCols)
    }

    private fun pastedRange(
        sheet: SheetModel,
        targets: PasteTargets,
        rowCount: Int,
        colCount: Int,
    ): CellRange? {
        val rows = targets.rows.take(rowCount).filter { it in 0 until sheet.rowCount }
        val cols = targets.cols.take(colCount).filter { it in 0 until sheet.colCount }
        if (rows.isEmpty() || cols.isEmpty()) return null
        return CellRange(rows.min(), cols.min(), rows.max(), cols.max())
    }

    /** True when a mapped target lies outside the container limits, so part of the block is dropped. */
    private fun isClipped(targets: PasteTargets, rowCount: Int, colCount: Int): Boolean =
        targets.rows.take(rowCount).any { it !in 0 until document.maxRows } ||
            targets.cols.take(colCount).any { it !in 0 until document.maxCols }

    private fun isMergeCovered(sheet: SheetModel, row: Int, col: Int): Boolean {
        val region = sheet.regionAt(row, col) ?: return false
        return region.startRow != row || region.startCol != col
    }

    private fun commitBlock(
        sheetIndex: Int,
        sheet: SheetModel,
        changes: List<BlockChange>,
        edits: List<WorkbookEdit>,
    ) {
        if (changes.isEmpty()) return
        val updated = sheet.withCells(changes.associate { CellRange.keyOf(it.row, it.col) to it.after })
        assign(document.replaceSheet(sheetIndex, updated))
        journal += edits
        undoStack += AppliedEdit.Block(sheetIndex, edits, changes)
        redoStack.clear()
    }

    private fun blockChanges(entry: AppliedEdit.Block, before: Boolean): Map<Long, CellModel?> =
        entry.cells.associate { CellRange.keyOf(it.row, it.col) to (if (before) it.before else it.after) }

    private fun clipboardValue(cell: ClipboardCell, block: ClipboardBlock): CellValue? {
        return when (cell.kind) {
            CellKind.BLANK -> CellValue.Blank
            CellKind.TEXT -> CellValue.Text(cell.text)
            CellKind.BOOLEAN -> CellValue.BooleanValue(cell.text.equals("TRUE", ignoreCase = true))
            CellKind.ERROR -> runCatching { FormulaError.forString(cell.text) }.getOrNull()
                ?.let { CellValue.ErrorValue(it.code) }
                ?: CellValue.Text(cell.text)

            CellKind.NUMBER -> CellValue.Number(cell.numeric ?: cell.text.toDoubleOrNull() ?: return null)
            CellKind.DATE -> {
                val serial = cell.numeric ?: cell.text.toDoubleOrNull() ?: return null
                val date = runCatching { DateUtil.getLocalDateTime(serial, block.date1904).toLocalDate() }
                    .getOrNull() ?: return CellValue.Number(serial)
                val override = cell.formatOverride
                if (override != null) {
                    // A date typed into a cell without a date format keeps its own format.
                    CellValue.DateValue(date, override)
                } else {
                    // The serial may belong to the other date system; the style pastes the format.
                    CellValue.Number(DateUtil.getExcelDate(date, document.date1904))
                }
            }
        }
    }

    /**
     * Rebuilds a cell after its style was reset to the workbook default. A date cell without a
     * date format becomes a number, exactly like Excel's "Clear Formats".
     */
    private fun clearCellFormat(sheet: SheetModel, row: Int, col: Int, cell: CellModel): CellModel? {
        val value = valueOf(cell)
        val updated = if (value == null) {
            CellModel(row, col, cell.kind, cell.text, 0)
        } else {
            val seed = CellModel(
                row = row,
                col = col,
                kind = cell.kind,
                text = cell.text,
                styleId = 0,
                numericValue = cell.numericValue,
            )
            buildCell(sheet, row, col, seed, value)
        }
        if (updated == null) return null
        val formula = cell.formula ?: return updated
        return CellModel(
            row = updated.row,
            col = updated.col,
            kind = updated.kind,
            text = updated.text,
            styleId = updated.styleId,
            formula = formula,
            formatOverride = updated.formatOverride,
            numericValue = updated.numericValue,
        )
    }

    private fun valueOf(cell: CellModel): CellValue? = when (cell.kind) {
        CellKind.BLANK -> CellValue.Blank
        CellKind.TEXT -> CellValue.Text(cell.text)
        CellKind.BOOLEAN -> CellValue.BooleanValue(cell.text.equals("TRUE", ignoreCase = true))
        CellKind.NUMBER, CellKind.DATE ->
            (cell.numericValue ?: cell.text.toDoubleOrNull())?.let { CellValue.Number(it) }

        CellKind.ERROR -> null
    }

    private fun buildCell(
        sheet: SheetModel,
        row: Int,
        col: Int,
        existing: CellModel?,
        value: CellValue,
    ): CellModel? {
        val styleId = existing?.styleId ?: 0
        val style = sheet.styles[styleId]
        val currentFormat = existing?.formatOverride ?: style.dataFormat
        val currentFormatIndex = if (currentFormat == style.dataFormat) style.dataFormatIndex else 0
        val styleIsDate = CellFormatting.isDateFormat(style.dataFormatIndex, style.dataFormat) ||
            (existing?.formatOverride?.let { CellFormatting.isDateFormat(0, it) } == true)

        return when (value) {
            CellValue.Blank -> if (style.sameAppearance(sheet.styles.default)) {
                null
            } else {
                CellModel(row, col, CellKind.BLANK, "", styleId)
            }

            is CellValue.Text -> CellModel(row, col, CellKind.TEXT, value.value, styleId)

            is CellValue.BooleanValue -> CellModel(
                row,
                col,
                CellKind.BOOLEAN,
                if (value.value) "TRUE" else "FALSE",
                styleId,
            )

            is CellValue.ErrorValue -> CellModel(
                row,
                col,
                CellKind.ERROR,
                runCatching { FormulaError.forInt(value.code).string }.getOrDefault("#ERROR"),
                styleId,
            )

            is CellValue.Number -> {
                val text = CellFormatting.formatNumber(
                    value.value,
                    currentFormatIndex,
                    currentFormat,
                    document.date1904,
                    locale,
                )
                CellModel(
                    row,
                    col,
                    if (styleIsDate) CellKind.DATE else CellKind.NUMBER,
                    text,
                    styleId,
                    formatOverride = existing?.formatOverride,
                    numericValue = value.value,
                )
            }

            is CellValue.DateValue -> {
                val serial = DateUtil.getExcelDate(value.value, document.date1904)
                val text = CellFormatting.formatNumber(serial, 0, value.format, document.date1904, locale)
                CellModel(
                    row,
                    col,
                    CellKind.DATE,
                    text,
                    styleId,
                    formatOverride = value.format,
                    numericValue = serial,
                )
            }
        }
    }

    private fun sameCell(first: CellModel, second: CellModel): Boolean =
        first.kind == second.kind &&
            first.text == second.text &&
            first.formula == second.formula &&
            first.styleId == second.styleId &&
            first.formatOverride == second.formatOverride &&
            first.numericValue == second.numericValue

    private fun validStructuralEdit(edit: WorkbookEdit): Boolean {
        val maxRows = document.maxRows
        val maxCols = document.maxCols
        val sheet = sheetAt(edit.sheetIndex)
        return when (edit) {
            is WorkbookEdit.SetCell -> sheet != null && edit.row in 0..<maxRows && edit.col in 0..<maxCols
            is WorkbookEdit.InsertRows -> sheet != null && edit.count > 0 && edit.row in 0..<maxRows &&
                edit.row.toLong() + edit.count <= maxRows
            is WorkbookEdit.DeleteRows -> sheet != null && edit.count > 0 && edit.row in 0..<maxRows
            is WorkbookEdit.InsertColumns -> sheet != null && edit.count > 0 && edit.col in 0..<maxCols &&
                edit.col.toLong() + edit.count <= maxCols
            is WorkbookEdit.DeleteColumns -> sheet != null && edit.count > 0 && edit.col in 0..<maxCols
            is WorkbookEdit.SetCellFormat, is WorkbookEdit.SetCellStyle,
            is WorkbookEdit.ClearFormat, is WorkbookEdit.ClearValues,
            is WorkbookEdit.SetRowHeights, is WorkbookEdit.SetColumnWidths,
            is WorkbookEdit.SetFreezePanes -> false
            is WorkbookEdit.SetNumber -> false
            is WorkbookEdit.InsertSheet -> edit.sheetIndex in 0..document.sheets.size &&
                SheetNames.problem(edit.name, document.sheets.map { it.name }) == null
            is WorkbookEdit.DeleteSheet -> sheet != null && canDeleteSheet(sheet)
            is WorkbookEdit.RenameSheet -> sheet != null && edit.name != sheet.name &&
                SheetNames.problem(
                    edit.name,
                    document.sheets.filter { it.index != edit.sheetIndex }.map { it.name },
                ) == null
        }
    }

    /** A workbook must keep one sheet, and at least one of them visible for Excel. */
    private fun canDeleteSheet(sheet: SheetModel): Boolean {
        if (document.sheets.size <= 1) return false
        if (sheet.hidden) return true
        return document.sheets.count { !it.hidden } > 1
    }

    /** Result of a paste: the area that was affected and whether the block did not fit. */
    data class PasteResult(
        val range: CellRange,
        val clipped: Boolean,
        val cellsChanged: Int,
    )

    /** One cell replaced by a block edit; [before] and [after] are needed to undo and redo it. */
    data class BlockChange(
        val row: Int,
        val col: Int,
        val before: CellModel?,
        val after: CellModel?,
    )

    /** One row or column resized by an [AppliedEdit.LineSize]: its index and both model sizes. */
    data class LineChange(
        val index: Int,
        val before: Float,
        val after: Float,
    )

    sealed interface AppliedEdit {
        data class Cell(
            val edit: WorkbookEdit.SetCell,
            val before: CellModel?,
            val after: CellModel?,
        ) : AppliedEdit

        /** One undo step for a structural journal command list rendered together. */
        data class Structural(val edits: List<WorkbookEdit>) : AppliedEdit

        data class Block(
            val sheetIndex: Int,
            val edits: List<WorkbookEdit>,
            val cells: List<BlockChange>,
        ) : AppliedEdit

        /**
         * One row/column size edit as a single undo step: [edit] is the journal command that
         * writes the sizes, [changes] the lines that actually changed with their before/after
         * values.
         */
        data class LineSize(
            val sheetIndex: Int,
            val axis: HeaderSelection.Axis,
            val edit: WorkbookEdit,
            val changes: List<LineChange>,
        ) : AppliedEdit

        /** One freeze-pane edit as a single undo step, with the freeze position before it. */
        data class Freeze(
            val sheetIndex: Int,
            val edit: WorkbookEdit.SetFreezePanes,
            val beforeRows: Int,
            val beforeCols: Int,
        ) : AppliedEdit
    }

    sealed interface Plan {
        val edits: List<WorkbookEdit>

        /**
         * A structural change to render: [newEdits] are the commands being added to the journal
         * and [edits] is the whole journal the writer replays on the baseline bytes.
         */
        data class Structural(
            val newEdits: List<WorkbookEdit>,
            override val edits: List<WorkbookEdit>,
        ) : Plan
    }

    sealed interface UndoPlan {
        data class Cell(val entry: AppliedEdit.Cell) : UndoPlan

        data class Render(
            val entry: AppliedEdit.Structural,
            val edits: List<WorkbookEdit>,
        ) : UndoPlan

        data class Block(val entry: AppliedEdit.Block) : UndoPlan

        /** Undoes a row/column size edit in the model; no render is needed. */
        data class LineSize(val entry: AppliedEdit.LineSize) : UndoPlan

        /** Undoes a freeze-pane edit in the model; no render is needed. */
        data class Freeze(val entry: AppliedEdit.Freeze) : UndoPlan
    }

    sealed interface RedoPlan {
        data class Cell(val entry: AppliedEdit.Cell) : RedoPlan

        data class Render(
            val entry: AppliedEdit.Structural,
            val edits: List<WorkbookEdit>,
        ) : RedoPlan

        data class Block(val entry: AppliedEdit.Block) : RedoPlan

        /** Redoes a row/column size edit in the model; no render is needed. */
        data class LineSize(val entry: AppliedEdit.LineSize) : RedoPlan

        /** Redoes a freeze-pane edit in the model; no render is needed. */
        data class Freeze(val entry: AppliedEdit.Freeze) : RedoPlan
    }
}

/** What a paste writes: values and formatting, values only, or formatting only. */
enum class PasteMode { ALL, VALUES_ONLY, FORMAT_ONLY }

/**
 * Destination of a paste on one sheet: [rows] maps every block row to its sheet row and [cols]
 * every block column to its sheet column. An offset with no entry (a block taller or wider than
 * the selection it is pasted onto) is ignored, so a row or column header selection unpacks the
 * packed block back onto the selected rows or columns without touching unselected cells.
 */
data class PasteTargets(val rows: List<Int>, val cols: List<Int>) {
    companion object {
        /** A contiguous destination of the block anchored at [row], [col]. */
        fun at(row: Int, col: Int, rowCount: Int, colCount: Int): PasteTargets = PasteTargets(
            (row until row + rowCount).toList(),
            (col until col + colCount).toList(),
        )
    }
}

/** Where the formatting of one pasted cell comes from. */
private sealed interface PasteStyle {
    /** An XF record of this workbook, reused as is. */
    data class Record(val index: Int) : PasteStyle

    /**
     * Formatting copied from another workbook. [id] is the style id of the session (in the
     * portable range), [model] is the description the writer has to turn into a record.
     */
    data class Portable(val id: Int, val model: CellStyleModel) : PasteStyle
}

/**
 * One cell of a paste: its formatting and the value to write. [value] returns `null` when the
 * cell keeps its current value, which is what "paste formatting only" does for formulas.
 */
private class PasteSource(
    val style: PasteStyle?,
    val value: (CellModel?) -> CellValue?,
)
