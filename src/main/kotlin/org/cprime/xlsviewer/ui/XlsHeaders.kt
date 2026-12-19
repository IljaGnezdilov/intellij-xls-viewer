package org.cprime.xlsviewer.ui

import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.model.SheetTab
import java.awt.Color
import java.awt.BasicStroke
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import kotlin.math.min

/**
 * Colour of a row or column header label. A selected header band inverts its label to
 * [XlsTheme.headerSelectionForeground] - the spare "+" included, because the selection fill wins
 * over the accent marker of the spare line. An unselected spare line keeps its accent "+", every
 * other unselected label uses [XlsTheme.headerForeground].
 */
internal fun headerLabelColor(theme: XlsTheme, selected: Boolean, spare: Boolean): Color = when {
    selected -> theme.headerSelectionForeground
    spare -> theme.accent
    else -> theme.headerForeground
}

/** Row numbers on the left of the grid, with frozen rows pinned to the top. */
class XlsRowHeader(private val grid: XlsGridComponent) : JComponent() {

    var onPopup: ((row: Int, event: MouseEvent) -> Unit)? = null

    private var pressed = false
    private var resizing = false

    init {
        isOpaque = false
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                val row = grid.rowAtViewportY(event.y)
                if (event.isPopupTrigger) {
                    onPopup?.invoke(row, event)
                    return
                }
                if (!SwingUtilities.isLeftMouseButton(event)) return
                if (event.isAltDown) return
                val edge = grid.lineResizeEdgeAt(HeaderSelection.Axis.ROWS, event.y)
                if (edge != null) {
                    resizing = grid.beginLineResize(HeaderSelection.Axis.ROWS, edge, event.y)
                    return
                }
                pressed = true
                grid.headerPressed(
                    HeaderSelection.Axis.ROWS,
                    row,
                    shift = event.isShiftDown,
                    toggle = event.isControlDown || event.isMetaDown,
                )
            }

            override fun mouseReleased(event: MouseEvent) {
                if (resizing) {
                    resizing = false
                    grid.finishLineResize()
                    return
                }
                if (pressed) {
                    pressed = false
                    grid.headerReleased()
                }
                if (event.isPopupTrigger) onPopup?.invoke(grid.rowAtViewportY(event.y), event)
            }

