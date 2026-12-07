package borg.trikeshed.isam

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The ISAM wire-proto codec: "Standard 24-byte LE format". A [FieldSynapse] is written as the bits its [WireProtoSpec] gives each field, least significant bit first,
 * in the order phase, opcode, method index, address, sequence, nanoseconds, call-site hash, template index; the standard record gives them the widths of
 * `cursor.FieldSynapse`'s documented 24-byte layout (8, 8, 16, 32, 32, 64, 16, 16 bits).
 */
class WireProtoTest {
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private val sample = FieldSynapse(
        phase = 2, opcode = 0xA7u, methodIdx = 0x1234, addr = 0x01020304L, seq = 0x0A0B0C0DL,
        nano = 0x1122334455667788L, callsiteHash = 0xBEEFu, templateIdx = 0x0102,
    )

    @Test
    fun theStandardRecordIsTwentyFourBytes() {
        assertEquals(192, STANDARD_WIRE_PROTO.totalBits)
        assertEquals(24, STANDARD_WIRE_PROTO.totalBytes)
        assertEquals(24, sample.encode().size)
        assertEquals(24, encodeWireProto(sample).size)
    }

    @Test
    fun theFieldsLieInOrderLittleEndian() {
        assertEquals("02a7" + "3412" + "04030201" + "0d0c0b0a" + "8877665544332211" + "efbe" + "0201", hex(sample.encode()))
    }

    @Test
    fun aRecordReadsBackWhatWasWritten() {
        assertEquals(sample, FieldSynapse.decode(sample.encode()))
        assertEquals(sample, decodeWireProto(encodeWireProto(sample)))
    }

    @Test
    fun everyFieldAtItsEdgesAndRandomRecordsRoundTrip() {
        val edges = FieldSynapse(phase = 255, opcode = 255u, methodIdx = 65535, addr = 0xFFFFFFFFL, seq = 0xFFFFFFFFL, nano = -1L, callsiteHash = 65535u, templateIdx = 65535)
        assertEquals(edges, FieldSynapse.decode(edges.encode()))
        val zero = FieldSynapse(0, 0u, 0, 0L, 0L, 0L, 0u, 0)
        assertEquals(zero, FieldSynapse.decode(zero.encode()))
        assertTrue(zero.encode().all { it == 0.toByte() })
        val random = Random(20261203)
        repeat(500) {
            val s = FieldSynapse(random.nextInt(256), random.nextInt(256).toUInt(), random.nextInt(65536), random.nextLong(0x1_0000_0000L), random.nextLong(0x1_0000_0000L), random.nextLong(), random.nextInt(65536).toUInt(), random.nextInt(65536))
            assertEquals(s, FieldSynapse.decode(s.encode()), "record $it")
        }
    }

    @Test
    fun aSpecOfPartBytesStillHoldsItsBits() {
        val spec = WireProtoSpec(phaseBits = 4, opcodeBits = 8, methodIdxBits = 4, addrBits = 8, seqBits = 8, nanoBits = 8, hashBits = 4, templateBits = 5)
        assertEquals(49, spec.totalBits)
        assertEquals(7, spec.totalBytes, "49 bits take 7 bytes")
        val s = FieldSynapse(phase = 9, opcode = 0xA5u, methodIdx = 3, addr = 200L, seq = 17L, nano = 255L, callsiteHash = 9u, templateIdx = 31)
        assertEquals(s, FieldSynapse.decode(s.encode(spec), spec))
    }

    @Test
    fun theCallSiteHashIsFnv1aOfTheText() {
        assertEquals(0x811c9dc5u, fnv1aHash(""))
        assertEquals(0xe40c292cu, fnv1aHash("a"))
        assertEquals(0xbf9cf968u, fnv1aHash("foobar"))
    }
}
