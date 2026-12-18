package org.cprime.xlsviewer.merge

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.edit.WorkbookFileWriter
import org.cprime.xlsviewer.editor.WorkbookEditors
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.DiffMark
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.SheetTab
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.NotAnExcelFileException
import org.cprime.xlsviewer.parse.WorkbookDamagedException
import org.cprime.xlsviewer.parse.WorkbookEncryptedException
import org.cprime.xlsviewer.parse.WorkbookParseException
import org.cprime.xlsviewer.parse.XlsLfsPointerException
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.ui.XlsColumnHeader
import org.cprime.xlsviewer.ui.XlsCorner
import org.cprime.xlsviewer.ui.XlsGridComponent
import org.cprime.xlsviewer.ui.XlsHeaderLayout
import org.cprime.xlsviewer.ui.XlsRowHeader
import org.cprime.xlsviewer.ui.XlsSheetTabs
import org.cprime.xlsviewer.ui.XlsTheme
import org.cprime.xlsviewer.ui.XlsToolbarButton
import org.cprime.xlsviewer.ui.cellAddress
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Font
import java.awt.GridLayout
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.ActionEvent
import java.awt.event.MouseEvent
import java.util.Locale
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollBar
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTextArea
import javax.swing.JViewport
import javax.swing.UIManager
import javax.swing.event.ChangeListener

/**
 * Merge preview: three read-only source grids - Base | Ours | Theirs - above the merged result
 * grid, Excel-like sheet tabs with markers for inserted, dropped and changed worksheets, and a
 * conflict counter. It mirrors [org.cprime.xlsviewer.diff.XlsDiffPanel] - loading/error/result
 * cards, a background [Task.Backgroundable], the shared grid/tabs components and the `*ForTests`
 * hooks - but the result is the single interactive pane; the sources only show what each side
 * holds at the aligned positions, so the user can see which value is ours and which is theirs.
 *
 * Conflict resolution (per selection, bulk decisions and conflict navigation) works on the merged
 * model in place; Apply writes the result through [org.cprime.xlsviewer.edit.WorkbookFileWriter]
 * to [MergeInput.outputFile] once every conflict is resolved.
 */
