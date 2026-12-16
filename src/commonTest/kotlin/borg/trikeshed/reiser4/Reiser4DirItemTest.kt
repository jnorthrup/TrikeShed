package borg.trikeshed.reiser4

import borg.trikeshed.lib.size
import borg.trikeshed.lib.toSeries
import borg.trikeshed.lib.view
import kotlin.test.Test
import kotlin.test.assertEquals

class Reiser4DirItemTest {
    private fun entry(locality: Long, objectId: Long, name: String, large: Boolean): ByteArray {
        val b = mutableListOf<Byte>()
        fun u64(v: Long) {
            for (k in 0 until 8) b += (v ushr (8 * k)).toByte()
        }
        u64(locality)
        if (large) u64(0)
        u64(objectId)
        name.forEach { b += it.code.toByte() }
        b += 0
        return b.toByteArray()
    }

    @Test
    fun entriesAreWalked() {
        val body = entry(41, 42, ".", true) + entry(41, 43, "..", true) + entry(1, 2, "file.txt", true)
        val es = dirEntries(body.toSeries(), largeKeys = true).view.toList()
        assertEquals(listOf(".", "..", "file.txt"), es.map { it.name })
        assertEquals(listOf(42L, 43L, 2L), es.map { it.objectId })
        assertEquals(listOf(41L, 41L, 1L), es.map { it.locality })
    }

    @Test
    fun theSmallKeyHasNoOrderingWord() {
        val body = entry(1, 2, "a", false)
        assertEquals(16 + 2, body.size)
        assertEquals("a", dirEntries(body.toSeries(), largeKeys = false).view.first().name)
    }

    @Test
    fun aTailWithoutANulIsNotAnEntry() {
        val body = entry(1, 2, "a", false) + byteArrayOf(1, 2, 3)
        assertEquals(1, dirEntries(body.toSeries(), largeKeys = false).size)
        assertEquals(0, dirEntries(byteArrayOf(1, 2, 3).toSeries(), largeKeys = false).size)
    }
}
