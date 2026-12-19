package org.cprime.xlsviewer.diff

import com.intellij.diff.contents.DiffContent
import com.intellij.diff.contents.FileContent
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.edit.FileContentWatcher
import org.cprime.xlsviewer.edit.WorkbookFileWriter
import org.cprime.xlsviewer.edit.WorkbookWriteNotifier
import org.cprime.xlsviewer.edit.WorkbookWriter
import org.cprime.xlsviewer.editor.WorkbookEditors
import org.cprime.xlsviewer.editor.XlsFileEditor
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.DiffMark
import org.cprime.xlsviewer.model.SheetTab
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.LfsPointer
import org.cprime.xlsviewer.parse.NotAnExcelFileException
import org.cprime.xlsviewer.parse.WorkbookDamagedException
import org.cprime.xlsviewer.parse.WorkbookEncryptedException
import org.cprime.xlsviewer.parse.XlsLfsPointerException
import org.cprime.xlsviewer.parse.WorkbookParseException
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.ui.XlsColumnHeader
import org.cprime.xlsviewer.ui.XlsCorner
import org.cprime.xlsviewer.ui.XlsGridComponent
import org.cprime.xlsviewer.ui.XlsHeaderLayout
import org.cprime.xlsviewer.ui.XlsNavPad
import org.cprime.xlsviewer.ui.XlsRowHeader
import org.cprime.xlsviewer.ui.XlsSheetTabs
import org.cprime.xlsviewer.ui.XlsTheme
import org.cprime.xlsviewer.ui.XlsToolbarButton
import org.cprime.xlsviewer.ui.cellAddress
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Point
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.util.Locale
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.KeyStroke
import javax.swing.Timer
import javax.swing.UIManager
import javax.swing.event.ChangeListener
import kotlin.math.roundToInt

/**
 * Side-by-side XLS diff: two aligned grids, diff markers on rows/columns/cells and
 * Excel-like sheet tabs with markers for added/removed/modified worksheets.
 */
