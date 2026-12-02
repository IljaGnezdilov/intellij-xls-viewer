package org.cprime.xlsviewer.edit

import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.FontModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.Locale

class CellValueParserTest {

    private val general = CellStyleModel(0, FontModel("Arial", 10f))
    private val dateStyle = CellStyleModel(
        index = 1,
        font = FontModel("Arial", 10f),
        dataFormatIndex = 14,
        dataFormat = "dd.MM.yyyy",
    )

    @Test
    fun `parses typed values with the locale`() {
        val ru = CellValueParser(Locale("ru", "RU"))
        assertEquals(CellValue.Number(42.0), value(ru.parse("42", general)))
        assertEquals(CellValue.Number(1.5), value(ru.parse("1,5", general)))
        assertEquals(CellValue.Number(1.5), value(ru.parse("1.5", general)))
        assertEquals(CellValue.BooleanValue(true), value(ru.parse("true", general)))
        assertEquals(CellValue.BooleanValue(false), value(ru.parse("FALSE", general)))
        assertEquals(CellValue.Blank, value(ru.parse("", general)))
        assertEquals(CellValue.Text("  "), value(ru.parse("  ", general)))
        assertEquals(CellValue.Text("hello"), value(ru.parse("hello", general)))
        assertEquals(CellValue.Text("=1+1"), value(ru.parse("'=1+1", general)))
        assertInstanceOf(CellParseResult.FormulaNotSupported::class.java, ru.parse("=1+1", general))
    }

    @Test
    fun `parses dates and uses the cell date format`() {
        val ru = CellValueParser(Locale("ru", "RU"))
        val parsed = value(ru.parse("01.12.2026", general))
        assertTrue(parsed is CellValue.DateValue)
        assertEquals(LocalDate.of(2026, 12, 1), (parsed as CellValue.DateValue).value)
        assertEquals("dd.MM.yyyy", parsed.format)

        val dateFromStyle = value(ru.parse("01.12.2026", dateStyle)) as CellValue.DateValue
        assertEquals("dd.MM.yyyy", dateFromStyle.format)
        assertEquals(LocalDate.of(2026, 12, 1), dateFromStyle.value)
    }

    @Test
    fun `accepts ISO dates and does not turn years into dates`() {
        val us = CellValueParser(Locale.US)
        assertEquals(
            LocalDate.of(2026, 12, 1),
            (value(us.parse("2026-12-01", general)) as CellValue.DateValue).value,
        )
        assertEquals(CellValue.Number(2026.0), value(us.parse("2026", general)))
    }

    @Test
    fun `pasted error strings become error values`() {
        val us = CellValueParser(Locale.US)
        val error = value(us.parsePasted("#DIV/0!", general)) as CellValue.ErrorValue
        assertEquals("#DIV/0!", org.apache.poi.ss.usermodel.FormulaError.forInt(error.code).string)
        assertEquals(CellValue.Text("#DIV/0!"), value(us.parse("#DIV/0!", general)))
        assertEquals(CellValue.Text("#NOPE"), value(us.parsePasted("#NOPE", general)))
    }

    private fun value(result: CellParseResult): CellValue = (result as CellParseResult.Success).value
}