            override fun mouseExited(event: MouseEvent) {
                cursor = Cursor.getDefaultCursor()
                // A drag whose release was lost (the window was deactivated mid-drag) must not keep
                // extending the selection once the pointer leaves the header with no button held.
                if (resizing && !hasMouseButtonDown(event)) {
                    resizing = false
                    grid.cancelLineResize()
                }
                if (pressed && !hasMouseButtonDown(event)) {
                    pressed = false
                    grid.headerReleased()
                }
            }
        })
        addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseDragged(event: MouseEvent) {
                // A drag event does not reliably report the button in SwingUtilities.isLeftMouseButton
                // (the button field may be NOBUTTON), so the armed state comes from the press.
                if (resizing) {
                    grid.dragLineResize(event.y)
                    return
                }
                if (!pressed) return
                grid.headerDragged(HeaderSelection.Axis.ROWS, grid.rowAtViewportY(event.y))
            }

            override fun mouseMoved(event: MouseEvent) {
                cursor = resizeCursor(grid, HeaderSelection.Axis.ROWS, event.y)
            }
        })
    }

    override fun getPreferredSize(): Dimension = Dimension(grid.rowHeaderWidth(), grid.preferredSize.height)

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            // Same call JBTable.paint makes: desktop text hints (LCD on Windows); shape
            // antialiasing stays off, so the 1px separators remain crisp.
            GraphicsUtil.setupAntialiasing(g2)
            val visible = visibleRect
            if (visible.isEmpty) return
            g2.color = grid.theme.headerBackground
            g2.fillRect(visible.x, visible.y, visible.width, visible.height)
            paintRows(g2, visible)
            paintFreezeBoundary(g2, visible)
            g2.color = grid.theme.separator
            g2.drawLine(visible.x + visible.width - 1, visible.y, visible.x + visible.width - 1, visible.y + visible.height)
            paintResizeGuide(g2, visible)
        } finally {
            g2.dispose()
        }
    }

    /**
     * Continues the grid's horizontal frozen-pane boundary across the row header, so the line of
     * the last frozen row stays unbroken between the row numbers and the cells. Painted before the
     * separator and below the transient resize guide; nothing is drawn without frozen rows.
     */
    private fun paintFreezeBoundary(g2: Graphics2D, visible: Rectangle) {
        val sheet = grid.sheet ?: return
        val frozenHeight = grid.geometry.rowY[min(sheet.freezeRows, grid.geometry.rowCount)]
        if (frozenHeight <= 0) return
        val oldClip = g2.clip
        g2.clipRect(visible.x, visible.y, visible.width, visible.height)
        g2.color = grid.theme.freezeBoundary
        g2.fillRect(visible.x, visible.y + frozenHeight - 1, visible.width, FREEZE_BOUNDARY_WIDTH)
        g2.clip = oldClip
    }

    private fun paintResizeGuide(g2: Graphics2D, visible: Rectangle) {
        val guide = grid.resizeGuide ?: return
        if (guide.axis != HeaderSelection.Axis.ROWS) return
        g2.color = grid.theme.accent
        g2.fillRect(visible.x, guide.position, visible.width, 1)
    }

    private fun paintRows(g2: Graphics2D, visible: Rectangle) {
        val sheet = grid.sheet ?: return
        val geometry = grid.geometry
        val frozenRows = min(sheet.freezeRows, geometry.rowCount)
        val frozenHeight = geometry.rowY[frozenRows]
        g2.font = grid.headerFont()
        val metrics = g2.fontMetrics
        val width = width

        if (frozenRows > 0) {
            val oldClip = g2.clip
            g2.clipRect(visible.x, visible.y, visible.width, frozenHeight)
            for (row in 0 until frozenRows) paintRow(g2, row, visible.y, metrics, width)
            g2.clip = oldClip
        }

        val top = visible.y + frozenHeight
        val oldClip = g2.clip
        g2.clipRect(visible.x, top, visible.width, visible.height - frozenHeight)
        val first = geometry.rowAt(top)
        val last = geometry.rowAt(visible.y + visible.height)
        for (row in first..last) paintRow(g2, row, 0, metrics, width)
        g2.clip = oldClip
    }

    private fun paintRow(g2: Graphics2D, row: Int, baseY: Int, metrics: java.awt.FontMetrics, width: Int) {
        val geometry = grid.geometry
        val height = geometry.rowHeight(row)
        if (height <= 0) return
        val y = baseY + geometry.rowY[row]
        val diff = grid.sheet?.diff
        val placeholder = diff?.isPlaceholderRow(row) == true
        val header = grid.headerSelection
        val range = if (header != null) grid.rowHeaderRange(row) else null
        val selected = range != null || (header == null && row in grid.selection.startRow..grid.selection.endRow)
        if (selected) {
            // Excel-like marker: a solid fill of the whole header band plus the inverted label.
            // There is no accent frame around a row header range any more.
            g2.color = grid.theme.headerSelectionBackground
            g2.fillRect(0, y, width, height)
        }

        val dot = if (diff != null) grid.markerDiameter(metrics) else 0
        val dotSpace = if (dot > 0) dot + 3 else 0
        val spare = grid.isSpareRow(row)
        val label = grid.rowHeaderLabel(row)
        if (label != null) {
            g2.color = headerLabelColor(grid.theme, selected, spare)
            val textWidth = metrics.stringWidth(label)
            // The "+" marker of the virtual spare row is centred; row numbers stay right-aligned.
            val x = if (spare) (width - dotSpace - textWidth) / 2 else width - 7 - dotSpace - textWidth
            val baseline = y + (height + metrics.ascent - metrics.descent) / 2
            g2.drawString(label, x, baseline)
        }

        val mark = if (placeholder) null else diff?.rowMark(row)
        if (mark != null) {
            drawDot(g2, width - 7 - dot / 2, y + height / 2, dot, grid.theme.markColor(mark))
        }

        if (diff != null && diff.startsRowRange(row)) {
            g2.color = grid.theme.gapLine
            g2.stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, floatArrayOf(2f, 2f), 0f)
            g2.drawLine(0, y, width, y)
            g2.stroke = BasicStroke(1f)
            g2.color = grid.theme.gapLine
            val centerY = y + height / 2
            for (step in -1..1) g2.fillRect(4, centerY + step * 4 - 1, 2, 2)
        }

        // A selected band is one solid fill without internal separators; the unselected neighbour
        // below keeps its own bottom grid line.
        if (!selected) {
            g2.color = grid.theme.gridLine
            g2.drawLine(0, y + height - 1, width, y + height - 1)
        }
    }
}

