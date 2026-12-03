package borg.trikeshed.charstr

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The `XXH3` facet of a [CharStr] is XXH3-64 of the text's UTF-8 bytes (seed 0, the default secret), the hash its class doc names for equality
 * ("canonical NFC witness + XXH3 hash"). Every value here is what `XXH3_64bits` of xxhash.h 0.8.4 answers (`xxhsum -H3`, `vec2.c`) for the same
 * bytes, one per path of that function: 0, 1 to 3, 4 to 8, 9 to 16, 17 to 128, 129 to 240 and the long input with whole blocks and a stripe tail.
 */
class Xxh3Test {
    /** Printable ASCII of any length, so each character is one byte: `0x20 + ((i * 2654435761) mod 2^32 >> 13) % 95`. */
    private fun ascii(length: Int): String =
        CharArray(length) { i -> (0x20 + (((i.toLong() * 2654435761L) and 0xFFFFFFFFL) ushr 13) % 95).toInt().toChar() }.concatToString()

    private val asciiVectors: List<Pair<Int, Long>> = listOf(
        0 to 0x2d06800538d394c2uL.toLong(),
        1 to 0xfc1537fc103cb7cfuL.toLong(),
        2 to 0x4a6b065adc85c410uL.toLong(),
        3 to 0x5cd2dfc599649b58uL.toLong(),
        4 to 0x881afdef7813dad7uL.toLong(),
        5 to 0xda3591f88280a0a3uL.toLong(),
        7 to 0x7e3fe3fcb4546f13uL.toLong(),
        8 to 0xc3bf9441d1711ea2uL.toLong(),
        9 to 0xf974a7944c4d264auL.toLong(),
        12 to 0xf6a0ab27dd88eae3uL.toLong(),
        15 to 0xe42c1151bc6959ceuL.toLong(),
        16 to 0xcc06c65714454be1uL.toLong(),
        17 to 0xfdcedf22729632c2uL.toLong(),
        24 to 0x0b2fa3f38df81817uL.toLong(),
        31 to 0xb827808cf10e0c97uL.toLong(),
        32 to 0xe25bbdf892c631cbuL.toLong(),
        33 to 0x1c3af12465890375uL.toLong(),
        48 to 0xef20853b39e122f9uL.toLong(),
        63 to 0xcd814cb33c4091e6uL.toLong(),
        64 to 0x8e4422a898e816d7uL.toLong(),
        65 to 0x7c958d728bf116d4uL.toLong(),
        96 to 0xad64483bdc577f1duL.toLong(),
        97 to 0x3711b2c297653408uL.toLong(),
        100 to 0xf4a53e8895ec2a45uL.toLong(),
        127 to 0x2433c3b8a8c65241uL.toLong(),
        128 to 0x65b6ee8aa91eb1f0uL.toLong(),
        129 to 0x39d7aa63af72f404uL.toLong(),
        130 to 0x61f723c7b1116bfbuL.toLong(),
        160 to 0xf99b42af665f584euL.toLong(),
        192 to 0x32cd0ad3fc60a524uL.toLong(),
        200 to 0xd9e3ad7c6f0af010uL.toLong(),
        239 to 0x856afe0dc71fb76fuL.toLong(),
        240 to 0x42849133ea2b4993uL.toLong(),
        241 to 0x1944802bc7f0f4d5uL.toLong(),
        256 to 0x14755c8108b88806uL.toLong(),
        300 to 0x938e078eab7126fduL.toLong(),
        512 to 0x33064af38f97ab9cuL.toLong(),
        1000 to 0xf15d321119054977uL.toLong(),
        1023 to 0xf7c9e5d39b2b56e7uL.toLong(),
        1024 to 0x3ab4d97bffd1105duL.toLong(),
        1025 to 0xf03260d86292ed7auL.toLong(),
        2000 to 0xb1ba551e046f7a87uL.toLong(),
    )

    @Test
    fun theHashOfPrintableTextIsTheLibrarysAtEveryLengthClass() {
        for ((length, expected) in asciiVectors) {
            val text = ascii(length)
            assertEquals(expected, computeXXH3(text), "length $length")
            assertEquals(expected, CharStr(text).xxh3, "the facet of a CharStr of length $length")
        }
    }

    @Test
    fun theHashIsOfTheUtf8BytesOfTheText() {
        assertEquals(0xf3e4daba67d3a9a0uL.toLong(), computeXXH3("h\u00e9llo w\u00f6rld \uD83D\uDE00"))
        assertEquals(0xc60f8ba575c1ad36uL.toLong(), computeXXH3("a\nb"))
        assertEquals(0x673e010ff6ace19auL.toLong(), computeXXH3("\u4e2d\u6587\u30c6\u30ad\u30b9\u30c8"))
        assertEquals(0xf7940a006cf10cb3uL.toLong(), computeXXH3("\u00e9"), "precomposed")
        assertEquals(0xdc0ba6f9447885a8uL.toLong(), computeXXH3("e\u0301"), "decomposed: another text, another hash while the normal form is the identity")
    }

    @Test
    fun aStringAndAnyOtherSequenceOfTheSameCharactersHashAlike() {
        for (length in listOf(0, 3, 16, 17, 129, 241, 1025)) {
            val text = ascii(length)
            assertEquals(computeXXH3(text), computeXXH3(StringBuilder(text)), "length $length")
            assertEquals(CharStr(text).xxh3, CharStr(StringBuilder(text)).xxh3, "length $length")
        }
    }
}
