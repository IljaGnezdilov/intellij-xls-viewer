package org.cprime.xlsviewer.editor.goto

import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.ui.columnName

/** Zero-based target cell of a "go to cell" query. */
data class GotoTarget(val sheetIndex: Int, val row: Int, val col: Int)

/**
 * Parser and formatter for the "go to cell" query.
 *
 * Grammar (the whole input is trimmed first; an empty input is a parse error):
 *
 *     query      = ws* address ws*
 *     address    = sheetBlock? coordinate?
 *     sheetBlock = "[" content "]"
 *     content    = quotedName | digits | name
 *     coordinate = bareToken
 *     bareToken  = ASCII_letter+ ASCII_digit* | ASCII_digit+
 *
 * - The optional leading sheet block is the only place square brackets may appear. The block
 *   spans from the leading `[` to the LAST `]` of the input; its content is everything between,
 *   trimmed, except that a quoted name keeps its inner text verbatim. In the wrong layout `ъ` is
 *   typed as `]`, so the sheet `съесть` is entered as `[c]tcnm]` and still resolves: the name
 *   runs to the last bracket. An empty or whitespace-only content (`[]`, `[ ]`) is an error.
 *   A block is ALWAYS a sheet selector - there is no coordinate fallback for an unresolved block:
 *   - a content quoted with `"` on both sides (at least two characters) is always a sheet name:
 *     one pair of quotes is stripped and the inner text is taken verbatim; an empty inner text
 *     is an error; a quoted name is never treated as a sheet position (`["6"]`);
 *   - a content made of ASCII digits only is a one-based sheet position in document order
 *     (hidden sheets included; `0` and positions outside 1..N are errors) and never falls back
 *     to a name;
 *   - any other content is a sheet name matched case-insensitively (Cyrillic included).
 * - After the sheet block only an optional bare token is allowed (spaces around the block and
 *   before the token are trimmed); a second block, a mixed form and a token with spaces inside
 *   are parse errors: `[House]C7` and `[House]7` work, while `[House][B]`, `[B][5]`, `[A][5]`,
 *   `[B][8]`, `[B]8` (unless a sheet is literally named `B` - then `[B]` is its sheet block and
 *   `8` is the row) and `B 8` are errors. Without a coordinate expression the query is
 *   sheet-only.
 * - A bare token is ASCII letters only (a column, the row is inherited), ASCII digits only (a
 *   row, the column is inherited), or letters immediately followed by digits (`B8`, `AB12`,
 *   letters case-insensitive). There are no brackets and no spaces inside the token; any other
 *   character is an error. Non-ASCII letters take part only through the letter layout swap
 *   below (`С5` -> `C5`, `й` -> `q`).
 *
 * Examples: `5` (row 5 on the active sheet), `C` (column C), `B8` (cell B8), `[1]` (the first
 * sheet), `[0]` (sheet position 0 - a parse error), `[qwe]` (the sheet named qwe), `["6"]` (the
 * sheet literally named 6), `[asd]A` (column A of sheet asd), `[asd]9` (row 9 of sheet asd),
 * `[zxc]T10` (cell T10 of sheet zxc), `[<.l;tn]` (the sheet named Бюджет typed in the wrong
 * layout), `[c]tcnm]` (the sheet named съесть typed in the wrong layout, `ъ` arriving as `]`),
 * `[House]C7` (cell C7 of sheet House). `[NoSuch]`, `[B][5]`, `[A][5]` and `[B]` are
 * parse errors: an unresolved block is not read as a coordinate.
 *
 * Layout fallback (a wrong keyboard layout, ЙЦУКЕН vs QWERTY): the literal reading is always
 * tried first. Sheet names (quoted content after unquoting) and column letters are checked once
 * more after replacing characters by their counterpart on the other layout.
 * - The 26 letter pairs `q/й`, `w/ц`, `e/у`, `r/к`, `t/е`, `y/н`, `u/г`, `i/ш`, `o/щ`, `p/з`,
 *   `a/ф`, `s/ы`, `d/в`, `f/а`, `g/п`, `h/р`, `j/о`, `k/л`, `l/д`, `z/я`, `x/ч`, `c/с`, `v/м`,
 *   `b/и`, `n/т`, `m/ь` are bidirectional, preserve the case of the input (characters without a
 *   pair stay unchanged) and apply to sheet names and to column letters / bare tokens.
 * - The 7 sign keys are not printed with Latin keys; the case is fixed by shift (no shift - the
 *   lower-case letter, shift - the upper-case letter): ` -> ё, ~ -> Ё, [ -> х, { -> Х, ] -> ъ,
 *   } -> Ъ, ; -> ж, : -> Ж, ' -> э, " -> Э, , -> б, < -> Б, . -> ю, > -> Ю. These pairs are
 *   bidirectional (ё -> `, Х -> {, Б -> < ...) and apply to sheet names only - including the
 *   content of a quoted name after unquoting - never to column letters or bare tokens. Quote
 *   syntax wins over the swap: the outer quotes are stripped before the swap, so inside an
 *   unquoted name `"` is an ordinary character (swapped to `Э`, and `Э` back to `"`). A literal
 *   match (case-insensitive) always wins over a swapped one.
 *
 * Semantics (unchanged):
 * - without a sheet block the active sheet is targeted; a missing column or row inherits the
 *   active cell's coordinate.
 * - with at least one coordinate expression (explicit or inherited) the target is clamped to the
 *   target sheet, so an out-of-range row or column lands on the last existing one. Numbers are
 *   saturated at [NUMBER_CAP] before clamping, so long inputs never overflow an `Int`.
 * - a sheet-only query is not clamped: it keeps the active cell when it fits the target sheet
 *   and otherwise falls back to A1. That asymmetry with the clamp rule is deliberate.
 * - merged regions are resolved by the grid; the parser returns raw coordinates.
 *
 * [parse] returns `null` for an empty query, an unknown or out-of-range sheet, an unresolved
 * sheet block, malformed syntax and an explicit row number of `0` (rows are one-based).
 */
