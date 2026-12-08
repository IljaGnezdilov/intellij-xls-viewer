package org.cprime.xlsviewer.model

enum class HAlign { GENERAL, LEFT, CENTER, RIGHT, FILL, JUSTIFY, CENTER_ACROSS, DISTRIBUTED }

enum class VAlign { TOP, CENTER, BOTTOM, JUSTIFY, DISTRIBUTED }

/**
 * Border line style. [lineWidth] is measured in device independent pixels at 100% zoom.
 */
enum class BorderKind(val lineWidth: Int, val isDashed: Boolean = false) {
    NONE(0),
    HAIR(1),
    THIN(1),
    MEDIUM(2),
    THICK(3),
    DASHED(1, isDashed = true),
    DOTTED(1, isDashed = true),
    DOUBLE(1),
}

/** [color] is ARGB, or 0 when the cell relies on the default theme border color. */
data class BorderSide(val kind: BorderKind, val color: Int) {
    val visible: Boolean get() = kind != BorderKind.NONE

    companion object {
        val NONE = BorderSide(BorderKind.NONE, 0)
    }
}

data class Borders(
    val left: BorderSide = BorderSide.NONE,
    val right: BorderSide = BorderSide.NONE,
    val top: BorderSide = BorderSide.NONE,
    val bottom: BorderSide = BorderSide.NONE,
) {
    val visible: Boolean get() = left.visible || right.visible || top.visible || bottom.visible

    companion object {
        val NONE = Borders()
    }
}

/**
 * Font description. [color] is ARGB, or null when the text uses the IDE theme foreground color.
 */
data class FontModel(
    val name: String,
    val sizePt: Float,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikeout: Boolean = false,
    val color: Int? = null,
)

/**
 * Resolved formatting of a single cell (an XF record).
 *
 * [fillColor] is ARGB of a solid fill, or null when the cell is not filled.
 */
data class CellStyleModel(
    val index: Int,
    val font: FontModel,
    val fillColor: Int? = null,
    val borders: Borders = Borders.NONE,
    val hAlign: HAlign = HAlign.GENERAL,
    val vAlign: VAlign = VAlign.BOTTOM,
    val indent: Int = 0,
    val wrap: Boolean = false,
    val shrinkToFit: Boolean = false,
    val rotation: Int = 0,
    /** Excel number format index, needed to format values after an in-place edit. */
    val dataFormatIndex: Int = 0,
    /** Excel number format string, for example `dd.MM.yyyy` or `0.00`. */
    val dataFormat: String = "General",
) {
    /**
     * True when both styles render the same. The XF index is ignored on purpose: BIFF8 uses
     * index 15 for cells without an explicit style while `getCellStyleAt(0)` is the "Normal"
     * record, and both must count as "default formatting" (for "Clear formatting").
     */
    fun sameAppearance(other: CellStyleModel): Boolean = copy(index = 0) == other.copy(index = 0)
}

/**
 * Immutable, de-duplicated table of cell styles. Cells only reference styles by index,
 * exactly like the underlying BIFF XF table.
 */
class StyleTable(
    private val styles: Map<Int, CellStyleModel>,
    val default: CellStyleModel,
) {
    operator fun get(index: Int): CellStyleModel = styles[index] ?: default

    val size: Int get() = styles.size

    /**
     * Returns a table that also holds [added], keeping every existing entry. Used for formatting
     * pasted from another workbook, which has no XF record in this one.
     */
    fun withStyles(added: Map<Int, CellStyleModel>): StyleTable {
        if (added.isEmpty()) return this
        val merged = HashMap<Int, CellStyleModel>(styles.size + added.size)
        merged.putAll(styles)
        merged.putAll(added)
        return StyleTable(merged, default)
    }

    companion object {
        /**
         * Style ids from this value up never come from a parsed workbook: BIFF8 allows a few
         * thousand XF records and OOXML stays in the same order of magnitude. An id at or above
         * this limit therefore always describes formatting pasted from another workbook. Such a
         * style has no XF record yet, so `WorkbookEdit.SetCellStyle` turns it into one when the
         * workbook is written.
         */
        const val PORTABLE_BASE = 1_000_000
    }
}
