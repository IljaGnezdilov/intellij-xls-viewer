package org.cprime.xlsviewer.edit

import org.cprime.xlsviewer.model.BorderKind
import org.cprime.xlsviewer.model.BorderSide
import org.cprime.xlsviewer.model.Borders
import org.cprime.xlsviewer.model.CellKind
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.FontModel
import org.cprime.xlsviewer.model.HAlign
import org.cprime.xlsviewer.model.VAlign

/**
 * One cell of a copied block.
 *
 * [text] is the value exactly as Excel displays it, [numeric] is the raw number of numeric and
 * date cells, [styleId] is the XF record of the source workbook. [styleIndex] points into
 * [ClipboardBlock.styles] and is the portable description of the cell formatting; it is -1 when
 * the block carries no formatting (a plain-text paste or a block from an older version).
 * The payload stays flat and independent from the model classes; it is only encoded for the
 * clipboard.
 */
data class ClipboardCell(
    val text: String,
    val kind: CellKind,
    val numeric: Double? = null,
    val styleId: Int = 0,
    val formatOverride: String? = null,
    val styleIndex: Int = -1,
)

/**
 * A rectangular block of copied cells.
 *
 * [workbookId] identifies the [EditSession] the block came from; when it matches the target
 * session, the cells can reuse the style records of the same workbook, which keeps the parts of
 * the formatting the viewer does not model. [styles] carries the formatting as a description
 * instead, so a block copied from another workbook keeps its appearance as well.
 */
data class ClipboardBlock(
    val workbookId: String?,
    val rows: List<List<ClipboardCell>>,
    val date1904: Boolean = false,
    /** De-duplicated formatting of the copied cells, referenced by [ClipboardCell.styleIndex]. */
    val styles: List<CellStyleModel> = emptyList(),
) {

    val rowCount: Int get() = rows.size

    val colCount: Int get() = rows.maxOfOrNull { it.size } ?: 0

    val cellCount: Int get() = rows.sumOf { it.size }

    /** Formatting of one copied cell, or `null` when the cell carries none. */
    fun styleOf(cell: ClipboardCell): CellStyleModel? = styles.getOrNull(cell.styleIndex)

    /** True when the block describes formatting, so "paste formatting" can be offered. */
    val hasStyles: Boolean get() = styles.isNotEmpty()

    companion object {
        /** Hard limit of a copied or pasted block; a full `.xlsx` column is far beyond it. */
        const val MAX_CELLS = 100_000

        /** Hard limit of the style table of one block; a real selection needs far fewer. */
        const val MAX_STYLES = 4_000
    }
}

/**
 * Text encoding of [ClipboardBlock] for the custom clipboard flavor.
 *
 * A hand-written format is used instead of Java serialization on purpose: the clipboard is
 * untrusted input, and `ObjectInputStream` would deserialize whatever class graph a foreign
 * application puts under the same flavor. A malformed payload decodes to `null`.
 *
 * Version 2 adds the style table and the style reference of every cell; version 1 payloads (an
 * older build of the plugin still holding the clipboard) keep decoding as a block without styles.
 */
object ClipboardBlockCodec {

    private const val VERSION_1 = "v1"
    private const val VERSION_2 = "v2"
    private const val FIELD_SEPARATOR = '\t'
    private const val CELL_SEPARATOR = '\u0001'

    /** Number of tab-separated fields of one encoded style: font, fill, borders, layout, format. */
    private const val STYLE_FIELDS = 23

    fun encode(block: ClipboardBlock): String = buildString {
        append(VERSION_2).append(FIELD_SEPARATOR)
        append(escape(block.workbookId ?: "")).append(FIELD_SEPARATOR)
        append(if (block.date1904) "1" else "0").append(FIELD_SEPARATOR)
        append(block.styles.size)
        for (style in block.styles) {
            append('\n')
            append(encodeStyle(style))
        }
        for (row in block.rows) {
            append('\n')
            for ((index, cell) in row.withIndex()) {
                if (index > 0) append(CELL_SEPARATOR)
                append(cell.kind.name).append(FIELD_SEPARATOR)
                append(cell.numeric?.toString() ?: "").append(FIELD_SEPARATOR)
                append(cell.styleId).append(FIELD_SEPARATOR)
                append(escape(cell.formatOverride ?: "")).append(FIELD_SEPARATOR)
                append(cell.styleIndex).append(FIELD_SEPARATOR)
                append(escape(cell.text))
            }
        }
    }

