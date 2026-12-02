package org.cprime.xlsviewer.parse

import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.DateUtil
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.time.chrono.IsoChronology
import java.util.Locale

/**
 * Shared formatting rules for values read from a workbook and values typed into a cell.
 *
 * The viewer shows the same text Excel would show, so an edited value has to be formatted with
 * the cell's number format. Keeping this logic in one object avoids the parser and the editor
 * drifting apart.
 */
internal object CellFormatting {

    private val formatters = ThreadLocal.withInitial { HashMap<Locale, DataFormatter>() }

    fun isDateFormat(formatIndex: Int, formatString: String): Boolean =
        runCatching { DateUtil.isADateFormat(formatIndex, formatString) }.getOrDefault(false)

    fun formatNumber(
        value: Double,
        formatIndex: Int,
        formatString: String,
        date1904: Boolean,
        locale: Locale,
    ): String {
        val formatter = formatters.get().getOrPut(locale) { DataFormatter(locale) }
        return runCatching {
            formatter.formatRawCellContents(value, formatIndex, formatString, date1904)
        }.getOrElse { defaultNumber(value, locale) }
    }

    fun defaultNumber(value: Double, locale: Locale): String {
        if (value == value.toLong().toDouble() && kotlin.math.abs(value) < 1e15) {
            return value.toLong().toString()
        }
        return java.text.NumberFormat.getInstance(locale).format(value)
    }

    /** Localized short date pattern in Excel syntax, for cells that had no date format. */
    fun localizedDatePattern(locale: Locale): String {
        val pattern = runCatching {
            DateTimeFormatterBuilder.getLocalizedDateTimePattern(
                FormatStyle.SHORT,
                null,
                IsoChronology.INSTANCE,
                locale,
            )
        }.getOrDefault("dd.MM.yyyy")
        // Some locales use a one- or two-digit year in their short pattern. Workbook cells
        // read better and round-trip unambiguously with a four-digit year.
        return pattern.replace(Regex("y{1,3}(?!y)"), "yyyy")
    }
}
