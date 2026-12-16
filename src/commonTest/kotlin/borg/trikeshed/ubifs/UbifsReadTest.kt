package borg.trikeshed.ubifs

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.Volume
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The read path over a Volume, from a key to an inode's data. The index of the fixture is a root over two leaf nodes: inode 70 (10000 bytes: block 0
 * "hello, ubifs", block 1 no node at all, block 2 "tail") and inode 71 (5 bytes, "world"). A data node's key is (inum, DATA, block), its size says how
 * many of the block's 4096 bytes it holds.
 */
class UbifsReadTest {
    fun refusal(body: () -> Unit): String = assertFailsWith<IllegalArgumentException> { body() }.message!!

    fun image(edit: ByteArray.() -> Unit = {}): UbifsImage = runBlocking { UbifsImage.open(ubifsVolume(ubifsBytes(edit)), LEB_BYTES) }

    fun UbifsImage.found(key: UbifsKey): UbifsBranch? = runBlocking { lookup(key) }

    @Test
    fun aVolumeReadIsWholeBlocksCutToTheRunAndHeldToTheVolume() {
        val volume = ubifsVolume()
        val size = volume.blockSize.toLong() * volume.capacity
        assertContentEquals(MST_1.copyOfRange(4, 12), runBlocking { volume.readBytes(at(1, 4).toLong(), 8) }, "a run that starts inside a block")
        assertEquals(4, runBlocking { volume.readBytes(size - 4, 4) }.size, "the last bytes of the volume")
        assertTrue("outside the volume" in refusal { runBlocking { volume.readBytes(size - 3, 4) } })
        assertTrue("outside the volume" in refusal { runBlocking { volume.readBytes(-1, 4) } })
        assertTrue("outside the volume" in refusal { runBlocking { volume.readBytes(0, -1) } })
        val short = object : Volume {
            override val blockSize = 512
            override val capacity = 4L
            override suspend fun read(lba: Long, count: Int): ByteBuffer = ByteBuffer.wrap(ByteArray(10))
            override suspend fun write(lba: Long, data: ByteBuffer) = Unit
            override suspend fun sync() = Unit
        }
        assertTrue("short volume read: 10 of 512 bytes" in refusal { runBlocking { short.readBytes(0, 512) } })
    }

    @Test
    fun theVolumeOpensOnItsSuperblockAndMasterNode() {
        val image = image()
        println("opened: ${image.sb.lebCnt} LEBs of ${image.sb.lebSize}, root of the index at LEB ${image.master.rootLnum}:${image.master.rootOffs}, ${image.lpt.pnodeCnt} LPT pnodes")
        assertEquals(18, image.sb.lebCnt); assertEquals(15360, image.sb.lebSize); assertEquals(8, image.master.rootLnum)
        assertEquals(1, image.lpt.lptHght)
    }

    @Test
    fun theIndexFindsAnInodesNodesByKey() {
        val image = image()
        val ino = assertNotNull(image.found(UbifsKey.ino(70)))
        assertEquals(9, ino.lnum); assertEquals(0, ino.offs); assertEquals(160, ino.len); assertEquals(UbifsKey.ino(70), ino.key)
        val d0 = assertNotNull(image.found(UbifsKey.data(70, 0)))
        assertEquals(9, d0.lnum); assertEquals(160, d0.offs); assertEquals(60, d0.len)
        val d2 = assertNotNull(image.found(UbifsKey.data(70, 2)))
        assertEquals(224, d2.offs); assertEquals(52, d2.len)
        val other = assertNotNull(image.found(UbifsKey.data(71, 0)))
        assertEquals(440, other.offs); assertEquals(53, other.len)
        assertEquals(280, assertNotNull(image.found(UbifsKey.ino(71))).offs, "the second leaf, through the root's second branch")
    }

