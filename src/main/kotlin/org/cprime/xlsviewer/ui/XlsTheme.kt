package org.cprime.xlsviewer.ui

import com.intellij.ui.JBColor
import com.intellij.util.ui.UIUtil
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.DiffMark
import org.cprime.xlsviewer.model.MergeMark
import java.awt.Color
import javax.swing.UIManager

/**
 * Colors used by the grid. Excel stores absolute colors, which look wrong on a dark
 * theme, so by default we keep fills as-is but derive "empty" backgrounds and very dark
 * text from the IDE theme.
 */
class XlsTheme private constructor(
    val originalColors: Boolean,
    val dark: Boolean,
    val sheetBackground: Color,
    val gridLine: Color,
    val headerBackground: Color,
    val headerForeground: Color,
    /**
     * Solid fill of a selected row/column header band: [accent] blended 18% towards black
     * ([HEADER_SELECTION_SHADE]), so the inverted white label stays readable. It does not depend on
     * [originalColors] - the accent comes from the IDE theme, and in the "use Excel colors" mode
     * the blue stays visible on the light grey header background.
     */
    val headerSelectionBackground: Color,
    /**
     * Label colour inside a selected header band, inverted against
     * [headerSelectionBackground] through [headerSelectionText]: white for the standard accent,
     * black for an anomalously light accent.
     */
    val headerSelectionForeground: Color,
    val selectionFill: Color,
    val selectionOutline: Color,
    val defaultText: Color,
    val defaultBorder: Color,
    val separator: Color,
    val accent: Color,
    val tabBackground: Color,
    val tabSelected: Color,
    val tabForeground: Color,
    val diffChanged: Color,
    val diffAdded: Color,
    val diffDeleted: Color,
    val mergeConflict: Color,
    val mergeResolved: Color,
    val searchMatch: Color,
    val searchCurrent: Color,
    val placeholderBackground: Color,
    val placeholderStripe: Color,
    val gapLine: Color,
    val activeCellOutline: Color,
    /**
     * Colour of the frozen-pane boundary line (a 2px line along the last frozen column and row,
     * continued in the headers). With "use Excel colors" it is the neutral grey of a default cell
     * border; otherwise it is [sheetBackground] blended 42% towards [defaultText] - between
     * [gapLine] and [defaultBorder].
     */
    val freezeBoundary: Color,
) {
    fun textColor(style: CellStyleModel): Color {
        val explicit = style.font.color ?: return defaultText
        val color = Color(explicit, true)
        if (originalColors) return color
        // On a dark theme, near-black text on an unfilled cell becomes unreadable.
        if (dark && style.fillColor == null && luminance(color) < 0.35f) return defaultText
        return color
    }

    fun borderColor(argb: Int): Color = if (argb == 0) defaultBorder else Color(argb, true)

    fun markColor(mark: DiffMark): Color = when (mark) {
        DiffMark.CHANGED -> diffChanged
        DiffMark.ADDED -> diffAdded
        DiffMark.DELETED -> diffDeleted
    }

    fun markTint(mark: DiffMark): Color {
        val base = markColor(mark)
        return Color(base.red, base.green, base.blue, DIFF_TINT_ALPHA)
    }

    fun mergeColor(mark: MergeMark): Color = when (mark) {
        MergeMark.CONFLICT -> mergeConflict
        MergeMark.RESOLVED -> mergeResolved
    }

    fun mergeTint(mark: MergeMark): Color {
        val base = mergeColor(mark)
        val alpha = if (mark == MergeMark.CONFLICT) MERGE_TINT_ALPHA else 0
        return Color(base.red, base.green, base.blue, alpha)
    }

    /**
     * Translucent fill of a search hit. The active hit gets [SEARCH_CURRENT_TINT_ALPHA] and the
     * warmer [searchCurrent] base, so "where am I" reads on top of the plain match tints.
     */
    fun searchTint(current: Boolean): Color {
        val base = if (current) searchCurrent else searchMatch
        val alpha = if (current) SEARCH_CURRENT_TINT_ALPHA else SEARCH_TINT_ALPHA
        return Color(base.red, base.green, base.blue, alpha)
    }

    companion object {
        private const val SELECTION_ALPHA = 60
        private const val DIFF_TINT_ALPHA = 34

        /** Stronger than [DIFF_TINT_ALPHA]: an unresolved conflict has to stand out from the diff marks. */
        private const val MERGE_TINT_ALPHA = 68

        /** Search tints sit above the cell fill but stay below text and outlines. */
        private const val SEARCH_TINT_ALPHA = 64

        /** Stronger than [SEARCH_TINT_ALPHA]: the active hit has to stand out from the other matches. */
        private const val SEARCH_CURRENT_TINT_ALPHA = 110

        /** Share of black blended into [accent] for the selected header band, darkening it for white text. */
        private const val HEADER_SELECTION_SHADE = 0.18

        /** Relative luminance above which a selected header band takes black text instead of white. */
        private const val HEADER_SELECTION_TEXT_THRESHOLD = 0.55f

        fun current(originalColors: Boolean): XlsTheme {
            val dark = !JBColor.isBright()
            val sheetBackground = if (originalColors) Color.WHITE else UIUtil.getPanelBackground()
            val defaultText = if (originalColors) Color.BLACK else UIUtil.getLabelForeground()
            val gridLine = if (originalColors) Color(0xD0, 0xD0, 0xD0) else blend(sheetBackground, defaultText, 0.22)
            val headerBackground = if (originalColors) Color(0xF3, 0xF3, 0xF3) else blend(sheetBackground, defaultText, 0.06)
            val headerForeground = if (originalColors) Color(0x44, 0x44, 0x44) else defaultText
            val accent = UIManager.getColor("Component.focusColor")?.takeIf { it.alpha > 0 }
                ?: Color(0x35, 0x7A, 0xD6)
            val selectionBase = UIManager.getColor("Table.selectionBackground")?.takeIf { it.alpha > 0 } ?: accent
            val headerSelectionBackground = blend(accent, Color.BLACK, HEADER_SELECTION_SHADE)
            return XlsTheme(
                originalColors = originalColors,
                dark = dark,
                sheetBackground = sheetBackground,
                gridLine = gridLine,
                headerBackground = headerBackground,
                headerForeground = headerForeground,
                headerSelectionBackground = headerSelectionBackground,
                headerSelectionForeground = headerSelectionText(headerSelectionBackground),
                selectionFill = Color(selectionBase.red, selectionBase.green, selectionBase.blue, SELECTION_ALPHA),
                selectionOutline = selectionBase,
                defaultText = defaultText,
                defaultBorder = if (originalColors) Color(0x80, 0x80, 0x80) else blend(sheetBackground, defaultText, 0.55),
                separator = blend(sheetBackground, defaultText, 0.18),
                accent = accent,
                tabBackground = headerBackground,
                tabSelected = if (originalColors) Color.WHITE else blend(sheetBackground, defaultText, 0.02),
                tabForeground = headerForeground,
                diffChanged = if (dark) Color(0xF2C14E) else Color(0xD89E00),
                diffAdded = if (dark) Color(0x4CC26A) else Color(0x2C9A48),
                diffDeleted = if (dark) Color(0xF06A6A) else Color(0xC93B3B),
                mergeConflict = if (dark) Color(0xE8833A) else Color(0xC25E00),
                mergeResolved = if (dark) Color(0x7AA8E0) else Color(0x3A6EB0),
                searchMatch = if (dark) Color(0xE8, 0xC4, 0x5A) else Color(0xFF, 0xC1, 0x07),
                searchCurrent = if (dark) Color(0xFF, 0x9F, 0x43) else Color(0xF5, 0x7C, 0x00),
                placeholderBackground = if (originalColors) Color(0xEF, 0xEF, 0xEF) else blend(sheetBackground, defaultText, 0.06),
                placeholderStripe = if (originalColors) Color(0xD8, 0xD8, 0xD8) else blend(sheetBackground, defaultText, 0.13),
                gapLine = if (originalColors) Color(0x90, 0x90, 0x90) else blend(sheetBackground, defaultText, 0.38),
                activeCellOutline = if (dark) Color.WHITE else Color.BLACK,
                freezeBoundary = if (originalColors) Color(0x80, 0x80, 0x80) else blend(sheetBackground, defaultText, 0.42),
            )
        }

        fun blend(base: Color, other: Color, ratio: Double): Color {
            val r = ratio.coerceIn(0.0, 1.0)
            return Color(
                (base.red + (other.red - base.red) * r).toInt().coerceIn(0, 255),
                (base.green + (other.green - base.green) * r).toInt().coerceIn(0, 255),
                (base.blue + (other.blue - base.blue) * r).toInt().coerceIn(0, 255),
            )
        }

        /**
         * Label colour of a selected header band on [background]: white for the usual dark accent,
         * black when the relative luminance is above [HEADER_SELECTION_TEXT_THRESHOLD].
         */
        fun headerSelectionText(background: Color): Color =
            if (luminance(background) > HEADER_SELECTION_TEXT_THRESHOLD) Color.BLACK else Color.WHITE

        /** Relative luminance, 0..1. */
        fun luminance(color: Color): Float {
            val r = color.red / 255f
            val g = color.green / 255f
            val b = color.blue / 255f
            return 0.2126f * r + 0.7152f * g + 0.0722f * b
        }
    }
}
