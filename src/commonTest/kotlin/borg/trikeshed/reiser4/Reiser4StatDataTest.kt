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
            "uid ${sd.unix!!.uid} gid ${sd.unix!!.gid} mtime ${sd.unix!!.mtime} bytes ${sd.unix!!.bytes}; ${sd.rawExtensions.size} raw extension bytes")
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
    fun theExtensionsNotReadStayAsTheRawTail() {
        val sd = Reiser4StatData.parse(realItem(0))
        // the plugin extension (bit 4): d16 plugins_no = 12, then 12 slots of d16 pset member and d16 plugin id
        assertEquals(94, sd.body.size)
        assertEquals(2 + 14 + 28, 94 - sd.rawExtensions.size)
        assertEquals(2 + 12 * 4, sd.rawExtensions.size)
        assertEquals(12, sd.rawExtensions.u16le(0))
        assertEquals(2, sd.rawExtensions.u16le(2)) // the first slot: pset member 2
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