object GotoCellParser {

    /**
     * Numbers are saturated at this value before clamping: it is far above any worksheet
     * container, so long inputs never overflow an `Int` and still clamp to the last row/column.
     */
    private const val NUMBER_CAP = 10_000_000L

    /** Lower-case letter pairs of the two layouts, each pair sitting on the same key. */
    private const val LAYOUT_PAIRS =
        "qйwцeуrкtеyнuгiшoщpзaфsыdвfаgпhрjоkлlдzяxчcсvмbиnтmь"

    private val LAYOUT_SWAP: Map<Char, Char> = buildMap {
        var index = 0
        while (index < LAYOUT_PAIRS.length) {
            val first = LAYOUT_PAIRS[index]
            val second = LAYOUT_PAIRS[index + 1]
            put(first, second)
            put(second, first)
            index += 2
        }
    }

    /**
     * Sign-key pairs: the seven Cyrillic letters that have no Latin key. The mapping is fixed by
     * shift (no shift -> lower case, shift -> upper case), so both directions are stored as exact
     * characters; it applies to sheet-name lookup only, never to column letters.
     */
    private val SIGN_SWAP: Map<Char, Char> = mapOf(
        '`' to 'ё', 'ё' to '`',
        '~' to 'Ё', 'Ё' to '~',
        '[' to 'х', 'х' to '[',
        '{' to 'Х', 'Х' to '{',
        ']' to 'ъ', 'ъ' to ']',
        '}' to 'Ъ', 'Ъ' to '}',
        ';' to 'ж', 'ж' to ';',
        ':' to 'Ж', 'Ж' to ':',
        '\'' to 'э', 'э' to '\'',
        '"' to 'Э', 'Э' to '"',
        ',' to 'б', 'б' to ',',
        '<' to 'Б', 'Б' to '<',
        '.' to 'ю', 'ю' to '.',
        '>' to 'Ю', 'Ю' to '>',
    )

    private data class Coordinates(val row: Int?, val col: Int?)

    fun parse(
        query: String,
        currentSheet: Int,
        currentRow: Int,
        currentCol: Int,
        sheets: List<SheetModel>,
    ): GotoTarget? {
        val input = query.trim()
        if (input.isEmpty()) return null

        var sheet: SheetModel? = null
        var rest = input
        if (input.startsWith("[")) {
            val close = input.lastIndexOf(']')
            if (close < 0) return null
            val content = input.substring(1, close)
            if (content.trim().isEmpty()) return null
            sheet = resolveSheet(content, sheets) ?: return null
            rest = input.substring(close + 1)
        }
        val targetSheet = sheet ?: sheets.firstOrNull { it.index == currentSheet } ?: return null

        val text = rest.trim()
        if (text.isEmpty()) {
            // Sheet-only query: keep the active cell if it fits the target sheet, else A1.
            val fits = currentRow in 0 until targetSheet.rowCount && currentCol in 0 until targetSheet.colCount
            return if (fits) {
                GotoTarget(targetSheet.index, currentRow, currentCol)
            } else {
                GotoTarget(targetSheet.index, 0, 0)
            }
        }

        val coordinates = parseBareToken(text) ?: return null
        val targetRow = (coordinates.row ?: currentRow).coerceIn(0, targetSheet.rowCount - 1)
        val targetCol = (coordinates.col ?: currentCol).coerceIn(0, targetSheet.colCount - 1)
        return GotoTarget(targetSheet.index, targetRow, targetCol)
    }