    fun decode(encoded: String): ClipboardBlock? {
        if (encoded.isEmpty()) return null
        val lines = encoded.split('\n')
        val header = lines.first().split(FIELD_SEPARATOR)
        return when (header.firstOrNull()) {
            VERSION_2 -> decodeV2(lines, header)
            VERSION_1 -> decodeV1(lines, header)
            else -> null
        }
    }

    private fun decodeV1(lines: List<String>, header: List<String>): ClipboardBlock? {
        if (header.size != 3) return null
        val workbookId = unescape(header[1]).takeIf { it.isNotEmpty() }
        val rows = decodeRows(lines.drop(1)) { parts ->
            if (parts.size != 5) return@decodeRows null
            ClipboardCell(
                text = unescape(parts[4]),
                kind = parseKind(parts[0]) ?: return@decodeRows null,
                numeric = parts[1].takeIf { it.isNotEmpty() }?.toDoubleOrNull(),
                styleId = parts[2].toIntOrNull() ?: return@decodeRows null,
                formatOverride = unescape(parts[3]).takeIf { it.isNotEmpty() },
            )
        } ?: return null
        return ClipboardBlock(workbookId, rows, header[2] == "1")
    }

    private fun decodeV2(lines: List<String>, header: List<String>): ClipboardBlock? {
        if (header.size != 4) return null
        val workbookId = unescape(header[1]).takeIf { it.isNotEmpty() }
        val styleCount = header[3].toIntOrNull() ?: return null
        if (styleCount !in 0..ClipboardBlock.MAX_STYLES) return null
        if (lines.size <= styleCount) return null
        val styles = ArrayList<CellStyleModel>(styleCount)
        for (index in 1..styleCount) {
            styles += decodeStyle(lines[index]) ?: return null
        }
        val rows = decodeRows(lines.drop(styleCount + 1)) { parts ->
            if (parts.size != 6) return@decodeRows null
            val styleIndex = parts[4].toIntOrNull() ?: return@decodeRows null
            if (styleIndex < -1 || styleIndex >= styles.size) return@decodeRows null
            ClipboardCell(
                text = unescape(parts[5]),
                kind = parseKind(parts[0]) ?: return@decodeRows null,
                numeric = parts[1].takeIf { it.isNotEmpty() }?.toDoubleOrNull(),
                styleId = parts[2].toIntOrNull() ?: return@decodeRows null,
                formatOverride = unescape(parts[3]).takeIf { it.isNotEmpty() },
                styleIndex = styleIndex,
            )
        } ?: return null
        return ClipboardBlock(workbookId, rows, header[2] == "1", styles)
    }

    private fun decodeRows(
        lines: List<String>,
        decodeCell: (List<String>) -> ClipboardCell?,
    ): List<List<ClipboardCell>>? {
        val rows = ArrayList<List<ClipboardCell>>(lines.size)
        for (line in lines) {
            if (line.isEmpty()) continue
            val cells = ArrayList<ClipboardCell>()
            for (cell in line.split(CELL_SEPARATOR)) {
                cells += decodeCell(cell.split(FIELD_SEPARATOR)) ?: return null
            }
            rows += cells
        }
        if (rows.isEmpty()) return null
        return rows
    }

    private fun parseKind(name: String): CellKind? = runCatching { CellKind.valueOf(name) }.getOrNull()

    // ------------------------------------------------------------------ style payload

