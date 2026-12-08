package org.cprime.xlsviewer.edit

import org.apache.poi.ss.usermodel.DateUtil
import org.cprime.xlsviewer.model.BorderKind
import org.cprime.xlsviewer.model.BorderSide
import org.cprime.xlsviewer.model.Borders
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.FontModel
import org.cprime.xlsviewer.model.HAlign
import org.cprime.xlsviewer.model.VAlign
import org.cprime.xlsviewer.parse.CellFormatting
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.Locale
import javax.swing.text.MutableAttributeSet
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLEditorKit
import javax.swing.text.html.parser.ParserDelegator
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Formatting read from one HTML cell.
 *
 * Every field is optional on purpose: Excel writes a complete style for every cell, but a table
 * copied from a browser usually describes only a few properties. The parts the HTML does not
 * mention are taken from the default style of the target workbook ([resolve]), so pasting plain
 * HTML never changes the font of the sheet.
 */
data class HtmlStyle(
    val fontName: String? = null,
    val sizePt: Float? = null,
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    val underline: Boolean? = null,
    val strikeout: Boolean? = null,
    val fontColor: Int? = null,
    val fillColor: Int? = null,
    val borders: Borders? = null,
    val hAlign: HAlign? = null,
    val vAlign: VAlign? = null,
    val wrap: Boolean? = null,
    val rotation: Int? = null,
    val numberFormat: String? = null,
) {
    val isEmpty: Boolean get() = this == EMPTY

    /** Combines this description with [base], which supplies everything the HTML did not say. */
    fun resolve(base: CellStyleModel): CellStyleModel = CellStyleModel(
        index = 0,
        font = base.font.copy(
            name = fontName ?: base.font.name,
            sizePt = sizePt ?: base.font.sizePt,
            bold = bold ?: base.font.bold,
            italic = italic ?: base.font.italic,
            underline = underline ?: base.font.underline,
            strikeout = strikeout ?: base.font.strikeout,
            color = fontColor ?: base.font.color,
        ),
        fillColor = fillColor ?: base.fillColor,
        borders = borders ?: base.borders,
        hAlign = hAlign ?: base.hAlign,
        vAlign = vAlign ?: base.vAlign,
        indent = base.indent,
        wrap = wrap ?: base.wrap,
        shrinkToFit = base.shrinkToFit,
        rotation = rotation ?: base.rotation,
        dataFormatIndex = if (numberFormat != null) 0 else base.dataFormatIndex,
        dataFormat = numberFormat ?: base.dataFormat,
    )

    companion object {
        val EMPTY = HtmlStyle()

        /** Style used to type values when the HTML says nothing about the number format. */
        val NEUTRAL = CellStyleModel(0, FontModel(name = "Arial", sizePt = 10f))
    }
}

/** One cell of a table read from the clipboard: its typed value and its formatting, if any. */
class HtmlCell(val value: CellValue, val style: HtmlStyle?)

/** A rectangular table read from an HTML fragment. */
class HtmlTable(val rows: List<List<HtmlCell>>) {

    val rowCount: Int get() = rows.size

    val colCount: Int get() = rows.maxOfOrNull { it.size } ?: 0

    val cellCount: Int get() = rows.sumOf { it.size }
}

/**
 * The HTML flavor of the clipboard: the formatting Excel, LibreOffice and Google Sheets read and
 * write as well.
 *
 * Export writes the two dialects those applications understand side by side: inline CSS (Excel,
 * Google Sheets) and the classic tags/attributes LibreOffice's Calc importer reads instead
 * (`<b>/<i>/<u>/<s>`, `<font face size color>`, `bgcolor`, `align`, `valign`, `sdval`, `sdnum`).
 * The Windows `HTML Format` wrapper is built by [document]; the clipboard flavor itself carries a
 * bare fragment.
 *
 * Import accepts both dialects: `mso-number-format`/`x:num` from Excel, `<style>` classes from any
 * of them, `<font>`/`bgcolor`/`sdval`/`sdnum` from LibreOffice, and `data-sheets-value` from
 * Google Sheets. The parser is the JDK one, which accepts the markup those applications produce;
 * anything it cannot read is skipped, never reported.
 */
object HtmlClipboard {

    private const val MAX_HTML_CHARS = 32 * 1024 * 1024
    private const val MAX_SPAN = 1024
    private const val MAX_CELL_TEXT = 32_767

    // ------------------------------------------------------------------ export

