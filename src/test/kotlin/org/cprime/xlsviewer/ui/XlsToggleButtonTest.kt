package org.cprime.xlsviewer.ui

import com.intellij.util.ui.JBUI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.image.BufferedImage
import javax.swing.Icon

/**
 * States of the flat search toggle: the icon swap on selection, the pressed background of the
 * selected state and the square icon-only size, mirroring what [XlsToolbarButton] guarantees for
 * plain buttons.
 */
class XlsToggleButtonTest {

    @Test
    fun `the icon slots carry both states and their disabled variants`() {
        val button = XlsToggleButton(normalIcon, selectedIcon)

        assertSame(normalIcon, button.icon)
        assertSame(selectedIcon, button.selectedIcon)
        assertNotNull(button.disabledIcon, "a flat button must grey its icon when disabled")
        assertNotNull(button.disabledSelectedIcon)
    }

    @Test
    fun `a real click swaps the state through the button model`() {
        val button = XlsToggleButton(normalIcon, selectedIcon)
        var actions = 0
        button.addActionListener { actions++ }

        // A mouse click drives the ToggleButtonModel, never setSelected on the component, so
        // the swap must live in the icon slots the button UI reads from the model.
        button.doClick()
        assertTrue(button.isSelected)
        assertEquals(1, actions, "the click must fire the action like a real mouse press does")

        button.doClick()
        assertFalse(button.isSelected)
        assertEquals(2, actions)
    }

    @Test
    fun `the selected state paints the pressed background`() {
        val unchecked = render(unselectedButton())
        val checked = render(selectedButton())

        assertEquals(BACKGROUND.rgb, unchecked.sample(), "an idle toggle must stay transparent")
        assertEquals(
            JBUI.CurrentTheme.ActionButton.pressedBackground().rgb,
            checked.sample(),
            "the selected state reads as kept down",
        )
        assertNotEquals(unchecked.sample(), checked.sample())
    }

    @Test
    fun `a square toggle is as wide as it is tall`() {
        val size = XlsToggleButton(normalIcon).preferredSize
        assertEquals(size.height, size.width)
    }

    private fun unselectedButton(): XlsToggleButton = XlsToggleButton(normalIcon, selectedIcon).apply {
        size = Dimension(JBUI.scale(40), JBUI.scale(28))
    }

    private fun selectedButton(): XlsToggleButton = XlsToggleButton(normalIcon, selectedIcon).apply {
        size = Dimension(JBUI.scale(40), JBUI.scale(28))
        isSelected = true
    }

    private fun render(button: XlsToggleButton): BufferedImage {
        val image = BufferedImage(button.width, button.height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.color = BACKGROUND
            g.fillRect(0, 0, image.width, image.height)
            button.paint(g)
        } finally {
            g.dispose()
        }
        return image
    }

    /** A pixel at the top edge, away from the icon painted in the middle. */
    private fun BufferedImage.sample(): Int = getRGB(width / 2, 2)

    private companion object {
        val BACKGROUND: Color = Color(0xF2, 0xF2, 0xF2)

        // Two distinct stub instances so assertSame can tell the states apart.
        val normalIcon: Icon = StubIcon()
        val selectedIcon: Icon = StubIcon()
    }

    private class StubIcon : Icon {
        override fun getIconWidth(): Int = 16
        override fun getIconHeight(): Int = 16
        override fun paintIcon(c: Component?, g: java.awt.Graphics, x: Int, y: Int) = Unit
    }
}
