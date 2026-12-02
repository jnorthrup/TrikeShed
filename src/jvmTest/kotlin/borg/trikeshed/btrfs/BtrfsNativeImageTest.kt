package borg.trikeshed.btrfs

import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The readers of the native format against what `mkfs.btrfs` of btrfs-progs v7.1 made with its default features. The resource is a 128 MiB image
 * (gzipped, 175,205 bytes) made by `truncate -s 128M img; mkfs.btrfs -q -f -r tree -L c83t img` over a tree of five files and three directories,
 * valid under `btrfs check --readonly --check-data-csum` (exit 0, "no error found"). The expected values are what `btrfs inspect-internal dump-super -f`
 * printed for it and what `sha256sum` and `stat` said of the tree's files.
 */
class BtrfsNativeImageTest {
    private fun image(): ByteArray = GZIPInputStream(javaClass.getResourceAsStream("/btrfs/mkfs-7.1-default.img.gz")!!).use { it.readBytes() }

    private fun volumeOf(bytes: ByteArray) = InMemoryVolume(4096, bytes.size / 4096L).also { volume -> runBlocking { volume.write(0, ByteBuffer.wrap(bytes)) } }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun uuid(bytes: List<UByte>): String = bytes.joinToString("") { "%02x".format(it.toInt()) }.let { h ->
        "${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20)}"
    }

    @Test
    fun aDefaultImageOfMkfsIsReadWithEveryFileItHeldAndNoOther() {
        val snapshot = runBlocking { BtrfsFilesystemImage.read(volumeOf(image())) }
        val held = mapOf(
            "small.txt" to (6 to "5891b5b522d5df086d0ff0b110fbd9d21bb4fc7163af34d08286a2e846f6be03"),
            "zero.bin" to (0 to "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
            "dir/page.bin" to (4096 to "ad7facb2586fc6e966c004d7d1d16b024f5805ff7cb47c7a85dabd8b48892ca7"),
            "dir/nonaligned.txt" to (8393 to "4343cf8601e3b60c73726c589c9d549a7ee8ff58544c12ac8bb722991b40b1da"),
            "dir/sub/mid.txt" to (72894 to "8b577a4eea2f0508b005db74583f418bc55c2ec7f68dc1261709d6837066a9d4"),
        )
        val files = snapshot.entries.filter { it.data != null }.associate { it.path to it.data!! }
        assertEquals(held.keys, files.keys)
        for ((path, expected) in held) {
            assertEquals(expected.first, files.getValue(path).size, "size of $path")
            assertEquals(expected.second, sha256(files.getValue(path)), "sha256 of $path")
        }
        assertEquals(setOf("dir", "dir/sub", "empty"), snapshot.entries.filter { it.data == null }.map { it.path }.toSet())
        assertEquals("c83t", snapshot.label)
        assertEquals(9uL, snapshot.generation)
    }

    @Test
    fun theSuperblockAndItsSystemChunkAreWhatDumpSuperPrints() {
        val sector = image().copyOfRange(65536, 65536 + 4096)
        // dump-super prints the four stored bytes in disk order ("csum 0x1375603e [match]"), the CRC32C of the other 4064 bytes read as a little-endian number
        assertContentEquals(byteArrayOf(0x13, 0x75, 0x60, 0x3e), sector.copyOfRange(0, 4))
        assertEquals(0x3e607513u, BtrfsDisk.crc(sector, 32).inv().toUInt())
        val sb = BtrfsSuperblock.parse(sector)
        assertEquals(65536uL, sb.bytenr)
        assertEquals(1uL, sb.flags)
        assertEquals(BTRFS_MAGIC, sb.magic)
        assertEquals("6337f1c6-7254-41d2-b15d-93233fd3bb0a", uuid(sb.fsid))
        assertEquals("c83t", sb.label)
        assertEquals(9uL, sb.generation)
        assertEquals(30523392uL, sb.root)
        assertEquals(22036480uL, sb.chunkRoot)
        assertEquals(0, sb.rootLevel)
        assertEquals(0, sb.chunkRootLevel)
        assertEquals(0uL, sb.logRoot)
        assertEquals(0uL, sb.logRootTransid)
        assertEquals(134217728uL, sb.totalBytes)
        assertEquals(253952uL, sb.bytesUsed)
        assertEquals(4096u, sb.sectorSize)
        assertEquals(16384u, sb.nodeSize)
        assertEquals(1uL, sb.numDevices)
        assertEquals(1uL, sb.deviceId)
        assertEquals(0xbuL, sb.compatRoFlags)
        assertEquals(0x361uL, sb.incompatFlags)
        assertEquals(129, sb.systemChunks.size)
        val key = BtrfsDisk.key(sb.systemChunks, 0)
        assertEquals(BtrfsKey(256uL, BTRFS_KEY_TYPE_CHUNK_ITEM, 22020096uL), key, "key (FIRST_CHUNK_TREE CHUNK_ITEM 22020096)")
        val chunk = BtrfsChunkTree.decode(sb.systemChunks.copyOfRange(17, sb.systemChunks.size))
        assertEquals(8388608uL, chunk.length)
        assertEquals(2uL, chunk.owner)
        assertEquals(65536uL, chunk.stripeLength)
        assertEquals(0x2uL or CHUNK_DUP, chunk.type, "SYSTEM|DUP")
        assertEquals(4096u, chunk.sectorSize)
        assertEquals(2.toUShort(), chunk.numStripes)
        assertEquals(1.toUShort(), chunk.subStripes)
        assertEquals(listOf(1uL to 22020096uL, 1uL to 30408704uL), chunk.stripes.map { it.devid to it.offset })
        for (stripe in chunk.stripes) assertEquals("ffc25619-939e-49f7-a034-0a1024b2d919", uuid(stripe.uuid))
    }

    @Test
    fun aReadOnlyCompatibilityBitNobodySupportsIsStillRefused() {
        val bytes = image()
        val sector = bytes.copyOfRange(65536, 65536 + 4096)
        BtrfsDisk.put(sector, 180, 0xbuL or 0x4uL)
        BtrfsDisk.checksum(sector)
        sector.copyInto(bytes, 65536)
        val refused = assertFailsWith<IllegalArgumentException> { runBlocking { BtrfsFilesystemImage.read(volumeOf(bytes)) } }
        assertEquals("Unsupported Btrfs read-only compatibility flags: 15", refused.message)
        assertContentEquals(sector.copyOfRange(0, 4), bytes.copyOfRange(65536, 65536 + 4), "the superblock checksum was recomputed, so the refusal is the flag and not the checksum")
    }
}
