package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals

class TerminalKeysTest {
    @Test
    fun textAndEnter() {
        assertEquals(
            listOf(Key.Typed('h'), Key.Typed('i'), Key.Enter),
            decodeKeys("hi\n".encodeToByteArray()),
        )
        assertEquals(listOf(Key.Typed('x'), Key.Enter), decodeKeys(byteArrayOf('x'.code.toByte(), 0x0d)))
    }

    @Test
    fun theArrowsAndTheControlKeys() {
        assertEquals(listOf(Key.Up, Key.Down), decodeKeys("\u001b[A\u001b[B".encodeToByteArray()))
        assertEquals(
            listOf(Key.Backspace, Key.Interrupt, Key.EndOfInput),
            decodeKeys(byteArrayOf(0x7f, 0x03, 0x04)),
        )
    }

    @Test
    fun aUtf8RunIsOneTextAndAnUnknownEscapeIsDropped() {
        assertEquals(listOf(Key.Typed('é'), Key.Typed('a')), decodeKeys("éa".encodeToByteArray()))
        assertEquals(listOf(Key.Typed('a')), decodeKeys("a\u001b[C".encodeToByteArray())) // right arrow: dropped
        assertEquals(emptyList(), decodeKeys(byteArrayOf(0x1b))) // a lone escape
    }
}
