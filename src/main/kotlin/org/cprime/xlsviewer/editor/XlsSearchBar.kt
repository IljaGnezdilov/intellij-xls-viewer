package org.cprime.xlsviewer.editor

import com.intellij.icons.AllIcons
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.ui.XlsHeaderLayout
import org.cprime.xlsviewer.ui.XlsToggleButton
import org.cprime.xlsviewer.ui.XlsToolbarButton
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.UIManager
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * The query bar under the editor toolbar: the query field, the two filter toggles, the match
 * counter with its ‹ › navigation and the close button.
 *
 * The bar lays itself out with [XlsHeaderLayout]: the field on the left, the actions as one
 * compact group right behind it (left-aligned, the free space stays on the right) and wrapped
 * below the field when the editor gets narrow. A `BorderLayout` with an EAST group never wraps
 * and squeezed the field to zero width.
 *
 * The bar owns no search state: the host wires [onChanged], [onNext], [onPrevious] and [onClose]
 * and pushes the status back with [showResult], [showNoMatches], [showSearching] and
 * [clearStatus]. Enter or Down jumps to the next match, Shift+Enter or Up to the previous one and
 * Esc closes the bar. The counter takes the width of its text only, so with an empty status the
 * ‹ › buttons sit right next to each other; the ‹ › buttons carry the platform's
 * PreviousOccurence/NextOccurence icons, like the IDE's own find bar.
 */
class XlsSearchBar : JPanel(XlsHeaderLayout(leftCount = 1, actionsRightAligned = false)) {

    /** The query text changed or a toggle was clicked; the host re-reads [query], [matchCase] and [entireBook]. */
    var onChanged: (() -> Unit)? = null

    /** Enter on the query field or the › button. */
    var onNext: (() -> Unit)? = null

    /** Shift+Enter on the query field or the ‹ button. */
    var onPrevious: (() -> Unit)? = null

    /** Esc on the query field or the close button. */
    var onClose: (() -> Unit)? = null

    /**
     * Whether a user click on the two toggles may change their state. When false the click is
     * ignored: the toggle keeps the state it had before the click and [onChanged] is not
     * called - an ignored click neither commits nor cancels an in-place edit, like the guards
     * of the other search entry points. The programmatic [matchCase]/[entireBook] setters are
     * not guarded.
     */
    var canToggle: () -> Boolean = { true }

    internal val queryField = JBTextField()
    internal val scopeToggle = XlsToggleButton(AllIcons.Actions.Find, AllIcons.Actions.FindEntireFile)
    internal val matchCaseToggle = XlsToggleButton(AllIcons.Actions.MatchCase, AllIcons.Actions.MatchCaseSelected)
    internal val prevButton = XlsToolbarButton(square = true)
    internal val counterLabel = JBLabel()
    internal val nextButton = XlsToolbarButton(square = true)
    internal val closeButton = XlsToolbarButton(square = true)

    /** The current query text. */
    val query: String get() = queryField.text

    /** Whether the case of the query matters. The setter fires [onChanged] like a click does. */
    var matchCase: Boolean
        get() = matchCaseToggle.isSelected
        set(value) {
            if (matchCaseToggle.isSelected != value) {
                matchCaseToggle.isSelected = value
                // A programmatic state change does not fire the toggle's action event.
                onChanged?.invoke()
            }
        }

    /** Whether the search covers the whole book, hidden sheets included. */
    var entireBook: Boolean
        get() = scopeToggle.isSelected
        set(value) {
            if (scopeToggle.isSelected != value) {
                scopeToggle.isSelected = value
                // A programmatic state change does not fire the toggle's action event.
                onChanged?.invoke()
            }
        }

    /** Guards the document listener while [setQuery] fills the field programmatically. */
    private var settingQuery = false

