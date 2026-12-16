package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The mounted face. The real image's blocks (cut from test.reiser4, see Reiser4Fixture) answer the root directory;
 * a hand-built volume of 64 blocks holds what the real one cannot (it has no file and no extent):
 *
 *   directory 42 (stat-data under locality 41), entries in two directory items; files under locality 42:
 *   100 two tails "hello " at 0 and "world" at 6      101 an extent of blocks 30..31 then a one block hole
 *   102 size 10 with one tail at 5 (a gap before it)   103 a body item of the ctail plugin
 *   104 an unallocated extent
 *
 *   root 20 (level 2): [ptr 21] [ptr 22] [extent 101] [ptr 23] [extent 104]
 *   leaf 21: stat-data 42, two directory items, stat-data 100..104;  leaf 22: tails of 100;  leaf 23: a tail of 102, a ctail of 103
 */
class Reiser4VfsTest {
    fun body(objectId: Long, offset: Long) = Reiser4Key.of(42, Reiser4ItemType.BODY, objectId, offset, large = true)

    fun le8(vararg words: Long) = ByteArray(8 * words.size).also { for ((i, w) in words.withIndex()) it.putLe(8 * i, w, 8) }

    fun pointer(key: Reiser4Key, block: Long) = NodeItem(key, NODE_POINTER_ID, le8(block))

    fun sd(locality: Long, objectId: Long, mode: Int, nlink: Long, size: Long) = NodeItem(statKey(locality, objectId), STATIC_STAT_DATA_ID, statDataBody(mode, nlink, size))

    fun dirItem(item: Reiser4Item) = NodeItem(item.key, item.pluginId, ByteArray(item.body.size) { item.body[it] })

    fun node(level: Int, items: List<NodeItem>) = buildNode(Reiser4NodeKind.NODE40, items, level, 4096, 32)

    fun pattern(k: Int): Byte = (k % 251).toByte()

    val target100 = statKey(42, 100)

    val directoryOne = compoundDirItem(42, _l[
        "." j statKey(41, 42), ".." j statKey(41, 42), "ctail" j statKey(42, 103), "data" j statKey(42, 101),
    ])

    val directoryTwo = compoundDirItem(42, _l[
        "gap" j statKey(42, 102), "readme" j target100, "unallocated-file-with-a-long-name" j statKey(42, 104),
    ])

    fun volume(): InMemoryVolume {
        val v = InMemoryVolume(4096, 64)
        val blocks = mapOf(
            16L to masterRecord(),
            17L to format40Record(nodePluginId = 0, rootBlock = 20, height = 2, blockCount = 64),
            20L to node(2, _l[
                pointer(statKey(41, 42), 21), pointer(body(100, 0), 22),
                NodeItem(body(101, 0), EXTENT_POINTER_ID, le8(30, 2, 0, 1)), // 2 blocks at 30, then a hole of 1
                pointer(body(102, 5), 23),
                NodeItem(body(104, 0), EXTENT_POINTER_ID, le8(1, 1)), // one unallocated block
            ]),
            21L to node(1, _l[
                sd(41, 42, 0x41ed, 3, 2), dirItem(directoryOne), dirItem(directoryTwo),
                sd(42, 100, 0x81a4, 1, 11), sd(42, 101, 0x81a4, 1, 12288), sd(42, 102, 0x81a4, 1, 10), sd(42, 103, 0x81a4, 1, 6), sd(42, 104, 0x81a4, 1, 4096),
            ]),
            22L to node(1, _l[NodeItem(body(100, 0), FORMATTING_ID, "hello ".encodeToByteArray()), NodeItem(body(100, 6), FORMATTING_ID, "world".encodeToByteArray())]),
            23L to node(1, _l[NodeItem(body(102, 5), FORMATTING_ID, "world".encodeToByteArray()), NodeItem(body(103, 0), 7, "zz".encodeToByteArray())]),
            30L to ByteArray(4096) { pattern(it) },
            31L to ByteArray(4096) { pattern(4096 + it) },
        )
        runBlocking { for ((lba, bytes) in blocks) v.write(lba, ByteBuffer.wrap(bytes)) }
        return v
    }

    val vfs: Reiser4Vfs = MountedReiser4(runBlocking { Reiser4Image.open(volume()) })

    val real: Reiser4Vfs = MountedReiser4(runBlocking { Reiser4Image.open(realVolume()) })

    fun Series<Byte>.bytes() = ByteArray(size) { this[it] }

    fun read(objectId: Long, offset: Long, count: Int) = runBlocking { vfs.read(objectId, offset, count) }

    fun text(objectId: Long, offset: Long, count: Int) = read(objectId, offset, count).text()

