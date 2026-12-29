package borg.trikeshed.host

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ShellCutTest {
    private suspend fun done(s: ShellSession, line: String): ShellOutcome.Done = s.line(line) as ShellOutcome.Done

    @Test
    fun cutKeepsTheListedFields() = runTest {
        val s = ShellSession()
        done(s, "printf 'a:b:c\\nd:e:f\\n' > f")
        assertEquals("a:c\nd:f\n", done(s, "cut -d: -f1,3 f").out)
        assertEquals("b\ne\n", done(s, "cut -d: -f2 f").out)
        assertEquals("b:c\ne:f\n", done(s, "cut -d: -f2- f").out)
        assertEquals("a:b:c\nd:e:f\n", done(s, "cut -d: -f1-3 f").out)
    }

    @Test
    fun cutKeepsTheListedCharsAndDefaultsToTab() = runTest {
        val s = ShellSession()
        done(s, "printf 'hello\\n' > g")
        assertEquals("hl\n", done(s, "cut -c1,3 g").out)
        assertEquals("el\n", done(s, "cut -c2-3 g").out)
        done(s, "printf 'a\\tb\\n' > h")
        assertEquals("b\n", done(s, "cut -f2 h").out)
        assertEquals(1, done(s, "cut h").code)
        assertEquals("cut: needs -f or -c\n", done(s, "cut h").err)
    }

    @Test
    fun teeWritesAndKeepsTheStream() = runTest {
        val s = ShellSession()
        done(s, "printf 'one\\n' > src")
        assertEquals("one\n", done(s, "tee copy < src").out)
        assertEquals("one\n", done(s, "cat copy").out)
        assertEquals("two\n", done(s, "printf 'two\\n' | tee copy").out)
        assertEquals("two\n", done(s, "cat copy").out)
        done(s, "tee -a copy < src")
        assertEquals("two\none\n", done(s, "cat copy").out)
    }
}
