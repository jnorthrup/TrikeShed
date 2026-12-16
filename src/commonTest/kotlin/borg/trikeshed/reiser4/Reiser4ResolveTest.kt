package borg.trikeshed.reiser4

import borg.trikeshed.lib.Series
import borg.trikeshed.lib.toSeries
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class Reiser4ResolveTest {
    private val root = Reiser4Key.of(41, Reiser4ItemType.STAT_DATA, 42, 0, large = true)
    private val sub = Reiser4Key.of(41, Reiser4ItemType.STAT_DATA, 7, 0, large = true)

    /** A VFS of one root (42) holding "." and ".." and a subdirectory 7, which holds "." only. */
    private class Fake(private val entries: Map<Long, List<Pair<String, Long>>>) : Reiser4Vfs {
        private val keys = mutableMapOf<Long, Reiser4Key>()

        fun key(id: Long, key: Reiser4Key) {
            keys[id] = key
        }

        override suspend fun lookup(key: Reiser4Key): Reiser4Lookup = error("unused")
        override suspend fun items(from: Reiser4Key?, count: Int): Series<Reiser4Item> = error("unused")
        override suspend fun entries(dirObjectId: Long): Series<Reiser4DirEntry> =
            (entries[dirObjectId] ?: emptyList()).map { (name, id) ->
                Reiser4DirEntry(name.encodeToByteArray().toSeries(), keys.getValue(id))
            }.toSeries()

        override suspend fun stat(objectId: Long): Reiser4StatData? = error("unused")
        override suspend fun read(objectId: Long, offset: Long, count: Int, inflate: InflateHook?): Series<Byte> = error("unused")
    }

    private fun vfs(): Fake = Fake(mapOf(42L to listOf("." to 42L, ".." to 42L, "sub" to 7L), 7L to listOf("." to 7L, ".." to 42L))).also {
        it.key(42, root)
        it.key(7, sub)
    }

    @Test
    fun aPathIsWalkedComponentByComponent() = runBlocking {
        val v = vfs()
        assertEquals(root, v.resolve(root, ""))
        assertEquals(root, v.resolve(root, "."))
        assertEquals(sub, v.resolve(root, "sub/."))
        assertEquals(sub, v.resolve(root, "sub"))
        assertEquals(sub, v.resolve(root, "/sub/"))
        assertEquals(root, v.resolve(root, "sub/..")) // .. is an entry like any other
    }

    @Test
    fun aMissingComponentIsNull() = runBlocking {
        assertNull(vfs().resolve(root, "nope"))
        assertNull(vfs().resolve(root, "sub/nope"))
    }
}
