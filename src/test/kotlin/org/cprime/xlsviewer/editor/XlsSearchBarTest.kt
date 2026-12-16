package org.cprime.xlsviewer.editor

import com.intellij.icons.AllIcons
import com.intellij.util.ui.JBUI
import org.cprime.xlsviewer.XlsViewerBundle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Dimension
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.JComponent
import javax.swing.KeyStroke

/**
 * The search bar in isolation: the callbacks the host wires, the programmatic query guard and
 * the four status states.
 */
class XlsSearchBarTest {

    @Test
    fun `the bar starts empty with the navigation disabled`() {
        val bar = XlsSearchBar()
        assertEquals("", bar.query)
        assertFalse(bar.matchCase)
        assertFalse(bar.entireBook)
        assertEquals("", bar.counterLabel.text)
        assertFalse(bar.prevButton.isEnabled)
        assertFalse(bar.nextButton.isEnabled)
    }

    @Test
    fun `typing fires onChanged while setQuery stays silent`() {
        val bar = XlsSearchBar()
        var changes = 0
        bar.onChanged = { changes++ }
        bar.setQuery("товар")
        assertEquals("товар", bar.query)
        assertEquals("товар", bar.queryField.text)
        assertEquals(0, changes, "the programmatic query must not schedule a search")
        // Typing a character fires one document event; a full text replacement fires remove + insert.
        bar.queryField.text = "Монитор"
        assertEquals(2, changes, "every document change of the field must schedule a search")
    }

    @Test
    fun `the toggles report through the properties and fire onChanged`() {
        val bar = XlsSearchBar()
        var changes = 0
        bar.onChanged = { changes++ }
        bar.matchCase = true
        bar.entireBook = true
        assertTrue(bar.matchCase)
        assertTrue(bar.matchCaseToggle.isSelected)
        assertTrue(bar.entireBook)
        assertTrue(bar.scopeToggle.isSelected)
        assertEquals(2, changes)
    }

