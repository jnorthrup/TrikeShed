package borg.trikeshed.parse.confix

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

/**
 * The CBOR codec against the examples of RFC 8949 Appendix A, whose diagnostic notation is the oracle: every example this codec's model can hold (integers to 64 bits signed, floats of three widths,
 * byte and text strings, arrays, text-keyed maps, tags, booleans, null; definite and indefinite lengths) decodes to the value the RFC prints, and every one the encoder is meant to write comes out as the bytes
 * the RFC prints (the preferred, shortest forms; floats are always 64-bit here: the codec's doc says float64, as DAG-CBOR writes them).
 */
class CborRfc8949Test {
    private fun bytes(hex: String): ByteArray = ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun n(v: Long) = Item.Num(v)
    private fun s(v: String) = Item.Str(v)
    private fun b(vararg v: Int) = Item.Bin(ByteArray(v.size) { v[it].toByte() })
    private fun f(v: Double) = Item.Flt(v)
    private fun a(vararg v: Item) = itemArrayOf(*v)
    private fun m(vararg v: Pair<String, Item>) = itemMapOf(*v)

    /** Equality that tells -0.0 from 0.0 and NaN from itself, on every target; a map's members by key (the encoder writes them in the order of their encodings). */
    private fun same(x: Item, y: Item): Boolean = when {
        x is Item.Flt && y is Item.Flt -> x.value.toBits() == y.value.toBits()
        x is Item.Arr && y is Item.Arr -> x.size == y.size && (0 until x.size).all { same(x[it], y[it]) }
        x is Item.Map && y is Item.Map -> x.size == y.size && (0 until x.size).all { i ->
            val key = x.entries.b(i).a
            val other = (0 until y.size).firstOrNull { y.entries.b(it).a == key }
            other != null && same(x.entries.b(i).b, y.entries.b(other).b)
        }
        x is Item.Tag && y is Item.Tag -> x.tag == y.tag && same(x.item, y.item)
        else -> x == y
    }

    private val one25 = a(*Array(25) { n(it + 1L) })

    /** Appendix A, in the order of the RFC's table: bytes, then the value its diagnostic notation prints. */
    private val vectors: List<Pair<String, Item>> = listOf(
        "00" to n(0), "01" to n(1), "0a" to n(10), "17" to n(23), "1818" to n(24), "1819" to n(25), "1864" to n(100), "1903e8" to n(1000),
        "1a000f4240" to n(1_000_000), "1b000000e8d4a51000" to n(1_000_000_000_000),
        "c249010000000000000000" to Item.Tag(2uL, b(1, 0, 0, 0, 0, 0, 0, 0, 0)),
        "c349010000000000000000" to Item.Tag(3uL, b(1, 0, 0, 0, 0, 0, 0, 0, 0)),
        "20" to n(-1), "29" to n(-10), "3863" to n(-100), "3903e7" to n(-1000),
        "f90000" to f(0.0), "f98000" to f(-0.0), "f93c00" to f(1.0), "fb3ff199999999999a" to f(1.1), "f93e00" to f(1.5), "f97bff" to f(65504.0),
        "fa47c35000" to f(100000.0), "fa7f7fffff" to f(3.4028234663852886e+38), "fb7e37e43c8800759c" to f(1.0e+300),
        "f90001" to f(5.960464477539063e-8), "f90400" to f(0.00006103515625), "f9c400" to f(-4.0), "fbc010666666666666" to f(-4.1),
        "f97c00" to f(Double.POSITIVE_INFINITY), "f97e00" to f(Double.NaN), "f9fc00" to f(Double.NEGATIVE_INFINITY),
        "fa7f800000" to f(Double.POSITIVE_INFINITY), "fa7fc00000" to f(Double.NaN), "faff800000" to f(Double.NEGATIVE_INFINITY),
        "fb7ff0000000000000" to f(Double.POSITIVE_INFINITY), "fb7ff8000000000000" to f(Double.NaN), "fbfff0000000000000" to f(Double.NEGATIVE_INFINITY),
        "f4" to Item.Bool(false), "f5" to Item.Bool(true), "f6" to Item.Nil,
        "c074323031332d30332d32315432303a30343a30305a" to Item.Tag(0uL, s("2013-03-21T20:04:00Z")),
        "c11a514b67b0" to Item.Tag(1uL, n(1363896240)),
        "c1fb41d452d9ec200000" to Item.Tag(1uL, f(1363896240.5)),
        "d74401020304" to Item.Tag(23uL, b(1, 2, 3, 4)),
        "d818456449455446" to Item.Tag(24uL, b(0x64, 0x49, 0x45, 0x54, 0x46)),
        "d82076687474703a2f2f7777772e6578616d706c652e636f6d" to Item.Tag(32uL, s("http://www.example.com")),
        "40" to b(), "4401020304" to b(1, 2, 3, 4),
        "60" to s(""), "6161" to s("a"), "6449455446" to s("IETF"), "62225c" to s("\"\\"), "62c3bc" to s("\u00fc"), "63e6b0b4" to s("\u6c34"), "64f0908591" to s("\uD800\uDD51"),
        "80" to a(), "83010203" to a(n(1), n(2), n(3)), "8301820203820405" to a(n(1), a(n(2), n(3)), a(n(4), n(5))),
        "98190102030405060708090a0b0c0d0e0f101112131415161718181819" to one25,
        "a0" to m(), "a26161016162820203" to m("a" to n(1), "b" to a(n(2), n(3))), "826161a161626163" to a(s("a"), m("b" to s("c"))),
        "a56161614161626142616361436164614461656145" to m("a" to s("A"), "b" to s("B"), "c" to s("C"), "d" to s("D"), "e" to s("E")),
    )

