package org.cprime.xlsviewer.ui

import org.cprime.xlsviewer.model.SheetTab
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Dimension
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage

/**
 * Interaction of the sheet tab strip: the trailing "+" tab, the right-click callback and the
 * inline rename editor. Painting into an offscreen image lays the tabs out, exactly like the
 * screen does, so the mouse events hit real tab bounds.
 */
class XlsSheetTabsTest {

    @Test
    fun `the add tab follows the last sheet and starts a new one`() {
        val tabs = tabs()
        var added = 0
        tabs.onAddSheet = { added++ }
        paint(tabs)

        val last = tabs.tabBoundsForTests(1)!!
        val add = tabs.addTabBoundsForTests()!!
        assertTrue(add.x >= last.x + last.width, "the + tab must follow the last sheet")

        click(tabs, add)
        assertEquals(1, added)
    }

    @Test
    fun `the add tab disappears when editing is disabled`() {
        val tabs = tabs()
        var added = 0
        tabs.onAddSheet = { added++ }
        paint(tabs)
        val add = tabs.addTabBoundsForTests()!!

        tabs.editingEnabled = false
        paint(tabs)
        assertNull(tabs.addTabBoundsForTests())
        click(tabs, add)
        assertEquals(0, added)
    }

    @Test
    fun `double click starts the inline rename and commit reports the new name`() {
        val tabs = tabs()
        val committed = ArrayList<Pair<Int, String>>()
        tabs.onRenameCommitted = { index, name ->
            committed += index to name
            true
        }
        paint(tabs)

        doubleClick(tabs, tabs.tabBoundsForTests(1)!!)
        assertTrue(tabs.isRenaming)
        val editor = tabs.renameEditorForTests()
        assertNotNull(editor)
        assertEquals("Second", editor!!.text)

        editor.text = "Renamed"
        tabs.commitRename()
        assertFalse(tabs.isRenaming)
        assertEquals(listOf(1 to "Renamed"), committed)
    }

    @Test
    fun `a rejected name keeps the editor open until it is cancelled`() {
        val tabs = tabs()
        tabs.onRenameCommitted = { _, _ -> false }
        paint(tabs)

        doubleClick(tabs, tabs.tabBoundsForTests(0)!!)
        tabs.renameEditorForTests()!!.text = "duplicate"
        tabs.commitRename()
        assertTrue(tabs.isRenaming, "a rejected name must not close the editor")

        tabs.cancelRename()
        assertFalse(tabs.isRenaming)
    }

    @Test
    fun `the rename editor uses the selected tab fill and inverted text`() {
        val tabs = tabs()
        paint(tabs)
        tabs.beginRename(0)
        val editor = tabs.renameEditorForTests()
        assertNotNull(editor)
        val theme = tabs.theme
        assertEquals(theme.headerSelectionBackground, editor!!.background)
        assertEquals(theme.headerSelectionForeground, editor.foreground)
        assertEquals(theme.headerSelectionForeground, editor.caretColor)
    }

    @Test
    fun `renaming is unavailable when editing is disabled`() {
        val tabs = tabs()
        tabs.editingEnabled = false
        paint(tabs)

        doubleClick(tabs, tabs.tabBoundsForTests(0)!!)
        assertFalse(tabs.isRenaming)
    }

    @Test
    fun `right click selects the sheet and opens the menu callback`() {
        val tabs = tabs()
        var selected = -1
        var popup = -1
        tabs.onSelect = { selected = it }
        tabs.onPopup = { index, _ -> popup = index }
        paint(tabs)

        rightClick(tabs, tabs.tabBoundsForTests(1)!!)
        assertEquals(1, selected)
        assertEquals(1, popup)
    }

    @Test
    fun `selecting a sheet reports its index`() {
        val tabs = tabs()
        var selected = -1
        tabs.onSelect = { selected = it }
        paint(tabs)

        click(tabs, tabs.tabBoundsForTests(2)!!)
        assertEquals(2, selected)
    }

    @Test
    fun `the wheel rotated toward the user scrolls toward the later tabs`() {
        val tabs = scrollableTabs()
        paint(tabs)

        tabs.scrollWheel(+1)

        assertEquals(24, tabs.offsetForTests(), "a toward-the-user wheel step scrolls right by one notch")
    }

    @Test
    fun `the wheel rotated away from the user scrolls back`() {
        val tabs = scrollableTabs()
        paint(tabs)
        tabs.scrollWheel(+3)
        val scrolled = tabs.offsetForTests()

        tabs.scrollWheel(-1)

        assertEquals(scrolled - 24, tabs.offsetForTests(), "an away-from-the-user wheel step scrolls back one notch")
    }

    @Test
    fun `scrolling past the last tab clamps at the end of the strip`() {
        val tabs = scrollableTabs()
        paint(tabs)

        repeat(10) { tabs.scrollWheel(+100) }
        val atEnd = tabs.offsetForTests()
        tabs.scrollWheel(+100)

        assertTrue(atEnd > 0, "the strip must scroll before it clamps")
        assertEquals(atEnd, tabs.offsetForTests(), "the offset never grows past the end of the strip")
    }

    // ------------------------------------------------------------------ helpers

    private fun tabs(): XlsSheetTabs {
        val tabs = XlsSheetTabs()
        tabs.sheets = listOf(
            SheetTab(0, "First", hidden = false),
            SheetTab(1, "Second", hidden = false),
            SheetTab(2, "Third", hidden = false),
        )
        tabs.selectedIndex = 0
        tabs.theme = XlsTheme.current(false)
        tabs.size = Dimension(600, tabs.preferredSize.height)
        return tabs
    }

    /**
     * A strip too narrow for its tabs, so the scroll offset can actually grow: `maxOffset()` is
     * positive and the wheel handler has somewhere to scroll.
     */
    private fun scrollableTabs(): XlsSheetTabs {
        val tabs = tabs()
        tabs.size = Dimension(40, tabs.preferredSize.height)
        return tabs
    }

    /** Paints once so the component lays the tabs out, as it does before a real click. */
    private fun paint(tabs: XlsSheetTabs) {
        val image = BufferedImage(maxOf(tabs.width, 1), maxOf(tabs.height, 1), BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        try {
            tabs.paint(graphics)
        } finally {
            graphics.dispose()
        }
    }

    private fun click(tabs: XlsSheetTabs, bounds: Rectangle) {
        press(tabs, bounds, clickCount = 1)
    }

    private fun doubleClick(tabs: XlsSheetTabs, bounds: Rectangle) {
        press(tabs, bounds, clickCount = 2)
    }

    private fun press(tabs: XlsSheetTabs, bounds: Rectangle, clickCount: Int) {
        val x = bounds.x + bounds.width / 2
        val y = bounds.y + bounds.height / 2
        tabs.dispatchEvent(
            MouseEvent(
                tabs,
                MouseEvent.MOUSE_PRESSED,
                System.currentTimeMillis(),
                InputEvent.BUTTON1_DOWN_MASK,
                x,
                y,
                clickCount,
                false,
                MouseEvent.BUTTON1,
            ),
        )
    }

    private fun rightClick(tabs: XlsSheetTabs, bounds: Rectangle) {
        val x = bounds.x + bounds.width / 2
        val y = bounds.y + bounds.height / 2
        tabs.dispatchEvent(
            MouseEvent(
                tabs,
                MouseEvent.MOUSE_PRESSED,
                System.currentTimeMillis(),
                InputEvent.BUTTON3_DOWN_MASK,
                x,
                y,
                1,
                true,
                MouseEvent.BUTTON3,
            ),
        )
    }
}
