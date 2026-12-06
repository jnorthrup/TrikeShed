package borg.trikeshed.htx

import borg.trikeshed.lib.*

/**
 * RFC 7541 HPACK for one direction of one HTTP/2 connection: [decode] reads header blocks against the static table
 * and this side's dynamic table; [encode] writes literal fields without indexing (static names by index), so the
 * peer's table never changes and no table size update is owed. String literals are read raw or Huffman coded and
 * written raw.
 */
class Hpack(var capacity: Int = 4096) {
    /** Newest entry first, as dynamic indices count. */
    val dynamic = ArrayDeque<HtxHeader>()
    var size = 0

    fun entry(index: Int): HtxHeader = when {
        index in 1..STATIC.size -> STATIC[index - 1]
        index - STATIC.size - 1 in dynamic.indices -> dynamic[index - STATIC.size - 1]
        else -> throw IllegalArgumentException("HPACK index $index outside the tables")
    }

    fun add(header: HtxHeader) {
        val cost = header.a.length + header.b.length + 32
        while (dynamic.isNotEmpty() && size + cost > capacity) evict()
        if (cost <= capacity) { dynamic.addFirst(header); size += cost }
    }

    fun evict() {
        val gone = dynamic.removeLast()
        size -= gone.a.length + gone.b.length + 32
    }

    /** One complete header block; [limit] bounds the table size an update may set (our SETTINGS_HEADER_TABLE_SIZE). */
    fun decode(block: ByteArray, limit: Int = 4096): List<HtxHeader> {
        val out = ArrayList<HtxHeader>()
        var at = 0
        fun integer(prefix: Int): Int {
            val mask = (1 shl prefix) - 1
            var value = block[at++].toInt() and mask
            if (value < mask) return value
            var shift = 0
            while (true) {
                require(at < block.size) { "HPACK integer cut short" }
                val b = block[at++].toInt() and 0xFF
                require(shift <= 21) { "HPACK integer overflow" }
                value += (b and 0x7F) shl shift
                shift += 7
                if (b and 0x80 == 0) return value
            }
        }
        fun string(): String {
            require(at < block.size) { "HPACK string cut short" }
            val coded = block[at].toInt() and 0x80 != 0
            val length = integer(7)
            require(length <= block.size - at) { "HPACK string longer than its block" }
            val raw = block.copyOfRange(at, at + length)
            at += length
            return if (coded) huffman(raw) else raw.decodeToString()
        }
        while (at < block.size) {
            val b = block[at].toInt() and 0xFF
            when {
                b and 0x80 != 0 -> out += entry(integer(7))
                b and 0x40 != 0 -> {
                    val index = integer(6)
                    val header = (if (index == 0) string() else entry(index).a) j string()
                    add(header)
                    out += header
                }
                b and 0x20 != 0 -> {
                    val update = integer(5)
                    require(update <= limit) { "HPACK table size $update above $limit" }
                    capacity = update
                    while (size > capacity) evict()
                }
                else -> {
                    val index = integer(4)
                    out += (if (index == 0) string() else entry(index).a) j string()
                }
            }
        }
        return out
    }

