package org.cprime.xlsviewer.edit

/**
 * Tab-separated text used for the plain-text clipboard flavor.
 *
 * Excel and LibreOffice wrap fields that contain a tab, a line break or a quote in double
 * quotes and double the inner quotes, so copying a multi-line cell and pasting it back must
 * round-trip instead of collapsing the value into one line.
 */
object TsvCodec {

    fun encode(rows: List<List<String>>): String = buildString {
        for ((rowIndex, row) in rows.withIndex()) {
            if (rowIndex > 0) append("\r\n")
            for ((colIndex, value) in row.withIndex()) {
                if (colIndex > 0) append('\t')
                append(escape(value))
            }
        }
    }

    fun decode(text: String): List<List<String>> {
        if (text.isEmpty()) return emptyList()
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var fieldStarted = false
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (quoted) {
                when {
                    char == '"' && index + 1 < text.length && text[index + 1] == '"' -> {
                        field.append('"')
                        index += 2
                        continue
                    }

                    char == '"' -> {
                        quoted = false
                        index++
                        continue
                    }

                    else -> field.append(char)
                }
                index++
                continue
            }

            when (char) {
                '"' -> {
                    if (!fieldStarted) {
                        quoted = true
                        fieldStarted = true
                    } else {
                        field.append(char)
                    }
                }

                '\t' -> {
                    row.add(field.toString())
                    field.setLength(0)
                    fieldStarted = false
                }

                '\r' -> {
                    // CRLF and a bare CR both end the row; the LF of CRLF is skipped below.
                    row.add(field.toString())
                    field.setLength(0)
                    fieldStarted = false
                    rows.add(row)
                    row = ArrayList()
                    if (index + 1 < text.length && text[index + 1] == '\n') index++
                }

                '\n' -> {
                    row.add(field.toString())
                    field.setLength(0)
                    fieldStarted = false
                    rows.add(row)
                    row = ArrayList()
                }

                else -> {
                    field.append(char)
                    fieldStarted = true
                }
            }
            index++
        }
        row.add(field.toString())
        rows.add(row)
        // A clipboard text from Excel normally ends with a line break.
        if (rows.size > 1 && rows.last().size == 1 && rows.last()[0].isEmpty()) {
            rows.removeAt(rows.size - 1)
        }
        return rows
    }

    private fun escape(value: String): String {
        val needsQuotes = value.any { it == '"' || it == '\t' || it == '\n' || it == '\r' }
        if (!needsQuotes) return value
        return '"' + value.replace("\"", "\"\"") + '"'
    }
}