    @Test
    fun aKeyThatIsNotInTheIndexIsNotFound() {
        val image = image()
        assertNull(image.found(UbifsKey.data(70, 1)), "block 1 of inode 70 has no node: a hole")
        assertNull(image.found(UbifsKey.ino(69)), "before the first key")
        assertNull(image.found(UbifsKey.ino(72))); assertNull(image.found(UbifsKey.data(71, 1)))
    }

    @Test
    fun aHashedKeyIsRefusedBecauseItsCollisionsAreSettledByName() {
        val image = image()
        assertTrue("hashed or invalid key" in refusal { image.found(UbifsKey(1, (2L shl UBIFS_S_KEY_BLOCK_BITS) or 7)) })
        assertTrue("hashed or invalid key" in refusal { image.found(UbifsKey(1, 6L shl UBIFS_S_KEY_BLOCK_BITS)) })
    }

    @Test
    fun anInodeNodeDecodes() {
        val image = image()
        val ino = assertNotNull(runBlocking { image.inode(70) })
        assertEquals(10000L, ino.size); assertEquals(1L, ino.nlink); assertEquals(1000L, ino.uid); assertEquals(100L, ino.gid)
        assertEquals(0x81a4L, ino.mode, "0100644"); assertTrue(ino.regular); assertEquals(0, ino.dataLen); assertEquals(0, ino.comprType)
        assertEquals(1700000000L, ino.atimeSec); assertEquals(1700000002L, ino.mtimeSec)
        assertEquals(5L, assertNotNull(runBlocking { image.inode(71) }).size)
        assertNull(runBlocking { image.inode(99) })
    }

    @Test
    fun aDataNodeHoldsItsBlocksBytesAsASliceOfTheNode() {
        val image = image()
        val d0 = assertNotNull(runBlocking { image.dataNode(70, 0) })
        assertEquals(UbifsKey.data(70, 0), d0.key); assertEquals(12, d0.size); assertEquals(UbifsCompr.UBIFS_COMPR_NONE.compr, d0.comprType)
        assertContentEquals("hello, ubifs".encodeToByteArray(), d0.bytes().toArray())
        assertEquals(12, d0.data.size, "the node's 60 bytes less its 48-byte header")
        assertContentEquals("tail".encodeToByteArray(), assertNotNull(runBlocking { image.dataNode(70, 2) }).bytes().toArray())
        assertNull(runBlocking { image.dataNode(70, 1) })
    }

    @Test
    fun aFilesBlocksAreItsDataNodesAndZerosForAHole() {
        val image = image()
        val blocks = runBlocking { image.blocks(70) }
        println("inode 70: ${blocks.size} blocks of ${blocks.view.map { it.size }}")
        assertEquals(3, blocks.size)
        assertEquals(4096, blocks[0].size); assertEquals(4096, blocks[1].size); assertEquals(1808, blocks[2].size, "10000 - 2 x 4096")
        assertContentEquals("hello, ubifs".encodeToByteArray(), blocks[0][0 until 12].toArray())
        assertTrue(blocks[0][12 until 4096].view.all { it == 0.toByte() }, "a short block is zero to its end")
        assertTrue(blocks[1].view.all { it == 0.toByte() }, "block 1 has no node: a hole")
        assertContentEquals("tail".encodeToByteArray(), blocks[2][0 until 4].toArray())
        assertTrue(blocks[2][4 until 1808].view.all { it == 0.toByte() })
        val small = runBlocking { image.blocks(71) }
        assertEquals(1, small.size); assertContentEquals("world".encodeToByteArray(), small[0].toArray())
    }

