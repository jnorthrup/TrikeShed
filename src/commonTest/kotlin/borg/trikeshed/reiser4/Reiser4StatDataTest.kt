package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The stat-data item: the real leaf's first item (cut from test.reiser4) and hand-built bodies from static_stat.h. */
class Reiser4StatDataTest {
    fun realItem(pos: Int): Reiser4Item = Reiser4Node.parse(realLeaf().toSeries(), 32).items[pos]

    fun stat(mode: Int, nlink: Long, size: Long, plugin: Int = STATIC_STAT_DATA_ID, type: Reiser4ItemType = Reiser4ItemType.STAT_DATA, body: ByteArray = statDataBody(mode, nlink, size)) =
        Reiser4StatData.parse(Reiser4Item(Reiser4Key.of(7, type, 9, 0, large = true), 0, plugin, 0, body.toSeries()))

    @Test
    fun theRealLeafsFirstItemDecodesToTheRootDirectory() {
        val sd = Reiser4StatData.parse(realItem(0))
        println("stat-data: objectid ${sd.objectId} plugin ${sd.pluginId} extmask 0x${sd.extmask.toString(16)} mode 0${sd.mode.toString(8)} nlink ${sd.nlink} size ${sd.size} " +
            "uid ${sd.unix!!.uid} gid ${sd.unix!!.gid} mtime ${sd.unix!!.mtime} bytes ${sd.unix!!.bytes}; ${sd.plugins!!.count} plugin slots, ${sd.rawExtensions.size} raw extension bytes")
        assertEquals(42L, sd.objectId)
        assertEquals(41L, sd.key.locality)
        assertEquals(STATIC_STAT_DATA_ID, sd.pluginId)
        assertEquals(0x0013, sd.extmask) // light-weight, unix and plugin
        assertEquals(0x41ed, sd.mode) // 040755
        assertTrue(sd.isDirectory)
        assertTrue(!sd.isRegular)
        assertTrue(sd.nlink > 0)
        assertEquals(3L, sd.nlink)
        assertEquals(2L, sd.size)
    }

    @Test
    fun theRealUnixStatIsTheOneMkfsWrote() {
        val unix = Reiser4StatData.parse(realItem(0)).unix
        assertNotNull(unix)
        assertEquals(1000L, unix.uid)
        assertEquals(1000L, unix.gid)
        assertEquals(0x6b22264cL, unix.atime)
        assertEquals(0x6b22264cL, unix.mtime)
        assertEquals(0x6b22264cL, unix.ctime)
        assertEquals(100L, unix.bytes)
    }

    @Test
    fun thePluginExtensionOfTheRealLeafDecodesToItsTwelveSlots() {
        val sd = Reiser4StatData.parse(realItem(0))
        val plugins = sd.plugins!!
        // bit 4: d16 plugins_no = 12, then 12 slots of d16 pset member and d16 plugin id: 2 + 48 = the 50 bytes after the unix stat
        assertEquals(94, sd.body.size)
        assertEquals(2 + 14 + 28 + 2 + 12 * 4, sd.body.size)
        assertEquals(12, plugins.count)
        assertEquals(12, plugins.slots.size)
        println("plugin extension: " + plugins.slots.view.joinToString(", ") { "pset member ${it.member} -> plugin ${it.id}" })
        // static_stat.c save_plug writes the members in pset order, from PSET_PERM (2) to PSET_CREATE (13): PSET_FILE and PSET_DIR come from the mode
        assertEquals("2:0 3:2 4:1 5:2 6:0 7:2 8:0 9:0 10:0 11:4 12:0 13:4", plugins.slots.view.joinToString(" ") { "${it.member}:${it.id}" })
        assertEquals(PSET_COMPRESSION, plugins.slots[8].member)
        assertEquals(LZO1_COMPRESSION_ID, plugins.compression)
        assertEquals(4, plugins.id(PSET_CREATE))
        assertNull(plugins.id(PSET_FILE))
        assertEquals(0, sd.rawExtensions.size) // nothing is left after the plugin extension
    }

    @Test
    fun aPluginExtensionIsFoundPastTheLargeTimesAndTheSymlinkAndWhatFollowsItIsRaw() {
        // bits 0 1 2 3 4 5: large times (12 bytes), the symlink "abc" and its NUL (size 3 + 1), then two slots, then a flags d32
        val times = ByteArray(12) { (0x10 + it).toByte() }
        val link = "abc".encodeToByteArray() + 0.toByte()
        val plugins = ByteArray(2 + 2 * 4).also { it.putLe(0, 2, 2); it.putLe(2, PSET_CLUSTER.toLong(), 2); it.putLe(4, 4, 2); it.putLe(6, PSET_COMPRESSION.toLong(), 2); it.putLe(8, GZIP1_COMPRESSION_ID.toLong(), 2) }
        val flags = ByteArray(4) { (0xf0 + it).toByte() }
        val sd = stat(0xa1ff, 1, 3, body = statDataBody(0xa1ff, 1, 3, mask = 0x003f, extension = times + link + plugins + flags))
        assertEquals(2, sd.plugins!!.count)
        assertEquals(GZIP1_COMPRESSION_ID, sd.plugins!!.compression)
        assertEquals(4, sd.plugins!!.id(PSET_CLUSTER))
        // the raw extensions: bits 2 and 3 as they lie, then the flags that follow the plugin extension
        assertEquals(12 + 4 + 4, sd.rawExtensions.size)
        assertEquals(0x10, sd.rawExtensions.u8(0))
        assertEquals('a'.code, sd.rawExtensions.u8(12))
        assertEquals(0xf0, sd.rawExtensions.u8(16))
        assertEquals(0xf3, sd.rawExtensions.u8(19))
    }

