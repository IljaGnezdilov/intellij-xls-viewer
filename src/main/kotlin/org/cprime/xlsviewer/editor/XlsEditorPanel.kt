package org.cprime.xlsviewer.editor

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.edit.CellParseResult
import org.cprime.xlsviewer.edit.CellValue
import org.cprime.xlsviewer.edit.CellValueParser
import org.cprime.xlsviewer.edit.ClipboardBlock
import org.cprime.xlsviewer.edit.EditException
import org.cprime.xlsviewer.edit.EditSession
import org.cprime.xlsviewer.edit.EditSession.RedoPlan
import org.cprime.xlsviewer.edit.EditSession.UndoPlan
import org.cprime.xlsviewer.edit.FileContentWatcher
import org.cprime.xlsviewer.edit.HtmlClipboard
import org.cprime.xlsviewer.edit.PasteMode
import org.cprime.xlsviewer.edit.SheetNames
import org.cprime.xlsviewer.edit.TsvCodec
import org.cprime.xlsviewer.edit.WorkbookEdit
import org.cprime.xlsviewer.edit.WorkbookFileWriter
import org.cprime.xlsviewer.edit.WorkbookWriteNotifier
import org.cprime.xlsviewer.edit.WorkbookWriter
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.SheetTab
import org.cprime.xlsviewer.model.XlsDocument
import org.cprime.xlsviewer.parse.LfsPointer
import org.cprime.xlsviewer.parse.NotAnExcelFileException
import org.cprime.xlsviewer.parse.WorkbookDamagedException
import org.cprime.xlsviewer.parse.WorkbookEncryptedException
import org.cprime.xlsviewer.parse.WorkbookParseException
import org.cprime.xlsviewer.parse.WorkbookParser
import org.cprime.xlsviewer.parse.XlsLfsPointerException
import org.cprime.xlsviewer.search.SearchResult
import org.cprime.xlsviewer.search.WorkbookSearch
import org.cprime.xlsviewer.ui.XlsClipboard
import org.cprime.xlsviewer.ui.XlsColumnHeader
import org.cprime.xlsviewer.ui.XlsCorner
import org.cprime.xlsviewer.ui.XlsGridComponent
import org.cprime.xlsviewer.ui.XlsHeaderLayout
import org.cprime.xlsviewer.ui.XlsKeyBindings
import org.cprime.xlsviewer.ui.XlsRowHeader
import org.cprime.xlsviewer.ui.XlsSheetTabs
import org.cprime.xlsviewer.ui.XlsTheme
import org.cprime.xlsviewer.ui.XlsToolbarButton
import org.cprime.xlsviewer.ui.cellAddress
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Insets
import java.awt.Point
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.FocusListener
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.util.Arrays
import java.util.Locale
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollPane
import javax.swing.KeyStroke
import javax.swing.SwingConstants
import javax.swing.UIManager
import javax.swing.event.ChangeListener
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The main editor view: toolbar, spreadsheet grid, sheet tabs and the status bar.
 */
