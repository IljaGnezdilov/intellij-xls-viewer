package org.cprime.xlsviewer.editor.search

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.editor.XlsEditorPanel
import org.cprime.xlsviewer.editor.state.EditorPanelState
import org.cprime.xlsviewer.editor.ui.EditorChrome
import org.cprime.xlsviewer.model.CellRange
import org.cprime.xlsviewer.search.SearchResult
import org.cprime.xlsviewer.search.WorkbookSearch
import org.cprime.xlsviewer.ui.XlsKeyBindings
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.FocusListener
import java.awt.event.KeyEvent
import java.util.Arrays
import javax.swing.AbstractAction
import javax.swing.JComponent
import javax.swing.KeyStroke

/**
 * Search behaviour of [XlsEditorPanel]: query bar callbacks, hit marks, background scanning and
 * the find/Esc key bindings.
 */
internal class SearchController(
    private val keysHost: JComponent,
    private val state: EditorPanelState,
    private val chrome: EditorChrome,
    private val project: Project,
    private val file: VirtualFile,
    private val onSelectSheet: (Int, Int, Int) -> Unit,
) {
    private var searchResult: SearchResult? = null
    private var searchCurrent = -1

    /** Bumped by every search-affecting change; the background task reads it, hence volatile. */
    @Volatile private var searchGeneration = 0

    /** Set while [jumpToMatch] selects a hit, so the sheet hook does not re-run the search. */
    private var searchJumping = false

    /**
     * The background task whose progress indicator is currently registered. Reading the
     * generation together with the indicator makes a late registration see that it was
     * cancelled in the meantime.
     */
    private class ActiveSearch(val generation: Int, val indicator: ProgressIndicator)

    @Volatile private var activeSearch: ActiveSearch? = null

    /**
     * Test hook: runs on the background thread right after a background task publishes its
     * progress indicator and before the scan starts, so a test can cancel it deterministically.
     */
    @Volatile internal var backgroundSearchStartedForTests: ((ProgressIndicator) -> Unit)? = null

    /**
     * Cell count at which the search switches to a background task. Tests lower it to exercise
     * that path without a huge fixture.
     */
    var backgroundSearchThreshold: Long = WorkbookSearch.BACKGROUND_CELL_THRESHOLD
    private var findStrokes: List<KeyStroke> = emptyList()
    private var nextStrokes: List<KeyStroke> = emptyList()
    private var previousStrokes: List<KeyStroke> = emptyList()
    private var escStroke: KeyStroke? = null
    private var searchKeyFocusListener: FocusListener? = null
    private val LOG = Logger.getInstance(XlsEditorPanel::class.java)

    init {
        chrome.searchBar.onChanged = { onSearchInputChanged() }
        chrome.searchBar.onNext = { navigateSearch(1) }
        chrome.searchBar.onPrevious = { navigateSearch(-1) }
        chrome.searchBar.onClose = { close() }
        // A toggle click must not change its state while the in-place cell editor is open:
        // the bar swaps isSelected back in the same EDT dispatch and drops onChanged, so
        // onSearchInputChanged stays a second level (it also covers field input).
        chrome.searchBar.canToggle = { !chrome.grid.isEditing }
        chrome.grid.onFind = { open() }
        // The active keymap can change while the editor is open; re-reading the find strokes
        // when the grid or the query field gets its focus back keeps the panel bindings in step
        // (the grid rebinds its own there). The panel itself never becomes the focus owner, so
        // the listener lives on both components that can hold the focus inside it.
        val focusListener = object : FocusAdapter() {
            override fun focusGained(event: FocusEvent) {
                installSearchKeys()
            }
        }
        searchKeyFocusListener = focusListener
        chrome.grid.addFocusListener(focusListener)
        chrome.searchBar.queryField.addFocusListener(focusListener)
        keysHost.actionMap.put("xls-open-search", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = open()
        })
        keysHost.actionMap.put("xls-search-close", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = close()
        })
        keysHost.actionMap.put("xls-search-next", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = navigateSearch(1)
        })
        keysHost.actionMap.put("xls-search-previous", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) = navigateSearch(-1)
        })
        installSearchKeys()
    }

    /** The hit count of the current search, or -1 when no result is stored. */
    fun count(): Int = searchResult?.size ?: -1

    fun current(): Int = searchCurrent

    /**
     * Shows the search bar. When it was hidden, the query is prefilled with the text of the
     * active cell (an empty cell keeps the previous query) and the search runs at once; a bar
     * that is already open only takes the focus back, so the typed query is never overwritten.
     * Ignored while the in-place cell editor is open; the edit is neither committed nor cancelled.
     */
    fun open() {
        if (state.document == null || chrome.grid.isEditing) return
        if (chrome.searchBar.isVisible) {
            chrome.searchBar.focusQuery()
            return
        }
        val activeText = chrome.grid.activeCellModel()?.text
        if (!activeText.isNullOrEmpty()) chrome.searchBar.setQuery(activeText)
        chrome.searchBar.isVisible = true
        chrome.headerPanel?.revalidate()
        installSearchEscape(true)
        installSearchKeys()
        chrome.searchBar.focusQuery(selectAll = true)
        if (chrome.searchBar.query.isNotEmpty()) scheduleSearch(jump = true) else clearSearch()
    }

    /** Hides the bar and drops every mark; the query text is kept for the next open. */
    fun close() {
        reset()
        chrome.grid.requestFocusInWindow()
    }

    /**
     * The query text changed or a toggle was clicked. Ignored while the in-place cell editor is
     * open; the edit is neither committed nor cancelled.
     */
    private fun onSearchInputChanged() {
        if (chrome.grid.isEditing) return
        if (chrome.searchBar.query.isEmpty()) clearSearch() else scheduleSearch(jump = true)
    }

    /** Drops the search state but keeps the bar visible; the query text stays in the field. */
    private fun clearSearch() {
        cancelSearch()
        searchResult = null
        searchCurrent = -1
        chrome.grid.clearSearchMarks()
        chrome.searchBar.clearStatus()
    }

    /** Drops the search state and hides the bar; the query text is kept for the next open. */
    fun reset() {
        clearSearch()
        chrome.searchBar.isVisible = false
        installSearchEscape(false)
        installSearchKeys()
        chrome.headerPanel?.revalidate()
    }

    /** Bumps the generation and cancels the running background task, if any. */
    private fun cancelSearch() {
        searchGeneration++
        activeSearch?.indicator?.cancel()
        activeSearch = null
    }

    /** Drops the registered background task if it is still the one of [generation]. */
    private fun clearActive(generation: Int) {
        val active = activeSearch
        if (active != null && active.generation == generation) activeSearch = null
    }

    /**
     * Runs the search over a snapshot of the document, the query and the toggles. Small areas
     * are scanned on the calling thread; larger ones run in a background task whose indicator
     * doubles as the cancel flag, together with the generation guard.
     */
    private fun scheduleSearch(jump: Boolean) {
        val doc = state.document ?: return
        val query = chrome.searchBar.query
        if (query.isEmpty()) return
        val matchCase = chrome.searchBar.matchCase
        val wholeBook = chrome.searchBar.entireBook
        val sheetIndex = chrome.grid.sheet?.index ?: return
        val generation = ++searchGeneration
        activeSearch?.indicator?.cancel()
        activeSearch = null
        if (WorkbookSearch.estimatedCells(doc, wholeBook, sheetIndex) <= backgroundSearchThreshold) {
            val result = WorkbookSearch.find(doc, query, matchCase, wholeBook, sheetIndex) ?: return
            if (state.disposed || generation != searchGeneration) return
            applySearchResult(result, jump)
            return
        }
        chrome.searchBar.showSearching()
        object : Task.Backgroundable(project, XlsViewerBundle.message("search.task.title"), true) {
            private var result: SearchResult? = null

            override fun run(indicator: ProgressIndicator) {
                // A newer search may have replaced this one before the task ever started.
                if (state.disposed || generation != searchGeneration) return
                activeSearch = ActiveSearch(generation, indicator)
                if (generation != searchGeneration) {
                    // A cancel or a newer search raced with the registration.
                    indicator.cancel()
                    clearActive(generation)
                    return
                }
                backgroundSearchStartedForTests?.invoke(indicator)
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
                clearActive(generation)
                if (generation != searchGeneration || state.disposed) return
                val done = result
                if (done == null) {
                    // Cancelled by the user: drop "Searching…" and the marks.
                    clearSearch()
                    return
                }
                applySearchResult(done, jump)
            }

            override fun onCancel() {
                clearActive(generation)
                if (generation != searchGeneration || state.disposed) return
                clearSearch()
            }

            override fun onThrowable(error: Throwable) {
                clearActive(generation)
                if (generation != searchGeneration || state.disposed) return
                if (error !is ProcessCanceledException) LOG.warn("XLS editor: search failed for ${file.path}", error)
                // A failed or cancelled search drops its marks and the "Searching…" status,
                // exactly like onCancel does.
                clearSearch()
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
            chrome.grid.clearSearchMarks()
            chrome.searchBar.showNoMatches()
            return
        }
        var at = if (!jump && previousKey != null) Arrays.binarySearch(result.matches, previousKey) else -1
        if (at < 0) {
            // The first hit at or after the cursor, wrapping to the first hit at the end.
            val target = SearchResult.pack(
                chrome.grid.sheet?.index ?: SearchResult.sheetOf(result.matches[0]),
                chrome.grid.activeRow,
                chrome.grid.activeCol.toLong(),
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
        val sheet = chrome.grid.sheet
        if (result == null || sheet == null) {
            chrome.grid.clearSearchMarks()
            return
        }
        chrome.grid.searchMatches = WorkbookSearch.cellKeysOfSheet(result, sheet.index)
        chrome.grid.currentSearchMatch = if (searchCurrent in result.matches.indices) {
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
            chrome.searchBar.clearStatus()
        } else if (result.size == 0) {
            chrome.searchBar.showNoMatches()
        } else {
            chrome.searchBar.showResult(searchCurrent + 1, result.size, result.truncated)
        }
    }

    /**
     * Selects the hit at [index]. A hidden sheet is selected like any other (the tabs show it);
     * [searchJumping] keeps the sheet hook from re-running the search on the way in. The marks
     * are re-applied after the jump because setSheet/updateSheet dropped them. Ignored while the
     * in-place cell editor is open; the edit is neither committed nor cancelled.
     */
    private fun jumpToMatch(index: Int) {
        if (chrome.grid.isEditing) return
        val result = searchResult ?: return
        if (index < 0 || index >= result.size) return
        searchJumping = true
        try {
            val key = result.matches[index]
            val sheet = SearchResult.sheetOf(key)
            val row = SearchResult.rowOf(key)
            val col = SearchResult.colOf(key).toInt()
            if (chrome.grid.sheet?.index != sheet) {
                onSelectSheet(sheet, row, col)
            } else {
                chrome.grid.selectCell(row, col)
            }
            updateSearchHighlights()
            updateSearchCounter()
        } finally {
            searchJumping = false
        }
    }

    /**
     * Cyclic ‹ › navigation over the hits of the current result. Ignored while the in-place cell
     * editor is open; the edit is neither committed nor cancelled.
     */
    private fun navigateSearch(delta: Int) {
        if (chrome.grid.isEditing) return
        val result = searchResult ?: return
        if (result.size == 0) return
        if (searchCurrent < 0 || searchCurrent >= result.size) return
        searchCurrent = Math.floorMod(searchCurrent + delta, result.size)
        jumpToMatch(searchCurrent)
    }

    /**
     * Re-points the search after the shown sheet changed: the whole-book marks move to the new
     * sheet, a scoped search re-runs on it and jumps to its first hit. With [keepSelection] the
     * scoped search is re-run without moving the selection, so the caller's target (goto) wins.
     */
    fun onShownSheetChanged(keepSelection: Boolean = false) {
        if (searchJumping || !chrome.searchBar.isVisible) return
        if (chrome.searchBar.query.isEmpty()) return
        if (chrome.searchBar.entireBook) {
            updateSearchHighlights()
        } else {
            scheduleSearch(jump = !keepSelection)
        }
    }

    /** A document change (cell edit, paste, undo/redo, structural render, save re-parse) re-runs the search without moving the selection. */
    fun onDocumentChanged() {
        if (!chrome.searchBar.isVisible || chrome.searchBar.query.isEmpty()) return
        scheduleSearch(jump = false)
    }

    /**
     * Binds the IDE find strokes on the panel; re-installing removes the previous ones first.
     * The find next/previous strokes exist only while the bar is open, so they never steal the
     * platform shortcuts from anything else in a plain workbook view. The keymap is re-read on
     * every call, which is why the grid and the query field re-install it when they gain focus.
     */
    private fun installSearchKeys() {
        val inputMap = keysHost.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        for (stroke in findStrokes) inputMap.remove(stroke)
        for (stroke in nextStrokes) inputMap.remove(stroke)
        for (stroke in previousStrokes) inputMap.remove(stroke)
        val bindings = XlsKeyBindings.fromPlatform()
        findStrokes = bindings.find
        for (stroke in findStrokes) inputMap.put(stroke, "xls-open-search")
        if (chrome.searchBar.isVisible) {
            nextStrokes = bindings.findNext
            previousStrokes = bindings.findPrevious
            for (stroke in nextStrokes) inputMap.put(stroke, "xls-search-next")
            for (stroke in previousStrokes) inputMap.put(stroke, "xls-search-previous")
        } else {
            nextStrokes = emptyList()
            previousStrokes = emptyList()
        }
    }

    private fun uninstallSearchKeys() {
        val inputMap = keysHost.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        for (stroke in findStrokes) inputMap.remove(stroke)
        for (stroke in nextStrokes) inputMap.remove(stroke)
        for (stroke in previousStrokes) inputMap.remove(stroke)
        findStrokes = emptyList()
        nextStrokes = emptyList()
        previousStrokes = emptyList()
        installSearchEscape(false)
    }

    /** The Esc binding lives only while the bar is open, so it never steals Esc from anything else. */
    private fun installSearchEscape(install: Boolean) {
        val inputMap = keysHost.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        val stroke = escStroke ?: KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0).also { escStroke = it }
        if (install) inputMap.put(stroke, "xls-search-close") else inputMap.remove(stroke)
    }

    fun dispose() {
        reset()
        chrome.searchBar.onChanged = null
        chrome.searchBar.onNext = null
        chrome.searchBar.onPrevious = null
        chrome.searchBar.onClose = null
        chrome.grid.onFind = null
        searchKeyFocusListener?.let {
            chrome.grid.removeFocusListener(it)
            chrome.searchBar.queryField.removeFocusListener(it)
        }
        searchKeyFocusListener = null
        uninstallSearchKeys()
    }
}
