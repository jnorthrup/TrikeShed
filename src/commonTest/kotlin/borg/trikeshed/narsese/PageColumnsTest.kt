package borg.trikeshed.narsese

import kotlin.test.*

/** A page is read column by column, and a page whose words lie absurdly far apart is read as one column and costs no memory. */
class PageColumnsTest {
    /** [lines] lines of [per] words each, in the x range from [x]; every word 40 wide and 10 tall, 5 apart, lines 14 apart from [top]. */
    private fun block(label: String, x: Double, lines: Int, per: Int, top: Double = 0.0): List<PageColumns.Word> =
        (0 until lines).flatMap { l -> (0 until per).map { w -> PageColumns.Word(x + w * 45.0, top + l * 14.0, x + w * 45.0 + 40.0, top + l * 14.0 + 10.0, "$label$l.$w") } }

    @Test fun twoColumnsAreReadOneAfterTheOtherAndAHeaderCutsThePage() {
        val left = block("L", 50.0, 8, 4)
        val right = block("R", 400.0, 8, 4)
        assertEquals(1, PageColumns.gutters(left + right).size)
        val expected = (0 until 8).joinToString("\n") { l -> (0 until 4).joinToString(" ") { "L$l.$it" } } + "\n" +
            (0 until 8).joinToString("\n") { l -> (0 until 4).joinToString(" ") { "R$l.$it" } } + "\n"
        assertEquals(expected.trimEnd('\n'), PageColumns.read((right + left).shuffled(kotlin.random.Random(3))).trimEnd('\n'))
        val header = PageColumns.Word(50.0, -30.0, 540.0, -20.0, "HEADER")
        val read = PageColumns.read(left + right + header)
        assertTrue(read.startsWith("HEADER\n"), read)
        assertTrue(read.indexOf("L0.0") < read.indexOf("R0.0") && read.indexOf("L7.3") < read.indexOf("R0.0"), read)
    }

    @Test fun aPageWithNoGutterIsOneColumn() {
        val one = block("W", 50.0, 6, 9)
        assertEquals(emptyList(), PageColumns.gutters(one))
        assertEquals((0 until 6).joinToString("\n") { l -> (0 until 9).joinToString(" ") { "W$l.$it" } }, PageColumns.read(one))
    }

    @Test fun aWordFarOutsideAnyPageIsNotAnAllocation() {
        val page = block("W", 50.0, 6, 9)
        for (far in listOf(2.0e9, 1.0e12, Double.POSITIVE_INFINITY, Double.NaN)) {
            assertEquals(emptyList(), PageColumns.gutters(page + PageColumns.Word(0.0, 0.0, far, 10.0, "far")), "x1 = $far")
        }
    }
}
