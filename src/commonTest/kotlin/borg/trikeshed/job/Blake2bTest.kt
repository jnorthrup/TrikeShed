package borg.trikeshed.job

import borg.trikeshed.lib._l
import borg.trikeshed.util.toLowerHex
import kotlin.test.Test
import kotlin.test.assertEquals

/** RFC 7693 BLAKE2b against hashlib.blake2b: (digest size, message length, digest). The message is bytes (i * 31 + i / 7) of length n, "abc" and "" aside. */
class Blake2bTest {
    fun message(n: Int): ByteArray = ByteArray(n) { (it * 31 + it / 7).toByte() }

    val known = _l[
        Triple(64, 0, "786a02f742015903c6c6fd852552d272912f4740e15847618a86e217f71f5419d25e1031afee585313896444934eb04b903a685b1448b755d56f701afe9be2ce"),
        Triple(64, 3, "ba80a53f981c4d0d6a2797b69f12f6e94c212f14685ac4b74b12bb6fdbffa2d17d87c5392aab792dc252d5de4533cc9518d38aa8dbf1925ab92386edd4009923"),
        Triple(32, 3, "bddd813c634239723171ef3fee98579b94964e3bb1cb3e427262c8c068d52319"),
        Triple(1, 3, "6b"),
        Triple(64, 128, "2c76b0fa1181998e85f034805e48b7bed716572748da66873326338befb5172fe9eeea08dc6bbc01faa14fd7aff26efaec96546fcaf9f7ed71cd8f346a415d52"),
        Triple(64, 129, "107bbaaab2780a27b06f1fa09c73a2aca1a3bf3d37ddee402a0a189c184d3f8d578d280677ec167955dc557049662ea2648d10e735d55404caa703326d04420f"),
        Triple(48, 256, "7f6b85a9325a1d81e38a2031c64c1d4f520a3522610c8aaf758d992830d286b658a3fe9693038cc5654c4d43cefeed1e"),
        Triple(64, 1000, "0b53d0016dbb366cf539c998f5f59cc70dcb975c8106879c46fbc869123bf0a6708bcc99cebf122da998b0fdeb8a8c3b1e242c27b2f95bf11bb053b2626a1ec8"),
    ]

    @Test fun knownDigests() {
        for ((size, length, hex) in known) {
            val input = when (length) { 0 -> ByteArray(0); 3 -> "abc".encodeToByteArray(); else -> message(length) }
            assertEquals(hex, Blake2b(size).update(input).digest().toLowerHex(), "size $size length $length")
        }
    }

    @Test fun inPiecesAndCopiedMidStream() {
        val input = message(1000)
        val whole = Blake2b(64).update(input).digest().toLowerHex()
        val pieces = Blake2b(64)
        var at = 0
        var step = 1
        while (at < input.size) {
            val count = minOf(step, input.size - at)
            pieces.update(input, at, count)
            at += count
            step = step * 3 + 1
        }
        val fork = pieces.copy()
        assertEquals(whole, pieces.digest().toLowerHex())
        assertEquals(whole, fork.digest().toLowerHex())
        pieces.reset()
        assertEquals(whole, pieces.update(input).digest().toLowerHex())
    }
}