class XlsDiffPanel(
    private val project: Project?,
    private val leftContent: DiffContent,
    private val rightContent: DiffContent,
    private val leftTitle: String,
    private val rightTitle: String,
) : JPanel(BorderLayout()), Disposable {

    private val cards = JPanel(CardLayout())

    private val leftGrid = XlsGridComponent()
    private val rightGrid = XlsGridComponent()
    private val leftRowHeader = XlsRowHeader(leftGrid)
    private val leftColumnHeader = XlsColumnHeader(leftGrid)
    private val leftCorner = XlsCorner(leftGrid)
    private val rightRowHeader = XlsRowHeader(rightGrid)
    private val rightColumnHeader = XlsColumnHeader(rightGrid)
    private val rightCorner = XlsCorner(rightGrid)
    private val leftScroll = JBScrollPane(leftGrid)
    private val rightScroll = JBScrollPane(rightGrid)

    private val tabs = XlsSheetTabs()
    private val sheetCombo = JComboBox<SheetItem>()
    private val onlyDiffsToggle = JCheckBox(XlsViewerBundle.message("diff.onlyDiffs"))
    private val contextCombo = JComboBox(arrayOf(0, 1, 2, 3))
    private val emptyChangesToggle = JCheckBox(XlsViewerBundle.message("diff.showEmptyChanges"))
    private val statsLabel = JBLabel("")
    private val statusLabel = JBLabel("")
    private val zoomLabel = JBLabel("100%")
    private val errorTitle = JBLabel("")
    private val errorText = JBTextArea()
    private val copyCommandButton = JButton(XlsViewerBundle.message("error.lfs.copy"))
    private val openWorkingCopyButton = JButton(XlsViewerBundle.message("diff.openWorkingCopy"))
    private var workingCopyFile: VirtualFile? = null
    private var failureSide = SIDE_NONE
    private val loadingHint = JBLabel("")
    private var slowHintTimer: Timer? = null

    private var leftDocument: XlsDocument? = null
    private var rightDocument: XlsDocument? = null
    private var workbookDiff: WorkbookDiff? = null
    /** Diff per "show empty changes" mode; the comparison itself is deterministic. */
    private val diffCache = HashMap<Boolean, WorkbookDiff>()
    /** Modification stamps of the files read for the current diff, used to detect external edits. */
    private var leftStamp = -1L
    private var rightStamp = -1L
    private var reverting = false
    private val locale = Locale.getDefault()
    private var sheetIndex = 0
    /** Top-left corner of every change block of the current sheet, sorted in reading order. */
    private var changeBlocks = LongArray(0)
    private var onlyDiffs = XlsViewerSettings.getInstance().state.onlyDiffs
    private var diffContext = XlsViewerSettings.getInstance().state.diffContext.coerceIn(0, 3)
    private var showEmptyChanges = XlsViewerSettings.getInstance().state.showEmptyChanges
    private var zoom = 1f
    private var updatingUi = false
    private var syncingScroll = false
    private var syncingSelection = false
    private var disposed = false
    private var reloadScheduled = false
    private var reloadCount = 0
    private var loadGeneration = 0
    private val writeListener = WorkbookWriteNotifier.Listener { file, origin ->
        onWorkbookWrittenElsewhere(file, origin)
    }
    private val fileWatcher = FileContentWatcher(
        listOfNotNull(sideFile(leftContent), sideFile(rightContent)),
    ) { onFileChangedOnDisk() }
    private val LOG = Logger.getInstance(XlsDiffPanel::class.java)

    init {
        add(createToolbar(), BorderLayout.NORTH)
        add(createCenter(), BorderLayout.CENTER)
        add(createBottom(), BorderLayout.SOUTH)
        installNavigationShortcuts()
        WorkbookWriteNotifier.addListener(writeListener)
        load()
    }

    val preferredFocus: JComponent get() = leftGrid

    internal fun changeBlocksForTests(): LongArray = changeBlocks

    internal fun activeCellForTests(): Pair<Int, Int> = leftGrid.activeRow to leftGrid.activeCol

    internal fun isLoadedForTests(): Boolean = workbookDiff != null

    /** Labels of the sheet tabs, including the `old → new` form of a renamed worksheet. */
    internal fun sheetLabelsForTests(): List<String> = tabs.sheets.map { it.name }

    /** How many times the diff re-read its sides; lets tests observe an external reload. */
    internal fun reloadCounterForTests(): Int = reloadCount

    /** Changed cells in the current diff; lets tests check what an external reload picked up. */
    internal fun changedCellsForTests(): Int = workbookDiff?.changedCellCount ?: -1

    // ------------------------------------------------------------------ UI

    private fun createToolbar(): JComponent {
        val panel = JPanel(XlsHeaderLayout(leftCount = 7))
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
        panel.add(createNavigationPad())

        onlyDiffsToggle.isFocusable = false
        onlyDiffsToggle.isSelected = onlyDiffs
        onlyDiffsToggle.addActionListener {
            if (updatingUi) return@addActionListener
            onlyDiffs = onlyDiffsToggle.isSelected
            XlsViewerSettings.getInstance().state.onlyDiffs = onlyDiffs
            contextCombo.isEnabled = onlyDiffs
            applyDisplayOptions()
        }
        panel.add(onlyDiffsToggle)

        contextCombo.isFocusable = false
        contextCombo.isEditable = false
        contextCombo.selectedItem = diffContext
        contextCombo.isEnabled = onlyDiffs
        contextCombo.toolTipText = XlsViewerBundle.message("diff.context.tooltip")
        contextCombo.addActionListener {
            if (updatingUi) return@addActionListener
            val value = contextCombo.selectedItem as? Int ?: return@addActionListener
            diffContext = value.coerceIn(0, 3)
            XlsViewerSettings.getInstance().state.diffContext = diffContext
            if (onlyDiffs) applyDisplayOptions()
        }
        panel.add(JBLabel(XlsViewerBundle.message("diff.context")))
        panel.add(contextCombo)

        emptyChangesToggle.isFocusable = false
        emptyChangesToggle.isSelected = showEmptyChanges
        emptyChangesToggle.toolTipText = XlsViewerBundle.message("diff.showEmptyChanges.tooltip")
        emptyChangesToggle.addActionListener {
            if (updatingUi) return@addActionListener
            showEmptyChanges = emptyChangesToggle.isSelected
            XlsViewerSettings.getInstance().state.showEmptyChanges = showEmptyChanges
            val leftDocs = leftDocument ?: return@addActionListener
            val rightDocs = rightDocument ?: return@addActionListener
            workbookDiff = diffFor(leftDocs, rightDocs, showEmptyChanges)
            updateStats()
            applyDisplayOptions()
        }
        panel.add(emptyChangesToggle)

        panel.add(createSquareButton("\u2212", XlsViewerBundle.message("diff.zoomOut")) { changeZoom(-1) })
        zoomLabel.horizontalAlignment = javax.swing.SwingConstants.CENTER
        zoomLabel.preferredSize = Dimension(JBUI.scale(52), zoomLabel.preferredSize.height)
        panel.add(zoomLabel)
        panel.add(createSquareButton("+", XlsViewerBundle.message("diff.zoomIn")) { changeZoom(1) })

        return panel
    }

    private fun createSquareButton(text: String, tooltip: String?, action: () -> Unit): JButton {
        val button = XlsToolbarButton(text)
        button.isFocusable = false
        button.margin = JBUI.emptyInsets()
        val size = JBUI.scale(25)
        button.preferredSize = Dimension(size, size)
        if (tooltip != null) button.toolTipText = tooltip
        button.addActionListener { action() }
        return button
    }

    /**
     * Compact segmented 2x2 navigation pad: up/down on top, left/right below.
     * Implemented as a single hand-drawn component to avoid the LAF padding that keeps
     * separate buttons visually spaced even when the layout has no gaps.
     */
    private fun createNavigationPad(): JComponent = XlsNavPad(
        tooltips = listOf(
            XlsViewerBundle.message("diff.prevRow"),
            XlsViewerBundle.message("diff.nextRow"),
            XlsViewerBundle.message("diff.prevColumn"),
            XlsViewerBundle.message("diff.nextColumn"),
        ),
        actions = listOf(
            { navigateRow(-1) },
            { navigateRow(1) },
            { navigateColumn(-1) },
            { navigateColumn(1) },
        ),
    )

    private fun createCenter(): JComponent {
        val split = JSplitPane(
            JSplitPane.HORIZONTAL_SPLIT,
            createPane(leftScroll, leftRowHeader, leftColumnHeader, leftCorner, leftTitle),
            createPane(rightScroll, rightRowHeader, rightColumnHeader, rightCorner, rightTitle),
        )
        split.resizeWeight = 0.5
        split.dividerSize = JBUI.scale(6)
        split.border = JBUI.Borders.empty()

        val diffCard = JPanel(BorderLayout())
        diffCard.add(split, BorderLayout.CENTER)
        diffCard.add(createStatusBar(), BorderLayout.SOUTH)

        cards.add(createLoadingCard(), CARD_LOADING)
        cards.add(createErrorCard(), CARD_ERROR)
        cards.add(diffCard, CARD_DIFF)
        showCard(CARD_LOADING)

        leftScroll.viewport.addChangeListener(viewportListener(leftScroll))
        rightScroll.viewport.addChangeListener(viewportListener(rightScroll))
        leftGrid.onPopup = { row, col, event -> showCellMenu(leftGrid, DiffSide.LEFT, event) }
        rightGrid.onPopup = { row, col, event -> showCellMenu(rightGrid, DiffSide.RIGHT, event) }
        leftRowHeader.onPopup = { row, event -> showRowMenu(DiffSide.LEFT, row, event) }
        rightRowHeader.onPopup = { row, event -> showRowMenu(DiffSide.RIGHT, row, event) }
        leftColumnHeader.onPopup = { col, event -> showColumnMenu(DiffSide.LEFT, col, event) }
        rightColumnHeader.onPopup = { col, event -> showColumnMenu(DiffSide.RIGHT, col, event) }
        leftGrid.onSelectionChanged = {
            syncSelection(fromLeft = true)
            updateStatus()
        }
        rightGrid.onSelectionChanged = {
            syncSelection(fromLeft = false)
            updateStatus()
        }
        return cards
    }

    private fun createPane(
        scroll: JBScrollPane,
        rowHeader: XlsRowHeader,
        columnHeader: XlsColumnHeader,
        corner: XlsCorner,
        title: String,
    ): JComponent {
        scroll.setRowHeaderView(rowHeader)
        scroll.setColumnHeaderView(columnHeader)
        scroll.setCorner(JScrollPane.UPPER_LEFT_CORNER, corner)
        scroll.border = JBUI.Borders.empty()

        val label = JBLabel(title)
        label.border = JBUI.Borders.empty(3, 8)
        label.font = label.font.deriveFont(Font.BOLD)

        val panel = JPanel(BorderLayout())
        panel.add(label, BorderLayout.NORTH)
        panel.add(scroll, BorderLayout.CENTER)
        return panel
    }

    private fun createStatusBar(): JComponent {
        val panel = JPanel(BorderLayout())
        val borderColor = UIManager.getColor("Borders.color") ?: JBColor.GRAY
        panel.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, borderColor),
            JBUI.Borders.empty(3, 8),
        )
        panel.add(statusLabel, BorderLayout.WEST)
        panel.add(statsLabel, BorderLayout.EAST)
        return panel
    }

    private fun createBottom(): JComponent {
        tabs.onSelect = { index -> applySheet(index) }
        tabs.onPopup = { index, event -> showSheetMenu(index, event) }
        // The diff grid is not editable: no "+" tab and no inline renaming here.
        tabs.editingEnabled = false
        tabs.theme = XlsTheme.current(false)
        return tabs
    }

    private fun createLoadingCard(): JComponent {
        val panel = JPanel(BorderLayout())
        val box = JPanel()
        box.layout = BoxLayout(box, BoxLayout.Y_AXIS)
        val label = JBLabel(XlsViewerBundle.message("diff.loading"))
        label.alignmentX = Component.CENTER_ALIGNMENT
        loadingHint.alignmentX = Component.CENTER_ALIGNMENT
        loadingHint.foreground = JBColor.GRAY
        box.add(label)
        box.add(Box.createVerticalStrut(10))
        box.add(loadingHint)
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

        val body = JPanel(BorderLayout(0, 8))
        body.add(errorTitle, BorderLayout.NORTH)
        body.add(errorText, BorderLayout.CENTER)

        copyCommandButton.isFocusable = false
        copyCommandButton.isVisible = false
        copyCommandButton.addActionListener { copyLfsCommand() }
        openWorkingCopyButton.isFocusable = false
        openWorkingCopyButton.isVisible = false
        openWorkingCopyButton.addActionListener { openWorkingCopy() }
        val buttons = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0))
        buttons.add(copyCommandButton)
        buttons.add(openWorkingCopyButton)

        val panel = JPanel(BorderLayout(0, 12))
        panel.border = JBUI.Borders.empty(28)
        panel.add(body, BorderLayout.CENTER)
        panel.add(buttons, BorderLayout.SOUTH)
        return panel
    }

    private fun copyLfsCommand() {
        CopyPasteManager.getInstance().setContents(StringSelection(LfsPointer.FETCH_COMMAND))
    }

    /**
     * The side that was NOT a pointer may be the real working-tree file (e.g. "Compare with
     * Local" where only the revision is an LFS stub). Then we can offer to open it directly.
     */
    private fun findWorkingCopy(): VirtualFile? {
        if (project == null) return null
        val content = when (failureSide) {
            SIDE_LEFT -> rightContent
            SIDE_RIGHT -> leftContent
            else -> return null
        }
        val file = (content as? FileContent)?.file ?: return null
        if (!file.isInLocalFileSystem || file.isDirectory) return null
        return file
    }

    private fun openWorkingCopy() {
        val file = workingCopyFile ?: return
        val project = project ?: return
        OpenFileDescriptor(project, file).navigate(true)
    }

    private fun startSlowHint() {
        stopSlowHint()
        loadingHint.text = ""
        slowHintTimer = Timer(SLOW_HINT_DELAY_MS) {
            if (!disposed) loadingHint.text = XlsViewerBundle.message("diff.slowHint")
        }.apply {
            isRepeats = false
            start()
        }
    }

    private fun stopSlowHint() {
        slowHintTimer?.stop()
        slowHintTimer = null
    }

    private fun showCard(name: String) {
        (cards.layout as CardLayout).show(cards, name)
    }

    private fun viewportListener(scroll: JBScrollPane): ChangeListener = ChangeListener {
        val position = scroll.viewport.viewPosition
        scroll.rowHeader?.viewPosition = Point(0, position.y)
        scroll.columnHeader?.viewPosition = Point(position.x, 0)
        if (!syncingScroll) {
            val other = if (scroll === leftScroll) rightScroll else leftScroll
            syncingScroll = true
            try {
                other.viewport.viewPosition = position
            } finally {
                syncingScroll = false
            }
        }
    }

    private fun syncSelection(fromLeft: Boolean) {
        if (syncingSelection) return
        syncingSelection = true
        try {
            if (fromLeft) {
                rightGrid.copySelectionFrom(leftGrid)
            } else {
                leftGrid.copySelectionFrom(rightGrid)
            }
        } finally {
            syncingSelection = false
        }
    }

    private fun sideFile(content: DiffContent): VirtualFile? = (content as? FileContent)?.file

    /**
     * The editor (or another view) wrote one of the two files. Reload both sides, otherwise the
     * panes keep showing the content from before that write. The panel ignores its own writes:
     * a revert reloads the diff itself, with the caret moved to the nearest remaining change.
     */
    private fun onWorkbookWrittenElsewhere(written: VirtualFile, origin: Any?) {
        if (disposed || origin === this || reverting) return
        val sides = listOfNotNull(sideFile(leftContent), sideFile(rightContent))
        if (sides.none { it == written }) return
        scheduleReload()
    }

    /**
     * One of the two files was replaced outside this IDE (a revert in the Local Changes tool
     * window, a `git checkout`, another tool). Both sides are re-read, like after a write of the
     * editor; the watcher filters the VFS events of the plugin's own writes.
     */
    private fun onFileChangedOnDisk() {
        if (disposed || reverting) return
        scheduleReload()
    }

    /** Coalesces several writes into one reload and keeps the current sheet and caret. */
    private fun scheduleReload() {
        if (reloadScheduled || disposed) return
        reloadScheduled = true
        ApplicationManager.getApplication().invokeLater {
            reloadScheduled = false
            if (disposed || reverting || workbookDiff == null) return@invokeLater
            val position = currentDiff()?.let {
                RevertPosition(it.name, leftGrid.activeRow, leftGrid.activeCol)
            }
            load(position, moveToChange = false)
        }
    }

    // ------------------------------------------------------------------ loading

    private fun load(afterRevert: RevertPosition? = null, moveToChange: Boolean = true) {
        val generation = ++loadGeneration
        if (afterRevert == null) {
            showCard(CARD_LOADING)
            failureSide = SIDE_NONE
            workingCopyFile = null
            openWorkingCopyButton.isVisible = false
            startSlowHint()
        }
        diffCache.clear()
        leftStamp = -1L
        rightStamp = -1L
        LOG.info("XLS diff started: left=\"$leftTitle\" (${leftContent.javaClass.simpleName}), right=\"$rightTitle\" (${rightContent.javaClass.simpleName})")
        object : Task.Backgroundable(project, XlsViewerBundle.message("diff.loading"), true) {
            private var left: XlsDocument? = null
            private var right: XlsDocument? = null
            private var failure: Throwable? = null

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                val startedAt = System.nanoTime()
                try {
                    failureSide = SIDE_LEFT
                    // Capture the stamps before reading: a file changed while it is read will not
                    // match later, and a revert is refused instead of applying stale coordinates.
                    leftStamp = stampOf(leftContent)
                    val leftBytes = XlsDiffContents.readBytes(leftContent)
                    val leftReadAt = System.nanoTime()
                    left = WorkbookParser.open(leftBytes)
                    val leftParsedAt = System.nanoTime()

                    indicator.text = XlsViewerBundle.message("diff.reading.right")
                    failureSide = SIDE_RIGHT
                    rightStamp = stampOf(rightContent)
                    val rightBytes = XlsDiffContents.readBytes(rightContent)
                    val rightReadAt = System.nanoTime()
                    right = WorkbookParser.open(rightBytes)
                    val rightParsedAt = System.nanoTime()
                    failureSide = SIDE_NONE

                    LOG.info(
                        "XLS diff content: left ${leftBytes.size} B (read ${millis(leftReadAt - startedAt)} ms, " +
                            "parse ${millis(leftParsedAt - leftReadAt)} ms); right ${rightBytes.size} B " +
                            "(read ${millis(rightReadAt - leftParsedAt)} ms, parse ${millis(rightParsedAt - rightReadAt)} ms); " +
                            "total ${millis(rightParsedAt - startedAt)} ms",
                    )
                } catch (throwable: Throwable) {
                    failure = throwable
                    LOG.warn("XLS diff failed to load content (left=\"$leftTitle\", right=\"$rightTitle\")", throwable)
                }
            }

            override fun onSuccess() {
                if (disposed || generation != loadGeneration) return
                val leftDocument = left
                val rightDocument = right
                val error = failure
                when {
                    error != null -> showError(error)
                    leftDocument != null && rightDocument != null ->
                        onLoaded(leftDocument, rightDocument, afterRevert, moveToChange)
                }
            }
        }.queue()
    }

    private fun millis(nanos: Long): Long = nanos / 1_000_000

    private fun onLoaded(
        left: XlsDocument,
        right: XlsDocument,
        position: RevertPosition? = null,
        moveToChange: Boolean = true,
    ) {
        reloadCount++
        stopSlowHint()
        leftDocument = left
        rightDocument = right
        val startedAt = System.nanoTime()
        val diff = diffFor(left, right, showEmptyChanges)
        LOG.info(
            "XLS diff ready: ${left.sheets.size}/${right.sheets.size} sheet(s), " +
                "${diff.sheets.size} compared, ${diff.changedCellCount} changed cell(s), " +
                "${diff.ignoredEmptyCellCount} empty hidden, " +
                "diff took ${millis(System.nanoTime() - startedAt)} ms",
        )
        workbookDiff = diff
        populateTabs(diff)
        updateStats()
        val sheet = sheetAfterRevert(diff, position)
        applySheet(sheet)
        if (moveToChange && position != null && diff.sheets.getOrNull(sheet)?.name == position.sheet) {
            selectChangeNear(position.row, position.col)
        }
        showCard(CARD_DIFF)
    }

    /**
     * Sheet to show after a revert: the same sheet while it still has changes (in "only changes"
     * mode a sheet without changes disappears from the tabs), otherwise the first changed one.
     */
    private fun sheetAfterRevert(diff: WorkbookDiff, position: RevertPosition?): Int {
        if (position != null) {
            // A reverted rename changes the sheet's name, so both sides and the plain name match.
            val same = diff.sheets.indexOfFirst {
                it.name == position.sheet || it.leftName == position.sheet || it.rightName == position.sheet
            }
            if (same >= 0 && (!onlyDiffs || diff.sheets[same].hasChanges)) return same
        }
        return diff.sheets.indexOfFirst { it.hasChanges }.let { if (it >= 0) it else 0 }
    }

    private fun selectChangeNear(row: Int, col: Int) {
        val (targetRow, targetCol) = DiffNavigation.changeAtOrAfter(changeBlocks, row, col) ?: return
        selectCell(targetRow, targetCol)
    }

    private fun diffFor(left: XlsDocument, right: XlsDocument, showEmpty: Boolean): WorkbookDiff =
        diffCache.getOrPut(showEmpty) {
            WorkbookDiffer.compare(left, right, ignoreEmptyChanges = !showEmpty)
        }

    private fun showError(throwable: Throwable) {
        stopSlowHint()
        changeBlocks = LongArray(0)
        val isLfs = throwable is XlsLfsPointerException
        copyCommandButton.isVisible = isLfs
        workingCopyFile = if (isLfs) findWorkingCopy() else null
        openWorkingCopyButton.isVisible = workingCopyFile != null
        val title = when (throwable) {
            is XlsLfsPointerException -> XlsViewerBundle.message("error.lfs.title")
            is WorkbookEncryptedException -> XlsViewerBundle.message("error.encrypted.title")
            is WorkbookDamagedException -> XlsViewerBundle.message("error.damaged.title")
            is NotAnExcelFileException -> XlsViewerBundle.message("error.notExcel.title")
            else -> XlsViewerBundle.message("diff.error.title")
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
        LOG.warn("XLS diff error: ${throwable.message}", throwable)
        errorTitle.text = title
        errorText.text = text
        errorText.caretPosition = 0
        showCard(CARD_ERROR)
    }

    // ------------------------------------------------------------------ diff state

    private fun applyDisplayOptions() {
        val diff = workbookDiff ?: return
        val currentHasChanges = diff.sheets.getOrNull(sheetIndex)?.hasChanges == true
        val target = if (!onlyDiffs || currentHasChanges) {
            sheetIndex
        } else {
            diff.sheets.indexOfFirst { it.hasChanges }.let { if (it >= 0) it else 0 }
        }
        populateTabs(diff)
        applySheet(target)
    }

    private fun populateTabs(diff: WorkbookDiff) {
        updatingUi = true
        sheetCombo.removeAllItems()
        val visible = DiffNavigation.visibleSheets(diff, onlyDiffs)
        val tabList = ArrayList<SheetTab>(visible.size)
        for (index in visible) {
            val sheet = diff.sheets[index]
            val label = sheetLabel(sheet)
            tabList += SheetTab(index, label, hidden = false, mark = sheet.mark)
            sheetCombo.addItem(SheetItem(index, label, sheet.mark))
        }
        tabs.sheets = tabList
        updatingUi = false
    }

    /** `old → new` for a renamed worksheet, the sheet name otherwise. */
    private fun sheetLabel(sheet: SheetDiff): String {
        val leftName = sheet.leftName
        val rightName = sheet.rightName
        return if (sheet.renamed && leftName != null && rightName != null) {
            XlsViewerBundle.message("diff.sheet.rename", leftName, rightName)
        } else {
            sheet.name
        }
    }

    private fun applySheet(index: Int) {
        val diff = workbookDiff?.sheets?.getOrNull(index) ?: return
        sheetIndex = index
        changeBlocks = DiffNavigation.changeBlocks(diff)
        val theme = XlsTheme.current(originalColors = false)
        leftGrid.setSheet(DiffSides.build(diff, leftSide = true, collapsed = onlyDiffs, context = diffContext), zoom)
        rightGrid.setSheet(DiffSides.build(diff, leftSide = false, collapsed = onlyDiffs, context = diffContext), zoom)
        leftGrid.date1904 = leftDocument?.date1904 == true
        rightGrid.date1904 = rightDocument?.date1904 == true
        leftGrid.setTheme(theme)
        rightGrid.setTheme(theme)
        tabs.theme = theme
        refreshViews()
        tabs.selectedIndex = index
        updatingUi = true
        for (itemIndex in 0 until sheetCombo.itemCount) {
            if (sheetCombo.getItemAt(itemIndex).index == index) {
                sheetCombo.selectedIndex = itemIndex
                break
            }
        }
        updatingUi = false
        selectFirstChange(diff)
        updateStatus()
    }

    private fun selectFirstChange(diff: SheetDiff) {
        val (row, col) = DiffNavigation.firstChange(diff)
        leftGrid.selectCell(row, col)
        rightGrid.selectCell(row, col)
    }

    private fun currentDiff(): SheetDiff? = workbookDiff?.sheets?.getOrNull(sheetIndex)

    /** True while the workbook has at least one change; drives the diff toolbar arrows. */
    internal val hasDiff: Boolean get() = workbookDiff?.sheets?.any { it.hasChanges } == true

    /** True when the current sheet has at least one change block. */
    internal fun canNavigateChange(): Boolean = changeBlocks.isNotEmpty()

    /**
     * Moves the caret to the next (`delta > 0`) or previous change block in reading order and
     * returns whether the sheet had anything to navigate. Used by `F7` / `Shift+F7` and by the
     * platform Next/Previous Difference actions.
     */
    internal fun navigateChange(delta: Int): Boolean {
        val (targetRow, targetCol) = DiffNavigation.nextChange(
            changeBlocks,
            leftGrid.activeRow,
            leftGrid.activeCol,
            delta,
        ) ?: return false
        selectCell(targetRow, targetCol)
        return true
    }

    private fun navigateRow(delta: Int) {
        val diff = currentDiff() ?: return
        val row = DiffNavigation.nextMarkedRow(diff, leftGrid.activeRow, delta) ?: return
        val (targetRow, targetCol) = DiffNavigation.cellForRow(diff, row)
        selectCell(targetRow, targetCol)
    }

    private fun navigateColumn(delta: Int) {
        val diff = currentDiff() ?: return
        val col = DiffNavigation.nextMarkedColumn(diff, leftGrid.activeCol, delta) ?: return
        val (targetRow, targetCol) = DiffNavigation.cellForColumn(diff, col)
        selectCell(targetRow, targetCol)
    }

    private fun selectCell(row: Int, col: Int) {
        leftGrid.selectCell(row, col)
        rightGrid.selectCell(row, col)
        updateStatus()
    }

    private fun changeZoom(direction: Int) {
        val current = ZOOM_LEVELS.indexOfFirst { it == zoom }.let { if (it >= 0) it else ZOOM_LEVELS.indexOfFirst { level -> level == 1f } }
        val next = (current + direction).coerceIn(0, ZOOM_LEVELS.size - 1)
        zoom = ZOOM_LEVELS[next]
        applyZoom()
    }

    private fun applyZoom() {
        zoomLabel.text = "${(zoom * 100).roundToInt()}%"
        leftGrid.setZoom(zoom)
        rightGrid.setZoom(zoom)
        refreshViews()
        leftGrid.scrollToActive()
        updateStatus()
    }

    /**
     * After rebuilding the synthetic sheet models the headers and the corner must be
     * revalidated (their preferred size follows the grid) and repainted explicitly:
     * revalidate alone does not refresh the row numbers after a collapse toggle.
     */
    private fun refreshViews() {
        leftScroll.revalidate()
        rightScroll.revalidate()
        for (component in listOf(
            leftRowHeader,
            leftColumnHeader,
            leftCorner,
            rightRowHeader,
            rightColumnHeader,
            rightCorner,
        )) {
            component.revalidate()
            component.repaint()
        }
        tabs.repaint()
    }

    private fun installNavigationShortcuts() {
        val inputMap = getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_F7, 0), "xls-diff-next")
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_F7, InputEvent.SHIFT_DOWN_MASK), "xls-diff-previous")
        actionMap.put("xls-diff-next", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) {
                navigateChange(1)
            }
        })
        actionMap.put("xls-diff-previous", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) {
                navigateChange(-1)
            }
        })

        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, InputEvent.ALT_DOWN_MASK), "xls-diff-prev-row")
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, InputEvent.ALT_DOWN_MASK), "xls-diff-next-row")
        actionMap.put("xls-diff-prev-row", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = navigateRow(-1)
        })
        actionMap.put("xls-diff-next-row", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = navigateRow(1)
        })

        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, InputEvent.ALT_DOWN_MASK), "xls-diff-prev-col")
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, InputEvent.ALT_DOWN_MASK), "xls-diff-next-col")
        actionMap.put("xls-diff-prev-col", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = navigateColumn(-1)
        })
        actionMap.put("xls-diff-next-col", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = navigateColumn(1)
        })
    }

    // ------------------------------------------------------------------ revert

    private class RevertTarget(
        val side: DiffSide,
        val content: DiffContent,
        val file: VirtualFile,
        val stamp: Long,
    )

    private fun date1904Of(document: XlsDocument?): Boolean = document?.date1904 == true

    private fun stampOf(content: DiffContent): Long {
        val file = (content as? FileContent)?.file ?: return -1L
        return ApplicationManager.getApplication().runReadAction(Computable { file.modificationStamp })
    }

    /**
     * The file a revert would write, or null when this side cannot be written: a VCS revision,
     * a non-local content, a read-only or oversized file. The menu is simply not offered then.
     */
    private fun targetFor(side: DiffSide): RevertTarget? {
        val content = if (side == DiffSide.LEFT) leftContent else rightContent
        val file = (content as? FileContent)?.file ?: return null
        val writable = ApplicationManager.getApplication().runReadAction(Computable {
            file.isValid &&
                file.isInLocalFileSystem &&
                !file.isDirectory &&
                !file.fileSystem.isReadOnly &&
                file.isWritable &&
                file.length <= WorkbookFileWriter.MAX_EDITABLE_BYTES
        })
        if (!writable) return null
        val stamp = if (side == DiffSide.LEFT) leftStamp else rightStamp
        // No diff yet, or the sides are being re-read after a revert: no revert actions.
        if (stamp < 0) return null
        return RevertTarget(side, content, file, stamp)
    }

    private fun showCellMenu(grid: XlsGridComponent, side: DiffSide, event: MouseEvent) {
        val diff = currentDiff() ?: return
        val target = targetFor(side) ?: return
        if (!DiffRevert.isRevertible(diff)) return
        val plan = DiffRevert.cellsPlan(
            diff,
            side,
            grid.selectionRanges(),
            date1904Of(leftDocument),
            date1904Of(rightDocument),
        )
        showMenu(event, labelKey(plan, row = false), plan) { performRevert(target, plan) }
    }

    private fun showRowMenu(side: DiffSide, row: Int, event: MouseEvent) {
        val diff = currentDiff() ?: return
        val target = targetFor(side) ?: return
        if (!DiffRevert.isRevertible(diff)) return
        val grid = if (side == DiffSide.LEFT) leftGrid else rightGrid
        grid.selectRowForMenu(row)
        val plan = DiffRevert.rowsPlan(
            diff,
            side,
            grid.selectedRowRanges(),
            date1904Of(leftDocument),
            date1904Of(rightDocument),
        )
        showMenu(event, labelKey(plan, row = true), plan) { performRevert(target, plan) }
    }

    private fun showColumnMenu(side: DiffSide, column: Int, event: MouseEvent) {
        val diff = currentDiff() ?: return
        val target = targetFor(side) ?: return
        if (!DiffRevert.isRevertible(diff)) return
        val grid = if (side == DiffSide.LEFT) leftGrid else rightGrid
        grid.selectColumnForMenu(column)
        val plan = DiffRevert.columnsPlan(
            diff,
            side,
            grid.selectedColumnRanges(),
            date1904Of(leftDocument),
            date1904Of(rightDocument),
        )
        showMenu(event, labelKey(plan, row = false), plan) { performRevert(target, plan) }
    }

    private fun showMenu(event: MouseEvent, labelKey: String, plan: RevertPlan, action: () -> Unit) {
        val menu = JPopupMenu()
        val item = JMenuItem(XlsViewerBundle.message(labelKey))
        item.isEnabled = !plan.isNoop && !reverting
        item.addActionListener { action() }
        menu.add(item)
        menu.show(event.component, event.x, event.y)
    }

    private fun labelKey(plan: RevertPlan, row: Boolean): String = when (plan.kind) {
        RevertPlan.Kind.NONE, RevertPlan.Kind.TOO_LARGE_SHEET -> "diff.revert.none"
        RevertPlan.Kind.CELLS -> "diff.revert.cells"
        RevertPlan.Kind.ADDED_LINE -> if (row) "diff.revert.addedRow" else "diff.revert.addedColumn"
        RevertPlan.Kind.DELETED_LINE -> if (row) "diff.revert.deletedRow" else "diff.revert.deletedColumn"
        RevertPlan.Kind.CHANGED_LINE -> if (row) "diff.revert.changedRow" else "diff.revert.changedColumn"
        RevertPlan.Kind.CHANGED_SHEET -> "diff.revert.changedSheet"
        RevertPlan.Kind.RENAMED_SHEET -> "diff.revert.renameSheet"
        RevertPlan.Kind.ADDED_SHEET -> "diff.revert.addedSheet"
        RevertPlan.Kind.DELETED_SHEET -> "diff.revert.deletedSheet"
    }

    // ------------------------------------------------------------------ sheet revert

    /**
     * Right-click on a sheet tab: revert every change of the worksheet on a writable side. A
     * rename is a separate item, so a sheet whose cells were edited and that was renamed can be
     * reverted in two steps. When both sides are writable the items are grouped per side,
     * because the tab strip is shared by both panes.
     */
    private fun showSheetMenu(index: Int, event: MouseEvent) {
        val diff = workbookDiff?.sheets?.getOrNull(index) ?: return
        val menu = JPopupMenu()
        val sides = DiffSide.values().filter { targetFor(it) != null }
        when {
            sides.isEmpty() -> menu.add(disabledItem("diff.revert.none"))
            sides.size == 1 -> addSheetRevertItems(menu, diff, sides.single())
            else -> for (side in sides) {
                val submenu = JMenu(XlsViewerBundle.message("diff.revert.sideMenu", titleOf(side)))
                addSheetRevertItems(submenu, diff, side)
                menu.add(submenu)
            }
        }
        menu.show(event.component, event.x, event.y)
    }

    private fun titleOf(side: DiffSide): String = if (side == DiffSide.LEFT) leftTitle else rightTitle

    private fun addSheetRevertItems(menu: JComponent, diff: SheetDiff, side: DiffSide) {
        val target = targetFor(side) ?: return
        val sheetCount = (if (side == DiffSide.RIGHT) rightDocument else leftDocument)?.sheets?.size ?: 0
        val plan = DiffRevert.sheetPlan(
            diff,
            side,
            date1904Of(leftDocument),
            date1904Of(rightDocument),
            sheetCount,
        )
        val rename = DiffRevert.renamePlan(diff, side)
        if (plan.isNoop && rename.isNoop) {
            menu.add(disabledItem("diff.revert.none"))
            return
        }
        if (!plan.isNoop) {
            val item = JMenuItem(sheetPlanLabel(plan))
            item.isEnabled = plan.kind != RevertPlan.Kind.TOO_LARGE_SHEET && !reverting
            item.addActionListener { performSheetRevert(target, diff, side) }
            menu.add(item)
        }
        if (!rename.isNoop) {
            val item = JMenuItem(XlsViewerBundle.message("diff.revert.renameSheet"))
            item.isEnabled = !reverting
            item.addActionListener { performRevert(target, rename) }
            menu.add(item)
        }
    }

    private fun disabledItem(key: String): JMenuItem = JMenuItem(XlsViewerBundle.message(key)).apply { isEnabled = false }

    private fun sheetPlanLabel(plan: RevertPlan): String = when (plan.kind) {
        RevertPlan.Kind.ADDED_SHEET -> XlsViewerBundle.message("diff.revert.addedSheet")
        RevertPlan.Kind.DELETED_SHEET -> XlsViewerBundle.message("diff.revert.deletedSheet")
        RevertPlan.Kind.TOO_LARGE_SHEET ->
            XlsViewerBundle.message("diff.revert.sheetTooLarge", DiffRevert.MAX_RESTORED_CELLS)

        else -> XlsViewerBundle.message("diff.revert.changedSheet")
    }

    /**
     * Reverts the whole worksheet on [side]: values, added/deleted rows and columns, and a sheet
     * that is missing there is recreated from the other side. The steps are rendered and compared
     * in memory, so coordinates never have to be shifted by hand, and the file is written once.
     */
    private fun performSheetRevert(target: RevertTarget, diff: SheetDiff, side: DiffSide) {
        if (reverting || disposed) return
        if (!confirmRewrite()) return
        if (!ensureWritable(target.file)) return
        if (!commitOpenEditorEdits(target.file)) return
        val position = RevertPosition(diff.name, leftGrid.activeRow, leftGrid.activeCol)
        reverting = true
        object : Task.Backgroundable(project, XlsViewerBundle.message("diff.revert.saving"), false) {
            private var bytes: ByteArray? = null
            private var failure: Throwable? = null
            private var changedOnDisk = false
            private var incomplete = false

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                try {
                    if (stampOf(target.content) != target.stamp) {
                        changedOnDisk = true
                        return
                    }
                    val result = renderSheetRevert(target, diff, side, indicator)
                    bytes = result.bytes
                    incomplete = result.incomplete
                } catch (canceled: ProcessCanceledException) {
                    throw canceled
                } catch (throwable: Throwable) {
                    failure = throwable
                }
            }

            override fun onSuccess() {
                reverting = false
                if (disposed) return
                commitRevert(target, position, bytes, changedOnDisk, failure, incomplete)
            }

            override fun onThrowable(error: Throwable) {
                reverting = false
                if (!disposed) showRevertError(error)
            }
        }.queue()
    }

    private class SheetRevertResult(val bytes: ByteArray?, val incomplete: Boolean)

    /** Renders every step of a worksheet revert without touching the file. */
    private fun renderSheetRevert(
        target: RevertTarget,
        diff: SheetDiff,
        side: DiffSide,
        indicator: ProgressIndicator?,
    ): SheetRevertResult {
        val other = (if (side == DiffSide.RIGHT) leftDocument else rightDocument)
            ?: return SheetRevertResult(null, false)
        // The name on the side that is written never changes during this loop; a sheet that is
        // recreated there appears under the name of the other side.
        val trackName = (if (side == DiffSide.RIGHT) diff.rightName else diff.leftName)
            ?: (if (side == DiffSide.RIGHT) diff.leftName else diff.rightName)
            ?: diff.name
        var source = XlsDiffContents.readBytes(target.content)
        indicator?.text = XlsViewerBundle.message("edit.rendering")
        var document = WorkbookParser.open(source, locale)
        var steps = 0
        while (steps < MAX_SHEET_REVERT_STEPS) {
            val compared = if (side == DiffSide.RIGHT) {
                WorkbookDiffer.compare(other, document, ignoreEmptyChanges = !showEmptyChanges)
            } else {
                WorkbookDiffer.compare(document, other, ignoreEmptyChanges = !showEmptyChanges)
            }
            val current = compared.sheets.firstOrNull {
                it.leftName == trackName || it.rightName == trackName
            } ?: break
            val plan = DiffRevert.sheetPlan(
                current,
                side,
                date1904Of(leftDocument),
                date1904Of(rightDocument),
                document.sheets.size,
            )
            if (plan.isNoop) break
            source = WorkbookWriter.render(source, plan.edits, locale)
            indicator?.text = XlsViewerBundle.message("edit.parsing")
            document = WorkbookParser.open(source, locale)
            steps++
        }
        return SheetRevertResult(source, steps >= MAX_SHEET_REVERT_STEPS)
    }

    /**
     * Rewrites the target workbook through [WorkbookWriter] and saves it immediately. The diff is
     * then re-read from disk and the caret moves to the nearest remaining change.
     */
    private fun performRevert(target: RevertTarget, plan: RevertPlan) {
        if (reverting || plan.isNoop || disposed) return
        val diff = currentDiff() ?: return
        if (!confirmRewrite()) return
        if (!ensureWritable(target.file)) return
        if (!commitOpenEditorEdits(target.file)) return
        val position = RevertPosition(diff.name, leftGrid.activeRow, leftGrid.activeCol)
        reverting = true
        object : Task.Backgroundable(project, XlsViewerBundle.message("diff.revert.saving"), false) {
            private var bytes: ByteArray? = null
            private var failure: Throwable? = null
            private var changedOnDisk = false

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                try {
                    if (stampOf(target.content) != target.stamp) {
                        changedOnDisk = true
                        return
                    }
                    val source = XlsDiffContents.readBytes(target.content)
                    indicator.text = XlsViewerBundle.message("edit.rendering")
                    val rendered = WorkbookWriter.render(source, plan.edits, locale)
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
                reverting = false
                if (disposed) return
                commitRevert(target, position, bytes, changedOnDisk, failure, incomplete = false)
            }

            override fun onThrowable(error: Throwable) {
                reverting = false
                if (!disposed) showRevertError(error)
            }
        }.queue()
    }

    /** Writes the rendered bytes and reloads the diff; shared by the cell and sheet reverts. */
    private fun commitRevert(
        target: RevertTarget,
        position: RevertPosition,
        bytes: ByteArray?,
        changedOnDisk: Boolean,
        failure: Throwable?,
        incomplete: Boolean,
    ) {
        if (changedOnDisk || (bytes != null && stampOf(target.content) != target.stamp)) {
            Messages.showErrorDialog(
                project,
                XlsViewerBundle.message("diff.revert.fileChanged"),
                XlsViewerBundle.message("diff.revert.failed"),
            )
            load(position)
            return
        }
        if (bytes == null) {
            showRevertError(failure)
            return
        }
        when (val result = WorkbookFileWriter.write(target.file, bytes, this)) {
            WorkbookFileWriter.Result.Ok -> {
                if (target.side == DiffSide.LEFT) {
                    leftStamp = stampOf(target.content)
                } else {
                    rightStamp = stampOf(target.content)
                }
                if (incomplete) {
                    Messages.showWarningDialog(
                        project,
                        XlsViewerBundle.message("diff.revert.incomplete", MAX_SHEET_REVERT_STEPS),
                        XlsViewerBundle.message("diff.revert.saving"),
                    )
                }
                load(position)
            }

            WorkbookFileWriter.Result.Locked -> Messages.showErrorDialog(
                project,
                XlsViewerBundle.message("edit.save.locked.text"),
                XlsViewerBundle.message("edit.save.locked.title"),
            )

            is WorkbookFileWriter.Result.Failed -> showRevertError(result.error)
        }
    }

    /** Synchronous revert used by tests: renders and writes the file without dialogs. */
    internal fun revertForTests(side: DiffSide, plan: RevertPlan): Boolean {
        val diff = currentDiff() ?: return false
        if (!DiffRevert.isRevertible(diff) || plan.isNoop) return false
        val target = targetFor(side) ?: return false
        if (stampOf(target.content) != target.stamp) return false
        val source = XlsDiffContents.readBytes(target.content)
        val rendered = WorkbookWriter.render(source, plan.edits, locale)
        WorkbookParser.open(rendered, locale)
        val written = WorkbookFileWriter.write(target.file, rendered, this) == WorkbookFileWriter.Result.Ok
        return written
    }

    /** Synchronous whole-sheet revert used by tests: renders every step and writes once. */
    internal fun sheetRevertForTests(side: DiffSide, index: Int): Boolean {
        val diff = workbookDiff?.sheets?.getOrNull(index) ?: return false
        val target = targetFor(side) ?: return false
        if (stampOf(target.content) != target.stamp) return false
        val rendered = renderSheetRevert(target, diff, side, null).bytes ?: return false
        WorkbookParser.open(rendered, locale)
        val written = WorkbookFileWriter.write(target.file, rendered, this) == WorkbookFileWriter.Result.Ok
        return written
    }

    /** Plan the tab context menu would offer for the sheet at [index]. */
    internal fun sheetPlanForTests(side: DiffSide, index: Int): RevertPlan? {
        val diff = workbookDiff?.sheets?.getOrNull(index) ?: return null
        val sheetCount = (if (side == DiffSide.RIGHT) rightDocument else leftDocument)?.sheets?.size ?: 0
        return DiffRevert.sheetPlan(
            diff,
            side,
            date1904Of(leftDocument),
            date1904Of(rightDocument),
            sheetCount,
        )
    }

    internal fun sheetRenamePlanForTests(side: DiffSide, index: Int): RevertPlan? {
        val diff = workbookDiff?.sheets?.getOrNull(index) ?: return null
        return DiffRevert.renamePlan(diff, side)
    }

    internal fun cellRevertForTests(side: DiffSide, row: Int, col: Int): RevertPlan? {
        val diff = currentDiff() ?: return null
        return DiffRevert.cellPlan(
            diff,
            side,
            CellRange.single(row, col),
            date1904Of(leftDocument),
            date1904Of(rightDocument),
        )
    }

    internal fun rowRevertForTests(side: DiffSide, row: Int): RevertPlan? {
        val diff = currentDiff() ?: return null
        return DiffRevert.rowPlan(diff, side, row, date1904Of(leftDocument), date1904Of(rightDocument))
    }

    internal fun rowsRevertForTests(side: DiffSide, rows: List<IntRange>): RevertPlan? {
        val diff = currentDiff() ?: return null
        return DiffRevert.rowsPlan(diff, side, rows, date1904Of(leftDocument), date1904Of(rightDocument))
    }

    internal fun gridForTests(side: DiffSide): XlsGridComponent = if (side == DiffSide.LEFT) leftGrid else rightGrid

    internal fun canRevertForTests(side: DiffSide): Boolean = targetFor(side) != null

    private fun confirmRewrite(): Boolean {
        val settings = XlsViewerSettings.getInstance()
        if (settings.state.warnedAboutRewrite) return true
        val choice = Messages.showOkCancelDialog(
            project,
            XlsViewerBundle.message("edit.rewrite.text"),
            XlsViewerBundle.message("edit.rewrite.title"),
            XlsViewerBundle.message("edit.save"),
            XlsViewerBundle.message("edit.cancel"),
            Messages.getWarningIcon(),
        )
        if (choice != Messages.OK) return false
        settings.state.warnedAboutRewrite = true
        return true
    }

    private fun ensureWritable(file: VirtualFile): Boolean {
        if (!file.isValid) {
            Messages.showErrorDialog(
                project,
                XlsViewerBundle.message("edit.fileMissing"),
                XlsViewerBundle.message("diff.revert.failed"),
            )
            return false
        }
        val currentProject = project ?: return true
        return ReadonlyStatusHandler.ensureFilesWritable(currentProject, file)
    }

    private fun openEditors(file: VirtualFile): List<XlsFileEditor> = WorkbookEditors.all(file)

    private fun commitOpenEditorEdits(file: VirtualFile): Boolean {
        val editors = openEditors(file)
        editors.forEach { it.commitPendingEdit() }
        if (editors.none { it.isModified() || it.hasPendingEdit }) return true
        LOG.info(
            "XLS diff revert refused: ${file.path} is open in ${editors.size} editor(s) " +
                "with unsaved changes",
        )
        Messages.showErrorDialog(
            project,
            XlsViewerBundle.message("diff.revert.modifiedEditor"),
            XlsViewerBundle.message("diff.revert.failed"),
        )
        return false
    }

    private fun showRevertError(throwable: Throwable?) {
        LOG.warn("XLS diff revert failed", throwable)
        val text = throwable?.message ?: throwable?.javaClass?.simpleName
            ?: XlsViewerBundle.message("edit.error.unknown")
        Messages.showErrorDialog(project, text, XlsViewerBundle.message("diff.revert.failed"))
    }

    private fun updateStats() {
        val diff = workbookDiff ?: return
        val changedRows = diff.sheets.sumOf { it.changedRowCount + it.addedRowCount + it.deletedRowCount }
        val changedColumns = diff.sheets.sumOf { it.changedColCount + it.addedColCount + it.deletedColCount }
        val stats = XlsViewerBundle.message(
            "diff.stats",
            diff.changedCellCount,
            changedRows,
            changedColumns,
            diff.changedSheetCount,
        )
        statsLabel.text = if (diff.ignoredEmptyCellCount > 0) {
            stats + " " + XlsViewerBundle.message("diff.stats.empty", diff.ignoredEmptyCellCount)
        } else {
            stats
        }
    }

    private fun updateStatus() {
        val row = leftGrid.activeRow
        val col = leftGrid.activeCol
        val before = shorten(leftGrid.activeCellModel()?.text)
        val after = shorten(rightGrid.activeCellModel()?.text)
        statusLabel.text = "${cellAddress(row, col)}   ${XlsViewerBundle.message("diff.before")}: $before   " +
            "${XlsViewerBundle.message("diff.after")}: $after"
        leftRowHeader.repaint()
        leftColumnHeader.repaint()
        leftCorner.repaint()
        rightRowHeader.repaint()
        rightColumnHeader.repaint()
        rightCorner.repaint()
    }

    private fun shorten(text: String?): String {
        val value = (text ?: "").replace('\n', ' ')
        return if (value.length > 80) value.take(77) + "\u2026" else value
    }

    override fun dispose() {
        disposed = true
        stopSlowHint()
        WorkbookWriteNotifier.removeListener(writeListener)
        fileWatcher.dispose()
        leftGrid.onSelectionChanged = null
        rightGrid.onSelectionChanged = null
        tabs.onPopup = null
    }

    private data class RevertPosition(val sheet: String, val row: Int, val col: Int)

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
        const val CARD_DIFF = "diff"
        const val SLOW_HINT_DELAY_MS = 10_000
        const val SIDE_NONE = 0
        const val SIDE_LEFT = 1
        const val SIDE_RIGHT = 2

        /** Upper bound of in-memory render/compare steps of a whole-sheet revert. */
        const val MAX_SHEET_REVERT_STEPS = 50

        val ZOOM_LEVELS = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
    }
}