    /** The `<table>` fragment of a copied block. */
    fun table(block: ClipboardBlock): String = buildString {
        val cssCache = HashMap<Int, String>(block.styles.size * 2)
        append("<table border=0 cellspacing=0 cellpadding=2 style='border-collapse:collapse'>")
        for (row in block.rows) {
            append("<tr>")
            for (cell in row) {
                val style = block.styleOf(cell)
                val styleIndex = if (style == null) -1 else cell.styleIndex
                val styleCss = if (style == null) "" else cssCache.getOrPut(styleIndex) { css(style) }
                // A date typed into a cell without a date format carries its own format.
                val numberFormat = cell.formatOverride ?: style?.dataFormat
                val date = cell.kind == CellKind.DATE && numberFormat != null &&
                    CellFormatting.isDateFormat(0, numberFormat)
                append("<td")
                if (cell.numeric != null && (cell.kind == CellKind.NUMBER || date)) {
                    // A date is published as a 1900-based serial: that is what Excel, LibreOffice
                    // and Google Sheets expect in both attributes.
                    val published = sdValue(cell, block, date)
                    append(" x:num=\"").append(published).append('"')
                    append(" sdval=\"").append(published).append('"')
                }
                if (numberFormat != null && numberFormat != "General" && numberFormat.isNotEmpty()) {
                    append(" sdnum=\"1033;0;").append(escapeAttribute(numberFormat)).append('"')
                }
                if (style != null) {
                    style.fillColor?.let { append(" bgcolor=\"#").append(hex(it)).append('"') }
                    horizontalAttribute(style.hAlign)?.let { append(" align=\"").append(it).append('"') }
                    verticalAttribute(style.vAlign)?.let { append(" valign=\"").append(it).append('"') }
                }
                val rules = buildString {
                    append(styleCss)
                    if (numberFormat != null && numberFormat != "General" && numberFormat != style?.dataFormat) {
                        append(numberFormatCss(numberFormat))
                    }
                }
                if (rules.isNotEmpty()) append(" style='").append(rules).append('\'')
                append('>')
                append(runs(style, cell.text))
                append("</td>")
            }
            append("</tr>")
        }
        append("</table>")
    }

    /**
     * Wraps [fragment] into a Windows `HTML Format` payload (CF_HTML) with the fragment markers
     * Excel and LibreOffice write themselves. The offsets are byte offsets of the UTF-8 encoding,
     * which is what the format prescribes.
     */
    fun document(fragment: String): String {
        val open = "<html xmlns:x=\"urn:schemas-microsoft-com:office:excel\">" +
            "<head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=utf-8\"></head>" +
            "<body>\r\n"
        val start = START_FRAGMENT
        val end = END_FRAGMENT
        val close = "\r\n</body></html>"
        val header = "Version:0.9\r\nStartHTML:%010d\r\nEndHTML:%010d\r\nStartFragment:%010d\r\nEndFragment:%010d\r\n"
        // The offsets are ten digits wide, so a rendering with zeroes has the final length.
        val startHtml = String.format(Locale.ROOT, header, 0, 0, 0, 0).length
        val startFragment = startHtml + bytes(open) + bytes(start)
        val endFragment = startFragment + bytes(fragment)
        val endHtml = endFragment + bytes(end) + bytes(close)
        val head = String.format(Locale.ROOT, header, startHtml, endHtml, startFragment, endFragment)
        return head + open + start + fragment + end + close
    }

    private const val START_FRAGMENT = "<!--StartFragment-->"
    private const val END_FRAGMENT = "<!--EndFragment-->"

    private fun bytes(value: String): Int = value.toByteArray(StandardCharsets.UTF_8).size

    /** Inline CSS of one cell: what Excel and Google Sheets understand. */
    private fun css(style: CellStyleModel): String = buildString {
        style.fillColor?.let { append("background-color:#").append(hex(it)).append(';') }
        style.font.color?.let { append("color:#").append(hex(it)).append(';') }
        if (style.font.name.isNotBlank()) {
            append("font-family:")
            append(if (style.font.name.any { it == ' ' }) "\"" + style.font.name + "\"" else style.font.name)
            append(';')
        }
        if (style.font.sizePt > 0) append("font-size:").append(sizePt(style.font.sizePt)).append("pt;")
        if (style.font.bold) append("font-weight:700;")
        if (style.font.italic) append("font-style:italic;")
        val decoration = buildList {
            if (style.font.underline) add("underline")
            if (style.font.strikeout) add("line-through")
        }
        if (decoration.isNotEmpty()) append("text-decoration:").append(decoration.joinToString(" ")).append(';')
        when (style.hAlign) {
            HAlign.LEFT -> append("text-align:left;")
            HAlign.CENTER, HAlign.CENTER_ACROSS -> append("text-align:center;")
            HAlign.RIGHT -> append("text-align:right;")
            HAlign.JUSTIFY -> append("text-align:justify;")
            HAlign.GENERAL, HAlign.FILL, HAlign.DISTRIBUTED -> Unit
        }
        when (style.vAlign) {
            VAlign.TOP -> append("vertical-align:top;")
            VAlign.CENTER, VAlign.DISTRIBUTED -> append("vertical-align:middle;")
            VAlign.JUSTIFY -> append("vertical-align:justify;")
            VAlign.BOTTOM -> Unit
        }
        append(borders(style.borders))
        if (style.rotation != 0) append("mso-rotate:").append(style.rotation).append(';')
        if (style.dataFormat != "General" && style.dataFormat.isNotEmpty()) {
            append(numberFormatCss(style.dataFormat))
        }
    }

    /**
     * The cell content in the tag dialect of LibreOffice: its Calc HTML importer ignores CSS, so
     * bold, italic, underline, strikeout, the font family, the size and the colour are written as
     * tags. Excel and Google Sheets understand them as well.
     */
    private fun runs(style: CellStyleModel?, text: String): String {
        var result = escapeText(text)
        if (style == null) return result
        val font = style.font
        val size = htmlFontSize(font.sizePt)
        if (font.name.isNotBlank() || font.color != null || size != null) {
            result = buildString {
                append("<font")
                if (font.name.isNotBlank()) append(" face=\"").append(escapeAttribute(font.name)).append('"')
                if (size != null) append(" size=").append(size)
                font.color?.let { append(" color=\"#").append(hex(it)).append('"') }
                append('>').append(result).append("</font>")
            }
        }
        if (font.strikeout) result = "<s>$result</s>"
        if (font.underline) result = "<u>$result</u>"
        if (font.italic) result = "<i>$result</i>"
        if (font.bold) result = "<b>$result</b>"
        return result
    }

