package borg.trikeshed.cli.htx

import borg.trikeshed.htx.*
import borg.trikeshed.lib.*
import borg.trikeshed.parse.jsonOf
import borg.trikeshed.parse.reify
import kotlin.io.encoding.Base64

/** One HTTP exchange; the platform's [HtxRouteService] behind an [HtxClientReactorElement], or a test double. */
typealias HtxTransport = suspend (HtxRequest) -> HtxResponse

/** aria2's two RPC encodings: JSON-RPC 2.0 at `/jsonrpc`, XML-RPC at `/rpc`. */
enum class Aria2Encoding { JSON, XML }

/** A JSON-RPC `error` member or an XML-RPC `fault`: aria2's code and message. */
class Aria2RpcError(val code: Int, message: String) : Exception(message)

/** Every method `system.listMethods` names on aria2 1.37.0. */
val aria2Methods: Series<String> = s_[
    "aria2.addUri", "aria2.addTorrent", "aria2.getPeers", "aria2.addMetalink", "aria2.remove", "aria2.pause",
    "aria2.forcePause", "aria2.pauseAll", "aria2.forcePauseAll", "aria2.unpause", "aria2.unpauseAll", "aria2.forceRemove",
    "aria2.changePosition", "aria2.tellStatus", "aria2.getUris", "aria2.getFiles", "aria2.getServers", "aria2.tellActive",
    "aria2.tellWaiting", "aria2.tellStopped", "aria2.getOption", "aria2.changeUri", "aria2.changeOption",
    "aria2.getGlobalOption", "aria2.changeGlobalOption", "aria2.purgeDownloadResult", "aria2.removeDownloadResult",
    "aria2.getVersion", "aria2.getSessionInfo", "aria2.shutdown", "aria2.forceShutdown", "aria2.getGlobalStat",
    "aria2.saveSession", "system.multicall", "system.listMethods", "system.listNotifications",
]

/**
 * An aria2 RPC endpoint. aria2.* methods carry `token:`[secret] as their first parameter when a secret is set;
 * system.multicall carries it inside each aria2.* call; system.listMethods and system.listNotifications take none.
 * [user]/[passwd] are the deprecated `--rpc-user`/`--rpc-passwd` HTTP Basic credentials.
 */