class XlsEditorPanel(
    private val project: Project,
    private val file: VirtualFile,
) : JPanel(BorderLayout()), Disposable {

    private val settings = XlsViewerSettings.getInstance()
    private val grid = XlsGridComponent()
    private val rowHeader = XlsRowHeader(grid)
    private val columnHeader = XlsColumnHeader(grid)
    private val corner = XlsCorner(grid)
    private val scrollPane = JBScrollPane(grid)
    private val tabs = XlsSheetTabs()
    private val sheetCombo = JComboBox<SheetItem>()
    private val statusLabel = JBLabel("")
    private val zoomLabel = JBLabel("100%")
    private val colorsToggle = JCheckBox(XlsViewerBundle.message("toolbar.colors"))
    private val gridlinesToggle = JCheckBox(XlsViewerBundle.message("toolbar.gridlines"))
    private val cards = JPanel(CardLayout())
    private val errorTitle = JBLabel("")
    private val errorText = JBTextArea()
    private val copyCommandButton = JButton(XlsViewerBundle.message("error.lfs.copy"))
    private val repairButton = JButton(XlsViewerBundle.message("error.staleCache.repair"))
    private val saveButton = XlsToolbarButton(square = true)
    private val undoButton = XlsToolbarButton(square = true)
    private val redoButton = XlsToolbarButton(square = true)
    private val reloadButton = XlsToolbarButton(square = true)
    private val searchButton = XlsToolbarButton(square = true)
    private val searchBar = XlsSearchBar()
    private lateinit var toolbarPanel: JComponent
    private var headerPanel: JComponent? = null
    private var searchResult: SearchResult? = null
    private var searchCurrent = -1

    /** Bumped by every search-affecting change; the background task reads it, hence volatile. */
    @Volatile private var searchGeneration = 0

    /** Set while [jumpToMatch] selects a hit, so the sheet hook does not re-run the search. */
    private var searchJumping = false

    @Volatile private var searchIndicator: ProgressIndicator? = null

    /**
     * Cell count at which the search switches to a background task. Tests lower it to exercise
     * that path without a huge fixture.
     */
    internal var backgroundSearchThreshold: Long = WorkbookSearch.BACKGROUND_CELL_THRESHOLD
    private var findStrokes: List<KeyStroke> = emptyList()
    private var escStroke: KeyStroke? = null
    private var searchKeyFocusListener: FocusListener? = null
    private val headerSync = ChangeListener { syncHeaders() }
    private val LOG = Logger.getInstance(XlsEditorPanel::class.java)
    private val locale = Locale.getDefault()

    private var document: XlsDocument? = null
    private var editSession: EditSession? = null
    private var loadedStamp = -1L
    private var readOnly = false
    private var readOnlyBecauseOfSize = false
    private var saving = false
    private var busy = false
    private var lastModified = false
    private var externalWritePending = false
    private var externalChangeOnDisk = false
    private val writeListener = WorkbookWriteNotifier.Listener { written, origin ->
        onWorkbookWrittenElsewhere(written, origin)
    }
    private val fileWatcher = FileContentWatcher(listOf(file)) { onFileChangedOnDisk() }
    private var loadGeneration = 0
    private var zoom = 1f
    private var updatingUi = false
    private var disposed = false
    private var pendingState: XlsEditorState? = null

    /** Called by [XlsFileEditor] so the platform can update the tab's modified marker. */
    var onModifiedStateChanged: ((Boolean) -> Unit)? = null

    val isModified: Boolean get() = editSession?.isModified == true

    val hasPendingEdit: Boolean get() = grid.isEditing

    internal fun currentSessionForTests(): EditSession? = editSession

    internal fun editCellForTests(row: Int, col: Int, text: String): Boolean = commitCell(row, col, text)

    internal fun gridForTests(): XlsGridComponent = grid

    internal fun pasteForTests(): Boolean = pasteFromClipboard()

    internal fun pasteValuesForTests(): Boolean = pasteFromClipboard(PasteMode.VALUES_ONLY)

    internal fun pasteFormatForTests(): Boolean = pasteFromClipboard(PasteMode.FORMAT_ONLY)

    internal fun clearFormattingForTests(): Boolean = clearSelectionFormatting()

    internal fun clearContentsForTests(): Boolean = clearSelectionContents()

    internal fun undoForTests() = undo()

    internal fun tabsForTests(): XlsSheetTabs = tabs

    /** Status bar text, used to check the "changed on disk" conflict marker. */
    internal fun statusTextForTests(): String = statusLabel.text

    /** How many times the panel re-read the file; lets tests observe an external reload. */
    internal fun loadCountForTests(): Int = loadGeneration

    /** Renames without the inline editor; the structural render runs in the background. */
    internal fun renameSheetForTests(index: Int, name: String): Boolean = renameSheet(index, name)

    /** Adds a sheet like the "+" tab does, including the rename that follows it. */
    internal fun addSheetForTests() = addSheet()

    /** Deletes a sheet without the confirmation dialog. */
    internal fun deleteSheetForTests(index: Int) = deleteSheet(index, confirm = false)

    internal fun fileForTests(): VirtualFile = file

    internal fun toolbarForTests(): JComponent = toolbarPanel

    internal fun searchBarForTests(): XlsSearchBar = searchBar

    internal fun openSearchForTests() = openSearch()

    internal fun closeSearchForTests() = closeSearch()

    /** The hit count of the current search, or -1 when no result is stored. */
    internal fun searchCountForTests(): Int = searchResult?.size ?: -1

    internal fun currentSearchForTests(): Int = searchCurrent

    internal fun searchQueryForTests(): String = searchBar.query

    init {
        grid.onSelectionChanged = { updateStatus() }
        grid.onCellEditCommitted = { row, col, text -> commitCell(row, col, text) }
        grid.onClearSelection = { clearSelectionContents() }
        grid.onPaste = { pasteFromClipboard() }
        grid.onPasteValues = { pasteFromClipboard(PasteMode.VALUES_ONLY) }
        grid.onPasteFormat = { pasteFromClipboard(PasteMode.FORMAT_ONLY) }
        grid.onClipboardWarning = { showClipboardLimit() }
        grid.onUndo = { undo() }
        grid.onRedo = { redo() }
        grid.onRowHeaderClick = { row ->
            grid.selectRow(row)
            updateStatus()
        }
        grid.onColumnHeaderClick = { col ->
            grid.selectColumn(col)
            updateStatus()
        }
        grid.onPopup = { row, col, event -> showCellMenu(row, col, event) }
        rowHeader.onPopup = { row, event ->
            grid.selectRow(row)
            updateStatus()
            showRowMenu(row, event)
        }
        columnHeader.onPopup = { col, event ->
            grid.selectColumn(col)
            updateStatus()
            showColumnMenu(col, event)
        }
        searchBar.onChanged = { onSearchInputChanged() }
        searchBar.onNext = { navigateSearch(1) }
        searchBar.onPrevious = { navigateSearch(-1) }
        searchBar.onClose = { closeSearch() }
        grid.onFind = { openSearch() }
        // The active keymap can change while the editor is open; re-reading the find strokes
        // when the grid gets its focus back keeps the panel bindings in step (the grid rebinds
        // its own there). The panel itself never becomes the focus owner, so the listener
        // lives on the grid.
        val focusListener = object : FocusAdapter() {
            override fun focusGained(event: FocusEvent) {
                installSearchKeys()
            }
        }
        searchKeyFocusListener = focusListener
        grid.addFocusListener(focusListener)
        actionMap.put("xls-open-search", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = openSearch()
        })
        actionMap.put("xls-search-close", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = closeSearch()
        })
        installSearchKeys()
        add(createHeader(), BorderLayout.NORTH)
        add(createCards(), BorderLayout.CENTER)
        add(createTabs(), BorderLayout.SOUTH)
        installSheetShortcuts()
        applySettings()
        updateEditActions()
        WorkbookWriteNotifier.addListener(writeListener)
        load()
    }

    val preferredFocus: JComponent get() = grid

    // ------------------------------------------------------------------ UI construction

    /** The toolbar with the search bar hidden below it; [openSearch] shows the bar. */
    private fun createHeader(): JComponent {
        val panel = JPanel(BorderLayout())
        toolbarPanel = createToolbar()
        panel.add(toolbarPanel, BorderLayout.NORTH)
        searchBar.isVisible = false
        panel.add(searchBar, BorderLayout.SOUTH)
        headerPanel = panel
        return panel
    }

    private fun createToolbar(): JComponent {
        val panel = JPanel(XlsHeaderLayout(leftCount = 2))
        panel.border = JBUI.Borders.empty(4, 6)

        panel.add(JBLabel(XlsViewerBundle.message("toolbar.sheet")))
        sheetCombo.isFocusable = false
        sheetCombo.preferredSize = Dimension(JBUI.scale(190), sheetCombo.preferredSize.height)
        sheetCombo.addActionListener {
            if (updatingUi) return@addActionListener
            val item = sheetCombo.selectedItem as? SheetItem ?: return@addActionListener
            selectSheet(item.index)
        }
        panel.add(sheetCombo)

        configureIconButton(undoButton, AllIcons.Actions.Undo, "toolbar.undo") { undo() }
        configureIconButton(redoButton, AllIcons.Actions.Redo, "toolbar.redo") { redo() }
        configureIconButton(saveButton, AllIcons.Actions.MenuSaveall, "toolbar.save") { requestSave() }
        panel.add(undoButton)
        panel.add(redoButton)
        panel.add(saveButton)
        panel.add(createToolbarButton("\u2212", square = true, tooltipKey = "toolbar.zoomOut") { changeZoom(-1) })
        zoomLabel.horizontalAlignment = SwingConstants.CENTER
        zoomLabel.preferredSize = Dimension(JBUI.scale(52), zoomLabel.preferredSize.height)
        panel.add(zoomLabel)
        panel.add(createToolbarButton("+", square = true, tooltipKey = "toolbar.zoomIn") { changeZoom(1) })
        panel.add(gridlinesToggle)
        panel.add(colorsToggle)
        configureIconButton(reloadButton, AllIcons.Actions.Refresh, "toolbar.reload") { reloadRequested() }
        panel.add(reloadButton)
        configureIconButton(searchButton, AllIcons.Actions.Find, "toolbar.search") { openSearch() }
        panel.add(searchButton)
        panel.add(createToolbarButton(XlsViewerBundle.message("toolbar.openInSystem")) { openInSystem() })

        gridlinesToggle.isFocusable = false
        colorsToggle.isFocusable = false
        gridlinesToggle.addActionListener {
            if (updatingUi) return@addActionListener
            grid.gridlinesOverride = gridlinesToggle.isSelected
            rowHeader.repaint()
            columnHeader.repaint()
            persist()
        }
        colorsToggle.addActionListener {
            if (updatingUi) return@addActionListener
            settings.state.originalColors = colorsToggle.isSelected
            applyTheme()
            persist()
        }
        return panel
    }

    private fun createButton(text: String, action: () -> Unit): JButton {
        val button = JButton(text)
        button.isFocusable = false
        button.margin = Insets(2, 8, 2, 8)
        button.addActionListener { action() }
        return button
    }

    /** Text button in the header: flat, with the same hover and pressed feedback as the icons. */
    private fun createToolbarButton(
        text: String,
        square: Boolean = false,
        tooltipKey: String? = null,
        action: () -> Unit,
    ): XlsToolbarButton {
        val button = XlsToolbarButton(text, square)
        button.margin = JBUI.insets(2, 8)
        if (tooltipKey != null) {
            val tooltip = XlsViewerBundle.message(tooltipKey)
            button.toolTipText = tooltip
            button.accessibleContext.accessibleName = tooltip
        }
        button.addActionListener { action() }
        return button
    }

    /** Flat icon-only toolbar button with a localized tooltip and an accessible name. */
    private fun configureIconButton(button: XlsToolbarButton, icon: Icon, tooltipKey: String, action: () -> Unit) {
        val tooltip = XlsViewerBundle.message(tooltipKey)
        button.icon = icon
        button.isFocusable = false
        button.toolTipText = tooltip
        button.accessibleContext.accessibleName = tooltip
        button.margin = JBUI.insets(4)
        button.addActionListener { action() }
    }

    private fun createCards(): JComponent {
        scrollPane.setRowHeaderView(rowHeader)
        scrollPane.setColumnHeaderView(columnHeader)
        scrollPane.setCorner(JScrollPane.UPPER_LEFT_CORNER, corner)
        scrollPane.border = JBUI.Borders.empty()
        scrollPane.viewport.addChangeListener(headerSync)

        val gridCard = JPanel(BorderLayout())
        gridCard.add(scrollPane, BorderLayout.CENTER)
        gridCard.add(createStatusBar(), BorderLayout.SOUTH)

        cards.add(createLoadingCard(), CARD_LOADING)
        cards.add(createErrorCard(), CARD_ERROR)
        cards.add(gridCard, CARD_GRID)
        showCard(CARD_LOADING)
        return cards
    }

    private fun createLoadingCard(): JComponent {
        val panel = JPanel(BorderLayout())
        val label = JBLabel(XlsViewerBundle.message("loading"))
        label.horizontalAlignment = SwingConstants.CENTER
        panel.add(label, BorderLayout.CENTER)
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

        val buttons = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0))
        buttons.add(createButton(XlsViewerBundle.message("toolbar.reload")) { load() })
        buttons.add(createButton(XlsViewerBundle.message("toolbar.openInSystem")) { openInSystem() })
        copyCommandButton.isFocusable = false
        copyCommandButton.isVisible = false
        copyCommandButton.margin = Insets(2, 8, 2, 8)
        copyCommandButton.addActionListener { copyLfsCommand() }
        buttons.add(copyCommandButton)
        repairButton.isFocusable = false
        repairButton.isVisible = false
        repairButton.margin = Insets(2, 8, 2, 8)
        repairButton.addActionListener { repairStaleCopy() }
        buttons.add(repairButton)

        val panel = JPanel(BorderLayout(0, 12))
        panel.border = JBUI.Borders.empty(28)
        panel.add(body, BorderLayout.CENTER)
        panel.add(buttons, BorderLayout.SOUTH)
        return panel
    }

    private fun createTabs(): JComponent {
        tabs.onSelect = { index -> selectSheet(index) }
        tabs.onAddSheet = { addSheet() }
        tabs.onPopup = { index, event -> showSheetMenu(index, event) }
        tabs.onRenameCommitted = { index, name -> renameSheet(index, name) }
        tabs.theme = currentTheme()
        return tabs
    }

    private fun installSheetShortcuts() {
        val inputMap = getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_DOWN, InputEvent.CTRL_DOWN_MASK), "xls-next-sheet")
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_UP, InputEvent.CTRL_DOWN_MASK), "xls-previous-sheet")
        actionMap.put("xls-next-sheet", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = selectRelativeSheet(1)
        })
        actionMap.put("xls-previous-sheet", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = selectRelativeSheet(-1)
        })
    }

    private fun selectRelativeSheet(delta: Int) {
        val loaded = document ?: return
        val visible = loaded.sheets.filter { !it.hidden }
        if (visible.isEmpty()) return
        val current = visible.indexOfFirst { it.index == grid.sheet?.index }.let { if (it < 0) 0 else it }
        val next = Math.floorMod(current + delta, visible.size)
        selectSheet(visible[next].index)
    }

    private fun applySettings() {
        updatingUi = true
        colorsToggle.isSelected = settings.state.originalColors
        gridlinesToggle.isSelected = settings.state.showGridlines
        updatingUi = false
        applyTheme()
    }

    private fun applyTheme() {
        val theme = currentTheme()
        grid.setTheme(theme)
        tabs.theme = theme
        rowHeader.repaint()
        columnHeader.repaint()
        corner.repaint()
        tabs.repaint()
        grid.repaint()
    }

    private fun currentTheme(): XlsTheme = XlsTheme.current(colorsToggle.isSelected)

    private fun showCard(name: String) {
        (cards.layout as CardLayout).show(cards, name)
    }

    private fun syncHeaders() {
        val position = scrollPane.viewport.viewPosition
        scrollPane.rowHeader?.viewPosition = Point(0, position.y)
        scrollPane.columnHeader?.viewPosition = Point(position.x, 0)
    }

    // ------------------------------------------------------------------ search

    /**
     * Shows the search bar. When it was hidden, the query is prefilled with the text of the
     * active cell (an empty cell keeps the previous query) and the search runs at once; a bar
     * that is already open only takes the focus back, so the typed query is never overwritten.
     */
    private fun openSearch() {
        if (document == null) return
        if (searchBar.isVisible) {
            searchBar.focusQuery()
            return
        }
        val activeText = grid.activeCellModel()?.text
        if (!activeText.isNullOrEmpty()) searchBar.setQuery(activeText)
        searchBar.isVisible = true
        headerPanel?.revalidate()
        installSearchEscape(true)
        searchBar.focusQuery(selectAll = true)
        if (searchBar.query.isNotEmpty()) scheduleSearch(jump = true) else clearSearch()
    }

    /** Hides the bar and drops every mark; the query text is kept for the next open. */
    private fun closeSearch() {
        resetSearch()
        grid.requestFocusInWindow()
    }

    /** The query text changed or a toggle was clicked. */
    private fun onSearchInputChanged() {
        if (searchBar.query.isEmpty()) clearSearch() else scheduleSearch(jump = true)
    }

    /** Drops the search state but keeps the bar visible; the query text stays in the field. */
    private fun clearSearch() {
        cancelSearch()
        searchResult = null
        searchCurrent = -1
        grid.clearSearchMarks()
        searchBar.clearStatus()
    }

    /** Drops the search state and hides the bar; the query text is kept for the next open. */
    private fun resetSearch() {
        clearSearch()
        searchBar.isVisible = false
        installSearchEscape(false)
        headerPanel?.revalidate()
    }

    private fun cancelSearch() {
        searchGeneration++
        searchIndicator?.cancel()
        searchIndicator = null
    }

    /**
     * Runs the search over a snapshot of the document, the query and the toggles. Small areas
     * are scanned on the calling thread; larger ones run in a background task whose indicator
     * doubles as the cancel flag, together with the generation guard.
     */
    private fun scheduleSearch(jump: Boolean) {
        val doc = document ?: return
        val query = searchBar.query
        if (query.isEmpty()) return
        val matchCase = searchBar.matchCase
        val wholeBook = searchBar.entireBook
        val sheetIndex = grid.sheet?.index ?: return
        val generation = ++searchGeneration
        searchIndicator?.cancel()
        searchIndicator = null
        if (WorkbookSearch.estimatedCells(doc, wholeBook, sheetIndex) <= backgroundSearchThreshold) {
            val result = WorkbookSearch.find(doc, query, matchCase, wholeBook, sheetIndex) ?: return
            if (disposed || generation != searchGeneration) return
            applySearchResult(result, jump)
            return
        }
        searchBar.showSearching()
        object : Task.Backgroundable(project, XlsViewerBundle.message("search.task.title"), true) {
            private var result: SearchResult? = null

            override fun run(indicator: ProgressIndicator) {
                // A newer search may have replaced this one before the task ever started.
                if (disposed || generation != searchGeneration) return
                searchIndicator = indicator
                result = try {
                    WorkbookSearch.find(
                        doc,
                        query,
                        matchCase,
                        wholeBook,
                        sheetIndex,
                        isCanceled = { indicator.isCanceled || generation != searchGeneration },
                        onProgress = { name, fraction ->
                            indicator.text = XlsViewerBundle.message("search.task.sheet", name)
                            indicator.fraction = fraction.coerceIn(0.0, 1.0)
                        },
                    )
                } catch (canceled: ProcessCanceledException) {
                    null
                }
            }

            override fun onSuccess() {
                if (generation != searchGeneration) return
                searchIndicator = null
                if (disposed) return
                val done = result ?: return
                applySearchResult(done, jump)
            }

            override fun onThrowable(error: Throwable) {
                if (generation != searchGeneration) return
                searchIndicator = null
                if (error is ProcessCanceledException) return
                if (!disposed) {
                    LOG.warn("XLS editor: search failed for ${file.path}", error)
                }
            }
        }.queue()
    }

    private fun applySearchResult(result: SearchResult, jump: Boolean) {
        // The previous key is taken from the OLD result: mixing the old index with the new
        // array would keep whatever sits at that index in the new result, not the match.
        val previousKey = searchResult
            ?.takeIf { searchCurrent in it.matches.indices }
            ?.let { it.matches[searchCurrent] }
        searchResult = result
        if (result.size == 0) {
            searchCurrent = -1
            grid.clearSearchMarks()
            searchBar.showNoMatches()
            return
        }
        var at = if (!jump && previousKey != null) Arrays.binarySearch(result.matches, previousKey) else -1
        if (at < 0) {
            // The first hit at or after the cursor, wrapping to the first hit at the end.
            val target = SearchResult.pack(
                grid.sheet?.index ?: SearchResult.sheetOf(result.matches[0]),
                grid.activeRow,
                grid.activeCol.toLong(),
            )
            at = Arrays.binarySearch(result.matches, target)
            if (at < 0) at = -at - 1
            if (at >= result.size) at = 0
        }
        searchCurrent = at
        updateSearchHighlights()
        updateSearchCounter()
        if (jump) jumpToMatch(searchCurrent)
    }

    /** Points the grid at the hits of the shown sheet; the active hit is marked only when it is on that sheet. */
    private fun updateSearchHighlights() {
        val result = searchResult
        val sheet = grid.sheet
        if (result == null || sheet == null) {
            grid.clearSearchMarks()
            return
        }
        grid.searchMatches = WorkbookSearch.cellKeysOfSheet(result, sheet.index)
        grid.currentSearchMatch = if (searchCurrent in result.matches.indices) {
            val key = result.matches[searchCurrent]
            if (SearchResult.sheetOf(key) == sheet.index) {
                CellRange.keyOf(SearchResult.rowOf(key), SearchResult.colOf(key).toInt())
            } else {
                null
            }
        } else {
            null
        }
    }

    private fun updateSearchCounter() {
        val result = searchResult
        if (result == null) {
            searchBar.clearStatus()
        } else if (result.size == 0) {
            searchBar.showNoMatches()
        } else {
            searchBar.showResult(searchCurrent + 1, result.size, result.truncated)
        }
    }

    /**
     * Selects the hit at [index]. A hidden sheet is selected like any other (the tabs show it);
     * [searchJumping] keeps the sheet hook from re-running the search on the way in. The marks
     * are re-applied after the jump because setSheet/updateSheet dropped them.
     */
    private fun jumpToMatch(index: Int) {
        val result = searchResult ?: return
        if (index < 0 || index >= result.size) return
        searchJumping = true
        try {
            val key = result.matches[index]
            val sheet = SearchResult.sheetOf(key)
            val row = SearchResult.rowOf(key)
            val col = SearchResult.colOf(key).toInt()
            if (grid.sheet?.index != sheet) {
                selectSheet(sheet, row, col)
            } else {
                grid.selectCell(row, col)
            }
            updateSearchHighlights()
            updateSearchCounter()
        } finally {
            searchJumping = false
        }
    }

    /** Cyclic ‹ › navigation over the hits of the current result. */
    private fun navigateSearch(delta: Int) {
        val result = searchResult ?: return
        if (result.size == 0) return
        if (searchCurrent < 0 || searchCurrent >= result.size) return
        searchCurrent = Math.floorMod(searchCurrent + delta, result.size)
        jumpToMatch(searchCurrent)
    }

    /**
     * Re-points the search after the shown sheet changed: the whole-book marks move to the new
     * sheet, a scoped search re-runs on it and jumps to its first hit.
     */
    private fun onShownSheetChanged() {
        if (searchJumping || !searchBar.isVisible) return
        if (searchBar.query.isEmpty()) return
        if (searchBar.entireBook) {
            updateSearchHighlights()
        } else {
            scheduleSearch(jump = true)
        }
    }

    /** A document change (cell edit, paste, undo/redo, structural render, save re-parse) re-runs the search without moving the selection. */
    private fun onSearchDocumentChanged() {
        if (!searchBar.isVisible || searchBar.query.isEmpty()) return
        scheduleSearch(jump = false)
    }

    /** Binds the IDE find strokes on the panel; re-installing removes the previous ones first. */
    private fun installSearchKeys() {
        val inputMap = getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        for (stroke in findStrokes) inputMap.remove(stroke)
        findStrokes = XlsKeyBindings.fromPlatform().find
        for (stroke in findStrokes) inputMap.put(stroke, "xls-open-search")
    }

    private fun uninstallSearchKeys() {
        val inputMap = getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        for (stroke in findStrokes) inputMap.remove(stroke)
        findStrokes = emptyList()
        installSearchEscape(false)
    }

    /** The Esc binding lives only while the bar is open, so it never steals Esc from anything else. */
    private fun installSearchEscape(install: Boolean) {
        val inputMap = getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        val stroke = escStroke ?: KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0).also { escStroke = it }
        if (install) inputMap.put(stroke, "xls-search-close") else inputMap.remove(stroke)
    }

    // ------------------------------------------------------------------ loading

    private fun load() {
        val generation = ++loadGeneration
        resetSearch()
        editSession = null
        document = null
        grid.workbookId = null
        grid.spareTail = false
        grid.editingEnabled = false
        tabs.editingEnabled = false
        syncModifiedState()
        updateEditActions()
        showCard(CARD_LOADING)
        object : Task.Backgroundable(project, XlsViewerBundle.message("task.reading"), false) {
            private var result: XlsDocument? = null
            private var source: ByteArray? = null
            private var failure: Throwable? = null
            private var staleCopy = false

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                val startedAt = System.nanoTime()
                try {
                    val bytes = readSource()
                    val readAt = System.nanoTime()
                    try {
                        result = parseWorkbook(bytes, indicator)
                    } catch (first: Throwable) {
                        if (!canBeStaleCopy(first)) throw first
                        // A failed save can leave the VFS with the new content and the old
                        // length, and neither a refresh nor "Reload All from Disk" drops that
                        // copy. Check the file on disk: when it parses, only the IDE copy is
                        // stale, and the user can repair it from the error card. The plugin only
                        // ever saves files it may edit, so larger workbooks are not diagnosed.
                        val diskBytes = if (bytes.size.toLong() <= WorkbookFileWriter.MAX_EDITABLE_BYTES) readSourceFromDisk() else null
                        if (diskBytes == null) throw first
                        try {
                            parseWorkbook(diskBytes, indicator)
                        } catch (canceled: ProcessCanceledException) {
                            throw canceled
                        } catch (second: Throwable) {
                            throw first
                        }
                        LOG.info("XLS editor: the cached copy of ${file.path} is stale, the disk copy is fine")
                        staleCopy = true
                        return
                    }
                    source = bytes
                    val parsedAt = System.nanoTime()
                    LOG.info(
                        "XLS editor: ${file.path}, ${bytes.size} B, read ${(readAt - startedAt) / 1_000_000} ms, " +
                            "parsed ${(parsedAt - readAt) / 1_000_000} ms, ${result?.sheets?.size ?: 0} sheet(s)",
                    )
                } catch (throwable: Throwable) {
                    failure = throwable
                    LOG.warn("XLS editor failed to read ${file.path}", throwable)
                }
            }

            override fun onSuccess() {
                if (disposed || generation != loadGeneration) return
                if (staleCopy) {
                    showStaleCache()
                    return
                }
                val loaded = result
                val bytes = source
                val error = failure
                if (loaded != null && bytes != null) {
                    onDocumentLoaded(loaded, bytes)
                } else if (error != null) {
                    showError(error)
                }
            }
        }.queue()
    }

    private fun readSource(): ByteArray =
        ApplicationManager.getApplication().runReadAction(Computable { file.contentsToByteArray() })

    /**
     * Reads the file straight from the local file system, bypassing the VFS content cache. The
     * cache can keep the bytes of a failed save cut to the previous length, and a plain refresh
     * keeps that copy: the failed write resets the recorded timestamp to the disk one, so the
     * refresh sees no change. Returns null for non-local files and on I/O errors.
     */
    private fun readSourceFromDisk(): ByteArray? {
        val path = ApplicationManager.getApplication().runReadAction(Computable {
            if (file.isValid && file.isInLocalFileSystem) runCatching { file.toNioPath() }.getOrNull() else null
        }) ?: return null
        return runCatching { Files.readAllBytes(path) }
            .onFailure { LOG.info("XLS editor: cannot read ${file.path} from disk: ${it.message}") }
            .getOrNull()
    }

    private fun parseWorkbook(bytes: ByteArray, indicator: ProgressIndicator): XlsDocument =
        WorkbookParser.open(bytes, locale) { name ->
            indicator.text = XlsViewerBundle.message("task.sheet", name)
        }

    /**
     * A parse failure may come from a stale VFS copy: when a content write fails halfway, the
     * VFS can keep the new bytes together with the previous length. Encrypted workbooks and Git
     * LFS pointers are recognised by their content and cannot be fixed by re-reading the file.
     */
    private fun canBeStaleCopy(error: Throwable): Boolean =
        error is WorkbookParseException &&
            error !is WorkbookEncryptedException &&
            error !is XlsLfsPointerException

    /**
     * Repairs the stale VFS copy the way a manual "copy the file over itself" does: writing the
     * disk bytes through [VirtualFile.setBinaryContent] replaces the cached content, and the VFS
     * then takes the length and timestamp from the file on disk. The disk may still be locked, in
     * which case only the cached copy is rewritten; [load] tells whether that was enough.
     */
    private fun repairStaleCopy() {
        if (busy || saving || disposed) return
        busy = true
        repairButton.isEnabled = false
        updateEditActions()
        object : Task.Backgroundable(project, XlsViewerBundle.message("task.repairing"), false) {
            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                val bytes = readSourceFromDisk() ?: return
                try {
                    // This is a VFS write of our own, not an external change.
                    WorkbookWriteNotifier.beginWrite(file)
                    try {
                        ApplicationManager.getApplication().runWriteAction {
                            file.setBinaryContent(bytes)
                        }
                    } finally {
                        WorkbookWriteNotifier.endWrite(file)
                    }
                    LOG.info("XLS editor: rewrote ${file.path} to repair the cached copy")
                } catch (throwable: Throwable) {
                    // The disk write may fail again (read-only or locked), but the cached content
                    // is replaced before the write, so the repair may still have succeeded.
                    LOG.info("XLS editor: repair write of ${file.path} failed: ${throwable.message}")
                }
            }

            override fun onSuccess() {
                busy = false
                if (disposed) return
                load()
            }

            override fun onThrowable(error: Throwable) {
                busy = false
                if (disposed) return
                LOG.warn("XLS editor: cannot repair the cached copy of ${file.path}", error)
                load()
            }
        }.queue()
    }

    private fun onDocumentLoaded(loaded: XlsDocument, bytes: ByteArray) {
        externalChangeOnDisk = false
        externalWritePending = false
        loadedStamp = file.modificationStamp
        val truncated = loaded.warnings.any { it.contains("too large", ignoreCase = true) }
        readOnlyBecauseOfSize = bytes.size > WorkbookFileWriter.MAX_EDITABLE_BYTES || truncated
        readOnly = !canEdit(file) || readOnlyBecauseOfSize
        // The session keeps one empty spare row and column at the end of every sheet, so a new
        // row or column can be typed or pasted in place instead of running a structural edit.
        // Read-only workbooks keep the exact extent of the file.
        editSession = EditSession(locale, bytes, loaded, spareTail = !readOnly)
        document = editSession?.document ?: loaded
        grid.workbookId = editSession?.id
        grid.date1904 = loaded.date1904
        grid.spareTail = !readOnly
        grid.spareTailMaxRows = loaded.maxRows
        grid.spareTailMaxCols = loaded.maxCols
        grid.editingEnabled = !readOnly
        refreshSheetList()

        if (loaded.sheets.isEmpty()) {
            showError(WorkbookParseException(XlsViewerBundle.message("error.empty")))
            return
        }

        val saved = settings.fileState(file.path)
        val pending = pendingState
        zoom = (pending?.zoom ?: saved?.zoom ?: 1f).coerceIn(MIN_ZOOM, MAX_ZOOM)
        updateZoomLabel()
        val savedSheet = (pending?.sheet ?: saved?.sheet)?.takeIf { candidate ->
            loaded.sheets.any { it.index == candidate }
        }
        selectSheet(
            savedSheet ?: loaded.firstVisibleSheet,
            pending?.row ?: saved?.row ?: 0,
            pending?.col ?: saved?.col ?: 0,
        )
        pendingState = null
        showCard(CARD_GRID)
        syncModifiedState()
        updateEditActions()
    }

    private fun showError(throwable: Throwable) {
        resetDocumentAfterFailure()
        copyCommandButton.isVisible = throwable is XlsLfsPointerException
        repairButton.isVisible = false
        val (title, text) = describeError(throwable)
        LOG.warn("XLS editor error: ${throwable.message}", throwable)
        errorTitle.text = title
        errorText.text = text
        errorText.caretPosition = 0
        showCard(CARD_ERROR)
        updateEditActions()
    }

    /**
     * The workbook on disk is fine, but the VFS serves a stale copy of it, which a normal refresh
     * cannot drop. Offer the explicit repair instead of silently reading from disk.
     */
    private fun showStaleCache() {
        resetDocumentAfterFailure()
        copyCommandButton.isVisible = false
        repairButton.isVisible = true
        repairButton.isEnabled = true
        errorTitle.text = XlsViewerBundle.message("error.staleCache.title")
        errorText.text = XlsViewerBundle.message("error.staleCache.text")
        errorText.caretPosition = 0
        showCard(CARD_ERROR)
        updateEditActions()
    }

    private fun resetDocumentAfterFailure() {
        editSession = null
        grid.workbookId = null
        grid.spareTail = false
        grid.editingEnabled = false
        tabs.editingEnabled = false
        readOnly = true
        readOnlyBecauseOfSize = false
    }

    private fun copyLfsCommand() {
        CopyPasteManager.getInstance().setContents(StringSelection(LfsPointer.FETCH_COMMAND))
    }

    private fun describeError(throwable: Throwable): Pair<String, String> = when (throwable) {
        is XlsLfsPointerException -> XlsViewerBundle.message("error.lfs.title") to
            XlsViewerBundle.message(
                "error.lfs.text",
                throwable.oid ?: "?",
                throwable.size?.toString() ?: "?",
            )

        is WorkbookEncryptedException -> XlsViewerBundle.message("error.encrypted.title") to
            XlsViewerBundle.message("error.encrypted.text")

        is WorkbookDamagedException -> XlsViewerBundle.message("error.damaged.title") to
            XlsViewerBundle.message("error.damaged.text")

        is NotAnExcelFileException -> XlsViewerBundle.message("error.notExcel.title") to
            XlsViewerBundle.message("error.notExcel.text")

        else -> XlsViewerBundle.message("error.generic.title") to
            (throwable.message ?: throwable.javaClass.simpleName)
    }

    // ------------------------------------------------------------------ sheets and zoom

    private fun selectSheet(sheetIndex: Int, row: Int = 0, col: Int = 0) {
        if (grid.isEditing && !grid.commitEdit()) return
        val loaded = document ?: run {
            pendingState = XlsEditorState(sheetIndex, row, col, zoom)
            return
        }
        val sheet = loaded.sheets.firstOrNull { it.index == sheetIndex } ?: return
        scrollPane.viewport.viewPosition = Point(0, 0)
        grid.setSheet(sheet, zoom)
        grid.gridlinesOverride = null
        grid.setTheme(currentTheme())
        rowHeader.revalidate()
        columnHeader.revalidate()
        corner.revalidate()
        grid.selectCell(row, col)
        syncTabs(sheet.index)
        syncGridlines()
        updateStatus()
        rowHeader.repaint()
        columnHeader.repaint()
        tabs.repaint()
        persist()
        onShownSheetChanged()
    }

    private fun syncTabs(index: Int) {
        tabs.selectedIndex = index
        updatingUi = true
        for (itemIndex in 0 until sheetCombo.itemCount) {
            if (sheetCombo.getItemAt(itemIndex).index == index) {
                sheetCombo.selectedIndex = itemIndex
                break
            }
        }
        updatingUi = false
    }

    /**
     * Rebuilds the sheet tabs and the sheet picker after the set of worksheets changed. The
     * caller selects the sheet to show afterwards; [XlsSheetTabs] keeps its own scroll offset
     * and cancels an open rename, because both refer to the old sheet indexes.
     */
    private fun refreshSheetList() {
        val loaded = document ?: return
        updatingUi = true
        sheetCombo.removeAllItems()
        for (sheet in loaded.sheets) {
            sheetCombo.addItem(SheetItem(sheet.index, sheet.name, sheet.hidden))
        }
        updatingUi = false
        tabs.sheets = loaded.sheets.map { SheetTab(it.index, it.name, it.hidden, tabColor = it.tabColor) }
        tabs.editingEnabled = !readOnly
        tabs.theme = currentTheme()
        // Rebuilding the combo resets its selection; keep it on the sheet the grid shows.
        grid.sheet?.let { syncTabs(it.index) }
    }

    private fun syncGridlines() {
        updatingUi = true
        gridlinesToggle.isSelected = grid.gridlinesVisible()
        updatingUi = false
    }

    private fun changeZoom(direction: Int) {
        val current = ZOOM_LEVELS.indexOfFirst { it == zoom }.let { if (it >= 0) it else ZOOM_LEVELS.indexOfFirst { it == 1f } }
        val next = (current + direction).coerceIn(0, ZOOM_LEVELS.size - 1)
        zoom = ZOOM_LEVELS[next]
        grid.setZoom(zoom)
        updateZoomLabel()
        rowHeader.revalidate()
        columnHeader.revalidate()
        corner.revalidate()
        rowHeader.repaint()
        columnHeader.repaint()
        persist()
    }

    private fun updateZoomLabel() {
        zoomLabel.text = "${(zoom * 100).roundToInt()}%"
    }

    // ------------------------------------------------------------------ status and persistence

    private fun updateStatus() {
        val cell = grid.activeCellModel()
        val address = cellAddress(grid.activeRow, grid.activeCol)
        statusLabel.text = if (cell == null) {
            address
        } else {
            buildString {
                append(address)
                append("  ")
                append(XlsViewerBundle.message("status.kind.${cell.kind.name}"))
                val value = cell.text.replace('\n', ' ')
                if (value.isNotEmpty()) {
                    append(": ")
                    append(if (value.length > 160) value.take(157) + "\u2026" else value)
                }
                val formula = cell.formula
                if (!formula.isNullOrEmpty()) {
                    append("   =")
                    append(formula)
                }
            }
        }
        val state = when {
            readOnlyBecauseOfSize -> XlsViewerBundle.message("status.readOnlyLarge")
            readOnly -> XlsViewerBundle.message("status.readOnly")
            isModified && externalChangeOnDisk -> XlsViewerBundle.message("status.modified.external")
            isModified -> XlsViewerBundle.message("status.modified")
            else -> null
        }
        if (state != null) {
            statusLabel.text = statusLabel.text + "   \u00b7   " + state
        }
        rowHeader.repaint()
        columnHeader.repaint()
    }

    /**
     * Another view of the file (the diff viewer, a second editor, the cache repair) replaced it.
     * Without unsaved changes the editor reloads at once; with unsaved changes the conflict is
     * shown in the status bar and the save dialog asks before the journal is written over it.
     */
    private fun onWorkbookWrittenElsewhere(written: VirtualFile, origin: Any?) {
        if (disposed || written != file || origin === this) return
        if (busy || saving) {
            externalWritePending = true
            return
        }
        if (isModified) {
            LOG.info("XLS editor: ${file.path} changed on disk, unsaved changes are kept")
            externalChangeOnDisk = true
            updateStatus()
        } else {
            LOG.info("XLS editor: reloading ${file.path} after an external write")
            reloadFromDisk()
        }
    }

    /**
     * The file was replaced outside this IDE: a revert in the Local Changes tool window, a
     * `git checkout` or another tool. The VFS event arrives after the refresh, so the editor
     * re-reads the new bytes; with unsaved changes the journal is kept and the conflict is shown
     * in the status bar (the next save asks before overwriting).
     */
    private fun onFileChangedOnDisk() {
        if (disposed) return
        if (busy || saving) {
            externalWritePending = true
            return
        }
        if (file.modificationStamp == loadedStamp) return
        if (isModified) {
            LOG.info("XLS editor: ${file.path} changed outside the IDE, unsaved changes are kept")
            externalChangeOnDisk = true
            updateStatus()
        } else {
            LOG.info("XLS editor: reloading ${file.path} after an external change")
            reloadFromDisk()
        }
    }

    /** Applies a write that arrived while a save or a structural render was running. */
    private fun applyPendingExternalWrite() {
        if (!externalWritePending || disposed) return
        if (busy || saving) return
        externalWritePending = false
        if (isModified) {
            externalChangeOnDisk = true
            updateStatus()
        } else {
            reloadFromDisk()
        }
    }

    // ------------------------------------------------------------------ editing

    fun commitPendingEdit() {
        if (grid.isEditing) grid.commitEdit()
    }

    fun discardChanges() {
        grid.cancelEdit()
        val session = editSession ?: return
        document = session.discardChanges()
        externalChangeOnDisk = false
        externalWritePending = false
        refreshSheet(session)
        refreshSheetList()
        syncModifiedState()
        updateEditActions()
        updateStatus()
    }

    fun requestSave() {
        if (!editableNow()) return
        if (!grid.commitEdit()) return
        val session = editSession ?: return
        if (!session.isModified) return
        if (!confirmRewrite()) return
        if (!ensureWritable()) return
        if (!checkExternalChangeBeforeSave()) return

        val source = session.baselineBytes
        val edits = session.journalSnapshot()
        saving = true
        updateEditActions()
        object : Task.Backgroundable(project, XlsViewerBundle.message("edit.save.title"), false) {
            private var rendered: RenderedWorkbook? = null
            private var failure: Throwable? = null

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                try {
                    val bytes = WorkbookWriter.render(source, edits, locale)
                    val document = runCatching { WorkbookParser.open(bytes, locale) }.getOrNull()
                    rendered = RenderedWorkbook(bytes, document)
                } catch (canceled: ProcessCanceledException) {
                    throw canceled
                } catch (throwable: Throwable) {
                    failure = throwable
                }
            }

            override fun onSuccess() {
                saving = false
                if (disposed) return
                try {
                    val result = rendered
                    if (result == null) {
                        showEditError(failure)
                        updateEditActions()
                        return
                    }
                    if (!checkExternalChangeBeforeSave() || !writeBytes(result.bytes)) {
                        updateEditActions()
                        return
                    }
                    session.commitSave(result.bytes, result.document)
                    loadedStamp = file.modificationStamp
                    externalChangeOnDisk = false
                    externalWritePending = false
                    if (result.document != null) refreshSheet(session)
                    syncModifiedState()
                    updateEditActions()
                    updateStatus()
                } finally {
                    applyPendingExternalWrite()
                }
            }

            override fun onThrowable(error: Throwable) {
                saving = false
                if (!disposed) showEditError(error)
                updateEditActions()
                applyPendingExternalWrite()
            }
        }.queue()
    }

    /** Synchronous save used when the tab or project is being closed. */
    fun saveBlocking(): Boolean {
        if (readOnly || busy || saving) return false
        if (!grid.commitEdit()) return false
        val session = editSession ?: return true
        if (!session.isModified) return true
        if (!confirmRewrite()) return false
        if (!ensureWritable()) return false
        if (!checkExternalChangeBeforeSave()) return false

        val source = session.baselineBytes
        val edits = session.journalSnapshot()
        val result = try {
            ProgressManager.getInstance().runProcessWithProgressSynchronously(
                ThrowableComputable<RenderedWorkbook, RuntimeException> {
                    val bytes = WorkbookWriter.render(source, edits, locale)
                    RenderedWorkbook(bytes, runCatching { WorkbookParser.open(bytes, locale) }.getOrNull())
                },
                XlsViewerBundle.message("edit.save.title"),
                false,
                project,
            )
        } catch (throwable: Throwable) {
            showEditError(throwable)
            return false
        }

        if (!checkExternalChangeBeforeSave() || !writeBytes(result.bytes)) return false
        session.commitSave(result.bytes, result.document)
        loadedStamp = file.modificationStamp
        externalChangeOnDisk = false
        externalWritePending = false
        if (result.document != null) refreshSheet(session)
        syncModifiedState()
        updateEditActions()
        updateStatus()
        applyPendingExternalWrite()
        return true
    }

    private fun commitCell(row: Int, col: Int, text: String): Boolean {
        val session = editSession ?: return false
        if (!editableNow()) return false
        val sheet = grid.sheet ?: return false
        val current = sheet.cell(row, col)
        // An unchanged formula cell must not be replaced by its displayed value.
        if (current?.formula != null && text == current.text) return true
        val style = sheet.styles[current?.styleId ?: 0]
        return when (val result = CellValueParser(locale).parse(text, style)) {
            is CellParseResult.Success -> {
                session.applyCell(sheet.index, row, col, result.value)
                refreshSheet(session, structural = false)
                updateAfterEdit()
                true
            }

            CellParseResult.FormulaNotSupported -> {
                Messages.showWarningDialog(
                    project,
                    XlsViewerBundle.message("edit.formula.notSupported"),
                    XlsViewerBundle.message("edit.title"),
                )
                false
            }
        }
    }

    private fun clearSelectionContents(): Boolean {
        if (!editableNow()) return false
        if (!grid.commitEdit()) return false
        val session = editSession ?: return false
        val sheet = grid.sheet ?: return false
        val selection = grid.selection
        val changed = session.applyClearValues(
            sheet.index,
            selection.startRow,
            selection.endRow,
            selection.startCol,
            selection.endCol,
        )
        if (changed) {
            refreshSheet(session, structural = false)
            updateAfterEdit()
        }
        return changed
    }

    private fun clearSelectionFormatting(): Boolean {
        if (!editableNow()) return false
        if (!grid.commitEdit()) return false
        val session = editSession ?: return false
        val sheet = grid.sheet ?: return false
        val selection = grid.selection
        val changed = session.applyClearFormat(
            sheet.index,
            selection.startRow,
            selection.endRow,
            selection.startCol,
            selection.endCol,
        )
        if (changed) {
            refreshSheet(session, structural = false)
            updateAfterEdit()
        }
        return changed
    }

    /**
     * Pastes the clipboard at the top-left corner of the selection.
     *
     * [PasteMode.ALL] takes values and formatting: a block copied from this workbook reuses its
     * style records, a block from another workbook (or from Excel, LibreOffice, Google Sheets)
     * carries its formatting as an HTML table or as a portable description. [PasteMode.VALUES_ONLY]
     * keeps the target formatting, [PasteMode.FORMAT_ONLY] keeps the target values.
     */
    private fun pasteFromClipboard(mode: PasteMode = PasteMode.ALL): Boolean {
        if (!editableNow()) return false
        if (!grid.commitEdit()) return false
        val session = editSession ?: return false
        val sheet = grid.sheet ?: return false
        val targetRow = grid.selection.startRow
        val targetCol = grid.selection.startCol
        val block = XlsClipboard.readBlock()
        val result = if (block != null) {
            val sameWorkbook = block.workbookId != null && block.workbookId == session.id
            session.applyPaste(sheet.index, targetRow, targetCol, block, sameWorkbook, mode)
        } else {
            val html = XlsClipboard.readHtml()
            val table = html?.let { HtmlClipboard.decode(it, locale) }
            if (html != null && table == null) {
                LOG.debug("XLS viewer: the clipboard HTML could not be parsed (${html.length} chars)")
            } else if (table != null && table.rows.all { row -> row.all { it.style == null } }) {
                // A table without any styling is legitimate (plain HTML), so this is a hint for
                // debugging an unexpected result rather than a warning.
                LOG.debug("XLS viewer: the clipboard HTML has no cell formatting: ${html?.take(500)}")
            }
            if (table != null) {
                session.applyHtml(sheet.index, targetRow, targetCol, table, mode)
            } else {
                if (mode == PasteMode.FORMAT_ONLY) return false
                val text = XlsClipboard.readText() ?: return false
                pasteText(session, sheet.index, targetRow, targetCol, text)
            }
        } ?: return false

        refreshSheet(session, structural = false)
        grid.selectArea(result.range)
        updateAfterEdit()
        if (result.clipped) {
            Messages.showWarningDialog(
                project,
                XlsViewerBundle.message("edit.paste.clipped"),
                XlsViewerBundle.message("edit.title"),
            )
        }
        return true
    }

    private fun pasteText(
        session: EditSession,
        sheetIndex: Int,
        targetRow: Int,
        targetCol: Int,
        text: String,
    ): EditSession.PasteResult? {
        val rows = TsvCodec.decode(text)
        if (rows.isEmpty()) return null
        val width = rows.maxOf { it.size }
        if (width <= 0) return null
        if (rows.size.toLong() * width > ClipboardBlock.MAX_CELLS) {
            showClipboardLimit()
            return null
        }
        val sheet = session.document.sheets.firstOrNull { it.index == sheetIndex } ?: return null
        val parser = CellValueParser(locale)
        var rejectedFormula = false
        val values = rows.mapIndexed { rowOffset, cells ->
            cells.mapIndexed { colOffset, cellText ->
                val existing = sheet.cell(targetRow + rowOffset, targetCol + colOffset)
                val style = sheet.styles[existing?.styleId ?: 0]
                when (val parsed = parser.parsePasted(cellText, style)) {
                    is CellParseResult.Success -> parsed.value
                    CellParseResult.FormulaNotSupported -> {
                        rejectedFormula = true
                        CellValue.Text(cellText)
                    }
                }
            }
        }
        if (rejectedFormula) {
            Messages.showWarningDialog(
                project,
                XlsViewerBundle.message("edit.paste.formula"),
                XlsViewerBundle.message("edit.title"),
            )
        }
        return session.applyValues(sheetIndex, targetRow, targetCol, values)
    }

    private fun showClipboardLimit() {
        Messages.showWarningDialog(
            project,
            XlsViewerBundle.message("edit.paste.tooLarge", ClipboardBlock.MAX_CELLS),
            XlsViewerBundle.message("edit.title"),
        )
    }

    private fun undo() {
        if (!editableNow()) return
        if (!grid.commitEdit()) return
        val session = editSession ?: return
        when (val plan = session.planUndo()) {
            null -> return
            is UndoPlan.Cell -> {
                if (session.commitUndoCell(plan.entry)) {
                    refreshSheet(session, structural = false)
                    updateAfterEdit()
                }
            }

            is UndoPlan.Block -> {
                if (session.commitUndoBlock(plan.entry)) {
                    refreshSheet(session, structural = false)
                    updateAfterEdit()
                }
            }

            is UndoPlan.Render -> renderInBackground(
                plan.edits,
                XlsViewerBundle.message("edit.undo.title"),
            ) { newDocument ->
                session.commitUndoRender(plan.entry, newDocument)
                refreshSheet(session)
                if (plan.entry.edit.isSheetEdit()) refreshSheetList()
                updateAfterEdit()
            }
        }
    }

    private fun redo() {
        if (!editableNow()) return
        if (!grid.commitEdit()) return
        val session = editSession ?: return
        when (val plan = session.planRedo()) {
            null -> return
            is RedoPlan.Cell -> {
                if (session.commitRedoCell(plan.entry)) {
                    refreshSheet(session, structural = false)
                    updateAfterEdit()
                }
            }

            is RedoPlan.Block -> {
                if (session.commitRedoBlock(plan.entry)) {
                    refreshSheet(session, structural = false)
                    updateAfterEdit()
                }
            }

            is RedoPlan.Render -> renderInBackground(
                plan.edits,
                XlsViewerBundle.message("edit.redo.title"),
            ) { newDocument ->
                session.commitRedoRender(plan.entry, newDocument)
                refreshSheet(session)
                if (plan.entry.edit.isSheetEdit()) refreshSheetList()
                updateAfterEdit()
            }
        }
    }

    private fun applyStructural(edit: WorkbookEdit, onApplied: (() -> Unit)? = null) {
        if (!editableNow()) return
        if (!grid.commitEdit()) return
        val session = editSession ?: return
        val plan = session.planStructural(edit)
        if (plan == null) {
            Messages.showWarningDialog(
                project,
                XlsViewerBundle.message("edit.invalidChange"),
                XlsViewerBundle.message("edit.title"),
            )
            return
        }
        renderInBackground(plan.edits, XlsViewerBundle.message("edit.update.title")) { newDocument ->
            session.commitStructural(plan, newDocument)
            refreshSheet(session)
            // Row and column edits keep the set of worksheets, so the tab strip is rebuilt only
            // when the edit itself changed it (and may have changed a name or the count).
            if (edit.isSheetEdit()) {
                refreshSheetList()
            }
            updateAfterEdit()
            onApplied?.invoke()
        }
    }

    /** Sheet operations change the tab strip itself, not just the cells of one sheet. */
    private fun WorkbookEdit.isSheetEdit(): Boolean =
        this is WorkbookEdit.RenameSheet || this is WorkbookEdit.InsertSheet || this is WorkbookEdit.DeleteSheet

    private fun renderInBackground(
        edits: List<WorkbookEdit>,
        title: String,
        onRendered: (XlsDocument) -> Unit,
    ) {
        if (!editableNow()) return
        val session = editSession ?: return
        val source = session.baselineBytes
        busy = true
        updateEditActions()
        object : Task.Modal(project, title, false) {
            private var rendered: XlsDocument? = null
            private var failure: Throwable? = null

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                try {
                    indicator.text = XlsViewerBundle.message("edit.rendering")
                    val bytes = WorkbookWriter.render(source, edits, locale)
                    indicator.text = XlsViewerBundle.message("edit.parsing")
                    rendered = WorkbookParser.open(bytes, locale)
                } catch (canceled: ProcessCanceledException) {
                    throw canceled
                } catch (throwable: Throwable) {
                    failure = throwable
                }
            }

            override fun onSuccess() {
                busy = false
                if (disposed) return
                val document = rendered
                if (document != null) onRendered(document) else showEditError(failure)
                updateEditActions()
                applyPendingExternalWrite()
            }

            override fun onThrowable(error: Throwable) {
                busy = false
                if (!disposed) showEditError(error)
                updateEditActions()
                applyPendingExternalWrite()
            }
        }.queue()
    }

    private fun refreshSheet(session: EditSession, structural: Boolean = true) {
        document = session.document
        val index = grid.sheet?.index ?: return
        val sheet = session.document.sheets.firstOrNull { it.index == index }
            ?: session.document.sheets.firstOrNull()
            ?: return
        // A cell written into the spare trailing row/column grows the sheet, so even a plain
        // value edit can change the geometry and the scroll extent.
        val shown = grid.sheet
        val resized = shown == null || shown.rowCount != sheet.rowCount || shown.colCount != sheet.colCount
        if (!structural && !resized) {
            grid.updateCellValues(sheet)
            updateStatus()
            onSearchDocumentChanged()
            return
        }
        grid.updateSheet(sheet)
        // The preferred size of the grid changed, so the viewport extent (and the range of the
        // scroll bars) must be recalculated as well.
        scrollPane.revalidate()
        rowHeader.revalidate()
        columnHeader.revalidate()
        corner.revalidate()
        rowHeader.repaint()
        columnHeader.repaint()
        corner.repaint()
        tabs.repaint()
        updateStatus()
        onSearchDocumentChanged()
    }

    private fun updateAfterEdit() {
        syncModifiedState()
        updateEditActions()
        updateStatus()
        persist()
    }

    private fun syncModifiedState() {
        val modified = isModified
        if (modified != lastModified) {
            lastModified = modified
            onModifiedStateChanged?.invoke(modified)
        }
    }

    private fun updateEditActions() {
        val session = editSession
        val editable = editableNow()
        grid.editingEnabled = editable
        undoButton.isEnabled = editable && session?.canUndo == true
        redoButton.isEnabled = editable && session?.canRedo == true
        saveButton.isEnabled = editable && session?.isModified == true
        searchButton.isEnabled = document != null
    }

    private fun editableNow(): Boolean = !readOnly && !busy && !saving && editSession != null

    private fun canEdit(file: VirtualFile): Boolean =
        file.isValid && !file.fileSystem.isReadOnly && file.isWritable

    private fun confirmRewrite(): Boolean {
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

    private fun ensureWritable(): Boolean {
        if (!file.isValid) {
            showEditError(EditException(XlsViewerBundle.message("edit.fileMissing")))
            return false
        }
        return ReadonlyStatusHandler.ensureFilesWritable(project, file)
    }

    private fun checkExternalChangeBeforeSave(): Boolean {
        if (file.modificationStamp == loadedStamp) return true
        val choice = Messages.showDialog(
            project,
            XlsViewerBundle.message("edit.external.text"),
            XlsViewerBundle.message("edit.external.title"),
            arrayOf(
                XlsViewerBundle.message("edit.overwrite"),
                XlsViewerBundle.message("edit.reload"),
                XlsViewerBundle.message("edit.cancel"),
            ),
            0,
            Messages.getWarningIcon(),
        )
        return when (choice) {
            0 -> true
            1 -> {
                load()
                false
            }

            else -> false
        }
    }

    private fun writeBytes(bytes: ByteArray): Boolean {
        val result = WorkbookFileWriter.write(file, bytes, this)
        return when (result) {
            WorkbookFileWriter.Result.Ok -> true
            WorkbookFileWriter.Result.Locked -> {
                showLockedMessage()
                false
            }

            is WorkbookFileWriter.Result.Failed -> {
                // The writer rolls the VFS content back on failure, so the cached copy still
                // matches the disk; a genuine failure is shown with its own message.
                LOG.warn("XLS editor save failed for ${file.path}", result.error)
                showEditError(result.error)
                false
            }
        }
    }

    private fun showLockedMessage() {
        Messages.showErrorDialog(
            project,
            XlsViewerBundle.message("edit.save.locked.text"),
            XlsViewerBundle.message("edit.save.locked.title"),
        )
    }

    /**
     * Reloads the workbook after it was rewritten outside this editor (for example by a revert
     * in the diff viewer). The caller guarantees that there are no unsaved changes.
     */
    fun reloadFromDisk() {
        if (disposed || busy || saving) return
        externalChangeOnDisk = false
        externalWritePending = false
        grid.cancelEdit()
        load()
    }

    private fun reloadRequested() {
        if (busy || saving) return
        if (grid.isEditing && !grid.commitEdit()) return
        if (editSession?.isModified == true) {
            val choice = Messages.showYesNoDialog(
                project,
                XlsViewerBundle.message("edit.reload.discard"),
                XlsViewerBundle.message("edit.reload.title"),
                XlsViewerBundle.message("edit.discard"),
                XlsViewerBundle.message("edit.cancel"),
                Messages.getWarningIcon(),
            )
            if (choice != Messages.YES) return
        }
        load()
    }

    private fun showEditError(throwable: Throwable?) {
        LOG.warn("XLS editor edit failed", throwable)
        val text = throwable?.message ?: throwable?.javaClass?.simpleName
            ?: XlsViewerBundle.message("edit.error.unknown")
        Messages.showErrorDialog(project, text, XlsViewerBundle.message("edit.error.title"))
    }

    // ------------------------------------------------------------------ context menus

    private fun showRowMenu(row: Int, event: MouseEvent) {
        val sheet = grid.sheet ?: return
        val maxRows = editSession?.document?.maxRows ?: Int.MAX_VALUE
        // An explicit insert on the empty spare row would only produce the row typing already
        // creates, at the price of a full workbook rewrite; the same for deleting it.
        val spare = grid.isSpareRow(row)
        val menu = JPopupMenu()
        addClipboardItems(menu)
        menu.addSeparator()
        val above = menuItem("edit.menu.insertRowAbove") {
            applyStructural(WorkbookEdit.InsertRows(sheet.index, row, 1))
        }
        val below = menuItem("edit.menu.insertRowBelow") {
            applyStructural(WorkbookEdit.InsertRows(sheet.index, min(row + 1, maxRows - 1), 1))
        }
        below.isEnabled = editableNow() && !spare && row + 1 < maxRows
        above.isEnabled = editableNow() && !spare
        menu.add(above)
        menu.add(below)
        menu.addSeparator()
        val delete = menuItem("edit.menu.deleteRows") { deleteSelectedRows() }
        delete.isEnabled = editableNow() && !spare
        menu.add(delete)
        menu.show(event.component, event.x, event.y)
    }

    private fun showColumnMenu(col: Int, event: MouseEvent) {
        val sheet = grid.sheet ?: return
        val maxCols = editSession?.document?.maxCols ?: Int.MAX_VALUE
        val spare = grid.isSpareColumn(col)
        val menu = JPopupMenu()
        addClipboardItems(menu)
        menu.addSeparator()
        val left = menuItem("edit.menu.insertColumnLeft") {
            applyStructural(WorkbookEdit.InsertColumns(sheet.index, col, 1))
        }
        val right = menuItem("edit.menu.insertColumnRight") {
            applyStructural(WorkbookEdit.InsertColumns(sheet.index, min(col + 1, maxCols - 1), 1))
        }
        left.isEnabled = editableNow() && !spare
        right.isEnabled = editableNow() && !spare && col + 1 < maxCols
        menu.add(left)
        menu.add(right)
        menu.addSeparator()
        val delete = menuItem("edit.menu.deleteColumns") { deleteSelectedColumns() }
        delete.isEnabled = editableNow() && !spare
        menu.add(delete)
        menu.show(event.component, event.x, event.y)
    }

    private fun showCellMenu(row: Int, col: Int, event: MouseEvent) {
        val sheet = grid.sheet ?: return
        val maxRows = editSession?.document?.maxRows ?: Int.MAX_VALUE
        val maxCols = editSession?.document?.maxCols ?: Int.MAX_VALUE
        val spareRow = grid.isSpareRow(row)
        val spareCol = grid.isSpareColumn(col)
        val menu = JPopupMenu()
        val editCell = menuItem("edit.menu.editCell") { grid.beginEdit(row, col) }
        editCell.isEnabled = editableNow()
        menu.add(editCell)
        addClipboardItems(menu)
        menu.addSeparator()

        val rowAbove = menuItem("edit.menu.insertRowAbove") {
            applyStructural(WorkbookEdit.InsertRows(sheet.index, row, 1))
        }
        val rowBelow = menuItem("edit.menu.insertRowBelow") {
            applyStructural(WorkbookEdit.InsertRows(sheet.index, min(row + 1, maxRows - 1), 1))
        }
        rowAbove.isEnabled = editableNow() && !spareRow
        rowBelow.isEnabled = editableNow() && !spareRow && row + 1 < maxRows
        menu.add(rowAbove)
        menu.add(rowBelow)
        val deleteRows = menuItem("edit.menu.deleteRows") { deleteSelectedRows() }
        val selection = grid.selection
        val onlySpareRow = spareRow && selection.startRow == selection.endRow
        val onlySpareCol = spareCol && selection.startCol == selection.endCol
        deleteRows.isEnabled = editableNow() && !onlySpareRow
        menu.add(deleteRows)
        menu.addSeparator()

        val colLeft = menuItem("edit.menu.insertColumnLeft") {
            applyStructural(WorkbookEdit.InsertColumns(sheet.index, col, 1))
        }
        val colRight = menuItem("edit.menu.insertColumnRight") {
            applyStructural(WorkbookEdit.InsertColumns(sheet.index, min(col + 1, maxCols - 1), 1))
        }
        colLeft.isEnabled = editableNow() && !spareCol
        colRight.isEnabled = editableNow() && !spareCol && col + 1 < maxCols
        menu.add(colLeft)
        menu.add(colRight)
        val deleteCols = menuItem("edit.menu.deleteColumns") { deleteSelectedColumns() }
        deleteCols.isEnabled = editableNow() && !onlySpareCol
        menu.add(deleteCols)
        menu.addSeparator()

        val undoItem = menuItem("toolbar.undo") { undo() }
        undoItem.isEnabled = editableNow() && editSession?.canUndo == true
        val redoItem = menuItem("toolbar.redo") { redo() }
        redoItem.isEnabled = editableNow() && editSession?.canRedo == true
        val saveItem = menuItem("toolbar.save") { requestSave() }
        saveItem.isEnabled = editableNow() && editSession?.isModified == true
        menu.add(undoItem)
        menu.add(redoItem)
        menu.add(saveItem)
        menu.show(event.component, event.x, event.y)
    }

    private fun deleteSelectedRows() {
        val sheet = grid.sheet ?: return
        val selection = grid.selection
        applyStructural(WorkbookEdit.DeleteRows(sheet.index, selection.startRow, selection.rowCount))
    }

    private fun deleteSelectedColumns() {
        val sheet = grid.sheet ?: return
        val selection = grid.selection
        applyStructural(WorkbookEdit.DeleteColumns(sheet.index, selection.startCol, selection.colCount))
    }

    // ------------------------------------------------------------------ sheets

    private fun addSheet() {
        if (!editableNow()) return
        if (!grid.commitEdit()) return
        val session = editSession ?: return
        val name = SheetNames.uniqueName(
            XlsViewerBundle.message("sheet.newName"),
            session.document.sheets.map { it.name },
        )
        val index = session.document.sheets.size
        applyStructural(WorkbookEdit.InsertSheet(index, name)) {
            selectSheet(index)
            tabs.beginRename(index)
        }
    }

    /**
     * Renames the sheet behind the tab. Returns false when the inline editor has to stay open
     * because the name is invalid; the reason is shown in a dialog.
     */
    private fun renameSheet(index: Int, name: String): Boolean {
        val session = editSession ?: return false
        if (!editableNow()) return false
        val sheet = session.document.sheets.firstOrNull { it.index == index } ?: return false
        if (name == sheet.name) return true
        val others = session.document.sheets.filter { it.index != index }.map { it.name }
        val problem = SheetNames.problem(name, others)
        if (problem != null) {
            Messages.showWarningDialog(
                project,
                problem,
                XlsViewerBundle.message("edit.sheet.rename.title"),
            )
            return false
        }
        applyStructural(WorkbookEdit.RenameSheet(index, name))
        return true
    }

    private fun deleteSheet(index: Int, confirm: Boolean = true) {
        if (!editableNow()) return
        if (!grid.commitEdit()) return
        val session = editSession ?: return
        val document = session.document
        val sheet = document.sheets.firstOrNull { it.index == index } ?: return
        if (!canDelete(document, sheet)) {
            val key = if (document.sheets.size <= 1) "edit.error.lastSheet" else "edit.error.lastVisibleSheet"
            Messages.showWarningDialog(project, XlsViewerBundle.message(key), XlsViewerBundle.message("edit.title"))
            return
        }
        if (confirm && hasContent(sheet) && !confirmDeleteSheet(sheet.name)) return
        val next = sheetToSelectAfterDelete(document, index)
        applyStructural(WorkbookEdit.DeleteSheet(index)) { selectSheet(next) }
    }

    private fun canDelete(document: XlsDocument, sheet: SheetModel): Boolean =
        document.sheets.size > 1 && (sheet.hidden || document.sheets.count { !it.hidden } > 1)

    /** A sheet with formatted but never used cells does not need a confirmation. */
    private fun hasContent(sheet: SheetModel): Boolean = sheet.usedRows > 0 && sheet.usedCols > 0

    /**
     * Sheet to show after [index] was removed. Sheets after it move one index up, so the index
     * of the following visible sheet is one less than before the deletion.
     */
    private fun sheetToSelectAfterDelete(document: XlsDocument, index: Int): Int {
        val visible = document.sheets.filter { !it.hidden }
        if (visible.isEmpty()) return document.firstVisibleSheet
        val position = visible.indexOfFirst { it.index == index }
        val candidate = if (position >= 0) {
            visible.getOrNull(position + 1) ?: visible.getOrNull(position - 1)
        } else {
            visible.firstOrNull { it.index > index } ?: visible.lastOrNull { it.index < index }
        } ?: visible.first()
        return if (candidate.index > index) candidate.index - 1 else candidate.index
    }

    private fun confirmDeleteSheet(name: String): Boolean =
        Messages.showYesNoDialog(
            project,
            XlsViewerBundle.message("edit.sheet.delete.text", name),
            XlsViewerBundle.message("edit.sheet.delete.title"),
            XlsViewerBundle.message("edit.delete"),
            XlsViewerBundle.message("edit.cancel"),
            Messages.getWarningIcon(),
        ) == Messages.YES

    private fun showSheetMenu(index: Int, event: MouseEvent) {
        val session = editSession ?: return
        val sheet = session.document.sheets.firstOrNull { it.index == index } ?: return
        val menu = JPopupMenu()
        val rename = menuItem("edit.menu.renameSheet") { tabs.beginRename(index) }
        rename.isEnabled = editableNow() && !sheet.hidden
        menu.add(rename)
        val delete = menuItem("edit.menu.deleteSheet") { deleteSheet(index) }
        delete.isEnabled = editableNow() && canDelete(session.document, sheet)
        menu.add(delete)
        menu.show(event.component, event.x, event.y)
    }

    /** Copy / paste / clear entries shared by the cell, row and column context menus. */
    private fun addClipboardItems(menu: JPopupMenu) {
        val shortcuts = XlsKeyBindings.fromPlatform()
        val copy = menuItem("edit.menu.copy", shortcuts.copy.firstOrNull()) {
            grid.copySelection()
        }
        copy.isEnabled = grid.sheet != null
        val paste = menuItem("edit.menu.paste", shortcuts.paste.firstOrNull()) {
            pasteFromClipboard()
        }
        paste.isEnabled = editableNow() && XlsClipboard.hasContent()
        menu.add(copy)
        menu.add(paste)
        val pasteValues = menuItem("edit.menu.pasteValues", shortcuts.pasteValues.firstOrNull()) {
            pasteFromClipboard(PasteMode.VALUES_ONLY)
        }
        pasteValues.isEnabled = editableNow() && XlsClipboard.hasContent()
        menu.add(pasteValues)
        val pasteFormat = menuItem("edit.menu.pasteFormat", shortcuts.pasteFormat.firstOrNull()) {
            pasteFromClipboard(PasteMode.FORMAT_ONLY)
        }
        pasteFormat.isEnabled = editableNow() && canPasteFormatting()
        menu.add(pasteFormat)
        val clear = menuItem("edit.menu.clear") { clearSelectionContents() }
        clear.isEnabled = editableNow()
        menu.add(clear)
        val clearFormat = menuItem("edit.menu.clearFormat") { clearSelectionFormatting() }
        clearFormat.isEnabled = editableNow()
        menu.add(clearFormat)
    }

    /**
     * "Paste formatting only" needs a description of the formatting: the portable styles of a
     * copied block, the style records of this very workbook, or an HTML table. Plain text carries
     * none.
     */
    private fun canPasteFormatting(): Boolean {
        val block = XlsClipboard.readBlock()
        if (block != null) {
            return block.hasStyles || (block.workbookId != null && block.workbookId == editSession?.id)
        }
        return XlsClipboard.readHtml() != null
    }

    private fun menuItem(key: String, accelerator: KeyStroke? = null, action: () -> Unit): JMenuItem {
        val item = JMenuItem(XlsViewerBundle.message(key))
        if (accelerator != null) item.accelerator = accelerator
        item.addActionListener { action() }
        return item
    }

    private fun persist() {
        val sheetIndex = grid.sheet?.index ?: return
        settings.updateFile(file.path, sheetIndex, grid.activeRow, grid.activeCol, zoom)
    }

    fun captureState(): FileEditorState =
        XlsEditorState(grid.sheet?.index ?: 0, grid.activeRow, grid.activeCol, zoom)

    fun restoreState(state: FileEditorState) {
        if (state !is XlsEditorState) return
        zoom = state.zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        updateZoomLabel()
        if (document == null) {
            pendingState = state
        } else {
            selectSheet(state.sheet, state.row, state.col)
        }
    }

    private fun openInSystem() {
        if (grid.isEditing && !grid.commitEdit()) return
        try {
            java.awt.Desktop.getDesktop().open(java.io.File(file.path))
        } catch (throwable: Exception) {
            Messages.showErrorDialog(
                project,
                throwable.message ?: throwable.javaClass.simpleName,
                XlsViewerBundle.message("toolbar.openInSystem"),
            )
        }
    }

    override fun dispose() {
        disposed = true
        WorkbookWriteNotifier.removeListener(writeListener)
        fileWatcher.dispose()
        persist()
        scrollPane.viewport.removeChangeListener(headerSync)
        grid.onSelectionChanged = null
        grid.onCellEditCommitted = null
        grid.onClearSelection = null
        grid.onPaste = null
        grid.onPasteValues = null
        grid.onPasteFormat = null
        grid.onClipboardWarning = null
        grid.onUndo = null
        grid.onRedo = null
        grid.onRowHeaderClick = null
        grid.onColumnHeaderClick = null
        grid.onPopup = null
        rowHeader.onPopup = null
        columnHeader.onPopup = null
        tabs.onAddSheet = null
        tabs.onPopup = null
        tabs.onRenameCommitted = null
        resetSearch()
        searchBar.onChanged = null
        searchBar.onNext = null
        searchBar.onPrevious = null
        searchBar.onClose = null
        grid.onFind = null
        searchKeyFocusListener?.let { grid.removeFocusListener(it) }
        searchKeyFocusListener = null
        uninstallSearchKeys()
        onModifiedStateChanged = null
    }

    private data class RenderedWorkbook(val bytes: ByteArray, val document: XlsDocument?)

    private data class SheetItem(val index: Int, val name: String, val hidden: Boolean) {
        override fun toString(): String =
            if (hidden) XlsViewerBundle.message("sheet.hidden", name) else name
    }

    private companion object {
        const val CARD_LOADING = "loading"
        const val CARD_ERROR = "error"
        const val CARD_GRID = "grid"

        const val MIN_ZOOM = 0.5f
        const val MAX_ZOOM = 3f

        val ZOOM_LEVELS = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
    }
}
