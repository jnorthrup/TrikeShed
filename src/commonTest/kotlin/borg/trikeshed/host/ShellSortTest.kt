package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals

class ShellSortTest {
    private fun done(s: ShellSession, line: String): ShellOutcome.Done = s.line(line) as ShellOutcome.Done

    @Test
    fun sortsLinesAndFlags() {
        val s = ShellSession()
        done(s, "printf 'b\\na\\nc\\n' > f")
        assertEquals("a\nb\nc\n", done(s, "sort f").out)
        assertEquals("c\nb\na\n", done(s, "sort -r f").out)
        assertEquals("a\nb\nc\n", done(s, "sort < f").out) // stdin, through the redirect
    }

    @Test
    fun numericIsNotLexical() {
        val s = ShellSession()
        done(s, "printf '10\\n9\\n100\\n' > n")
        assertEquals("10\n100\n9\n", done(s, "sort n").out)
        assertEquals("9\n10\n100\n", done(s, "sort -n n").out)
    }

    @Test
    fun uniqueDropsRepeats() {
        val s = ShellSession()
        done(s, "printf 'b\\na\\nb\\n' > d")
        assertEquals("a\nb\n", done(s, "sort -u d").out)
    }
}
