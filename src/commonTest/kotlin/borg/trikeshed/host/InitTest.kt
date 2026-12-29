package borg.trikeshed.host

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InitTest {
    @Test
    fun aLineThatOnlyAnEvaluatorRunsSaysSo() {
        val err = StringBuilder()
        val init = Init(Host(ShellSession(evaluator = false)), writeErr = { err.append(it) })
        assertEquals(126, init.step("cat <<EOF"))
        assertEquals(null, init.pending)
        assertEquals("no evaluator for this line\n", err.toString())
        assertEquals(126, init.host.session.code)
    }

    private class Run(vararg lines: String) {
        val out = mutableListOf<String>()
        val sys = Init(write = { out += it }, writeErr = { out += "ERR:$it" })

        init {
            sys.run(lines.asSequence())
        }
    }

    @Test
    fun builtinsRunInTheLoop() {
        val r = Run("echo hi", "cd /a", "pwd")
        assertEquals(listOf("hi\n", "/a\n"), r.out)
        assertEquals(0, r.sys.code)
    }

    @Test
    fun whatNeedsTheEvaluatorIsHeld() {
        val r = Run("ls f")
        assertEquals(emptyList(), r.out)
        assertEquals("shell.run { argv = [ \"ls\" \"f\" ]; }", r.sys.pending?.render())
        r.sys.answer(0, "f\n")
        assertEquals("f\n", r.out.single())
        assertEquals(null, r.sys.pending)
    }

    @Test
    fun anAnswersCodeIsTheSessionsStatus() {
        val r = Run("ls f")
        r.sys.answer(127, err = "ls: command not found\n")
        r.sys.step("echo \$?")
        assertEquals(_l["ERR:ls: command not found\n", "127\n"], r.out)
    }

    @Test
    fun aRefusalIsTwo() {
        val r = Run("echo 'a")
        assertEquals(2, r.sys.code)
        assertTrue(r.out.single().startsWith("ERR:an unclosed"), r.out.single())
    }

    @Test
    fun aRefusalsCodeIsTheSessionsStatus() {
        assertEquals("2\n", Run("echo 'a", "echo \$?").out.last())
    }

    @Test
    fun exitStopsTheLoop() {
        val r = Run("exit 3", "echo never")
        assertEquals(3, r.sys.code)
        assertEquals(emptyList(), r.out)
        assertFalse(r.sys.running)
    }

    @Test
    fun argv0IsOneLineThroughTheLoop() {
        val out = mutableListOf<String>()
        val sys = Init(write = { out += it })
        sys.host.commands.register(Command("echo") { a -> CommandResult(out = "cmd:$a") })
        assertEquals(0, sys.main("/bin/echo", listOf("hi")))
        assertEquals(listOf("cmd:hi"), out)
        // a name the registry does not know is the shell's line
        assertEquals(0, sys.main("pwd", emptyList()))
        assertEquals(listOf("cmd:hi", "/\n"), out)
    }
}
