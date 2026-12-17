package borg.trikeshed.ssh

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** RFC 4251 5 field encoding: every field round-trips, the edge encodings are exact, and malformed input is refused. */
class SshFieldTest {
    fun String.hex(): ByteArray = filterNot { it.isWhitespace() }.let { text -> ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() } }

    @Test fun everyFieldRoundTrips() {
        val bytes = SshWriter()
            .byte(0x7f).boolean(true).boolean(false)
            .uint32(-1).uint32(0x01020304)
            .uint64(0x0102030405060708L)
            .string("hello".encodeToByteArray())
            .string("")
            .nameList(listOf("a", "b"))
            .nameList(emptyList())
            .mpint(byteArrayOf(0x09, 0xa3.toByte(), 0x78))
            .bytes()
        val r = SshReader(bytes)
        assertEquals(0x7f, r.byte())
        assertTrue(r.boolean())
        assertFalse(r.boolean())
        assertEquals(-1, r.uint32())
        assertEquals(0x01020304, r.uint32())
        assertEquals(0x0102030405060708L, r.uint64())
        assertContentEquals("hello".encodeToByteArray(), r.string())
        assertEquals(0, r.string().size)
        assertEquals(listOf("a", "b"), r.nameList())
        assertEquals(emptyList(), r.nameList())
        assertContentEquals(byteArrayOf(0x09, 0xa3.toByte(), 0x78), r.mpint())
        assertEquals(0, r.remaining)
    }

    @Test fun uint32IsTheFullUnsignedRange() {
        assertEquals("ffffffff", SshWriter().uint32(-1).bytes().joinToString("") { "%02x".format(it) })
        assertEquals(-1, SshReader("ffffffff".hex()).uint32())
        assertEquals("0102030405060708", SshWriter().uint64(0x0102030405060708L).bytes().joinToString("") { "%02x".format(it) })
    }

    @Test fun mpintFollowsTheRfcEncodings() {
        assertContentEquals("00000000".hex(), SshWriter().mpint(ByteArray(0)).bytes())
        assertContentEquals("00000000".hex(), SshWriter().mpint(byteArrayOf(0, 0)).bytes())
        assertContentEquals("0000000101".hex(), SshWriter().mpint(byteArrayOf(1)).bytes())
        assertContentEquals("000000020080".hex(), SshWriter().mpint(byteArrayOf(0x80.toByte())).bytes())
        assertContentEquals("000000020080".hex(), SshWriter().mpint(byteArrayOf(0, 0x80.toByte())).bytes())
        assertContentEquals("0000000101".hex(), SshWriter().mpint(byteArrayOf(0, 1)).bytes())
        assertContentEquals(byteArrayOf(0x80.toByte()), SshReader("000000020080".hex()).mpint())
    }

    @Test fun aNegativeMpintIsRefused() {
        assertEquals(SshDisconnectReason.PROTOCOL_ERROR, assertFailsWith<SshException> { SshReader("0000000180".hex()).mpint() }.reason)
    }

    @Test fun truncatedFieldsAreProtocolErrors() {
        for (bytes in listOf("".hex(), "000000".hex(), "00000005 0102".hex(), "0001".hex())) {
            assertFailsWith<SshException> { SshReader(bytes).string() }
        }
        assertFailsWith<SshException> { SshReader("".hex()).byte() }
        assertFailsWith<SshException> { SshReader("0102".hex()).uint32() }
        assertFailsWith<SshException> { SshReader("00000001".hex()).uint64() }
    }

    @Test fun anOversizedLengthIsRefusedBeforeItIsAllocated() {
        assertFailsWith<SshException> { SshReader("7fffffff00".hex()).string() }
        assertFailsWith<SshException> { SshReader("ffffffff00".hex()).string() }
    }

    @Test fun theReaderIsBoundedByItsWindowNotItsBuffer() {
        val r = SshReader("00000002aabbcc".hex(), end = 6)
        assertContentEquals("aabb".hex(), r.string())
        assertEquals(0, r.remaining)
        assertFailsWith<SshException> { r.byte() }
    }

    @Test fun restIsWhateverTheWindowHolds() {
        val r = SshReader("0102030405".hex(), at = 2)
        assertContentEquals("030405".hex(), r.rest())
        assertEquals(0, r.remaining)
        assertEquals(0, r.rest().size)
    }
}
