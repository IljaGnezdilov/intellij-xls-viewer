package org.cprime.xlsviewer.edit

import org.apache.poi.ss.usermodel.DateUtil
import org.cprime.xlsviewer.model.BorderKind
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.FontModel
import org.cprime.xlsviewer.model.HAlign
import org.cprime.xlsviewer.model.VAlign
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class HtmlClipboardTest {

    private val locale = Locale.US

    @Test
    fun `exports a table with inline css and reads it back`() {
        val style = CellStyleModel(
            index = 0,
            font = FontModel(name = "Courier New", sizePt = 12f, bold = true, italic = true),
            fillColor = 0xFFFF0000.toInt(),
            hAlign = HAlign.CENTER,
            dataFormat = "0.00",
        )
        val block = ClipboardBlock(
            "id",
            listOf(
                listOf(
                    ClipboardCell("42.50", CellKind.NUMBER, numeric = 42.5, styleIndex = 0),
                    ClipboardCell("text", CellKind.TEXT),
                ),
            ),
            styles = listOf(style),
        )

        val html = HtmlClipboard.table(block)
        assertTrue(html.contains("x:num=\"42.5\""), html)
        assertTrue(html.contains("background-color:#FF0000"), html)
        assertTrue(html.contains("mso-number-format:\"0.00\""), html)

        val table = HtmlClipboard.decode(html, locale)!!
        assertEquals(1, table.rowCount)
        assertEquals(2, table.colCount)

        val number = table.rows[0][0]
        assertEquals(CellValue.Number(42.5), number.value)
        val decodedStyle = number.style!!
        assertEquals(true, decodedStyle.bold)
        assertEquals(true, decodedStyle.italic)
        assertEquals("Courier New", decodedStyle.fontName)
        assertEquals(12f, decodedStyle.sizePt)
        assertEquals(0xFFFF0000.toInt(), decodedStyle.fillColor)
        assertEquals(HAlign.CENTER, decodedStyle.hAlign)
        assertEquals("0.00", decodedStyle.numberFormat)

        val text = table.rows[0][1]
        assertEquals(CellValue.Text("text"), text.value)
        assertNull(text.style, "a cell without CSS carries no formatting")
    }

    @Test
    fun `reads a cf_html payload with the style block in the head`() {
        val html = "Version:0.9\r\n" +
            "StartHTML:0000000128\r\nEndHTML:0000000400\r\n" +
            "StartFragment:0000000236\r\nEndFragment:0000000390\r\n" +
            "<html><head><style>.xl65{font-weight:700;background-color:#FFFF00}</style></head>" +
            "<body><!--StartFragment--><table><tr><td class=xl65>hi</td></tr></table><!--EndFragment--></body></html>"

        val table = HtmlClipboard.decode(html, locale)!!

        val cell = table.rows[0][0]
        assertEquals(CellValue.Text("hi"), cell.value)
        assertEquals(true, cell.style?.bold, "the header lines are ignored and the head rules apply")
        assertEquals(0xFFFFFF00.toInt(), cell.style?.fillColor)
    }

    @Test
    fun `exports a date with its serial and number format`() {
        val style = CellStyleModel(index = 0, font = FontModel("Arial", 10f), dataFormat = "dd.MM.yyyy")
        val block = ClipboardBlock(
            "id",
            listOf(
                listOf(
                    ClipboardCell("14.05.2026", CellKind.DATE, numeric = 46156.0, styleIndex = 0),
                    ClipboardCell("01.12.2026", CellKind.DATE, numeric = 46387.0, styleIndex = -1, formatOverride = "dd.MM.yyyy"),
                    ClipboardCell("3", CellKind.NUMBER, numeric = 3.0, styleIndex = -1),
                ),
            ),
            styles = listOf(style),
        )

        val html = HtmlClipboard.table(block)

        assertTrue(html.contains("x:num=\"46156\""), html)
        assertTrue(html.contains("x:num=\"46387\""), html)
        assertEquals(2, Regex("mso-number-format").findAll(html).count(), "the format is not repeated")
        assertTrue(html.contains("x:num=\"3\""))
    }

    @Test
    fun `reads a date and a border width of excel`() {
        val html = """
            <table><tr>
              <td style='border-top:0.5pt solid windowtext; border-bottom:1.0pt solid #0000FF; mso-number-format:"dd\/mm\/yyyy"'
                  x:num="46156">14/05/2026</td>
              <td style='border-top:0.0pt solid windowtext'>none</td>
            </tr></table>
        """.trimIndent()

        val table = HtmlClipboard.decode(html, locale)!!

        assertEquals(BorderKind.THIN, table.rows[0][0].style?.borders?.top?.kind)
        assertEquals(BorderKind.THIN, table.rows[0][0].style?.borders?.bottom?.kind)
        assertEquals(0xFF0000FF.toInt(), table.rows[0][0].style?.borders?.bottom?.color)
        assertNull(table.rows[0][1].style?.borders, "a zero width is no border")
        assertTrue(table.rows[0][0].value is CellValue.DateValue)
    }

    @Test
    fun `reads an excel table with class based styles`() {
        val html = """
            <html xmlns:x="urn:schemas-microsoft-com:office:excel">
            <head><style>
            .xl65 {mso-number-format:"0\.00"; font-weight:700; background:#FFFF00; border-top:1.0pt solid windowtext}
            </style></head>
            <body><!--StartFragment-->
            <table><tr>
              <td class=xl65 x:num="42.5">42.50</td>
              <td class=xl66 x:num="46387" style='mso-number-format:"dd/mm/yyyy"'>01/01/2027</td>
            </tr></table>
            <!--EndFragment--></body></html>
        """.trimIndent()

        val table = HtmlClipboard.decode(html, locale)!!

        val styled = table.rows[0][0]
        assertEquals(CellValue.Number(42.5), styled.value)
        assertEquals("0.00", styled.style?.numberFormat)
        assertEquals(true, styled.style?.bold)
        assertEquals(0xFFFFFF00.toInt(), styled.style?.fillColor)
        assertEquals(BorderKind.THIN, styled.style?.borders?.top?.kind)

        val date = table.rows[0][1]
        val expected = DateUtil.getLocalDateTime(46387.0, false).toLocalDate()
        assertEquals(CellValue.DateValue(expected, "dd/mm/yyyy"), date.value)
    }

    @Test
    fun `reads a libreoffice table with sdval and sdnum`() {
        val html = """
            <table><tr><td sdval="3.5" sdnum="1033;0;0.00" style="font-size:11pt">3.50</td></tr></table>
        """.trimIndent()

        val cell = HtmlClipboard.decode(html, locale)!!.rows[0][0]

        assertEquals(CellValue.Number(3.5), cell.value)
        assertEquals("0.00", cell.style?.numberFormat)
        assertEquals(11f, cell.style?.sizePt)
    }

    @Test
    fun `reads a google sheets table with data sheets value`() {
        val html = """
            <google-sheets-html-origin><table><tr>
              <td data-sheets-value='{"1":3,"3":42}' style="font-weight: bold">42</td>
              <td data-sheets-value='{"1":4,"4":true}'>TRUE</td>
            </tr></table></google-sheets-html-origin>
        """.trimIndent()

        val table = HtmlClipboard.decode(html, locale)!!

        assertEquals(CellValue.Number(42.0), table.rows[0][0].value)
        assertEquals(true, table.rows[0][0].style?.bold)
        assertEquals(CellValue.BooleanValue(true), table.rows[0][1].value)
    }

    @Test
    fun `keeps a rectangular table for merged cells`() {
        val table = HtmlClipboard.decode(
            "<table><tr><td colspan=2 rowspan=2>a</td><td>b</td></tr><tr><td>c</td></tr></table>",
            locale,
        )!!

        assertEquals(2, table.rowCount)
        assertEquals(3, table.colCount)
        assertEquals(CellValue.Text("a"), table.rows[0][0].value)
        assertEquals(CellValue.Blank, table.rows[0][1].value)
        assertEquals(CellValue.Text("b"), table.rows[0][2].value)
        assertEquals(CellValue.Blank, table.rows[1][0].value)
        assertEquals(CellValue.Blank, table.rows[1][1].value)
        assertEquals(CellValue.Text("c"), table.rows[1][2].value)
    }

    @Test
    fun `decodes escaped text and line breaks`() {
        val table = HtmlClipboard.decode(
            "<table><tr><td>a &lt; b &amp; c<br>d</td></tr></table>",
            locale,
        )!!

        assertEquals("a < b & c\nd", (table.rows[0][0].value as CellValue.Text).value)
    }

    @Test
    fun `types numbers, dates and booleans of a plain table`() {
        val table = HtmlClipboard.decode(
            "<table><tr><td>42</td><td>TRUE</td><td>15.01.2026</td><td>text</td></tr></table>",
            locale,
        )!!

        assertEquals(CellValue.Number(42.0), table.rows[0][0].value)
        assertEquals(CellValue.BooleanValue(true), table.rows[0][1].value)
        assertNotNull(table.rows[0][2].value as? CellValue.DateValue)
        assertEquals(CellValue.Text("text"), table.rows[0][3].value)
    }

    @Test
    fun `reads an excel style sheet wrapped into a comment`() {
        val html = """
            <style>
            <!--
            table
                {mso-displayed-decimal-separator:"\.";}
            td
                {font-family:"Calibri",sans-serif; font-size:11.0pt; font-weight:400}
            .xl65
                {mso-number-format:"\@"; font-weight:700}
            br
                {mso-data-placement:same-cell;}
            -->
            </style>
            <table><tr><td class=xl65 align=right>00123</td></tr></table>
        """.trimIndent()

        val cell = HtmlClipboard.decode(html, locale)!!.rows[0][0]

        assertEquals(CellValue.Text("00123"), cell.value, "the @ format keeps the value as text")
        assertEquals("@", cell.style?.numberFormat)
        assertEquals("Calibri", cell.style?.fontName)
        assertEquals(11f, cell.style?.sizePt)
        assertEquals(true, cell.style?.bold, "the class rule wins over the element rule")
        assertEquals(HAlign.RIGHT, cell.style?.hAlign, "the align attribute is honoured")
    }

    @Test
    fun `reads the tag dialect of libreoffice`() {
        val html = """
            <html><head>
            <style type="text/css">
                body,div,table,thead,tbody,tfoot,tr,th,td,p { font-family:"Liberation Sans"; font-size:x-small }
            </style></head><body>
            <table cellspacing="0" border="0"><tr>
              <td align="center" valign=top bgcolor="#FFFF00" sdval="1,5" sdnum="1049;0;0,00"
                  data-sheets-value="{ &quot;1&quot;: 3, &quot;3&quot;: 1}"><b><i><font face="Courier New" size=3 color="#FF0000">1,50</font></i></b></td>
              <td sdval="46156" sdnum="1049;0;DD.MM.YYYY">14.05.2026</td>
              <td>plain</td>
            </tr></table>
            </body></html>
        """.trimIndent()

        val table = HtmlClipboard.decode(html, locale)!!

        val styled = table.rows[0][0]
        assertEquals(CellValue.Number(1.5), styled.value, "sdval wins over the truncated data-sheets-value")
        assertEquals(true, styled.style?.bold, "<b> is formatting")
        assertEquals(true, styled.style?.italic, "<i> is formatting")
        assertEquals("Courier New", styled.style?.fontName)
        assertEquals(12f, styled.style?.sizePt, "HTML size 3 is twelve points")
        assertEquals(0xFFFF0000.toInt(), styled.style?.fontColor)
        assertEquals(0xFFFFFF00.toInt(), styled.style?.fillColor, "bgcolor is the fill")
        assertEquals(HAlign.CENTER, styled.style?.hAlign)
        assertEquals("0.00", styled.style?.numberFormat, "the comma decimal of sdnum becomes a dot")

        val date = table.rows[0][1]
        val serial = DateUtil.getLocalDateTime(46156.0, false).toLocalDate()
        assertEquals(CellValue.DateValue(serial, "DD.MM.YYYY"), date.value)

        val plain = table.rows[0][2]
        assertNull(plain.style, "the document default of LibreOffice must not become a cell style")
    }

    @Test
    fun `translates the number formats of libreoffice`() {
        val html = """
            <table><tr>
              <td sdval="1234,5" sdnum="1049;0;#&nbsp;##0,00 &quot;rub&quot;">1 234,50 rub</td>
              <td sdval="1,5" sdnum="1033;0;0.00">1.50</td>
            </tr></table>
        """.trimIndent()

        val table = HtmlClipboard.decode(html, locale)!!

        assertEquals(CellValue.Number(1234.5), table.rows[0][0].value)
        assertEquals("# ##0.00 \"rub\"", table.rows[0][0].style?.numberFormat)
        assertEquals("0.00", table.rows[0][1].style?.numberFormat)
    }

    @Test
    fun `exports the tags libreoffice reads next to the css`() {
        val style = CellStyleModel(
            index = 0,
            font = FontModel("Courier New", 12f, bold = true, italic = true, color = 0xFFFF0000.toInt()),
            fillColor = 0xFFFFFF00.toInt(),
            hAlign = HAlign.CENTER,
            vAlign = VAlign.TOP,
            dataFormat = "0.00",
        )
        val block = ClipboardBlock(
            "id",
            listOf(listOf(ClipboardCell("1.50", CellKind.NUMBER, numeric = 1.5, styleIndex = 0))),
            styles = listOf(style),
        )

        val html = HtmlClipboard.table(block)

        assertTrue(html.contains("sdval=\"1.5\""), html)
        assertTrue(html.contains("sdnum=\"1033;0;0.00\""), html)
        assertTrue(html.contains("bgcolor=\"#FFFF00\""), html)
        assertTrue(html.contains("align=\"center\""), html)
        assertTrue(html.contains("valign=\"top\""), html)
        assertTrue(html.contains("<b><i><font face=\"Courier New\" size=3 color=\"#FF0000\">"), html)
        assertTrue(html.contains("mso-number-format:\"0.00\""), "Excel keeps the CSS")
        assertTrue(html.contains("background-color:#FFFF00"), html)
    }

    @Test
    fun `a 1904 date is shifted before it is published as a serial`() {
        val style = CellStyleModel(index = 0, font = FontModel("Arial", 10f), dataFormat = "dd.MM.yyyy")
        val block = ClipboardBlock(
            "id",
            listOf(listOf(ClipboardCell("14.05.2026", CellKind.DATE, numeric = 44704.0, styleIndex = 0))),
            date1904 = true,
            styles = listOf(style),
        )

        val html = HtmlClipboard.table(block)

        assertTrue(html.contains("sdval=\"46166\""), html)
        assertTrue(html.contains("x:num=\"46166\""), "a date is published as a 1900 serial")
    }

    @Test
    fun `wraps the fragment into a windows html format payload`() {
        val fragment = "<table><tr><td>Р С—РЎР‚Р С‘Р Р†Р ВµРЎвЂљ &amp; Р С—Р С•Р С”Р В°</td></tr></table>"

        val payload = HtmlClipboard.document(fragment)
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val start = Regex("StartFragment:(\\d+)").find(payload)!!.groupValues[1].toInt()
        val end = Regex("EndFragment:(\\d+)").find(payload)!!.groupValues[1].toInt()
        val endHtml = Regex("EndHTML:(\\d+)").find(payload)!!.groupValues[1].toInt()

        assertTrue(payload.startsWith("Version:0.9"))
        assertEquals(bytes.size, endHtml, "EndHTML is the end of the document")
        assertTrue(payload.contains("<!--StartFragment-->") && payload.contains("<!--EndFragment-->"))
        assertEquals(fragment, String(bytes, start, end - start, Charsets.UTF_8), "the offsets are byte offsets")
    }

    @Test
    fun `reads the clipboard of libreoffice with its formatting`() {
        val payload = payload("libreoffice.html")

        val table = HtmlClipboard.decode(payload, locale)!!

        assertTrue(table.rowCount >= 2, "the real payload has several rows: ${table.rowCount}")
        val plus = table.rows[0][0]
        assertEquals(CellValue.Text("+"), plus.value)
        assertEquals("Liberation Serif", plus.style?.fontName)

        val number = table.rows[0][1]
        assertEquals(CellValue.Number(126.0), number.value)
        assertEquals(HAlign.RIGHT, number.style?.hAlign)

        val bold = table.rows[0][3]
        assertEquals("raffle_header", (bold.value as CellValue.Text).value)
        assertEquals(true, bold.style?.bold, "LibreOffice writes bold as <b>")

        val filled = table.rows[0].firstOrNull { it.style?.fillColor != null }
        assertNotNull(filled, "the real payload has a filled cell")
    }

    @Test
    fun `reads the clipboard of google sheets with its formatting`() {
        val payload = payload("google-sheets.html")

        val table = HtmlClipboard.decode(payload, locale)!!

        assertTrue(table.rowCount >= 1 && table.colCount >= 2, "${table.rowCount}x${table.colCount}")
        val filled = table.rows[0].firstOrNull { (it.style?.fillColor ?: 0) != 0 }
        assertNotNull(filled, "the real payload has a filled cell")
        assertNotNull(table.rows[0].firstOrNull { it.style?.borders != null }, "sheets borders")
    }

    private fun payload(name: String): String =
        checkNotNull(javaClass.classLoader.getResourceAsStream("clipboard/$name")) { "missing fixture $name" }
            .use { it.readBytes().toString(Charsets.UTF_8) }

    @Test
    fun `rejects a fragment without a table`() {
        assertNull(HtmlClipboard.decode("<html><body>nothing</body></html>", locale))
        assertNull(HtmlClipboard.decode("", locale))
    }

    @Test
    fun `ignores css properties that do not describe a cell`() {
        val table = HtmlClipboard.decode(
            "<style>@page {size: A4} .x {mso-displayed-decimal-separator:\".\"} td.y {font-weight:700}</style>" +
                "<table><tr><td class=y>one</td><td class=x>two</td></tr></table>",
            locale,
        )!!

        assertEquals(true, table.rows[0][0].style?.bold)
        assertNull(table.rows[0][1].style)
    }
}
