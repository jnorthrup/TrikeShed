package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CapsTest {
    @Test
    fun xterm256AndKittyAreEnough() {
        val xterm = Caps.of(mapOf("TERM" to "xterm-256color"))
        assertTrue(xterm.colors256)
        assertNull(xterm.shortfall)

        val kitty = Caps.of(mapOf("TERM" to "xterm-kitty", "KITTY_WINDOW_ID" to "1"))
        assertTrue(kitty.kitty)
        assertNull(kitty.shortfall)

        // the kitty id alone counts, whatever TERM says
        assertTrue(Caps.of(mapOf("TERM" to "screen", "KITTY_WINDOW_ID" to "7")).kitty)
    }

    @Test
    fun truecolorIsEnoughAndNamed() {
        val c = Caps.of(mapOf("TERM" to "xterm", "COLORTERM" to "truecolor"))
        assertTrue(c.truecolor)
        assertTrue(c.colors256)
        assertNull(c.shortfall)
    }

    @Test
    fun dumbSaysWhy() {
        val dumb = Caps.of(mapOf("TERM" to "dumb"))
        assertNotNull(dumb.shortfall)
        assertEquals("the terminal must be kitty or xterm-256color: TERM=\"dumb\"", dumb.shortfall)
        assertNotNull(Caps.of(emptyMap()).shortfall)
    }
}
