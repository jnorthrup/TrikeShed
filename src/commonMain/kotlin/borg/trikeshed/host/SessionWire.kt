package borg.trikeshed.host

/**
 * One line of the session socket: a request (an id and the line to run) or a reply (the id, the
 * exit code, the streams, and the Nix expression still waiting for an evaluator).
 */
sealed class SessionMessage {
    abstract val id: String?

    data class Request(override val id: String?, val text: String) : SessionMessage()
    data class Reply(
        override val id: String?,
        val code: Int,
        val out: String,
        val err: String,
        val pending: String? = null,
    ) : SessionMessage()
}

/** The socket's newline-delimited JSON, read with [JsonSettings] and written here. */
object SessionWire {
    fun encode(m: SessionMessage): String = when (m) {
        is SessionMessage.Request ->
            """{"kind":"request","id":${quote(m.id)},"text":${quote(m.text)}}"""
        is SessionMessage.Reply ->
            """{"kind":"reply","id":${quote(m.id)},"code":${m.code},"out":${quote(m.out)},"err":${quote(m.err)}""" +
                (m.pending?.let { ""","pending":${quote(it)}""" } ?: "") + "}"
    }

    fun decode(line: String): SessionMessage {
        val f = JsonSettings.parse(line)
        return when (f["kind"]) {
            "request" -> SessionMessage.Request(nullIfNull(f["id"]), f["text"] ?: throw IllegalArgumentException("a request needs text: $line"))
            "reply" -> SessionMessage.Reply(
                nullIfNull(f["id"]),
                f["code"]?.toInt() ?: throw IllegalArgumentException("a reply needs a code: $line"),
                f["out"].orEmpty(),
                f["err"].orEmpty(),
                nullIfNull(f["pending"]),
            )
            else -> throw IllegalArgumentException("not a session message: $line")
        }
    }

    // The settings reader keeps every value as text, so JSON null arrives as the word "null";
    // an id or a pending expression that is literally "null" is not distinguishable, and that is fine.
    private fun nullIfNull(s: String?): String? = s?.takeUnless { it == "null" }

    fun quote(s: String?): String {
        if (s == null) return "null"
        val b = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> b.append("\\\"")
                '\\' -> b.append("\\\\")
                '\n' -> b.append("\\n")
                '\r' -> b.append("\\r")
                '\t' -> b.append("\\t")
                else -> if (c < ' ') b.append("\\u").append(c.code.toString(16).padStart(4, '0')) else b.append(c)
            }
        }
        return b.append('"').toString()
    }
}

/**
 * The session socket's protocol over one [Init]: a request line in, a reply line out, with the
 * session's state kept across requests.
 */
class SessionServer(val host: Host = Host()) {
    private val out = StringBuilder()
    private val err = StringBuilder()

    /** One request line; the reply line. Throws if the line is not a request. */
    suspend fun serve(line: String): String {
        val request = SessionWire.decode(line) as? SessionMessage.Request
            ?: throw IllegalArgumentException("a server takes request lines: $line")
        out.clear()
        err.clear()
        val served = Init(host = host, write = { out.append(it) }, writeErr = { err.append(it) })
        val code = served.step(request.text)
        return SessionWire.encode(
            SessionMessage.Reply(request.id, code, out.toString(), err.toString(), served.pending?.render()),
        )
    }
}