    companion object {
        /** Appendix A. */
        val STATIC: Series<HtxHeader> = s_[
            ":authority" j "", ":method" j "GET", ":method" j "POST",
            ":path" j "/", ":path" j "/index.html", ":scheme" j "http",
            ":scheme" j "https", ":status" j "200", ":status" j "204",
            ":status" j "206", ":status" j "304", ":status" j "400",
            ":status" j "404", ":status" j "500", "accept-charset" j "",
            "accept-encoding" j "gzip, deflate", "accept-language" j "", "accept-ranges" j "",
            "accept" j "", "access-control-allow-origin" j "", "age" j "",
            "allow" j "", "authorization" j "", "cache-control" j "",
            "content-disposition" j "", "content-encoding" j "", "content-language" j "",
            "content-length" j "", "content-location" j "", "content-range" j "",
            "content-type" j "", "cookie" j "", "date" j "",
            "etag" j "", "expect" j "", "expires" j "",
            "from" j "", "host" j "", "if-match" j "",
            "if-modified-since" j "", "if-none-match" j "", "if-range" j "",
            "if-unmodified-since" j "", "last-modified" j "", "link" j "",
            "location" j "", "max-forwards" j "", "proxy-authenticate" j "",
            "proxy-authorization" j "", "range" j "", "referer" j "",
            "refresh" j "", "retry-after" j "", "server" j "",
            "set-cookie" j "", "strict-transport-security" j "", "transfer-encoding" j "",
            "user-agent" j "", "vary" j "", "via" j "",
            "www-authenticate" j "",
        ]

        /** Appendix B: the code of each symbol 0..255 and EOS (256), right-aligned in [HUFFMAN_LENGTHS] bits. */
        val HUFFMAN_CODES: IntArray = _a[
            0x1ff8, 0x7fffd8, 0xfffffe2, 0xfffffe3, 0xfffffe4, 0xfffffe5, 0xfffffe6, 0xfffffe7,
            0xfffffe8, 0xffffea, 0x3ffffffc, 0xfffffe9, 0xfffffea, 0x3ffffffd, 0xfffffeb, 0xfffffec,
            0xfffffed, 0xfffffee, 0xfffffef, 0xffffff0, 0xffffff1, 0xffffff2, 0x3ffffffe, 0xffffff3,
            0xffffff4, 0xffffff5, 0xffffff6, 0xffffff7, 0xffffff8, 0xffffff9, 0xffffffa, 0xffffffb,
            0x14, 0x3f8, 0x3f9, 0xffa, 0x1ff9, 0x15, 0xf8, 0x7fa,
            0x3fa, 0x3fb, 0xf9, 0x7fb, 0xfa, 0x16, 0x17, 0x18,
            0x0, 0x1, 0x2, 0x19, 0x1a, 0x1b, 0x1c, 0x1d,
            0x1e, 0x1f, 0x5c, 0xfb, 0x7ffc, 0x20, 0xffb, 0x3fc,
            0x1ffa, 0x21, 0x5d, 0x5e, 0x5f, 0x60, 0x61, 0x62,
            0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6a,
            0x6b, 0x6c, 0x6d, 0x6e, 0x6f, 0x70, 0x71, 0x72,
            0xfc, 0x73, 0xfd, 0x1ffb, 0x7fff0, 0x1ffc, 0x3ffc, 0x22,
            0x7ffd, 0x3, 0x23, 0x4, 0x24, 0x5, 0x25, 0x26,
            0x27, 0x6, 0x74, 0x75, 0x28, 0x29, 0x2a, 0x7,
            0x2b, 0x76, 0x2c, 0x8, 0x9, 0x2d, 0x77, 0x78,
            0x79, 0x7a, 0x7b, 0x7ffe, 0x7fc, 0x3ffd, 0x1ffd, 0xffffffc,
            0xfffe6, 0x3fffd2, 0xfffe7, 0xfffe8, 0x3fffd3, 0x3fffd4, 0x3fffd5, 0x7fffd9,
            0x3fffd6, 0x7fffda, 0x7fffdb, 0x7fffdc, 0x7fffdd, 0x7fffde, 0xffffeb, 0x7fffdf,
            0xffffec, 0xffffed, 0x3fffd7, 0x7fffe0, 0xffffee, 0x7fffe1, 0x7fffe2, 0x7fffe3,
            0x7fffe4, 0x1fffdc, 0x3fffd8, 0x7fffe5, 0x3fffd9, 0x7fffe6, 0x7fffe7, 0xffffef,
            0x3fffda, 0x1fffdd, 0xfffe9, 0x3fffdb, 0x3fffdc, 0x7fffe8, 0x7fffe9, 0x1fffde,
            0x7fffea, 0x3fffdd, 0x3fffde, 0xfffff0, 0x1fffdf, 0x3fffdf, 0x7fffeb, 0x7fffec,
            0x1fffe0, 0x1fffe1, 0x3fffe0, 0x1fffe2, 0x7fffed, 0x3fffe1, 0x7fffee, 0x7fffef,
            0xfffea, 0x3fffe2, 0x3fffe3, 0x3fffe4, 0x7ffff0, 0x3fffe5, 0x3fffe6, 0x7ffff1,
            0x3ffffe0, 0x3ffffe1, 0xfffeb, 0x7fff1, 0x3fffe7, 0x7ffff2, 0x3fffe8, 0x1ffffec,
            0x3ffffe2, 0x3ffffe3, 0x3ffffe4, 0x7ffffde, 0x7ffffdf, 0x3ffffe5, 0xfffff1, 0x1ffffed,
            0x7fff2, 0x1fffe3, 0x3ffffe6, 0x7ffffe0, 0x7ffffe1, 0x3ffffe7, 0x7ffffe2, 0xfffff2,
            0x1fffe4, 0x1fffe5, 0x3ffffe8, 0x3ffffe9, 0xffffffd, 0x7ffffe3, 0x7ffffe4, 0x7ffffe5,
            0xfffec, 0xfffff3, 0xfffed, 0x1fffe6, 0x3fffe9, 0x1fffe7, 0x1fffe8, 0x7ffff3,
            0x3fffea, 0x3fffeb, 0x1ffffee, 0x1ffffef, 0xfffff4, 0xfffff5, 0x3ffffea, 0x7ffff4,
            0x3ffffeb, 0x7ffffe6, 0x3ffffec, 0x3ffffed, 0x7ffffe7, 0x7ffffe8, 0x7ffffe9, 0x7ffffea,
            0x7ffffeb, 0xffffffe, 0x7ffffec, 0x7ffffed, 0x7ffffee, 0x7ffffef, 0x7fffff0, 0x3ffffee,
            0x3fffffff,
        ]
        val HUFFMAN_LENGTHS: IntArray = _a[
            13, 23, 28, 28, 28, 28, 28, 28, 28, 24, 30, 28, 28, 30, 28, 28,
            28, 28, 28, 28, 28, 28, 30, 28, 28, 28, 28, 28, 28, 28, 28, 28,
            6, 10, 10, 12, 13, 6, 8, 11, 10, 10, 8, 11, 8, 6, 6, 6,
            5, 5, 5, 6, 6, 6, 6, 6, 6, 6, 7, 8, 15, 6, 12, 10,
            13, 6, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7,
            7, 7, 7, 7, 7, 7, 7, 7, 8, 7, 8, 13, 19, 13, 14, 6,
            15, 5, 6, 5, 6, 5, 6, 6, 6, 5, 7, 7, 6, 6, 6, 5,
            6, 7, 6, 5, 5, 6, 7, 7, 7, 7, 7, 15, 11, 14, 13, 28,
            20, 22, 20, 20, 22, 22, 22, 23, 22, 23, 23, 23, 23, 23, 24, 23,
            24, 24, 22, 23, 24, 23, 23, 23, 23, 21, 22, 23, 22, 23, 23, 24,
            22, 21, 20, 22, 22, 23, 23, 21, 23, 22, 22, 24, 21, 22, 23, 23,
            21, 21, 22, 21, 23, 22, 23, 23, 20, 22, 22, 22, 23, 22, 22, 23,
            26, 26, 20, 19, 22, 23, 22, 25, 26, 26, 26, 27, 27, 26, 24, 25,
            19, 21, 26, 27, 27, 26, 27, 24, 21, 21, 26, 26, 28, 27, 27, 27,
            20, 24, 20, 21, 22, 21, 21, 23, 22, 22, 25, 25, 24, 24, 26, 23,
            26, 27, 26, 26, 27, 27, 27, 27, 27, 28, 27, 27, 27, 27, 27, 26,
            30,
        ]

        /** The Huffman code as a binary trie: node n has children at 2n and 2n + 1; a leaf holds -1 - symbol. */
        val TRIE: IntArray = IntArray(2 * 520).also { trie ->
            var nodes = 1
            for (symbol in 0..256) {
                var node = 0
                for (bit in HUFFMAN_LENGTHS[symbol] - 1 downTo 0) {
                    val slot = 2 * node + (HUFFMAN_CODES[symbol] ushr bit and 1)
                    if (bit == 0) trie[slot] = -1 - symbol
                    else {
                        if (trie[slot] == 0) trie[slot] = nodes++
                        node = trie[slot]
                    }
                }
            }
        }

        /** A Huffman coded string; EOS inside it, or padding of 8 bits or more or not all ones, is an error (§5.2). */
        fun huffman(coded: ByteArray): String {
            val out = ByteArray(coded.size * 8 / 5 + 1)
            var count = 0
            var node = 0
            var pad = 0
            var ones = true
            for (byte in coded) for (bit in 7 downTo 0) {
                val b = byte.toInt() ushr bit and 1
                val next = TRIE[2 * node + b]
                pad++
                ones = ones && b == 1
                if (next < 0) {
                    require(next != -257) { "EOS inside an HPACK string" }
                    out[count++] = (-1 - next).toByte()
                    node = 0; pad = 0; ones = true
                } else node = next
            }
            require(pad < 8 && ones) { "invalid HPACK Huffman padding" }
            return out.decodeToString(0, count)
        }

        /** [headers] as a block of literals without indexing: names lower-cased, a static name by its index. */
        fun encode(headers: Iterable<HtxHeader>): ByteArray {
            val out = ArrayList<Byte>()
            fun integer(value: Int, prefix: Int, flags: Int) {
                val mask = (1 shl prefix) - 1
                if (value < mask) { out += (flags or value).toByte(); return }
                out += (flags or mask).toByte()
                var rest = value - mask
                while (rest >= 0x80) { out += (rest and 0x7F or 0x80).toByte(); rest = rest ushr 7 }
                out += rest.toByte()
            }
            fun string(text: String) {
                val bytes = text.encodeToByteArray()
                integer(bytes.size, 7, 0)
                bytes.forEach { out += it }
            }
            for (header in headers) {
                val name = header.a.lowercase()
                val index = (0 until STATIC.size).firstOrNull { STATIC[it].a == name }
                if (index != null) integer(index + 1, 4, 0) else { integer(0, 4, 0); string(name) }
                string(header.b)
            }
            return out.toByteArray()
        }
    }
}
