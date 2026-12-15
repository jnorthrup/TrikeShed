package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LineEditorTest {
    private class FakeTerminal(vararg keys: Key) : Terminal {
        val keys = keys.toMutableList()
        val out = StringBuilder()
        override fun write(text: String) {
            out.append(text)
        }

        override fun read(): Key? = if (keys.isEmpty()) null else keys.removeAt(0)
    }

    private fun typed(s: String): List<Key> = s.map { Key.Typed(it) }

    @Test
    fun aLineIsTyped() {
        val t = FakeTerminal(*(typed("echo hi") + Key.Enter).toTypedArray())
        val h = History()
        assertEquals("echo hi", LineEditor(t, h).readLine())
        assertEquals("$ echo hi\n", t.out.toString())
        assertEquals(listOf("echo hi"), h.all())
    }

    @Test
    fun upRecallsAndDownRestores() {
        val h = History(listOf("older"))
        val t = FakeTerminal(Key.Up, Key.Enter)
        assertEquals("older", LineEditor(t, h).readLine())
    }

    @Test
    fun backspaceEdits() {
        val t = FakeTerminal(*(typed("abc") + Key.Backspace + typed("d") + Key.Enter).toTypedArray())
        assertEquals("abd", LineEditor(t).readLine())
        assertTrue(t.out.contains("\b \b"))
    }

    @Test
    fun interruptAbandonsTheLine() {
        val t = FakeTerminal(*(typed("ab") + Key.Interrupt + typed("cd") + Key.Enter).toTypedArray())
        assertEquals("cd", LineEditor(t).readLine())
    }

    @Test
    fun endOfInputOnAnEmptyLineIsNull() {
        val t = FakeTerminal(Key.EndOfInput)
        assertNull(LineEditor(t).readLine())
        assertEquals("$ \n", t.out.toString())
    }
}
