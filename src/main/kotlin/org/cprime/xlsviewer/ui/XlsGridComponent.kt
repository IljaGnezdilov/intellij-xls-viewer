package org.cprime.xlsviewer.ui

import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.cprime.xlsviewer.edit.ClipboardBlock
import org.cprime.xlsviewer.edit.ClipboardCell
import org.cprime.xlsviewer.edit.TsvCodec
import org.cprime.xlsviewer.model.BorderKind
import org.cprime.xlsviewer.model.BorderSide
import org.cprime.xlsviewer.model.Borders
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellModel
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.DiffMark
import org.cprime.xlsviewer.model.FontModel
import org.cprime.xlsviewer.model.HAlign
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.model.MergeMark
import org.cprime.xlsviewer.model.SheetDiffMarks
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.VAlign
import org.cprime.xlsviewer.parse.LineMetrics
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.util.Arrays
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.ToolTipManager
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Position of the guide line of an active row/column border drag, in grid coordinates of the
 * corresponding header: the x of a column border for [HeaderSelection.Axis.COLUMNS], the y of a
 * row border for [HeaderSelection.Axis.ROWS].
 */
data class LineResizeGuide(val axis: HeaderSelection.Axis, val position: Int)

/** Thickness of the frozen-pane boundary line in screen pixels at every zoom level. */
internal const val FREEZE_BOUNDARY_WIDTH = 2

/** Thickness of the selection frame band in screen pixels at every zoom level. */
internal const val SELECTION_FRAME_WIDTH = 2

/** How far the selection frame sits outside the selected block, in screen pixels at every zoom level. */
internal const val SELECTION_FRAME_OVERSHOOT = 2

/**
 * Virtualized owner-drawn spreadsheet grid.
 *
 * Painting is intentionally custom instead of JTable based: merged ranges, frozen panes,
 * per-side border styles and Excel-precise row/column geometry do not map onto JTable.
 */
class XlsGridComponent : JComponent(), Scrollable {

    var sheet: SheetModel? = null
        private set

    var zoom: Float = 1f
        private set

    var theme: XlsTheme = XlsTheme.current(false)
        private set

    private var geometryValue: GridGeometry = GridGeometry(SheetModel.empty(), 1f)
    val geometry: GridGeometry get() = geometryValue

    /**
     * Cached mark-area geometry of the shown sheet at the current zoom. Stores mark ordinals
     * (not colours), so a theme change keeps it valid. Rebuilt by [rebuildMarkAreas] whenever the
     * sheet, zoom, sheet dimensions or cell marks change; all fields are empty/null when the
     * sheet carries no cell mark.
     */
    private class MarkAreas(
        val diffAnchors: Set<Long>,              // keys of anchors carrying a diff mark
        val mergeAnchors: Map<Long, MergeMark>,  // keys of anchors -> merge mark
        val diffOutline: MarkAreaOutline?,
        val mergeOutline: MarkAreaOutline?,
    )
    private var markAreas = MarkAreas(emptySet(), emptyMap(), null, null)

    /**
     * Number of mark-area geometry builds that found cell marks: incremented once per
     * [rebuildMarkAreas] run with marks present, so tests can pin that painting never rebuilds
     * the cache.
     */
    internal var markAreaBuildsForTests: Int = 0

    var selection: CellRange = CellRange.single(0, 0)
        private set

    var activeRow: Int = 0
        private set

    var activeCol: Int = 0
        private set

    /**
     * Header selection of whole rows or columns, or `null` when a plain rectangular cell block
     * is selected. While set, [selection] is the bounding rectangle of the selected rows or
     * columns and the cell-level queries follow the header ranges instead.
     */
    var headerSelection: HeaderSelection? = null
        private set

    /**
     * Enables header-click multi-selection in this grid. The merge panel turns it off because
     * its panes resolve per cell and never select whole rows or columns.
     */
    var headerSelectionEnabled: Boolean = true

    private var headerDragAxis: HeaderSelection.Axis? = null
    private var headerAnchor = 0

    private var resizeAxis: HeaderSelection.Axis? = null
    private var resizeIndex = -1
    private var resizeStartCoordinate = 0
    private var resizeLastCoordinate = 0
    private var resizeStartModelSize = 0f
    private var resizeEdgeOrigin = 0
    private var resizeCurrentModelSize = 0f

    /** Guide line of the active header border drag, or `null` when no drag is in progress. */
    internal var resizeGuide: LineResizeGuide? = null
        private set

    /** True while a row or column border drag is armed. */
    val isResizingLine: Boolean get() = resizeAxis != null

    private var anchorRow = 0
    private var anchorCol = 0
    private var dragging = false

    /** Called whenever the selection (cell block or header selection) changes. */
    var onSelectionChanged: ((CellRange) -> Unit)? = null

    /** Context-menu callback for the grid body. */
    var onPopup: ((row: Int, col: Int, event: MouseEvent) -> Unit)? = null

    /** Called on release of a header border drag with the final model px (100% zoom). */
    var onLineResize: ((axis: HeaderSelection.Axis, index: Int, sizePx: Float) -> Unit)? = null

    /** Paste requested by the IDE paste shortcut; the editor panel decides whether the workbook is editable. */
    var onPaste: (() -> Unit)? = null

    /** "Paste values only" and "paste formatting only", same contract as [onPaste]. */
    var onPasteValues: (() -> Unit)? = null
    var onPasteFormat: (() -> Unit)? = null

    /** Called when the selection is larger than the clipboard limit, so read-only grids stay silent. */
    var onClipboardWarning: (() -> Unit)? = null

    /**
     * Sorted [CellRange.keyOf] keys of the search hits on the shown sheet. Empty (the default)
     * means no search is active and the grid paints exactly as before.
     */
    var searchMatches: LongArray = LongArray(0)
        set(value) {
            field = value
            repaint()
        }

    /** Key of the active search hit: a stronger tint plus an outline; `null` when there is none. */
    var currentSearchMatch: Long? = null
        set(value) {
            field = value
            repaint()
        }

    /**
     * Find requested by the IDE find shortcut; the owner shows the search bar. Assigning or
     * clearing the listener (un)binds the stroke: a grid without an owner - the diff and merge
     * grids - keeps its find stroke free instead of swallowing it with an empty action.
     */
    var onFind: (() -> Unit)? = null
        set(value) {
            field = value
            unbindFind()
            if (value != null) {
                findStrokes = XlsKeyBindings.fromPlatform().find
                bindStrokes("xls-find", findStrokes) { if (!isEditing) value.invoke() }
            }
        }

    /** Drops the search marks; their coordinates belong to the previous sheet or model. */
    fun clearSearchMarks() {
        searchMatches = LongArray(0)
        currentSearchMatch = null
    }

    /**
     * Identity of the workbook shown in this grid, supplied by the editor. Copied cells carry it
     * so a paste can reuse the style records only inside the same workbook.
     */
    var workbookId: String? = null

    /** Date system of the displayed workbook, needed when a copied date leaves this workbook. */
    var date1904: Boolean = false

    /** Editing is enabled only for writable workbooks in the normal viewer (not in the diff). */
    var editingEnabled: Boolean = false
        set(value) {
            field = value
            if (!value) {
                cancelEdit()
                cancelLineResize()
            }
            repaint()
        }

    /**
     * True when the sheet is shown by the editor, which keeps one empty spare row and column at
     * the end for typing. Read-only viewers and the diff leave this off and show the exact extent
     * of the file. Only the row/column headers change their appearance because of it.
     */
    var spareTail: Boolean = false
        set(value) {
            field = value
            repaint()
        }

    /**
     * Container limits of the workbook shown in the editor, set from `XlsDocument.maxRows` and
     * `XlsDocument.maxCols`. At the limit the last row/column is real, not a spare one, so the
     * headers show its number/letter instead of the "+" marker.
     */
    var spareTailMaxRows: Int = Int.MAX_VALUE
    var spareTailMaxCols: Int = Int.MAX_VALUE

    /** True when [row] is the empty spare row the editor keeps at the end of the sheet. */
    fun isSpareRow(row: Int): Boolean {
        val sheet = sheet ?: return false
        return spareTail &&
            row == sheet.rowCount - 1 &&
            sheet.rowCount < spareTailMaxRows &&
            sheet.hasTrailingBlankRow
    }

    /** True when [col] is the empty spare column the editor keeps at the end of the sheet. */
    fun isSpareColumn(col: Int): Boolean {
        val sheet = sheet ?: return false
        return spareTail &&
            col == sheet.colCount - 1 &&
            sheet.colCount < spareTailMaxCols &&
            sheet.hasTrailingBlankCol
    }

    /**
     * Label of a row header: "+" for the empty spare row (the one that becomes real when a value
     * is typed into it), the displayed row number otherwise, and `null` for a filler row of the
     * diff.
     */
    fun rowHeaderLabel(row: Int): String? {
        val sheet = sheet ?: return null
        if (isSpareRow(row)) return SPARE_MARKER
        val diff = sheet.diff
        if (diff?.isPlaceholderRow(row) == true) return null
        return (diff?.displayRow(row)?.takeIf { it > 0 } ?: (row + 1)).toString()
    }

    /** Column counterpart of [rowHeaderLabel]: "+" for the empty spare column, the letter otherwise. */
    fun columnHeaderLabel(col: Int): String? {
        val sheet = sheet ?: return null
        if (isSpareColumn(col)) return SPARE_MARKER
        val diff = sheet.diff
        if (diff?.isPlaceholderCol(col) == true) return null
        val sourceCol = diff?.displayCol(col) ?: col
        return if (sourceCol < 0) null else columnName(sourceCol)
    }

    /**
     * Called when the in-place editor is committed. Returning `false` keeps the editor open,
     * which is used for unsupported input such as a formula.
     */
    var onCellEditCommitted: ((row: Int, col: Int, text: String) -> Boolean)? = null

    var onClearSelection: (() -> Unit)? = null
    var onUndo: (() -> Unit)? = null
    var onRedo: (() -> Unit)? = null

    /** When set, overrides the workbook "show gridlines" flag. */
    var gridlinesOverride: Boolean? = null
        set(value) {
            field = value
            repaint()
        }

    fun gridlinesVisible(): Boolean = gridlinesOverride ?: (sheet?.showGridlines ?: true)

    private val fontCache = HashMap<FontKey, Font>()

    private val cellEditor = JTextField()
    private var editRow = -1
    private var editCol = -1
    private var committing = false

    /** Keystrokes currently bound from [XlsKeyBindings], removed when the keymap changes. */
    private val shortcutStrokes = ArrayList<KeyStroke>()

    /** Strokes the find binding currently occupies; empty while no owner listens. */
    private var findStrokes: List<KeyStroke> = emptyList()

    /** Undo strokes of the last [installKeyBindings]; read by [consumeUndoRedoKey]. */
    private var undoStrokes: List<KeyStroke> = emptyList()

    /** Redo strokes of the last [installKeyBindings]; read by [consumeUndoRedoKey]. */
    private var redoStrokes: List<KeyStroke> = emptyList()

    val isEditing: Boolean get() = cellEditor.isVisible