    @Test
    fun aTruncatedPluginExtensionIsRefusedWithItsCountAndTheBounds() {
        val real = Reiser4StatData.parse(realItem(0)).body.toArray()
        // 12 slots are named by the count; only 3 of them (and the count) are in the body: 44 + 2 + 12 = 58 bytes
        val e = assertFailsWith<IllegalArgumentException> { stat(0, 0, 0, body = real.copyOf(58)) }
        println("refused: ${e.message}")
        assertTrue(e.message!!.contains("plugin extension at 44 holds 12 slots") && e.message!!.contains("to 94") && e.message!!.contains("has 58"))
        // the count itself cut off
        val noCount = assertFailsWith<IllegalArgumentException> { stat(0, 0, 0, body = real.copyOf(45)) }
        assertTrue(noCount.message!!.contains("plugins_no at 44..46") && noCount.message!!.contains("45 bytes"))
        // the last slot one byte short
        val short = assertFailsWith<IllegalArgumentException> { stat(0, 0, 0, body = real.copyOf(93)) }
        assertTrue(short.message!!.contains("to 94") && short.message!!.contains("has 93"))
    }

    @Test
    fun aSymlinkSizeBeyondTheBodyIsRefusedNotWrappedIntoTheBody() {
        // the light-weight size is a d64: 2^32 + 3 as an Int is 3, which would put the plugin extension on the bytes after "abc" and its NUL
        val ext = "abc".encodeToByteArray() + 0.toByte() + ByteArray(2)
        val e = assertFailsWith<IllegalArgumentException> { stat(0xa1ff, 1, 0, body = statDataBody(0xa1ff, 1, (1L shl 32) + 3, mask = 0x001b, extension = ext)) }
        assertTrue(e.message!!.contains("symlink's size 4294967299 puts the plugin extension past a stat-data body of"))
    }

    @Test
    fun aPluginSlotOutsideThePluginSetIsRefused() {
        val ext = ByteArray(2 + 4).also { it.putLe(0, 1, 2); it.putLe(2, PSET_LAST.toLong(), 2); it.putLe(4, 1, 2) }
        val e = assertFailsWith<IllegalArgumentException> { stat(0, 0, 0, body = statDataBody(0x81a4, 1, 5, mask = 0x0013, extension = ext)) }
        assertTrue(e.message!!.contains("pset member 14, outside 0..13"))
    }

    @Test
    fun aRegularFileOfOnlyTheLightWeightExtensionHasNoUnixStat() {
        val sd = stat(0x81a4, 1, 5, body = statDataBody(0x81a4, 1, 5, mask = 0x0001))
        assertTrue(sd.isRegular)
        assertTrue(!sd.isDirectory)
        assertEquals(0x81a4, sd.mode)
        assertEquals(1L, sd.nlink)
        assertEquals(5L, sd.size)
        assertNull(sd.unix)
        assertEquals(0, sd.rawExtensions.size)
        assertEquals(9L, sd.objectId)
    }

    @Test
    fun theUnixStatIsReadFromTheSliceAfterTheLightWeightOne() {
        val sd = stat(0x81a4, 2, 77, body = statDataBody(0x81a4, 2, 77, uid = 7, gid = 8, time = 100, bytes = 4096))
        assertEquals(_l[7L, 8L, 100L, 101L, 102L, 4096L], sd.unix!!.let { _l[it.uid, it.gid, it.atime, it.mtime, it.ctime, it.bytes] })
        assertEquals(0, sd.rawExtensions.size)
    }

    @Test
    fun anExtensionAfterTheUnixStatIsLeftWholeInTheRawTail() {
        // bit 2 (large times: three d32) and a following mask word's bit 15: not read, kept as they lie
        val extra = ByteArray(12) { (0xa0 + it).toByte() }
        val sd = stat(0x41ed, 3, 2, body = statDataBody(0x41ed, 3, 2, mask = 0x8007, extension = extra))
        assertEquals(0x8007, sd.extmask)
        assertEquals(12, sd.rawExtensions.size)
        assertEquals(0xa0, sd.rawExtensions.u8(0))
        assertEquals(0xab, sd.rawExtensions.u8(11))
    }

    @Test
    fun aBodyWithoutTheLightWeightExtensionIsRefused() {
        assertFailsWith<IllegalArgumentException> { stat(0, 0, 0, body = statDataBody(0x41ed, 3, 2, mask = 0x0002)) }
        assertFailsWith<IllegalArgumentException> { stat(0, 0, 0, body = statDataBody(0x41ed, 3, 2, mask = 0x0000)) }
    }

    @Test
    fun aTruncatedBodyIsRefused() {
        assertFailsWith<IllegalArgumentException> { stat(0, 0, 0, body = ByteArray(15)) }
        // the unix extension is named by the mask, but 12 of its 28 bytes are there
        assertFailsWith<IllegalArgumentException> { stat(0, 0, 0, body = statDataBody(0x41ed, 3, 2).copyOf(16 + 12)) }
        assertEquals(16, stat(0, 0, 0, body = ByteArray(16).also { it.putLe(0, 1, 2) }).body.size)
    }

    @Test
    fun anItemOfAnotherPluginOrKeyTypeIsRefused() {
        assertFailsWith<IllegalArgumentException> { stat(0x41ed, 3, 2, plugin = COMPOUND_DIR_ID) }
        assertFailsWith<IllegalArgumentException> { stat(0x41ed, 3, 2, type = Reiser4ItemType.FILE_NAME) }
    }
}
