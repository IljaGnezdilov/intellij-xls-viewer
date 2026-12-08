package org.cprime.xlsviewer.edit

import org.cprime.xlsviewer.model.BorderKind
import org.cprime.xlsviewer.model.BorderSide
import org.cprime.xlsviewer.model.Borders
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.FontModel
import org.cprime.xlsviewer.model.HAlign
import org.cprime.xlsviewer.model.VAlign
import java.math.BigDecimal

/**
 * Rich Text Format representation of a copied block: a table with cell borders, background,
 * font, alignment and the displayed values.
 *
 * RTF is the only clipboard format LibreOffice Calc and Excel prefer over HTML - the Calc paste
 * priority is `... Biff8 -> RTF -> HTML -> text` - so it is the only way to carry cell borders and
 * exact font sizes into those applications. The price is number formats: RTF has no per-cell
 * format, so the target guesses one from the text. That is why the flavor is optional and off by
 * default (Settings | Tools | XLS Viewer).
 */
object RtfClipboard {

    /** Width of every column in twips; the clipboard block does not carry column widths. */
    private const val CELL_WIDTH = 2400

    fun document(block: ClipboardBlock): String {
        val fonts = LinkedHashMap<FontKey, Int>()
        val colors = LinkedHashMap<Int, Int>()
        val cells = block.rows.map { row ->
            row.map { cell -> CellRuns(cell, block.styleOf(cell), fonts, colors) }
        }
        return buildString {
            append("{\\rtf1\\ansi\\ansicpg1252\\deff0\\uc1")
            appendFontTable(fonts)
            appendColorTable(colors)
            append("\\pard")
            for (row in cells) {
                append("\\trowd\\trgaph108\\trleft-108")
                var position = 0
                for (cell in row) {
                    position += CELL_WIDTH
                    append(cell.definition(position))
                }
                append("\\pard\\intbl")
                for (cell in row) {
                    append(cell.paragraph())
                    append("\\cell")
                }
                append("\\row")
            }
            append('}')
        }
    }

    private data class FontKey(
        val name: String,
        val sizePt: Float,
        val bold: Boolean,
        val italic: Boolean,
    )

    /**
     * One cell: the run properties of its text and the definition of the table cell. Both tables
     * are filled while the cells are created, so equal fonts and colours share one entry.
     */
    private class CellRuns(
        private val cell: ClipboardCell,
        private val style: CellStyleModel?,
        private val fonts: MutableMap<FontKey, Int>,
        private val colors: MutableMap<Int, Int>,
    ) {
        private val fontIndex: Int
        private val colorIndex: Int
        private val fillIndex: Int
        private val borderIndexes: Map<String, Int>

        init {
            val font = style?.font ?: FontModel("Arial", 10f)
            val key = FontKey(font.name.ifBlank { "Arial" }, font.sizePt.coerceAtLeast(1f), font.bold, font.italic)
            fontIndex = fonts.getOrPut(key) { fonts.size }
            colorIndex = font.color?.let { indexOf(it) } ?: 0
            fillIndex = style?.fillColor?.let { indexOf(it) } ?: 0
            val borders = style?.borders ?: Borders.NONE
            borderIndexes = linkedMapOf(
                "t" to borders.top.colorIndex(),
                "l" to borders.left.colorIndex(),
                "b" to borders.bottom.colorIndex(),
                "r" to borders.right.colorIndex(),
            ).filterValues { it > 0 }
        }

        private fun indexOf(argb: Int): Int {
            val opaque = argb or (0xFF shl 24)
            return colors.getOrPut(opaque) { colors.size + 1 }
        }

        /** `0` means "automatic", which needs no colour table entry. */
        private fun BorderSide.colorIndex(): Int = if (visible && color != 0) indexOf(color) else 0

        /** The `\cl...` block of this cell, ending with its right edge. */
        fun definition(right: Int): String = buildString {
            append(
                when (style?.vAlign) {
                    VAlign.TOP -> "\\clvertalt"
                    VAlign.CENTER -> "\\clvcenter"
                    else -> "\\clvertalb"
                },
            )
            if (fillIndex > 0) append("\\clcbpat").append(fillIndex)
            val borders = style?.borders ?: Borders.NONE
            appendBorder("t", borders.top)
            appendBorder("l", borders.left)
            appendBorder("b", borders.bottom)
            appendBorder("r", borders.right)
            append("\\cellx").append(right)
        }

        private fun StringBuilder.appendBorder(side: String, border: BorderSide) {
            // No `\brdrnil` for the sides without a border: LibreOffice's Calc RTF import turns
            // that token into a hairline, so a cell without borders has to omit them completely.
            if (!border.visible) return
            // Widths calibrated against LibreOffice's Calc RTF import: 15 twips becomes THIN,
            // 45 MEDIUM and 60 THICK in the written workbook. That importer keeps the real width
            // only for the last side it sees and draws the others as a hairline; Excel honours
            // every side.
            val (style, width) = when (border.kind) {
                BorderKind.HAIR -> "brdrhair" to 15
                BorderKind.MEDIUM -> "brdrs" to 45
                BorderKind.THICK -> "brdrs" to 60
                BorderKind.DOUBLE -> "brdrdb" to 15
                BorderKind.DASHED -> "brdrdash" to 15
                BorderKind.DOTTED -> "brdrdot" to 15
                BorderKind.NONE, BorderKind.THIN -> "brdrs" to 15
            }
            append("\\clbrdr").append(side)
            append('\\').append(style)
            append("\\brdrw").append(width)
            val index = borderIndexes[side] ?: 0
            if (index > 0) append("\\brdrcf").append(index)
        }

        /** The paragraph of this cell: run properties, then the text. */
        fun paragraph(): String = buildString {
            // Every cell is its own paragraph, otherwise the alignment of one cell would apply to
            // the whole row.
            append("\\pard\\intbl")
            when (style?.hAlign) {
                HAlign.LEFT -> append("\\ql")
                HAlign.CENTER, HAlign.CENTER_ACROSS -> append("\\qc")
                HAlign.RIGHT -> append("\\qr")
                HAlign.JUSTIFY -> append("\\qj")
                else -> Unit
            }
            val font = style?.font
            append("\\plain")
            append("\\f").append(fontIndex)
            append("\\fs").append(((font?.sizePt ?: 10f) * 2).toInt().coerceAtLeast(2))
            if (colorIndex > 0) append("\\cf").append(colorIndex)
            if (font?.bold == true) append("\\b")
            if (font?.italic == true) append("\\i")
            if (font?.underline == true) append("\\ul")
            if (font?.strikeout == true) append("\\strike")
            // A space terminates the last control word (and is swallowed by the reader), so text
            // such as "1.50" is not read as the parameter of `\i`.
            append(' ')
            append(escapeText(text(cell)))
        }
    }

