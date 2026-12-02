package org.cprime.xlsviewer.edit

import org.cprime.xlsviewer.model.CellKind

/**
 * One cell of a copied block.
 *
 * [text] is the value exactly as Excel displays it, [numeric] is the raw number of numeric and
 * date cells, [styleId] is the XF record of the source workbook. The payload stays flat and
 * independent from the model classes; it is only encoded for the clipboard.
 */
data class ClipboardCell(
    val text: String,
    val kind: CellKind,
    val numeric: Double? = null,
    val styleId: Int = 0,
    val formatOverride: String? = null,
)

/**
 * A rectangular block of copied cells. [workbookId] identifies the [EditSession] the block came
 * from; when it matches the target session, the cells can reuse the style records of the same
 * workbook. A block copied from the diff viewer or from another workbook has a different id
 * (or `null`) and is pasted as values only.
 */
data class ClipboardBlock(
    val workbookId: String?,
    val rows: List<List<ClipboardCell>>,
    val date1904: Boolean = false,
) {

    val rowCount: Int get() = rows.size

    val colCount: Int get() = rows.maxOfOrNull { it.size } ?: 0

    val cellCount: Int get() = rows.sumOf { it.size }

    companion object {
        /** Hard limit of a copied or pasted block; a full `.xlsx` column is far beyond it. */
        const val MAX_CELLS = 100_000
    }
}

/**
 * Text encoding of [ClipboardBlock] for the custom clipboard flavor.
 *
 * A hand-written format is used instead of Java serialization on purpose: the clipboard is
 * untrusted input, and `ObjectInputStream` would deserialize whatever class graph a foreign
 * application puts under the same flavor. A malformed payload decodes to `null`.
 */
object ClipboardBlockCodec {

    private const val VERSION = "v1"
    private const val FIELD_SEPARATOR = '\t'
    private const val CELL_SEPARATOR = '\u0001'

    fun encode(block: ClipboardBlock): String = buildString {
        append(VERSION).append(FIELD_SEPARATOR)
        append(escape(block.workbookId ?: "")).append(FIELD_SEPARATOR)
        append(if (block.date1904) "1" else "0")
        for (row in block.rows) {
            append('\n')
            for ((index, cell) in row.withIndex()) {
                if (index > 0) append(CELL_SEPARATOR)
                append(cell.kind.name).append(FIELD_SEPARATOR)
                append(cell.numeric?.toString() ?: "").append(FIELD_SEPARATOR)
                append(cell.styleId).append(FIELD_SEPARATOR)
                append(escape(cell.formatOverride ?: "")).append(FIELD_SEPARATOR)
                append(escape(cell.text))
            }
        }
    }

    fun decode(encoded: String): ClipboardBlock? {
        if (encoded.isEmpty()) return null
        val lines = encoded.split('\n')
        val header = lines.first().split(FIELD_SEPARATOR)
        if (header.size != 3 || header[0] != VERSION) return null
        val workbookId = unescape(header[1]).takeIf { it.isNotEmpty() }
        val date1904 = header[2] == "1"

        val rows = ArrayList<List<ClipboardCell>>(lines.size - 1)
        for (line in lines.drop(1)) {
            if (line.isEmpty()) continue
            val cells = ArrayList<ClipboardCell>()
            for (cell in line.split(CELL_SEPARATOR)) {
                val parts = cell.split(FIELD_SEPARATOR)
                if (parts.size != 5) return null
                val kind = runCatching { CellKind.valueOf(parts[0]) }.getOrNull() ?: return null
                val numeric = parts[1].takeIf { it.isNotEmpty() }?.toDoubleOrNull()
                val styleId = parts[2].toIntOrNull() ?: return null
                val formatOverride = unescape(parts[3]).takeIf { it.isNotEmpty() }
                cells += ClipboardCell(unescape(parts[4]), kind, numeric, styleId, formatOverride)
            }
            rows += cells
        }
        if (rows.isEmpty()) return null
        return ClipboardBlock(workbookId, rows, date1904)
    }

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
