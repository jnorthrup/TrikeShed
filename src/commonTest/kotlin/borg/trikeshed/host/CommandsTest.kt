package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals

class CommandsTest {
    private fun echoRegistry(): CommandRegistry {
        val registry = CommandRegistry()
        registry.register(Command("echo", "say it", aliases = listOf("e")) { args -> CommandResult(out = args + "\n") })
        return registry
    }

    @Test
    fun aCommandRunsByNameAliasAndPrefix() {
        val registry = echoRegistry()
        assertEquals("hi\n", registry.run("echo hi").out)
        assertEquals("hi\n", registry.run("/e hi").out)
        assertEquals("hi\n", registry.run("--echo hi").out)
        assertEquals("", registry.run("echo").out.trim())
    }

    @Test
    fun anUnknownCommandIs127() {
        val r = CommandRegistry().run("nope x")
        assertEquals(127, r.code)
        assertEquals("unknown command: nope\n", r.err)
    }

    @Test
    fun aLaterRegistrationReplacesAnEarlierOne() {
        val registry = CommandRegistry()
        registry.register(Command("echo") { CommandResult(out = "first") })
        registry.register(Command("echo") { CommandResult(out = "second") })
        assertEquals("second", registry.run("echo").out)
        assertEquals(1, registry.commands().size)
    }

    @Test
    fun theNameListIsAnExtensionPoint() {
        val registry = echoRegistry()
        assertEquals(listOf("echo"), registry.names.call(Unit))
        registry.names.after { it.result = it.result.orEmpty() + "e" }
        assertEquals(listOf("echo", "e"), registry.names.call(Unit))
    }
}
