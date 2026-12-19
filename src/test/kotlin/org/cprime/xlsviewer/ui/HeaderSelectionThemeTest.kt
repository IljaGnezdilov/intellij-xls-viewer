package org.cprime.xlsviewer.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color

/**
 * Header selection theme tokens: the selected header band is an opaque accent fill darkened for
 * readability with an inverted label (white on the usual accent, black only on an anomalously
 * light accent), and the label-colour rule prefers the selection over the spare "+".
 */
class HeaderSelectionThemeTest {

    @Test
    fun `default theme derives the header selection fill from the accent`() {
        val theme = XlsTheme.current(false)
        assertEquals(XlsTheme.blend(theme.accent, Color.BLACK, 0.18), theme.headerSelectionBackground)
        assertEquals(Color.WHITE, theme.headerSelectionForeground)
        assertTrue(
            XlsTheme.luminance(theme.headerSelectionBackground) <= 0.55f,
            "the standard accent must stay dark enough for the white inverted label",
        )
    }

    @Test
    fun `excel colors theme uses the same header selection tokens`() {
        val theme = XlsTheme.current(true)
        assertEquals(XlsTheme.blend(theme.accent, Color.BLACK, 0.18), theme.headerSelectionBackground)
        assertEquals(Color.WHITE, theme.headerSelectionForeground)
    }

    @Test
    fun `header selection text is black on white and white on black`() {
        assertEquals(Color.BLACK, XlsTheme.headerSelectionText(Color.WHITE))
        assertEquals(Color.WHITE, XlsTheme.headerSelectionText(Color.BLACK))
    }

    @Test
    fun `header selection text flips at the luminance threshold`() {
        val above = Color(141, 141, 141)
        val below = Color(140, 140, 140)
        assertTrue(XlsTheme.luminance(above) > 0.55f)
        assertTrue(XlsTheme.luminance(below) < 0.55f)
        assertEquals(Color.BLACK, XlsTheme.headerSelectionText(above))
        assertEquals(Color.WHITE, XlsTheme.headerSelectionText(below))
    }

    @Test
    fun `header label colour prefers selected over spare`() {
        val theme = XlsTheme.current(false)
        assertEquals(theme.headerSelectionForeground, headerLabelColor(theme, selected = true, spare = false))
        assertEquals(theme.headerSelectionForeground, headerLabelColor(theme, selected = true, spare = true))
        assertEquals(theme.accent, headerLabelColor(theme, selected = false, spare = true))
        assertEquals(theme.headerForeground, headerLabelColor(theme, selected = false, spare = false))
    }
}
