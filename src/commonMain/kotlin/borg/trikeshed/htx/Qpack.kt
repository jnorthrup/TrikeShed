package borg.trikeshed.htx

import borg.trikeshed.lib.*

/**
 * RFC 9204 QPACK with the static table only: no dynamic table is offered (SETTINGS_QPACK_MAX_TABLE_CAPACITY 0), so
 * no encoder or decoder stream is owed and a field section that needs an insert is refused. [encode] writes static
 * indexed lines, static name references and literal names; strings are written raw and read raw or Huffman coded.
 */
object Qpack {
    /** One field section: its prefix, then field lines against the static table. */
    fun decode(section: ByteArray): List<HtxHeader> {
        val out = ArrayList<HtxHeader>()
        var at = 0
        fun integer(prefix: Int): Int {
            require(at < section.size) { "QPACK integer cut short" }
            val mask = (1 shl prefix) - 1
            var value = section[at++].toInt() and mask
            if (value < mask) return value
            var shift = 0
            while (true) {
                require(at < section.size) { "QPACK integer cut short" }
                val b = section[at++].toInt() and 0xFF
                require(shift <= 21) { "QPACK integer overflow" }
                value += (b and 0x7F) shl shift
                shift += 7
                if (b and 0x80 == 0) return value
            }
        }
        fun string(prefix: Int): String {
            require(at < section.size) { "QPACK string cut short" }
            val coded = section[at].toInt() and (1 shl prefix) != 0
            val length = integer(prefix)
            require(length <= section.size - at) { "QPACK string longer than its section" }
            val raw = section.copyOfRange(at, at + length)
            at += length
            return if (coded) Hpack.huffman(raw) else raw.decodeToString()
        }
        fun static(index: Int): HtxHeader {
            require(index < STATIC.size) { "QPACK static index $index outside the table" }
            return STATIC[index]
        }
        require(integer(8) == 0) { "QPACK field section needs the dynamic table, which is not offered" }
        integer(7)
        while (at < section.size) {
            val b = section[at].toInt() and 0xFF
            when {
                b and 0x80 != 0 -> {
                    require(b and 0x40 != 0) { "QPACK dynamic reference, the table is not offered" }
                    out += static(integer(6))
                }
                b and 0x40 != 0 -> {
                    require(b and 0x10 != 0) { "QPACK dynamic name reference, the table is not offered" }
                    out += static(integer(4)).a j string(7)
                }
                b and 0x20 != 0 -> out += string(3) j string(7)
                else -> throw IllegalArgumentException("QPACK post-base reference, the table is not offered")
            }
        }
        return out
    }

    /** [headers] as a field section: names lower-cased; a static entry by index, a static name by reference. */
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
        fun string(text: String, prefix: Int, flags: Int) {
            val bytes = text.encodeToByteArray()
            integer(bytes.size, prefix, flags)
            bytes.forEach { out += it }
        }
        out += 0.toByte(); out += 0.toByte()
        for (header in headers) {
            val name = header.a.lowercase()
            val exact = (0 until STATIC.size).firstOrNull { STATIC[it].a == name && STATIC[it].b == header.b }
            val named = exact ?: (0 until STATIC.size).firstOrNull { STATIC[it].a == name }
            when {
                exact != null -> integer(exact, 6, 0xC0)
                named != null -> { integer(named, 4, 0x50); string(header.b, 7, 0) }
                else -> { string(name, 3, 0x20); string(header.b, 7, 0) }
            }
        }
        return out.toByteArray()
    }

    /** Appendix A. */
    val STATIC: Series<HtxHeader> = s_[
        ":authority" j "", ":path" j "/", "age" j "0", "content-disposition" j "", "content-length" j "0",
        "cookie" j "", "date" j "", "etag" j "", "if-modified-since" j "", "if-none-match" j "",
        "last-modified" j "", "link" j "", "location" j "", "referer" j "", "set-cookie" j "",
        ":method" j "CONNECT", ":method" j "DELETE", ":method" j "GET", ":method" j "HEAD", ":method" j "OPTIONS",
        ":method" j "POST", ":method" j "PUT", ":scheme" j "http", ":scheme" j "https", ":status" j "103",
        ":status" j "200", ":status" j "304", ":status" j "404", ":status" j "503", "accept" j "*/*",
        "accept" j "application/dns-message", "accept-encoding" j "gzip, deflate, br", "accept-ranges" j "bytes",
        "access-control-allow-headers" j "cache-control", "access-control-allow-headers" j "content-type",
        "access-control-allow-origin" j "*", "cache-control" j "max-age=0", "cache-control" j "max-age=2592000",
        "cache-control" j "max-age=604800", "cache-control" j "no-cache", "cache-control" j "no-store",
        "cache-control" j "public, max-age=31536000", "content-encoding" j "br", "content-encoding" j "gzip",
        "content-type" j "application/dns-message", "content-type" j "application/javascript",
        "content-type" j "application/json", "content-type" j "application/x-www-form-urlencoded",
        "content-type" j "image/gif", "content-type" j "image/jpeg", "content-type" j "image/png",
        "content-type" j "text/css", "content-type" j "text/html; charset=utf-8", "content-type" j "text/plain",
        "content-type" j "text/plain;charset=utf-8", "range" j "bytes=0-",
        "strict-transport-security" j "max-age=31536000",
        "strict-transport-security" j "max-age=31536000; includesubdomains",
        "strict-transport-security" j "max-age=31536000; includesubdomains; preload",
        "vary" j "accept-encoding", "vary" j "origin", "x-content-type-options" j "nosniff",
        "x-xss-protection" j "1; mode=block", ":status" j "100", ":status" j "204", ":status" j "206",
        ":status" j "302", ":status" j "400", ":status" j "403", ":status" j "421", ":status" j "425",
        ":status" j "500", "accept-language" j "", "access-control-allow-credentials" j "FALSE",
        "access-control-allow-credentials" j "TRUE", "access-control-allow-headers" j "*",
        "access-control-allow-methods" j "get", "access-control-allow-methods" j "get, post, options",
        "access-control-allow-methods" j "options", "access-control-expose-headers" j "content-length",
        "access-control-request-headers" j "content-type", "access-control-request-method" j "get",
        "access-control-request-method" j "post", "alt-svc" j "clear", "authorization" j "",
        "content-security-policy" j "script-src 'none'; object-src 'none'; base-uri 'none'", "early-data" j "1",
        "expect-ct" j "", "forwarded" j "", "if-range" j "", "origin" j "", "purpose" j "prefetch", "server" j "",
        "timing-allow-origin" j "*", "upgrade-insecure-requests" j "1", "user-agent" j "", "x-forwarded-for" j "",
        "x-frame-options" j "deny", "x-frame-options" j "sameorigin",
    ]
}