    private fun encodeStyle(style: CellStyleModel): String = buildString {
        append(escape(style.font.name)).append(FIELD_SEPARATOR)
        append(style.font.sizePt).append(FIELD_SEPARATOR)
        append(flag(style.font.bold)).append(FIELD_SEPARATOR)
        append(flag(style.font.italic)).append(FIELD_SEPARATOR)
        append(flag(style.font.underline)).append(FIELD_SEPARATOR)
        append(flag(style.font.strikeout)).append(FIELD_SEPARATOR)
        append(style.font.color?.toString() ?: "").append(FIELD_SEPARATOR)
        append(style.fillColor?.toString() ?: "").append(FIELD_SEPARATOR)
        for (side in listOf(style.borders.left, style.borders.right, style.borders.top, style.borders.bottom)) {
            append(side.kind.name).append(FIELD_SEPARATOR)
            append(side.color).append(FIELD_SEPARATOR)
        }
        append(style.hAlign.name).append(FIELD_SEPARATOR)
        append(style.vAlign.name).append(FIELD_SEPARATOR)
        append(style.indent).append(FIELD_SEPARATOR)
        append(flag(style.wrap)).append(FIELD_SEPARATOR)
        append(flag(style.shrinkToFit)).append(FIELD_SEPARATOR)
        append(style.rotation).append(FIELD_SEPARATOR)
        append(escape(style.dataFormat))
    }

    private fun decodeStyle(line: String): CellStyleModel? {
        val parts = line.split(FIELD_SEPARATOR)
        if (parts.size != STYLE_FIELDS) return null
        var index = 0
        fun next(): String = parts[index++]
        fun nextInt(): Int? = next().toIntOrNull()
        fun nextFlag(): Boolean? = when (next()) {
            "1" -> true
            "0" -> false
            else -> null
        }

        val fontName = unescape(next())
        val size = next().toFloatOrNull() ?: return null
        val bold = nextFlag() ?: return null
        val italic = nextFlag() ?: return null
        val underline = nextFlag() ?: return null
        val strikeout = nextFlag() ?: return null
        val fontColor = next().takeIf { it.isNotEmpty() }?.toIntOrNull()
        val fill = next().takeIf { it.isNotEmpty() }?.toIntOrNull()
        val borders = ArrayList<BorderSide>(4)
        for (side in 0 until 4) {
            val kind = runCatching { BorderKind.valueOf(next()) }.getOrNull() ?: return null
            val color = nextInt() ?: return null
            borders += BorderSide(kind, color)
        }
        val hAlign = runCatching { HAlign.valueOf(next()) }.getOrNull() ?: return null
        val vAlign = runCatching { VAlign.valueOf(next()) }.getOrNull() ?: return null
        val indent = nextInt() ?: return null
        val wrap = nextFlag() ?: return null
        val shrink = nextFlag() ?: return null
        val rotation = nextInt() ?: return null
        val format = unescape(next())
        return CellStyleModel(
            index = 0,
            font = FontModel(
                name = fontName,
                sizePt = size,
                bold = bold,
                italic = italic,
                underline = underline,
                strikeout = strikeout,
                color = fontColor,
            ),
            fillColor = fill,
            borders = Borders(borders[0], borders[1], borders[2], borders[3]),
            hAlign = hAlign,
            vAlign = vAlign,
            indent = indent,
            wrap = wrap,
            shrinkToFit = shrink,
            rotation = rotation,
            dataFormat = format,
        )
    }

    private fun flag(value: Boolean): String = if (value) "1" else "0"

    private fun escape(value: String): String {
        if (value.none { it == '\\' || it == '\t' || it == '\n' || it == '\r' || it == CELL_SEPARATOR }) {
            return value
        }
        val result = StringBuilder(value.length + 8)
        for (char in value) {
            when (char) {
                '\\' -> result.append("\\\\")
                '\t' -> result.append("\\t")
                '\n' -> result.append("\\n")
                '\r' -> result.append("\\r")
                CELL_SEPARATOR -> result.append("\\1")
                else -> result.append(char)
            }
        }
        return result.toString()
    }

    private fun unescape(value: String): String {
        if (value.indexOf('\\') < 0) return value
        val result = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char != '\\' || index + 1 >= value.length) {
                result.append(char)
                index++
                continue
            }
            when (val next = value[index + 1]) {
                '\\' -> result.append('\\')
                't' -> result.append('\t')
                'n' -> result.append('\n')
                'r' -> result.append('\r')
                '1' -> result.append(CELL_SEPARATOR)
                else -> {
                    result.append('\\')
                    result.append(next)
                }
            }
            index += 2
        }
        return result.toString()
    }
}