    @Test
    fun `Enter Shift-Enter and Esc fire the navigation callbacks`() {
        val bar = XlsSearchBar()
        var next = 0
        var previous = 0
        var closed = 0
        bar.onNext = { next++ }
        bar.onPrevious = { previous++ }
        bar.onClose = { closed++ }
        fireQueryKey(bar, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0))
        fireQueryKey(bar, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK))
        fireQueryKey(bar, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0))
        assertEquals(1, next)
        assertEquals(1, previous)
        assertEquals(1, closed)
    }

    @Test
    fun `Up and Down in the query field fire previous and next`() {
        val bar = XlsSearchBar()
        var next = 0
        var previous = 0
        bar.onNext = { next++ }
        bar.onPrevious = { previous++ }
        fireQueryKey(bar, KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0))
        fireQueryKey(bar, KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0))
        assertEquals(1, next)
        assertEquals(1, previous)
    }

    @Test
    fun `the buttons fire the same callbacks as the keys`() {
        val bar = XlsSearchBar()
        var next = 0
        var previous = 0
        var closed = 0
        bar.onNext = { next++ }
        bar.onPrevious = { previous++ }
        bar.onClose = { closed++ }
        bar.showResult(1, 3, false) // ‹ › are enabled only while a result is shown
        bar.prevButton.doClick()
        bar.nextButton.doClick()
        bar.closeButton.doClick()
        assertEquals(1, previous)
        assertEquals(1, next)
        assertEquals(1, closed)
    }

    @Test
    fun `the status states set the counter text and the navigation state`() {
        val bar = XlsSearchBar()
        bar.showResult(2, 5, false)
        assertEquals(XlsViewerBundle.message("search.counter", 2, 5), bar.counterLabel.text)
        assertTrue(bar.prevButton.isEnabled)
        assertTrue(bar.nextButton.isEnabled)

        bar.showResult(2, 5, true)
        assertEquals(XlsViewerBundle.message("search.counter.truncated", 2, 5), bar.counterLabel.text)

        bar.showNoMatches()
        assertEquals(XlsViewerBundle.message("search.notFound"), bar.counterLabel.text)
        assertFalse(bar.prevButton.isEnabled)
        assertFalse(bar.nextButton.isEnabled)

        bar.showSearching()
        assertEquals(XlsViewerBundle.message("search.searching"), bar.counterLabel.text)

        bar.clearStatus()
        assertEquals("", bar.counterLabel.text)
        assertFalse(bar.nextButton.isEnabled)
    }

    @Test
    fun `the status text is visible and the counter shrinks to its text width`() {
        val bar = XlsSearchBar()
        assertEquals(0, bar.counterLabel.preferredSize.width)

        bar.showResult(1, 3, false)
        val shown = bar.counterLabel.preferredSize
        assertTrue(shown.width > 0, "the counter of a shown status must have a width: $shown")
        assertTrue(shown.height > 0, "the counter of a shown status must have a height: $shown")

        bar.size = Dimension(JBUI.scale(1000), JBUI.scale(200))
        bar.doLayout()
        val bounds = bar.counterLabel.bounds
        assertTrue(bounds.width > 0 && bounds.height > 0, "the counter must get real bounds: $bounds")

        bar.clearStatus()
        assertEquals(0, bar.counterLabel.preferredSize.width)
        bar.doLayout()
        val hgap = JBUI.scale(4)
        val gap = bar.nextButton.bounds.x - (bar.prevButton.bounds.x + bar.prevButton.width)
        assertTrue(gap <= 2 * hgap, "an empty counter must collapse the gap between ‹ ›: $gap")
    }

    @Test
    fun `no matches and searching statuses have a visible height`() {
        val bar = XlsSearchBar()
        bar.showNoMatches()
        assertEquals(XlsViewerBundle.message("search.notFound"), bar.counterLabel.text)
        val noMatches = bar.counterLabel.preferredSize
        assertTrue(noMatches.width > 0 && noMatches.height > 0, "No matches must be visible: $noMatches")

        bar.showSearching()
        assertEquals(XlsViewerBundle.message("search.searching"), bar.counterLabel.text)
        val searching = bar.counterLabel.preferredSize
        assertTrue(searching.width > 0 && searching.height > 0, "Searching must be visible: $searching")
    }

    @Test
    fun `the navigation buttons carry the platform occurrence icons`() {
        val bar = XlsSearchBar()
        assertSame(AllIcons.Actions.PreviousOccurence, bar.prevButton.icon)
        assertSame(AllIcons.Actions.NextOccurence, bar.nextButton.icon)
        assertEquals("", bar.prevButton.text)
        assertEquals("", bar.nextButton.text)
    }

    @Test
    fun `focusQuery selects the whole text`() {
        val bar = XlsSearchBar()
        bar.setQuery("товар")
        bar.focusQuery(selectAll = true)
        assertEquals("товар", bar.queryField.selectedText)
    }

    @Test
    fun `clicking a toggle swaps it through the model and fires onChanged`() {
        val bar = XlsSearchBar()
        var changes = 0
        bar.onChanged = { changes++ }

        // A real click reaches the host through the action event the button model fires,
        // which is the path a programmatic property setter cannot take.
        bar.scopeToggle.doClick()
        assertTrue(bar.scopeToggle.isSelected)
        assertEquals(1, changes)

        bar.matchCaseToggle.doClick()
        assertTrue(bar.matchCaseToggle.isSelected)
        assertEquals(2, changes)

        bar.scopeToggle.doClick()
        assertFalse(bar.scopeToggle.isSelected)
        assertEquals(3, changes)
    }

    @Test
    fun `canToggle false keeps both toggles as they are and silences onChanged`() {
        val bar = XlsSearchBar()
        var changes = 0
        bar.onChanged = { changes++ }
        bar.canToggle = { false }

        // A refused click from the unselected state: the click reaches the button model, which
        // swaps isSelected before the action fires; the guard must swap it back inside the same
        // EDT dispatch, so only the original state is ever observable and onChanged stays quiet.
        bar.scopeToggle.doClick()
        assertFalse(bar.scopeToggle.isSelected, "the refused scope click must leave the toggle unselected")
        bar.matchCaseToggle.doClick()
        assertFalse(bar.matchCaseToggle.isSelected, "the refused match-case click must leave the toggle unselected")
        assertEquals(0, changes, "a refused click must not schedule a search")

        // The programmatic setters are deliberately NOT guarded, so they set the selected state
        // (and keep reporting) while clicks on both toggles stay refused in the other direction.
        bar.matchCase = true
        bar.entireBook = true
        assertEquals(2, changes, "the programmatic setters stay unguarded and keep reporting")

        bar.scopeToggle.doClick()
        bar.matchCaseToggle.doClick()
        assertTrue(bar.scopeToggle.isSelected, "the refused scope click must keep the toggle selected")
        assertTrue(bar.matchCaseToggle.isSelected, "the refused match-case click must keep the toggle selected")
        assertEquals(2, changes, "the refused clicks must not schedule a search")
    }

    @Test
    fun `a narrow bar keeps every component in bounds and wraps the actions below the field`() {
        val bar = XlsSearchBar()
        bar.size = Dimension(JBUI.scale(320), JBUI.scale(200))
        bar.doLayout()

        val components = listOf(
            bar.queryField,
            bar.scopeToggle,
            bar.matchCaseToggle,
            bar.prevButton,
            bar.counterLabel,
            bar.nextButton,
            bar.closeButton,
        )
        for (component in components) {
            val bounds = component.bounds
            assertTrue(
                bounds.x >= 0 && bounds.y >= 0 &&
                    bounds.x + bounds.width <= bar.width &&
                    bounds.y + bounds.height <= bar.height,
                "${component::class.java.simpleName} must stay inside the bar: $bounds",
            )
        }
        assertTrue(bar.queryField.width > 0, "the field must keep a positive width when narrow")
        assertFalse(bar.queryField.bounds.intersects(bar.scopeToggle.bounds))
        assertTrue(
            bar.scopeToggle.bounds.y >= bar.queryField.bounds.y + bar.queryField.height,
            "the actions must move below the field when the row does not fit",
        )

        bar.size = Dimension(JBUI.scale(1400), JBUI.scale(200))
        bar.doLayout()
        assertTrue(bar.scopeToggle.bounds.y < bar.queryField.bounds.y + bar.queryField.height)

        // Wide bar: one compact action group pinned to the left, right behind the field.
        val groupGap = JBUI.scale(12) // the XlsHeaderLayout default groupGap
        val hgap = JBUI.scale(4) // ... and hgap
        assertEquals(
            bar.queryField.bounds.x + bar.queryField.width + groupGap,
            bar.scopeToggle.bounds.x,
            "the actions must sit right behind the query field, left-aligned",
        )
        val actions = listOf(
            bar.scopeToggle,
            bar.matchCaseToggle,
            bar.prevButton,
            bar.counterLabel,
            bar.nextButton,
            bar.closeButton,
        )
        for (i in 0 until actions.size - 1) {
            assertEquals(
                actions[i].bounds.x + actions[i].width + hgap,
                actions[i + 1].bounds.x,
                "the actions must follow each other without empty zones, got ${actions[i].bounds} -> ${actions[i + 1].bounds}",
            )
        }
    }

    private fun fireQueryKey(bar: XlsSearchBar, stroke: KeyStroke) {
        val inputMap = bar.queryField.getInputMap(JComponent.WHEN_FOCUSED)
        val action = bar.queryField.actionMap[inputMap[stroke]]
        checkNotNull(action) { "the query field must bind $stroke" }
        action.actionPerformed(ActionEvent(bar, ActionEvent.ACTION_PERFORMED, stroke.toString()))
    }
}