package org.cprime.xlsviewer.parse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LineMetricsTest {

    @Test
    fun `column units and pixels round-trip`() {
        assertEquals(2048, LineMetrics.columnWidthUnits(61f))
        assertEquals(61.0, LineMetrics.unitsToPx(2048).toDouble(), 0.01)
    }

    @Test
    fun `editable column width is idempotent`() {
        for (px in listOf(5f, 8f, 61f, 120f, 1790f)) {
            val once = LineMetrics.editableColumnWidthPx(px)
            val twice = LineMetrics.editableColumnWidthPx(once)
            assertEquals(once.toDouble(), twice.toDouble(), 0.0001, "px=$px")
        }
    }

    @Test
    fun `column width clamps at both ends`() {
        assertEquals(LineMetrics.MIN_COL_UNITS, LineMetrics.columnWidthUnits(0f))
        assertEquals(LineMetrics.MIN_COL_UNITS, LineMetrics.columnWidthUnits(5f))
        assertEquals(LineMetrics.MAX_COL_UNITS, LineMetrics.columnWidthUnits(3000f))
        assertEquals(LineMetrics.MAX_COL_UNITS, LineMetrics.columnWidthUnits(1790f))
    }

    @Test
    fun `parse column width keeps parser clamping`() {
        assertEquals(8.0, LineMetrics.parseColumnWidthPx(0).toDouble(), 0.0001)
        assertEquals(61.0, LineMetrics.parseColumnWidthPx(2048).toDouble(), 0.01)
        assertEquals(3000.0, LineMetrics.parseColumnWidthPx(200_000).toDouble(), 0.0001)
    }

    @Test
    fun `column width max constant matches units`() {
        assertEquals(1790.0, LineMetrics.MAX_COL_WIDTH_PX.toDouble(), 0.001)
        assertEquals(
            LineMetrics.MAX_COL_WIDTH_PX.toDouble(),
            LineMetrics.unitsToPx(LineMetrics.MAX_COL_UNITS).toDouble(),
            0.001,
        )
    }

    @Test
    fun `row twips and pixels round-trip`() {
        assertEquals(255, LineMetrics.rowHeightTwips(17f))
        val back = LineMetrics.rowHeightTwips(17f) / 20f * LineMetrics.PX_PER_POINT
        assertEquals(17.0, back.toDouble(), 0.01)
        assertEquals(17.0, LineMetrics.editableRowHeightPx(17f).toDouble(), 0.01)
    }

    @Test
    fun `editable row height is idempotent`() {
        for (px in listOf(0f, 1f, 17f, 60f, 545f)) {
            val once = LineMetrics.editableRowHeightPx(px)
            val twice = LineMetrics.editableRowHeightPx(once)
            assertEquals(once.toDouble(), twice.toDouble(), 0.0001, "px=$px")
        }
    }

    @Test
    fun `row height clamps at both ends`() {
        assertEquals(20, LineMetrics.MIN_ROW_TWIPS)
        assertEquals(LineMetrics.PX_PER_POINT.toDouble(), LineMetrics.MIN_ROW_HEIGHT_PX.toDouble(), 0.0001)
        assertEquals(20, LineMetrics.rowHeightTwips(0f))
        assertEquals(LineMetrics.PX_PER_POINT.toDouble(), LineMetrics.rowHeightPx(0f).toDouble(), 0.0001)
        assertEquals(
            LineMetrics.PX_PER_POINT.toDouble(),
            LineMetrics.editableRowHeightPx(0f).toDouble(),
            0.0001,
        )
        assertEquals(8180, LineMetrics.rowHeightTwips(LineMetrics.MAX_ROW_HEIGHT_PX))
        assertEquals(8180, LineMetrics.rowHeightTwips(LineMetrics.rowHeightPxFromPoints(410.0)))
        assertEquals(8180, LineMetrics.rowHeightTwips(54_667f))
    }

    @Test
    fun `row height max constant matches points`() {
        assertEquals(409.0, LineMetrics.MAX_ROW_HEIGHT_POINTS.toDouble(), 0.0001)
        assertEquals(
            409.0 * LineMetrics.PX_PER_POINT.toDouble(),
            LineMetrics.MAX_ROW_HEIGHT_PX.toDouble(),
            0.001,
        )
    }

    @Test
    fun `dialog conversions round-trip`() {
        assertEquals(12.75, LineMetrics.rowHeightPoints(17f).toDouble(), 0.001)
        assertEquals(17.0, LineMetrics.rowHeightPxFromPoints(12.75).toDouble(), 0.01)
        assertEquals(8.0, LineMetrics.columnWidthChars(61f).toDouble(), 0.001)
        assertEquals(61.0, LineMetrics.columnWidthPxFromChars(8.0).toDouble(), 0.01)
        assertEquals(1.0, LineMetrics.rowHeightPoints(LineMetrics.MIN_ROW_HEIGHT_PX).toDouble(), 0.001)
    }
}
