package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HistoryTest {
    @Test
    fun walkBackAndForth() {
        val h = History()
        assertTrue(h.add("one"))
        assertTrue(h.add("two"))
        assertFalse(h.add("  "))
        assertEquals("two", h.previous())
        assertEquals("one", h.previous())
        assertNull(h.previous())
        assertEquals("two", h.next())
        assertEquals("", h.next()) // the draft
        assertNull(h.next())
    }

    @Test
    fun theDraftComesBack() {
        val h = History(listOf("old"))
        assertEquals("old", h.previous("typing"))
        assertEquals("typing", h.next())
        assertNull(h.next())
    }

    @Test
    fun searchFindsTheNewestByPrefix() {
        val h = History(listOf("git status", "ls", "git diff"))
        assertEquals("git diff", h.search("git"))
        assertEquals("ls", h.search("l"))
        assertNull(h.search("nix"))
        assertEquals(3, h.all().size) // search does not move the cursor
    }
}
