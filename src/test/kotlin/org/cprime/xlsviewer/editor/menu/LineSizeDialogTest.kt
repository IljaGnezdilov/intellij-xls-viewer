package org.cprime.xlsviewer.editor.menu

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.parse.LineMetrics

/**
 * The row-height / column-width dialog: field formatting, the accepted ranges in Excel's
 * user-facing units (points for rows, characters for columns) and the decimal separator forms.
 * The dialog only parses and range-checks the typed value; the model normalisation happens in
 * [org.cprime.xlsviewer.edit.EditSession] and is covered by the editor panel tests.
 */
class LineSizeDialogTest : BasePlatformTestCase() {

    fun testInitialValueIsFormattedAndParsedBack() {
        val rowDialog = newDialog(HeaderSelection.Axis.ROWS, 15.0)
        try {
            assertEquals(15.0, rowDialog.valueForTests()!!, 0.0)
            assertNull(rowDialog.validateForTests())
            assertEquals(XlsViewerBundle.message("edit.lineSize.row.title"), rowDialog.title)
        } finally {
            rowDialog.disposeIfNeeded()
        }

        val columnDialog = newDialog(HeaderSelection.Axis.COLUMNS, 8.5)
        try {
            assertEquals(8.5, columnDialog.valueForTests()!!, 0.0)
            assertNull(columnDialog.validateForTests())
            assertEquals(XlsViewerBundle.message("edit.lineSize.column.title"), columnDialog.title)
        } finally {
            columnDialog.disposeIfNeeded()
        }
    }

    fun testInitialValueRoundTripsWithinTheNoOpThreshold() {
        for (units in listOf(110, 1901, 12345, 65280)) {
            val px = LineMetrics.unitsToPx(units)
            val dialog = newDialog(
                HeaderSelection.Axis.COLUMNS,
                LineMetrics.columnWidthChars(px).toDouble(),
            )
            try {
                assertNull("units=$units must validate", dialog.validateForTests())
                val parsed = dialog.valueForTests()
                assertNotNull("units=$units must parse", parsed)
                val back = LineMetrics.editableColumnWidthPx(LineMetrics.columnWidthPxFromChars(parsed!!))
                assertEquals("units=$units must keep the width", px.toDouble(), back.toDouble(), 0.001)
            } finally {
                dialog.disposeIfNeeded()
            }
        }

        val points = 12.345678
        val rowDialog = newDialog(HeaderSelection.Axis.ROWS, points)
        try {
            assertNull(rowDialog.validateForTests())
            val parsed = rowDialog.valueForTests()
            assertNotNull(parsed)
            assertEquals(
                points * LineMetrics.PX_PER_POINT,
                LineMetrics.rowHeightPxFromPoints(parsed!!).toDouble(),
                0.001,
            )
        } finally {
            rowDialog.disposeIfNeeded()
        }
    }

    fun testDragMinimumRowHeightIsAcceptedByTheDialog() {
        val minPx = LineMetrics.editableRowHeightPx(LineMetrics.MIN_ROW_HEIGHT_PX)
        val dialog = newDialog(
            HeaderSelection.Axis.ROWS,
            LineMetrics.rowHeightPoints(minPx).toDouble(),
        )
        try {
            assertNull(dialog.validateForTests())
            assertEquals(1.0, dialog.valueForTests()!!, 0.0)
        } finally {
            dialog.disposeIfNeeded()
        }
    }

    fun testRowValidationAcceptsThePointRangeOnly() {
        val dialog = newDialog(HeaderSelection.Axis.ROWS, 15.0)
        try {
            for (bad in listOf("", "  ", "abc", "0", "0.5", "-5", "410", "1e3", "15d")) {
                dialog.setTextForTests(bad)
                assertNotNull("'$bad' must be rejected", dialog.validateForTests())
                assertNull("'$bad' must have no valid value", dialog.valueForTests())
            }

            dialog.setTextForTests("1")
            assertNull(dialog.validateForTests())
            assertEquals(1.0, dialog.valueForTests()!!, 0.0)

            dialog.setTextForTests("409")
            assertNull(dialog.validateForTests())
            assertEquals(409.0, dialog.valueForTests()!!, 0.0)

            dialog.setTextForTests("15")
            assertNull(dialog.validateForTests())
            assertEquals(15.0, dialog.valueForTests()!!, 0.0)

            dialog.setTextForTests("8,5")
            assertNull(dialog.validateForTests())
            assertEquals(8.5, dialog.valueForTests()!!, 0.0)

            dialog.setTextForTests("8.5")
            assertNull(dialog.validateForTests())
            assertEquals(8.5, dialog.valueForTests()!!, 0.0)

            dialog.setTextForTests(" 15 ")
            assertNull(dialog.validateForTests())
            assertEquals(15.0, dialog.valueForTests()!!, 0.0)
        } finally {
            dialog.disposeIfNeeded()
        }
    }

    fun testColumnValidationUsesTheCharacterRange() {
        val dialog = newDialog(HeaderSelection.Axis.COLUMNS, 10.0)
        try {
            for (bad in listOf("", "  ", "abc", "0", "0.1", "0.42", "256", "255.01", "-3", "1e2")) {
                dialog.setTextForTests(bad)
                assertNotNull("'$bad' must be rejected", dialog.validateForTests())
                assertNull("'$bad' must have no valid value", dialog.valueForTests())
            }

            dialog.setTextForTests("0.4296875")
            assertNull(dialog.validateForTests())
            assertEquals(0.4296875, dialog.valueForTests()!!, 0.0)

            dialog.setTextForTests("0.43")
            assertNull(dialog.validateForTests())
            assertEquals(0.43, dialog.valueForTests()!!, 0.0)

            dialog.setTextForTests("14")
            assertNull(dialog.validateForTests())
            assertEquals(14.0, dialog.valueForTests()!!, 0.0)

            dialog.setTextForTests("255")
            assertNull(dialog.validateForTests())
            assertEquals(255.0, dialog.valueForTests()!!, 0.0)

            dialog.setTextForTests("8,5")
            assertNull(dialog.validateForTests())
            assertEquals(8.5, dialog.valueForTests()!!, 0.0)

            dialog.setTextForTests("8.5")
            assertNull(dialog.validateForTests())
            assertEquals(8.5, dialog.valueForTests()!!, 0.0)
        } finally {
            dialog.disposeIfNeeded()
        }
    }

    fun testInvalidValueReportsAMessageOnTheField() {
        val dialog = newDialog(HeaderSelection.Axis.ROWS, 15.0)
        try {
            dialog.setTextForTests("500")
            val info = dialog.validateForTests()
            assertNotNull("an out-of-range value must fail validation", info)
            assertNotNull("the error must point at the size field", info!!.component)
            assertTrue("the error must carry a message", !info.message.isNullOrBlank())
        } finally {
            dialog.disposeIfNeeded()
        }
    }

    fun testMultiLineDialogBuildsAndValidates() {
        val dialog = newDialog(HeaderSelection.Axis.ROWS, 15.0, lineCount = 3)
        try {
            assertNull(dialog.validateForTests())
            dialog.setTextForTests("20")
            assertEquals(20.0, dialog.valueForTests()!!, 0.0)
            assertNull(dialog.validateForTests())
        } finally {
            dialog.disposeIfNeeded()
        }
    }

    private fun newDialog(
        axis: HeaderSelection.Axis,
        initialValue: Double,
        lineCount: Int = 1,
    ): LineSizeDialog = LineSizeDialog(null, axis, initialValue, lineCount)
}