    private fun StringBuilder.appendFontTable(fonts: Map<FontKey, Int>) {
        append("{\\fonttbl")
        for ((font, index) in fonts.entries.sortedBy { it.value }) {
            append("{\\f").append(index).append("\\fnil\\fcharset0 ").append(escapeName(font.name)).append(";}")
        }
        append('}')
    }

    private fun StringBuilder.appendColorTable(colors: Map<Int, Int>) {
        append("{\\colortbl;")
        for ((argb, index) in colors.entries.sortedBy { it.value }) {
            if (index == 0) continue
            append("\\red").append((argb shr 16) and 0xFF)
            append("\\green").append((argb shr 8) and 0xFF)
            append("\\blue").append(argb and 0xFF)
            append(';')
        }
        append('}')
    }

    /**
     * RTF has no number format, so the target guesses one from the text. A number is written as
     * displayed when that text still parses back to the same value (grouping and decimal
     * separator included), otherwise as a plain decimal - a currency symbol would turn the cell
     * into text. Dates stay text, which LibreOffice parses back into a date.
     */
    private fun text(cell: ClipboardCell): String = when (cell.kind) {
        CellKind.BLANK, CellKind.TEXT, CellKind.ERROR, CellKind.BOOLEAN, CellKind.DATE -> cell.text
        CellKind.NUMBER -> {
            val numeric = cell.numeric
            when {
                numeric == null -> cell.text
                tolerantNumber(cell.text) == numeric -> cell.text
                else -> plainNumber(numeric)
            }
        }
    }

    private fun plainNumber(value: Double): String =
        BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

    private fun tolerantNumber(value: String): Double? {
        val cleaned = value.replace('\u00A0', ' ').replace("\u202F", " ").replace(" ", "").trim()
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

    private fun rtfBorderStyle(kind: BorderKind): String = when (kind) {
        BorderKind.DOTTED -> "brdrdot"
        BorderKind.DASHED -> "brdrdash"
        BorderKind.DOUBLE -> "brdrdb"
        BorderKind.THICK, BorderKind.MEDIUM -> "brdrth"
        BorderKind.HAIR -> "brdrhair"
        BorderKind.NONE, BorderKind.THIN -> "brdrs"
    }

    /** Backslashes, braces and non-ASCII characters; `\uc1` makes one fallback character enough. */
    private fun escapeText(value: String): String {
        if (value.isEmpty()) return ""
        val result = StringBuilder(value.length + 8)
        for (char in value) {
            when {
                char == '\\' -> result.append("\\\\")
                char == '{' -> result.append("\\{")
                char == '}' -> result.append("\\}")
                char == '\n' -> result.append("\\line ")
                char == '\t' -> result.append("\\tab ")
                char.code in 0x20..0x7E -> result.append(char)
                else -> result.append("\\u").append(char.code.toShort().toInt()).append('?')
            }
        }
        return result.toString()
    }

    private fun escapeName(value: String): String = buildString(value.length) {
        for (char in value) {
            when {
                char == '\\' || char == '{' || char == '}' -> append('\\').append(char)
                char == ';' -> append(' ')
                char.code in 0x20..0x7E -> append(char)
                else -> append("\\u").append(char.code.toShort().toInt()).append('?')
            }
        }
    }
}
