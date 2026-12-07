package borg.trikeshed.parse.parquet

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

/**
 * [Snappy.decode] against the raw format's own description (a varint of the size, then elements whose low two tag bits say what
 * they are: 0 a literal, 1, 2 and 3 a copy with a 1-, 2- or 4-byte offset). Each stream is written out by hand from that description;
 * the decoder also read 168 streams of the commons-compress encoder (empty, zeros, random bytes, repeated words, 70 KB with far
 * repeats) as the text they were made from.
 */
class SnappyTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun text(value: String) = value.encodeToByteArray()

    @Test
    fun aLiteralIsItsBytes() {
        assertContentEquals(ByteArray(0), Snappy.decode(bytes(0)))
        assertContentEquals(text("ab"), Snappy.decode(bytes(2, 0x04) + text("ab")))
        // 60 bytes and under: the length is in the tag; above: 60 to 63 name how many bytes hold it
        val sixty = ByteArray(60) { (it + 1).toByte() }
        assertContentEquals(sixty, Snappy.decode(bytes(60, 59 shl 2) + sixty))
        val hundred = ByteArray(100) { (it * 7).toByte() }
        assertContentEquals(hundred, Snappy.decode(bytes(100, 60 shl 2, 99) + hundred))
        val threeHundred = ByteArray(300) { (it * 13).toByte() }
        assertContentEquals(threeHundred, Snappy.decode(bytes(0xAC, 0x02, 61 shl 2, 0x2B, 0x01) + threeHundred))
        val seventy = ByteArray(70000) { (it * 31).toByte() }
        assertContentEquals(seventy, Snappy.decode(bytes(0xF0, 0xA2, 0x04, 62 shl 2, 0x6F, 0x11, 0x01) + seventy))
        // a size of 127 is one byte of the varint, 0x7F, and the last
        val oneTwentySeven = ByteArray(127) { (it * 5).toByte() }
        assertContentEquals(oneTwentySeven, Snappy.decode(bytes(0x7F, 60 shl 2, 126) + oneTwentySeven))
    }

    @Test
    fun aCopyTakesBytesFromBehindWithAOneTwoOrFourByteOffset() {
        // copy 1: a length of 4 to 11 and an offset of 11 bits (the tag's top three bits and the next byte)
        assertContentEquals(text("abcdabcd"), Snappy.decode(bytes(8, 0x0C) + text("abcd") + bytes(0x01, 4)))
        val spread = Random(7).nextBytes(300)
        assertContentEquals(spread + spread.copyOfRange(0, 10), Snappy.decode(bytes(0xB6, 0x02, 61 shl 2, 0x2B, 0x01) + spread + bytes(((10 - 4) shl 2) or 1 or ((300 shr 8) shl 5), 300 and 0xFF)))
        // copy 2: a length of 1 to 64 and an offset of 16 bits
        assertContentEquals(text("abcdabcdab"), Snappy.decode(bytes(10, 0x0C) + text("abcd") + bytes(((6 - 1) shl 2) or 2, 4, 0)))
        assertContentEquals(spread + spread.copyOfRange(0, 10), Snappy.decode(bytes(0xB6, 0x02, 61 shl 2, 0x2B, 0x01) + spread + bytes(((10 - 1) shl 2) or 2, 300 and 0xFF, 300 shr 8)))
        // copy 4: a length of 1 to 64 and an offset of 32 bits
        assertContentEquals(text("abcdabcd"), Snappy.decode(bytes(8, 0x0C) + text("abcd") + bytes(((4 - 1) shl 2) or 3, 4, 0, 0, 0)))
        assertContentEquals(spread + spread.copyOfRange(0, 10), Snappy.decode(bytes(0xB6, 0x02, 61 shl 2, 0x2B, 0x01) + spread + bytes(((10 - 1) shl 2) or 3, 300 and 0xFF, 300 shr 8, 0, 0)))
        // an offset that is less than the length repeats the bytes just written
        assertContentEquals(text("abababababab"), Snappy.decode(bytes(12, 0x04) + text("ab") + bytes(((10 - 1) shl 2) or 2, 2, 0)))
        assertContentEquals(text("axxxxxxxxx"), Snappy.decode(bytes(10, 0x00) + text("a") + bytes(0x00) + text("x") + bytes(((8 - 1) shl 2) or 2, 1, 0)))
    }

    @Test
    fun aStreamThatIsNotAWholeBlockIsRefused() {
        // a copy of offset zero is no copy: the reference decoder refuses it, and a decoder that does not reads zeros
        assertFailsWith<Throwable> { Snappy.decode(bytes(6, 0x04) + text("ab") + bytes(0x01, 0)) }
        assertFailsWith<Throwable> { Snappy.decode(bytes(6, 0x04) + text("ab") + bytes(((4 - 1) shl 2) or 2, 0, 0)) }
        // a copy from before the start
        assertFailsWith<Throwable> { Snappy.decode(bytes(6, 0x04) + text("ab") + bytes(0x01, 5)) }
        // elements that write less or more than the size the stream declares
        assertFailsWith<Throwable> { Snappy.decode(bytes(9, 0x04) + text("ab")) }
        assertFailsWith<Throwable> { Snappy.decode(bytes(1, 0x04) + text("ab")) }
        // a literal that runs past the end of the stream
        assertFailsWith<Throwable> { Snappy.decode(bytes(5, 0x10) + text("ab")) }
    }
}
