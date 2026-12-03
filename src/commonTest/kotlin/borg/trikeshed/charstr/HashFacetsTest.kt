package borg.trikeshed.charstr

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The `FNV1a` and `CRC32C` facets of a [CharStr] are FNV-1a 64 and CRC-32C (Castagnoli) of the text's UTF-8 bytes; the CRC is the unsigned
 * 32-bit value in a Long. Every value is what a C program answers for the same bytes (`vec3.c`: FNV-1a from its definition, CRC-32C from the
 * aarch64 `crc32cb` instruction, not a table), and the CRC's own check value for "123456789", 0xE3069283, is in it. The `Linefeed` facet is the
 * count of line feeds.
 */
class HashFacetsTest {
    /** Printable ASCII of any length, so each character is one byte: `0x20 + ((i * 2654435761) mod 2^32 >> 13) % 95`. */
    private fun ascii(length: Int): String =
        CharArray(length) { i -> (0x20 + (((i.toLong() * 2654435761L) and 0xFFFFFFFFL) ushr 13) % 95).toInt().toChar() }.concatToString()

    private class Vector(val fnv1a: Long, val crc32c: Long)

    private fun v(fnv1a: ULong, crc32c: ULong) = Vector(fnv1a.toLong(), crc32c.toLong())

    private val byLength: List<Pair<Int, Vector>> = listOf(
        0 to v(0xcbf29ce484222325uL, 0x00000000uL),
        1 to v(0xaf639d4c8601817fuL, 0x72c0dd8fuL),
        2 to v(0x07c55b07b48e5196uL, 0x50044b61uL),
        3 to v(0xc2aba917cdd54d81uL, 0x1f6e98cauL),
        4 to v(0x9efe3072c1734e87uL, 0xe66b2636uL),
        7 to v(0x391d3bdf34e93677uL, 0xe6a59e95uL),
        8 to v(0xf5e2f946e84729a7uL, 0xdf5b2b40uL),
        9 to v(0x17d7317cb0ebb77auL, 0x5b8887bbuL),
        15 to v(0xe5e3209897169872uL, 0xe4c4f068uL),
        16 to v(0xb7886a48bb6453e5uL, 0xfdef1c1duL),
        17 to v(0x41201f966b79ecb2uL, 0x8f605767uL),
        64 to v(0x46172fc194c1df07uL, 0x7b5202beuL),
        255 to v(0xfaaa344eab7369bcuL, 0x4273ab30uL),
        256 to v(0x62a0a5ad551cb80cuL, 0x999d6589uL),
    )

    private val texts: List<Pair<String, Vector>> = listOf(
        "123456789" to v(0x06d5573923c6cdfcuL, 0xe3069283uL),
        "h\u00e9llo w\u00f6rld \uD83D\uDE00\n" to v(0xb60529f5d7450e07uL, 0x5a9a796auL),
        "a\nb" to v(0xe5beb1190415e670uL, 0xd9a85a0auL),
        "\u4e2d\u6587\u30c6\u30ad\u30b9\u30c8" to v(0xad7df647ed1aa003uL, 0x28da10d3uL),
        "\u00e9" to v(0x0ac21707b7181e01uL, 0x1bab8ddcuL),
        "e\u0301" to v(0xc0c9d418ee802e1fuL, 0xda0dc831uL),
    )

    @Test
    fun theHashesOfPrintableTextAreTheOraclesAtEveryLength() {
        for ((length, expected) in byLength) {
            val text = CharStr(ascii(length))
            assertEquals(expected.fnv1a, text[TextK.HashK.FNV1a], "FNV-1a of length $length")
            assertEquals(expected.crc32c, text[TextK.HashK.CRC32C], "CRC-32C of length $length")
        }
    }

    @Test
    fun theHashesAreOfTheUtf8BytesOfTheText() {
        for ((text, expected) in texts) {
            assertEquals(expected.fnv1a, CharStr(text).fnv1a, "FNV-1a of ${text.length} characters")
            assertEquals(expected.crc32c, CharStr(text)[TextK.HashK.CRC32C], "CRC-32C of ${text.length} characters")
            assertEquals(computeXXH3(text), computeHash(TextK.HashK.XXH3, text), "the XXH3 case of computeHash")
        }
    }

    @Test
    fun theCrcOfNineDigitsIsItsCheckValueAndIsAnUnsignedThirtyTwoBitNumber() {
        assertEquals(0xE3069283L, CharStr("123456789")[TextK.HashK.CRC32C])
        for (length in 0..40) assertEquals(true, CharStr(ascii(length))[TextK.HashK.CRC32C] in 0L..0xFFFFFFFFL, "length $length")
    }

    @Test
    fun theLinefeedFacetCountsTheLineFeeds() {
        fun lines(text: String): Int = CharStr(text)[TextK.EvidenceK.Linefeed].toInt()
        assertEquals(0, lines(""))
        assertEquals(0, lines("no line feed here"))
        assertEquals(1, lines("a\nb"))
        assertEquals(3, lines("a\nb\n\nc"))
        assertEquals(2, lines("\n\n"))
        assertEquals(1, lines("a\r\nb"), "a carriage return is not a line feed")
        assertEquals(0, lines("a\rb"))
        assertEquals(1, lines("h\u00e9llo w\u00f6rld \uD83D\uDE00\n"))
        assertEquals(40, lines("x\n".repeat(40)))
    }
}