class XlsMergePanel(
    private val project: Project?,
    private val input: MergeInput,
    private val onApplied: () -> Unit,
) : JPanel(BorderLayout()), Disposable {

    private val cards = JPanel(CardLayout())

    /** The single interactive pane: the merged result grid with its headers. */
    private val resultPane = MergePane(XlsViewerBundle.message("merge.result"))

    /**
     * The read-only source panes in layout order: base (three-way only), ours, theirs, result.
     * The base pane exists only when [MergeInput.baseBytes] is set; a two-way merge shows the
     * two sides that actually take part in it.
     */
    private val basePane: MergePane? = input.baseBytes?.let { MergePane(input.baseTitle) }
    private val oursPane = MergePane(input.oursTitle)
    private val theirsPane = MergePane(input.theirsTitle)
    private val allPanes: List<MergePane> = listOfNotNull(basePane, oursPane, theirsPane, resultPane)

    private val tabs = XlsSheetTabs()
    private val sheetCombo = JComboBox<SheetItem>()
    private val conflictsLabel = JBLabel("")
    private val statusLabel = JBLabel("")
    private val totalConflictsLabel = JBLabel("")
    private val allOursButton = XlsToolbarButton(XlsViewerBundle.message("merge.allOurs"))
    private val allTheirsButton = XlsToolbarButton(XlsViewerBundle.message("merge.allTheirs"))
    private val prevButton = createSquareButton("\u2039", XlsViewerBundle.message("merge.prevConflict"))
    private val nextButton = createSquareButton("\u203A", XlsViewerBundle.message("merge.nextConflict"))

    /**
     * The apply action for the hosts (the merge tool and the merge dialog): the toolbar button
     * fires the same action, so both share one enabled state and one write path.
     */
    val applyAction: Action = object : AbstractAction(XlsViewerBundle.message("merge.apply")) {
        override fun actionPerformed(e: ActionEvent?) = apply()
    }.apply { isEnabled = false }

    private val applyButton = XlsToolbarButton().apply { action = applyAction }
    private val errorTitle = JBLabel("")
    private val errorText = JBTextArea()

    private var oursDocument: XlsDocument? = null
    private var theirsDocument: XlsDocument? = null
    private var baseDocument: XlsDocument? = null
    private var merged: MergedWorkbook? = null
    private var failure: Throwable? = null
    private val locale = Locale.getDefault()
    private var sheetIndex = 0
    private var updatingUi = false
    private var disposed = false

    /**
     * Recursion guards for the cross-pane sync, as in the diff panel: [syncingSelection] stops a
     * nested `onSelectionChanged` from bouncing the selection back, [syncingScroll] stops the
     * viewport events of a synced selection or scroll copy from re-mirroring the scroll.
     */
    private var syncingSelection = false
    private var syncingScroll = false

    /** The cross-pane viewport listeners, one per pane, removed again in [dispose]. */
    private val viewportListeners = HashMap<MergePane, ChangeListener>()

    private val LOG = Logger.getInstance(XlsMergePanel::class.java)

    init {
        add(createToolbar(), BorderLayout.NORTH)
        add(createCenter(), BorderLayout.CENTER)
        add(createBottom(), BorderLayout.SOUTH)
        load()
    }

    val preferredFocus: JComponent get() = resultPane.grid

    internal fun isLoadedForTests(): Boolean = merged != null

    /** Labels of the sheet tabs, including the `old → new` form of a renamed worksheet. */
    internal fun sheetLabelsForTests(): List<String> = tabs.sheets.map { it.name }

    /** Unresolved cell conflicts of the whole merge; -1 while the merge has not loaded. */
    internal fun conflictCountForTests(): Int =
        merged?.let { MergeSides.unresolvedConflicts(it) } ?: -1

    /** The failure the loading reported, or null while loading or after a successful load. */
    internal fun failureForTests(): Throwable? = failure

    /** Selects a cell as a user click would, for resolution tests. */
    internal fun selectCellForTests(row: Int, col: Int) = resultPane.selectCell(row, col)

    /** Resolves the unresolved conflicts of the current selection, like the context menu. */
    internal fun resolveSelectionForTests(resolution: MergeDecision) = resolveSelection(resolution)

    /** Resolves every conflict of the workbook, like the bulk toolbar buttons. */
    internal fun resolveAllForTests(resolution: MergeDecision) = resolveAll(resolution)

    /** Navigates to the next (direction > 0) or previous unresolved conflict. */
    internal fun navigateConflictForTests(direction: Int) = navigateConflict(direction)

    /** Displayed text of one grid cell, for resolution tests; null while nothing is shown. */
    internal fun cellTextForTests(row: Int, col: Int): String? = resultPane.grid.sheet?.cell(row, col)?.text

    /** The status bar text as [updateStatus] renders it, for the status-invariant test. */
    internal fun statusTextForTests(): String = statusLabel.text

    /** True only for a three-way merge ([MergeInput.baseBytes] is set). */
    internal fun hasBasePaneForTests(): Boolean = basePane != null

    /**
     * Displayed text of one cell of a pane, for source-pane tests; `null` selects the result
     * pane, and a [MergeSide.BASE] lookup on a two-way merge (no base pane) is null too.
     */
    internal fun paneCellTextForTests(side: MergeSide?, row: Int, col: Int): String? {
        val pane = when (side) {
            null -> resultPane
            MergeSide.BASE -> basePane
            MergeSide.OURS -> oursPane
            MergeSide.THEIRS -> theirsPane
        } ?: return null
        return pane.grid.sheet?.cell(row, col)?.text
    }

    /** Active cell of one pane; `null` selects the result pane; null when the merge is not loaded. */
    internal fun paneActiveCellForTests(side: MergeSide?): Pair<Int, Int>? {
        if (merged == null) return null
        return paneOf(side)?.activeCell()
    }

    /** Selects a cell in one pane, like a user click (triggers the cross-pane sync). */
    internal fun selectPaneCellForTests(side: MergeSide?, row: Int, col: Int) {
        paneOf(side)?.selectCell(row, col)
    }

    /** Viewport view position of one pane, for the scroll-sync test. */
    internal fun paneViewPositionForTests(side: MergeSide?): Point? =
        paneOf(side)?.let { Point(it.scroll.viewport.viewPosition) }

    /**
     * One scroll bar of one pane ([vertical] picks the orientation), for the end-of-sheet test:
     * dragging it to its maximum is what the user does to reach the last row or column.
     */
    internal fun paneScrollBarForTests(side: MergeSide?, vertical: Boolean): JScrollBar? =
        paneOf(side)?.scroll?.let { if (vertical) it.verticalScrollBar else it.horizontalScrollBar }

    /** The grid of one pane, for the sync-loop test; null only for a BASE lookup on two-way. */
    internal fun paneGridForTests(side: MergeSide?): XlsGridComponent? = paneOf(side)?.grid

    /**
     * Pane bounds after laying the panel out at [width] x [height], for the narrow-layout test.
     * The bounds are relative to this panel (the ancestors' offsets summed), so panes nested at
     * different levels - the sources row inside the split's top component, the result inside the
     * split's bottom one - compare in one coordinate system. The key [MergeSide.BASE] is absent
     * on a two-way merge; the null key is the result pane.
     */
    internal fun paneBoundsForTests(width: Int, height: Int): Map<MergeSide?, Rectangle> {
        size = Dimension(width, height)
        fun layoutTree(component: Component) {
            if (component is Container) {
                component.doLayout()
                for (child in component.components) layoutTree(child)
            }
        }
        layoutTree(this)
        val bounds = LinkedHashMap<MergeSide?, Rectangle>()
        bounds[null] = boundsRelativeToPanel(resultPane.component)
        basePane?.let { bounds[MergeSide.BASE] = boundsRelativeToPanel(it.component) }
        bounds[MergeSide.OURS] = boundsRelativeToPanel(oursPane.component)
        bounds[MergeSide.THEIRS] = boundsRelativeToPanel(theirsPane.component)
        return bounds
    }

    /** Bounds of [component] relative to this panel: the x/y offsets of all its ancestors summed. */
    private fun boundsRelativeToPanel(component: JComponent): Rectangle {
        var x = 0
        var y = 0
        var current: Container? = component
        while (current != null && current !== this) {
            x += current.x
            y += current.y
            current = current.parent
        }
        return Rectangle(x, y, component.width, component.height)
    }

    private fun paneOf(side: MergeSide?): MergePane? = when (side) {
        null -> resultPane
        MergeSide.BASE -> basePane
        MergeSide.OURS -> oursPane
        MergeSide.THEIRS -> theirsPane
    }

    // ------------------------------------------------------------------ UI

    private fun createToolbar(): JComponent {
        val panel = JPanel(XlsHeaderLayout(leftCount = 3))
        panel.border = JBUI.Borders.empty(4, 6)

        panel.add(JBLabel(XlsViewerBundle.message("diff.sheet")))
        sheetCombo.isFocusable = false
        sheetCombo.preferredSize = Dimension(JBUI.scale(240), sheetCombo.preferredSize.height)
        sheetCombo.addActionListener {
            if (updatingUi) return@addActionListener
            val item = sheetCombo.selectedItem as? SheetItem ?: return@addActionListener
            applySheet(item.index)
        }
        panel.add(sheetCombo)
        panel.add(conflictsLabel)

        // Bulk decisions apply to the whole workbook; the navigation buttons walk the unresolved
        // conflicts of the current sheet and are enabled only while it holds some. Apply writes
        // the result and stays disabled until every conflict is resolved.
        allOursButton.addActionListener { resolveAll(MergeDecision.OURS) }
        allTheirsButton.addActionListener { resolveAll(MergeDecision.THEIRS) }
        prevButton.addActionListener { navigateConflict(-1) }
        nextButton.addActionListener { navigateConflict(1) }
        panel.add(allOursButton)
        panel.add(allTheirsButton)
        panel.add(prevButton)
        panel.add(nextButton)
        panel.add(applyButton)
        return panel
    }

    private fun createSquareButton(text: String, tooltip: String): XlsToolbarButton {
        val button = XlsToolbarButton(text, square = true)
        button.margin = JBUI.emptyInsets()
        val size = JBUI.scale(25)
        button.preferredSize = Dimension(size, size)
        button.toolTipText = tooltip
        return button
    }

    private fun createCenter(): JComponent {
        // The sources sit above the result in one row: Base | Ours | Theirs for a three-way
        // merge, Ours | Theirs for a two-way one (no base pane is created at all).
        val sourcesRow = JPanel(GridLayout(1, if (basePane == null) 2 else 3))
        basePane?.let { sourcesRow.add(it.component) }
        sourcesRow.add(oursPane.component)
        sourcesRow.add(theirsPane.component)

        val split = JSplitPane(JSplitPane.VERTICAL_SPLIT, sourcesRow, resultPane.component)
        split.resizeWeight = 0.45
        split.dividerSize = JBUI.scale(6)
        split.border = JBUI.Borders.empty()
        split.setDividerLocation(0.45)
        // Zero minimums so the divider stays draggable on narrow windows.
        split.minimumSize = Dimension(0, 0)
        sourcesRow.minimumSize = Dimension(0, 0)
        resultPane.component.minimumSize = Dimension(0, 0)

        val mergeCard = JPanel(BorderLayout())
        mergeCard.add(split, BorderLayout.CENTER)
        mergeCard.add(createStatusBar(), BorderLayout.SOUTH)

        cards.add(createLoadingCard(), CARD_LOADING)
        cards.add(createErrorCard(), CARD_ERROR)
        cards.add(mergeCard, CARD_MERGE)
        showCard(CARD_LOADING)

        // The merge preview is read-only, like the diff: no cell editing and no spare tail.
        for (pane in allPanes) {
            pane.grid.editingEnabled = false
            // Every pane feeds its active cell to the others and refreshes the status line; the
            // status always shows the result's selection, which a source click reaches through
            // the sync below. Only the outer event refreshes the status (a nested callback runs
            // while the sync guard is up and would read a half-synced result), once the sync
            // has landed.
            pane.grid.onSelectionChanged = { syncFrom(pane); if (!syncingSelection) updateStatus() }
        }
        resultPane.grid.onPopup = { _, _, event -> showMergeMenu(event) }
        // The sources answer to no context menu; mouse selection stays available on them.
        for (pane in listOfNotNull(basePane, oursPane, theirsPane)) {
            pane.grid.onPopup = null
        }
        // Free scrolling mirrors across the panes: each viewport copies its position to the
        // others unless a sync is already running (the headers stay in step per pane).
        for (pane in allPanes) {
            val listener = viewportListener(pane)
            viewportListeners[pane] = listener
            pane.scroll.viewport.addChangeListener(listener)
        }
        return cards
    }

    private fun createStatusBar(): JComponent {
        val panel = JPanel(BorderLayout())
        val borderColor = UIManager.getColor("Borders.color") ?: JBColor.GRAY
        panel.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, borderColor),
            JBUI.Borders.empty(3, 8),
        )
        panel.add(statusLabel, BorderLayout.WEST)
        panel.add(totalConflictsLabel, BorderLayout.EAST)
        return panel
    }

    private fun createBottom(): JComponent {
        tabs.onSelect = { index -> applySheet(index) }
        // The merge preview is not editable: no "+" tab and no inline renaming here.
        tabs.editingEnabled = false
        tabs.theme = XlsTheme.current(originalColors = false)
        return tabs
    }

    private fun createLoadingCard(): JComponent {
        val panel = JPanel(BorderLayout())
        val box = JPanel()
        box.layout = BoxLayout(box, BoxLayout.Y_AXIS)
        val label = JBLabel(XlsViewerBundle.message("merge.loading"))
        label.alignmentX = Component.CENTER_ALIGNMENT
        box.add(label)
        panel.add(box, BorderLayout.CENTER)
        return panel
    }

    private fun createErrorCard(): JComponent {
        errorTitle.font = errorTitle.font.deriveFont(Font.BOLD, errorTitle.font.size2D + 2f)
        errorText.isEditable = false
        errorText.isOpaque = false
        errorText.lineWrap = true
        errorText.wrapStyleWord = true
        errorText.border = null

        val panel = JPanel(BorderLayout(0, 12))
        panel.border = JBUI.Borders.empty(28)
        panel.add(errorTitle, BorderLayout.NORTH)
        panel.add(errorText, BorderLayout.CENTER)
        return panel
    }

    private fun showCard(name: String) {
        (cards.layout as CardLayout).show(cards, name)
    }

    // ------------------------------------------------------------------ loading

    private fun load() {
        object : Task.Backgroundable(project, XlsViewerBundle.message("merge.loading"), true) {
            private var ours: XlsDocument? = null
            private var theirs: XlsDocument? = null
            private var base: XlsDocument? = null
            private var result: MergedWorkbook? = null
            private var error: Throwable? = null

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                try {
                    val oursDoc = WorkbookParser.open(input.oursBytes, locale)
                    val theirsDoc = WorkbookParser.open(input.theirsBytes, locale)
                    val baseDoc = input.baseBytes?.let { WorkbookParser.open(it, locale) }
                    result = MergeEngine.merge(baseDoc, oursDoc, theirsDoc)
                    ours = oursDoc
                    theirs = theirsDoc
                    base = baseDoc
                } catch (throwable: Throwable) {
                    error = throwable
                }
            }

            override fun onSuccess() {
                if (disposed) return
                val error = error
                if (error != null) {
                    showError(error)
                    return
                }
                onLoaded(ours!!, theirs!!, base, result!!)
            }
        }.queue()
    }

    private fun onLoaded(
        ours: XlsDocument,
        theirs: XlsDocument,
        base: XlsDocument?,
        merged: MergedWorkbook,
    ) {
        // A workbook without a single sheet is readable but has nothing to preview: show the same
        // error the editor shows instead of coercing a sheet index into an empty range.
        if (merged.sheets.isEmpty()) {
            showError(WorkbookParseException(XlsViewerBundle.message("error.empty")))
            return
        }
        oursDocument = ours
        theirsDocument = theirs
        baseDocument = base
        this.merged = merged
        failure = null
        populateTabs(merged)
        applySheet(sheetIndex.coerceIn(0, merged.sheets.size - 1))
        showCard(CARD_MERGE)
    }

    private fun showError(throwable: Throwable) {
        failure = throwable
        val title = when (throwable) {
            is XlsLfsPointerException -> XlsViewerBundle.message("error.lfs.title")
            is WorkbookEncryptedException -> XlsViewerBundle.message("error.encrypted.title")
            is WorkbookDamagedException -> XlsViewerBundle.message("error.damaged.title")
            is NotAnExcelFileException -> XlsViewerBundle.message("error.notExcel.title")
            else -> XlsViewerBundle.message("error.generic.title")
        }
        val text = when (throwable) {
            is XlsLfsPointerException -> XlsViewerBundle.message(
                "error.lfs.text",
                throwable.oid ?: "?",
                throwable.size?.toString() ?: "?",
            )

            is WorkbookEncryptedException -> XlsViewerBundle.message("error.encrypted.text")
            is WorkbookDamagedException -> XlsViewerBundle.message("error.damaged.text")
            is NotAnExcelFileException -> XlsViewerBundle.message("error.notExcel.text")
            is WorkbookParseException -> throwable.message ?: XlsViewerBundle.message("error.generic.text")
            else -> throwable.message ?: throwable.javaClass.simpleName
        }
        LOG.warn("XLS merge error: ${throwable.message}", throwable)
        errorTitle.text = title
        errorText.text = text
        errorText.caretPosition = 0
        showCard(CARD_ERROR)
    }

    // ------------------------------------------------------------------ display

    private fun populateTabs(merged: MergedWorkbook) {
        updatingUi = true
        sheetCombo.removeAllItems()
        val tabList = ArrayList<SheetTab>(merged.sheets.size)
        for ((index, sheet) in merged.sheets.withIndex()) {
            val label = sheetLabel(sheet)
            val mark = sheetMark(sheet)
            tabList += SheetTab(index, label, hidden = false, mark = mark)
            sheetCombo.addItem(SheetItem(index, label, mark))
        }
        tabs.sheets = tabList
        updatingUi = false
    }

    /** `old → new` for a renamed worksheet, the sheet name otherwise. */
    private fun sheetLabel(sheet: MergedSheet): String =
        if (sheet.key != sheet.name) {
            XlsViewerBundle.message("diff.sheet.rename", sheet.key, sheet.name)
        } else {
            sheet.name
        }

    private fun sheetMark(sheet: MergedSheet): DiffMark? = when {
        sheet.isInserted -> DiffMark.ADDED
        sheet.isDropped -> DiffMark.DELETED
        sheet.cells.isNotEmpty() -> DiffMark.CHANGED
        else -> null
    }

    private fun applySheet(index: Int) {
        val merged = merged ?: return
        val sheet = merged.sheets.getOrNull(index) ?: return
        val ours = oursDocument ?: return
        val theirs = theirsDocument ?: return
        sheetIndex = index
        val theme = XlsTheme.current(originalColors = false)
        resultPane.setModel(MergeSides.build(sheet, ours, theirs), ours.date1904, theme)
        // Each source shows its own side at the aligned positions, in its own date system.
        basePane?.let { pane ->
            val base = baseDocument
            pane.setModel(
                MergeSides.buildSide(sheet, MergeSide.BASE, ours, theirs, base),
                base?.date1904 ?: false,
                theme,
            )
        }
        oursPane.setModel(
            MergeSides.buildSide(sheet, MergeSide.OURS, ours, theirs, baseDocument),
            ours.date1904,
            theme,
        )
        theirsPane.setModel(
            MergeSides.buildSide(sheet, MergeSide.THEIRS, ours, theirs, baseDocument),
            theirs.date1904,
            theme,
        )
        tabs.theme = theme
        refreshViews()
        // Defensive: a (re)shown sheet starts every pane at the result's scroll position.
        copyViewPosition(resultPane)
        tabs.selectedIndex = index
        updatingUi = true
        for (itemIndex in 0 until sheetCombo.itemCount) {
            if (sheetCombo.getItemAt(itemIndex).index == index) {
                sheetCombo.selectedIndex = itemIndex
                break
            }
        }
        updatingUi = false
        updateStatus()
        updateConflictLabels()
        updateNavButtons()
    }

    /**
     * After replacing the sheet model the headers and the corner must be revalidated (their
     * preferred size follows the grid) and repainted explicitly, as in the diff panel.
     */
    private fun refreshViews() {
        for (pane in allPanes) pane.refreshView()
        tabs.repaint()
    }

    // ------------------------------------------------------------------ selection/scroll sync

    /**
     * Mirrors [origin]'s active cell to every other pane and copies its view position, the way
     * the diff panel keeps its two sides in step. The two flags break the recursion: a nested
     * `onSelectionChanged` from a [MergePane.selectCell] sees [syncingSelection] and returns, and
     * the viewport events of the synced selection and of the scroll copies see [syncingScroll].
     * All panes share one geometry, so the coordinates are valid everywhere.
     */
    private fun syncFrom(origin: MergePane) {
        if (syncingSelection || merged == null) return
        val (row, col) = origin.activeCell()
        val previousSelection = syncingSelection
        val previousScroll = syncingScroll
        syncingSelection = true
        syncingScroll = true
        try {
            for (pane in allPanes) {
                if (pane !== origin) pane.selectCell(row, col)
            }
            copyViewPosition(origin)
        } finally {
            syncingSelection = previousSelection
            syncingScroll = previousScroll
        }
    }

    /**
     * Copies [origin]'s viewport view position to every other pane under [syncingScroll], so the
     * copies do not bounce back through the viewport listeners.
     *
     * The panes share one sheet geometry but not one viewport size: the sources row takes about
     * 45 % of the split height and a third of its width, so its scrollable range is longer than
     * the result's. Copying raw pixels left the sources short of their end - the result sat at its
     * own bottom while a source still had a few rows (and most of its width) of empty space under
     * the last cell, and the wheel could go no further because the result was already at its
     * maximum. So the middle of the sheet keeps the offset pixel by pixel, while the ends line up
     * with the ends of each pane.
     */
    private fun copyViewPosition(origin: MergePane) {
        val originViewport = origin.scroll.viewport
        val position = originViewport.viewPosition
        val originMax = maxViewPosition(originViewport)
        // Restore the previous flag instead of clearing it: a sync in progress ([syncFrom] keeps
        // [syncingScroll] up) must survive this copy.
        val previousScroll = syncingScroll
        syncingScroll = true
        try {
            for (pane in allPanes) {
                if (pane === origin) continue
                val viewport = pane.scroll.viewport
                val max = maxViewPosition(viewport)
                viewport.viewPosition = Point(
                    syncedAxis(position.x, originMax.x, max.x),
                    syncedAxis(position.y, originMax.y, max.y),
                )
            }
        } finally {
            syncingScroll = previousScroll
        }
    }

    /**
     * One axis of the shared scroll offset: the origin's pixels in the middle of the sheet, the
     * follower's own end when the origin sits at its end, and 0 at the start. A pane whose view
     * does not scroll at all on this axis stays at 0.
     */
    private fun syncedAxis(origin: Int, originMax: Int, targetMax: Int): Int = when {
        origin <= 0 -> 0
        origin >= originMax -> targetMax
        else -> minOf(origin, targetMax)
    }

    /** The furthest view position of [viewport]: the view size beyond the visible extent. */
    private fun maxViewPosition(viewport: JViewport): Point = Point(
        maxOf(0, viewport.viewSize.width - viewport.extentSize.width),
        maxOf(0, viewport.viewSize.height - viewport.extentSize.height),
    )

    /** A user scroll of [pane] mirrors to the others; a sync in progress is left alone. */
    private fun viewportListener(pane: MergePane): ChangeListener = ChangeListener {
        if (syncingScroll) return@ChangeListener
        copyViewPosition(pane)
    }

    private fun updateStatus() {
        val (row, col) = resultPane.activeCell()
        val value = shorten(resultPane.grid.activeCellModel()?.text)
        statusLabel.text = "${cellAddress(row, col)}   ${XlsViewerBundle.message("merge.result")}: $value"
    }

    private fun updateConflictLabels() {
        val merged = merged ?: return
        val sheet = merged.sheets.getOrNull(sheetIndex)
        val sheetConflicts = sheet?.cells?.values?.count { it.isConflict && !it.isResolved } ?: 0
        conflictsLabel.text = conflictText(sheetConflicts)
        totalConflictsLabel.text = conflictText(MergeSides.unresolvedConflicts(merged))
        updateApplyButton()
    }

    /**
     * Apply is offered only for a complete result: the merge is loaded and every conflict is
     * resolved. A preview-only merge (no [MergeInput.outputFile]) never writes.
     */
    private fun canApply(): Boolean {
        val merged = merged ?: return false
        val file = input.outputFile ?: return false
        return MergeSides.unresolvedConflicts(merged) == 0 && file.isValid
    }

    private fun updateApplyButton() {
        applyAction.isEnabled = canApply()
    }

    private fun conflictText(count: Int): String =
        if (count > 0) XlsViewerBundle.message("merge.conflicts.left", count)
        else XlsViewerBundle.message("merge.noConflicts")

    // ------------------------------------------------------------------ conflict resolution

    /**
     * Context menu of the grid body: take the ours or the theirs value. Both items act on every
     * unresolved conflict of the current selection (a cell or a block) and stay disabled when the
     * selection holds none.
     */
    private fun showMergeMenu(event: MouseEvent) {
        val sheet = merged?.sheets?.getOrNull(sheetIndex) ?: return
        val enabled = selectionHasUnresolved(sheet)
        val menu = JPopupMenu()
        val oursItem = JMenuItem(XlsViewerBundle.message("merge.resolve.ours"))
        oursItem.isEnabled = enabled
        oursItem.addActionListener { resolveSelection(MergeDecision.OURS) }
        menu.add(oursItem)
        val theirsItem = JMenuItem(XlsViewerBundle.message("merge.resolve.theirs"))
        theirsItem.isEnabled = enabled
        theirsItem.addActionListener { resolveSelection(MergeDecision.THEIRS) }
        menu.add(theirsItem)
        menu.show(event.component, event.x, event.y)
    }

    /** True when the current grid selection covers at least one unresolved conflict. */
    private fun selectionHasUnresolved(sheet: MergedSheet): Boolean {
        val selection = resultPane.grid.selection
        for ((key, decision) in sheet.cells) {
            if (!decision.isConflict || decision.isResolved) continue
            val rowPos = (key ushr 32).toInt()
            val colPos = (key and 0xFFFF_FFFFL).toInt()
            if (rowPos in selection.startRow..selection.endRow &&
                colPos in selection.startCol..selection.endCol
            ) {
                return true
            }
        }
        return false
    }

    /** Applies [resolution] to every unresolved conflict inside the current selection. */
    private fun resolveSelection(resolution: MergeDecision) {
        val merged = merged ?: return
        val sheet = merged.sheets.getOrNull(sheetIndex) ?: return
        val selection = resultPane.grid.selection
        var changed = false
        for ((key, decision) in sheet.cells) {
            if (!decision.isConflict || decision.isResolved) continue
            val rowPos = (key ushr 32).toInt()
            val colPos = (key and 0xFFFF_FFFFL).toInt()
            if (rowPos !in selection.startRow..selection.endRow) continue
            if (colPos !in selection.startCol..selection.endCol) continue
            decision.resolution = resolution
            changed = true
        }
        if (!changed) return
        refreshSheet()
        updateConflictLabels()
        updateNavButtons()
    }

    /**
     * Applies [resolution] to every unresolved conflict of the whole workbook: the toolbar
     * buttons are a bulk decision and are not tied to the current sheet.
     */
    private fun resolveAll(resolution: MergeDecision) {
        val merged = merged ?: return
        var changed = false
        for (sheet in merged.sheets) {
            for (decision in sheet.cells.values) {
                if (decision.isConflict && !decision.isResolved) {
                    decision.resolution = resolution
                    changed = true
                }
            }
        }
        if (!changed) return
        refreshSheet()
        updateConflictLabels()
        updateNavButtons()
    }

    /**
     * Rebuilds the current sheet model after a resolution. [XlsGridComponent.updateSheet] keeps
     * the active cell, the selection and the scroll position, so the user stays where they were.
     */
    private fun refreshSheet() {
        val merged = merged ?: return
        val sheet = merged.sheets.getOrNull(sheetIndex) ?: return
        val ours = oursDocument ?: return
        val theirs = theirsDocument ?: return
        resultPane.updateModel(MergeSides.build(sheet, ours, theirs))
    }

    /** Moves the selection to the next (or previous) unresolved conflict of the current sheet. */
    private fun navigateConflict(direction: Int) {
        val merged = merged ?: return
        val sheet = merged.sheets.getOrNull(sheetIndex) ?: return
        val anchors = MergeSides.unresolvedConflictAnchors(sheet)
        if (anchors.isEmpty()) return
        val (row, col) = resultPane.activeCell()
        val current = CellRange.keyOf(row, col)
        val target = if (direction >= 0) {
            anchors.firstOrNull { it > current } ?: anchors.first()
        } else {
            anchors.lastOrNull { it < current } ?: anchors.last()
        }
        resultPane.selectCell((target ushr 32).toInt(), (target and 0xFFFF_FFFFL).toInt())
    }

    /** The navigation buttons are enabled only while the current sheet holds a conflict. */
    private fun updateNavButtons() {
        val sheet = merged?.sheets?.getOrNull(sheetIndex)
        val hasConflicts = sheet != null && MergeSides.unresolvedConflictAnchors(sheet).isNotEmpty()
        prevButton.isEnabled = hasConflicts
        nextButton.isEnabled = hasConflicts
    }

    // ------------------------------------------------------------------ apply

    /**
     * Confirms the overwrite and writes the merged result in the background, mirroring the diff
     * revert: the journal is replayed over the ours bytes, the result is validated before
     * anything touches the file and the write goes through [WorkbookFileWriter].
     */
    private fun apply() {
        val merged = merged ?: return
        val ours = oursDocument ?: return
        val theirs = theirsDocument ?: return
        val file = input.outputFile ?: return
        if (MergeSides.unresolvedConflicts(merged) > 0) return
        // The viewer and the merge never fight over the file: an editor holding unsaved changes
        // would lose them to a merge computed without them, so refuse before confirming, exactly
        // like the diff revert does.
        if (openEditorHasUnsavedChanges(file)) {
            Messages.showErrorDialog(
                project,
                XlsViewerBundle.message("merge.apply.modifiedEditor"),
                XlsViewerBundle.message("merge.apply.failed"),
            )
            return
        }
        val choice = Messages.showOkCancelDialog(
            project,
            XlsViewerBundle.message("merge.apply.confirm", file.name),
            XlsViewerBundle.message("merge.apply.confirm.title"),
            XlsViewerBundle.message("merge.apply"),
            XlsViewerBundle.message("edit.cancel"),
            Messages.getWarningIcon(),
        )
        if (choice != Messages.OK) return
        object : Task.Backgroundable(project, XlsViewerBundle.message("edit.save.title"), false) {
            private var bytes: ByteArray? = null
            private var failure: Throwable? = null
            private var changedOnDisk = false

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                try {
                    if (stampOf(file) != input.stamp) {
                        changedOnDisk = true
                        return
                    }
                    indicator.text = XlsViewerBundle.message("edit.rendering")
                    val rendered = MergeWriter.render(input.oursBytes, merged, ours, theirs, locale)
                    indicator.text = XlsViewerBundle.message("edit.parsing")
                    WorkbookParser.open(rendered, locale)
                    bytes = rendered
                } catch (canceled: ProcessCanceledException) {
                    throw canceled
                } catch (throwable: Throwable) {
                    failure = throwable
                }
            }

            override fun onSuccess() {
                if (disposed) return
                if (changedOnDisk || (bytes != null && stampOf(file) != input.stamp)) {
                    Messages.showErrorDialog(
                        project,
                        XlsViewerBundle.message("merge.apply.fileChanged"),
                        XlsViewerBundle.message("merge.apply.failed"),
                    )
                    return
                }
                val rendered = bytes
                if (rendered == null) {
                    showApplyError(failure)
                    return
                }
                commitApply(file, rendered)
            }

            override fun onThrowable(error: Throwable) {
                if (!disposed) showApplyError(error)
            }
        }.queue()
    }

    /** Writes the rendered bytes; the panel is the write origin and ignores its own notification. */
    private fun commitApply(file: VirtualFile, bytes: ByteArray) {
        when (val result = WorkbookFileWriter.write(file, bytes, this)) {
            WorkbookFileWriter.Result.Ok -> onApplied()

            WorkbookFileWriter.Result.Locked -> Messages.showErrorDialog(
                project,
                XlsViewerBundle.message("edit.save.locked.text"),
                XlsViewerBundle.message("edit.save.locked.title"),
            )

            is WorkbookFileWriter.Result.Failed -> showApplyError(result.error)
        }
    }

    private fun showApplyError(error: Throwable?) {
        LOG.warn("XLS merge apply failed", error)
        val text = error?.message ?: error?.javaClass?.simpleName
            ?: XlsViewerBundle.message("edit.error.unknown")
        Messages.showErrorDialog(project, text, XlsViewerBundle.message("merge.apply.failed"))
    }

    /**
     * Mirrors the diff's `commitOpenEditorEdits`: commits the pending cell edits of every open
     * workbook editor of [file], then reports whether one still holds unsaved changes. The merge
     * must not write over an editor that has not saved its journal, so a true here refuses Apply
     * before anything is rendered or written.
     */
    private fun openEditorHasUnsavedChanges(file: VirtualFile): Boolean {
        val editors = WorkbookEditors.all(file)
        editors.forEach { it.commitPendingEdit() }
        return editors.any { it.isModified() || it.hasPendingEdit }
    }

    private fun stampOf(file: VirtualFile): Long =
        ApplicationManager.getApplication().runReadAction(Computable { file.modificationStamp })

    /**
     * Synchronous apply used by tests: no confirmation and no background task, the same guards as
     * [apply] - no unresolved conflicts, no open editor with unsaved changes, the file unchanged
     * since the merge was opened, the rendered result validated - and the same [onApplied] callback
     * on a successful write. Returns true when the file was written.
     */
    internal fun applyForTests(): Boolean {
        val merged = merged ?: return false
        val ours = oursDocument ?: return false
        val theirs = theirsDocument ?: return false
        val file = input.outputFile ?: return false
        if (MergeSides.unresolvedConflicts(merged) > 0) return false
        if (openEditorHasUnsavedChanges(file)) return false
        if (stampOf(file) != input.stamp) return false
        val rendered = MergeWriter.render(input.oursBytes, merged, ours, theirs, locale)
        WorkbookParser.open(rendered, locale)
        val written = WorkbookFileWriter.write(file, rendered, this) == WorkbookFileWriter.Result.Ok
        if (written) onApplied()
        return written
    }

    private fun shorten(text: String?): String {
        val value = (text ?: "").replace('\n', ' ')
        return if (value.length > 80) value.take(77) + "\u2026" else value
    }

    override fun dispose() {
        disposed = true
        for (pane in allPanes) {
            pane.grid.onSelectionChanged = null
            pane.grid.onPopup = null
            pane.dispose()
        }
        for ((pane, listener) in viewportListeners) {
            pane.scroll.viewport.removeChangeListener(listener)
        }
        viewportListeners.clear()
        tabs.onSelect = null
    }

    /**
     * One grid with its owner-drawn headers: the whole wiring of a single pane, so the three-way
     * layout can hold several of them the way [org.cprime.xlsviewer.diff.XlsDiffPanel] holds its
     * two sides. [title] is the bold heading above the grid, as in the diff; a pane without one
     * shows the bare grid.
     */
    private inner class MergePane(val title: String? = null) {
        val grid = XlsGridComponent()
        private val rowHeader = XlsRowHeader(grid)
        private val columnHeader = XlsColumnHeader(grid)
        private val corner = XlsCorner(grid)
        val scroll = JBScrollPane(grid)
        private val headerSync = ChangeListener { syncHeaders() }

        init {
            // Whole-row/column header selection is deliberately off in the merge: the four panes
            // resolve per cell and mirror one another, which is a separate design.
            grid.headerSelectionEnabled = false
            scroll.setRowHeaderView(rowHeader)
            scroll.setColumnHeaderView(columnHeader)
            scroll.setCorner(JScrollPane.UPPER_LEFT_CORNER, corner)
            scroll.border = JBUI.Borders.empty()
            scroll.viewport.addChangeListener(headerSync)
        }

        /** What goes into the card: the bold title with the grid below it, or the bare grid. */
        val component: JComponent = title?.let { heading ->
            val label = JBLabel(heading)
            label.border = JBUI.Borders.empty(3, 8)
            label.font = label.font.deriveFont(Font.BOLD)
            JPanel(BorderLayout()).apply {
                add(label, BorderLayout.NORTH)
                add(scroll, BorderLayout.CENTER)
            }
        } ?: scroll

        /** Replaces the sheet model, the date system and the theme, as `applySheet` does. */
        fun setModel(model: SheetModel, date1904: Boolean, theme: XlsTheme) {
            grid.setSheet(model, ZOOM)
            grid.date1904 = date1904
            grid.setTheme(theme)
        }

        /**
         * Replaces the model in place after a resolution: [XlsGridComponent.updateSheet] keeps the
         * active cell, the selection and the scroll position, so the user stays where they were.
         */
        fun updateModel(model: SheetModel) = grid.updateSheet(model)

        fun selectCell(row: Int, col: Int) = grid.selectCell(row, col)

        /** The active cell of the grid, for the status line and the conflict navigation. */
        fun activeCell(): Pair<Int, Int> = grid.activeRow to grid.activeCol

        /** Revalidates and repaints the headers and corner after a model replacement. */
        fun refreshView() {
            scroll.revalidate()
            for (header in listOf(rowHeader, columnHeader, corner)) {
                header.revalidate()
                header.repaint()
            }
        }

        /** Keeps the owner-drawn row/column headers in step with the grid viewport. */
        private fun syncHeaders() {
            val position = scroll.viewport.viewPosition
            scroll.rowHeader?.viewPosition = Point(0, position.y)
            scroll.columnHeader?.viewPosition = Point(position.x, 0)
        }

        fun dispose() {
            scroll.viewport.removeChangeListener(headerSync)
        }
    }

    private data class SheetItem(val index: Int, val name: String, val mark: DiffMark?) {
        override fun toString(): String {
            val escaped = name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            val mark = mark ?: return escaped
            val color = when (mark) {
                DiffMark.CHANGED -> "#D89E00"
                DiffMark.ADDED -> "#2C9A48"
                DiffMark.DELETED -> "#C93B3B"
            }
            return "<html>$escaped&nbsp;<font color='$color'>\u25CF</font></html>"
        }
    }

    private companion object {
        const val CARD_LOADING = "loading"
        const val CARD_ERROR = "error"
        const val CARD_MERGE = "merge"
        const val ZOOM = 1f
    }
}