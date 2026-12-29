package borg.trikeshed.host

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShellPipeTest {
    private suspend fun done(s: ShellSession, line: String): ShellOutcome.Done = s.line(line) as ShellOutcome.Done

    private val rows: String = (1..5000).joinToString("") { "row $it\n" }

    @Test
    fun aCommandThatHasEnoughEndsTheOneThatFeedsIt() = runTest {
        val s = ShellSession(files = mapOf("/f" to rows))
        assertEquals("row 1\n", done(s, "cat f | tee copy | head -n 1").out)
        val copied = done(s, "wc -l < copy").out.trim().toInt()
        assertTrue(copied in 1..999, "$copied rows went through")
        assertEquals("5000\n", done(s, "cat f | wc -l").out)
    }

    @Test
    fun whatALineWritesComesAsItIsWritten() = runTest {
        val s = ShellSession(files = mapOf("/f" to rows))
        val written = mutableListOf<String>()
        s.line("echo a; cat f | grep '1$' | head -n 2; cat nope", { written += it }, { written += "ERR:$it" })
        assertEquals(listOf("a\n", "row 1\n", "row 11\n", "ERR:cat: nope: no such file\n"), written)
    }

    @Test
    fun aRowIsWholeHoweverItWasWritten() = runTest {
        val s = ShellSession()
        assertEquals("     1\tab\n     2\tc", done(s, "printf 'ab\\nc' | tr -d x | cat -n").out)
    }

    @Test
    fun aCommandFindsItsOwnSession() = runTest {
        val s = ShellSession(files = mapOf("/a/f" to "in a\n", "/f" to "at the top\n"))
        assertEquals("in a\nat the top\n", done(s, "echo \$(cd /a; cat f); cd /a | cat f").out)
    }

    @Test
    fun anOptionNobodyKnowsIsRefused() = runTest {
        val s = ShellSession(files = mapOf("/f" to "b\na\n"))
        for (name in listOf("cat", "head", "tail", "wc", "grep", "sort", "uniq", "cut", "tr", "tee", "sed")) {
            val r = done(s, "$name -% f")
            assertEquals("" to "$name: unknown option -%\n", r.out to r.err)
            assertTrue(r.code != 0, name)
        }
    }

    @Test
    fun aPatternIsTheFilesItMatches() = runTest {
        val s = ShellSession(files = mapOf("/a1" to "", "/a2" to "", "/d/b" to "", "/.h" to ""))
        assertEquals("a1 a2 d/b a* z* x1 x2 3 2 1\n", done(s, "echo a? */b 'a*' z* x{1,2} {3..1}").out)
    }

    @Test
    fun theLongestMatchIsFoundWithoutSearchingForever() = runTest {
        val s = ShellSession(files = mapOf("/f" to "a".repeat(400) + "\n"))
        assertEquals("1\n", done(s, "grep -cE '(a|aa)*b' f; echo \$?").out.removePrefix("0\n"))
        assertEquals("abcd\n", done(s, "echo abcd | grep -oE 'a|ab|abcd'").out)
    }
}