private const val MOUSE_BUTTON_MASK =
    InputEvent.BUTTON1_DOWN_MASK or InputEvent.BUTTON2_DOWN_MASK or InputEvent.BUTTON3_DOWN_MASK

/** True when the mouse event reports a mouse button that is still held. */
private fun hasMouseButtonDown(event: MouseEvent): Boolean = event.modifiersEx and MOUSE_BUTTON_MASK != 0

/** Resize cursor for a pointer over the trailing edge of a line, the default cursor otherwise. */
private fun resizeCursor(grid: XlsGridComponent, axis: HeaderSelection.Axis, coordinate: Int): Cursor {
    if (grid.lineResizeEdgeAt(axis, coordinate) == null) return Cursor.getDefaultCursor()
    val type = when (axis) {
        HeaderSelection.Axis.COLUMNS -> Cursor.E_RESIZE_CURSOR
        HeaderSelection.Axis.ROWS -> Cursor.S_RESIZE_CURSOR
    }
    return Cursor.getPredefinedCursor(type)
}

/** Small filled circle used as a diff marker. Sized to the height of a capital letter. */
private fun drawDot(g2: Graphics2D, centerX: Int, centerY: Int, diameter: Int, color: Color) {
    if (diameter <= 0) return
    g2.color = color
    g2.fillOval(centerX - diameter / 2, centerY - diameter / 2, diameter, diameter)
}

/** Column letters (A, B, ... AA) above the grid, with frozen columns pinned to the left. */
class XlsColumnHeader(private val grid: XlsGridComponent) : JComponent() {

    var onPopup: ((col: Int, event: MouseEvent) -> Unit)? = null

    private var pressed = false
    private var resizing = false

    init {
        isOpaque = false
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                val col = grid.colAtViewportX(event.x)
                if (event.isPopupTrigger) {
                    onPopup?.invoke(col, event)
                    return
                }
                if (!SwingUtilities.isLeftMouseButton(event)) return
                if (event.isAltDown) return
                val edge = grid.lineResizeEdgeAt(HeaderSelection.Axis.COLUMNS, event.x)
                if (edge != null) {
                    resizing = grid.beginLineResize(HeaderSelection.Axis.COLUMNS, edge, event.x)
                    return
                }
                pressed = true
                grid.headerPressed(
                    HeaderSelection.Axis.COLUMNS,
                    col,
                    shift = event.isShiftDown,
                    toggle = event.isControlDown || event.isMetaDown,
                )
            }

            override fun mouseReleased(event: MouseEvent) {
                if (resizing) {
                    resizing = false
                    grid.finishLineResize()
                    return
                }
                if (pressed) {
                    pressed = false
                    grid.headerReleased()
                }
                if (event.isPopupTrigger) onPopup?.invoke(grid.colAtViewportX(event.x), event)
            }