class Aria2Rpc(
    val url: String,
    val transport: HtxTransport,
    val secret: String? = null,
    val user: String? = null,
    val passwd: String? = null,
) {
    val encoding: Aria2Encoding = if (url.substringBefore('?').trimEnd('/').endsWith("/rpc")) Aria2Encoding.XML else Aria2Encoding.JSON
    var id = 0

    /** [params] with the token placed where aria2 reads it for [method]. */
    fun signed(method: String, params: List<Any?>): List<Any?> = when {
        secret == null -> params
        method == "system.multicall" -> params.map { calls ->
            (calls as? List<*>)?.map { call ->
                val entry = call as? Map<*, *> ?: return@map call
                val name = entry["methodName"] as? String ?: return@map call
                entry.entries.associate { (k, v) -> k.toString() to if (k == "params") signed(name, (v as? List<*>) ?: emptyList<Any?>()) else v }
            } ?: calls
        }
        method.startsWith("aria2.") -> listOf("token:$secret") + params
        else -> params
    }

    suspend fun call(method: String, vararg params: Any?): Any? = call(method, params.toList())

    suspend fun call(method: String, params: List<Any?>): Any? {
        val body = encode(method, signed(method, params))
        var request = parseHtxRequest(url, method = HtxMethod.POST, body = ByteSeries(body))
            .withHeader("Content-Type", if (encoding == Aria2Encoding.JSON) "application/json" else "text/xml")
        if (user != null) request = request.withHeader("Authorization", "Basic " + Base64.encode("$user:${passwd ?: ""}".encodeToByteArray()))
        val response = transport(request)
        val bytes = response.body.toArray()
        if (response.status == 401) throw Aria2RpcError(401, "HTTP 401: the RPC endpoint refused the credentials")
        return decode(bytes, response.status)
    }

    fun encode(method: String, params: List<Any?>): ByteArray = when (encoding) {
        Aria2Encoding.JSON -> jsonOf(_m["jsonrpc" j "2.0", "id" j (++id).toString(), "method" j method, "params" j params.map(::jsonValue)])
        Aria2Encoding.XML -> buildString {
            append("<?xml version=\"1.0\"?><methodCall><methodName>").append(xmlEscape(method)).append("</methodName><params>")
            for (p in params) { append("<param>"); xmlValue(p, this); append("</param>") }
            append("</params></methodCall>")
        }
    }.encodeToByteArray()

    fun decode(bytes: ByteArray, status: Int): Any? = when (encoding) {
        Aria2Encoding.JSON -> {
            val reply = reify(bytes) { it.toLongOrNull() ?: it.toDouble() } as? Map<*, *>
                ?: throw Aria2RpcError(status, "HTTP $status: ${bytes.decodeToString().take(200)}")
            (reply["error"] as? Map<*, *>)?.let { throw Aria2RpcError((it["code"] as? Number)?.toInt() ?: 1, it["message"].toString()) }
            reply["result"]
        }
        Aria2Encoding.XML -> XmlRpcReader(bytes.decodeToString()).response()
    }

    companion object {
        /** A ByteArray goes over JSON-RPC as base64 text, as aria2.addTorrent and addMetalink take it. */
        fun jsonValue(value: Any?): Any? = when (value) {
            is ByteArray -> Base64.encode(value)
            is Map<*, *> -> value.entries.associate { (k, v) -> k.toString() to jsonValue(v) }
            is List<*> -> value.map(::jsonValue)
            else -> value
        }
    }
}

fun xmlEscape(text: String): String = buildString {
    for (c in text) when (c) {
        '<' -> append("&lt;"); '>' -> append("&gt;"); '&' -> append("&amp;"); '"' -> append("&quot;")
        else -> append(c)
    }
}

/** XML-RPC `<value>` of [value]: string, i4, boolean, double, base64, struct, array; null as an empty string. */
fun xmlValue(value: Any?, out: StringBuilder) {
    out.append("<value>")
    when (value) {
        null -> out.append("<string></string>")
        is String -> out.append("<string>").append(xmlEscape(value)).append("</string>")
        is Boolean -> out.append("<boolean>").append(if (value) 1 else 0).append("</boolean>")
        is Int, is Long, is Short, is Byte -> out.append("<int>").append(value).append("</int>")
        is Number -> out.append("<double>").append(value.toDouble()).append("</double>")
        is ByteArray -> out.append("<base64>").append(Base64.encode(value)).append("</base64>")
        is Map<*, *> -> {
            out.append("<struct>")
            for ((k, v) in value) { out.append("<member><name>").append(xmlEscape(k.toString())).append("</name>"); xmlValue(v, out); out.append("</member>") }
            out.append("</struct>")
        }
        is List<*> -> { out.append("<array><data>"); for (v in value) xmlValue(v, out); out.append("</data></array>") }
        else -> out.append("<string>").append(xmlEscape(value.toString())).append("</string>")
    }
    out.append("</value>")
}

/** The XML-RPC subset aria2 answers with: one `<param>`, or a `<fault>` struct. */
class XmlRpcReader(val text: String) {
    var at = 0

    fun response(): Any? {
        tag("methodResponse")
        val name = peekTag()
        return if (name == "fault") {
            tag("fault")
            val fault = value() as? Map<*, *> ?: emptyMap<String, Any?>()
            throw Aria2RpcError((fault["faultCode"] as? Number)?.toInt() ?: 1, fault["faultString"]?.toString() ?: "fault")
        } else { tag("params"); tag("param"); value() }
    }

