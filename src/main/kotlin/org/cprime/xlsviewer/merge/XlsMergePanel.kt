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
import java.awt.Dimension
import java.awt.Font
import java.awt.Point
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
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.UIManager
import javax.swing.event.ChangeListener

/**
 * Merge preview: one read-only grid with the merged result, Excel-like sheet tabs with markers
 * for inserted, dropped and changed worksheets, and a conflict counter. It mirrors
 * [org.cprime.xlsviewer.diff.XlsDiffPanel] - loading/error/result cards, a background
 * [Task.Backgroundable], the shared grid/tabs components and the `*ForTests` hooks - but shows
 * a single result grid instead of two aligned sides.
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

    private val grid = XlsGridComponent()
    private val rowHeader = XlsRowHeader(grid)
    private val columnHeader = XlsColumnHeader(grid)
    private val corner = XlsCorner(grid)
    private val scroll = JBScrollPane(grid)

    private val tabs = XlsSheetTabs()
    private val sheetCombo = JComboBox<SheetItem>()
    private val headerSync = ChangeListener { syncHeaders() }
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
    private var merged: MergedWorkbook? = null
    private var failure: Throwable? = null
    private val locale = Locale.getDefault()
    private var sheetIndex = 0
    private var updatingUi = false
    private var disposed = false
    private val LOG = Logger.getInstance(XlsMergePanel::class.java)

    init {
        add(createToolbar(), BorderLayout.NORTH)
        add(createCenter(), BorderLayout.CENTER)
        add(createBottom(), BorderLayout.SOUTH)
        load()
    }

    val preferredFocus: JComponent get() = grid

    internal fun isLoadedForTests(): Boolean = merged != null

    /** Labels of the sheet tabs, including the `old → new` form of a renamed worksheet. */
    internal fun sheetLabelsForTests(): List<String> = tabs.sheets.map { it.name }

    /** Unresolved cell conflicts of the whole merge; -1 while the merge has not loaded. */
    internal fun conflictCountForTests(): Int =
        merged?.let { MergeSides.unresolvedConflicts(it) } ?: -1

    /** The failure the loading reported, or null while loading or after a successful load. */
    internal fun failureForTests(): Throwable? = failure

    /** Selects a cell as a user click would, for resolution tests. */
    internal fun selectCellForTests(row: Int, col: Int) = grid.selectCell(row, col)

    /** Resolves the unresolved conflicts of the current selection, like the context menu. */
    internal fun resolveSelectionForTests(resolution: MergeDecision) = resolveSelection(resolution)

    /** Resolves every conflict of the workbook, like the bulk toolbar buttons. */
    internal fun resolveAllForTests(resolution: MergeDecision) = resolveAll(resolution)

    /** Navigates to the next (direction > 0) or previous unresolved conflict. */
    internal fun navigateConflictForTests(direction: Int) = navigateConflict(direction)

    /** Displayed text of one grid cell, for resolution tests; null while nothing is shown. */
    internal fun cellTextForTests(row: Int, col: Int): String? = grid.sheet?.cell(row, col)?.text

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
        scroll.setRowHeaderView(rowHeader)
        scroll.setColumnHeaderView(columnHeader)
        scroll.setCorner(JScrollPane.UPPER_LEFT_CORNER, corner)
        scroll.border = JBUI.Borders.empty()
        scroll.viewport.addChangeListener(headerSync)

        val mergeCard = JPanel(BorderLayout())
        mergeCard.add(scroll, BorderLayout.CENTER)
        mergeCard.add(createStatusBar(), BorderLayout.SOUTH)

        cards.add(createLoadingCard(), CARD_LOADING)
        cards.add(createErrorCard(), CARD_ERROR)
        cards.add(mergeCard, CARD_MERGE)
        showCard(CARD_LOADING)

        // The merge preview is read-only, like the diff: no cell editing and no spare tail.
        grid.editingEnabled = false
        grid.onSelectionChanged = { updateStatus() }
        grid.onPopup = { _, _, event -> showMergeMenu(event) }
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

    /** Keeps the owner-drawn row/column headers in step with the grid viewport. */
    private fun syncHeaders() {
        val position = scroll.viewport.viewPosition
        scroll.rowHeader?.viewPosition = Point(0, position.y)
        scroll.columnHeader?.viewPosition = Point(position.x, 0)
    }

    // ------------------------------------------------------------------ loading

    private fun load() {
        object : Task.Backgroundable(project, XlsViewerBundle.message("merge.loading"), true) {
            private var ours: XlsDocument? = null
            private var theirs: XlsDocument? = null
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
                onLoaded(ours!!, theirs!!, result!!)
            }
        }.queue()
    }

    private fun onLoaded(ours: XlsDocument, theirs: XlsDocument, merged: MergedWorkbook) {
        // A workbook without a single sheet is readable but has nothing to preview: show the same
        // error the editor shows instead of coercing a sheet index into an empty range.
        if (merged.sheets.isEmpty()) {
            showError(WorkbookParseException(XlsViewerBundle.message("error.empty")))
            return
        }
        oursDocument = ours
        theirsDocument = theirs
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
        grid.setSheet(MergeSides.build(sheet, ours, theirs), ZOOM)
        grid.date1904 = ours.date1904
        val theme = XlsTheme.current(originalColors = false)
        grid.setTheme(theme)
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
        updateStatus()
        updateConflictLabels()
        updateNavButtons()
    }

    /**
     * After replacing the sheet model the headers and the corner must be revalidated (their
     * preferred size follows the grid) and repainted explicitly, as in the diff panel.
     */
    private fun refreshViews() {
        scroll.revalidate()
        for (component in listOf(rowHeader, columnHeader, corner)) {
            component.revalidate()
            component.repaint()
        }
        tabs.repaint()
    }

    private fun updateStatus() {
        val row = grid.activeRow
        val col = grid.activeCol
        val value = shorten(grid.activeCellModel()?.text)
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
        val selection = grid.selection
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
        val selection = grid.selection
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
        grid.updateSheet(MergeSides.build(sheet, ours, theirs))
    }

    /** Moves the selection to the next (or previous) unresolved conflict of the current sheet. */
    private fun navigateConflict(direction: Int) {
        val merged = merged ?: return
        val sheet = merged.sheets.getOrNull(sheetIndex) ?: return
        val anchors = MergeSides.unresolvedConflictAnchors(sheet)
        if (anchors.isEmpty()) return
        val current = CellRange.keyOf(grid.activeRow, grid.activeCol)
        val target = if (direction >= 0) {
            anchors.firstOrNull { it > current } ?: anchors.first()
        } else {
            anchors.lastOrNull { it < current } ?: anchors.last()
        }
        grid.selectCell((target ushr 32).toInt(), (target and 0xFFFF_FFFFL).toInt())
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
        grid.onSelectionChanged = null
        grid.onPopup = null
        tabs.onSelect = null
        scroll.viewport.removeChangeListener(headerSync)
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