    @Test
    fun aReadIsRefusedForAMissingInodeAKindThatHasNoBlocksAndAnEncryptedOne() {
        assertTrue("no inode node of inode 99 in the index" in refusal { runBlocking { image().blocks(99) } })
        val dir = image { INO_70.copyOf().also { it.putLe32(104, 0x41ed) }.sealed().copyInto(this, at(9)) }
        assertTrue("inode 70 is not a regular file: mode 0x41ed" in refusal { runBlocking { dir.blocks(70) } })
        val crypt = image { INO_70.copyOf().also { it.putLe32(108, UBIFS_CRYPT_FL) }.sealed().copyInto(this, at(9)) }
        assertTrue("inode 70 is encrypted" in refusal { runBlocking { crypt.blocks(70) } })
    }

    @Test
    fun anInodeNodeIsRefusedForItsKeySizeCompressionAndData() {
        fun inode(edit: ByteArray.() -> Unit) = refusal { runBlocking { image { INO_70.copyOf().also { it.edit() }.sealed().copyInto(this, at(9)) }.inode(70) } }
        assertTrue("bad key in node at LEB 9:0" in inode { putLe32(24, 99) })
        assertTrue("inode is too large" in inode { putLe32(52, 0x1000) })
        assertTrue("unknown compression type 4" in inode { putLe16(132, 4) })
        assertEquals("bad inode 70 at LEB 9:0: data_len 5000", inode { putLe32(112, 5000) })
        assertEquals("bad inode 70 at LEB 9:0: data_len -2147483648", inode { putLe32(112, 0x80000000L) })
        assertTrue("data_len 4 runs past the node's 160 bytes" in inode { putLe32(112, 4) })
    }

    @Test
    fun aNodeTheIndexPointsAtIsHeldToItsCrcLengthAndKey() {
        fun blocks(edit: ByteArray.() -> Unit) = refusal { runBlocking { image(edit).blocks(70) } }
        assertTrue("bad CRC" in blocks { this[at(9, 170)] = 0x58 }, "a flipped data byte")
        assertTrue("bad key in node at LEB 9:160: looked for" in blocks { DATA_70_0.copyOf().also { it.putLe32(28, 0x20000001L) }.sealed().copyInto(this, at(9, 160)) }, "block 0's node says it is block 1")
        assertTrue("bad node length 53, expected 60 at LEB 9:160" in blocks { DATA_71_0.copyInto(this, at(9, 160)) })
        assertTrue("bad node type (1 but expected 0 UBIFS_INO_NODE) at LEB 9:0" in blocks { DATA_70_0.copyInto(this, at(9, 0)) }, "a data node where the index says inode")
    }

    @Test
    fun aDataNodeIsHeldToItsSizeCompressionAndLength() {
        fun data(edit: ByteArray.() -> Unit): UbifsDataNode = runBlocking { image { DATA_70_0.copyOf().also { it.edit() }.sealed().copyInto(this, at(9, 160)) }.dataNode(70, 0)!! }
        assertEquals("bad data node (block 0 of inode 70 at LEB 9:160): size 5000", refusal { data { putLe32(40, 5000) }.bytes() })
        assertEquals("bad data node (block 0 of inode 70 at LEB 9:160): size 0", refusal { data { putLe32(40, 0) }.bytes() })
        assertEquals("bad data node (block 0 of inode 70 at LEB 9:160): size -1", refusal { data { putLe32(40, 0xFFFFFFFFL) }.bytes() })
        assertTrue("invalid compression type 9" in refusal { data { putLe16(44, 9) }.bytes() })
        assertTrue("12 bytes of data, size 11" in refusal { data { putLe32(40, 11) }.bytes() })
        assertFailsWith<NotImplementedError> { data { putLe16(44, 2) }.bytes() }.let { assertTrue("UBIFS_COMPR_ZLIB data is decompressed by its registered compressor" in it.message!!) }
    }