    @Test
    fun theRealRootDirectoryIsFoundFromTheLeafsStatDataAndListsDotAndDotDot() {
        val first = runBlocking { real.items(null, 1) }[0]
        val sd = Reiser4StatData.parse(first)
        val entries = runBlocking { real.entries(sd.objectId) }
        println("root directory: objectid ${sd.objectId}, mode 0${sd.mode.toString(8)}, nlink ${sd.nlink}; entries " +
            (entries α { "'${it.name.text()}' -> ${it.target}" }).view.joinToString(", "))
        assertTrue(sd.isDirectory)
        assertEquals(42L, sd.objectId)
        assertEquals(_l[".", ".."], (entries α { it.name.text() }).toList())
        assertEquals(_l[42L, 42L], (entries α { it.target.objectId }).toList())
    }

    @Test
    fun theRealImageAnswersStatLookupAndItems() {
        val sd = runBlocking { real.stat(42) }
        assertNotNull(sd)
        assertEquals(3L, sd.nlink)
        assertEquals(0x41ed, sd.mode)
        assertNull(runBlocking { real.stat(43) })
        assertEquals(0, runBlocking { real.entries(41) }.size)
        assertEquals(0, runBlocking { real.entries(43) }.size)
        val found = runBlocking { real.lookup(statKey(41, 42)) }
        assertTrue(found.found)
        assertEquals(2, runBlocking { real.items(null, 10) }.size)
        assertEquals(1, runBlocking { real.items(Reiser4Key.of(42, Reiser4ItemType.FILE_NAME, 0, 0, large = true), 10) }.size)
    }

    @Test
    fun theRealDirectoryCannotBeRead() {
        assertFailsWith<IllegalArgumentException> { runBlocking { real.read(42, 0, 10) } }
    }

    @Test
    fun theEntriesOfADirectoryOfTwoItemsAreConcatenatedInKeyOrder() {
        val entries = runBlocking { vfs.entries(42) }
        assertEquals(_l[".", "..", "ctail", "data", "gap", "readme", "unallocated-file-with-a-long-name"], (entries α { it.name.text() }).toList())
        assertEquals(_l[42L, 42L, 103L, 101L, 102L, 100L, 104L], (entries α { it.target.objectId }).toList())
        assertEquals(0, runBlocking { vfs.entries(41) }.size) // the root parent's locality holds a stat-data, not entries
        assertEquals(0, runBlocking { vfs.entries(100) }.size)
    }

    @Test
    fun anEntrysTargetKeyIsLookedUpDirectly() {
        val entry = runBlocking { vfs.entries(42) }[5]
        assertEquals("readme", entry.name.text())
        val r = runBlocking { vfs.lookup(entry.target) }
        assertTrue(r.found)
        assertEquals(11L, Reiser4StatData.parse(r.item!!).size)
    }

    @Test
    fun statFindsTheStatDataWhateverItsLocality() {
        val file = runBlocking { vfs.stat(100) }
        assertNotNull(file)
        assertTrue(file.isRegular)
        assertEquals(11L, file.size)
        assertEquals(42L, file.key.locality)
        val dir = runBlocking { vfs.stat(42) }
        assertNotNull(dir)
        assertTrue(dir.isDirectory)
        assertEquals(41L, dir.key.locality)
        assertNull(runBlocking { vfs.stat(7) })
    }

    @Test
    fun aTailBodyOfASmallFileIsRead() {
        assertEquals("hello world", text(100, 0, 11))
        assertEquals("hello ", text(100, 0, 6)) // the first tail, whole
        assertEquals("world", text(100, 6, 5)) // the second tail, whole
    }

    @Test
    fun aReadAcrossTwoTailsAndCutAtTheFilesSize() {
        assertEquals("lo wor", text(100, 3, 6))
        assertEquals("world", text(100, 6, 100)) // asked for more: the file ends at 11
        assertEquals("", text(100, 11, 4))
        assertEquals("", text(100, 0, 0))
        assertEquals("o", text(100, 4, 1))
    }

    @Test
    fun anExtentBodyIsReadFromItsBlocksAndItsHoleIsZeros() {
        assertTrue(read(101, 0, 4).bytes().contentEquals(ByteArray(4) { pattern(it) }))
        // inside the unit, across the block boundary between 30 and 31
        assertTrue(read(101, 4090, 12).bytes().contentEquals(ByteArray(12) { pattern(4090 + it) }))
        // from the unit's last bytes into the hole
        assertTrue(read(101, 8186, 12).bytes().contentEquals(ByteArray(12) { if (it < 6) pattern(8186 + it) else 0 }))
        // all of it, asked for more than there is
        assertTrue(read(101, 0, 100000).bytes().contentEquals(ByteArray(12288) { if (it < 8192) pattern(it) else 0 }))
        assertEquals(0, read(101, 12288, 5).size)
    }