    /** HTML has seven font sizes; the values are what LibreOffice's importer maps them to. */
    private fun htmlFontSize(points: Float): Int? {
        if (points <= 0f) return null
        return HTML_FONT_SIZES.indices.minByOrNull { index ->
            abs(HTML_FONT_SIZES[index] - points)
        }?.plus(1)
    }

    private fun htmlSizeToPoints(size: Int): Float? = HTML_FONT_SIZES.getOrNull(size - 1)

    private val HTML_FONT_SIZES = floatArrayOf(7f, 10f, 12f, 14f, 18f, 24f, 36f)

    private fun borders(borders: Borders): String {
        if (!borders.visible) return ""
        val result = StringBuilder()
        appendBorder(result, "border-top", borders.top)
        appendBorder(result, "border-right", borders.right)
        appendBorder(result, "border-bottom", borders.bottom)
        appendBorder(result, "border-left", borders.left)
        return result.toString()
    }

    private fun appendBorder(result: StringBuilder, name: String, side: BorderSide) {
        if (!side.visible) {
            result.append(name).append(":none;")
            return
        }
        result.append(name).append(':')
        result.append(side.kind.lineWidth).append("px ").append(borderStyle(side.kind)).append(" #")
        result.append(hex(if (side.color == 0) 0xFF000000.toInt() else side.color))
        result.append(';')
    }

    private fun borderStyle(kind: BorderKind): String = when (kind) {
        BorderKind.DOTTED -> "dotted"
        BorderKind.DASHED -> "dashed"
        BorderKind.DOUBLE -> "double"
        else -> "solid"
    }

    private fun horizontalAttribute(align: HAlign): String? = when (align) {
        HAlign.LEFT -> "left"
        HAlign.CENTER, HAlign.CENTER_ACROSS -> "center"
        HAlign.RIGHT -> "right"
        HAlign.JUSTIFY -> "justify"
        HAlign.GENERAL, HAlign.FILL, HAlign.DISTRIBUTED -> null
    }

    private fun verticalAttribute(align: VAlign): String? = when (align) {
        VAlign.TOP -> "top"
        VAlign.CENTER, VAlign.DISTRIBUTED -> "middle"
        VAlign.JUSTIFY -> "justify"
        VAlign.BOTTOM -> null
    }

    private fun numberFormatCss(format: String): String =
        "mso-number-format:\"" + format.replace("\"", "\\\"") + "\";"

    private fun number(value: Double): String =
        if (value == floor(value) && abs(value) < 1e15) value.toLong().toString() else value.toString()

    /**
     * `sdval` of LibreOffice and Excel is a serial of the 1900 date system; a workbook that counts
     * from 1904 has to be shifted, exactly like the values the editor writes.
     */
    private fun sdValue(cell: ClipboardCell, block: ClipboardBlock, date: Boolean): String {
        val numeric = cell.numeric ?: return ""
        if (!date) return number(numeric)
        val serial = if (block.date1904) numeric + 1462.0 else numeric
        return serial.roundToInt().toString()
    }

    private fun sizePt(value: Float): String =
        if (value == floor(value.toDouble()).toFloat()) value.toInt().toString() else value.toString()

    private fun hex(argb: Int): String = String.format(Locale.ROOT, "%06X", argb and 0xFFFFFF)

    private fun escapeText(value: String): String {
        if (value.isEmpty()) return ""
        val result = StringBuilder(value.length + 8)
        for (char in value) {
            when (char) {
                '&' -> result.append("&amp;")
                '<' -> result.append("&lt;")
                '>' -> result.append("&gt;")
                '\n' -> result.append("<br>")
                '\r' -> Unit
                else -> result.append(char)
            }
        }
        return result.toString()
    }

