package borg.trikeshed.host

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ShellTextTest {
    private suspend fun done(s: ShellSession, line: String): ShellOutcome.Done = s.line(line) as ShellOutcome.Done

    @Test
    fun uniqFoldsAdjacentRepeats() = runTest {
        val s = ShellSession()
        done(s, "printf 'a\\na\\nb\\n' > f")
        assertEquals("a\nb\n", done(s, "uniq f").out)
        assertEquals("      2 a\n      1 b\n", done(s, "uniq -c f").out)
        assertEquals("a\n", done(s, "uniq -d f").out)
        assertEquals("a\n", done(s, "uniq -d < f").out)
    }

    @Test
    fun trMapsAndDeletes() = runTest {
        val s = ShellSession()
        done(s, "printf 'hello\\n' > f")
        assertEquals("HELLO\n", done(s, "tr a-z A-Z < f").out)
        assertEquals("he11o\n", done(s, "tr l 1 < f").out)
        assertEquals("hxxxo\n", done(s, "tr el x < f").out) // a shorter target repeats its last
        assertEquals("heo\n", done(s, "tr -d l < f").out)
    }

    @Test
    fun trWithoutSetsIsAUsageError() = runTest {
        val outcome = done(ShellSession(), "tr")
        assertEquals(1, outcome.code)
        assertEquals("tr: needs two sets\n", outcome.err)
    }
}