    /**
     * Canonical prefill `[Name]B5`: one sheet block followed by the merged coordinate, without
     * spaces. The sheet name is wrapped in one pair of quotes when it consists only of ASCII
     * digits, has leading or trailing whitespace, or already starts and ends with a quote, so
     * [parse] reads it back as a name.
     */
    fun format(sheetName: String, row: Int, col: Int): String {
        val numeric = sheetName.isNotEmpty() && sheetName.all { it in '0'..'9' }
        val quoted = sheetName.length >= 2 && sheetName.startsWith('"') && sheetName.endsWith('"')
        val name = if (numeric || sheetName.trim() != sheetName || quoted) "\"$sheetName\"" else sheetName
        return "[$name]${columnName(col)}${row + 1}"
    }

    /** A bare coordinate token: `B`, `5` or `B8`, with the layout swap as a fallback. */
    private fun parseBareToken(token: String): Coordinates? {
        parseBareLiteral(token)?.let { return it }
        val swapped = swapLetters(token)
        if (swapped == token) return null
        return parseBareLiteral(swapped)
    }

    private fun parseBareLiteral(token: String): Coordinates? {
        if (token.isEmpty()) return null
        var lettersEnd = 0
        while (lettersEnd < token.length && isAsciiLetter(token[lettersEnd])) lettersEnd++
        var digitsEnd = lettersEnd
        while (digitsEnd < token.length && token[digitsEnd] in '0'..'9') digitsEnd++
        if (digitsEnd != token.length) return null
        if (lettersEnd == 0) {
            val row = parseRow(token) ?: return null
            return Coordinates(row = row, col = null)
        }
        val column = parseColumnLiteral(token.substring(0, lettersEnd)) ?: return null
        if (lettersEnd == token.length) return Coordinates(row = null, col = column)
        val row = parseRow(token.substring(lettersEnd)) ?: return null
        return Coordinates(row = row, col = column)
    }

    private fun resolveSheet(raw: String, sheets: List<SheetModel>): SheetModel? {
        val token = raw.trim()
        if (token.isEmpty()) return null
        if (token.length >= 2 && token.startsWith('"') && token.endsWith('"')) {
            val name = token.substring(1, token.length - 1)
            if (name.isEmpty()) return null
            return findSheet(name, sheets)
        }
        if (token.all { it in '0'..'9' }) {
            val number = parseDigits(token) ?: return null
            if (number < 1 || number > sheets.size) return null
            return sheets[(number - 1).toInt()]
        }
        return findSheet(token, sheets)
    }

    /** Looks a sheet up by name, literally first and with the layout swap as a fallback. */
    private fun findSheet(name: String, sheets: List<SheetModel>): SheetModel? {
        sheets.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return it }
        val swapped = swapSheetName(name)
        if (swapped == name) return null
        return sheets.firstOrNull { it.name.equals(swapped, ignoreCase = true) }
    }

    /** Replaces each character by its counterpart on the other keyboard layout (letters only). */
    private fun swapLetters(text: String): String {
        val result = StringBuilder(text.length)
        for (c in text) {
            val partner = LAYOUT_SWAP[c.lowercaseChar()]
            result.append(
                if (partner == null) c
                else if (c.isUpperCase()) partner.uppercaseChar()
                else partner,
            )
        }
        return result.toString()
    }

    /** Layout swap for sheet names: sign-key pairs first, then the letter pairs. */
    private fun swapSheetName(text: String): String {
        val result = StringBuilder(text.length)
        for (c in text) {
            val sign = SIGN_SWAP[c]
            if (sign != null) {
                result.append(sign)
                continue
            }
            val partner = LAYOUT_SWAP[c.lowercaseChar()]
            result.append(
                if (partner == null) c
                else if (c.isUpperCase()) partner.uppercaseChar()
                else partner,
            )
        }
        return result.toString()
    }

    /** Zero-based column of an ASCII-letter token, or null when the token is not letters. */
    private fun parseColumnLiteral(token: String): Int? {
        if (token.isEmpty()) return null
        var value = 0L
        for (c in token) {
            val digit = when (c) {
                in 'A'..'Z' -> c - 'A' + 1
                in 'a'..'z' -> c - 'a' + 1
                else -> return null
            }
            value = minOf(NUMBER_CAP, value * 26 + digit)
        }
        return (value - 1).toInt()
    }

    /** Zero-based row of an ASCII-digit token; row `0` is a parse error, not a clamp. */
    private fun parseRow(token: String): Int? {
        val value = parseDigits(token) ?: return null
        if (value == 0L) return null
        return (value - 1).toInt()
    }

    /** Parses ASCII digits, saturating at [NUMBER_CAP]; null when the token holds anything else. */
    private fun parseDigits(token: String): Long? {
        if (token.isEmpty()) return null
        var value = 0L
        for (c in token) {
            if (c !in '0'..'9') return null
            value = minOf(NUMBER_CAP, value * 10 + (c - '0'))
        }
        return value
    }

    private fun isAsciiLetter(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z'
}
