package org.cprime.xlsviewer.ui

import org.cprime.xlsviewer.model.DiffMark
import org.cprime.xlsviewer.model.SheetTab
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Dimension
import java.awt.Rectangle
import java.awt.image.BufferedImage

/**
 * Painting of the sheet tab strip: the selected tab carries the same marker as a selected
 * row/column header band - a solid `headerSelectionBackground` fill with an inverted
 * `headerSelectionForeground` label and no accent strip; the `.xlsx` tab colour strip and diff
 * dots stay on top of that fill.
 */
class SheetTabsRenderTest {

    @Test
    fun `the selected tab is filled with the header selection background and has no accent strip`() {
        val tabs = tabs(selected = 0)
        val image = paint(tabs)
        val theme = tabs.theme
        val bounds = tabs.tabBoundsForTests(0)!!
        val fill = color(theme.headerSelectionBackground)

        for (y in bounds.y until bounds.y + 2) {
            for (x in bounds.x until bounds.x + bounds.width) {
                assertEquals(fill, rgb(image, x, y), "selected tab top pixel at ($x, $y)")
            }
        }
        assertEquals(
            0,
            countColorInRect(image, color(theme.accent), rect(bounds.x, bounds.x + bounds.width, bounds.y, bounds.y + 2)),
            "no accent strip along the top of the selected tab",
        )
        // Unselected tabs paint a separator in the rightmost column of their bounds
        // (XlsHeaders.paintComponent); the selected tab skips it, so that column stays pure fill.
        val edge = bounds.x + bounds.width - 1
        assertEquals(
            0,
            countColorInRect(image, color(theme.separator), rect(edge, edge + 1, bounds.y, bounds.y + bounds.height)),
            "the selected tab has no right separator",
        )
    }

    @Test
    fun `the selected tab label is drawn in the header selection foreground`() {
        val tabs = tabs(selected = 0)
        val image = paint(tabs)
        val theme = tabs.theme
        val bounds = tabs.tabBoundsForTests(0)!!
        val inside = rect(bounds.x, bounds.x + bounds.width, bounds.y, bounds.y + bounds.height)

        assertTrue(
            countColorInRect(image, color(theme.headerSelectionForeground), inside) > 0,
            "the selected tab label uses the inverted foreground",
        )
        assertEquals(
            0,
            countColorInRect(image, color(theme.tabForeground), inside),
            "the selected tab label is not drawn in the plain tab foreground",
        )
    }

    @Test
    fun `unselected tabs keep the plain background, foreground and separator`() {
        val tabs = tabs(selected = 0)
        val image = paint(tabs)
        val theme = tabs.theme
        val bounds = tabs.tabBoundsForTests(1)!!
        val inside = rect(bounds.x, bounds.x + bounds.width, bounds.y, bounds.y + bounds.height)

        assertEquals(color(theme.tabBackground), rgb(image, bounds.x, bounds.y), "unselected tab top-left pixel")
        assertEquals(color(theme.tabBackground), rgb(image, bounds.x + bounds.width - 2, bounds.y + bounds.height - 1), "unselected tab bottom-right interior")
        assertEquals(
            0,
            countColorInRect(image, color(theme.headerSelectionBackground), inside),
            "an unselected tab has no selection fill",
        )
        assertEquals(
            color(theme.separator),
            rgb(image, bounds.x + bounds.width - 1, bounds.y + bounds.height / 2),
            "unselected tab keeps its right separator",
        )
        assertTrue(
            countColorInRect(image, color(theme.tabForeground), inside) > 0,
            "unselected tab label uses the plain tab foreground",
        )
    }

