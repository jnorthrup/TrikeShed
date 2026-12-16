package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ctail item and the disk cluster it makes. The real image has no ctail (it has no file at all), so every item here is built by
 * hand from ctail.h and the format comment in cryptcompress.c: a d8 cluster_shift and the units; a cluster's stored bytes are the
 * transformed ones and, when that made them fewer than the logical cluster, a d32 little-endian adler32 of them. The transformed
 * bytes are "Wikipedia", whose adler32 is the worked example of the algorithm's Wikipedia article, 0x11E60398 - a value from outside
 * this code. The inflate is a stub that records its call: nothing here decompresses.
 */
class Reiser4CtailTest {
    val wiki = "Wikipedia".encodeToByteArray()
    val wikiSum = 0x11E60398L

    fun body(offset: Long, objectId: Long = 9) = Reiser4Key.of(7, Reiser4ItemType.BODY, objectId, offset, large = true)

    fun ctail(offset: Long, shift: Int, units: ByteArray, objectId: Long = 9): Reiser4Item =
        item(body(offset, objectId), CTAIL_ID, ByteArray(1 + units.size).also { it[0] = shift.toByte(); units.copyInto(it, 1) })

    /** The transformed bytes and their checksum, as a disk cluster stores a compressed logical cluster. */
    fun stored(transformed: ByteArray = wiki, sum: Long = wikiSum): ByteArray = ByteArray(transformed.size + 4).also { transformed.copyInto(it); it.putLe(transformed.size, sum, 4) }

    fun items(vararg parts: Reiser4Item): Series<Reiser4Item> = parts.size j parts::get

    fun Series<Byte>.hex(): String = view.joinToString(" ") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    /** Answers [answer] and records what it was asked. */
    class Inflate(val answer: ByteArray) {
        var calls = 0
        var kind = -1
        var input = ""

        suspend fun inflate(kind: CompressionId, bytes: ByteArray): ByteArray {
            calls++
            this.kind = kind
            input = bytes.decodeToString()
            return answer
        }
    }

    val file = "the file's bytes!!!".encodeToByteArray() // 19 bytes

    fun refused(vararg parts: String, block: () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException> { block() }
        for (p in parts) assertTrue(e.message!!.contains(p), "message '${e.message}' lacks '$p'")
    }

    fun naiveAdler32(b: ByteArray): Long {
        var s1 = 1L
        var s2 = 0L
        for (x in b) {
            s1 = (s1 + (x.toLong() and 0xff)) % 65521
            s2 = (s2 + s1) % 65521
        }
        return (s2 shl 16) or s1
    }

    @Test
    fun adler32IsTheKnownValueAndSurvivesTheReductionBlocks() {
        assertEquals(wikiSum, wiki.toSeries().adler32())
        assertEquals(1L, ByteArray(0).toSeries().adler32())
        val long = ByteArray(2 * ADLER_NMAX + 77) { (0xff - it % 3).toByte() }
        assertEquals(naiveAdler32(long), long.toSeries().adler32())
    }

    @Test
    fun aCtailItemDecodesToItsClusterShiftAndItsUnits() {
        val c = Reiser4Ctail.parse(ctail(8192, 12, wiki))
        println("ctail: key ${c.key} cluster_shift ${c.shift} unprepped ${c.unprepped} units '${c.units.text()}' (${c.units.size})")
        assertEquals(12, c.shift)
        assertTrue(!c.unprepped)
        assertEquals("Wikipedia", c.units.text())
        assertEquals(8192L, c.key.offset)
    }

    @Test
    fun anUnpreppedCtailIsOneUnitUnderTheMagicShift() {
        val c = Reiser4Ctail.parse(ctail(0, UCTAIL_SHIFT, ByteArray(1)))
        assertTrue(c.unprepped)
        assertEquals(1, c.units.size)
        refused("unprepped", "1 unit, not 2") { Reiser4Ctail.parse(ctail(0, UCTAIL_SHIFT, ByteArray(2))) }
        refused("unprepped", "no disk cluster") { Reiser4DiskCluster.of(items(ctail(0, UCTAIL_SHIFT, ByteArray(1))), LZO1_COMPRESSION_ID, 4096) }
    }

