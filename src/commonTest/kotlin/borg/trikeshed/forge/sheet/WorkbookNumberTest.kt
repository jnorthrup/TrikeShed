package borg.trikeshed.forge.sheet

import kotlin.test.*

/**
 * A text in a cell is a number where JavaScript's `Number(text)` says it is one and finite (each answer below is what node v23.2.0 printed:
 * null where it is NaN or an infinity). Java's `toDouble`, which the first reader used, also took `5d`, `1F`, `0x1p3`, `NaN`, `Infinity` and
 * `1e999` (so a cell that said `5d` was the number 5 in a sum, and a cell that said `Infinity` made the sum Infinity) and refused `0x10`,
 * `0b11` and a number between non-breaking spaces. 64 of the 66 texts tried agreed with node after the change; the two that do not are the
 * blank texts, which a formula reads as 0 and COUNT does not count, by the rule of the workbook.
 */
class WorkbookNumberTest {
    private val node: List<Pair<String, Double?>> = listOf(
        "12" to 12.0,
        " 12 " to 12.0,
        "\t12\n" to 12.0,
        "+5" to 5.0,
        "-5" to -5.0,
        "--5" to null,
        "5." to 5.0,
        ".5" to 0.5,
        "+.5" to 0.5,
        "-.5" to -0.5,
        "." to null,
        "5e3" to 5000.0,
        "5E3" to 5000.0,
        "5e+3" to 5000.0,
        "5e-3" to 0.005,
        "5e" to null,
        "e5" to null,
        ".e5" to null,
        "1d" to null,
        "5d" to null,
        "10D" to null,
        "1f" to null,
        "7F" to null,
        "2F" to null,
        "0x10" to 16.0,
        "0X1F" to 31.0,
        "0x" to null,
        "0xZZ" to null,
        "0b11" to 3.0,
        "0o17" to 15.0,
        "1_000" to null,
        "1,000" to null,
        "NaN" to null,
        "nan" to null,
        "Infinity" to null,
        "-Infinity" to null,
        "+Infinity" to null,
        "infinity" to null,
        "INF" to null,
        "1e999" to null,
        "-1e999" to null,
        "1e-999" to 0.0,
        "\u0663" to null,
        "\uff11\uff12" to null,
        "0x1p3" to null,
        "1.5.2" to null,
        "12abc" to null,
        "abc" to null,
        "true" to null,
        "false" to null,
        "null" to null,
        "undefined" to null,
        "0.0000001" to 1.0e-07,
        "00012" to 12.0,
        "1e3 " to 1000.0,
        "\u00a012\u00a0" to 12.0,
        "\ufeff12" to 12.0,
        "12\u2028" to 12.0,
        "5%" to null,
        "\$5" to null,
        "5 6" to null,
        "1e1000000" to null,
        "0.1e1" to 1.0,
        "\u22125" to null,
    )

    @Test fun aTextIsANumberWhereJavaScriptSaysItIs() {
        assertEquals(emptyList(), node.mapNotNull { (text, js) ->
            val got = runCatching { workbookNumber(text) }.getOrNull()
            if (got != js) "'$text': node $js, here ${got ?: "refused"}" else null
        })
    }

    @Test fun aSumAndACountTakeTheNumbersAndLeaveTheRestOfTheTexts() {
        val numbers = node.filter { it.second != null }
        assertEquals(numbers.size, workbookFunction("COUNT", numbers.map { it.first }))
        assertEquals(numbers.sumOf { it.second!! }, workbookFunction("SUM", node.map { it.first }) as Double)
        assertEquals(7.0, workbookFunction("SUM", listOf("5d", "7", "NaN", "Infinity", "")))
        assertEquals(1, workbookFunction("COUNT", listOf("5d", "7", "NaN", "Infinity", "", "  ")))
    }

    @Test fun aBlankTextIsZeroInAFormulaAndNotCounted() {
        assertEquals(0.0, workbookNumber(""))
        assertEquals(0.0, workbookNumber("   "))
        assertEquals(0, workbookFunction("COUNT", listOf("", "   ")))
    }
}
