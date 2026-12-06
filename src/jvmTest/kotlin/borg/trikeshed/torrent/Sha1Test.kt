package borg.trikeshed.torrent

import kotlin.test.Test
import kotlin.test.assertEquals

/** FIPS 180-4 vectors, whole and fed in pieces that cross the 64-byte block edges. */
class Sha1Test {
    fun hex(bytes: ByteArray) = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    @Test fun vectors() {
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", hex(Sha1.digest(ByteArray(0))))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", hex(Sha1.digest("abc".encodeToByteArray())))
        assertEquals("84983e441c3bd26ebaae4aa1f95129e5e54670f1",
            hex(Sha1.digest("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray())))
    }

    @Test fun pieces() {
        val million = ByteArray(1_000_000) { 'a'.code.toByte() }
        assertEquals("34aa973cd4c4daa4f61eeb2bdbad27316534016f", hex(Sha1.digest(million)))
        for (step in intArrayOf(1, 55, 56, 63, 64, 65, 1000, 65536)) {
            val stream = Sha1Stream()
            var at = 0
            while (at < million.size) { val n = minOf(step, million.size - at); stream.update(million, at, n); at += n }
            assertEquals("34aa973cd4c4daa4f61eeb2bdbad27316534016f", hex(stream.digest()), "step $step")
        }
    }
}
