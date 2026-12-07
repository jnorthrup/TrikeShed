package borg.trikeshed.forge.sheet

import kotlin.test.*

/**
 * `jsNumberString` is what a sheet cell shows (`workbookDisplay`), and its comment says it is JS `String(number)`. Each answer below is what
 * node (v23.2.0) printed for the same double (`String(x)`): plain digits from 1e-6 to 1e21, `e-7` and `e+21` beyond, no `.0`. The first form
 * of it wrote Kotlin's own `Double.toString` for anything not integral or at 1e15 and above (`5.0E-4`, `1.0E15`, `1.2345678901234568E17`).
 * A second measurement: 2,543 doubles (random mantissas over e-30 to e+30, integers to 22 digits, round numbers to 12 places) against node:
 * the one that differs is Double.MIN_VALUE (Java writes 4.9E-324, JS 5e-324), which `workbookDisplay`'s 10-place rounding never reaches.
 */
class JsNumberStringTest {
    private val node: List<Pair<Double, String>> = listOf(
        1.0 to "1",
        7.0 to "7",
        -7.0 to "-7",
        0.5 to "0.5",
        -0.5 to "-0.5",
        0.1 to "0.1",
        0.30000000000000004 to "0.30000000000000004",
        123.456 to "123.456",
        -12345.6789 to "-12345.6789",
        100.0 to "100",
        100000.0 to "100000",
        1000000.0 to "1000000",
        12345678.5 to "12345678.5",
        9999999.999 to "9999999.999",
        10000000.0 to "10000000",
        0.001 to "0.001",
        0.0005 to "0.0005",
        0.0001 to "0.0001",
        1.234e-05 to "0.00001234",
        1.0e-06 to "0.000001",
        9.99e-07 to "9.99e-7",
        1.0e-07 to "1e-7",
        1.5e-07 to "1.5e-7",
        1.0e-10 to "1e-10",
        1.23e-18 to "1.23e-18",
        1000000000000000.0 to "1000000000000000",
        1234567890123456.0 to "1234567890123456",
        1.0e+16 to "10000000000000000",
        1.2345678901234568e+17 to "123456789012345680",
        1.0e+20 to "100000000000000000000",
        1.0e+21 to "1e+21",
        1.5e+21 to "1.5e+21",
        1.0e+22 to "1e+22",
        1.2345e+25 to "1.2345e+25",
        1.0e+300 to "1e+300",
        1.7976931348623157e+308 to "1.7976931348623157e+308",
        9007199254740992.0 to "9007199254740992",
        9007199254740994.0 to "9007199254740994",
        4.35 to "4.35",
        30000000000.0 to "30000000000",
        0.7999999999999999 to "0.7999999999999999",
        0.3333333333333333 to "0.3333333333333333",
        0.6666666666666666 to "0.6666666666666666",
        -1.0e-07 to "-1e-7",
        -1.0e+21 to "-1e+21",
        -0.0005 to "-0.0005",
        2.5e-06 to "0.0000025",
        65536.0 to "65536",
    )

    @Test fun aNumberIsWrittenAsJavaScriptWritesIt() {
        assertEquals(emptyList(), node.mapNotNull { (value, js) -> jsNumberString(value).takeIf { it != js }?.let { "$value: node $js, here $it" } })
    }

    @Test fun theValuesWithNoDigitsToLayOutAreNamedAsJavaScriptNamesThem() {
        assertEquals(listOf("NaN", "Infinity", "-Infinity", "0", "0"), listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.0, -0.0).map(::jsNumberString))
    }

    @Test fun aSmallCellValueShowsAsDigitsInTheGrid() {
        val sheet = WorkbookSheet("s", "S", mutableListOf("A", "B"), mutableListOf(mutableListOf("1", "=A1/2000"), mutableListOf("12345678.5", "=A2*1")))
        assertEquals("0.0005", workbookDisplay(sheet, 0, 1))
        assertEquals("12345678.5", workbookDisplay(sheet, 1, 1))
    }
}