    init {
        isOpaque = true
        isFocusable = true
        ToolTipManager.sharedInstance().registerComponent(this)
        installCellEditor()

        bindKey(KeyEvent.VK_DOWN, 0) { move(1, 0, false) }
        bindKey(KeyEvent.VK_UP, 0) { move(-1, 0, false) }
        bindKey(KeyEvent.VK_LEFT, 0) { move(0, -1, false) }
        bindKey(KeyEvent.VK_RIGHT, 0) { move(0, 1, false) }
        bindKey(KeyEvent.VK_DOWN, KeyEvent.SHIFT_DOWN_MASK) { move(1, 0, true) }
        bindKey(KeyEvent.VK_UP, KeyEvent.SHIFT_DOWN_MASK) { move(-1, 0, true) }
        bindKey(KeyEvent.VK_LEFT, KeyEvent.SHIFT_DOWN_MASK) { move(0, -1, true) }
        bindKey(KeyEvent.VK_RIGHT, KeyEvent.SHIFT_DOWN_MASK) { move(0, 1, true) }
        bindKey(KeyEvent.VK_HOME, KeyEvent.CTRL_DOWN_MASK) { moveTo(0, 0, false) }
        bindKey(KeyEvent.VK_END, KeyEvent.CTRL_DOWN_MASK) { moveToEnd() }
        bindKey(KeyEvent.VK_ENTER, 0) { move(1, 0, false) }
        bindKey(KeyEvent.VK_TAB, 0) { move(0, 1, false) }
        bindKey(KeyEvent.VK_F2, 0) { beginEdit(activeRow, activeCol, selectAll = true) }
        bindKey(KeyEvent.VK_DELETE, 0) { if (!isEditing) onClearSelection?.invoke() }
        bindKey(KeyEvent.VK_BACK_SPACE, 0) { if (!isEditing) onClearSelection?.invoke() }
        installKeyBindings(XlsKeyBindings.fromPlatform())

        // The active keymap can change while the editor is open: re-resolve the editing
        // shortcuts when the grid gets the focus, so a remapped $Undo applies immediately.
        addFocusListener(object : FocusAdapter() {
            override fun focusGained(event: FocusEvent) {
                installKeyBindings(XlsKeyBindings.fromPlatform())
            }
        })

        addKeyListener(object : KeyAdapter() {
            override fun keyTyped(event: KeyEvent) {
                if (!editingEnabled || isEditing) return
                if (event.isControlDown || event.isAltDown || event.isMetaDown) return
                val char = event.keyChar
                if (char.isISOControl()) return
                beginEdit(activeRow, activeCol, initialText = char.toString(), selectAll = false)
            }
        })

        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                if (event.isPopupTrigger) {
                    showPopup(event)
                    return
                }
                if (SwingUtilities.isRightMouseButton(event)) {
                    // Windows reports the popup trigger on release, so a right press must not
                    // collapse the selected block: showPopup keeps it when the click is inside
                    // the selection and only then replaces it.
                    requestFocusInWindow()
                    if (isEditing) commitEdit()
                    return
                }
                if (!SwingUtilities.isLeftMouseButton(event)) return
                requestFocusInWindow()
                if (isEditing && !commitEdit()) return
                val cell = cellAt(event.x, event.y) ?: return
                val region = sheet?.anchorOf(cell.first, cell.second) ?: return
                if (event.isShiftDown) {
                    selectRange(anchorRow, anchorCol, region.startRow, region.startCol, true)
                } else {
                    anchorRow = region.startRow
                    anchorCol = region.startCol
                    selectRange(anchorRow, anchorCol, region.startRow, region.startCol, false)
                }
                dragging = true
            }

            override fun mouseReleased(event: MouseEvent) {
                dragging = false
                if (event.isPopupTrigger) showPopup(event)
            }

