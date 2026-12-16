package org.cprime.xlsviewer.ui

import com.intellij.util.ui.JBUI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Dimension
import javax.swing.BorderFactory
import javax.swing.JLabel
import javax.swing.JPanel

/**
 * Checks the header layout without the platform: a wide header keeps the sheet group and the
 * actions on one row, a narrow one moves the actions below and wraps them, and the two groups
 * never overlap (which is what a plain BorderLayout WEST/EAST pair does).
 */
class XlsHeaderLayoutTest {

    @Test
    fun `wide header keeps one row and right-aligns actions`() {
        val header = header(width = 900)
        header.doLayout()

        val sheet = header.getComponent(0)
        val combo = header.getComponent(1)
        val firstAction = header.getComponent(2)
        val lastAction = header.getComponent(header.componentCount - 1)

        assertTrue(firstAction.bounds.x >= combo.bounds.x + combo.bounds.width, "actions follow the sheet group")
        assertEquals(header.width - header.insets.right, lastAction.bounds.x + lastAction.bounds.width)
        assertTrue(sameCentre(sheet, firstAction), "components are vertically centred")
        assertTrue(sameCentre(combo, firstAction), "components are vertically centred")
    }

    @Test
    fun `narrow header moves actions below the sheet group`() {
        val header = header(width = 360)
        header.doLayout()

        val combo = header.getComponent(1)
        val firstAction = header.getComponent(2)

        assertTrue(firstAction.bounds.y >= combo.bounds.y + combo.bounds.height)
        assertFalse(combo.bounds.intersects(firstAction.bounds))
    }

    @Test
    fun `left-aligned actions sit right behind the left group, not at the right edge`() {
        val header = header(width = 900, actionsRightAligned = false)
        header.doLayout()

        val combo = header.getComponent(1)
        val firstAction = header.getComponent(2)
        val lastAction = header.getComponent(header.componentCount - 1)

        assertEquals(
            combo.bounds.x + combo.bounds.width + JBUI.scale(12),
            firstAction.bounds.x,
            "the actions follow the left group with the group gap",
        )
        assertNotEquals(
            header.width - header.insets.right,
            lastAction.bounds.x + lastAction.bounds.width,
            "the action group is no longer pinned to the right edge",
        )
    }

    @Test
    fun `left-aligned actions still wrap below the left group when narrow`() {
        val header = header(width = 360, actionsRightAligned = false)
        header.doLayout()

        val combo = header.getComponent(1)
        val firstAction = header.getComponent(2)

        assertTrue(firstAction.bounds.y >= combo.bounds.y + combo.bounds.height)
        assertFalse(combo.bounds.intersects(firstAction.bounds))
    }

    @Test
    fun `very narrow header wraps actions over several rows`() {
        val header = header(width = 180)
        header.doLayout()

        val rows = (2 until header.componentCount).map { header.getComponent(it).bounds.y }.distinct()
        assertTrue(rows.size >= 2, "actions must wrap over several rows, got $rows")
    }

    @Test
    fun `preferred height follows the wrapped rows`() {
        val wide = header(width = 900).preferredSize.height
        val narrow = header(width = 180).preferredSize.height
        assertTrue(narrow > wide, "narrow=$narrow wide=$wide")
    }

    @Test
    fun `sheet group never overlaps the actions`() {
        for (width in 200..1000 step 25) {
            val header = header(width)
            header.doLayout()
            val left = (0 until 2).map { header.getComponent(it).bounds }
            val right = (2 until header.componentCount).map { header.getComponent(it).bounds }
            for (sheet in left) {
                for (action in right) {
                    assertFalse(sheet.intersects(action), "sheet overlaps an action at width=$width")
                }
            }
            for (i in right.indices) {
                for (j in i + 1 until right.size) {
                    assertFalse(right[i].intersects(right[j]), "actions overlap at width=$width")
                }
            }
        }
    }

    private fun header(width: Int, actionsRightAligned: Boolean = true): JPanel {
        val header = JPanel(XlsHeaderLayout(leftCount = 2, actionsRightAligned = actionsRightAligned))
        header.border = BorderFactory.createEmptyBorder(4, 6, 4, 6)
        header.add(fixed(60, 24))
        header.add(fixed(190, 28))
        repeat(5) { header.add(fixed(38, 38)) }
        header.size = Dimension(width, 200)
        return header
    }

    private fun fixed(width: Int, height: Int): JLabel = JLabel().apply {
        preferredSize = Dimension(width, height)
    }

    private fun sameCentre(a: Component, b: Component): Boolean =
        kotlin.math.abs((a.y + a.height / 2) - (b.y + b.height / 2)) <= 1
}
