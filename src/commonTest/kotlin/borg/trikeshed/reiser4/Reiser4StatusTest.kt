package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.InMemoryVolume
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The status block (status_flags.h): the magic "ReiSeR4StATusBl" and its NUL, d64 status, d64 extended_status, ten d64 of stacktrace, a
 * 256-byte texterror; 368 bytes at master + 5. The real image's is the magic and zeros: status OK. The transaction manager reads
 * nothing of its own from the disk (txnmgr.c reiser4_init_txnmgr: id_count = 1), so this block and the journal's are what the mount's
 * read side holds, and format40's `flushes` and `mkfs_id`, read since the first milestone.
 */
class Reiser4StatusTest {
    /** A status block built from the C's layout, in a block of 4096. */
    fun statusRecord(status: Long = 0, extended: Long = 0, stack: Series<Long> = emptySeriesOf(), text: String = "", magic: String = "ReiSeR4StATusBl") = ByteArray(4096).also {
        it.putAscii(0, magic)
        it.putLe(16, status, 8)
        it.putLe(24, extended, 8)
        for ((k, w) in stack.view.withIndex()) it.putLe(32 + 8 * k, w, 8)
        it.putAscii(112, text)
    }

    fun refused(vararg parts: String, block: () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException> { block() }
        for (p in parts) assertTrue(e.message!!.contains(p), "message '${e.message}' lacks '$p'")
    }

    @Test
    fun theRealImagesStatusBlockIsTheMagicAndZerosStatusOk() = runBlocking {
        val image = Reiser4Image.open(realVolume())
        val status = image.status()
        println("status block at ${image.masterBlock + STATUS_AFTER_MASTER}: magic '${status.magic.field(0, 15).text()}' + NUL, status ${status.status}, extended ${status.extendedStatus}, " +
            "stacktrace ${status.stacktrace.view.toList()}, message '${status.message.text()}' (${status.message.size} bytes), mount ${status.verdict}")
        assertEquals(21L, image.masterBlock + STATUS_AFTER_MASTER)
        assertEquals("ReiSeR4StATusBl", status.magic.field(0, 15).text())
        assertEquals(0.toByte(), status.magic[15])
        assertEquals(0L, status.status)
        assertEquals(0L, status.extendedStatus)
        assertEquals(10, status.stacktrace.size)
        assertTrue(status.stacktrace.view.all { it == 0L })
        assertEquals(0, status.message.size)
        assertEquals(Reiser4MountVerdict.Ok, status.verdict)
    }

    @Test
    fun aStatusBlockDecodesItsFieldsAndTheMessageStopsAtItsNul() = runBlocking {
        val stack = (1..10).toSeries() α { 0xffff800000001000uL.toLong() + it }
        val record = statusRecord(status = STATUS_CORRUPTED, extended = 0x1234, stack = stack, text = "tree is corrupted")
        record.putAscii(112 + 18, "never read") // after the NUL: not the message
        val status = Reiser4Status.parse(record.toSeries())
        println("status: ${status.status} extended ${status.extendedStatus} stacktrace ${status.stacktrace.view.map { it.toULong().toString(16) }} message '${status.message.text()}' mount ${status.verdict}")
        assertEquals(1L, status.status)
        assertEquals(0x1234L, status.extendedStatus)
        assertEquals(stack.toList(), status.stacktrace.view.toList())
        assertEquals("tree is corrupted", status.message.text())
        assertEquals(Reiser4MountVerdict.Warn, status.verdict)
        // a message of the whole 256 bytes has no NUL to stop at
        val whole = Reiser4Status.parse(statusRecord(text = "x".repeat(256)).toSeries())
        assertEquals(256, whole.message.size)
    }

    @Test
    fun theMountVerdictIsReiser4StatusQuerysSwitchOnTheExactValue() {
        val table = _l[STATUS_OK, STATUS_CORRUPTED, STATUS_DAMAGED, STATUS_DESTROYED, STATUS_IOERROR, 3L, 16L, -1L]
        val verdicts = table.map { Reiser4Status.parse(statusRecord(status = it).toSeries()).verdict }
        println("status -> mount: ${table.zip(verdicts).joinToString { "${it.first} ${it.second}" }}")
        assertEquals(_l[Reiser4MountVerdict.Ok, Reiser4MountVerdict.Warn, Reiser4MountVerdict.ReadOnly, Reiser4MountVerdict.ReadOnly, Reiser4MountVerdict.ReadOnly,
            Reiser4MountVerdict.Unknown, Reiser4MountVerdict.Unknown, Reiser4MountVerdict.Unknown], verdicts)
        assertEquals(_l[0, 1, 2, 2, 2, -1, -1, -1], verdicts.map { it.code })
    }

    @Test
    fun aStatusBlockWithAnotherMagicOrTooShortIsRefused() {
        refused("not a status block: wrong magic") { Reiser4Status.parse(statusRecord(magic = "ReiSeR4StATusBX").toSeries()) }
        refused("not a status block: wrong magic") { Reiser4Status.parse(statusRecord().also { it[15] = 'x'.code.toByte() }.toSeries()) } // the NUL is part of the magic
        refused("not a status block: wrong magic") { Reiser4Status.parse(ByteArray(4096).toSeries()) } // zeros: an old fs, which the mount tolerates and the caller decides
        refused("status block", "texterror at 112", "368 bytes, not 367") { Reiser4Status.parse(statusRecord().copyOf(367).toSeries()) }
        refused("368 bytes, not 0") { Reiser4Status.parse(ByteArray(0).toSeries()) }
        assertEquals(0L, Reiser4Status.parse(statusRecord().copyOf(368).toSeries()).status) // the exact size is read
    }

    @Test
    fun theStatusBlockIsReadAtMasterPlusFive() = runBlocking {
        val volume = InMemoryVolume(4096, 64)
        for ((lba, bytes) in _l[16L j masterRecord(), 17L j format40Record(nodePluginId = 0, rootBlock = 20, height = 1, blockCount = 64), 21L j statusRecord(status = STATUS_IOERROR, extended = 99, text = "io error")])
            volume.write(lba, ByteBuffer.wrap(bytes))
        val status = Reiser4Image.open(volume).status()
        assertEquals(8L, status.status)
        assertEquals(99L, status.extendedStatus)
        assertEquals("io error", status.message.text())
        assertEquals(Reiser4MountVerdict.ReadOnly, status.verdict)
        // an image with no status block at 21: zeros, refused as not one (the C: -EINVAL "Wrong magic", tolerated as an old fs)
        refused("not a status block") { runBlocking { Reiser4Image.open(superVolume(masterRecord(), format40Record(nodePluginId = 0, rootBlock = 20, height = 1, blockCount = 64), 64)).status() } }
    }
}