    fun skipSpace() { while (at < text.length && text[at].isWhitespace()) at++ }

    /** Skips the prolog, comments and whitespace, then reads the next start tag's name without consuming it. */
    fun peekTag(): String {
        while (true) {
            skipSpace()
            if (text.startsWith("<?", at)) { at = text.indexOf("?>", at) + 2; continue }
            if (text.startsWith("<!--", at)) { at = text.indexOf("-->", at) + 3; continue }
            break
        }
        check(at < text.length && text[at] == '<') { "XML-RPC: expected a tag at $at" }
        var end = at + 1
        while (end < text.length && text[end] !in " />\t\r\n") end++
        return text.substring(at + 1, end)
    }

    /** Consumes `<name>`, or a self-closed `<name/>` and returns false. */
    fun tag(name: String): Boolean {
        check(peekTag() == name) { "XML-RPC: expected <$name> at $at, found <${peekTag()}>" }
        val close = text.indexOf('>', at)
        val selfClosed = text[close - 1] == '/'
        at = close + 1
        return !selfClosed
    }

    fun end(name: String) {
        skipSpace()
        check(text.startsWith("</$name", at)) { "XML-RPC: expected </$name> at $at" }
        at = text.indexOf('>', at) + 1
    }

    fun chars(): String {
        val stop = text.indexOf('<', at)
        return unescape(text.substring(at, stop)).also { at = stop }
    }

    fun value(): Any? {
        if (!tag("value")) return ""
        val inner = at
        skipSpace()
        if (at >= text.length || text[at] != '<' || text.startsWith("</value", at)) {
            at = inner
            return chars().also { end("value") }
        }
        val type = peekTag()
        val open = tag(type)
        val out: Any? = if (!open) when (type) { "struct" -> emptyMap<String, Any?>(); "array" -> emptyList<Any?>(); else -> "" } else when (type) {
            "string" -> chars()
            "i4", "int", "i8" -> chars().trim().toLong()
            "boolean" -> chars().trim() == "1"
            "double" -> chars().trim().toDouble()
            "base64" -> Base64.decode(chars().filterNot { it.isWhitespace() })
            "dateTime.iso8601" -> chars()
            "struct" -> buildMap {
                while (peekTag() == "member") {
                    tag("member"); tag("name"); val key = chars(); end("name"); put(key, value()); end("member")
                }
            }
            "array" -> {
                val items = ArrayList<Any?>()
                if (tag("data")) { while (peekTagOrEnd() == "value") items += value(); end("data") }
                items
            }
            else -> error("XML-RPC: unknown type <$type>")
        }
        if (open) end(type)
        end("value")
        return out
    }

    fun peekTagOrEnd(): String? { skipSpace(); return if (text.startsWith("</", at)) null else peekTag() }

    companion object {
        fun unescape(s: String): String {
            if ('&' !in s) return s
            val out = StringBuilder()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c != '&') { out.append(c); i++; continue }
                val semi = s.indexOf(';', i)
                val entity = s.substring(i + 1, semi)
                when {
                    entity == "lt" -> out.append('<'); entity == "gt" -> out.append('>'); entity == "amp" -> out.append('&')
                    entity == "quot" -> out.append('"'); entity == "apos" -> out.append('\'')
                    entity.startsWith("#x") -> appendCodePoint(out, entity.substring(2).toInt(16))
                    entity.startsWith("#") -> appendCodePoint(out, entity.substring(1).toInt())
                    else -> out.append('&').append(entity).append(';')
                }
                i = semi + 1
            }
            return out.toString()
        }

        fun appendCodePoint(out: StringBuilder, cp: Int) {
            if (cp < 0x10000) out.append(cp.toChar()) else {
                val v = cp - 0x10000
                out.append((0xD800 + (v shr 10)).toChar()).append((0xDC00 + (v and 0x3FF)).toChar())
            }
        }
    }
}