    @Test
    fun aCompressedClusterDecodesToItsKindChecksumAndUnitsAndInflatesOnce() = runBlocking {
        val cluster = Reiser4DiskCluster.of(items(ctail(8192, 12, stored())), GZIP1_COMPRESSION_ID, file.size)
        val hook = Inflate(file)
        println("disk cluster: kind ${cluster.kind} shift ${cluster.shift} logical ${cluster.logicalBytes} stored ${cluster.stored.size} " +
            "compressed ${cluster.compressed} transformed '${cluster.transformed.text()}' checksum ${cluster.checksum!!.hex()} units ${cluster.units.size}")
        assertEquals(GZIP1_COMPRESSION_ID, cluster.kind)
        assertTrue(cluster.compressed)
        assertEquals("Wikipedia", cluster.transformed.text())
        assertEquals("98 03 e6 11", cluster.checksum!!.hex()) // 0x11E60398, little-endian
        assertEquals(1, cluster.units.size)
        val bytes = cluster.bytes(hook::inflate)
        println("inflate: ${hook.calls} call, kind ${hook.kind}, asked '${hook.input}', answered '${bytes.text()}'")
        assertEquals(1, hook.calls)
        assertEquals(GZIP1_COMPRESSION_ID, hook.kind)
        assertEquals("Wikipedia", hook.input) // the transformed bytes, the checksum already taken off
        assertEquals("the file's bytes!!!", bytes.text())
    }

    @Test
    fun aClusterOfTwoItemsIsOneStoredRunOfTheirUnits() = runBlocking {
        val all = stored()
        val head = all.copyOfRange(0, 5)
        val tail = all.copyOfRange(5, all.size)
        val cluster = Reiser4DiskCluster.of(items(ctail(8192, 12, head), ctail(8192 + 5, 12, tail)), ZSTD1_COMPRESSION_ID, file.size)
        val hook = Inflate(file)
        assertEquals(2, cluster.units.size)
        assertEquals("Wikipedia", cluster.transformed.text())
        assertEquals("the file's bytes!!!", cluster.bytes(hook::inflate).text())
        assertEquals(1, hook.calls)
        assertEquals(ZSTD1_COMPRESSION_ID, hook.kind)
    }

    @Test
    fun aClusterStoredAsLongAsItsLogicalClusterIsNotInflated() = runBlocking {
        val cluster = Reiser4DiskCluster.of(items(ctail(0, 12, file)), LZO1_COMPRESSION_ID, file.size)
        val hook = Inflate(ByteArray(0))
        assertTrue(!cluster.compressed)
        assertNull(cluster.checksum)
        assertEquals("the file's bytes!!!", cluster.bytes(hook::inflate).text())
        assertEquals(0, hook.calls)
    }

    @Test
    fun aKindThisCodeDoesNotKnowIsAnsweredAndPassedToTheHook() = runBlocking {
        val cluster = Reiser4DiskCluster.of(items(ctail(4096, 12, stored())), 9, file.size)
        val hook = Inflate(file)
        assertEquals(9, cluster.kind)
        assertEquals("the file's bytes!!!", cluster.bytes(hook::inflate).text())
        assertEquals(9, hook.kind)
    }

    @Test
    fun aFilesCompressionPluginIsTheKindItsPluginSetNames() {
        // a plugin extension of two slots, built by hand: PSET_CLUSTER = 4K and PSET_COMPRESSION = gzip1
        val ext = ByteArray(2 + 2 * 4).also { it.putLe(0, 2, 2); it.putLe(2, PSET_CLUSTER.toLong(), 2); it.putLe(4, 4, 2); it.putLe(6, PSET_COMPRESSION.toLong(), 2); it.putLe(8, GZIP1_COMPRESSION_ID.toLong(), 2) }
        val sd = Reiser4StatData.parse(item(statKey(7, 9), STATIC_STAT_DATA_ID, statDataBody(0x81a4, 1, 20, mask = 0x0013, extension = ext)))
        assertEquals(GZIP1_COMPRESSION_ID, sd.plugins!!.compression)
        val none = ByteArray(2 + 4).also { it.putLe(0, 1, 2); it.putLe(2, PSET_CLUSTER.toLong(), 2); it.putLe(4, 4, 2) }
        assertNull(Reiser4StatData.parse(item(statKey(7, 9), STATIC_STAT_DATA_ID, statDataBody(0x81a4, 1, 20, mask = 0x0013, extension = none))).plugins!!.compression)
    }

