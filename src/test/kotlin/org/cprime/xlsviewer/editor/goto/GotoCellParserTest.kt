package org.cprime.xlsviewer.editor.goto

import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.FontModel
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.model.StyleTable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class GotoCellParserTest {

    private val book = listOf(
        sheet(0, "Sheet1", 100, 10),
        sheet(1, "Данные", 20, 5),
        sheet(2, "Small", 2, 2),
        sheet(3, "Same", 100, 10),
        sheet(4, "Hidden", 5, 5, hidden = true),
        sheet(5, "My Sheet", 10, 10),
    )

    @Test
    fun `parses full column and row on the current sheet`() {
        assertEquals(
            GotoTarget(0, 4, 1),
            GotoCellParser.parse("B5", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
    }

    @Test
    fun `column letters are case insensitive`() {
        assertEquals(
            GotoTarget(0, 4, 1),
            GotoCellParser.parse("b5", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
    }

    @Test
    fun `sheet block combines with full coordinates`() {
        assertEquals(
            GotoTarget(1, 6, 2),
            GotoCellParser.parse("[Данные]C7", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
    }

    @Test
    fun `single bare column keeps the current row`() {
        assertEquals(
            GotoTarget(0, 10, 1),
            GotoCellParser.parse("B", currentSheet = 0, currentRow = 10, currentCol = 5, sheets = book),
        )
    }

    @Test
    fun `a lone numeric block is a sheet position`() {
        // Sheet 5 is "Hidden" (5x5): the active cell (10, 5) does not fit, so A1 is used.
        assertEquals(
            GotoTarget(4, 0, 0),
            GotoCellParser.parse("[5]", currentSheet = 0, currentRow = 10, currentCol = 5, sheets = book),
        )
        // Sheet 1 is "Sheet1" (100x10): the active cell fits and is kept.
        assertEquals(
            GotoTarget(0, 10, 5),
            GotoCellParser.parse("[1]", currentSheet = 0, currentRow = 10, currentCol = 5, sheets = book),
        )
    }

    @Test
    fun `a lone out-of-range or empty sheet block is a parse error`() {
        assertNull(GotoCellParser.parse("[99]", currentSheet = 0, currentRow = 10, currentCol = 5, sheets = book))
        assertNull(GotoCellParser.parse("[]", currentSheet = 0, currentRow = 10, currentCol = 5, sheets = book))
        assertNull(GotoCellParser.parse("[ ]", currentSheet = 0, currentRow = 10, currentCol = 5, sheets = book))
    }

    @Test
    fun `bare column or row after a sheet block is positional`() {
        assertEquals(
            GotoTarget(1, 10, 2),
            GotoCellParser.parse("[Данные]C", currentSheet = 0, currentRow = 10, currentCol = 0, sheets = book),
        )
        assertEquals(
            GotoTarget(1, 6, 3),
            GotoCellParser.parse("[Данные]7", currentSheet = 0, currentRow = 0, currentCol = 3, sheets = book),
        )
    }

    @Test
    fun `sheet name is matched case-insensitively including Cyrillic`() {
        assertEquals(
            GotoTarget(1, 0, 0),
            GotoCellParser.parse("[данные]A1", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
        assertEquals(
            GotoTarget(5, 0, 0),
            GotoCellParser.parse("[my sheet]A1", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
    }

    @Test
    fun `sheet number is one-based and includes hidden sheets`() {
        assertEquals(
            GotoTarget(1, 0, 0),
            GotoCellParser.parse("[2]A1", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
        assertEquals(
            GotoTarget(4, 0, 0),
            GotoCellParser.parse("[5]A1", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
    }

    @Test
    fun `hidden sheets are reachable by name`() {
        assertEquals(
            GotoTarget(4, 0, 0),
            GotoCellParser.parse("[Hidden]A1", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
    }

    @Test
    fun `quoted sheet name is never treated as a number`() {
        assertNull(
            GotoCellParser.parse("[\"3\"]A1", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
            "there is no sheet named 3, and the numeric fallback must not apply",
        )
        val withNumericName = book + sheet(6, "3", 10, 10)
        assertEquals(
            GotoTarget(6, 0, 0),
            GotoCellParser.parse("[\"3\"]A1", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = withNumericName),
        )
        assertEquals(
            GotoTarget(2, 0, 0),
            GotoCellParser.parse("[3]A1", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = withNumericName),
            "an unquoted number is a sheet position, not the name",
        )
    }

    @Test
    fun `quoted sheet name keeps spaces literally`() {
        assertEquals(
            GotoTarget(5, 0, 0),
            GotoCellParser.parse("[\"My Sheet\"]A1", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
    }

    @Test
    fun `unknown or out-of-range sheets return null`() {
        assertNull(GotoCellParser.parse("[0]A1", 0, 0, 0, book))
        assertNull(GotoCellParser.parse("[99]A1", 0, 0, 0, book))
        assertNull(GotoCellParser.parse("[NoSuch]A1", 0, 0, 0, book))
        assertNull(GotoCellParser.parse("[]A1", 0, 0, 0, book))
        assertNull(GotoCellParser.parse("[\"\"]A1", 0, 0, 0, book))
        assertNull(GotoCellParser.parse("[\" \"]A1", 0, 0, 0, book))
    }

    @Test
    fun `clamps an oversized row, column and huge number`() {
        assertEquals(GotoTarget(0, 99, 9), GotoCellParser.parse("K200", 0, 0, 0, book))
        assertEquals(GotoTarget(0, 0, 9), GotoCellParser.parse("AAAAA1", 0, 0, 0, book))
        assertEquals(
            GotoTarget(0, 99, 0),
            GotoCellParser.parse("A99999999999999999999", 0, 0, 0, book),
        )
    }

    @Test
    fun `clamps an inherited coordinate on a smaller sheet`() {
        assertEquals(
            GotoTarget(2, 1, 1),
            GotoCellParser.parse("[Small]B", 0, 50, 50, book),
        )
        assertEquals(
            GotoTarget(2, 1, 1),
            GotoCellParser.parse("[Small]2", 0, 50, 50, book),
        )
    }

    @Test
    fun `row zero is a parse error`() {
        assertNull(GotoCellParser.parse("A0", 0, 0, 0, book))
        assertNull(GotoCellParser.parse("[0]", 0, 0, 0, book))
    }

    @Test
    fun `sheet-only query keeps the active cell when it fits and falls back to A1 otherwise`() {
        assertEquals(GotoTarget(3, 4, 1), GotoCellParser.parse("[Same]", 0, 4, 1, book))
        assertEquals(GotoTarget(2, 0, 0), GotoCellParser.parse("[Small]", 0, 4, 1, book))
        assertEquals(GotoTarget(3, 99, 9), GotoCellParser.parse("[Same]", 0, 99, 9, book))
        assertEquals(GotoTarget(2, 0, 0), GotoCellParser.parse("[Small]", 0, 1, 2, book))
    }

    @Test
    fun `sheet-only query falls back to A1 instead of clamping to the last cell`() {
        assertEquals(GotoTarget(2, 0, 0), GotoCellParser.parse("[Small]", 0, 5, 5, book))
        assertEquals(GotoTarget(2, 0, 0), GotoCellParser.parse("[Small]", 0, 0, 2, book))
    }

    @Test
    fun `malformed input returns null`() {
        val invalid = listOf(
            "[Данные][5][B]",
            "[A][B]",
            "[A][5][B]",
            "[]",
            "[ ]",
            "[A",
            "[A B]",
            "[Данные]xyz!",
            "[Данные][A][5]extra",
            "[Данные",
            "",
            "   ",
        )
        for (query in invalid) {
            assertNull(
                GotoCellParser.parse(query, 0, 0, 0, book),
                "expected null for query '$query'",
            )
        }
    }

    @Test
    fun `doubled square brackets are a parse error`() {
        assertNull(GotoCellParser.parse("[[Sheet1]][B][5]", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book))
        assertNull(GotoCellParser.parse("[[Sheet1]]", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book))
    }

    @Test
    fun `whitespace around and inside brackets is allowed`() {
        assertEquals(
            GotoTarget(1, 4, 0),
            GotoCellParser.parse("[ Данные ]A5", 0, 0, 0, book),
        )
        assertEquals(
            GotoTarget(1, 4, 0),
            GotoCellParser.parse("[ Данные ] A5", 0, 0, 0, book),
        )
        assertEquals(
            GotoTarget(0, 4, 1),
            GotoCellParser.parse("  B5  ", 0, 0, 0, book),
        )
    }

    @Test
    fun `format produces canonical addressing`() {
        assertEquals("[Sheet1]B5", GotoCellParser.format("Sheet1", 4, 1))
        assertEquals("[My Sheet]A1", GotoCellParser.format("My Sheet", 0, 0))
        assertEquals("[\"3\"]A1", GotoCellParser.format("3", 0, 0))
    }

    @Test
    fun `format quotes edge spaces and names that already start and end with a quote`() {
        assertEquals("[\" 3 \"]A1", GotoCellParser.format(" 3 ", 0, 0))
        assertEquals("[\"\"Quoted\"\"]A1", GotoCellParser.format("\"Quoted\"", 0, 0))
    }

    @Test
    fun `format round-trips through parse on the current sheet and on another sheet`() {
        val sheets = listOf(
            sheet(0, "Main", 100, 10),
            sheet(1, "3", 100, 10),
            sheet(2, "My Sheet", 100, 10),
            sheet(3, "\"Quoted\"", 100, 10),
            sheet(4, " 3 ", 100, 10),
        )
        assertEquals(
            GotoTarget(0, 4, 1),
            GotoCellParser.parse(GotoCellParser.format("Main", 4, 1), 0, 0, 0, sheets),
        )
        assertEquals(
            GotoTarget(1, 6, 2),
            GotoCellParser.parse(GotoCellParser.format("3", 6, 2), 0, 0, 0, sheets),
        )
        assertEquals(
            GotoTarget(2, 7, 3),
            GotoCellParser.parse(GotoCellParser.format("My Sheet", 7, 3), 0, 0, 0, sheets),
        )
        assertEquals(
            GotoTarget(3, 8, 4),
            GotoCellParser.parse(GotoCellParser.format("\"Quoted\"", 8, 4), 0, 0, 0, sheets),
        )
        assertEquals(
            GotoTarget(4, 9, 5),
            GotoCellParser.parse(GotoCellParser.format(" 3 ", 9, 5), 0, 0, 0, sheets),
        )
    }

    @Test
    fun `format emits canonical single-bracket addresses for round-trip`() {
        assertEquals("[Имя]B5", GotoCellParser.format("Имя", 4, 1))
        assertEquals("[\"6\"]B5", GotoCellParser.format("6", 4, 1))
        assertEquals("[My Sheet]B5", GotoCellParser.format("My Sheet", 4, 1))
        val sheets = listOf(
            sheet(0, "Имя", 100, 10),
            sheet(1, "6", 100, 10),
            sheet(2, "My Sheet", 100, 10),
        )
        assertEquals(
            GotoTarget(0, 4, 1),
            GotoCellParser.parse(GotoCellParser.format("Имя", 4, 1), 0, 0, 0, sheets),
        )
        assertEquals(
            GotoTarget(1, 4, 1),
            GotoCellParser.parse(GotoCellParser.format("6", 4, 1), 0, 0, 0, sheets),
        )
        assertEquals(
            GotoTarget(2, 4, 1),
            GotoCellParser.parse(GotoCellParser.format("My Sheet", 4, 1), 0, 0, 0, sheets),
        )
    }

    @Test
    fun `bare row token keeps the current column`() {
        assertEquals(
            GotoTarget(0, 4, 5),
            GotoCellParser.parse("5", currentSheet = 0, currentRow = 10, currentCol = 5, sheets = book),
        )
    }

    @Test
    fun `bare column token keeps the current row`() {
        assertEquals(
            GotoTarget(0, 10, 2),
            GotoCellParser.parse("C", currentSheet = 0, currentRow = 10, currentCol = 5, sheets = book),
        )
    }

    @Test
    fun `merged bare token resolves column and row`() {
        assertEquals(
            GotoTarget(0, 7, 1),
            GotoCellParser.parse("B8", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
        assertEquals(
            GotoTarget(0, 7, 1),
            GotoCellParser.parse("b8", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
        val wide = book + sheet(6, "Wide", 100, 40)
        assertEquals(
            GotoTarget(6, 11, 27),
            GotoCellParser.parse("AB12", currentSheet = 6, currentRow = 0, currentCol = 0, sheets = wide),
        )
    }

    @Test
    fun `legacy two-block coordinate form is rejected`() {
        assertNull(
            GotoCellParser.parse("[B][8]", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
    }

    @Test
    fun `a sheet named like a column letter wins over the coordinate reading`() {
        val withB = book + sheet(6, "B", 6, 10)
        assertEquals(
            GotoTarget(6, 4, 2),
            GotoCellParser.parse("[B]5", currentSheet = 0, currentRow = 0, currentCol = 2, sheets = withB),
            "a block whose content resolves is always the sheet; `5` is the bare row",
        )
        assertNull(
            GotoCellParser.parse("[B]5", currentSheet = 0, currentRow = 0, currentCol = 2, sheets = book),
            "without a sheet named B the block is unresolved",
        )
    }

    @Test
    fun `bare coordinate token after a sheet block`() {
        assertEquals(
            GotoTarget(1, 10, 2),
            GotoCellParser.parse("[Данные]C", currentSheet = 0, currentRow = 10, currentCol = 0, sheets = book),
        )
        assertEquals(
            GotoTarget(1, 6, 3),
            GotoCellParser.parse("[Данные]7", currentSheet = 0, currentRow = 0, currentCol = 3, sheets = book),
        )
        assertEquals(
            GotoTarget(1, 7, 1),
            GotoCellParser.parse("[Данные]B8", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
    }

    @Test
    fun `numeric sheet block combines with a bare token`() {
        assertEquals(
            GotoTarget(4, 3, 1),
            GotoCellParser.parse("[5]B", currentSheet = 0, currentRow = 3, currentCol = 0, sheets = book),
        )
    }

    @Test
    fun `mixed coordinate forms and spaces inside the token are rejected`() {
        val invalid = listOf(
            "B[8]",
            "[B]8",
            "B8[8]",
            "[B]8[8]",
            "B [8]",
            "B 8",
            "[B] 8",
            "B8[5]",
        )
        for (query in invalid) {
            assertNull(
                GotoCellParser.parse(query, 0, 0, 0, book),
                "expected null for query '$query'",
            )
        }
    }

    @Test
    fun `layout fallback finds a sheet name typed in the wrong layout`() {
        val withReport = book + sheet(6, "Отчет", 10, 10)
        assertEquals(
            GotoTarget(6, 4, 1),
            GotoCellParser.parse("[jnxtn]", currentSheet = 0, currentRow = 4, currentCol = 1, sheets = withReport),
        )
        assertEquals(
            GotoTarget(6, 4, 1),
            GotoCellParser.parse("[\"jnxtn\"]", currentSheet = 0, currentRow = 4, currentCol = 1, sheets = withReport),
        )
        assertEquals(
            GotoTarget(6, 2, 3),
            GotoCellParser.parse("[jnxtn]D3", currentSheet = 0, currentRow = 4, currentCol = 1, sheets = withReport),
        )
    }

    @Test
    fun `layout fallback maps bare-token column letters and preserves digits and row inheritance`() {
        val wide = book + sheet(6, "Wide", 100, 40)
        assertEquals(
            GotoTarget(6, 5, 16),
            GotoCellParser.parse("\u0439", currentSheet = 6, currentRow = 5, currentCol = 3, sheets = wide),
            "Cyrillic й swaps to q",
        )
        assertEquals(
            GotoTarget(0, 4, 2),
            GotoCellParser.parse("\u04215", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
            "Cyrillic С swaps to C, digit 5 stays",
        )
        assertNull(
            GotoCellParser.parse("[\u0439]", currentSheet = 6, currentRow = 5, currentCol = 3, sheets = wide),
            "a block is always a sheet selector; there is no sheet named q",
        )
    }

    @Test
    fun `literal sheet name wins over the layout-swapped match`() {
        val sheets = listOf(
            sheet(0, "q", 10, 10),
            sheet(1, "\u0439", 10, 10),
        )
        assertEquals(
            GotoTarget(1, 2, 1),
            GotoCellParser.parse("[\u0439]", 0, 2, 1, sheets),
            "the literal sheet й must win over its swapped match q",
        )
        assertEquals(
            GotoTarget(0, 2, 1),
            GotoCellParser.parse("[q]", 0, 2, 1, sheets),
        )
    }

    @Test
    fun `sign key pairs map to Cyrillic sheet names in both shifts`() {
        // ] -> ъ has no standalone query: the only form is [], whose empty content is rejected
        // before resolveSheet; inside a longer wrong-layout block the pair works (e.g. [c]tcnm]).
        val pairs = listOf(
            '`' to "ё",
            '~' to "Ё",
            '[' to "х",
            '{' to "Х",
            '}' to "Ъ",
            ';' to "ж",
            ':' to "Ж",
            '\'' to "э",
            '"' to "Э",
            ',' to "б",
            '<' to "Б",
            '.' to "ю",
            '>' to "Ю",
        )
        for ((key, letter) in pairs) {
            val sheets = listOf(sheet(0, letter, 10, 10))
            assertEquals(
                GotoTarget(0, 0, 0),
                GotoCellParser.parse("[$key]", 0, 0, 0, sheets),
                "key '$key' must match the sheet named '$letter'",
            )
        }
    }

    @Test
    fun `sign key pairs work in reverse from Cyrillic to the key character`() {
        val pairs = listOf(
            "ё" to "`",
            "Ё" to "~",
            "х" to "[",
            "Х" to "{",
            "ъ" to "]",
            "Ъ" to "}",
            "ж" to ";",
            "Ж" to ":",
            "э" to "'",
            "Э" to "\"",
            "б" to ",",
            "Б" to "<",
            "ю" to ".",
            "Ю" to ">",
        )
        for ((letter, key) in pairs) {
            val sheets = listOf(sheet(0, key, 10, 10))
            assertEquals(
                GotoTarget(0, 0, 0),
                GotoCellParser.parse("[$letter]", 0, 0, 0, sheets),
                "letter '$letter' must match the sheet named '$key'",
            )
        }
    }

    @Test
    fun `sign keys mix with letter pairs in one sheet name`() {
        val withBudget = book + sheet(6, "Бюджет", 10, 10)
        assertEquals(
            GotoTarget(6, 0, 0),
            GotoCellParser.parse("[<.l;tn]", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = withBudget),
        )
        assertEquals(
            GotoTarget(6, 0, 0),
            GotoCellParser.parse("[\"<.l;tn\"]", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = withBudget),
        )
        assertEquals(
            GotoTarget(6, 6, 2),
            GotoCellParser.parse("[<.l;tn]C7", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = withBudget),
        )
    }

    @Test
    fun `literal sheet name wins over a sign-key swap`() {
        val brackets = listOf(sheet(0, "[", 10, 10), sheet(1, "х", 10, 10))
        assertEquals(GotoTarget(0, 0, 0), GotoCellParser.parse("[[]", 0, 0, 0, brackets))
        assertEquals(GotoTarget(1, 0, 0), GotoCellParser.parse("[х]", 0, 0, 0, brackets))
        val tilde = listOf(sheet(0, "~", 10, 10), sheet(1, "Ё", 10, 10))
        assertEquals(GotoTarget(0, 0, 0), GotoCellParser.parse("[~]", 0, 0, 0, tilde))
        val quotes = listOf(sheet(0, "\"", 10, 10), sheet(1, "Э", 10, 10))
        assertEquals(
            GotoTarget(0, 0, 0),
            GotoCellParser.parse("[\"]", 0, 0, 0, quotes),
            "a single quote is not a quote pair and matches the sheet named \" literally",
        )
    }

    @Test
    fun `quote syntax is stripped before the sign swap`() {
        val quoteOnly = listOf(sheet(0, "\"", 10, 10))
        assertEquals(GotoTarget(0, 0, 0), GotoCellParser.parse("[\"Э\"]", 0, 0, 0, quoteOnly))
        val both = listOf(sheet(0, "Э", 10, 10), sheet(1, "\"", 10, 10))
        assertEquals(
            GotoTarget(0, 0, 0),
            GotoCellParser.parse("[\"Э\"]", 0, 0, 0, both),
            "the literal sheet Э wins over the swapped quote",
        )
        val withBudget = listOf(sheet(0, "Бюджет", 10, 10))
        assertEquals(GotoTarget(0, 0, 0), GotoCellParser.parse("[\"<.l;tn\"]", 0, 0, 0, withBudget))
        // An unquoted `"` is an ordinary character: the swap maps it to `Э` (digits stay unchanged).
        val digits = listOf(sheet(0, "5Э6", 10, 10))
        assertEquals(GotoTarget(0, 0, 0), GotoCellParser.parse("[5\"6]", 0, 0, 0, digits))
        assertEquals(GotoTarget(0, 0, 0), GotoCellParser.parse("[\"5\"6\"]", 0, 0, 0, digits))
    }

    @Test
    fun `sign characters never act as a column or a bare token`() {
        val invalid = listOf(",", ";", ".", "[", "\"", "х5", ",5")
        for (query in invalid) {
            assertNull(
                GotoCellParser.parse(query, 0, 0, 0, book),
                "expected null for query '$query'",
            )
        }
        val wide = book + sheet(6, "Wide", 100, 40)
        assertEquals(
            GotoTarget(6, 5, 16),
            GotoCellParser.parse("й", currentSheet = 6, currentRow = 5, currentCol = 3, sheets = wide),
        )
        assertEquals(
            GotoTarget(0, 4, 2),
            GotoCellParser.parse("С5", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book),
        )
    }

    @Test
    fun `removed block coordinate forms are rejected`() {
        val invalid = listOf(
            "[B][8]",
            "[A][5]",
            "[B]",
            "[C]",
            "[5][B]",
            "[B][5]",
            "[Данные][7]",
            "[Данные][C]",
            "[Данные][5]",
            "[Данные][A][5]",
            "[NoSuch]",
            "[NoSuch]A1",
            "[House][B]",
            "[й]",
            "B[8]",
        )
        for (query in invalid) {
            assertNull(
                GotoCellParser.parse(query, 0, 0, 0, book),
                "expected null for query '$query'",
            )
        }
    }

    @Test
    fun `wrong-layout name containing a sign-bracket character resolves as the whole block`() {
        val withEat = book + sheet(6, "съесть", 10, 10)
        assertEquals(
            GotoTarget(6, 0, 0),
            GotoCellParser.parse("[c]tcnm]", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = withEat),
        )
        assertEquals(
            GotoTarget(6, 4, 1),
            GotoCellParser.parse("[c]tcnm]B5", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = withEat),
        )
    }

    @Test
    fun `quoted wrong layout name resolves as the whole block`() {
        val withEat = book + sheet(6, "съесть", 10, 10)
        assertEquals(
            GotoTarget(6, 0, 0),
            GotoCellParser.parse("[\"c]tcnm\"]", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = withEat),
        )
    }

    @Test
    fun `the block ends at the last bracket and a wrong-layout name wins over a shorter literal prefix`() {
        val withBoth = book + sheet(6, "съесть", 10, 10) + sheet(7, "c", 10, 10)
        assertEquals(
            GotoTarget(7, 0, 0),
            GotoCellParser.parse("[c]", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = withBoth),
        )
        assertEquals(
            GotoTarget(6, 0, 0),
            GotoCellParser.parse("[c]tcnm]", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = withBoth),
            "the block runs to the last ], so its content is `c]tcnm`, which swaps to the sheet съесть",
        )
    }

    @Test
    fun `unresolvable block content with stray brackets returns null`() {
        assertNull(GotoCellParser.parse("[zz]qq]", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book))
    }

    @Test
    fun `trailing brackets after an empty block do not make it valid`() {
        assertNull(GotoCellParser.parse("[]x]", currentSheet = 0, currentRow = 0, currentCol = 0, sheets = book))
    }

    private fun sheet(
        index: Int,
        name: String,
        rows: Int,
        cols: Int,
        hidden: Boolean = false,
    ): SheetModel = SheetModel(
        index = index,
        name = name,
        hidden = hidden,
        tabColor = null,
        rowCount = rows,
        colCount = cols,
        rows = arrayOfNulls(rows),
        rowHeights = FloatArray(rows) { 17f },
        colWidths = FloatArray(cols) { 64f },
        hiddenRows = BooleanArray(rows),
        hiddenCols = BooleanArray(cols),
        merged = emptyList(),
        freezeRows = 0,
        freezeCols = 0,
        showGridlines = true,
        rtl = false,
        styles = StyleTable(emptyMap(), CellStyleModel(0, FontModel("Arial", 10f))),
        usedRows = 0,
        usedCols = 0,
    )
}