            override fun mouseExited(event: MouseEvent) {
                cursor = Cursor.getDefaultCursor()
                // See XlsRowHeader.mouseExited: clears a drag whose release was lost.
                if (resizing && !hasMouseButtonDown(event)) {
                    resizing = false
                    grid.cancelLineResize()
                }
                if (pressed && !hasMouseButtonDown(event)) {
                    pressed = false
                    grid.headerReleased()
                }
            }
        })
        addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseDragged(event: MouseEvent) {
                // A drag event does not reliably report the button in SwingUtilities.isLeftMouseButton
                // (the button field may be NOBUTTON), so the armed state comes from the press.
                if (resizing) {
                    grid.dragLineResize(event.x)
                    return
                }
                if (!pressed) return
                grid.headerDragged(HeaderSelection.Axis.COLUMNS, grid.colAtViewportX(event.x))
            }

            override fun mouseMoved(event: MouseEvent) {
                cursor = resizeCursor(grid, HeaderSelection.Axis.COLUMNS, event.x)
            }
        })
    }

    override fun getPreferredSize(): Dimension = Dimension(grid.preferredSize.width, grid.headerHeight())

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            // See XlsRowHeader.paintComponent: desktop text hints like JBTable.paint.
            GraphicsUtil.setupAntialiasing(g2)
            val visible = visibleRect
            if (visible.isEmpty) return
            g2.color = grid.theme.headerBackground
            g2.fillRect(visible.x, visible.y, visible.width, visible.height)
            paintColumns(g2, visible)
            paintFreezeBoundary(g2, visible)
            g2.color = grid.theme.separator
            g2.drawLine(visible.x, visible.y + visible.height - 1, visible.x + visible.width, visible.y + visible.height - 1)
            paintResizeGuide(g2, visible)
        } finally {
            g2.dispose()
        }
    }

    /**
     * Continues the grid's vertical frozen-pane boundary across the column header, so the line of
     * the last frozen column stays unbroken between the column letters and the cells. Painted
     * before the separator and below the transient resize guide; nothing is drawn without frozen
     * columns.
     */
    private fun paintFreezeBoundary(g2: Graphics2D, visible: Rectangle) {
        val sheet = grid.sheet ?: return
        val frozenWidth = grid.geometry.colX[min(sheet.freezeCols, grid.geometry.colCount)]
        if (frozenWidth <= 0) return
        val oldClip = g2.clip
        g2.clipRect(visible.x, visible.y, visible.width, visible.height)
        g2.color = grid.theme.freezeBoundary
        g2.fillRect(visible.x + frozenWidth - 1, visible.y, FREEZE_BOUNDARY_WIDTH, visible.height)
        g2.clip = oldClip
    }

    private fun paintResizeGuide(g2: Graphics2D, visible: Rectangle) {
        val guide = grid.resizeGuide ?: return
        if (guide.axis != HeaderSelection.Axis.COLUMNS) return
        g2.color = grid.theme.accent
        g2.fillRect(guide.position, visible.y, 1, visible.height)
    }

    private fun paintColumns(g2: Graphics2D, visible: Rectangle) {
        val sheet = grid.sheet ?: return
        val geometry = grid.geometry
        val frozenCols = min(sheet.freezeCols, geometry.colCount)
        val frozenWidth = geometry.colX[frozenCols]
        g2.font = grid.headerFont()
        val metrics = g2.fontMetrics
        val height = height

        if (frozenCols > 0) {
            val oldClip = g2.clip
            g2.clipRect(visible.x, visible.y, frozenWidth, visible.height)
            for (col in 0 until frozenCols) paintColumn(g2, col, visible.x, metrics, height)
            g2.clip = oldClip
        }

        val left = visible.x + frozenWidth
        val oldClip = g2.clip
        g2.clipRect(left, visible.y, visible.width - frozenWidth, visible.height)
        val first = geometry.colAt(left)
        val last = geometry.colAt(visible.x + visible.width)
        for (col in first..last) paintColumn(g2, col, 0, metrics, height)
        g2.clip = oldClip
    }

    private fun paintColumn(g2: Graphics2D, col: Int, baseX: Int, metrics: java.awt.FontMetrics, height: Int) {
        val geometry = grid.geometry
        val width = geometry.colWidth(col)
        if (width <= 0) return
        val x = baseX + geometry.colX[col]
        val diff = grid.sheet?.diff
        val placeholder = diff?.isPlaceholderCol(col) == true
        val header = grid.headerSelection
        val range = if (header != null) grid.columnHeaderRange(col) else null
        val selected = range != null || (header == null && col in grid.selection.startCol..grid.selection.endCol)
        if (selected) {
            // Excel-like marker: a solid fill of the whole header band plus the inverted label.
            // There is no accent frame around a column header range any more.
            g2.color = grid.theme.headerSelectionBackground
            g2.fillRect(x, 0, width, height)
        }

        val spare = grid.isSpareColumn(col)
        val label = grid.columnHeaderLabel(col)
        val textWidth = label?.let { metrics.stringWidth(it) } ?: 0
        val mark = if (placeholder) null else diff?.colMark(col)
        val dot = if (diff != null) grid.markerDiameter(metrics) else 0
        val dotGap = if (mark != null) dot + 2 else 0
        val groupWidth = textWidth + dotGap
        val startX = x + (width - groupWidth) / 2

        if (label != null) {
            g2.color = headerLabelColor(grid.theme, selected, spare)
            val baseline = (height + metrics.ascent - metrics.descent) / 2
            g2.drawString(label, startX, baseline)
        }
        if (mark != null) {
            drawDot(g2, startX + textWidth + 3 + dot / 2, height / 2, dot, grid.theme.markColor(mark))
        }

        if (diff != null && diff.startsColRange(col)) {
            g2.color = grid.theme.gapLine
            g2.stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, floatArrayOf(2f, 2f), 0f)
            g2.drawLine(x, 0, x, height)
            g2.stroke = BasicStroke(1f)
            g2.color = grid.theme.gapLine
            val centerX = x + width / 2
            for (step in -1..1) g2.fillRect(centerX + step * 4 - 1, 3, 2, 2)
        }

        // A selected band is one solid fill without internal separators; the unselected neighbour
        // to the right keeps its own trailing grid line.
        if (!selected) {
            g2.color = grid.theme.gridLine
            g2.drawLine(x + width - 1, 0, x + width - 1, height)
        }
    }
}