    @Test
    fun anInodeNodeParsedDirectlyIsHeldToItsTypeKeyAndDataLen() {
        val leb = erased(LEB_BYTES).also { INO_70.copyInto(it); CS_NODE.copyInto(it, 256) }.toSeries()
        assertTrue("is UBIFS_CS_NODE, not UBIFS_INO_NODE" in refusal { UbifsIno.parse(UbifsNode.cut(leb, 9, 256), 70) })
        assertTrue("bad key in inode 71 at LEB 9:0" in refusal { UbifsIno.parse(UbifsNode.cut(leb, 9, 0), 71) })
        // a node of 168 bytes carrying 4 bytes of data: allowed on an extended attribute's inode, refused on a regular file
        fun carrying(flags: Long): UbifsNode {
            val bytes = (INO_70 + ByteArray(8)).also { it.putLe32(16, 168); it.putLe32(112, 4); it.putLe32(108, flags) }.sealed()
            return UbifsNode.cut(erased(LEB_BYTES).also { bytes.copyInto(it) }.toSeries(), 9, 0)
        }
        assertTrue("a regular file with data_len 4" in refusal { UbifsIno.parse(carrying(0), 70) })
        assertContentEquals(ByteArray(4), UbifsIno.parse(carrying(UBIFS_XATTR_FL), 70).data.toArray())
    }

    @Test
    fun aLebAndAnodeWindowAreHeldToTheVolumeAndTheLeb() {
        val image = image()
        assertEquals(LEB_BYTES, runBlocking { image.leb(17) }.size)
        for (lnum in s_[-1, 18, 19, 99]) assertTrue("is not one of the 18 LEBs of the volume" in refusal { runBlocking { image.leb(lnum) } }, "LEB $lnum")
        assertEquals(24, runBlocking { image.window(9, 0, 24) }.size)
        assertTrue("outside the volume" in refusal { runBlocking { image.window(18, 0, 24) } })
        assertTrue("outside the volume" in refusal { runBlocking { image.window(-1, 0, 24) } })
        assertTrue("outside the volume" in refusal { runBlocking { image.window(9, -8, 24) } })
        assertTrue("outside the volume" in refusal { runBlocking { image.window(9, 0, -1) } })
        assertTrue("outside the volume" in refusal { runBlocking { image.window(9, 15350, 24) } })
        assertEquals(10, runBlocking { image.pieces(5, 15350, 10) }.size)
        assertTrue("outside the volume" in refusal { runBlocking { image.pieces(18, 0, 10) } })
        assertTrue("outside the volume" in refusal { runBlocking { image.pieces(-1, 0, 10) } })
        assertTrue("outside the volume" in refusal { runBlocking { image.pieces(5, -1, 10) } })
        assertTrue("outside the volume" in refusal { runBlocking { image.pieces(5, 15355, 10) } })
    }

    @Test
    fun anIndexLevelThatDoesNotDescendEndsTheWalkAtTheCSAssertionNotInALoop() {
        // leaf A made a level-1 node under a level-1 root: the C asserts a child is one level down; the walk stops instead of treating inodes as index nodes
        val image = image { IDX_LEAF_A.copyOf().also { it.putLe16(26, 1) }.sealed().copyInto(this, at(8, 72)) }
        assertTrue("is level 1, not under its parent's level 1" in refusal { image.found(UbifsKey.ino(70)) })
    }

    @Test
    fun anIndexNodeWithNoBranchesEndsTheWalkWithARefusal() {
        val empty = image { IDX_LEAF_A.copyOf().also { it.putLe16(24, 0) }.sealed().copyInto(this, at(8, 72)) }
        assertTrue("has no branches" in refusal { empty.found(UbifsKey.ino(70)) })
    }

    @Test
    fun theImageIsRefusedWhenItsSuperblockOrMasterIsNot() {
        assertTrue("bad CRC" in refusal { image { this[at(0, 100)] = 1 } })
        assertTrue("master area needs recovery" in refusal { image { erased(LEB_BYTES).copyInto(this, at(2)) } })
        assertTrue("LEB size mismatch" in refusal { runBlocking { UbifsImage.open(ubifsVolume(), 16384) } })
        assertFalse(image().sb.authenticated)
    }
}
