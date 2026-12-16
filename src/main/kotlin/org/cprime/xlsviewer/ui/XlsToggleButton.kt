package org.cprime.xlsviewer.ui

import com.intellij.openapi.util.IconLoader
import com.intellij.util.ui.JBUI
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.Icon
import javax.swing.JToggleButton

/**
 * Flat toggle button for the search toolbar (match case, whole book, ...).
 *
 * It keeps the flat look of [XlsToolbarButton] - the platform button UI is not used for the
 * background - with one extra state: the selected one. A selected toggle is painted with the
 * pressed background and shows [selectedIcon], so an active filter reads as "kept down" without
 * a heavy checkbox look.
 *
 * [square] makes icon-only buttons square, like in [XlsToolbarButton]: the LAF gives them a wide
 * minimum width otherwise.
 */
class XlsToggleButton(
    private val normalIcon: Icon,
    private val selectedIcon: Icon = normalIcon,
    private val square: Boolean = true,
) : JToggleButton() {

    init {
        isFocusable = false
        isOpaque = false
        isContentAreaFilled = false
        isBorderPainted = false
        isRolloverEnabled = true
        isFocusPainted = false
        // A click changes the button model, never a selected flag on this class, so the states
        // live in the standard icon slots: the button UI picks the icon from the model
        // (BasicToggleButtonUI), which keeps the swap working for real clicks as well. The
        // disabled variants keep the flat look honest, like in XlsToolbarButton.
        setIcon(normalIcon)
        setSelectedIcon(selectedIcon)
        setDisabledSelectedIcon(IconLoader.getDisabledIcon(selectedIcon))
    }

    /** Same disabled-icon sync as [XlsToolbarButton]: a flat button greys nothing by itself. */
    override fun setIcon(icon: Icon?) {
        super.setIcon(icon)
        disabledIcon = icon?.let { IconLoader.getDisabledIcon(it) }
    }

    override fun paintComponent(g: Graphics) {
        paintState(g)
        super.paintComponent(g)
    }

    private fun paintState(g: Graphics) {
        val model = model
        if (!model.isEnabled) return
        val color = when {
            model.isArmed && model.isPressed -> JBUI.CurrentTheme.ActionButton.pressedBackground()
            isSelected -> JBUI.CurrentTheme.ActionButton.pressedBackground()
            model.isRollover -> JBUI.CurrentTheme.ActionButton.hoverBackground()
            else -> return
        }
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = color
            val arc = JBUI.scale(JBUI.getInt("Button.arc", 6))
            g2.fillRoundRect(0, 0, width, height, arc, arc)
        } finally {
            g2.dispose()
        }
    }

    override fun getPreferredSize(): Dimension {
        val size = super.getPreferredSize()
        return if (square) Dimension(size.height, size.height) else size
    }
}