    @Test
    fun `the xlsx tab color strip stays on top of the selected fill`() {
        val strip = Color(0x33, 0x66, 0xCC).rgb
        val tabs = tabs(
            selected = 0,
            sheets = listOf(
                SheetTab(0, "First", hidden = false, tabColor = 0xFF000000.toInt() or strip),
                SheetTab(1, "Second", hidden = false),
                SheetTab(2, "Third", hidden = false),
            ),
        )
        val image = paint(tabs)
        val theme = tabs.theme
        val bounds = tabs.tabBoundsForTests(0)!!
        val stripColor = color(Color(strip))
        val fill = color(theme.headerSelectionBackground)

        for (y in bounds.y + bounds.height - 3 until bounds.y + bounds.height) {
            for (x in bounds.x until bounds.x + bounds.width) {
                assertEquals(stripColor, rgb(image, x, y), "tab colour strip pixel at ($x, $y)")
            }
        }
        // The label is centred horizontally with a margin of at least 6 px, so the edge columns
        // above the strip stay plain fill.
        for (x in bounds.x until bounds.x + 6) {
            assertEquals(fill, rgb(image, x, bounds.y + bounds.height - 4), "row above the strip at x=$x")
        }
    }

    @Test
    fun `the selected tab uses the same fill in the excel colors theme`() {
        val tabs = tabs(selected = 0, theme = XlsTheme.current(true))
        val image = paint(tabs)
        val theme = tabs.theme
        val bounds = tabs.tabBoundsForTests(0)!!
        val fill = color(theme.headerSelectionBackground)

        for (y in bounds.y until bounds.y + 2) {
            for (x in bounds.x until bounds.x + bounds.width) {
                assertEquals(fill, rgb(image, x, y), "excel colors selected tab top pixel at ($x, $y)")
            }
        }
        assertEquals(
            0,
            countColorInRect(image, color(theme.accent), rect(bounds.x, bounds.x + bounds.width, bounds.y, bounds.y + 2)),
            "no accent strip in the excel colors theme",
        )
    }

    @Test
    fun `the diff dot stays visible on the selected tab`() {
        val tabs = tabs(
            selected = 0,
            sheets = listOf(
                SheetTab(0, "First", hidden = false, mark = DiffMark.CHANGED),
                SheetTab(1, "Second", hidden = false),
                SheetTab(2, "Third", hidden = false),
            ),
        )
        val image = paint(tabs)
        val theme = tabs.theme
        val bounds = tabs.tabBoundsForTests(0)!!
        val inside = rect(bounds.x, bounds.x + bounds.width, bounds.y, bounds.y + bounds.height)

        assertTrue(
            countColorInRect(image, color(theme.markColor(DiffMark.CHANGED)), inside) > 0,
            "the diff dot is drawn over the selected fill",
        )
    }

    // ------------------------------------------------------------------ helpers

    private fun tabs(
        selected: Int,
        theme: XlsTheme = XlsTheme.current(false),
        sheets: List<SheetTab> = listOf(
            SheetTab(0, "First", hidden = false),
            SheetTab(1, "Second", hidden = false),
            SheetTab(2, "Third", hidden = false),
        ),
    ): XlsSheetTabs {
        val tabs = XlsSheetTabs()
        tabs.sheets = sheets
        tabs.selectedIndex = selected
        tabs.theme = theme
        tabs.editingEnabled = false
        tabs.size = Dimension(600, tabs.preferredSize.height)
        return tabs
    }

    private fun paint(tabs: XlsSheetTabs): BufferedImage {
        val image = BufferedImage(maxOf(tabs.width, 1), maxOf(tabs.height, 1), BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            tabs.paint(graphics)
        } finally {
            graphics.dispose()
        }
        return image
    }

    private fun rect(fromX: Int, untilX: Int, fromY: Int, untilY: Int) = Rect(fromX, untilX, fromY, untilY)

    private fun color(color: Color): Int = color.rgb and 0xFFFFFF

    private fun rgb(image: BufferedImage, x: Int, y: Int): Int = image.getRGB(x, y) and 0xFFFFFF

    private fun countColorInRect(image: BufferedImage, color: Int, rect: Rect): Int {
        var count = 0
        for (y in rect.fromY until rect.untilY) {
            for (x in rect.fromX until rect.untilX) {
                if (rgb(image, x, y) == color) count++
            }
        }
        return count
    }

    private data class Rect(val fromX: Int, val untilX: Int, val fromY: Int, val untilY: Int)
}