    /** Appendix A, indefinite lengths: the value they read as (the codec turns them into definite ones). */
    private val indefinite: List<Pair<String, Item>> = listOf(
        "5f42010243030405ff" to b(1, 2, 3, 4, 5),
        "7f657374726561646d696e67ff" to s("streaming"),
        "9fff" to a(),
        "9f018202039f0405ffff" to a(n(1), a(n(2), n(3)), a(n(4), n(5))),
        "9f01820203820405ff" to a(n(1), a(n(2), n(3)), a(n(4), n(5))),
        "83018202039f0405ff" to a(n(1), a(n(2), n(3)), a(n(4), n(5))),
        "83019f0203ff820405" to a(n(1), a(n(2), n(3)), a(n(4), n(5))),
        "9f0102030405060708090a0b0c0d0e0f101112131415161718181819ff" to one25,
        "bf61610161629f0203ffff" to m("a" to n(1), "b" to a(n(2), n(3))),
        "826161bf61626163ff" to a(s("a"), m("b" to s("c"))),
        "bf6346756ef563416d7421ff" to m("Fun" to Item.Bool(true), "Amt" to n(-2)),
    )

    @Test
    fun everyExampleOfTheAppendixDecodesToTheValueTheRfcPrints() {
        val wrong = (vectors + indefinite).filter { (h, want) -> !same(Cbor.decode(bytes(h)), want) }.map { it.first }
        assertEquals(emptyList(), wrong, "examples that decode to another value")
        assertEquals(vectors.size + indefinite.size, (vectors + indefinite).size)
    }

    @Test
    fun everyDefiniteExampleTheModelHoldsEncodesToTheBytesTheRfcPrints() {
        // the floats are written as 64-bit here (the codec's own stated form); the RFC's shortest forms are decoded above
        val encodable = vectors.filter { (_, v) -> v !is Item.Flt || hex(Cbor.encode(v)).startsWith("fb") }
        val wrong = ArrayList<String>()
        for ((h, v) in encodable) {
            if (v is Item.Flt) { if (h.startsWith("fb") && hex(Cbor.encode(v)) != h) wrong += "$h written as ${hex(Cbor.encode(v))}"; continue }
            if (hex(Cbor.encode(v)) != h) wrong += "$h written as ${hex(Cbor.encode(v))}"
        }
        assertEquals(emptyList(), wrong, "examples written as other bytes")
        assertTrue(encodable.size > 50)
    }

    @Test
    fun aFloatIsAlwaysWrittenAsSixtyFourBitsAndAnyWidthReadsBack() {
        for (v in listOf(0.0, -0.0, 1.0, 1.5, -4.1, 65504.0, 1.0e300, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN, 5.960464477539063e-8, 3.4028234663852886e38)) {
            val written = Cbor.encode(f(v))
            assertEquals(9, written.size, "$v")
            assertEquals(0xFB, written[0].toInt() and 0xFF)
            assertTrue(same(f(v), Cbor.decode(written)), "$v read back")
        }
    }

    @Test
    fun theHeadOfEachIntegerIsTheShortestOneAtEveryBoundary() {
        val heads = listOf(
            0L to "00", 23L to "17", 24L to "1818", 255L to "18ff", 256L to "190100", 65535L to "19ffff", 65536L to "1a00010000",
            4294967295L to "1affffffff", 4294967296L to "1b0000000100000000", Long.MAX_VALUE to "1b7fffffffffffffff",
            -1L to "20", -24L to "37", -25L to "3818", -256L to "38ff", -257L to "390100", -65536L to "39ffff", -65537L to "3a00010000",
            -4294967296L to "3affffffff", -4294967297L to "3b0000000100000000", Long.MIN_VALUE to "3b7fffffffffffffff",
        )
        for ((v, h) in heads) {
            assertEquals(h, hex(Cbor.encode(n(v))), "$v")
            assertEquals(n(v), Cbor.decode(bytes(h)), "$h")
        }
    }

    @Test
    fun aMapIsWrittenWithItsKeysInTheOrderOfTheirEncodings() {
        // RFC 8949 4.2.1: bytewise lexical order of the encoded keys, so a shorter key comes before a longer one
        assertEquals("a2616101616202", hex(Cbor.encode(m("b" to n(2), "a" to n(1)))))
        assertEquals("a2616202626161" + "01", hex(Cbor.encode(m("aa" to n(1), "b" to n(2)))))
        val long = "k".repeat(24)
        val short = "z".repeat(23)
        val two = hex(Cbor.encode(m(long to n(1), short to n(2))))
        assertEquals("a2" + "77" + "7a".repeat(23) + "02" + "7818" + "6b".repeat(24) + "01", two)
        assertEquals(m(long to n(1), short to n(2)).let { Cbor.decode(Cbor.encode(it)) }.let { (it as Item.Map).size }, 2)
    }