/**
 * Small box above the row numbers. Its whole-sheet highlight is part of the header-selection
 * contract: like the owner-drawn selection bands it stays plain while
 * [XlsGridComponent.headerSelectionEnabled] is off, so panes that resolve per cell (the merge
 * panes) never light it up on a whole-sheet selection.
 */
class XlsCorner(private val grid: XlsGridComponent) : JComponent() {
    init {
        isOpaque = false
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                if (event.isPopupTrigger) return
                if (!SwingUtilities.isLeftMouseButton(event)) return
                grid.selectAllCells()
            }
        })
    }

    override fun getPreferredSize(): Dimension = Dimension(grid.rowHeaderWidth(), grid.headerHeight())

    /**
     * True when the whole sheet is selected, as in Excel after a click on the corner: no row or
     * column header selection is active and the cell selection covers every line of the shown
     * sheet. The comparison uses [XlsGridComponent.sheet]'s own extent, so the spare trailing
     * row/column of an editable (padded) sheet is included - [XlsGridComponent.selectAllCells]
     * selects `0 until rowCount` x `0 until colCount` of that model. A single cell of a 1x1 sheet
     * has the same selection and is indistinguishable from a whole-sheet selection.
     *
     * The highlight is part of the header-selection contract and is gated on
     * [XlsGridComponent.headerSelectionEnabled]: a grid that never performs a header selection
     * (the merge panes) never highlights the corner, even when a whole-sheet selection matches
     * on a 1x1 sheet or a merged region covering the whole sheet.
     */
    private fun wholeSheetSelected(): Boolean {
        val sheet = grid.sheet ?: return false
        if (!grid.headerSelectionEnabled) return false
        if (grid.headerSelection != null) return false
        return grid.selection == CellRange(0, 0, sheet.rowCount - 1, sheet.colCount - 1)
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.color = if (wholeSheetSelected()) grid.theme.headerSelectionBackground else grid.theme.headerBackground
            g2.fillRect(0, 0, width, height)
            g2.color = grid.theme.separator
            g2.drawLine(width - 1, 0, width - 1, height)
            g2.drawLine(0, height - 1, width, height - 1)
        } finally {
            g2.dispose()
        }
    }
}

/**
 * Excel-like sheet tabs at the bottom, with an inline rename editor and a trailing "+" tab.
 *
 * The strip is owner-drawn: the selected tab is filled with [XlsTheme.headerSelectionBackground]
 * and its label is inverted to [XlsTheme.headerSelectionForeground] - the same marker as the
 * selected row/column headers, with no accent strip. Tab colors of `.xlsx` workbooks are drawn
 * along the bottom edge over the selected fill, and diff marks are shown as dots. Labels use
 * desktop text antialiasing via [GraphicsUtil.setupAntialiasing], like the grid headers. The "+"
 * tab is part of the scrollable layout (it follows the last sheet), so it moves out of view when
 * a workbook has more tabs than fit, exactly like the sheets themselves.
 */
class XlsSheetTabs : JComponent() {

    var sheets: List<SheetTab> = emptyList()
        set(value) {
            field = value
            cancelRename()
            offset = 0
            ensureVisible()
            revalidate()
            repaint()
        }

    var selectedIndex: Int = -1
        set(value) {
            if (field == value) return
            field = value
            ensureVisible()
            repaint()
        }

    var theme: XlsTheme = XlsTheme.current(false)
        set(value) {
            field = value
            repaint()
        }

