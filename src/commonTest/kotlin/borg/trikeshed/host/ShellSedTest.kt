package borg.trikeshed.host

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ShellSedTest {
    private suspend fun done(s: ShellSession, line: String): ShellOutcome.Done = s.line(line) as ShellOutcome.Done

    @Test
    fun substitutesTheFirstMatchOrEveryOne() = runTest {
        val s = ShellSession()
        done(s, "printf 'a-b-c\\nx-y\\n' > f")
        assertEquals("a_b-c\nx_y\n", done(s, "sed 's/-/_/' f").out)
        assertEquals("a_b_c\nx_y\n", done(s, "sed 's/-/_/g' f").out)
        assertEquals("a-b-c\nx-y\n", done(s, "sed 's/z/Z/g' f").out)
        assertEquals("-----\n---\n", done(s, "sed 's/[a-z]/-/g' f").out)
    }

    @Test
    fun theDelimiterCanDifferAndBeEscaped() = runTest {
        val s = ShellSession()
        done(s, "printf '/a/b\\n' > g")
        assertEquals(":a:b\n", done(s, "sed 's|/|:|g' g").out)
        assertEquals(":a/b\n", done(s, "sed 's/\\//:/' g").out)
    }

    @Test
    fun groupsAreTheRegexOnes() = runTest {
        val s = ShellSession()
        done(s, "printf 'key=value\\n' > h")
        assertEquals("value:key\n", done(s, "sed 's/\\(.*\\)=\\(.*\\)/\\2:\\1/' h").out)
    }

    @Test
    fun whatIsNoScriptIsRefusedBeforeItRuns() = runTest {
        val outcome = done(ShellSession(), "echo a | sed 'p;k'")
        assertEquals(1, outcome.code)
        assertEquals("" to "sed: unknown command: `k'\n", outcome.out to outcome.err)
    }
}
