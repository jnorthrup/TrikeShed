package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Reiser4SuperblockTest {
    @Test
    fun theMasterRecordParses() {
        val m = Reiser4MasterSuper.parse(masterRecord().toSeries())
        assertEquals(FORMAT40_ID, m.diskPluginId)
        assertEquals(4096, m.blockSize)
        assertEquals(77L, m.diskmap)
        assertEquals(16, m.uuid.size)
        assertEquals(0xa0.toByte(), m.uuid[0])
        assertTrue(m.label.size == 16 && m.label[0] == 'l'.code.toByte())
        assertEquals(65536L + 4096, m.format40Offset)
        assertTrue(m.magic.isAscii("ReIsEr4" + "\u0000".repeat(9)))
    }

    @Test
    fun theFormat40RecordParses() {
        val f = Reiser4Format40Super.parse(format40Record().toSeries())
        assertEquals(100000L, f.blockCount)
        assertEquals(99000L, f.freeBlocks)
        assertEquals(33L, f.rootBlock)
        assertEquals(4242L, f.oid)
        assertEquals(17L, f.fileCount)
        assertEquals(5L, f.flushes)
        assertEquals(0xcafeL, f.mkfsId)
        assertEquals(3, f.treeHeight)
        assertEquals(2L, f.version)
        assertEquals(1, f.nodePluginId)
        assertTrue(f.largeKeys)
    }

    @Test
    fun theBackupFlagIsNotAVersion() {
        val f = Reiser4Format40Super.parse(format40Record(version = 2L or (1L shl 31)).toSeries())
        assertEquals(2L, f.version)
    }

    @Test
    fun aWrongMagicIsRefused() {
        assertFailsWith<IllegalArgumentException> { Reiser4MasterSuper.parse(masterRecord(magic = "ReIsEr5").toSeries()) }
        assertFailsWith<IllegalArgumentException> { Reiser4MasterSuper.parse(masterRecord(magic = "ReIsEr4X").toSeries()) }
        assertFailsWith<IllegalArgumentException> { Reiser4Format40Super.parse(format40Record(magic = "ReIsEr40FoRmAx").toSeries()) }
    }

    @Test
    fun anUnsupportedVersionOrLayoutIsRefused() {
        assertFailsWith<IllegalArgumentException> { Reiser4Format40Super.parse(format40Record(version = 3).toSeries()) }
        assertFailsWith<IllegalArgumentException> { Reiser4MasterSuper.parse(masterRecord(pluginId = 1).toSeries()) }
    }

    @Test
    fun aTruncatedRecordIsRefused() {
        assertFailsWith<IllegalArgumentException> { Reiser4MasterSuper.parse(masterRecord().copyOf(59).toSeries()) }
        assertFailsWith<IllegalArgumentException> { Reiser4Format40Super.parse(format40Record().copyOf(100).toSeries()) }
    }

    @Test
    fun aMasterWithAnOddBlockSizeIsRefused() {
        val odd = masterRecord().also { it.putLe(18, 4000, 2) }
        assertFailsWith<IllegalArgumentException> { Reiser4MasterSuper.parse(odd.toSeries()) }
        assertFalse(Reiser4MasterSuper.parse(masterRecord(blockSize = 1024).toSeries()).blockSize == 4096)
    }

    @Test
    fun theMasterOfARealMkfsImageReadsAsDformatSays() {
        val m = Reiser4MasterSuper.parse(realMaster().toSeries())
        assertEquals(FORMAT40_ID, m.diskPluginId)
        assertEquals(4096, m.blockSize)
        assertEquals(0L, m.diskmap)
        assertEquals(hex("163e93e1c56648ca867ac55ad5229e41").toList(), (0 until 16).map { m.uuid[it] })
        assertTrue((0 until 16).all { m.label[it] == 0.toByte() })
        assertEquals(69632L, m.format40Offset)
    }

    @Test
    fun theFormat40OfARealMkfsImageReadsAsDiskFormat40Says() {
        val f = Reiser4Format40Super.parse(realFormat40().toSeries())
        assertEquals(8192L, f.blockCount) // 32 MiB of 4096
        assertEquals(0x1fe7L, f.freeBlocks)
        assertEquals(23L, f.rootBlock)
        assertEquals(0x10000L, f.oid)
        assertEquals(1L, f.fileCount)
        assertEquals(0L, f.flushes)
        assertEquals(0x1b67e546L, f.mkfsId)
        assertEquals(2, f.treeHeight)
        assertEquals(1L, f.flags)
        assertTrue(f.largeKeys)
        assertEquals(2L, f.version)
        assertEquals(Reiser4NodeKind.NODE40.pluginId, f.nodePluginId)
    }
}