    @Test
    fun anIntegerTooBigForTheModelIsRefusedNotWrapped() {
        assertFails { Cbor.decode(bytes("1bffffffffffffffff")) }
        assertFails { Cbor.decode(bytes("1b8000000000000000")) }
        assertFails { Cbor.decode(bytes("3bffffffffffffffff")) }
        assertFails { Cbor.decode(bytes("3b8000000000000000")) }
    }

    @Test
    fun whatIsNotWellFormedIsRefused() {
        val refused = listOf(
            "62c328" to "a text string of invalid UTF-8", "61ff" to "a lone 0xff in a text string", "63e6b0" to "a text string cut inside a character",
            "1c" to "additional information 28", "1d" to "additional information 29", "1e" to "additional information 30", "3d" to "a negative integer with 29", "5e" to "a byte string with 30", "9d" to "an array with 29",
            "ff" to "a break at the top", "1f" to "an indefinite integer", "3f" to "an indefinite negative integer", "df" to "an indefinite tag",
            "5affffffff" to "a byte string claiming 4 GiB", "7affffffff" to "a text string claiming 4 GiB", "9affffffff" to "an array claiming 4 billion items", "baffffffff" to "a map claiming 4 billion pairs",
            "5b7fffffffffffffff" to "a byte string claiming 2^63 - 1 bytes", "9b7fffffffffffffff" to "an array claiming 2^63 - 1 items", "5b8000000000000000" to "a byte string claiming 2^63 bytes", "5bffffffffffffffff" to "a byte string claiming 2^64 - 1",
            "5f01ff" to "an indefinite byte string with an integer chunk", "7f4161ff" to "an indefinite text string with a byte chunk", "9f01" to "an indefinite array without its break", "bf6161ff" to "an indefinite map whose last key has no value",
            "a16161" to "a map whose value is missing", "8201" to "an array one item short", "d8" to "a tag without its number", "c0" to "a tag without its item",
            "f8" to "a simple value without its byte", "f900" to "a half float cut short", "fa0000" to "a single float cut short", "fb00000000" to "a double float cut short",
        )
        val accepted = refused.filter { (h, _) -> try { Cbor.decode(bytes(h)); true } catch (_: Throwable) { false } }.map { "${it.first}: ${it.second}" }
        assertEquals(emptyList(), accepted, "inputs that were read")
    }

    @Test
    fun everyProperPrefixOfAnExampleIsRefused() {
        val unreadable = ArrayList<String>()
        for ((h, _) in vectors + indefinite) {
            val full = bytes(h)
            for (cut in 0 until full.size) {
                val prefix = full.copyOf(cut)
                val read = try { Cbor.decode(prefix) } catch (_: IllegalStateException) { null } catch (_: IllegalArgumentException) { null } catch (_: IndexOutOfBoundsException) { null }
                if (read != null) unreadable += "${hex(prefix)} (of $h) read as $read"
            }
        }
        assertEquals(emptyList(), unreadable.take(10), "prefixes that were read as an item")
    }

    @Test
    fun whatTheEncoderWritesDecodesToTheSameItemOverRandomItems() {
        val random = kotlin.random.Random(20261203)
        fun item(depth: Int): Item = when (random.nextInt(if (depth > 3) 6 else 8)) {
            0 -> Item.Nil
            1 -> Item.Bool(random.nextBoolean())
            2 -> n(listOf(0L, 1L, 23L, 24L, 255L, 256L, 65535L, 65536L, 4294967295L, 4294967296L, Long.MAX_VALUE, -1L, -24L, -25L, -256L, -257L, Long.MIN_VALUE, random.nextLong())[random.nextInt(18)])
            3 -> f(listOf(0.0, -0.0, 1.5, Double.NaN, Double.POSITIVE_INFINITY, random.nextDouble() * 1e10, 1.0e-300)[random.nextInt(7)])
            4 -> s(CharArray(random.nextInt(30)) { (0x20 + random.nextInt(0x5f)).toChar() }.concatToString() + listOf("", "\u00e9", "\u6c34", "\uD83D\uDE00")[random.nextInt(4)])
            5 -> Item.Bin(random.nextBytes(random.nextInt(30)))
            6 -> itemArrayOf(List(random.nextInt(5)) { item(depth + 1) })
            else -> itemMapOf((0 until random.nextInt(5)).associate { "k${random.nextInt(1000)}" to item(depth + 1) })
        }
        for (i in 0 until 400) {
            val x = item(0)
            val written = Cbor.encode(x)
            val back = Cbor.decode(written)
            assertTrue(same(back, x), "item $i: $x came back as $back")
            assertContentEquals(written, Cbor.encode(back), "item $i is written again as the same bytes")
        }
    }
}