    /** False in the read-only viewer and in the diff: no "+" tab and no inline renaming. */
    var editingEnabled: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (!value) cancelRename()
            hoverAdd = false
            ensureVisible()
            revalidate()
            repaint()
        }

    var onSelect: ((Int) -> Unit)? = null

    /** Right-click on a sheet tab; the sheet is selected before the callback runs. */
    var onPopup: ((Int, MouseEvent) -> Unit)? = null

    /** The "+" tab after the last sheet was clicked; null hides the tab. */
    var onAddSheet: (() -> Unit)? = null

    /**
     * A new name was typed into the inline editor. Returning false rejects it: the editor stays
     * open so the user can correct the name (the owner shows the reason).
     */
    var onRenameCommitted: ((Int, String) -> Boolean)? = null

    private var offset = 0
    private var tabsLayout: List<TabEntry> = emptyList()
    private var hoverAdd = false
    private var renamingIndex = -1
    private var committing = false
    private val renameEditor = JTextField()

    init {
        isOpaque = false
        installRenameEditor()
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                if (isRenaming && !renameEditor.bounds.contains(event.point)) commitRename()
                if (event.isPopupTrigger) {
                    showPopup(event)
                    return
                }
                if (!SwingUtilities.isLeftMouseButton(event)) return
                val entry = entryAt(event.point) ?: return
                if (entry.isAdd) {
                    if (editingEnabled) onAddSheet?.invoke()
                    return
                }
                onSelect?.invoke(entry.sheetIndex)
                if (event.clickCount == 2 && editingEnabled) beginRename(entry.sheetIndex)
            }

            override fun mouseReleased(event: MouseEvent) {
                if (event.isPopupTrigger) showPopup(event)
            }

            override fun mouseExited(event: MouseEvent) {
                if (!hoverAdd) return
                hoverAdd = false
                repaint()
            }
        })
        addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseMoved(event: MouseEvent) {
                val hover = entryAt(event.point)?.isAdd == true && editingEnabled
                if (hover == hoverAdd) return
                hoverAdd = hover
                repaint()
            }
        })
        addMouseWheelListener { event -> scrollWheel(event.unitsToScroll) }
    }

    override fun getPreferredSize(): Dimension {
        val metrics = getFontMetrics(UIUtil.getLabelFont())
        return Dimension(JBUI_WIDTH_ESTIMATE, metrics.height + 12)
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            // See XlsRowHeader.paintComponent: desktop text hints like JBTable.paint; shape
            // antialiasing stays off, so the 1px separators remain crisp.
            GraphicsUtil.setupAntialiasing(g2)
            g2.color = theme.tabBackground
            g2.fillRect(0, 0, width, height)
            g2.color = theme.separator
            g2.drawLine(0, 0, width, 0)
            g2.font = UIUtil.getLabelFont()
            val metrics = g2.fontMetrics
            tabsLayout = layoutTabs(metrics)
            val dotDiameter = maxOf(3, metrics.ascent / 2)
            for (entry in tabsLayout) {
                val bounds = entry.bounds
                if (entry.isAdd) {
                    paintAddTab(g2, metrics, bounds)
                    continue
                }
                val selected = entry.sheetIndex == selectedIndex
                // The selected tab uses the header-selection marker: solid fill + inverted label.
                g2.color = if (selected) theme.headerSelectionBackground else theme.tabBackground
                g2.fillRect(bounds.x, bounds.y, bounds.width, bounds.height)
                entry.tabColor?.let { argb ->
                    // Excel draws a colored strip along the bottom edge of a tab, over the selected fill.
                    g2.color = Color(argb, true)
                    g2.fillRect(bounds.x, bounds.y + bounds.height - 3, bounds.width, 3)
                }
                // The inline editor covers the label while the name is being typed.
                if (entry.sheetIndex == renamingIndex) continue
                g2.color = if (selected) theme.headerSelectionForeground else theme.tabForeground
                val label = entry.name
                val textWidth = metrics.stringWidth(label)
                val mark = entry.mark
                val dotGap = if (mark != null) dotDiameter + 3 else 0
                val groupWidth = textWidth + dotGap
                val textX = bounds.x + maxOf(6, (bounds.width - groupWidth) / 2)
                val baseline = bounds.y + (bounds.height + metrics.ascent - metrics.descent) / 2
                g2.drawString(label, textX, baseline)
                if (mark != null) {
                    drawDot(g2, textX + textWidth + 3 + dotDiameter / 2, bounds.y + bounds.height / 2, dotDiameter, theme.markColor(mark))
                }
                if (!selected) {
                    g2.color = theme.separator
                    g2.drawLine(bounds.x + bounds.width - 1, bounds.y + 4, bounds.x + bounds.width - 1, bounds.y + bounds.height - 4)
                }
            }
        } finally {
            g2.dispose()
        }
    }

    private fun paintAddTab(g2: Graphics2D, metrics: FontMetrics, bounds: Rectangle) {
        g2.color = if (hoverAdd) JBUI.CurrentTheme.ActionButton.hoverBackground() else theme.tabBackground
        g2.fillRect(bounds.x, bounds.y, bounds.width, bounds.height)
        g2.color = theme.separator
        g2.drawLine(bounds.x, bounds.y + 4, bounds.x, bounds.y + bounds.height - 4)
        val glyph = "+"
        val textX = bounds.x + (bounds.width - metrics.stringWidth(glyph)) / 2
        val baseline = bounds.y + (bounds.height + metrics.ascent - metrics.descent) / 2
        g2.color = if (hoverAdd) theme.accent else theme.tabForeground
        g2.drawString(glyph, textX, baseline)
    }

    // ------------------------------------------------------------------ layout and hit testing

    private fun layoutTabs(metrics: FontMetrics): List<TabEntry> {
        val result = ArrayList<TabEntry>()
        var x = 2 - offset
        val markerWidth = maxOf(3, metrics.ascent / 2) + 3
        for (sheet in sheets) {
            if (sheet.hidden) continue
            val tabWidth = metrics.stringWidth(sheet.name) + 24 + if (sheet.mark != null) markerWidth else 0
            result.add(TabEntry(sheet.index, sheet.name, sheet.mark, sheet.tabColor, Rectangle(x, 1, tabWidth, height - 2)))
            x += tabWidth + 2
        }
        if (showsAddTab()) {
            val width = addTabWidth(metrics)
            result.add(TabEntry(ADD_SHEET, "", null, null, Rectangle(x, 1, width, height - 2), isAdd = true))
        }
        return result
    }

    private fun showsAddTab(): Boolean = onAddSheet != null && editingEnabled

    private fun addTabWidth(metrics: FontMetrics): Int = maxOf(metrics.charWidth('+') + 18, 24)

    private fun entryAt(point: Point): TabEntry? {
        if (tabsLayout.isEmpty()) tabsLayout = layoutTabs(getFontMetrics(UIUtil.getLabelFont()))
        return tabsLayout.firstOrNull { it.bounds.contains(point) }
    }

    private fun showPopup(event: MouseEvent) {
        val entry = entryAt(event.point) ?: return
        if (entry.isAdd) return
        onSelect?.invoke(entry.sheetIndex)
        onPopup?.invoke(entry.sheetIndex, event)
    }

    private fun maxOffset(): Int {
        val metrics = getFontMetrics(UIUtil.getLabelFont())
        val markerWidth = maxOf(3, metrics.ascent / 2) + 3
        var total = sheets.filter { !it.hidden }.sumOf {
            metrics.stringWidth(it.name) + 26 + if (it.mark != null) markerWidth else 0
        }
        if (showsAddTab()) total += addTabWidth(metrics) + 2
        return maxOf(0, total - width)
    }

    private fun ensureVisible() {
        if (width <= 0) return
        val metrics = getFontMetrics(UIUtil.getLabelFont())
        tabsLayout = layoutTabs(metrics)
        val entry = tabsLayout.firstOrNull { !it.isAdd && it.sheetIndex == selectedIndex } ?: return
        val left = entry.bounds.x
        val right = entry.bounds.x + entry.bounds.width
        offset = when {
            left < 0 -> (offset + left - 2).coerceAtLeast(0)
            right > width -> (offset + right - width + 2).coerceAtLeast(0)
            else -> offset
        }
        offset = offset.coerceAtMost(maxOffset())
        tabsLayout = layoutTabs(metrics)
    }

    /**
     * Scrolls the tab strip for one wheel event; [unitsToScroll] is the raw wheel delta. The
     * wheel rotated TOWARD the user (positive `unitsToScroll` on the Windows JDK convention)
     * scrolls toward the later sheet tabs; away from the user scrolls back. The sign was
     * inverted here on 2026-12 at the user's request - do not flip it back.
     */
    internal fun scrollWheel(unitsToScroll: Int) {
        if (tabsLayout.isEmpty()) return
        offset = (offset + unitsToScroll * 24).coerceIn(0, maxOffset())
        repaint()
    }

    // ------------------------------------------------------------------ inline rename

    private fun installRenameEditor() {
        renameEditor.isVisible = false
        renameEditor.focusTraversalKeysEnabled = false
        renameEditor.addActionListener { commitRename() }
        renameEditor.addFocusListener(object : FocusAdapter() {
            override fun focusLost(event: FocusEvent) {
                if (!committing && renameEditor.isVisible) commitRename()
            }
        })
        renameEditor.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "xls-sheet-rename-cancel")
        renameEditor.actionMap.put("xls-sheet-rename-cancel", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = cancelRename()
        })
        add(renameEditor)
    }

    val isRenaming: Boolean get() = renameEditor.isVisible

    /** Starts the inline rename of the sheet at [index]. A hidden sheet has no tab to edit. */
    fun beginRename(index: Int) {
        if (!editingEnabled) return
        val sheet = sheets.firstOrNull { it.index == index && !it.hidden } ?: return
        val metrics = getFontMetrics(UIUtil.getLabelFont())
        var entry = layoutTabs(metrics).firstOrNull { !it.isAdd && it.sheetIndex == index } ?: return
        cancelRename()
        if (width > 0) {
            val left = entry.bounds.x
            val right = entry.bounds.x + entry.bounds.width
            offset = when {
                left < 0 -> (offset + left - 2).coerceAtLeast(0)
                right > width -> (offset + right - width + 2).coerceAtLeast(0)
                else -> offset
            }.coerceAtMost(maxOffset())
            tabsLayout = layoutTabs(metrics)
            entry = tabsLayout.firstOrNull { !it.isAdd && it.sheetIndex == index } ?: return
        }
        val bounds = entry.bounds
        renamingIndex = index
        renameEditor.text = sheet.name
        renameEditor.font = UIUtil.getLabelFont()
        renameEditor.background = theme.headerSelectionBackground
        renameEditor.foreground = theme.headerSelectionForeground
        renameEditor.caretColor = theme.headerSelectionForeground
        renameEditor.border = BorderFactory.createLineBorder(theme.accent, 1)
        renameEditor.setBounds(
            bounds.x + 1,
            bounds.y + 1,
            maxOf(bounds.width - 2, 1),
            maxOf(bounds.height - 2, 1),
        )
        renameEditor.isVisible = true
        renameEditor.selectAll()
        renameEditor.requestFocusInWindow()
        revalidate()
        repaint()
    }

    /** Applies the typed name. The owner may reject it and keep the editor open. */
    fun commitRename() {
        if (!renameEditor.isVisible) return
        val index = renamingIndex
        val text = renameEditor.text
        committing = true
        val accepted = onRenameCommitted?.invoke(index, text) ?: true
        if (!accepted) {
            committing = false
            renameEditor.requestFocusInWindow()
            return
        }
        hideRenameEditor()
        committing = false
    }

    fun cancelRename() {
        if (!renameEditor.isVisible) {
            renamingIndex = -1
            return
        }
        committing = true
        hideRenameEditor()
        committing = false
    }

    private fun hideRenameEditor() {
        renameEditor.isVisible = false
        renamingIndex = -1
        revalidate()
        repaint()
    }

    /** Test hook: the open inline editor, or null when no rename is in progress. */
    internal fun renameEditorForTests(): JTextField? = renameEditor.takeIf { it.isVisible }

    /** Test hook: bounds of a sheet tab, as the last paint laid them out. */
    internal fun tabBoundsForTests(index: Int): Rectangle? {
        if (tabsLayout.isEmpty()) tabsLayout = layoutTabs(getFontMetrics(UIUtil.getLabelFont()))
        return tabsLayout.firstOrNull { !it.isAdd && it.sheetIndex == index }?.bounds
    }

    /** Test hook: bounds of the trailing "+" tab, or null when it is not shown. */
    internal fun addTabBoundsForTests(): Rectangle? {
        if (tabsLayout.isEmpty()) tabsLayout = layoutTabs(getFontMetrics(UIUtil.getLabelFont()))
        return tabsLayout.firstOrNull { it.isAdd }?.bounds
    }

    /** Test hook: the horizontal scroll offset the strip is currently scrolled to. */
    internal fun offsetForTests(): Int = offset

    private data class TabEntry(
        val sheetIndex: Int,
        val name: String,
        val mark: org.cprime.xlsviewer.model.DiffMark?,
        val tabColor: Int?,
        val bounds: Rectangle,
        val isAdd: Boolean = false,
    )

    private companion object {
        const val JBUI_WIDTH_ESTIMATE = 200

        /** Sentinel index of the trailing "+" tab; no sheet has a negative index. */
        const val ADD_SHEET = -1
    }
}
