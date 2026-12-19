package org.cprime.xlsviewer.parse

import kotlin.math.roundToInt

/**
 * Single source of truth for the row-height and column-width conversions between the model's
 * pixels (at 100% zoom) and the units POI stores: column widths in 1/256 of a character cell
 * (`Sheet.getColumnWidth`/`setColumnWidth`), row heights in points for the parser and in twips
 * (1/20 pt) for `Row.setHeight(short)`.
 *
 * The formulas mirror [WorkbookParser]:
 * - a column of `units` characters is `units / 256 * 7 + 5` pixels (`CHAR_WIDTH_PX` per
 *   character plus `CELL_PADDING_PX` of cell padding);
 * - a row of `points` points is `points * 96 / 72` pixels.
 *
 * Two families of functions exist on purpose. [parseColumnWidthPx] and [rowHeightPx] are the
 * reading path and keep the lenient clamping the parser always had. The editing path -
 * [columnWidthUnits], [rowHeightTwips] and the normalising [editableColumnWidthPx] /
 * [editableRowHeightPx] - maps a pixel value to the closest writable unit within Excel's
 * limits and back, so the model stores exactly what a re-parse after the POI write would
 * return. [columnWidthChars] and [rowHeightPoints] (with their inverses
 * [columnWidthPxFromChars] / [rowHeightPxFromPoints]) are the user-facing units the line size
 * dialog edits.
 */
object LineMetrics {
    /** Pixels per point at 96 DPI: the model's `Float` pixels against POI's points. */
    const val PX_PER_POINT: Float = 96f / 72f

    /** Width of one character cell in pixels at 100% zoom. */
    const val CHAR_WIDTH_PX = 7.0

    /** Extra padding (pixels) added to every column width by Excel. */
    const val CELL_PADDING_PX = 5.0

    /** Smallest column width the parser ever reports. */
    const val MIN_COL_WIDTH_PX = 8f

    /** Largest column width the parser ever reports. */
    const val PARSE_MAX_COL_WIDTH_PX = 3000f

    /** Smallest writable column width in 1/256 character units (about 8 px). */
    const val MIN_COL_UNITS = 110

    /** Largest writable column width in 1/256 character units: Excel's 255 characters. */
    const val MAX_COL_UNITS = 255 * 256

    /** Column width in pixels of [MAX_COL_UNITS] (1790 px). */
    const val MAX_COL_WIDTH_PX: Float = 1790f

    /** Largest row height Excel accepts, in points. */
    const val MAX_ROW_HEIGHT_POINTS = 409f

    /** Smallest writable row height in twips (1/20 pt): 1 point, the size dialog's lower bound. */
    const val MIN_ROW_TWIPS = 20

    /** Largest writable row height in twips: 409 points. */
    const val MAX_ROW_TWIPS = 8180

    /** Smallest row height the parser ever reports, in pixels: 1 point. */
    const val MIN_ROW_HEIGHT_PX: Float = MIN_ROW_TWIPS / 20f * PX_PER_POINT

    /** Largest row height in pixels (409 points). */
    const val MAX_ROW_HEIGHT_PX: Float = MAX_ROW_HEIGHT_POINTS * PX_PER_POINT

    /** Converts a column width in 1/256 character units to pixels, without clamping. */
    fun unitsToPx(units: Int): Float = (units / 256.0 * CHAR_WIDTH_PX + CELL_PADDING_PX).toFloat()

    /**
     * Reading-path column width in pixels for [units], clamped to the range the parser always
     * reported (`MIN_COL_WIDTH_PX`..`PARSE_MAX_COL_WIDTH_PX`).
     */
    fun parseColumnWidthPx(units: Int): Float =
        unitsToPx(units).coerceIn(MIN_COL_WIDTH_PX, PARSE_MAX_COL_WIDTH_PX)

    /**
     * Converts [px] to the nearest writable column width in 1/256 character units, rounded and
     * clamped to `MIN_COL_UNITS`..`MAX_COL_UNITS`.
     */
    fun columnWidthUnits(px: Float): Int =
        ((px - CELL_PADDING_PX) / CHAR_WIDTH_PX * 256.0)
            .roundToInt()
            .coerceIn(MIN_COL_UNITS, MAX_COL_UNITS)

    /**
     * Normalises a column width in pixels through the writable POI units: the returned value
     * equals what a re-parse after saving returns.
     */
    fun editableColumnWidthPx(px: Float): Float = unitsToPx(columnWidthUnits(px))

    /** Width of a column in characters for the size dialog: `(px - 5) / 7`. */
    fun columnWidthChars(px: Float): Float = ((px - CELL_PADDING_PX) / CHAR_WIDTH_PX).toFloat()

    /** Column width in pixels for [chars] characters for the size dialog. */
    fun columnWidthPxFromChars(chars: Double): Float =
        (chars * CHAR_WIDTH_PX + CELL_PADDING_PX).toFloat()

    /**
     * Reading-path row height in pixels for [points] points, clamped to at least
     * `MIN_ROW_HEIGHT_PX` like the parser.
     */
    fun rowHeightPx(points: Float): Float = (points * PX_PER_POINT).coerceAtLeast(MIN_ROW_HEIGHT_PX)

    /**
     * Converts a row height in pixels to the nearest writable height in twips (1/20 pt),
     * rounded and clamped to `MIN_ROW_TWIPS`..`MAX_ROW_TWIPS`.
     */
    fun rowHeightTwips(px: Float): Int =
        (px / PX_PER_POINT * 20.0).roundToInt().coerceIn(MIN_ROW_TWIPS, MAX_ROW_TWIPS)

    /**
     * Normalises a row height in pixels through the writable twips: the returned value equals
     * what a re-parse after saving returns.
     */
    fun editableRowHeightPx(px: Float): Float = rowHeightTwips(px) / 20f * PX_PER_POINT

    /** Row height in points for the size dialog: `px / PX_PER_POINT`. */
    fun rowHeightPoints(px: Float): Float = px / PX_PER_POINT

    /** Row height in pixels for [points] points for the size dialog. */
    fun rowHeightPxFromPoints(points: Double): Float = (points * PX_PER_POINT).toFloat()
}
