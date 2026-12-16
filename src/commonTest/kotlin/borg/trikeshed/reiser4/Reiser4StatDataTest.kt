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
    fun aPluginExtensionIsFoundPastTheLargeTimesAndTheSymlinkAndTheFlagsFollowIt() {
        // bits 0 1 2 3 4 5: large times (12 bytes), the symlink "abc" and its NUL (size 3 + 1), then two slots, then a flags d32
        val times = ByteArray(12) { (0x10 + it).toByte() }
        val link = "abc".encodeToByteArray() + 0.toByte()
        val plugins = ByteArray(2 + 2 * 4).also { it.putLe(0, 2, 2); it.putLe(2, PSET_CLUSTER.toLong(), 2); it.putLe(4, 4, 2); it.putLe(6, PSET_COMPRESSION.toLong(), 2); it.putLe(8, GZIP1_COMPRESSION_ID.toLong(), 2) }
        val flags = ByteArray(4) { (0xf0 + it).toByte() }
        val sd = stat(0xa1ff, 1, 3, body = statDataBody(0xa1ff, 1, 3, mask = 0x003f, extension = times + link + plugins + flags))
        assertEquals(2, sd.plugins!!.count)
        assertEquals(GZIP1_COMPRESSION_ID, sd.plugins!!.compression)
        assertEquals(4, sd.plugins!!.id(PSET_CLUSTER))
        assertEquals(44 + 12 + 4, sd.starts[PLUGIN_STAT])
        // the extensions around it are read from where the walk put them: bits 2 and 3 before it, the flags after
        assertEquals(0x13121110L, sd.largeTimes!!.atime)
        assertEquals("abc", sd.symlinkTarget!!.text())
        assertEquals(0xf3f2f1f0L, sd.flags)
        assertEquals(0, sd.rawExtensions.size)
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
        assertTrue(e.message!!.contains("symlink's size 4294967299 puts its NUL at") && e.message!!.contains("outside a stat-data body of"))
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
    fun aBitTheTreeDoesNotKnowStaysInTheRawTailAndTheMaskSaysSo() {
        // bits 0 1 and 9 15: no extension is known for 9 and up (the C refuses LAST_SD_EXTENSION and beyond; bit 15 would name a next mask word), so their bytes are kept as they lie
        val extra = ByteArray(12) { (0xa0 + it).toByte() }
        val sd = stat(0x41ed, 3, 2, body = statDataBody(0x41ed, 3, 2, mask = 0x8203, extension = extra))
        assertEquals(0x8203, sd.extmask)
        assertEquals(0x41, sd.extmask shr LAST_SD_EXTENSION) // the mask's bits 9 and 15
        assertEquals(12, sd.rawExtensions.size)
        assertEquals(0xa0, sd.rawExtensions.u8(0))
        assertEquals(0xab, sd.rawExtensions.u8(11))
        // a known extension before them is still read, and the raw tail starts after it
        val times = ByteArray(12) { (0x10 + it).toByte() }
        val both = stat(0x41ed, 3, 2, body = statDataBody(0x41ed, 3, 2, mask = 0x0207, extension = times + hex("777879")))
        assertEquals(0x13121110L, both.largeTimes!!.atime)
        assertEquals(3, both.rawExtensions.size)
        assertEquals(0x77, both.rawExtensions.u8(0))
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

    /** A stat-data of [mode] and light-weight [size] under the extension [mask]; [extension] is hex, the bytes after the unix stat (or after the light-weight one when the mask has no bit 1). */
    fun extended(mode: Int, size: Long, mask: Int, extension: String): Reiser4StatData =
        stat(0, 0, 0, body = statDataBody(mode, 1, size, mask = mask, extension = hex(extension)))

    fun refused(mask: Int, extension: String, size: Long = 5, mode: Int = 0x81a4): String {
        val e = assertFailsWith<IllegalArgumentException> { extended(mode, size, mask, extension) }
        println("refused: ${e.message}")
        return e.message!!
    }

    // times in nanoseconds, little-endian: 100000001 = 0x05f5e101, 200000002 = 0x0bebc202, 999999999 = 0x3b9ac9ff
    @Test
    fun theLargeTimesExtensionDecodesItsThreeNanosecondParts() {
        val sd = extended(0x81a4, 5, 0x0007, "01e1f50502c2eb0bffc99a3b") // bits 0, 1, 2
        val large = sd.largeTimes!!
        println("large times: atime ${large.atime} ns, mtime ${large.mtime} ns, ctime ${large.ctime} ns (the unix seconds ${sd.unix!!.atime}, ${sd.unix!!.mtime}, ${sd.unix!!.ctime})")
        assertEquals(_l[100_000_001L, 200_000_002L, 999_999_999L], _l[large.atime, large.mtime, large.ctime])
        assertEquals(_l[1_700_000_000L, 1_700_000_001L, 1_700_000_002L], _l[sd.unix!!.atime, sd.unix!!.mtime, sd.unix!!.ctime]) // the seconds are the unix stat's, unchanged
        assertEquals(12, large.record.size)
        assertEquals(0, sd.rawExtensions.size)
        assertNull(extended(0x81a4, 5, 0x0003, "").largeTimes)
    }

    @Test
    fun aSymlinksTargetIsTheSliceOfTheBodyBeforeItsNul() {
        val sd = extended(0xa1ff, 9, 0x000b, "2f6574632f6d6f746400") // bits 0, 1, 3: "/etc/motd" and its NUL
        println("symlink: mode 0${sd.mode.toString(8)} size ${sd.size} target '${sd.symlinkTarget!!.text()}' at body ${sd.starts[SYMLINK_STAT]}..${sd.starts[SYMLINK_STAT + 1]}")
        assertTrue(sd.isSymlink)
        assertTrue(!sd.isRegular && !sd.isDirectory)
        assertEquals("/etc/motd", sd.symlinkTarget!!.text())
        assertEquals(9, sd.symlinkTarget!!.size)
        assertEquals(10, sd.extension(SYMLINK_STAT)!!.size) // the target and its NUL
        assertEquals(0, sd.rawExtensions.size)
        assertNull(extended(0x81a4, 5, 0x0003, "").symlinkTarget)
    }

    @Test
    fun theFlagsExtensionDecodesTheInodeFlagsUnsigned() {
        val sd = extended(0x81a4, 5, 0x0021, "10000080") // bits 0, 5: i_flags 0x80000010
        println("flags: 0x${sd.flags!!.toString(16)}")
        assertEquals(0x80000010L, sd.flags)
        assertEquals(0, sd.rawExtensions.size)
        assertNull(extended(0x81a4, 5, 0x0001, "").flags)
    }

    @Test
    fun theCapabilitiesExtensionIsRefusedAsTheCDoes() {
        // sd_ext_plugins[CAPABILITIES_STAT].present is eio: the C cannot load a stat-data whose mask has bit 6
        val message = refused(0x0041, "0000000000000000")
        assertTrue(message.contains("capabilities extension at 16") && message.contains("eio"))
        // and the extensions before it in the walk are read first: a flags extension cut short is the first refusal
        assertTrue(refused(0x0061, "100000").contains("flags extension at 16..20"))
    }

    @Test
    fun theCryptoExtensionDecodesItsKeySizeAndAKeyIdAsLongAsTheDigestPluginsFipsize() {
        // bits 0, 4, 7: a plugin set of one slot, PSET_DIGEST -> plugin 0 (sha256_32, fipsize 4); then keysize 256 bits and the 4-byte key id
        val sd = extended(0x81a4, 5, 0x0091, "010009000000" + "0001a1b2c3d4")
        val crypto = sd.crypto!!
        println("crypto: keysize ${crypto.keysize} bits, key id ${crypto.keyid.view.joinToString("") { it.toUByte().toString(16) }} (${crypto.keyid.size} bytes: digest plugin ${sd.plugins!!.id(PSET_DIGEST)}, fipsize ${digestFipsize(SHA256_32_DIGEST_ID)})")
        assertEquals(256, crypto.keysize)
        assertEquals(4, crypto.keyid.size)
        assertEquals(_l[0xa1, 0xb2, 0xc3, 0xd4], (crypto.keyid α { it.toInt() and 0xff }).toList())
        assertEquals(0, sd.rawExtensions.size)
        assertNull(extended(0x81a4, 5, 0x0011, "010009000000").crypto)
    }

    @Test
    fun aCryptoExtensionWithoutADigestPluginOrWithAnUnknownOneIsRefused() {
        val key = "0001a1b2c3d4"
        // no plugin extension; a plugin extension with no PSET_DIGEST slot (PSET_HASH -> 1); a PSET_DIGEST slot naming digest plugin 1
        assertTrue(refused(0x0081, key).contains("crypto extension at 16 has no digest plugin"))
        assertTrue(refused(0x0091, "010004000100" + key).contains("crypto extension at 22 has no digest plugin"))
        assertTrue(refused(0x0091, "010009000100" + key).contains("crypto extension at 22 names digest plugin 1, which has no fipsize"))
    }

    @Test
    fun theHeirExtensionIsAPluginSetOfItsOwn() {
        // bits 0, 4, 8: the object's own set is empty; the heirs' set holds PSET_CREATE -> 4 and PSET_COMPRESSION -> 1
        val sd = extended(0x41ed, 2, 0x0111, "0000" + "02000d0004000a000100")
        val heir = sd.heir!!
        println("heir: ${heir.count} slots " + heir.slots.view.joinToString(", ") { "pset member ${it.member} -> plugin ${it.id}" } + "; own plugin set: ${sd.plugins!!.count} slots")
        assertEquals(0, sd.plugins!!.count)
        assertEquals(2, heir.count)
        assertEquals(4, heir.id(PSET_CREATE))
        assertEquals(GZIP1_COMPRESSION_ID, heir.compression)
        assertNull(sd.plugins!!.id(PSET_CREATE)) // the heirs' slots are not the object's own
        assertEquals(0, sd.rawExtensions.size)
        assertNull(extended(0x41ed, 2, 0x0011, "0000").heir)
    }

    @Test
    fun twoExtensionsAreReadInTheCsOrderFromWhereTheLastPresentOneEnded() {
        // bits 0, 2, 5: the large times lie first in the body, the flags after them; the absent extensions between and after take no bytes
        val sd = extended(0x81a4, 5, 0x0025, "0102030405060708090a0b0c" + "11223344")
        println("walk: starts ${sd.starts.toList()}; large times ${sd.largeTimes!!.let { "${it.atime} ${it.mtime} ${it.ctime}" }}; flags 0x${sd.flags!!.toString(16)}")
        assertEquals(_l[2, 16, 16, 28, 28, 28, 32, 32, 32, 32], sd.starts.toList())
        assertEquals(_l[0x04030201L, 0x08070605L, 0x0c0b0a09L], _l[sd.largeTimes!!.atime, sd.largeTimes!!.mtime, sd.largeTimes!!.ctime])
        assertEquals(0x44332211L, sd.flags)
        assertNull(sd.unix)
        assertNull(sd.symlinkTarget)
        assertNull(sd.plugins)
        assertNull(sd.crypto)
        assertNull(sd.heir)
        assertEquals(0, sd.rawExtensions.size)
    }

    @Test
    fun everyExtensionTheCLoadsIsFoundInOneWalkInBitOrder() {
        // bits 0 1 2 3 4 5 7 8 (not 6): unix stat, large times, symlink "ab" and its NUL, one plugin slot (PSET_DIGEST -> 0), flags, crypto (keysize 128, 4-byte key id), heir (PSET_CREATE -> 4)
        val times = "0102030405060708090a0b0c"
        val link = "616200"
        val plugins = "010009000000"
        val flags = "efbeadde"
        val crypto = "8000" + "99887766"
        val heir = "01000d000400"
        val sd = extended(0xa1ff, 2, 0x01bf, times + link + plugins + flags + crypto + heir)
        println("walk: starts ${sd.starts.toList()}; raw ${sd.rawExtensions.size} bytes")
        assertEquals(_l[2, 16, 44, 56, 59, 65, 69, 69, 75, 81], sd.starts.toList())
        assertEquals(81, sd.body.size)
        assertEquals(0x04030201L, sd.largeTimes!!.atime)
        assertEquals("ab", sd.symlinkTarget!!.text())
        assertEquals(1, sd.plugins!!.count)
        assertEquals(0, sd.plugins!!.id(PSET_DIGEST))
        assertEquals(0xdeadbeefL, sd.flags)
        assertEquals(128, sd.crypto!!.keysize)
        assertEquals(0x66, sd.crypto!!.keyid.u8(3))
        assertEquals(4, sd.heir!!.id(PSET_CREATE))
        assertEquals(1000L, sd.unix!!.uid)
        assertEquals(0, sd.rawExtensions.size)
    }

    @Test
    fun aTruncatedExtensionIsRefusedWithItsFieldAndBoundsNotShortRead() {
        // large times: 8 of 12 bytes, at 44..56 of a body of 52
        assertTrue(refused(0x0007, "0102030405060708").let { it.contains("large times extension at 44..56") && it.contains("body of 52 bytes") })
        // flags: 3 of 4 bytes
        assertTrue(refused(0x0021, "100000").let { it.contains("flags extension at 16..20") && it.contains("body of 19 bytes") })
        // symlink: size 9 and only 5 bytes after the light-weight extension, then exactly the target without its NUL, then a last byte that is not one
        assertTrue(refused(0x0009, "2f6574632f", size = 9, mode = 0xa1ff).let { it.contains("symlink's size 9 puts its NUL at 25") && it.contains("body of 21 bytes") })
        assertTrue(refused(0x0009, "2f6574632f6d6f7464", size = 9, mode = 0xa1ff).let { it.contains("symlink's size 9 puts its NUL at 25") && it.contains("body of 25 bytes") })
        assertTrue(refused(0x0009, "2f6574632f6d6f746478", size = 9, mode = 0xa1ff).let { it.contains("not zero terminated") && it.contains("byte 25 is 120") })
        // crypto: a 5-byte key id region of the 6 the digest plugin's fipsize makes, at 22..28 of a body of 27
        assertTrue(refused(0x0091, "010009000000" + "0001a1b2c3").let { it.contains("crypto extension at 22..28") && it.contains("body of 27 bytes") })
        // heir: two slots named, one there; the field is named heir, not plugin
        assertTrue(refused(0x0111, "0000" + "02000d000400").let { it.contains("heir extension at 18 holds 2 slots") && it.contains("to 28") && it.contains("has 24") })
    }
}