    @Test
    fun aReadInsideOneBlockIsOneSliceOfIt() {
        assertTrue(read(101, 100, 50).bytes().contentEquals(ByteArray(50) { pattern(100 + it) }))
    }

    @Test
    fun aGapInAFileIsRefusedNotZeroFilled() {
        assertEquals("world", text(102, 5, 5)) // the bytes that are there
        assertFailsWith<IllegalArgumentException> { read(102, 0, 10) }
        assertFailsWith<IllegalArgumentException> { read(102, 2, 3) }
    }

    @Test
    fun aBodyItemOfAnotherPluginAndAnUnallocatedExtentAreRefused() {
        assertFailsWith<IllegalArgumentException> { read(103, 0, 6) }
        assertFailsWith<IllegalArgumentException> { read(104, 0, 10) }
    }

    @Test
    fun aReadOfADirectoryOfAMissingObjectOrANegativeOffsetIsRefused() {
        val dir = assertFailsWith<IllegalArgumentException> { read(42, 0, 2) }
        assertTrue(dir.message!!.contains("not a regular file"), dir.message) // the mode says why, not a short read
        val missing = assertFailsWith<IllegalArgumentException> { read(999, 0, 2) }
        assertTrue(missing.message!!.contains("no stat-data"), missing.message)
        assertFailsWith<IllegalArgumentException> { read(100, -1, 2) }
        assertFailsWith<IllegalArgumentException> { read(100, 0, -2) }
    }

    @Test
    fun itemsAndLookupPassThroughToTheTree() {
        val scan = runBlocking { vfs.items(null, 100) }
        assertEquals(14, scan.size) // leaf 21: 8; leaf 22: 2; extent 101; leaf 23: 2; extent 104
        assertEquals(_l[0, 2, 2, 0, 0, 0, 0, 0, FORMATTING_ID, FORMATTING_ID, EXTENT_POINTER_ID, FORMATTING_ID, 7, EXTENT_POINTER_ID], (scan α { it.pluginId }).toList())
        assertTrue(runBlocking { vfs.lookup(statKey(42, 101)) }.found)
        assertTrue(!runBlocking { vfs.lookup(statKey(42, 105)) }.found)
    }

    /** What the real image has none of: under locality 42, 100 a regular file, 110 a symlink to "/etc/motd" (bits 0, 1, 3), 111 a symlink mode whose stat-data has no symlink extension. Root 20 points at leaf 21. */
    fun symlinkVolume(): InMemoryVolume = InMemoryVolume(4096, 32).also { v ->
        runBlocking {
            for ((lba, bytes) in _l[
                16L j masterRecord(),
                17L j format40Record(nodePluginId = 0, rootBlock = 20, height = 2, blockCount = 32),
                20L j node(2, _l[pointer(statKey(42, 100), 21)]),
                21L j node(1, _l[
                    sd(42, 100, 0x81a4, 1, 11),
                    NodeItem(statKey(42, 110), STATIC_STAT_DATA_ID, statDataBody(0xa1ff, 1, 9, mask = 0x000b, extension = hex("2f6574632f6d6f746400"))),
                    sd(42, 111, 0xa1ff, 1, 9),
                ]),
            ]) v.write(lba, ByteBuffer.wrap(bytes))
        }
    }

    val links: Reiser4Vfs = MountedReiser4(runBlocking { Reiser4Image.open(symlinkVolume()) })

    @Test
    fun aHandBuiltSymlinksTargetIsAnsweredByReadlinkAndANonSymlinkIsRefused() {
        val target = runBlocking { links.readlink(110) }
        println("readlink 110: '${target.text()}' (${target.size} bytes); the stat-data's mode 0${runBlocking { links.stat(110) }!!.mode.toString(8)}")
        assertEquals("/etc/motd", target.text())
        val regular = assertFailsWith<IllegalArgumentException> { runBlocking { links.readlink(100) } }
        println("refused: ${regular.message}")
        assertTrue(regular.message!!.contains("object 100 is not a symlink: mode 100644"), regular.message)
        val bare = assertFailsWith<IllegalArgumentException> { runBlocking { links.readlink(111) } }
        println("refused: ${bare.message}")
        assertTrue(bare.message!!.contains("object 111 has a symlink mode but no symlink extension"), bare.message)
        assertTrue(assertFailsWith<IllegalArgumentException> { runBlocking { links.readlink(999) } }.message!!.contains("no stat-data for object 999"))
        // the real image's root directory is no symlink either
        assertTrue(assertFailsWith<IllegalArgumentException> { runBlocking { real.readlink(42) } }.message!!.contains("object 42 is not a symlink: mode 40755"))
        // a symlink is not a regular file: read stays the regular file's verb
        assertTrue(assertFailsWith<IllegalArgumentException> { runBlocking { links.read(110, 0, 9) } }.message!!.contains("not a regular file"))
    }
}