    /** Attribute values live inside double quotes, so quotes and ampersands are escaped. */
    private fun escapeAttribute(value: String): String = buildString(value.length + 8) {
        for (char in value) {
            when (char) {
                '&' -> append("&amp;")
                '"' -> append("&quot;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                else -> append(char)
            }
        }
    }

    private fun unescapeEntities(value: String): String {
        if (value.indexOf('&') < 0) return value
        return value
            .replace("&nbsp;", " ")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
    }

    // ------------------------------------------------------------------ import

    /**
     * Parses a table out of an HTML fragment or a full CF_HTML payload. Returns `null` when the
     * fragment holds no table or exceeds the paste limit.
     */
    fun decode(html: String, locale: Locale = Locale.getDefault()): HtmlTable? {
        if (html.isEmpty() || html.length > MAX_HTML_CHARS) return null
        val reader = HtmlReader(locale)
        // Google Sheets puts its <style> block into the body, where the JDK parser ignores it, so
        // the style sheets are collected from the markup itself before parsing.
        for (match in STYLE_BLOCK.findAll(html)) {
            reader.addRules(match.groupValues[1])
        }
        val parsed = runCatching {
            ParserDelegator().parse(java.io.StringReader(renameExcelNumbers(html)), reader, true)
        }
        if (parsed.isFailure) return null
        return reader.toTable()
    }

    /**
     * The JDK parser splits `x:num` into two attributes because of the colon, so the Excel
     * attribute is renamed inside tags before parsing. Only attribute names change; text content
     * is untouched.
     */
    private fun renameExcelNumbers(html: String): String =
        TAG.replace(html) { match -> match.value.replace(EXCEL_NUMBER, "data-x-num=") }

    private val TAG = Regex("<[^>]*>")
    private val EXCEL_NUMBER = Regex("(?i)x:num\\s*=")

    /** A `<style>` element anywhere in the payload, head or body. */
    private val STYLE_BLOCK = Regex("(?is)<style[^>]*>(.*?)</style>")

    private class HtmlReader(private val locale: Locale) : HTMLEditorKit.ParserCallback() {

        /** Declarations of the `td` element and of every class it may reference, merged in order. */
        private val rules = LinkedHashMap<String, Map<String, String>>()
        private val rows = ArrayList<Row>()
        private val styleText = StringBuilder()
        private var inStyle = false
        private var tableDepth = 0
        private var row: Row? = null
        private var cell: RawCell? = null
        private var cellText: StringBuilder? = null

        // Inline formatting of the current cell: LibreOffice writes fonts as tags, not as CSS.
        private val fonts = ArrayList<FontAttributes>()
        private var bold = 0
        private var italic = 0
        private var underline = 0
        private var strike = 0
        private var cellFont: FontAttributes? = null
        private var cellBold = false
        private var cellItalic = false
        private var cellUnderline = false
        private var cellStrike = false
        private var tableBackground: Int? = null

        private class Row {
            val cells = ArrayList<RawCell>()
            var background: Int? = null
        }

        private class FontAttributes(val face: String?, val size: Int?, val color: Int?)

        private class RawCell(
            val classes: List<String>,
            val inline: String,
            val colspan: Int,
            val rowspan: Int,
            val numeric: String?,
            val numberFormat: String?,
            val sheetValue: String?,
            val text: String,
            val bold: Boolean,
            val italic: Boolean,
            val underline: Boolean,
            val strike: Boolean,
            val font: FontAttributes?,
            val background: Int?,
        )

        override fun handleStartTag(tag: HTML.Tag, attributes: MutableAttributeSet, position: Int) {
            when (tag) {
                HTML.Tag.STYLE -> {
                    inStyle = true
                    styleText.setLength(0)
                }

                HTML.Tag.TABLE -> {
                    tableDepth++
                    if (tableDepth == 1) tableBackground = attribute(attributes, "bgcolor")?.let { parseColor(it) }
                }

                HTML.Tag.TR -> if (tableDepth == 1) {
                    row = Row()
                    row?.background = attribute(attributes, "bgcolor")?.let { parseColor(it) }
                }

                HTML.Tag.TD, HTML.Tag.TH -> if (tableDepth == 1 && row != null) startCell(attributes)

                HTML.Tag.BR -> newline()

                else -> inlineStart(tag.toString(), attributes)
            }
        }

        override fun handleEndTag(tag: HTML.Tag, position: Int) {
            when (tag) {
                HTML.Tag.STYLE -> {
                    inStyle = false
                    addRules(styleText.toString())
                }

                HTML.Tag.TD, HTML.Tag.TH -> if (tableDepth == 1) finishCell()

                HTML.Tag.TR -> if (tableDepth == 1) {
                    finishCell()
                    row?.let { if (it.cells.isNotEmpty()) rows += it }
                    row = null
                }

                HTML.Tag.TABLE -> tableDepth = (tableDepth - 1).coerceAtLeast(0)

                else -> inlineEnd(tag.toString())
            }
        }

        override fun handleSimpleTag(tag: HTML.Tag, attributes: MutableAttributeSet, position: Int) {
            if (tag == HTML.Tag.BR) newline()
        }

        override fun handleText(data: CharArray, position: Int) {
            if (inStyle) {
                styleText.append(data)
                return
            }
            val text = cellText ?: return
            if (text.length < MAX_CELL_TEXT) {
                text.append(data, 0, minOf(data.size, MAX_CELL_TEXT - text.length))
            }
            if (data.isNotEmpty()) noteInlineFormatting()
        }

        /**
         * Excel wraps its style sheet into an HTML comment, so the rules of such a `<style>`
         * element arrive here instead of [handleText].
         */
        override fun handleComment(data: CharArray, position: Int) {
            if (inStyle) styleText.append(data)
        }

        private fun noteInlineFormatting() {
            // The viewer has no rich text, so a cell takes the union of the runs inside it and
            // the font of the first run. LibreOffice writes the whole cell in one run anyway.
            if (cellFont == null) cellFont = currentFont()
            if (bold > 0) cellBold = true
            if (italic > 0) cellItalic = true
            if (underline > 0) cellUnderline = true
            if (strike > 0) cellStrike = true
        }

        private fun inlineStart(name: String, attributes: MutableAttributeSet) {
            when (name) {
                "b", "strong" -> bold++
                "i", "em" -> italic++
                "u" -> underline++
                "s", "strike", "del" -> strike++
                "font" -> if (cellText != null) fonts += fontAttributes(attributes)
            }
        }

        private fun inlineEnd(name: String) {
            when (name) {
                "b", "strong" -> bold = (bold - 1).coerceAtLeast(0)
                "i", "em" -> italic = (italic - 1).coerceAtLeast(0)
                "u" -> underline = (underline - 1).coerceAtLeast(0)
                "s", "strike", "del" -> strike = (strike - 1).coerceAtLeast(0)
                "font" -> if (fonts.isNotEmpty()) fonts.removeAt(fonts.size - 1)
            }
        }

        private fun fontAttributes(attributes: MutableAttributeSet): FontAttributes = FontAttributes(
            face = attribute(attributes, "face"),
            size = attribute(attributes, "size")?.trim()?.removePrefix("+")?.toIntOrNull(),
            color = attribute(attributes, "color")?.let { parseColor(it) },
        )

        /** The innermost `<font>` wins; attributes it does not set are taken from the outer ones. */
        private fun currentFont(): FontAttributes? {
            if (fonts.isEmpty()) return null
            var face: String? = null
            var size: Int? = null
            var color: Int? = null
            for (index in fonts.indices.reversed()) {
                val font = fonts[index]
                if (face == null) face = font.face
                if (size == null) size = font.size
                if (color == null) color = font.color
            }
            if (face == null && size == null && color == null) return null
            return FontAttributes(face, size, color)
        }

        private fun newline() {
            if (inStyle) return
            cellText?.append('\n')
        }

        private fun startCell(attributes: MutableAttributeSet) {
            finishCell()
            val inline = buildString {
                attribute(attributes, "style")?.let { append(it).append(';') }
                attribute(attributes, "align")?.let { append("text-align:").append(it).append(';') }
                attribute(attributes, "valign")?.let { append("vertical-align:").append(it).append(';') }
            }
            val background = attribute(attributes, "bgcolor")?.let { parseColor(it) }
                ?: row?.background
                ?: tableBackground
            cell = RawCell(
                classes = attribute(attributes, "class")
                    ?.lowercase(Locale.ROOT)
                    ?.split(WHITESPACE)
                    ?.filter { it.isNotEmpty() }
                    ?: emptyList(),
                inline = inline,
                colspan = attribute(attributes, "colspan")?.toIntOrNull()?.coerceIn(1, MAX_SPAN) ?: 1,
                rowspan = attribute(attributes, "rowspan")?.toIntOrNull()?.coerceIn(1, MAX_SPAN) ?: 1,
                numeric = attribute(attributes, "data-x-num") ?: attribute(attributes, "sdval"),
                numberFormat = attribute(attributes, "sdnum")?.split(';')?.getOrNull(2)?.trim()
                    ?.takeIf { it.isNotEmpty() },
                sheetValue = attribute(attributes, "data-sheets-value"),
                text = "",
                bold = false,
                italic = false,
                underline = false,
                strike = false,
                font = null,
                background = background,
            )
            cellText = StringBuilder()
            fonts.clear()
            bold = 0
            italic = 0
            underline = 0
            strike = 0
            cellFont = null
            cellBold = false
            cellItalic = false
            cellUnderline = false
            cellStrike = false
        }

        private fun finishCell() {
            val current = cell ?: return
            val text = cellText?.toString() ?: ""
            row?.cells?.add(
                RawCell(
                    classes = current.classes,
                    inline = current.inline,
                    colspan = current.colspan,
                    rowspan = current.rowspan,
                    numeric = current.numeric,
                    numberFormat = current.numberFormat,
                    sheetValue = current.sheetValue,
                    text = text,
                    bold = cellBold,
                    italic = cellItalic,
                    underline = cellUnderline,
                    strike = cellStrike,
                    font = cellFont,
                    background = current.background,
                ),
            )
            cell = null
            cellText = null
            fonts.clear()
            cellFont = null
        }

        private fun attribute(attributes: MutableAttributeSet, name: String): String? {
            val key = HTML.getAttributeKey(name)
            val value = if (key != null) attributes.getAttribute(key) else attributes.getAttribute(name)
            val text = value?.toString()?.trim() ?: return null
            return text.takeIf { it.isNotEmpty() && it != "#DEFAULT" }
        }

        // -------------------------------------------------------------- style sheet

        fun addRules(text: String) {
            if (text.isEmpty()) return
            // Excel wraps the whole style sheet into an HTML comment; the rules are the content.
            val cleaned = text.replace(COMMENTS, "").trim().let { sheet ->
                if (sheet.startsWith("<!--") && sheet.endsWith("-->")) {
                    sheet.removePrefix("<!--").removeSuffix("-->")
                } else {
                    sheet
                }
            }
            for (block in cleaned.split('}')) {
                val brace = block.indexOf('{')
                if (brace < 0) continue
                val declared = declarations(block.substring(brace + 1))
                if (declared.isEmpty()) continue
                val selectors = block.substring(0, brace).split(',')
                    .map { it.trim().lowercase(Locale.ROOT).replace(WHITESPACE, " ") }
                    .filter { it.isNotEmpty() && !it.startsWith("@") && !it.startsWith("tr") }
                // A rule that also styles body/div/p is a document default (LibreOffice writes
                // one), not a cell style: applying it to every pasted cell would override the
                // font of the target workbook.
                val documentDefault = selectors.any { selector ->
                    val element = selector.substringAfterLast(' ').substringBefore('.')
                    element.isNotEmpty() && element != "td" && element != "th"
                }
                for (selector in selectors) {
                    val name = selector.substringAfterLast(' ')
                    val element = name.substringBefore('.')
                    if (element.isNotEmpty() && element != "td" && element != "th") continue
                    val classes = name.substringAfter('.', "").split('.').filter { it.isNotEmpty() }
                    if (classes.isEmpty()) {
                        if (element.isNotEmpty() && !documentDefault) {
                            rules["td"] = rules["td"].orEmpty() + declared
                        }
                    } else {
                        for (className in classes) {
                            rules[className] = rules[className].orEmpty() + declared
                        }
                    }
                }
            }
        }

        /** Splits on `;`, honouring the `\;` escapes Excel uses inside number formats. */
        private fun declarations(text: String): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            val current = StringBuilder()
            var index = 0
            fun flush() {
                val declaration = current.toString()
                current.setLength(0)
                val colon = declaration.indexOf(':')
                if (colon <= 0) return
                val name = declaration.substring(0, colon).trim().lowercase(Locale.ROOT)
                val value = declaration.substring(colon + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty()) result[name] = value
            }
            while (index < text.length) {
                val char = text[index]
                if (char == '\\' && index + 1 < text.length) {
                    current.append(char).append(text[index + 1])
                    index += 2
                    continue
                }
                if (char == ';') {
                    flush()
                    index++
                    continue
                }
                current.append(char)
                index++
            }
            flush()
            return result
        }

        // -------------------------------------------------------------- table

        fun toTable(): HtmlTable? {
            finishCell()
            if (rows.isEmpty()) return null
            var cells = 0
            val grid = ArrayList<MutableList<RawCell?>>()
            fun rowAt(index: Int): MutableList<RawCell?> {
                while (grid.size <= index) grid.add(ArrayList())
                return grid[index]
            }
            for ((rowIndex, source) in rows.withIndex()) {
                var col = 0
                for (raw in source.cells) {
                    val target = rowAt(rowIndex)
                    while (col < target.size && target[col] != null) col++
                    cells += raw.colspan * raw.rowspan
                    if (cells > ClipboardBlock.MAX_CELLS) return null
                    for (r in rowIndex until rowIndex + raw.rowspan) {
                        val line = rowAt(r)
                        for (c in col until col + raw.colspan) {
                            while (line.size <= c) line += null
                            if (line[c] == null) line[c] = if (r == rowIndex && c == col) raw else SPAN
                        }
                    }
                    col += raw.colspan
                }
            }
            val width = grid.maxOfOrNull { it.size } ?: 0
            if (width == 0) return null
            val table = grid.map { line ->
                (0 until width).map { col ->
                    val raw = line.getOrNull(col)
                    if (raw == null || raw === SPAN) HtmlCell(CellValue.Blank, null) else cellOf(raw)
                }
            }
            return HtmlTable(table)
        }

        private fun cellOf(raw: RawCell): HtmlCell {
            val style = styleOf(raw)
            val base = style?.resolve(HtmlStyle.NEUTRAL) ?: HtmlStyle.NEUTRAL
            return HtmlCell(valueOf(raw, base), style?.takeUnless { it.isEmpty })
        }

        private fun styleOf(raw: RawCell): HtmlStyle? {
            val declared = LinkedHashMap<String, String>()
            rules["td"]?.let { declared.putAll(it) }
            raw.classes.forEach { className -> rules[className]?.let { declared.putAll(it) } }
            if (raw.inline.isNotBlank()) declared.putAll(declarations(raw.inline))
            if (declared.isEmpty() && raw.numberFormat == null && raw.font == null &&
                !raw.bold && !raw.italic && !raw.underline && !raw.strike && raw.background == null
            ) {
                return null
            }
            return convert(declared, raw)
        }

        private fun convert(declared: Map<String, String>, raw: RawCell): HtmlStyle {
            fun color(name: String): Int? = declared[name]?.let { parseColor(it) }
            val weight = declared["font-weight"]?.lowercase(Locale.ROOT)
            val cssBold = when {
                weight == null -> null
                weight == "bold" || weight == "bolder" -> true
                weight.toIntOrNull()?.let { it >= 600 } == true -> true
                else -> false
            }
            val decoration = declared["text-decoration"]?.lowercase(Locale.ROOT)
            val cssItalic = declared["font-style"]?.lowercase(Locale.ROOT)
                ?.let { it.contains("italic") || it.contains("oblique") }
            val sides = listOf("border-top", "border-right", "border-bottom", "border-left")
            val shorthand = declared["border"]
            val borders = if (sides.any { declared.containsKey(it) } || shorthand != null) {
                Borders(
                    top = border(declared, "border-top", shorthand),
                    right = border(declared, "border-right", shorthand),
                    bottom = border(declared, "border-bottom", shorthand),
                    left = border(declared, "border-left", shorthand),
                ).let { if (it.visible) it else null }
            } else {
                null
            }
            val inlineFont = raw.font
            return HtmlStyle(
                fontName = inlineFont?.face ?: declared["font-family"]?.let { family(it) },
                sizePt = inlineFont?.size?.let { htmlSizeToPoints(it) }
                    ?: declared["font-size"]?.let { size(it) },
                bold = if (raw.bold) true else cssBold,
                italic = if (raw.italic) true else cssItalic,
                underline = if (raw.underline) true else decoration?.contains("underline"),
                strikeout = if (raw.strike) true else decoration?.contains("line-through"),
                fontColor = inlineFont?.color ?: color("color"),
                fillColor = raw.background ?: color("background-color") ?: color("background"),
                borders = borders,
                hAlign = declared["text-align"]?.let { align(it) },
                vAlign = declared["vertical-align"]?.let { vertical(it) },
                wrap = if (declared.containsKey("white-space")) {
                    !declared.getValue("white-space").lowercase(Locale.ROOT).startsWith("nowrap")
                } else {
                    null
                },
                rotation = declared["mso-rotate"]?.toIntOrNull(),
                numberFormat = declared["mso-number-format"]?.let { formatName(it) }
                    ?: raw.numberFormat?.let { excelNumberFormat(it) },
            )
        }

        private fun border(declared: Map<String, String>, name: String, shorthand: String?): BorderSide {
            val value = (declared[name] ?: shorthand)?.lowercase(Locale.ROOT) ?: return BorderSide.NONE
            if (value.startsWith("none") || value.startsWith("hidden")) return BorderSide.NONE
            // Excel writes widths such as `0.5pt solid` and uses `0.0pt` for "no border".
            val width = SIZE.find(value)?.groupValues?.get(1)?.toDoubleOrNull()
            if (width != null && width <= 0.0) return BorderSide.NONE
            val kind = when {
                value.contains("double") -> BorderKind.DOUBLE
                value.contains("dotted") -> BorderKind.DOTTED
                value.contains("dashed") -> BorderKind.DASHED
                else -> BorderKind.THIN
            }
            // The first token that parses as a color wins: "1.0pt solid #0000FF" has width and
            // style tokens that the color pattern would match as words.
            val color = COLOR.findAll(value).mapNotNull { parseColor(it.value) }.firstOrNull()
                ?: 0xFF000000.toInt()
            return BorderSide(kind, color)
        }

        private fun align(value: String): HAlign? = when (value.lowercase(Locale.ROOT).trim()) {
            "left", "start" -> HAlign.LEFT
            "center", "middle" -> HAlign.CENTER
            "right", "end" -> HAlign.RIGHT
            "justify" -> HAlign.JUSTIFY
            else -> null
        }

        private fun vertical(value: String): VAlign? = when (value.lowercase(Locale.ROOT).trim()) {
            "top" -> VAlign.TOP
            "middle", "center" -> VAlign.CENTER
            "bottom" -> VAlign.BOTTOM
            "justify" -> VAlign.JUSTIFY
            else -> null
        }

        /** `font-size:11pt`, `font-size:10.5px`; the viewer works in points. */
        private fun size(value: String): Float? {
            val match = SIZE.find(value.trim()) ?: return null
            val number = match.groupValues[1].toFloatOrNull() ?: return null
            return when (match.groupValues[2].lowercase(Locale.ROOT)) {
                "", "pt" -> number
                "px" -> number * 0.75f
                else -> null
            }
        }

        private fun family(value: String): String? {
            val first = value.split(',').firstOrNull()?.trim()?.trim('\'', '"') ?: return null
            return first.takeIf { it.isNotEmpty() }
        }

        /** Excel writes named formats such as `Short Date`; POI needs the pattern. */
        private fun formatName(value: String): String? {
            val text = value.trim().trim('"').replace(Regex("""\\(.)"""), "$1")
            if (text.isEmpty()) return null
            return when (text.lowercase(Locale.ROOT)) {
                "general" -> null
                "short date" -> "dd/MM/yyyy"
                "long date" -> "dddd, mmmm dd, yyyy"
                "time" -> "h:mm:ss"
                else -> text
            }
        }

        /**
         * LibreOffice writes `sdnum` in its own syntax and with the document locale's separators
         * (`# ##0,00 "rub"`), POI expects the Excel ones (`#,##0.00 "rub"`). The decimal separator
         * is the last `.`/`,` that is followed by a digit placeholder; when it is a comma, the two
         * separators are swapped outside quoted literals.
         */
        private fun excelNumberFormat(value: String): String? {
            // The HTML parser already decodes entities in attributes; only the non-breaking
            // spaces LibreOffice uses as a group separator are left to normalize.
            val text = unescapeEntities(value).replace('\u00A0', ' ').replace('\u202F', ' ').trim()
            if (text.isEmpty() || text.equals("General", ignoreCase = true)) return null
            if (CellFormatting.isDateFormat(0, text)) return text
            val decimal = decimalSeparator(text) ?: return text
            if (decimal == '.') return text
            return swapSeparators(text)
        }

        private fun decimalSeparator(format: String): Char? {
            var result: Char? = null
            var quoted = false
            var escaped = false
            for (index in format.indices) {
                val char = format[index]
                if (escaped) {
                    escaped = false
                    continue
                }
                when (char) {
                    '\\' -> escaped = true
                    '"' -> quoted = !quoted
                    ',', '.' -> if (!quoted) {
                        val next = format.getOrNull(index + 1)
                        if (next == '0' || next == '?') result = char
                    }
                }
            }
            return result
        }

        private fun swapSeparators(format: String): String = buildString(format.length) {
            var quoted = false
            var escaped = false
            for (char in format) {
                if (escaped) {
                    append(char)
                    escaped = false
                    continue
                }
                when (char) {
                    '\\' -> {
                        append(char)
                        escaped = true
                    }

                    '"' -> {
                        append(char)
                        quoted = !quoted
                    }

                    ',' -> append(if (quoted) char else '.')
                    '.' -> append(if (quoted) char else ',')
                    else -> append(char)
                }
            }
        }

        private fun parseColor(value: String): Int? {
            val text = value.trim().lowercase(Locale.ROOT)
            if (text.startsWith("#")) {
                val digits = text.substring(1)
                return when (digits.length) {
                    3 -> {
                        val red = digits[0].digitToIntOrNull(16) ?: return null
                        val green = digits[1].digitToIntOrNull(16) ?: return null
                        val blue = digits[2].digitToIntOrNull(16) ?: return null
                        argb(red * 17, green * 17, blue * 17)
                    }

                    6, 8 -> {
                        val rgb = digits.take(6).toIntOrNull(16) ?: return null
                        argb((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
                    }

                    else -> null
                }
            }
            if (text.startsWith("rgb")) {
                val numbers = text.substringAfter('(').substringBefore(')')
                    .split(',')
                    .mapNotNull { it.trim().toFloatOrNull()?.toInt() }
                if (numbers.size < 3) return null
                return argb(numbers[0], numbers[1], numbers[2])
            }
            return NAMED_COLORS[text]
        }

        private fun argb(red: Int, green: Int, blue: Int): Int =
            (0xFF shl 24) or (red.coerceIn(0, 255) shl 16) or (green.coerceIn(0, 255) shl 8) or blue.coerceIn(0, 255)

        // -------------------------------------------------------------- value

        private fun valueOf(raw: RawCell, base: CellStyleModel): CellValue {
            val text = raw.text.replace('\u00A0', ' ').trimEnd()
            if (text.isEmpty()) return CellValue.Blank
            // Excel marks text cells with the "@" number format (mso-number-format:"\@").
            if (base.dataFormat == "@") return CellValue.Text(text)
            val numeric = raw.numeric?.let { tolerantNumber(it) }
            val format = base.dataFormat.takeIf { it != "General" && CellFormatting.isDateFormat(0, it) }
            if (numeric != null) {
                val date = format?.let { dateOf(numeric) }
                return if (date != null) CellValue.DateValue(date, base.dataFormat) else CellValue.Number(numeric)
            }
            when (val sheet = sheetsValue(raw.sheetValue)) {
                is CellValue.Number -> return sheet
                is CellValue.BooleanValue -> return sheet
                else -> Unit
            }
            val parser = CellValueParser(locale)
            return when (val parsed = parser.parsePasted(text, base)) {
                is CellParseResult.Success -> parsed.value
                CellParseResult.FormulaNotSupported -> CellValue.Text(text)
            }
        }

        /**
         * `sdval` and `x:num` are plain decimals, but LibreOffice writes `sdval` with the decimal
         * separator of the document locale (`1,5`). Group separators are dropped, the last
         * separator wins as the decimal one.
         */
        private fun tolerantNumber(value: String): Double? {
            val cleaned = value.replace('\u00A0', ' ').replace(" ", "").trim()
            if (cleaned.isEmpty()) return null
            cleaned.toDoubleOrNull()?.let { return it }
            val lastComma = cleaned.lastIndexOf(',')
            val lastDot = cleaned.lastIndexOf('.')
            val normalized = when {
                lastComma > lastDot -> cleaned.replace(".", "").replace(',', '.')
                lastDot >= 0 && lastComma >= 0 -> cleaned.replace(",", "")
                lastComma >= 0 -> cleaned.replace(',', '.')
                else -> cleaned
            }
            return normalized.toDoubleOrNull()
        }

        /** Excel, LibreOffice and Google Sheets all write serials of the 1900 date system. */
        private fun dateOf(serial: Double): LocalDate? =
            runCatching { DateUtil.getLocalDateTime(serial, false).toLocalDate() }.getOrNull()

        /** Google Sheets: `{"1":3,"3":42.5}` for numbers, `{"1":4,"4":true}` for booleans. */
        private fun sheetsValue(value: String?): CellValue? {
            if (value == null || value.length > 4096) return null
            val type = Regex("\"1\"\\s*:\\s*(\\d+)").find(value)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            return when (type) {
                3 -> Regex("\"3\"\\s*:\\s*(-?[0-9.eE+]+)").find(value)
                    ?.groupValues?.get(1)?.toDoubleOrNull()?.let { CellValue.Number(it) }

                4 -> Regex("\"4\"\\s*:\\s*(true|false)", RegexOption.IGNORE_CASE).find(value)
                    ?.groupValues?.get(1)?.let { CellValue.BooleanValue(it.equals("true", ignoreCase = true)) }

                else -> null
            }
        }

        private companion object {
            val SPAN = RawCell(
                emptyList(), "", 1, 1, null, null, null, "",
                false, false, false, false, null, null,
            )
            val WHITESPACE = Regex("\\s+")
            val COMMENTS = Regex("(?s)/\\*.*?\\*/")
            val SIZE = Regex("^\\s*([0-9]+(?:\\.[0-9]+)?)\\s*([a-z]*)", RegexOption.IGNORE_CASE)
            val COLOR = Regex("(#[0-9a-fA-F]{3,8}|rgba?\\([^)]*\\)|[a-zA-Z]+)")
            val NAMED_COLORS = mapOf(
                "black" to 0xFF000000.toInt(),
                "white" to 0xFFFFFFFF.toInt(),
                "red" to 0xFFFF0000.toInt(),
                "green" to 0xFF008000.toInt(),
                "blue" to 0xFF0000FF.toInt(),
                "yellow" to 0xFFFFFF00.toInt(),
                "gray" to 0xFF808080.toInt(),
                "grey" to 0xFF808080.toInt(),
                "silver" to 0xFFC0C0C0.toInt(),
                "orange" to 0xFFFFA500.toInt(),
                "purple" to 0xFF800080.toInt(),
                "navy" to 0xFF000080.toInt(),
                "teal" to 0xFF008080.toInt(),
                "maroon" to 0xFF800000.toInt(),
                "olive" to 0xFF808000.toInt(),
                "lime" to 0xFF00FF00.toInt(),
                "aqua" to 0xFF00FFFF.toInt(),
                "cyan" to 0xFF00FFFF.toInt(),
                "fuchsia" to 0xFFFF00FF.toInt(),
                "magenta" to 0xFFFF00FF.toInt(),
            )
        }
    }
}