    @Test
    fun aTruncatedCtailItemIsRefusedWithTheFieldAndTheBounds() {
        refused("cluster_shift byte at 0", "at least one unit from 1", "2 bytes, not 0") { Reiser4Ctail.parse(item(body(0), CTAIL_ID, ByteArray(0))) }
        refused("cluster_shift byte at 0", "2 bytes, not 1") { Reiser4Ctail.parse(item(body(0), CTAIL_ID, ByteArray(1) { 12 })) }
    }

    @Test
    fun aClusterShiftNoClusterPluginHasIsRefused() {
        refused("cluster_shift 11 is outside 12..16") { Reiser4Ctail.parse(ctail(0, 11, wiki)) }
        refused("cluster_shift 17 is outside 12..16") { Reiser4Ctail.parse(ctail(0, 17, wiki)) }
        refused("not a file-body key") { Reiser4Ctail.parse(item(statKey(7, 9), CTAIL_ID, ByteArray(3) { 12 })) }
        refused("not the ctail plugin") { Reiser4Ctail.parse(item(body(0), FORMATTING_ID, ByteArray(3) { 12 })) }
    }

    @Test
    fun itemsThatAreNotOneClusterAreRefused() {
        val at = 8192L
        refused("not on a boundary of the 4096-byte cluster") { Reiser4DiskCluster.of(items(ctail(at + 1, 12, stored())), LZO1_COMPRESSION_ID, 20) }
        refused("does not continue the cluster at ${at + 5}") { Reiser4DiskCluster.of(items(ctail(at, 12, ByteArray(5)), ctail(at + 6, 12, ByteArray(8))), LZO1_COMPRESSION_ID, 20) }
        refused("cluster_shift 13, the cluster's is 12") { Reiser4DiskCluster.of(items(ctail(at, 12, ByteArray(5)), ctail(at + 5, 13, ByteArray(8))), LZO1_COMPRESSION_ID, 20) }
        refused("not of the cluster's object") { Reiser4DiskCluster.of(items(ctail(at, 12, ByteArray(5)), ctail(at + 5, 12, ByteArray(8), objectId = 10)), LZO1_COMPRESSION_ID, 20) }
        refused("at least one ctail item") { Reiser4DiskCluster.of(items(), LZO1_COMPRESSION_ID, 20) }
    }

    @Test
    fun aTruncatedClusterIsRefusedNotShortRead() {
        // compressed (3 stored < 20 logical) but with no room for the 4-byte checksum and a byte it covers
        refused("3 bytes has no room for its 4-byte checksum") { Reiser4DiskCluster.of(items(ctail(0, 12, ByteArray(3))), LZO1_COMPRESSION_ID, 20) }
        // the checksum and nothing it covers: cryptcompress.c asserts tc->len > DC_CHECKSUM_SIZE
        refused("4 bytes has no room for its 4-byte checksum") { Reiser4DiskCluster.of(items(ctail(0, 12, ByteArray(4))), LZO1_COMPRESSION_ID, 20) }
        refused("stores 21 bytes, more than its logical cluster's 20") { Reiser4DiskCluster.of(items(ctail(0, 12, ByteArray(21))), LZO1_COMPRESSION_ID, 20) }
        refused("logical cluster of 4097 bytes is outside 1..4096") { Reiser4DiskCluster.of(items(ctail(0, 12, stored())), LZO1_COMPRESSION_ID, 4097) }
    }

    @Test
    fun aWrongChecksumIsRefusedBeforeTheHookIsAsked() = runBlocking {
        val cluster = Reiser4DiskCluster.of(items(ctail(0, 12, stored(sum = wikiSum + 1))), LZO1_COMPRESSION_ID, file.size)
        val hook = Inflate(file)
        val e = assertFailsWith<IllegalArgumentException> { cluster.bytes(hook::inflate) }
        println("refused: ${e.message}")
        assertTrue(e.message!!.contains("0x11e60399") && e.message!!.contains("0x11e60398"))
        assertEquals(0, hook.calls)
    }

    @Test
    fun anInflateThatAnswersTheWrongLengthIsRefused() = runBlocking {
        val cluster = Reiser4DiskCluster.of(items(ctail(0, 12, stored())), LZO1_COMPRESSION_ID, file.size)
        val e = assertFailsWith<IllegalArgumentException> { cluster.bytes(Inflate(ByteArray(5))::inflate) }
        assertTrue(e.message!!.contains("answered 5 bytes for a logical cluster of 19"))
    }
}
