package org.cprime.xlsviewer.editor.menu

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.model.HeaderSelection
import org.cprime.xlsviewer.parse.LineMetrics
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The row-height / column-width dialog opened from the header context menus: one text field for
 * the new size in Excel's user-facing units - points for [HeaderSelection.Axis.ROWS],
 * characters for [HeaderSelection.Axis.COLUMNS] - never the model's pixels. The dialog only
 * parses and range-checks the typed value; the caller formats the line's initial size and
 * normalises the returned [showAndGetSize] value through [LineMetrics] when it applies the
 * resize.
 *
 * The field starts from [initialValue] formatted for the default locale with at most
 * [MAX_FRACTION_DIGITS] decimal digits and no grouping. Six digits keep the round trip
 * through the typed text inside the model's no-op threshold (0.001 px in
 * [org.cprime.xlsviewer.edit.EditSession]): confirming the field untouched must not record an
 * edit, even for a column width that is not an exact two-decimal number of characters
 * (1901 units is 7.42578125 characters) or a row height with finer precision. Typed input
 * accepts a dot, a comma or the locale's decimal separator as the decimal separator; grouping
 * is not supported. The accepted range is
 * `1..409` points for rows and `columnWidthChars(editableColumnWidthPx(8 px))..255` characters
 * for columns, the writable limits of [LineMetrics].
 */
internal class LineSizeDialog(
    project: Project?,
    private val axis: HeaderSelection.Axis,
    initialValue: Double,
    private val lineCount: Int,
) : DialogWrapper(project) {

    private val sizeField = JBTextField(formatNumber(initialValue))

    private val panel = FormBuilder.createFormBuilder()
        .apply {
            if (lineCount > 1) {
                addComponent(JBLabel(XlsViewerBundle.message("edit.lineSize.multi", lineCount)))
            }
        }
        .addLabeledComponent(JBLabel(XlsViewerBundle.message(labelKey())), sizeField)
        .addComponentFillVertically(JPanel(), 0)
        .panel

    init {
        title = XlsViewerBundle.message(titleKey())
        init()
    }

    override fun createCenterPanel(): JComponent = panel

    /**
     * Shows the dialog and returns the validated size in points (rows) or characters (columns),
     * or null when the user cancels. Invalid input never closes the dialog: [doValidate] keeps
     * it open with the reason under the field.
     */
    fun showAndGetSize(): Double? {
        show()
        return if (isOK) valueForTests() else null
    }

    /**
     * Validates the typed size on OK: an empty, non-numeric or out-of-range value returns the
     * bundle message with the formatted limits as an inline error on the field.
     */
    override fun doValidate(): ValidationInfo? {
        if (validValue() != null) return null
        val message = XlsViewerBundle.message(
            invalidKey(),
            formatNumber(minValue()),
            formatNumber(maxValue()),
        )
        return ValidationInfo(message, sizeField)
    }

    /** Sets the field text programmatically, for validation tests. */
    internal fun setTextForTests(text: String) {
        sizeField.text = text
    }

    /** Runs [doValidate] and returns its result, for validation tests. */
    internal fun validateForTests(): ValidationInfo? = doValidate()

    /** The validated size of the field text, or null when it does not parse or is out of range. */
    internal fun valueForTests(): Double? = validValue()

    /** The parsed field value when it lies within the axis limits; null otherwise. */
    private fun validValue(): Double? {
        val parsed = parseValue(sizeField.text) ?: return null
        return parsed.takeIf { it >= minValue() && it <= maxValue() }
    }

    /**
     * Parses a plain decimal number, accepting a dot, a comma or the default locale's decimal
     * separator. Grouping symbols, exponents and suffixes such as `d` are rejected.
     */
    private fun parseValue(text: String): Double? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val normalized = normalizeDecimalSeparators(trimmed)
        if (!NUMBER.matches(normalized)) return null
        return normalized.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /**
     * Replaces the locale's decimal separator and a comma with a dot, so both a plain and a
     * localized number parse the same way regardless of the default locale.
     */
    private fun normalizeDecimalSeparators(text: String): String {
        val localeSeparator = DecimalFormatSymbols.getInstance().decimalSeparator
        val result = if (localeSeparator != '.' && localeSeparator != ',') {
            text.replace(localeSeparator, '.')
        } else {
            text
        }
        return result.replace(',', '.')
    }

    /**
     * Formats a value for the field and the validation message: default locale, up to
     * [MAX_FRACTION_DIGITS] digits, without grouping so the text parses back as a plain number.
     */
    private fun formatNumber(value: Double): String {
        val format = NumberFormat.getInstance()
        format.maximumFractionDigits = MAX_FRACTION_DIGITS
        format.isGroupingUsed = false
        return format.format(value)
    }

    /** Smallest accepted size in points (rows) or characters (columns). */
    private fun minValue(): Double = when (axis) {
        HeaderSelection.Axis.ROWS -> MIN_ROW_HEIGHT_POINTS
        HeaderSelection.Axis.COLUMNS ->
            LineMetrics.columnWidthChars(LineMetrics.editableColumnWidthPx(LineMetrics.MIN_COL_WIDTH_PX))
                .toDouble()
    }

    /** Largest accepted size in points (rows) or characters (columns). */
    private fun maxValue(): Double = when (axis) {
        HeaderSelection.Axis.ROWS -> LineMetrics.MAX_ROW_HEIGHT_POINTS.toDouble()
        HeaderSelection.Axis.COLUMNS ->
            LineMetrics.columnWidthChars(LineMetrics.MAX_COL_WIDTH_PX).toDouble()
    }

    private fun titleKey(): String = when (axis) {
        HeaderSelection.Axis.ROWS -> "edit.lineSize.row.title"
        HeaderSelection.Axis.COLUMNS -> "edit.lineSize.column.title"
    }

    private fun labelKey(): String = when (axis) {
        HeaderSelection.Axis.ROWS -> "edit.lineSize.row.label"
        HeaderSelection.Axis.COLUMNS -> "edit.lineSize.column.label"
    }

    private fun invalidKey(): String = when (axis) {
        HeaderSelection.Axis.ROWS -> "edit.lineSize.row.invalid"
        HeaderSelection.Axis.COLUMNS -> "edit.lineSize.column.invalid"
    }

    private companion object {
        const val MIN_ROW_HEIGHT_POINTS = 1.0
        const val MAX_FRACTION_DIGITS = 6
        val NUMBER = Regex("[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)")
    }
}
