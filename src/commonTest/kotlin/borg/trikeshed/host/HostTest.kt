package borg.trikeshed.host

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class HostTest {
    @Test
    fun aRegisteredCommandShadowsTheBuiltin() = runTest {
        val host = Host()
        host.commands.register(Command("echo") { args -> CommandResult(out = "cmd:$args") })
        assertEquals(HostOutcome.Command(CommandResult(out = "cmd:hi")), host.line("echo hi"))
        assertEquals(HostOutcome.Command(CommandResult(out = "cmd:hi")), host.line("/echo hi"))
        assertEquals(HostOutcome.Command(CommandResult(out = "cmd:hi")), host.line("--echo hi"))
    }

    @Test
    fun aCommandsCodeIsTheSessionsStatus() = runTest {
        val host = Host()
        host.commands.register(Command("refuses") { CommandResult(3) })
        host.line("refuses")
        assertEquals(HostOutcome.Shell(ShellOutcome.Done(0, "3\n")), host.line("echo \$?"))
    }

    @Test
    fun anUnregisteredWordIsTheShells() = runTest {
        assertEquals(HostOutcome.Shell(ShellOutcome.Done(0, "hi\n")), Host().line("echo hi"))
    }

    @Test
    fun theSessionKeepsStateBetweenLines() = runTest {
        val host = Host()
        host.line("cd /a")
        assertEquals(HostOutcome.Shell(ShellOutcome.Done(0, "/a\n")), host.line("pwd"))
    }

    @Test
    fun whatTheShellCannotDecideComesBackAsItsNixExpression() = runTest {
        val outcome = Host().line("ls f")
        val shell = outcome as HostOutcome.Shell
        val eval = shell.result as ShellOutcome.Eval
        assertEquals("shell.run { argv = [ \"ls\" \"f\" ]; }", eval.expr.render())
    }
}