    init {
        val borderColor = UIManager.getColor("Borders.color") ?: JBColor.GRAY
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, borderColor),
            JBUI.Borders.empty(4, 6),
        )

        add(queryField) // the single left-group component of XlsHeaderLayout
        // XlsHeaderLayout places components at their preferred size (a BorderLayout CENTER
        // would have stretched the field), and a column-less text field prefers a few
        // pixels only - the field needs a real width of its own.
        queryField.columns = 20

        configureToggle(scopeToggle, "search.scope.tooltip")
        configureToggle(matchCaseToggle, "search.matchCase.tooltip")
        scopeToggle.addActionListener { toggleClicked(scopeToggle) }
        matchCaseToggle.addActionListener { toggleClicked(matchCaseToggle) }
        styleNavButton(prevButton, "search.prev") { onPrevious?.invoke() }
        styleNavButton(nextButton, "search.next") { onNext?.invoke() }
        prevButton.icon = AllIcons.Actions.PreviousOccurence
        nextButton.icon = AllIcons.Actions.NextOccurence
        closeButton.icon = AllIcons.Actions.Close
        styleNavButton(closeButton, "search.close") { onClose?.invoke() }

        add(scopeToggle)
        add(matchCaseToggle)
        add(prevButton)
        add(counterLabel)
        add(nextButton)
        add(closeButton)

        queryField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = fieldChanged()
            override fun removeUpdate(e: DocumentEvent?) = fieldChanged()
            override fun changedUpdate(e: DocumentEvent?) = fieldChanged()
        })
        bindKeys()
        setNavEnabled(false)
    }

    /**
     * Fills the field without firing [onChanged]; the host schedules the search itself after a
     * programmatic query (the prefill of [openSearch] does).
     */
    fun setQuery(text: String) {
        settingQuery = true
        try {
            queryField.text = text
            queryField.caretPosition = text.length
        } finally {
            settingQuery = false
        }
    }

    /** Moves the keyboard into the query field; [selectAll] selects the whole text for typing over. */
    fun focusQuery(selectAll: Boolean = true) {
        queryField.requestFocusInWindow()
        if (selectAll) queryField.selectAll()
    }

    /** Shows "1-based index of N" (with a `+` past the match limit) and enables ‹ ›. */
    fun showResult(index: Int, total: Int, truncated: Boolean) {
        counterLabel.text = XlsViewerBundle.message(
            if (truncated) "search.counter.truncated" else "search.counter",
            index,
            total,
        )
        setNavEnabled(true)
    }

    fun showNoMatches() {
        counterLabel.text = XlsViewerBundle.message("search.notFound")
        setNavEnabled(false)
    }

    fun showSearching() {
        counterLabel.text = XlsViewerBundle.message("search.searching")
        setNavEnabled(false)
    }

    fun clearStatus() {
        counterLabel.text = ""
        setNavEnabled(false)
    }

    private fun fieldChanged() {
        if (!settingQuery) onChanged?.invoke()
    }

    /**
     * Handles a user click on [toggle]. The button model has already swapped [isSelected] when
     * the action fires; when [canToggle] refuses the click we swap it back inside this same EDT
     * dispatch, so nothing but the final state is ever painted and [onChanged] is not called.
     */
    private fun toggleClicked(toggle: XlsToggleButton) {
        if (!canToggle()) {
            toggle.isSelected = !toggle.isSelected
            return
        }
        onChanged?.invoke()
    }

    private fun setNavEnabled(enabled: Boolean) {
        prevButton.isEnabled = enabled
        nextButton.isEnabled = enabled
    }

    private fun configureToggle(toggle: XlsToggleButton, tooltipKey: String) {
        val tooltip = XlsViewerBundle.message(tooltipKey)
        toggle.toolTipText = tooltip
        toggle.accessibleContext.accessibleName = tooltip
    }

    private fun styleNavButton(button: XlsToolbarButton, tooltipKey: String, action: () -> Unit) {
        val tooltip = XlsViewerBundle.message(tooltipKey)
        button.toolTipText = tooltip
        button.accessibleContext.accessibleName = tooltip
        button.margin = JBUI.insets(2)
        button.addActionListener { action() }
    }

    private fun bindKeys() {
        val inputMap = queryField.getInputMap(JComponent.WHEN_FOCUSED)
        val actionMap = queryField.actionMap
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "xls-search-next")
        inputMap.put(
            KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK),
            "xls-search-previous",
        )
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "xls-search-previous")
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "xls-search-next")
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "xls-search-close")
        actionMap.put("xls-search-next", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) {
                onNext?.invoke()
            }
        })
        actionMap.put("xls-search-previous", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) {
                onPrevious?.invoke()
            }
        })
        actionMap.put("xls-search-close", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) {
                onClose?.invoke()
            }
        })
    }
}