package org.cprime.xlsviewer.ui

import com.intellij.util.ui.JBUI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Dimension
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Paints a header button in all three states. The assertions guard the pressed feedback that a
 * plain JButton lacks; the PNG artifact (build/reports/render/toolbar-states.png) makes the
 * difference visible without launching the IDE.
 */
class ToolbarButtonRenderTest {

    @Test
    fun `toolbar button paints hover and pressed states`() {
        val idle = render(State.IDLE)
        val hover = render(State.HOVER)
        val pressed = render(State.PRESSED)
        writeImage(idle, hover, pressed)

        assertEquals(BACKGROUND.rgb, idle.sample())
        assertNotEquals(BACKGROUND.rgb, hover.sample(), "hover must be visible")
        assertNotEquals(hover.sample(), pressed.sample(), "pressed must differ from hover")
        assertTrue(
            luminance(pressed.sample()) < luminance(hover.sample()),
            "the pressed state must be darker than hover",
        )
    }

    private fun render(state: State): BufferedImage {
        val button = XlsToolbarButton("+")
        button.margin = JBUI.insets(2, 8)
        button.size = Dimension(JBUI.scale(40), JBUI.scale(28))
        when (state) {
            State.IDLE -> Unit
            State.HOVER -> button.model.isRollover = true
            State.PRESSED -> {
                button.model.isRollover = true
                button.model.isArmed = true
                button.model.isPressed = true
            }
        }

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

    /** A pixel at the top edge, away from the label painted in the middle. */
    private fun BufferedImage.sample(): Int = getRGB(width / 2, 2)

    private fun luminance(rgb: Int): Float {
        val color = Color(rgb, true)
        return 0.2126f * color.red + 0.7152f * color.green + 0.0722f * color.blue
    }

    private fun writeImage(vararg images: BufferedImage) {
        val gap = JBUI.scale(8)
        val width = images.sumOf { it.width } + gap * (images.size + 1)
        val height = images.maxOf { it.height } + gap * 2
        val sheet = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = sheet.createGraphics()
        try {
            g.color = BACKGROUND
            g.fillRect(0, 0, width, height)
            var x = gap
            for (image in images) {
                g.drawImage(image, x, gap, null)
                x += image.width + gap
            }
        } finally {
            g.dispose()
        }
        val dir = File("build/reports/render")
        dir.mkdirs()
        ImageIO.write(sheet, "png", File(dir, "toolbar-states.png"))
    }

    private enum class State { IDLE, HOVER, PRESSED }

    private companion object {
        val BACKGROUND: Color = Color(0xF2, 0xF2, 0xF2)
    }
}
