package borg.trikeshed.host

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShellSessionTest {
    private suspend fun done(s: ShellSession, line: String): ShellOutcome.Done {
        val outcome = s.line(line)
        return outcome as? ShellOutcome.Done ?: error("not done: $outcome")
    }

    @Test
    fun builtinsRun() = runTest {
        val s = ShellSession()
        assertEquals("hi\n", done(s, "echo hi").out)
        assertEquals("hi", done(s, "echo -n hi").out)
        assertEquals(0, done(s, "true").code)
        assertEquals(1, done(s, "false").code)
        assertEquals("/\n", done(s, "pwd").out)
    }

    @Test
    fun cdIsVirtual() = runTest {
        val s = ShellSession()
        done(s, "cd /a/b")
        assertEquals("/a/b", s.cwd)
        done(s, "cd c")
        assertEquals("/a/b/c", s.cwd)
        done(s, "cd ../..")
        assertEquals("/a", s.cwd)
        done(s, "cd")
        assertEquals("/", s.cwd)
    }

    @Test
    fun variablesExpand() = runTest {
        val s = ShellSession()
        done(s, "export X=1")
        assertEquals("1\n", done(s, "echo \$X").out)
        assertEquals("\n", done(s, "echo \$missing").out)
        assertEquals("d\n", done(s, "echo \${x:-d}").out)
        assertEquals("1\n", done(s, "echo \${X:-d}").out)
        done(s, "unset X")
        assertEquals("\n", done(s, "echo \$X").out)
    }

    @Test
    fun statusIsTheLastCode() = runTest {
        val s = ShellSession()
        assertEquals("1\n", done(s, "false; echo \$?").out)
        val and = done(s, "false && echo no")
        assertEquals(1, and.code)
        assertEquals("", and.out)
        assertEquals("yes\n", done(s, "false || echo yes").out)
    }

    @Test
    fun whatTheSessionCannotDecideGoesToNixWhole() = runTest {
        val s = ShellSession()
        for (line in listOf("ls f", "echo \$(date)", "cat <<EOF", "a | b", "echo hi | b", "echo \$(echo a | b)", "\$X", "echo \$#")) {
            assertTrue(s.line(line) is ShellOutcome.Eval, line)
        }
        done(s, "cd /a")
        assertTrue(s.line("cd /b; ls f") is ShellOutcome.Eval)
        assertEquals("/a", s.cwd) // nothing of the line ran
    }

    @Test
    fun withNoEvaluatorAnUnknownCommandIsNotFound() = runTest {
        val s = ShellSession(evaluator = false)
        val r = done(s, "echo a; ls f; echo \$?")
        assertEquals("a\n127\n", r.out)
        assertEquals("ls: command not found\n", r.err)
        assertTrue(s.line("cat <<EOF") is ShellOutcome.Eval) // it is no command that lacks here
    }

    @Test
    fun aPipeIsTheNextCommandsInput() = runTest {
        val s = ShellSession()
        assertEquals("1\n2\n", done(s, "printf '2\\n1\\n2\\n' | sort | uniq").out)
        assertEquals("0\n", done(s, "false | true; echo \$?").out)
        assertEquals("1\n", done(s, "true | false; echo \$?").out)
        assertEquals("b\n", done(s, "false && echo a | cat || echo b").out)
        // what a stage sets is the stage's own, what it writes is not
        assertEquals("/\n\nx\n", done(s, "cd /a | cat; export V=1 | exit 3 | cat; pwd; echo \$V; echo x | tee f | cat").out)
        assertEquals("x\n", done(s, "cat f").out)
        val both = done(s, "cat nope 2>&1 | wc -l; cat nope | wc -l")
        assertEquals("1\n0\n", both.out)
        assertEquals("cat: nope: no such file\n", both.err)
    }

    @Test
    fun aSubstitutionIsItsLinesOutput() = runTest {
        val s = ShellSession()
        assertEquals("[a b]\n", done(s, "echo \"[\$(printf 'a b\\n\\n')]\"").out)
        assertEquals("a b\n", done(s, "echo \$(printf ' a   b ')").out)
        assertEquals("a   b\n", done(s, "echo \"\$(printf 'a   b')\"").out)
        assertEquals("x-/a\n/\n", done(s, "echo x-\$(cd /a; echo \$(pwd)); pwd").out)
        assertEquals("1\n0\n", done(s, "X=\$(false); echo \$?; echo \$(false) > g; echo \$?").out)
        assertEquals("b\n", done(s, "echo b | echo \$(cat)").out)
    }

    @Test
    fun aWordSplitsWhereItIsNotQuoted() = runTest {
        val s = ShellSession()
        done(s, "X=' a  b '; E=")
        assertEquals("a|b|", done(s, "printf '%s|' \$X").out)
        assertEquals(" a  b |", done(s, "printf '%s|' \"\$X\"").out)
        assertEquals("-|a|b|-|", done(s, "printf '%s|' -\$X-").out)
        assertEquals("z|", done(s, "printf '%s|' \$E z").out)
        assertEquals("|z|", done(s, "printf '%s|' \$E\"\" z").out)
        assertEquals("|a|", done(s, "printf '%s|' \"\"\${N:- a}").out)
    }

    @Test
    fun anAssignmentIsAWordWrittenSo() = runTest {
        val s = ShellSession()
        assertEquals("5\n", done(s, "X=5; echo \$X").out)
        assertEquals("5\n6\n", done(s, "X=6 echo \$X; X=6; echo \$X").out)
        assertEquals("1 1\n", done(s, "A=1 B=\$A; echo \$A \$B").out)
        assertEquals("a  b\n", done(s, "C='a  b'; D=\$C; echo \"\$D\"").out)
        assertEquals("a  b\n", done(s, "export G=\$C; echo \"\$G\"").out)
        assertTrue(s.line("'X'=5") is ShellOutcome.Eval)
        assertEquals("X=5\n", done(s, "echo X=5").out)
    }

    @Test
    fun aFileIsOpenedBeforeTheCommandRuns() = runTest {
        val s = ShellSession()
        done(s, "echo b > f; sort f > f")
        assertEquals("", done(s, "cat f").out)
        done(s, "echo b > f; cat < f > f")
        assertEquals("", done(s, "cat f").out)
        val r = done(s, "echo kept < nope && echo no")
        assertEquals("" to 1, r.out to r.code)
        assertEquals("nope: no such file\n", r.err)
        done(s, "echo a > /dev/null; > made")
        assertEquals("0 made\n", done(s, "cat /dev/null; wc -c made").out)
    }

    @Test
    fun aRefusalIsAResult() = runTest {
        val r = ShellSession().line("echo 'a") as ShellOutcome.Refused
        assertEquals(ShellRefusalKind.UnclosedSingleQuote, r.refusal.kind)
    }

    @Test
    fun exitEndsTheSession() = runTest {
        val s = ShellSession()
        done(s, "exit 3")
        assertTrue(s.exited)
        assertEquals(3, s.code)
    }

    @Test
    fun redirectsWriteAndReadVirtualFiles() = runTest {
        val s = ShellSession()
        assertEquals("", done(s, "echo hi > f").out)
        assertEquals("hi\n", done(s, "cat f").out)
        done(s, "echo more >> f")
        assertEquals("hi\nmore\n", done(s, "cat < f").out)
    }

    @Test
    fun theDescriptorOrderMatters() = runTest {
        val s = ShellSession()
        // 2>&1 first: stderr joins stdout while it is still the line, then stdout goes to f
        val first = done(s, "cat missing 2>&1 > f")
        assertEquals("cat: missing: no such file\n", first.out)
        assertEquals("", first.err)
        assertEquals("", done(s, "cat f").out)
        // > g first: stderr joins the file
        assertEquals("", done(s, "cat missing > g 2>&1").err)
        assertEquals("cat: missing: no such file\n", done(s, "cat g").out)
    }

    @Test
    fun redirectTargetsExpand() = runTest {
        val s = ShellSession()
        done(s, "export F=name")
        done(s, "echo hi > \$F")
        assertEquals("hi\n", done(s, "cat name").out)
    }

    @Test
    fun printfFormatsAndRepeats() = runTest {
        val s = ShellSession()
        assertEquals("hi\n", done(s, "printf '%s\\n' hi").out)
        assertEquals("a b c ", done(s, "printf '%s ' a b c").out) // the format repeats
        assertEquals("1 two 50%", done(s, "printf '%d %s %d%%' 1 two 50").out)
        assertEquals("", done(s, "printf").out)
    }

    @Test
    fun testAndBracketDecide() = runTest {
        val s = ShellSession()
        assertEquals(0, done(s, "test -n x").code)
        assertEquals(1, done(s, "test -z x").code)
        assertEquals(0, done(s, "[ 2 -lt 3 ]").code)
        assertEquals(1, done(s, "[ 2 -gt 3 ]").code)
        assertEquals(0, done(s, "[ abc = abc ]").code)
        assertEquals(0, done(s, "test ! -e g").code)
        assertEquals(0, done(s, "echo hi > f; test -e f").code) // the map, not the disk
        assertEquals(1, done(s, "test -e g").code)
        assertEquals(2, done(s, "[ a -bogus b ]").code)
        assertEquals(2, done(s, "[ 1").code) // missing ]
        assertEquals("[: missing `]'\n", done(s, "[ 1").err)
    }

    @Test
    fun coreUtilsReadTheMap() = runTest {
        val s = ShellSession()
        done(s, "echo one > f; echo two >> f")
        assertEquals("one\n", done(s, "head -n 1 f").out)
        assertEquals("two\n", done(s, "tail -n 1 f").out)
        assertEquals("2 2 8 f\n", done(s, "wc f").out)
        assertEquals("2 f\n", done(s, "wc -l f").out)
        assertEquals("one\n", done(s, "grep one f").out)
        assertEquals("two\n", done(s, "grep -v one f").out)
        assertEquals("2:two\n", done(s, "grep -n two f").out)
        assertEquals(0, done(s, "grep o f").code)
        assertEquals(1, done(s, "grep zzz f").code)
        assertEquals(2, done(s, "grep [ f").code) // a bad pattern
        assertEquals(1, done(s, "head nope").code)
        assertEquals("head: nope: no such file\n", done(s, "head nope").err)
    }
}