            override fun mouseClicked(event: MouseEvent) {
                if (!SwingUtilities.isLeftMouseButton(event) || event.clickCount != 2) return
                if (!editingEnabled || isEditing) return
                val cell = cellAt(event.x, event.y) ?: return
                beginEdit(cell.first, cell.second, selectAll = true)
            }
        })

        addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseDragged(event: MouseEvent) {
                if (!dragging || isEditing) return
                val cell = cellAt(event.x, event.y) ?: return
                val region = sheet?.anchorOf(cell.first, cell.second) ?: return
                selectRange(anchorRow, anchorCol, region.startRow, region.startCol, true)
            }
        })
    }

    private fun showPopup(event: MouseEvent) {
        val cell = cellAt(event.x, event.y) ?: return
        requestFocusInWindow()
        if (isEditing && !commitEdit()) return
        val region = sheet?.anchorOf(cell.first, cell.second) ?: return
        // Right-clicking inside the current selection keeps it: "Clear formatting", "Clear
        // contents" and paste then act on the whole selected block, as in Excel.
        if (!isCellInSelection(cell.first, cell.second)) {
            anchorRow = region.startRow
            anchorCol = region.startCol
            selectRange(anchorRow, anchorCol, region.startRow, region.startCol, false)
        }
        onPopup?.invoke(region.startRow, region.startCol, event)
    }

    private fun installCellEditor() {
        cellEditor.isVisible = false
        cellEditor.focusTraversalKeysEnabled = false
        cellEditor.addActionListener { commitEditAndMove(1, 0) }
        cellEditor.addFocusListener(object : FocusAdapter() {
            override fun focusLost(event: FocusEvent) {
                if (!committing && cellEditor.isVisible) commitEdit()
            }
        })
        cellEditor.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_TAB, 0), "xls-editor-tab")
        cellEditor.actionMap.put("xls-editor-tab", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = commitEditAndMove(0, 1)
        })
        cellEditor.inputMap.put(
            KeyStroke.getKeyStroke(KeyEvent.VK_TAB, KeyEvent.SHIFT_DOWN_MASK),
            "xls-editor-shift-tab",
        )
        cellEditor.actionMap.put("xls-editor-shift-tab", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = commitEditAndMove(0, -1)
        })
        cellEditor.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "xls-editor-cancel")
        cellEditor.actionMap.put("xls-editor-cancel", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = cancelEdit()
        })
        add(cellEditor)
    }

    fun setSheet(sheet: SheetModel, zoom: Float) {
        cancelEdit()
        cancelLineResize()
        clearSearchMarks()
        this.sheet = sheet
        this.zoom = zoom
        fontCache.clear()
        rebuildGeometry()
        clearHeaderSelection()
        anchorRow = 0
        anchorCol = 0
        val region = sheet.regionAt(0, 0)
        selection = region ?: CellRange.single(0, 0)
        activeRow = region?.startRow ?: 0
        activeCol = region?.startCol ?: 0
        revalidate()
        repaint()
    }

    /** Replaces the sheet after an edit while keeping the active cell and scroll position. */
    fun updateSheet(newSheet: SheetModel) {
        cancelEdit()
        cancelLineResize()
        clearSearchMarks()
        clearHeaderSelection()
        this.sheet = newSheet
        fontCache.clear()
        rebuildGeometry()
        val row = activeRow.coerceIn(0, newSheet.rowCount - 1)
        val col = activeCol.coerceIn(0, newSheet.colCount - 1)
        val region = newSheet.regionAt(row, col)
        activeRow = region?.startRow ?: row
        activeCol = region?.startCol ?: col
        anchorRow = activeRow
        anchorCol = activeCol
        selection = region ?: CellRange.single(activeRow, activeCol)
        onSelectionChanged?.invoke(selection)
        revalidate()
        repaint()
    }

    /**
     * Replaces cell contents without rebuilding geometry. Only valid for edits that do not
     * change row/column counts, widths, heights, hidden flags or freeze panes.
     */
    fun updateCellValues(newSheet: SheetModel) {
        clearSearchMarks()
        this.sheet = newSheet
        // A value typed into the spare trailing row/column grows the sheet; rebuilding the
        // geometry here keeps the scroll extent and hit testing correct even if the caller
        // missed the size change.
        if (newSheet.rowCount != geometryValue.rowCount || newSheet.colCount != geometryValue.colCount) {
            clearHeaderSelection()
            fontCache.clear()
            rebuildGeometry()
            revalidate()
            activeRow = activeRow.coerceIn(0, newSheet.rowCount - 1)
            activeCol = activeCol.coerceIn(0, newSheet.colCount - 1)
            anchorRow = anchorRow.coerceIn(0, newSheet.rowCount - 1)
            anchorCol = anchorCol.coerceIn(0, newSheet.colCount - 1)
            selection = selection.normalized().let {
                CellRange(
                    it.startRow.coerceIn(0, newSheet.rowCount - 1),
                    it.startCol.coerceIn(0, newSheet.colCount - 1),
                    it.endRow.coerceIn(0, newSheet.rowCount - 1),
                    it.endCol.coerceIn(0, newSheet.colCount - 1),
                )
            }
        } else {
            // A mark change without a size change never goes through rebuildGeometry(); the
            // size-changed branch above already rebuilds the marks there.
            rebuildMarkAreas()
        }
        repaint()
    }

    /**
     * Replaces the sheet after a view-only edit - a row-height or column-width resize, a
     * freeze-pane change or their undo/redo, all through `XlsEditorPanel.refreshMetricsKeepingView` -
     * while keeping the selection, the header selection, the active cell and the scroll position.
     * Falls back to [updateSheet] when the sheet dimensions changed.
     */
    fun updateSheetMetrics(newSheet: SheetModel) {
        if (newSheet.rowCount != geometryValue.rowCount || newSheet.colCount != geometryValue.colCount) {
            updateSheet(newSheet)
            return
        }
        clearSearchMarks()
        this.sheet = newSheet
        fontCache.clear()
        rebuildGeometry()
        revalidate()
        repaint()
    }

    fun setZoom(zoom: Float) {
        if (this.zoom == zoom) return
        if (isEditing) commitEdit()
        cancelLineResize()
        this.zoom = zoom
        fontCache.clear()
        rebuildGeometry()
        revalidate()
        invalidate()
        repaint()
    }

    fun setTheme(theme: XlsTheme) {
        this.theme = theme
        fontCache.clear()
        repaint()
    }

    fun selectCell(row: Int, col: Int) {
        val sheet = sheet ?: return
        clearHeaderSelection()
        val region = sheet.anchorOf(
            row.coerceIn(0, sheet.rowCount - 1),
            col.coerceIn(0, sheet.colCount - 1),
        )
        anchorRow = region.startRow
        anchorCol = region.startCol
        activeRow = region.startRow
        activeCol = region.startCol
        selection = region
        notifySelection(true)
        scrollToActive()
    }

    /** Selects the whole row [row]. Leaves the header selection unset while [headerSelectionEnabled] is false. */
    fun selectRow(row: Int) {
        if (isEditing && !commitEdit()) return
        val sheet = sheet ?: return
        val index = row.coerceIn(0, sheet.rowCount - 1)
        anchorRow = index
        anchorCol = 0
        activeRow = index
        activeCol = 0
        headerSelection = if (headerSelectionEnabled) HeaderSelection.single(HeaderSelection.Axis.ROWS, index) else null
        headerAnchor = index
        headerDragAxis = null
        selection = CellRange(index, 0, index, sheet.colCount - 1)
        notifySelection(true)
        requestFocusInWindow()
    }

    /** Selects the whole column [col]. Leaves the header selection unset while [headerSelectionEnabled] is false. */
    fun selectColumn(col: Int) {
        if (isEditing && !commitEdit()) return
        val sheet = sheet ?: return
        val index = col.coerceIn(0, sheet.colCount - 1)
        activeCol = index
        activeRow = activeRow.coerceIn(0, sheet.rowCount - 1)
        anchorRow = activeRow
        anchorCol = index
        headerSelection = if (headerSelectionEnabled) HeaderSelection.single(HeaderSelection.Axis.COLUMNS, index) else null
        headerAnchor = index
        headerDragAxis = null
        selection = CellRange(0, index, sheet.rowCount - 1, index)
        notifySelection(true)
        requestFocusInWindow()
    }

    /**
     * Copies the selection state of [other] into this grid: the cell selection, the header
     * selection, the active cell and the selection anchors. Drag state is dropped and the
     * viewport is not scrolled; [onSelectionChanged] and [repaint] run as for a local change.
     * Used by the diff to mirror one pane's selection in the other while it holds its own guard.
     */
    fun copySelectionFrom(other: XlsGridComponent) {
        headerSelection = other.headerSelection
        selection = other.selection
        activeRow = other.activeRow
        activeCol = other.activeCol
        anchorRow = other.anchorRow
        anchorCol = other.anchorCol
        headerAnchor = other.headerAnchor
        headerDragAxis = null
        onSelectionChanged?.invoke(selection)
        repaint()
    }

    // ------------------------------------------------------------------ header selection

    /**
     * Handles a press on a row or column header of [axis] at [index].
     *
     * A plain press starts a single-index selection and arms dragging. With [shift] the range
     * grows from the current anchor while [headerSelection] stays on [axis]; a selection of the
     * other axis or no selection starts a new single selection instead. With [toggle] the index
     * is toggled in the current selection and dragging stays off. A header operation on the
     * other axis replaces the previous axis selection. Does nothing while
     * [headerSelectionEnabled] is false.
     */
    fun headerPressed(axis: HeaderSelection.Axis, index: Int, shift: Boolean, toggle: Boolean) {
        if (!headerSelectionEnabled) return
        if (isEditing && !commitEdit()) return
        val sheet = sheet ?: return
        val target = when (axis) {
            HeaderSelection.Axis.ROWS -> index.coerceIn(0, sheet.rowCount - 1)
            HeaderSelection.Axis.COLUMNS -> index.coerceIn(0, sheet.colCount - 1)
        }
        val current = headerSelection
        if (toggle) {
            headerSelection = HeaderSelection.toggle(current, axis, target)
            headerAnchor = target
            headerDragAxis = null
        } else if (shift && current != null && current.axis == axis) {
            headerSelection = HeaderSelection.span(axis, headerAnchor, target)
            headerDragAxis = axis
        } else {
            headerAnchor = target
            headerDragAxis = axis
            headerSelection = HeaderSelection.single(axis, target)
        }
        syncSelectionFromHeader(target)
    }

    /**
     * Extends an armed header drag of [axis] to [index]. Ignored while no drag is active or the
     * drag belongs to the other axis; toggling a header does not arm a drag.
     */
    fun headerDragged(axis: HeaderSelection.Axis, index: Int) {
        if (headerDragAxis != axis) return
        val sheet = sheet ?: return
        val target = when (axis) {
            HeaderSelection.Axis.ROWS -> index.coerceIn(0, sheet.rowCount - 1)
            HeaderSelection.Axis.COLUMNS -> index.coerceIn(0, sheet.colCount - 1)
        }
        headerSelection = HeaderSelection.span(axis, headerAnchor, target)
        syncSelectionFromHeader(target)
    }

    /** Ends the active header drag; a following [headerDragged] is ignored until the next press. */
    fun headerReleased() {
        headerDragAxis = null
    }

    /** Selects every cell of the sheet. Does nothing while [headerSelectionEnabled] is false. */
    fun selectAllCells() {
        if (!headerSelectionEnabled) return
        if (isEditing && !commitEdit()) return
        val sheet = sheet ?: return
        clearHeaderSelection()
        selection = CellRange(0, 0, sheet.rowCount - 1, sheet.colCount - 1)
        anchorRow = 0
        anchorCol = 0
        activeRow = 0
        activeCol = 0
        notifySelection(false)
        requestFocusInWindow()
    }

    /**
     * Called before a context menu opens on the row header at [row]: keeps the current row
     * header selection when [row] is already part of it, otherwise collapses to that single row.
     */
    fun selectRowForMenu(row: Int) {
        val sheet = sheet ?: return
        val index = row.coerceIn(0, sheet.rowCount - 1)
        val current = headerSelection
        if (current != null && current.axis == HeaderSelection.Axis.ROWS && current.contains(index)) {
            requestFocusInWindow()
            return
        }
        headerPressed(HeaderSelection.Axis.ROWS, index, shift = false, toggle = false)
        headerReleased()
        requestFocusInWindow()
    }

    /**
     * Called before a context menu opens on the column header at [col]: keeps the current column
     * header selection when [col] is already part of it, otherwise collapses to that single column.
     */
    fun selectColumnForMenu(col: Int) {
        val sheet = sheet ?: return
        val index = col.coerceIn(0, sheet.colCount - 1)
        val current = headerSelection
        if (current != null && current.axis == HeaderSelection.Axis.COLUMNS && current.contains(index)) {
            requestFocusInWindow()
            return
        }
        headerPressed(HeaderSelection.Axis.COLUMNS, index, shift = false, toggle = false)
        headerReleased()
        requestFocusInWindow()
    }

    private fun clearHeaderSelection() {
        headerSelection = null
        headerDragAxis = null
        headerAnchor = 0
    }

    private fun syncSelectionFromHeader(activeIndex: Int) {
        val sheet = sheet ?: return
        val header = headerSelection ?: return
        selection = when (header.axis) {
            HeaderSelection.Axis.ROWS -> CellRange(header.start, 0, header.end, sheet.colCount - 1)
            HeaderSelection.Axis.COLUMNS -> CellRange(0, header.start, sheet.rowCount - 1, header.end)
        }
        when (header.axis) {
            HeaderSelection.Axis.ROWS -> {
                val row = activeIndex.coerceIn(0, sheet.rowCount - 1)
                activeRow = row
                activeCol = 0
                anchorRow = row
                anchorCol = 0
            }
            HeaderSelection.Axis.COLUMNS -> {
                val col = activeIndex.coerceIn(0, sheet.colCount - 1)
                activeCol = col
                activeRow = activeRow.coerceIn(0, sheet.rowCount - 1)
                anchorRow = activeRow
                anchorCol = col
            }
        }
        notifySelection(true)
    }

    // ------------------------------------------------------------------ in-place editing

    fun beginEdit(row: Int, col: Int, initialText: String? = null, selectAll: Boolean = true) {
        if (!editingEnabled) return
        if (isEditing && !commitEdit()) return
        val sheet = sheet ?: return
        val region = sheet.anchorOf(
            row.coerceIn(0, sheet.rowCount - 1),
            col.coerceIn(0, sheet.colCount - 1),
        )
        val rect = geometry.rectOf(region.startRow, region.startCol, region.endRow, region.endCol)
        if (rect.width <= 0 || rect.height <= 0) return
        val cell = sheet.cell(region.startRow, region.startCol)
        val style = sheet.styles[cell?.styleId ?: 0]
        editRow = region.startRow
        editCol = region.startCol
        cellEditor.font = fontFor(style.font)
        cellEditor.horizontalAlignment = when (effectiveAlign(style, cell?.kind ?: CellKind.TEXT)) {
            HAlign.RIGHT -> SwingConstants.RIGHT
            HAlign.CENTER, HAlign.CENTER_ACROSS -> SwingConstants.CENTER
            else -> SwingConstants.LEFT
        }
        cellEditor.background = theme.sheetBackground
        cellEditor.foreground = theme.textColor(style)
        cellEditor.caretColor = theme.textColor(style)
        cellEditor.border = BorderFactory.createLineBorder(theme.activeCellOutline, 1)
        cellEditor.text = initialText ?: cell?.text ?: ""
        cellEditor.setBounds(rect.x, rect.y, max(rect.width, 1), max(rect.height, 1))
        scrollRectToVisible(Rectangle(rect.x, rect.y, max(rect.width, 1), max(rect.height, 1)))
        cellEditor.isVisible = true
        if (selectAll) cellEditor.selectAll() else cellEditor.caretPosition = cellEditor.text.length
        cellEditor.requestFocusInWindow()
        revalidate()
        repaint()
    }

    /** Commits the editor. Returns false when the owner rejected the input and the editor stays open. */
    fun commitEdit(): Boolean {
        if (!isEditing) return true
        committing = true
        val row = editRow
        val col = editCol
        val text = cellEditor.text
        val accepted = onCellEditCommitted?.invoke(row, col, text) ?: true
        if (!accepted) {
            committing = false
            cellEditor.requestFocusInWindow()
            return false
        }
        hideEditor()
        committing = false
        return true
    }

    fun commitEditAndMove(deltaRow: Int, deltaCol: Int) {
        if (!commitEdit()) return
        move(deltaRow, deltaCol, false)
        requestFocusInWindow()
    }

    fun cancelEdit() {
        if (!isEditing) return
        committing = true
        hideEditor()
        committing = false
        requestFocusInWindow()
    }

    private fun hideEditor() {
        cellEditor.isVisible = false
        editRow = -1
        editCol = -1
        revalidate()
        repaint()
    }

    private fun rebuildGeometry() {
        geometryValue = GridGeometry(sheet ?: SheetModel.empty(), zoom)
        rebuildMarkAreas()
    }

    /**
     * Rebuilds the cached mark-area outlines ([markAreas]) from the current sheet and geometry.
     * Called from [rebuildGeometry] (sheet, zoom, size and metrics changes) and from
     * [updateCellValues] when the size did not change, where the marks can change without a
     * geometry change - the size-changed path already rebuilds through [rebuildGeometry] - so
     * every setSheet/updateSheet/updateCellValues/updateSheetMetrics/setZoom builds the cache
     * exactly once. A sheet without cell marks resets the cache to empty without incrementing
     * [markAreaBuildsForTests]; a theme change needs no rebuild because the cache stores mark
     * ordinals, not colours.
     */
    private fun rebuildMarkAreas() {
        val sheet = sheet
        val diff = sheet?.diff
        if (sheet == null || diff == null || !diff.hasAnyCellMark) {
            markAreas = MarkAreas(emptySet(), emptyMap(), null, null)
            return
        }
        markAreaBuildsForTests++

        val diffAnchors = HashSet<Long>()
        val diffRects = ArrayList<MarkedRect>()
        for ((key, mark) in diff.changedCells) {
            val row = (key ushr 32).toInt()
            val col = (key and 0xFFFF_FFFFL).toInt()
            val range = markableRange(sheet, diff, row, col) ?: continue
            diffAnchors.add(CellRange.keyOf(row, col))
            diffRects.add(
                MarkedRect(
                    range.startRow, range.startCol, range.endRow, range.endCol,
                    group = 0, token = mark.ordinal, thin = false,
                )
            )
        }

        val mergeAnchors = HashMap<Long, MergeMark>()
        val mergeRects = ArrayList<MarkedRect>()
        for ((key, unresolved) in diff.mergeConflicts) {
            val row = (key ushr 32).toInt()
            val col = (key and 0xFFFF_FFFFL).toInt()
            val range = markableRange(sheet, diff, row, col) ?: continue
            val mark = if (unresolved) MergeMark.CONFLICT else MergeMark.RESOLVED
            mergeAnchors[CellRange.keyOf(row, col)] = mark
            mergeRects.add(
                MarkedRect(
                    range.startRow, range.startCol, range.endRow, range.endCol,
                    group = mark.ordinal, token = mark.ordinal, thin = mark == MergeMark.RESOLVED,
                )
            )
        }

        // Diff and merge use separate builds with their own membership check: diff marks share
        // one group (0), which would collide with MergeMark.CONFLICT (ordinal 0) in one outline.
        // All merge marks share one outline - the run token and the thin flag keep CONFLICT and
        // RESOLVED apart, with CONFLICT painted over RESOLVED at equal coordinates.
        val geo = geometryValue
        val diffOutline = if (diffRects.isEmpty()) null else MarkAreaOutline.build(
            geo.colX, geo.rowY, diffRects
        ) { row, col, _ -> diffAnchors.contains(markAnchorKey(row, col)) }
        val mergeOutline = if (mergeRects.isEmpty()) null else MarkAreaOutline.build(
            geo.colX, geo.rowY, mergeRects
        ) { row, col, group -> mergeAnchors[markAnchorKey(row, col)]?.ordinal == group }

        markAreas = MarkAreas(diffAnchors, mergeAnchors, diffOutline, mergeOutline)
    }

    /**
     * Cell range a mark key at ([row], [col]) covers, or `null` when the key contributes no
     * area: outside the sheet, not the anchor of its merged region, or its anchor cell is hidden
     * or a placeholder - the cells [paintCell] draws no mark for. A merged region is clamped to
     * the sheet extent (the same clamp [paintCell] applies), so a region reaching past the last
     * row/column cannot index the geometry arrays out of bounds.
     */
    private fun markableRange(sheet: SheetModel, diff: SheetDiffMarks, row: Int, col: Int): CellRange? {
        if (row < 0 || col < 0 || row >= sheet.rowCount || col >= sheet.colCount) return null
        if (sheet.isHidden(row) || sheet.isHiddenColumn(col)) return null
        if (diff.isPlaceholderRow(row) || diff.isPlaceholderCol(col)) return null
        val region = sheet.regionAt(row, col)
        if (region != null) {
            if (region.startRow != row || region.startCol != col) return null
            return CellRange(
                region.startRow,
                region.startCol,
                min(region.endRow, sheet.rowCount - 1),
                min(region.endCol, sheet.colCount - 1),
            )
        }
        return CellRange.single(row, col)
    }

    /** Key of the merged-region anchor holding cell ([row], [col]); `-1` outside the sheet. */
    private fun markAnchorKey(row: Int, col: Int): Long {
        val sheet = sheet ?: return -1L
        if (row < 0 || col < 0 || row >= sheet.rowCount || col >= sheet.colCount) return -1L
        val region = sheet.regionAt(row, col)
        return if (region != null) region.anchorKey() else CellRange.keyOf(row, col)
    }

    // ------------------------------------------------------------------ line resizing

    /**
     * Line whose trailing edge (right edge of a column / bottom edge of a row) is within the hot
     * zone of [coordinate] (component coordinates of the corresponding header). Returns `null`
     * when [editingEnabled] is false or [onLineResize] is null, the line is spare/hidden or out
     * of range. The last frozen line is an explicit candidate: in a scrolled viewport the frozen
     * boundary coordinate lies past the frozen width, so `toAbsoluteX`/`toAbsoluteY` map it into
     * arbitrary scrolling content and `current - 1..current` alone would miss the edge.
     */
    fun lineResizeEdgeAt(axis: HeaderSelection.Axis, coordinate: Int): Int? {
        val sheet = sheet ?: return null
        if (!editingEnabled || onLineResize == null) return null
        val current = when (axis) {
            HeaderSelection.Axis.COLUMNS -> colAtViewportX(coordinate)
            HeaderSelection.Axis.ROWS -> rowAtViewportY(coordinate)
        }
        val frozen = when (axis) {
            HeaderSelection.Axis.COLUMNS -> min(sheet.freezeCols, geometry.colCount)
            HeaderSelection.Axis.ROWS -> min(sheet.freezeRows, geometry.rowCount)
        }
        val candidates = if (frozen > 0) {
            listOf(frozen - 1, current - 1, current)
        } else {
            listOf(current - 1, current)
        }
        for (candidate in candidates) {
            if (!isResizableLine(sheet, axis, candidate)) continue
            val edge = when (axis) {
                HeaderSelection.Axis.COLUMNS -> columnRightEdge(candidate)
                HeaderSelection.Axis.ROWS -> rowBottomEdge(candidate)
            }
            if (abs(coordinate - edge) <= RESIZE_HOT_PX) return candidate
        }
        return null
    }

    /** Commits a pending cell edit and arms a drag; false when the edit could not be committed. */
    fun beginLineResize(axis: HeaderSelection.Axis, index: Int, coordinate: Int): Boolean {
        if (isEditing && !commitEdit()) return false
        val sheet = sheet ?: return false
        if (!isResizableLine(sheet, axis, index)) return false
        if (resizeAxis != null || resizeGuide != null) {
            clearLineResizeState()
            repaint()
        }
        resizeAxis = axis
        resizeIndex = index
        resizeStartCoordinate = coordinate
        resizeLastCoordinate = coordinate
        resizeStartModelSize = when (axis) {
            HeaderSelection.Axis.ROWS -> sheet.rowHeights[index]
            HeaderSelection.Axis.COLUMNS -> sheet.colWidths[index]
        }
        resizeCurrentModelSize = resizeStartModelSize
        resizeEdgeOrigin = when (axis) {
            HeaderSelection.Axis.ROWS -> rowBottomEdge(index)
            HeaderSelection.Axis.COLUMNS -> columnRightEdge(index)
        }
        return true
    }

    fun dragLineResize(coordinate: Int) {
        val axis = resizeAxis ?: return
        resizeLastCoordinate = coordinate
        val raw = resizeStartModelSize + (coordinate - resizeStartCoordinate) / zoom
        val clamped = when (axis) {
            HeaderSelection.Axis.ROWS -> raw.coerceIn(LineMetrics.MIN_ROW_HEIGHT_PX, LineMetrics.MAX_ROW_HEIGHT_PX)
            HeaderSelection.Axis.COLUMNS -> raw.coerceIn(LineMetrics.MIN_COL_WIDTH_PX, LineMetrics.MAX_COL_WIDTH_PX)
        }
        val screenDelta = ((clamped - resizeStartModelSize) * zoom).roundToInt()
        resizeGuide = LineResizeGuide(axis, resizeEdgeOrigin + screenDelta)
        resizeCurrentModelSize = clamped
        repaint()
    }

    /** Ends the drag; invokes [onLineResize] when the pointer moved at least 2 px or the size changed. */
    fun finishLineResize() {
        val axis = resizeAxis ?: return
        val index = resizeIndex
        val size = resizeCurrentModelSize
        val changed = abs(resizeLastCoordinate - resizeStartCoordinate) >= RESIZE_MIN_DRAG_PX ||
            abs(size - resizeStartModelSize) >= 0.01f
        clearLineResizeState()
        repaint()
        if (changed) onLineResize?.invoke(axis, index, size)
    }

    /** Drops the drag state and guide without invoking [onLineResize]. */
    fun cancelLineResize() {
        if (resizeAxis == null && resizeGuide == null) return
        val hadGuide = resizeGuide != null
        clearLineResizeState()
        if (hadGuide) repaint()
    }

    private fun clearLineResizeState() {
        resizeAxis = null
        resizeIndex = -1
        resizeStartCoordinate = 0
        resizeLastCoordinate = 0
        resizeStartModelSize = 0f
        resizeEdgeOrigin = 0
        resizeCurrentModelSize = 0f
        resizeGuide = null
    }

    private fun isResizableLine(sheet: SheetModel, axis: HeaderSelection.Axis, index: Int): Boolean = when (axis) {
        HeaderSelection.Axis.ROWS -> index in 0 until sheet.rowCount && !sheet.isHidden(index) && !isSpareRow(index)
        HeaderSelection.Axis.COLUMNS ->
            index in 0 until sheet.colCount && !sheet.isHiddenColumn(index) && !isSpareColumn(index)
    }

    private fun rowBottomEdge(row: Int): Int {
        val geo = geometry
        val frozenRows = min(sheet?.freezeRows ?: 0, geo.rowCount)
        val y = geo.rowY[row + 1]
        return if (row < frozenRows) visibleRect.y + y else y
    }

    private fun columnRightEdge(col: Int): Int {
        val geo = geometry
        val frozenCols = min(sheet?.freezeCols ?: 0, geo.colCount)
        val x = geo.colX[col + 1]
        return if (col < frozenCols) visibleRect.x + x else x
    }

    fun rowHeaderWidth(): Int {
        val metrics = getFontMetrics(headerFont())
        val digits = max(2, (sheet?.rowCount ?: 1).toString().length)
        val marker = if (hasDiffMarkers()) markerDiameter(metrics) + 6 else 0
        return metrics.charWidth('0') * digits + 18 + marker
    }

    fun hasDiffMarkers(): Boolean = sheet?.diff != null

    fun markerDiameter(metrics: FontMetrics): Int = max(3, metrics.ascent / 2)

    /**
     * Font of the row and column headers: the platform label font (the one the IDE L&F uses
     * for header captions in platform tables). Synthetic bold is deliberately not requested:
     * the JBR Inter family has no Bold face, so `deriveFont(Font.BOLD)` only thickens the
     * strokes artificially. The metrics (`height`/`ascent`/`descent`/`charWidth`) are
     * unchanged by the style, so the geometry helpers below stay as they are.
     */
    fun headerFont(): Font = UIUtil.getLabelFont()

    fun headerHeight(): Int = getFontMetrics(headerFont()).height + 8

    fun activeCellModel(): CellModel? {
        val sheet = sheet ?: return null
        return sheet.cell(activeRow, activeCol)
    }

    /** Row under the given y coordinate of the row header (already in grid coordinates). */
    fun rowAtViewportY(y: Int): Int {
        val sheet = sheet ?: return 0
        return geometry.rowAt(toAbsoluteY(y)).coerceIn(0, sheet.rowCount - 1)
    }

    /** Column under the given x coordinate of the column header (already in grid coordinates). */
    fun colAtViewportX(x: Int): Int {
        val sheet = sheet ?: return 0
        return geometry.colAt(toAbsoluteX(x)).coerceIn(0, sheet.colCount - 1)
    }

    /**
     * Selected areas as cell rectangles: the single normalized cell block when no header
     * selection is active, or one full-width row band (full-height column band) per selected
     * range of a header selection.
     */
    fun selectionRanges(): List<CellRange> {
        val header = headerSelection
        if (header == null) return listOf(selection.normalized())
        val sheet = sheet ?: return emptyList()
        return when (header.axis) {
            HeaderSelection.Axis.ROWS -> header.ranges.map { CellRange(it.first, 0, it.last, sheet.colCount - 1) }
            HeaderSelection.Axis.COLUMNS -> header.ranges.map { CellRange(0, it.first, sheet.rowCount - 1, it.last) }
        }
    }

    /**
     * Ranges of selected rows: the ranges of a row header selection, the row span of a plain
     * cell block, or no rows when columns are selected.
     */
    fun selectedRowRanges(): List<IntRange> {
        val header = headerSelection
        if (header != null) {
            return if (header.axis == HeaderSelection.Axis.ROWS) header.ranges else emptyList()
        }
        val range = selection.normalized()
        return listOf(range.startRow..range.endRow)
    }

    /**
     * Ranges of selected columns: the ranges of a column header selection, the column span of a
     * plain cell block, or no columns when rows are selected.
     */
    fun selectedColumnRanges(): List<IntRange> {
        val header = headerSelection
        if (header != null) {
            return if (header.axis == HeaderSelection.Axis.COLUMNS) header.ranges else emptyList()
        }
        val range = selection.normalized()
        return listOf(range.startCol..range.endCol)
    }

    /** True when the cell at [row], [col] belongs to the current selection, header selections included. */
    fun isCellInSelection(row: Int, col: Int): Boolean {
        val header = headerSelection
        if (header == null) return selection.contains(row, col)
        return when (header.axis) {
            HeaderSelection.Axis.ROWS -> header.contains(row)
            HeaderSelection.Axis.COLUMNS -> header.contains(col)
        }
    }

    /** True when [row] belongs to the current row header selection. */
    fun isHeaderRowSelected(row: Int): Boolean = rowHeaderRange(row) != null

    /** True when [col] belongs to the current column header selection. */
    fun isHeaderColumnSelected(col: Int): Boolean = columnHeaderRange(col) != null

    /** The selected row range containing [row], or `null` when [row] is not selected through row headers. */
    fun rowHeaderRange(row: Int): IntRange? {
        val header = headerSelection ?: return null
        if (header.axis != HeaderSelection.Axis.ROWS) return null
        return header.ranges.firstOrNull { row in it }
    }

    /** The selected column range containing [col], or `null` when [col] is not selected through column headers. */
    fun columnHeaderRange(col: Int): IntRange? {
        val header = headerSelection ?: return null
        if (header.axis != HeaderSelection.Axis.COLUMNS) return null
        return header.ranges.firstOrNull { col in it }
    }

    /** True when a header selection spans more than one row or column. */
    val hasMultiHeaderSelection: Boolean
        get() = headerSelection.let { it != null && !it.isSingle }

    fun copySelection() {
        val block = selectionBlock() ?: return
        val text = TsvCodec.encode(block.rows.map { row -> row.map { it.text } })
        XlsClipboard.copy(block, text)
    }

    /**
     * The copied area. A selection made by clicking a row or column header covers the whole
     * sheet dimension, so it is trimmed to the used range; otherwise an `.xlsx` column would
     * copy more than a million cells. A multi-range header selection reports its first range;
     * [selectionBlock] builds the whole block.
     */
    internal fun copyRange(): CellRange? {
        val sheet = sheet ?: return null
        val header = headerSelection
        if (header != null) return firstHeaderCopyRange(sheet, header)
        var range = selection.normalized()
        val fullRows = range.startRow == 0 && range.endRow >= sheet.rowCount - 1
        val fullCols = range.startCol == 0 && range.endCol >= sheet.colCount - 1
        if (fullRows || fullCols) {
            if (sheet.usedRows <= 0 || sheet.usedCols <= 0) {
                return CellRange.single(range.startRow, range.startCol)
            }
            range = CellRange(
                range.startRow,
                range.startCol,
                min(range.endRow, sheet.usedRows - 1),
                min(range.endCol, sheet.usedCols - 1),
            )
        }
        if (range.endRow < range.startRow || range.endCol < range.startCol) {
            return CellRange.single(range.startRow, range.startCol)
        }
        return range
    }

    private fun firstHeaderCopyRange(sheet: SheetModel, header: HeaderSelection): CellRange {
        val first = header.ranges.first()
        return when (header.axis) {
            HeaderSelection.Axis.ROWS -> {
                if (sheet.usedRows <= 0 || sheet.usedCols <= 0) return CellRange.single(first.first, 0)
                val endRow = min(first.last, sheet.usedRows - 1)
                val endCol = min(sheet.colCount - 1, sheet.usedCols - 1)
                if (endRow < first.first || endCol < 0) CellRange.single(first.first, 0)
                else CellRange(first.first, 0, endRow, endCol)
            }
            HeaderSelection.Axis.COLUMNS -> {
                if (sheet.usedRows <= 0 || sheet.usedCols <= 0) return CellRange.single(0, first.first)
                val endRow = min(sheet.rowCount - 1, sheet.usedRows - 1)
                val endCol = min(first.last, sheet.usedCols - 1)
                if (endCol < first.first || endRow < 0) CellRange.single(0, first.first)
                else CellRange(0, first.first, endRow, endCol)
            }
        }
    }

    internal fun selectionBlock(): ClipboardBlock? {
        val sheet = sheet ?: return null
        val header = headerSelection
        val rowRanges: List<IntRange>
        val colRanges: List<IntRange>
        if (header == null) {
            val range = copyRange() ?: return null
            rowRanges = listOf(range.startRow..range.endRow)
            colRanges = listOf(range.startCol..range.endCol)
        } else {
            when (header.axis) {
                HeaderSelection.Axis.ROWS -> {
                    val cols = if (sheet.usedCols <= 0) 1 else min(sheet.usedCols, sheet.colCount)
                    rowRanges = header.ranges
                    colRanges = listOf(0 until cols)
                }
                HeaderSelection.Axis.COLUMNS -> {
                    val rows = if (sheet.usedRows <= 0) 1 else min(sheet.usedRows, sheet.rowCount)
                    rowRanges = listOf(0 until rows)
                    colRanges = header.ranges
                }
            }
        }
        val rowCount = rowRanges.sumOf { it.last - it.first + 1 }
        val colCount = colRanges.sumOf { it.last - it.first + 1 }
        if (rowCount.toLong() * colCount > ClipboardBlock.MAX_CELLS) {
            onClipboardWarning?.invoke()
            return null
        }
        val styles = ArrayList<CellStyleModel>()
        val styleIndexes = HashMap<CellStyleModel, Int>()
        val indexesByStyleId = HashMap<Int, Int>()
        fun register(styleId: Int): Int {
            val style = sheet.styles[styleId].copy(index = 0)
            styleIndexes[style]?.let { return it }
            if (styles.size >= ClipboardBlock.MAX_STYLES) return -1
            styles += style
            val index = styles.size - 1
            styleIndexes[style] = index
            return index
        }
        fun styleIndexOf(styleId: Int): Int =
            indexesByStyleId.getOrPut(styleId) { register(styleId) }
        val rows = ArrayList<List<ClipboardCell>>(rowCount)
        for (rowRange in rowRanges) {
            for (row in rowRange) {
                val cells = ArrayList<ClipboardCell>(colCount)
                for (colRange in colRanges) {
                    for (col in colRange) {
                        val cell = sheet.cell(row, col)
                        cells += ClipboardCell(
                            text = cell?.text ?: "",
                            kind = cell?.kind ?: CellKind.BLANK,
                            numeric = cell?.numericValue,
                            styleId = cell?.styleId ?: 0,
                            formatOverride = cell?.formatOverride,
                            styleIndex = styleIndexOf(cell?.styleId ?: 0),
                        )
                    }
                }
                rows += cells
            }
        }
        return ClipboardBlock(workbookId, rows, date1904, styles)
    }

    /** Selects a whole area, used after a paste to show what was written. */
    fun selectArea(range: CellRange) {
        val sheet = sheet ?: return
        clearHeaderSelection()
        val r0 = range.startRow.coerceIn(0, sheet.rowCount - 1)
        val c0 = range.startCol.coerceIn(0, sheet.colCount - 1)
        val r1 = range.endRow.coerceIn(r0, sheet.rowCount - 1)
        val c1 = range.endCol.coerceIn(c0, sheet.colCount - 1)
        anchorRow = r0
        anchorCol = c0
        activeRow = r0
        activeCol = c0
        selection = CellRange(r0, c0, r1, c1)
        notifySelection(true)
        requestFocusInWindow()
    }

    fun scrollToActive() {
        val sheet = sheet ?: return
        if (activeRow < 0 || activeCol < 0) return
        val rect = geometry.rectOf(activeRow, activeCol)
        scrollRectToVisible(Rectangle(rect.x, rect.y, max(rect.width, 1), max(rect.height, 1)))
    }

    // ------------------------------------------------------------------ selection

    private fun selectRange(anchorR: Int, anchorC: Int, row: Int, col: Int, extend: Boolean) {
        val sheet = sheet ?: return
        clearHeaderSelection()
        anchorRow = anchorR.coerceIn(0, sheet.rowCount - 1)
        anchorCol = anchorC.coerceIn(0, sheet.colCount - 1)
        activeRow = row.coerceIn(0, sheet.rowCount - 1)
        activeCol = col.coerceIn(0, sheet.colCount - 1)
        val region = sheet.regionAt(activeRow, activeCol)
        selection = if (extend) {
            CellRange.between(anchorRow, anchorCol, activeRow, activeCol).let { range ->
                if (region != null) CellRange.between(
                    min(range.startRow, region.startRow),
                    min(range.startCol, region.startCol),
                    max(range.endRow, region.endRow),
                    max(range.endCol, region.endCol),
                ) else range
            }
        } else {
            region ?: CellRange.single(activeRow, activeCol)
        }
        notifySelection(true)
        scrollToActive()
    }

    private fun move(deltaRow: Int, deltaCol: Int, extend: Boolean) {
        val sheet = sheet ?: return
        val hadHeaderSelection = headerSelection != null
        clearHeaderSelection()
        val region = sheet.regionAt(activeRow, activeCol)
        val startRow = region?.startRow ?: activeRow
        val endRow = region?.endRow ?: activeRow
        val startCol = region?.startCol ?: activeCol
        val endCol = region?.endCol ?: activeCol
        val targetRow = when {
            deltaRow > 0 -> endRow + deltaRow
            deltaRow < 0 -> startRow + deltaRow
            else -> activeRow
        }.coerceIn(0, sheet.rowCount - 1)
        val targetCol = when {
            deltaCol > 0 -> endCol + deltaCol
            deltaCol < 0 -> startCol + deltaCol
            else -> activeCol
        }.coerceIn(0, sheet.colCount - 1)
        if (targetRow == activeRow && targetCol == activeCol) {
            if (hadHeaderSelection) {
                selection = sheet.regionAt(activeRow, activeCol) ?: CellRange.single(activeRow, activeCol)
                notifySelection(false)
            }
            return
        }
        val targetRegion = sheet.regionAt(targetRow, targetCol)
        val newRow = targetRegion?.startRow ?: targetRow
        val newCol = targetRegion?.startCol ?: targetCol
        val anchorR = if (extend) anchorRow else newRow
        val anchorC = if (extend) anchorCol else newCol
        selectRange(anchorR, anchorC, newRow, newCol, extend)
    }

    private fun moveTo(row: Int, col: Int, extend: Boolean) {
        val sheet = sheet ?: return
        clearHeaderSelection()
        val anchorR = if (extend) anchorRow else row
        val anchorC = if (extend) anchorCol else col
        selectRange(anchorR, anchorC, row.coerceIn(0, sheet.rowCount - 1), col.coerceIn(0, sheet.colCount - 1), extend)
    }

    private fun moveToEnd() {
        val sheet = sheet ?: return
        val row = (sheet.usedRows - 1).coerceAtLeast(0)
        val col = (sheet.usedCols - 1).coerceAtLeast(0)
        moveTo(row, col, false)
    }

    private fun notifySelection(scroll: Boolean) {
        if (scroll) scrollToActive()
        onSelectionChanged?.invoke(selection)
        repaint()
    }

    /**
     * (Re)binds undo, redo, copy, paste, the two paste variants and find from the IDE keymap.
     * Called on construction and on focus, because the active keymap can be changed while the
     * editor is open.
     */
    internal fun installKeyBindings(bindings: XlsKeyBindings) {
        val inputMap = getInputMap(WHEN_FOCUSED)
        for (stroke in shortcutStrokes) inputMap.remove(stroke)
        shortcutStrokes.clear()

        undoStrokes = bindings.undo
        redoStrokes = bindings.redo
        bindStrokes("xls-undo", bindings.undo) { if (!isEditing) onUndo?.invoke() }
        bindStrokes("xls-redo", bindings.redo) { if (!isEditing) onRedo?.invoke() }
        bindStrokes("xls-copy", bindings.copy) { copySelection() }
        bindStrokes("xls-paste", bindings.paste) {
            if (editingEnabled && !isEditing) onPaste?.invoke()
        }
        bindStrokes("xls-paste-values", bindings.pasteValues) {
            if (editingEnabled && !isEditing) onPasteValues?.invoke()
        }
        bindStrokes("xls-paste-format", bindings.pasteFormat) {
            if (editingEnabled && !isEditing) onPasteFormat?.invoke()
        }
        // Find is bound only while an owner listens: the diff and merge grids have no search,
        // and an unbound stroke is not swallowed there. The onFind setter rebinds on change.
        if (onFind != null) {
            findStrokes = bindings.find
            bindStrokes("xls-find", bindings.find) { if (!isEditing) onFind?.invoke() }
        }
    }

    /**
     * Consumes the grid's undo/redo keystrokes before the IDE keymap dispatcher sees them.
     *
     * The IDE keymap dispatcher runs `$Undo`/`$Redo` before the key reaches the input map of
     * this grid whenever `UndoManager` holds any global undo group - for example `FileUndoProvider`
     * records a deleted file as a `GlobalUndoableAction` in the project's global stack, and
     * `isUndoAvailable(FileEditor)` for our document-less `XlsFileEditor` then falls back onto
     * the global stack and shows a confirmation dialog instead of undoing the workbook edit.
     *
     * Called by the application-level `XlsUndoKeyDispatcher` (registered through
     * `com.intellij.ideEventQueueDispatcher`) on the EDT, ahead of the keymap dispatcher; a
     * `true` result consumes the event. An undo (redo) stroke calls [onUndo] ([onRedo]) and is
     * consumed even when the callback is null - a diff or merge grid without the callback and a
     * read-only / non-undoable session must not hand the key to the platform's `$Undo` with its
     * dialog either. A non-matching event, a non-key-pressed event and an open in-place cell
     * editor (which undoes its own typing) return `false`.
     */
    internal fun consumeUndoRedoKey(e: KeyEvent): Boolean {
        if (e.id != KeyEvent.KEY_PRESSED || isEditing) return false
        val stroke = KeyStroke.getKeyStrokeForEvent(e) ?: return false
        return when {
            stroke in undoStrokes -> {
                onUndo?.invoke()
                true
            }
            stroke in redoStrokes -> {
                onRedo?.invoke()
                true
            }
            else -> false
        }
    }

    /** Binds every stroke of one command; the action key stays stable across reinstalls. */
    private fun bindStrokes(name: String, strokes: List<KeyStroke>, action: () -> Unit) {
        val inputMap = getInputMap(WHEN_FOCUSED)
        for ((index, stroke) in strokes.withIndex()) {
            val key = "$name-$index"
            inputMap.put(stroke, key)
            actionMap.put(key, object : AbstractAction() {
                override fun actionPerformed(event: ActionEvent) = action()
            })
            shortcutStrokes += stroke
        }
    }

    /**
     * Removes the find strokes from every place [bindStrokes] touched - the input and action
     * maps and [shortcutStrokes] - so repeated (un)bind cycles leave no dead strokes behind.
     */
    private fun unbindFind() {
        val inputMap = getInputMap(WHEN_FOCUSED)
        for ((index, stroke) in findStrokes.withIndex()) {
            inputMap.remove(stroke)
            actionMap.remove("xls-find-$index")
        }
        shortcutStrokes.removeAll(findStrokes)
        findStrokes = emptyList()
    }

    private fun bindKey(keyCode: Int, modifiers: Int, action: () -> Unit) {
        val key = "xls-${keyCode}-${modifiers}-${action.hashCode()}"
        getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(keyCode, modifiers), key)
        actionMap.put(key, object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = action()
        })
    }

    // ------------------------------------------------------------------ geometry helpers

    private fun cellAt(x: Int, y: Int): Pair<Int, Int>? {
        val sheet = sheet ?: return null
        val geo = geometry
        val absoluteX = toAbsoluteX(x)
        val absoluteY = toAbsoluteY(y)
        val row = geo.rowAt(absoluteY).coerceIn(0, sheet.rowCount - 1)
        val col = geo.colAt(absoluteX).coerceIn(0, sheet.colCount - 1)
        return row to col
    }

    private fun toAbsoluteY(y: Int): Int {
        val sheet = sheet ?: return y
        val geo = geometry
        val frozenRows = min(sheet.freezeRows, geo.rowCount)
        val frozenHeight = geo.rowY[frozenRows]
        if (frozenHeight <= 0) return y
        val visible = visibleRect
        return if (y < visible.y + frozenHeight) (y - visible.y).coerceIn(0, max(geo.totalHeight - 1, 0)) else y
    }

    private fun toAbsoluteX(x: Int): Int {
        val sheet = sheet ?: return x
        val geo = geometry
        val frozenCols = min(sheet.freezeCols, geo.colCount)
        val frozenWidth = geo.colX[frozenCols]
        if (frozenWidth <= 0) return x
        val visible = visibleRect
        return if (x < visible.x + frozenWidth) (x - visible.x).coerceIn(0, max(geo.totalWidth - 1, 0)) else x
    }

    // ------------------------------------------------------------------ painting

    override fun getPreferredSize(): Dimension {
        val geo = geometry
        return Dimension(max(geo.totalWidth, 1), max(geo.totalHeight, 1))
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = theme.sheetBackground
            val visible = visibleRect
            if (visible.isEmpty) return
            g2.fillRect(visible.x, visible.y, visible.width, visible.height)
            paintPasses(g2, visible)
            paintFreezeBoundary(g2, visible)
            paintResizeGuide(g2, visible)
        } finally {
            g2.dispose()
        }
    }

    private fun paintPasses(g2: Graphics2D, visible: Rectangle) {
        val sheet = sheet ?: return
        val geo = geometry
        val frozenRows = min(sheet.freezeRows, geo.rowCount)
        val frozenCols = min(sheet.freezeCols, geo.colCount)
        val frozenHeight = geo.rowY[frozenRows]
        val frozenWidth = geo.colX[frozenCols]
        val bodyLeft = visible.x + frozenWidth
        val bodyTop = visible.y + frozenHeight
        val firstCol = geo.colAt(bodyLeft)
        val lastCol = geo.colAt(visible.x + visible.width)
        val firstRow = geo.rowAt(bodyTop)
        val lastRow = geo.rowAt(visible.y + visible.height)

        if (frozenHeight > 0 && frozenWidth > 0) {
            paintPass(g2, Rectangle(visible.x, visible.y, frozenWidth, frozenHeight), visible.x, visible.y, 0, frozenRows - 1, 0, frozenCols - 1)
        }
        if (frozenHeight > 0) {
            paintPass(g2, Rectangle(bodyLeft, visible.y, visible.width - frozenWidth, frozenHeight), 0, visible.y, 0, frozenRows - 1, firstCol, lastCol)
        }
        if (frozenWidth > 0) {
            paintPass(g2, Rectangle(visible.x, bodyTop, frozenWidth, visible.height - frozenHeight), visible.x, 0, firstRow, lastRow, 0, frozenCols - 1)
        }
        paintPass(g2, Rectangle(bodyLeft, bodyTop, visible.width - frozenWidth, visible.height - frozenHeight), 0, 0, firstRow, lastRow, firstCol, lastCol)
    }

    /**
     * Frozen-pane boundary: a 2px line on the trailing edge of the last frozen column and row at
     * `[boundary-1, boundary]`, painted above the cell contents and the selection frame (which
     * runs along the outside of a selected block) but below the transient resize guide; nothing
     * is drawn when the axis has no frozen lines.
     */
    private fun paintFreezeBoundary(g2: Graphics2D, visible: Rectangle) {
        val sheet = sheet ?: return
        val geo = geometry
        val frozenHeight = geo.rowY[min(sheet.freezeRows, geo.rowCount)]
        val frozenWidth = geo.colX[min(sheet.freezeCols, geo.colCount)]
        if (frozenHeight <= 0 && frozenWidth <= 0) return
        val oldClip = g2.clip
        g2.clipRect(visible.x, visible.y, visible.width, visible.height)
        g2.color = theme.freezeBoundary
        if (frozenWidth > 0) g2.fillRect(visible.x + frozenWidth - 1, visible.y, FREEZE_BOUNDARY_WIDTH, visible.height)
        if (frozenHeight > 0) g2.fillRect(visible.x, visible.y + frozenHeight - 1, visible.width, FREEZE_BOUNDARY_WIDTH)
        g2.clip = oldClip
    }

    private fun paintResizeGuide(g2: Graphics2D, visible: Rectangle) {
        val guide = resizeGuide ?: return
        g2.color = theme.accent
        when (guide.axis) {
            HeaderSelection.Axis.COLUMNS -> g2.fillRect(guide.position, visible.y, 1, visible.height)
            HeaderSelection.Axis.ROWS -> g2.fillRect(visible.x, guide.position, visible.width, 1)
        }
    }

    private fun paintPass(
        g2: Graphics2D,
        clip: Rectangle,
        dx: Int,
        dy: Int,
        firstRow: Int,
        lastRow: Int,
        firstCol: Int,
        lastCol: Int,
    ) {
        if (clip.width <= 0 || clip.height <= 0) return
        val oldClip = g2.clip
        g2.clipRect(clip.x, clip.y, clip.width, clip.height)
        g2.translate(dx, dy)
        val passGeometryClip = Rectangle(clip.x - dx, clip.y - dy, clip.width, clip.height)
        paintCells(g2, firstRow, lastRow, firstCol, lastCol)
        paintMarkContours(g2, passGeometryClip)
        paintSelectionFrames(
            g2,
            passGeometryClip,
            firstRow,
            lastRow,
            firstCol,
            lastCol,
        )
        g2.translate(-dx, -dy)
        g2.clip = oldClip
    }

    /**
     * Perimeter contours of the cached mark areas for one pass, in geometry coordinates.
     * Painted after [paintCells] (so a contour lies over the cell text and the gap lines) and
     * before [paintSelectionFrames]: the selection frame, the freeze boundary and the resize
     * guide stay on top. Diff contour first, then the merge contour; a null outline is a no-op.
     */
    private fun paintMarkContours(g2: Graphics2D, passGeometryClip: Rectangle) {
        val areas = markAreas
        val diffOutline = areas.diffOutline
        if (diffOutline != null) {
            paintContour(g2, diffOutline, passGeometryClip) { token -> theme.markColor(DiffMark.entries[token]) }
        }
        val mergeOutline = areas.mergeOutline
        if (mergeOutline != null) {
            paintContour(g2, mergeOutline, passGeometryClip) { token -> theme.mergeColor(MergeMark.entries[token]) }
        }
    }

    /**
     * Draws the runs and corners of [outline] that intersect [clip] (the pass clip in geometry
     * coordinates; the pass's Graphics2D clip already limits the pixels to the pass).
     *
     * Order: within `horizontal` and within `vertical` all thin runs come first, then all thick
     * ones, then `corners`. A thin run is recognised by its thickness (`height` for horizontal,
     * `width` for vertical); the separate thin->thick passes guarantee a thick `CONFLICT` band
     * stays on top of a thin `RESOLVED` one regardless of the array order - even if the
     * token-descending order placed the thin run after the thick one on a shared line, the thin
     * pass still paints first. Inside one thickness the array order stands (smaller token last,
     * on top). Runs are located by a binary search on the primary coordinate (first run whose
     * band reaches into the clip) - no per-paint allocations, cost O(log N + visible runs).
     */
    private fun paintContour(
        g2: Graphics2D,
        outline: MarkAreaOutline,
        clip: Rectangle,
        colorOf: (Int) -> Color,
    ) {
        paintContourRuns(g2, outline.horizontal, clip, horizontal = true, thin = true, colorOf = colorOf)
        paintContourRuns(g2, outline.horizontal, clip, horizontal = true, thin = false, colorOf = colorOf)
        paintContourRuns(g2, outline.vertical, clip, horizontal = false, thin = true, colorOf = colorOf)
        paintContourRuns(g2, outline.vertical, clip, horizontal = false, thin = false, colorOf = colorOf)
        paintContourCorners(g2, outline.corners, clip, colorOf)
    }

    private fun paintContourRuns(
        g2: Graphics2D,
        runs: Array<MarkContourRun>,
        clip: Rectangle,
        horizontal: Boolean,
        thin: Boolean,
        colorOf: (Int) -> Color,
    ) {
        if (runs.isEmpty()) return
        val lineStart = if (horizontal) clip.y else clip.x
        val lineEnd = lineStart + (if (horizontal) clip.height else clip.width)
        val crossStart = if (horizontal) clip.x else clip.y
        val crossEnd = crossStart + (if (horizontal) clip.width else clip.height)
        var low = 0
        var high = runs.size - 1
        var start = runs.size
        while (low <= high) {
            val mid = (low + high) ushr 1
            val line = if (horizontal) runs[mid].y else runs[mid].x
            if (line + MARK_CONTOUR_WIDTH > lineStart) {
                start = mid
                high = mid - 1
            } else {
                low = mid + 1
            }
        }
        for (index in start until runs.size) {
            val run = runs[index]
            val line = if (horizontal) run.y else run.x
            if (line >= lineEnd) break
            val thickness = if (horizontal) run.height else run.width
            if ((thickness == MARK_CONTOUR_THIN_WIDTH) != thin) continue
            val cross = if (horizontal) run.x else run.y
            val crossLength = if (horizontal) run.width else run.height
            if (cross + crossLength <= crossStart || cross >= crossEnd) continue
            g2.color = colorOf(run.token)
            g2.fillRect(run.x, run.y, run.width, run.height)
        }
    }

    private fun paintContourCorners(
        g2: Graphics2D,
        corners: Array<MarkContourCorner>,
        clip: Rectangle,
        colorOf: (Int) -> Color,
    ) {
        if (corners.isEmpty()) return
        val clipRight = clip.x + clip.width
        val clipBottom = clip.y + clip.height
        var low = 0
        var high = corners.size - 1
        var start = corners.size
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (corners[mid].y >= clip.y) {
                start = mid
                high = mid - 1
            } else {
                low = mid + 1
            }
        }
        for (index in start until corners.size) {
            val corner = corners[index]
            if (corner.y >= clipBottom) break
            if (corner.x < clip.x || corner.x >= clipRight) continue
            g2.color = colorOf(corner.token)
            g2.fillRect(corner.x, corner.y, 1, 1)
        }
    }

    /**
     * Selection frame of every selected range and of the active cell: a [SELECTION_FRAME_WIDTH]
     * band entirely outside the block, [SELECTION_FRAME_OVERSHOOT] screen pixels beyond its edge,
     * drawn after the cells of the pass so neighbouring cells cannot cover it. Each range of a
     * header selection gets its own frame (no bounding box); a single cell gets the outer frame
     * too, and the active cell gets the same outer frame around its cell (or merged region), with
     * no inner outline. At the top/left and bottom/right edges of the component the band moves
     * inside the block so A1 and a whole-sheet selection stay closed - closure is decided by
     * geometry, so hidden rows or columns on an edge count as that edge too. Only ranges
     * intersecting the pass's row/column range are drawn, so a body block is left out of the
     * frozen passes and vice versa; the overshoot band is trimmed to the pass quadrant clip
     * exactly at the freeze line - the frozen quadrants clip the frame at the freeze line, so a
     * frame ending on the last frozen row/column breaks there, which is intentional.
     */
    private fun paintSelectionFrames(
        g2: Graphics2D,
        passGeometryClip: Rectangle,
        firstRow: Int,
        lastRow: Int,
        firstCol: Int,
        lastCol: Int,
    ) {
        val geo = geometry
        for (range in selectionRanges()) {
            val norm = range.normalized()
            val startRow = norm.startRow.coerceIn(0, geo.rowCount - 1)
            val endRow = norm.endRow.coerceIn(startRow, geo.rowCount - 1)
            val startCol = norm.startCol.coerceIn(0, geo.colCount - 1)
            val endCol = norm.endCol.coerceIn(startCol, geo.colCount - 1)
            paintRangeFrame(g2, startRow, endRow, startCol, endCol, passGeometryClip, firstRow, lastRow, firstCol, lastCol)
        }
        val sheet = sheet ?: return
        val activeRow = activeRow.coerceIn(0, geo.rowCount - 1)
        val activeCol = activeCol.coerceIn(0, geo.colCount - 1)
        val activeRegion = sheet.regionAt(activeRow, activeCol)
        val startRow = (activeRegion?.startRow ?: activeRow).coerceIn(0, geo.rowCount - 1)
        val endRow = (activeRegion?.endRow ?: activeRow).coerceIn(startRow, geo.rowCount - 1)
        val startCol = (activeRegion?.startCol ?: activeCol).coerceIn(0, geo.colCount - 1)
        val endCol = (activeRegion?.endCol ?: activeCol).coerceIn(startCol, geo.colCount - 1)
        paintRangeFrame(g2, startRow, endRow, startCol, endCol, passGeometryClip, firstRow, lastRow, firstCol, lastCol)
    }

    /**
     * Outer frame of one cell range: [SELECTION_FRAME_WIDTH] screen pixel bands
     * [SELECTION_FRAME_OVERSHOOT] pixels outside the range, closed inside the component by
     * geometry. Skipped when the range lies outside this pass's row/column range or its bands
     * do not meet [passGeometryClip].
     */
    private fun paintRangeFrame(
        g2: Graphics2D,
        startRow: Int,
        endRow: Int,
        startCol: Int,
        endCol: Int,
        passGeometryClip: Rectangle,
        firstRow: Int,
        lastRow: Int,
        firstCol: Int,
        lastCol: Int,
    ) {
        if (endRow < firstRow || startRow > lastRow || endCol < firstCol || startCol > lastCol) return
        val geo = geometry
        val band = SELECTION_FRAME_WIDTH
        val overshoot = SELECTION_FRAME_OVERSHOOT
        val x1 = geo.colX[startCol]
        val y1 = geo.rowY[startRow]
        val x2 = geo.colX[endCol + 1]
        val y2 = geo.rowY[endRow + 1]
        if (x2 <= x1 || y2 <= y1) return
        val left = if (x1 - overshoot < 0) 0 else x1 - overshoot
        val top = if (y1 - overshoot < 0) 0 else y1 - overshoot
        val right = if (x2 + overshoot > geo.totalWidth) x2 else x2 + overshoot
        val bottom = if (y2 + overshoot > geo.totalHeight) y2 else y2 + overshoot
        if (right <= passGeometryClip.x || left >= passGeometryClip.x + passGeometryClip.width ||
            bottom <= passGeometryClip.y || top >= passGeometryClip.y + passGeometryClip.height
        ) {
            return
        }
        g2.color = theme.activeCellOutline
        val frameWidth = right - left
        val frameHeight = bottom - top
        g2.fillRect(left, top, band, frameHeight)
        g2.fillRect(right - band, top, band, frameHeight)
        g2.fillRect(left, top, frameWidth, band)
        g2.fillRect(left, bottom - band, frameWidth, band)
    }

    private fun paintCells(g2: Graphics2D, firstRow: Int, lastRow: Int, firstCol: Int, lastCol: Int) {
        val sheet = sheet ?: return
        val painted = HashSet<Long>(64)
        if (sheet.merged.isNotEmpty() && sheet.merged.size <= MAX_PREPAINTED_REGIONS) {
            for (region in sheet.merged) {
                if (region.endRow < firstRow || region.startRow > lastRow) continue
                if (region.endCol < firstCol || region.startCol > lastCol) continue
                val insidePass = region.startRow in firstRow..lastRow && region.startCol in firstCol..lastCol
                if (insidePass) continue
                paintCell(g2, region.startRow, region.startCol, region)
                painted.add(region.anchorKey())
            }
        }
        for (row in firstRow..lastRow) {
            if (sheet.isHidden(row)) continue
            for (col in firstCol..lastCol) {
                if (sheet.isHiddenColumn(col)) continue
                val region = sheet.regionAt(row, col)
                if (region != null) {
                    if (region.startRow != row || region.startCol != col) continue
                    if (!painted.add(region.anchorKey())) continue
                    paintCell(g2, row, col, region)
                } else {
                    paintCell(g2, row, col, null)
                }
            }
        }
    }

    private fun paintCell(g2: Graphics2D, row: Int, col: Int, region: CellRange?) {
        val sheet = sheet ?: return
        val geo = geometry
        val endRow = (region?.endRow ?: row).coerceAtMost(geo.rowCount - 1)
        val endCol = (region?.endCol ?: col).coerceAtMost(geo.colCount - 1)
        val rect = geo.rectOf(row, col, endRow, endCol)
        if (rect.width <= 0 || rect.height <= 0) return

        val diff = sheet.diff
        if (diff != null && (diff.isPlaceholderRow(row) || diff.isPlaceholderCol(col))) {
            paintPlaceholder(g2, rect)
            return
        }

        val cell = sheet.cell(row, col)
        val style = sheet.styles[cell?.styleId ?: 0]

        val fill = style.fillColor
        if (fill != null) {
            g2.color = Color(fill, true)
            g2.fillRect(rect.x, rect.y, rect.width, rect.height)
        }

        val bandMark = strongestMark(diff?.rowMark(row), diff?.colMark(col))
        if (bandMark != null) {
            g2.color = theme.markTint(bandMark)
            g2.fillRect(rect.x, rect.y, rect.width, rect.height)
        }

        // Merge view: an unresolved conflict gets a stronger tint than a diff mark; a resolved
        // one stays tint-free (its contour is painted by the pass) so handled spots do not shout.
        val mergeMark = diff?.mergeCellMark(row, col)
        if (mergeMark == MergeMark.CONFLICT) {
            g2.color = theme.mergeTint(mergeMark)
            g2.fillRect(rect.x, rect.y, rect.width, rect.height)
        }

        // Search hits get a light tint under the selection; the active hit a stronger one and an
        // outline below. The key is computed only while a search is active, so the plain render
        // path pays nothing for it.
        val hasSearch = searchMatches.isNotEmpty()
        val searchKey = if (hasSearch) CellRange.keyOf(row, col) else 0L
        if (hasSearch && Arrays.binarySearch(searchMatches, searchKey) >= 0) {
            g2.color = theme.searchTint(searchKey == currentSearchMatch)
            g2.fillRect(rect.x, rect.y, rect.width, rect.height)
        }

        val selectedBlock = selectionBlockFor(row, col, region)
        if (selectedBlock != null) {
            g2.color = theme.selectionFill
            g2.fillRect(rect.x, rect.y, rect.width, rect.height)
        }

        if (gridlinesVisible()) {
            g2.color = theme.gridLine
            val right = rect.x + rect.width - 1
            val bottom = rect.y + rect.height - 1
            if (!sameRegion(row, col, row, endCol + 1)) g2.drawLine(right, rect.y, right, bottom)
            if (!sameRegion(row, col, endRow + 1, col)) g2.drawLine(rect.x, bottom, right, bottom)
        }

        if (style.borders.visible) paintBorders(g2, rect, style.borders)

        val diffMark = diff?.cellMark(row, col)
        paintInternalMarkEdges(g2, rect, row, col, endRow, endCol, diffMark, mergeMark)

        if (cell != null && cell.text.isNotEmpty() &&
            !(isEditing && row == editRow && col == editCol)
        ) {
            paintText(g2, cell, style, rect)
        }

        if (diff != null) {
            if (diff.startsRowRange(row)) {
                g2.color = theme.gapLine
                g2.stroke = MARK_DASH_STROKE
                g2.drawLine(rect.x, rect.y, rect.x + rect.width - 1, rect.y)
                g2.stroke = BasicStroke(1f)
            }
            if (diff.startsColRange(col)) {
                g2.color = theme.gapLine
                g2.stroke = MARK_DASH_STROKE
                g2.drawLine(rect.x, rect.y, rect.x, rect.y + rect.height - 1)
                g2.stroke = BasicStroke(1f)
            }
        }

        // The outline of the current search hit is one of the marks painted with the cell:
        // the selection frames of the pass, the active cell frame included, are painted after
        // the cells and cover it only where the frame band closes inside the block at a sheet
        // edge - an accepted compromise, the frame then wins the sides it covers.
        if (hasSearch && searchKey == currentSearchMatch) {
            g2.color = theme.searchCurrent
            g2.stroke = BasicStroke(MARK_OUTLINE_WIDTH)
            g2.drawRect(rect.x + 1, rect.y + 1, max(rect.width - 3, 0), max(rect.height - 3, 0))
            g2.stroke = BasicStroke(1f)
        }
    }

    /**
     * Dashed internal border between two cells of one mark area. The right edge is dashed along
     * every contiguous run of rows `row..endRow` whose neighbour at `endCol + 1` belongs to the
     * same group; the bottom edge along every contiguous run of columns `col..endCol` whose
     * neighbour at `endRow + 1` does. A single cell therefore checks its one neighbour per edge
     * as before, while a merged region with a partially marked side gets the dash exactly on the
     * span its contour leaves open (the contour builder tests the neighbour row by row and column
     * by column too). The stroke is 1px, dashed 2/2, in the colour of the current (left/top)
     * cell's mark; membership resolves each neighbour through [markAnchorKey] against the cached
     * [markAreas] (diff: anchor set; merge: same mark ordinal = same group), so a neighbour
     * outside the sheet or in another group draws nothing. Layer: on top of the fill, gridlines
     * and cell borders, below the text and below the selection frame. Diff edge first, merge edge
     * second. Reads the cache without rebuilding; a no-op when the cell carries no mark or the
     * cache is empty.
     */
    private fun paintInternalMarkEdges(
        g2: Graphics2D,
        rect: Rectangle,
        row: Int,
        col: Int,
        endRow: Int,
        endCol: Int,
        diffMark: DiffMark?,
        mergeMark: MergeMark?,
    ) {
        if (diffMark == null && mergeMark == null) return
        val right = rect.x + rect.width - 1
        val bottom = rect.y + rect.height - 1
        val areas = markAreas
        if (diffMark != null && areas.diffAnchors.isNotEmpty()) {
            val anchors = areas.diffAnchors
            g2.color = theme.markColor(diffMark)
            g2.stroke = MARK_DASH_STROKE
            paintInternalRightEdge(g2, right, row, endRow, endCol) { r, c -> anchors.contains(markAnchorKey(r, c)) }
            paintInternalBottomEdge(g2, bottom, endRow, col, endCol) { r, c -> anchors.contains(markAnchorKey(r, c)) }
            g2.stroke = BasicStroke(1f)
        }
        if (mergeMark != null && areas.mergeAnchors.isNotEmpty()) {
            val anchors = areas.mergeAnchors
            val mark = mergeMark
            g2.color = theme.mergeColor(mergeMark)
            g2.stroke = MARK_DASH_STROKE
            paintInternalRightEdge(g2, right, row, endRow, endCol) { r, c ->
                anchors[markAnchorKey(r, c)]?.ordinal == mark.ordinal
            }
            paintInternalBottomEdge(g2, bottom, endRow, col, endCol) { r, c ->
                anchors[markAnchorKey(r, c)]?.ordinal == mark.ordinal
            }
            g2.stroke = BasicStroke(1f)
        }
    }

    /**
     * Vertical dashed run along the right edge [x] of a region: one continuous segment per run of
     * consecutive rows in `row..endRow` whose neighbour at `endCol + 1` satisfies [member]. A run
     * of rows with zero height (hidden rows) draws nothing.
     */
    private inline fun paintInternalRightEdge(
        g2: Graphics2D,
        x: Int,
        row: Int,
        endRow: Int,
        endCol: Int,
        member: (row: Int, col: Int) -> Boolean,
    ) {
        var r = row
        while (r <= endRow) {
            if (!member(r, endCol + 1)) {
                r++
                continue
            }
            val start = r
            while (r < endRow && member(r + 1, endCol + 1)) r++
            val top = geometry.rowY[start]
            val bottom = geometry.rowY[r + 1] - 1
            if (bottom >= top) g2.drawLine(x, top, x, bottom)
            r++
        }
    }

    /**
     * Horizontal dashed run along the bottom edge [y] of a region: one continuous segment per run
     * of consecutive columns in `col..endCol` whose neighbour at `endRow + 1` satisfies [member].
     * A run of columns with zero width (hidden columns) draws nothing.
     */
    private inline fun paintInternalBottomEdge(
        g2: Graphics2D,
        y: Int,
        endRow: Int,
        col: Int,
        endCol: Int,
        member: (row: Int, col: Int) -> Boolean,
    ) {
        val below = endRow + 1
        var c = col
        while (c <= endCol) {
            if (!member(below, c)) {
                c++
                continue
            }
            val start = c
            while (c < endCol && member(below, c + 1)) c++
            val left = geometry.colX[start]
            val right = geometry.colX[c + 1] - 1
            if (right >= left) g2.drawLine(left, y, right, y)
            c++
        }
    }

    /**
     * Selection rectangle that paints this cell: the plain cell block, or for a header selection
     * the full row (column) band of the selected range touching [region]. `null` means the cell
     * is not painted as selected.
     */
    private fun selectionBlockFor(row: Int, col: Int, region: CellRange?): CellRange? {
        val header = headerSelection
        if (header == null) {
            if (region == null) return if (selection.contains(row, col)) selection else null
            val overlaps = !(selection.endRow < region.startRow || selection.startRow > region.endRow ||
                selection.endCol < region.startCol || selection.startCol > region.endCol)
            return if (overlaps) selection else null
        }
        val sheet = sheet ?: return null
        return when (header.axis) {
            HeaderSelection.Axis.ROWS -> {
                val start = region?.startRow ?: row
                val end = region?.endRow ?: row
                val range = header.ranges.firstOrNull { it.first <= end && it.last >= start } ?: return null
                CellRange(range.first, 0, range.last, sheet.colCount - 1)
            }
            HeaderSelection.Axis.COLUMNS -> {
                val start = region?.startCol ?: col
                val end = region?.endCol ?: col
                val range = header.ranges.firstOrNull { it.first <= end && it.last >= start } ?: return null
                CellRange(0, range.first, sheet.rowCount - 1, range.last)
            }
        }
    }

    private fun sameRegion(r1: Int, c1: Int, r2: Int, c2: Int): Boolean {
        val sheet = sheet ?: return false
        if (r2 < 0 || c2 < 0 || r2 >= sheet.rowCount || c2 >= sheet.colCount) return false
        val current = sheet.regionAt(r1, c1) ?: return false
        val other = sheet.regionAt(r2, c2) ?: return false
        return current == other
    }

    private fun paintBorders(g2: Graphics2D, rect: Rectangle, borders: Borders) {
        val right = rect.x + rect.width - 1
        val bottom = rect.y + rect.height - 1
        if (borders.top.visible) drawBorderSide(g2, borders.top, rect.x, rect.y, right, rect.y)
        if (borders.bottom.visible) drawBorderSide(g2, borders.bottom, rect.x, bottom, right, bottom)
        if (borders.left.visible) drawBorderSide(g2, borders.left, rect.x, rect.y, rect.x, bottom)
        if (borders.right.visible) drawBorderSide(g2, borders.right, right, rect.y, right, bottom)
    }

    /** Diagonal hatching used for the side that does not contain a row or column. */
    private fun paintPlaceholder(g2: Graphics2D, rect: Rectangle) {
        g2.color = theme.placeholderBackground
        g2.fillRect(rect.x, rect.y, rect.width, rect.height)
        val oldClip = g2.clip
        g2.clipRect(rect.x, rect.y, rect.width, rect.height)
        g2.color = theme.placeholderStripe
        val step = max(4, (8 * zoom).toInt())
        var x = rect.x - rect.height
        while (x < rect.x + rect.width) {
            g2.drawLine(x, rect.y + rect.height - 1, x + rect.height, rect.y)
            x += step
        }
        g2.clip = oldClip
    }

    /** ADDED/DELETED/CHANGED: the most "severe" mark wins when a row and a column are both marked. */
    private fun strongestMark(rowMark: DiffMark?, colMark: DiffMark?): DiffMark? {
        if (rowMark == null) return colMark
        if (colMark == null) return rowMark
        return if (rowMark.ordinal >= colMark.ordinal) rowMark else colMark
    }

    private fun drawBorderSide(g2: Graphics2D, side: BorderSide, x1: Int, y1: Int, x2: Int, y2: Int) {
        g2.color = theme.borderColor(side.color)
        val width = max(1, side.kind.lineWidth)
        if (side.kind == BorderKind.DOUBLE) {
            g2.stroke = BasicStroke(1f)
            g2.drawLine(x1, y1, x2, y2)
            if (y1 == y2) g2.drawLine(x1, y1 + 2, x2, y2 + 2) else g2.drawLine(x1 + 2, y1, x2 + 2, y2)
            return
        }
        g2.stroke = if (side.kind.isDashed) {
            BasicStroke(width.toFloat(), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, floatArrayOf(2f, 2f), 0f)
        } else {
            BasicStroke(width.toFloat(), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER)
        }
        g2.drawLine(x1, y1, x2, y2)
        g2.stroke = BasicStroke(1f)
    }

    private fun paintText(g2: Graphics2D, cell: CellModel, style: CellStyleModel, rect: Rectangle) {
        val color = theme.textColor(style)
        val oldClip = g2.clip
        g2.clipRect(rect.x + 1, rect.y + 1, max(rect.width - 2, 1), max(rect.height - 2, 1))
        try {
            if (style.rotation == 90) {
                paintRotatedText(g2, cell.text, style, color, rect)
            } else {
                paintHorizontalText(g2, cell.text, cell.kind, style, color, rect)
            }
        } finally {
            g2.clip = oldClip
        }
    }

    private fun paintHorizontalText(
        g2: Graphics2D,
        text: String,
        kind: CellKind,
        style: CellStyleModel,
        color: Color,
        rect: Rectangle,
    ) {
        var font = fontFor(style.font)
        g2.font = font
        var metrics = g2.fontMetrics
        val padding = CELL_PADDING
        val innerX = rect.x + padding
        val innerY = rect.y + 1
        val innerWidth = max(rect.width - padding * 2, 1)
        val innerHeight = max(rect.height - 2, 1)

        var lines = if (style.wrap) wrapText(text, metrics, innerWidth) else text.split('\n')
        if (style.shrinkToFit && lines.size == 1) {
            var size = font.size
            while (size > MIN_FONT_SIZE && metrics.stringWidth(lines[0]) > innerWidth) {
                size--
                font = Font(font.name, font.style, size)
                g2.font = font
                metrics = g2.fontMetrics
            }
        }

        val lineHeight = metrics.height
        val blockHeight = lines.size * lineHeight
        val startY = when (style.vAlign) {
            VAlign.TOP, VAlign.JUSTIFY, VAlign.DISTRIBUTED -> innerY
            VAlign.CENTER -> innerY + (innerHeight - blockHeight) / 2
            VAlign.BOTTOM -> innerY + innerHeight - blockHeight
        }
        val align = effectiveAlign(style, kind)
        val indent = style.indent * INDENT_STEP
        g2.color = color
        for ((index, line) in lines.withIndex()) {
            if (line.isEmpty()) continue
            val lineWidth = metrics.stringWidth(line)
            val x = when (align) {
                HAlign.RIGHT -> innerX + innerWidth - lineWidth
                HAlign.CENTER, HAlign.CENTER_ACROSS -> innerX + (innerWidth - lineWidth) / 2
                else -> innerX + indent
            }
            val baseline = startY + index * lineHeight + metrics.ascent + (lineHeight - metrics.height) / 2
            g2.drawString(line, x, baseline)
            if (style.font.underline) {
                g2.drawLine(x, baseline + 1, x + lineWidth, baseline + 1)
            }
            if (style.font.strikeout) {
                g2.drawLine(x, baseline - metrics.ascent / 2, x + lineWidth, baseline - metrics.ascent / 2)
            }
        }
    }

    private fun paintRotatedText(g2: Graphics2D, text: String, style: CellStyleModel, color: Color, rect: Rectangle) {
        val font = fontFor(style.font)
        val oldTransform = g2.transform
        val centerX = rect.x + rect.width / 2.0
        val centerY = rect.y + rect.height / 2.0
        g2.rotate(-Math.PI / 2, centerX, centerY)
        g2.font = font
        g2.color = color
        val metrics = g2.fontMetrics
        val lineWidth = metrics.stringWidth(text)
        val x = (centerX - lineWidth / 2.0).toFloat()
        val y = (centerY + (metrics.ascent - metrics.descent) / 2.0).toFloat()
        g2.drawString(text, x, y)
        g2.transform = oldTransform
    }

    private fun wrapText(text: String, metrics: FontMetrics, maxWidth: Int): List<String> {
        val result = ArrayList<String>()
        for (paragraph in text.split('\n')) {
            if (paragraph.isEmpty()) {
                result.add("")
                continue
            }
            var current = StringBuilder()
            for (word in paragraph.split(' ')) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                if (current.isEmpty() || metrics.stringWidth(candidate) <= maxWidth) {
                    current = StringBuilder(candidate)
                } else {
                    result.add(current.toString())
                    current = StringBuilder(word)
                }
            }
            result.add(current.toString())
        }
        return result
    }

    private fun effectiveAlign(style: CellStyleModel, kind: CellKind): HAlign {
        if (style.hAlign != HAlign.GENERAL) return style.hAlign
        return when (kind) {
            CellKind.NUMBER, CellKind.DATE, CellKind.BOOLEAN, CellKind.ERROR -> HAlign.RIGHT
            else -> HAlign.LEFT
        }
    }

    private fun fontFor(font: FontModel): Font {
        val size = max(1, (font.sizePt * PX_PER_POINT * zoom).roundToInt())
        val key = FontKey(font.name, size, font.bold, font.italic)
        return fontCache.getOrPut(key) {
            val style = (if (font.bold) Font.BOLD else Font.PLAIN) or (if (font.italic) Font.ITALIC else Font.PLAIN)
            Font(font.name, style, size)
        }
    }

    override fun getToolTipText(event: MouseEvent): String? {
        val sheet = sheet ?: return null
        val cell = cellAt(event.x, event.y) ?: return null
        val model = sheet.cell(cell.first, cell.second) ?: return null
        val formula = model.formula
        if (!formula.isNullOrEmpty()) return "=" + escapeHtml(formula)
        if (model.text.length > 40 || model.text.contains('\n')) {
            return "<html><body style='width:320px'>" + escapeHtml(model.text).replace("\n", "<br>") + "</body></html>"
        }
        return null
    }

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    // ------------------------------------------------------------------ Scrollable

    override fun getPreferredScrollableViewportSize(): Dimension = Dimension(JBUI.scale(700), JBUI.scale(400))

    override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
        if (orientation == SwingConstants.VERTICAL) {
            max(8, geometry.rowHeight(geometry.rowAt(visibleRect.y)))
        } else {
            max(8, geometry.colWidth(geometry.colAt(visibleRect.x)))
        }

    override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
        if (orientation == SwingConstants.VERTICAL) {
            max(16, visibleRect.height - 32)
        } else {
            max(16, visibleRect.width - 32)
        }

    override fun getScrollableTracksViewportWidth(): Boolean = false

    override fun getScrollableTracksViewportHeight(): Boolean = false

    private data class FontKey(val name: String, val size: Int, val bold: Boolean, val italic: Boolean)

    private companion object {
        const val PX_PER_POINT = 96f / 72f
        const val CELL_PADDING = 3
        const val INDENT_STEP = 8
        const val MIN_FONT_SIZE = 5
        const val MAX_PREPAINTED_REGIONS = 4_000
        const val MARK_OUTLINE_WIDTH = 2f

        /** 1px 2/2 dashed stroke of the internal mark-area borders and the compressed-range gap lines. */
        val MARK_DASH_STROKE = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, floatArrayOf(2f, 2f), 0f)

        /** Distance in pixels from a row/column border that still hits that border. */
        const val RESIZE_HOT_PX = 3

        /** Pointer travel below which a border press counts as a click, not a resize. */
        const val RESIZE_MIN_DRAG_PX = 2

        /** Glyph the headers show instead of the number/letter of the virtual spare row/column. */
        const val SPARE_MARKER = "+"
    }
}
