package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals

class MultiCallTest {
    private fun multiCall(): MultiCall {
        val registry = CommandRegistry()
        registry.register(Command("echo", aliases = listOf("e")) { a -> CommandResult(out = "cmd:$a") })
        return MultiCall(registry)
    }

    @Test
    fun argv0DecidesWhatRuns() {
        val mc = multiCall()
        assertEquals("echo", mc.find("/usr/local/bin/echo")?.name)
        assertEquals("echo", mc.find("e")?.name) // an alias is a name too
        assertEquals(null, mc.find("ls"))
        assertEquals("echo hi", mc.line("/bin/echo", listOf("hi")))
        assertEquals("ls -l", mc.line("ls", listOf("-l")))
    }
}
