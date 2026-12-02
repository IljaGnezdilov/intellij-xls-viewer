package org.cprime.xlsviewer.edit

import org.apache.poi.ss.usermodel.FormulaError
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.parse.CellFormatting
import java.text.NumberFormat
import java.text.ParsePosition
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

sealed interface CellParseResult {
    data class Success(val value: CellValue) : CellParseResult

    /** The user tried to enter a formula, which is not supported in the first editor version. */
    data object FormulaNotSupported : CellParseResult
}

/**
 * Turns the text typed into the cell editor into a typed cell value.
 *
 * Numbers are parsed with the current locale, but a plain dot-decimal number is accepted even
 * when the locale uses a comma, because workbooks are often filled with values copied from code.
 * Dates are parsed only when the text looks like a date (at least two separators), so a year
 * such as `2026` stays a number.
 */
class CellValueParser(private val locale: Locale = Locale.getDefault()) {

    fun parse(input: String, style: CellStyleModel): CellParseResult {
        if (input.isEmpty()) return CellParseResult.Success(CellValue.Blank)
        if (input.startsWith("'")) return CellParseResult.Success(CellValue.Text(input.substring(1)))
        if (input.startsWith("=")) return CellParseResult.FormulaNotSupported

        val trimmed = input.trim()
        if (trimmed.equals("TRUE", ignoreCase = true)) {
            return CellParseResult.Success(CellValue.BooleanValue(true))
        }
        if (trimmed.equals("FALSE", ignoreCase = true)) {
            return CellParseResult.Success(CellValue.BooleanValue(false))
        }

        parseNumber(trimmed)?.let { return CellParseResult.Success(CellValue.Number(it)) }
        parseDate(trimmed)?.let { date ->
            val styleHasDate = CellFormatting.isDateFormat(style.dataFormatIndex, style.dataFormat)
            val format = if (styleHasDate) style.dataFormat else CellFormatting.localizedDatePattern(locale)
            return CellParseResult.Success(CellValue.DateValue(date, format))
        }

        return CellParseResult.Success(CellValue.Text(input))
    }

    /**
     * Parses text pasted from the clipboard. Unlike typed input, `#DIV/0!` and the other Excel
     * error strings are recognised as errors: that is what a spreadsheet writes into the
     * plain-text clipboard representation of an error cell.
     */
    fun parsePasted(input: String, style: CellStyleModel): CellParseResult {
        if (input.isNotEmpty()) {
            val error = runCatching { FormulaError.forString(input) }.getOrNull()
            if (error != null) return CellParseResult.Success(CellValue.ErrorValue(error.code))
        }
        return parse(input, style)
    }

    private fun parseNumber(text: String): Double? {
        if (text.isEmpty()) return null
        val normalized = text.replace('\u00A0', ' ').replace('\u202F', ' ')
        if (!normalized.any { it.isLetter() } || PLAIN_SCIENTIFIC.matches(normalized)) {
            PLAIN_NUMBER.matchEntire(normalized)?.let { match ->
                val value = match.value.toDoubleOrNull() ?: return null
                return value.takeIf { it.isFinite() && !it.isNaN() }
            }
        }

        val formatter = NumberFormat.getNumberInstance(locale)
        val position = ParsePosition(0)
        val value = formatter.parse(normalized, position)?.toDouble() ?: return null
        if (position.index != normalized.length) return null
        if (!value.isFinite() || value.isNaN()) return null
        if (!normalized.any { it.isDigit() }) return null
        return value
    }

    private fun parseDate(text: String): LocalDate? {
        if (text.count { it == '.' || it == '/' || it == '-' } < 2) return null
        for (formatter in dateFormatters()) {
            val date = runCatching { LocalDate.parse(text, formatter) }.getOrNull() ?: continue
            if (date.year in 1900..9999) return date
        }
        return null
    }

    private fun dateFormatters(): List<DateTimeFormatter> {
        val result = ArrayList<DateTimeFormatter>(20)
        result += runCatching { DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale) }.getOrNull()
            ?: DateTimeFormatter.ofPattern("dd.MM.yyyy", locale)
        result += runCatching { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }.getOrNull()
            ?: DateTimeFormatter.ofPattern("dd.MM.yyyy", locale)
        for (pattern in DATE_PATTERNS) {
            result += DateTimeFormatter.ofPattern(pattern, locale)
        }
        return result
    }

    private companion object {
        val PLAIN_NUMBER = Regex("[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][-+]?\\d+)?")
        val PLAIN_SCIENTIFIC = Regex("[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)[eE][-+]?\\d+")

        val DATE_PATTERNS = listOf(
            "dd.MM.yyyy", "d.M.yyyy", "dd.MM.yy", "d.M.yy",
            "dd/MM/yyyy", "d/M/yyyy", "dd/MM/yy", "d/M/yy",
            "MM/dd/yyyy", "M/d/yyyy", "MM/dd/yy", "M/d/yy",
            "yyyy-MM-dd", "yyyy/MM/dd", "yyyy.MM.dd",
            "dd-MM-yyyy", "d-M-yyyy",
        )
    }
}
