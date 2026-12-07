package borg.trikeshed.cli.htx

import borg.trikeshed.htx.*
import borg.trikeshed.lib.*
import borg.trikeshed.parse.reify
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlinx.datetime.toLocalDateTime

/** Options the `ipfs` binary reads itself and never sends to the daemon. */
val kuboLocalOptions: Set<String> = setOf("api", "encoding", "repo-dir", "config-file", "config", "debug", "help", "h")

/** One file or directory of a multipart request body, named by its path relative to the operand's parent. */
class KuboPart(val name: String, val directory: Boolean, val bytes: ByteArray)

/** The `/api/v0` HTTP base for a Kubo API multiaddr (`/ip4/H/tcp/P`, also ip6 and dns, with an optional `/http`, `/https` or `/tls/http` tail) or URL. */
fun kuboApiBase(address: String): String {
    val api = address.trim()
    if (api.startsWith("http://") || api.startsWith("https://")) return api.trimEnd('/')
    val parts = api.split('/').filter { it.isNotEmpty() }
    if (parts.size < 4 || parts[2] != "tcp") throw KuboCliError("unsupported API address: $api")
    val host = when (parts[0]) {
        "ip6" -> "[${parts[1]}]"
        "ip4", "dns", "dns4", "dns6" -> parts[1]
        else -> throw KuboCliError("unsupported API address: $api")
    }
    val secure = "https" in parts.drop(4) || "tls" in parts.drop(4)
    return "${if (secure) "https" else "http"}://$host:${parts[3]}"
}

/** Go's url.QueryEscape: unreserved bytes pass, space is `+`, every other byte is `%XX`. */
fun goQueryEscape(text: String): String = buildString {
    for (b in text.encodeToByteArray()) {
        val c = b.toInt() and 0xff
        when {
            c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code -> append(c.toChar())
            c == ' '.code -> append('+')
            else -> append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
    }
}

/** Go's url.PathEscape, which go-ipfs-cmds uses for a multipart filename. */
fun goPathEscape(text: String): String = goQueryEscape(text).replace("+", "%20")

/** go-ipfs-cmds' request query: every option the user set (canonical names, sorted as url.Values encodes) and each `arg`. */
fun kuboQuery(argv: KuboArgv, arguments: List<String>): String {
    val pairs = ArrayList<Pair<String, String>>()
    for ((name, values) in argv.options) if (name !in kuboLocalOptions) values.forEach { pairs += name to it }
    arguments.forEach { pairs += "arg" to it }
    pairs += "encoding" to "json"
    pairs += "stream-channels" to "true"
    return pairs.sortedBy { it.first }.joinToString("&") { "${goQueryEscape(it.first)}=${goQueryEscape(it.second)}" }
}

/** A multipart/form-data body the way go-ipfs-cmds' MultiFileReader writes one. */
fun kuboMultipart(parts: List<KuboPart>, boundary: String): ByteArray {
    val out = ArrayList<Byte>()
    fun put(text: String) { for (b in text.encodeToByteArray()) out += b }
    for (part in parts) {
        put("--$boundary\r\n")
        put("Content-Disposition: form-data; name=\"file\"; filename=\"${goPathEscape(part.name)}\"\r\n")
        put("Content-Type: ${if (part.directory) "application/x-directory" else "application/octet-stream"}\r\n\r\n")
        for (b in part.bytes) out += b
        put("\r\n")
    }
    put("--$boundary--\r\n")
    return out.toByteArray()
}

/** The daemon's error object, or its plain-text error body. */
class KuboApiError(message: String, val code: Int = 0) : Exception(message)

/**
 * A Kubo HTTP RPC client: POST `/api/v0/<command path>?arg=..&<option>=..`, files as multipart. [auth] is
 * `--api-auth` (`basic:user:password` or `bearer:token`).
 */
class KuboRpc(val base: String, val transport: HtxTransport, val auth: String? = null) {
    class Reply(val status: Int, val headers: HtxHeaders, val body: ByteArray) {
        val contentType: String get() = headers.headerValue("Content-Type") ?: ""
        val streamed: Boolean get() = headers.headerValue("X-Stream-Output") != null
        val json: Boolean get() = !streamed && contentType.startsWith("application/json")
    }

    suspend fun post(endpoint: String, query: String, parts: List<KuboPart>?): Reply {
        val url = "$base$endpoint?$query"
        val boundary = (1..30).joinToString("") { Random.nextInt(256).toString(16).padStart(2, '0') }
        val body = parts?.let { kuboMultipart(it, boundary) } ?: ByteArray(0)
        var request = parseHtxRequest(url, method = HtxMethod.POST, body = ByteSeries(body))
            .withHeader("User-Agent", "go-ipfs-cmds/http")
            .withHeader("Content-Type", if (parts != null) "multipart/form-data; boundary=$boundary" else "application/octet-stream")
        if (parts == null) request = request.withHeader("Content-Length", "0")
        auth?.let { request = request.withHeader("Authorization", kuboAuthorization(it)) }
        val response = transport(request.copy(timeoutMs = Int.MAX_VALUE.toLong()))
        val reply = Reply(response.status, response.headers, response.body.toArray())
        if (reply.status !in 200..299) throw KuboApiError(errorMessage(reply), runCatching { ((reify(reply.body) as? Map<*, *>)?.get("Code") as? Number)?.toInt() }.getOrNull() ?: 0)
        return reply
    }

    fun errorMessage(reply: Reply): String {
        val text = reply.body.decodeToString().trim()
        val value = runCatching { reify(reply.body) as? Map<*, *> }.getOrNull()
        return value?.get("Message")?.toString() ?: text.ifEmpty { "HTTP ${reply.status}" }
    }
}

fun kuboAuthorization(auth: String): String = when {
    auth.startsWith("basic:") -> "Basic " + Base64.encode(auth.removePrefix("basic:").encodeToByteArray())
    auth.startsWith("bearer:") -> "Bearer " + auth.removePrefix("bearer:")
    else -> throw KuboCliError("invalid api-auth: use basic:<user>:<password> or bearer:<token>")
}

/** The JSON values of a reply: one object, or one per line of a streamed (`X-Chunked-Output`) reply. */
fun kuboValues(body: ByteArray): List<Any?> = body.decodeToString().split('\n').filter { it.isNotBlank() }.map {
    reify(it.encodeToByteArray()) { n -> n.toLongOrNull() ?: n.toDouble() }
}

/** Go's encoding/json output: compact, or MarshalIndent with [indent]; `<`, `>`, `&` escaped as Go's encoder does. */
fun goJson(value: Any?, indent: String? = null, depth: Int = 0): String = buildString { goJson(value, indent, depth, this) }

fun goJson(value: Any?, indent: String?, depth: Int, out: StringBuilder) {
    fun newline(level: Int) { if (indent != null) { out.append('\n'); repeat(level) { out.append(indent) } } }
    when (value) {
        null -> out.append("null")
        is String -> {
            out.append('"')
            for (c in value) when (c) {
                '"' -> out.append("\\\""); '\\' -> out.append("\\\\"); '\n' -> out.append("\\n"); '\r' -> out.append("\\r"); '\t' -> out.append("\\t")
                '<' -> out.append("\\u003c"); '>' -> out.append("\\u003e"); '&' -> out.append("\\u0026")
                ' ' -> out.append("\\u2028"); ' ' -> out.append("\\u2029")
                else -> if (c.code < 0x20) out.append("\\u").append(c.code.toString(16).padStart(4, '0')) else out.append(c)
            }
            out.append('"')
        }
        is Double -> out.append(if (value == kotlin.math.floor(value) && kotlin.math.abs(value) < 1e21) value.toLong().toString() else value.toString())
        is Number, is Boolean -> out.append(value.toString())
        is Map<*, *> -> {
            if (value.isEmpty()) { out.append("{}"); return }
            out.append('{')
            var first = true
            for ((k, v) in value) {
                if (!first) out.append(',')
                first = false
                newline(depth + 1)
                goJson(k.toString(), indent, depth + 1, out)
                out.append(if (indent != null) ": " else ":")
                goJson(v, indent, depth + 1, out)
            }
            newline(depth)
            out.append('}')
        }
        is List<*> -> {
            if (value.isEmpty()) { out.append("[]"); return }
            out.append('[')
            value.forEachIndexed { i, v -> if (i > 0) out.append(','); newline(depth + 1); goJson(v, indent, depth + 1, out) }
            newline(depth)
            out.append(']')
        }
        else -> goJson(value.toString(), indent, depth, out)
    }
}

/** text/tabwriter as Kubo configures it (minwidth 1, tabwidth 2, padding 1, spaces): every cell but a line's last is padded to its column. */
fun tabwriter(lines: List<String>): String {
    val rows = lines.map { it.split('\t') }
    val widths = IntArray(rows.maxOfOrNull { it.size } ?: 0)
    for (row in rows) for (i in 0 until row.size - 1) widths[i] = maxOf(widths[i], row[i].length + 1)
    return rows.joinToString("") { row -> row.mapIndexed { i, cell -> if (i < row.size - 1) cell.padEnd(widths[i]) else cell }.joinToString("") + "\n" }
}

private fun Any?.field(name: String): Any? = (this as? Map<*, *>)?.get(name)
private fun Any?.text(name: String): String = when (val v = field(name)) { null -> ""; is Map<*, *> -> v["/"]?.toString() ?: goJson(v); else -> v.toString() }
private fun Any?.items(name: String): List<Any?> = (field(name) as? List<*>) ?: emptyList()

/**
 * The text encoders (and CLI PostRun output) of Kubo commands: what `ipfs <command>` prints for each value the
 * daemon returns. A command missing here prints its value as indented JSON.
 */
val kuboTextRenderers: Map<String, (KuboArgv, Any?) -> String> = mapOf(
    "version" to { argv, v ->
        val commit = if (argv.flag("commit")) v.text("Commit").let { if (it.isEmpty()) "" else "-$it" } else ""
        when {
            argv.flag("all") -> "Kubo version: ${v.text("Version")}${v.text("Commit").let { if (it.isEmpty()) "" else "-$it" }}\nRepo version: ${v.text("Repo")}\nSystem version: ${v.text("System")}\nGolang version: ${v.text("Golang")}\n"
            argv.flag("repo") -> v.text("Repo") + "\n"
            argv.flag("number") -> v.text("Version") + commit + "\n"
            else -> "ipfs version ${v.text("Version")}$commit\n"
        }
    },
    "id" to { argv, v ->
        argv.value("format")?.let { f ->
            f.replace("<id>", v.text("ID")).replace("<aver>", v.text("AgentVersion")).replace("<pver>", v.text("ProtocolVersion"))
                .replace("<pubkey>", v.text("PublicKey")).replace("<addrs>", v.items("Addresses").joinToString("\n")).replace("<protocols>", v.items("Protocols").joinToString("\n"))
                .replace("\\n", "\n").replace("\\t", "\t")
        } ?: (goJson(v, "\t") + "\n")
    },
    "add" to { argv, v ->
        when {
            v.field("Hash") == null || argv.flag("silent") || argv.flag("quieter") -> ""
            argv.flag("quiet") -> v.text("Hash") + "\n"
            else -> "added ${v.text("Hash")} ${v.text("Name")}\n"
        }
    },
    "pin ls" to { argv, v ->
        fun row(cid: String, entry: Any?) = when {
            argv.flag("quiet") -> "$cid\n"
            argv.flag("names") && entry.text("Name").isNotEmpty() -> "$cid ${entry.text("Type")} ${entry.text("Name")}\n"
            else -> "$cid ${entry.text("Type")}\n"
        }
        (v.field("Keys") as? Map<*, *>)?.entries?.joinToString("") { (k, e) -> row(k.toString(), e) } ?: row(v.text("Cid"), v)
    },
    "pin add" to { argv, v -> v.items("Pins").joinToString("") { "pinned $it ${if (argv.value("recursive") == "false") "directly" else "recursively"}\n" } },
    "pin rm" to { _, v -> v.items("Pins").joinToString("") { "unpinned $it\n" } },
    "pin update" to { _, v -> v.items("Pins").let { if (it.size == 2) "updated ${it[0]} to ${it[1]}\n" else "" } },
    "key list" to { argv, v ->
        val keys = v.items("Keys")
        if (argv.flag("l")) tabwriter(keys.map { "${it.text("Id")}\t${it.text("Name")}\t" }) else keys.joinToString("") { it.text("Name") + "\n" }
    },
    "key gen" to { _, v -> v.text("Id") + "\n" },
    "key import" to { _, v -> v.text("Id") + "\n" },
    "key rm" to { argv, v ->
        val keys = v.items("Keys")
        if (argv.flag("l")) tabwriter(keys.map { "${it.text("Id")}\t${it.text("Name")}\t" }) else keys.joinToString("") { it.text("Name") + "\n" }
    },
    "key rename" to { _, v -> "Key ${v.text("Id")} renamed to ${v.text("Now")}${if (v.field("Overwrite") == true) " with overwriting" else ""}\n" },
    "block stat" to { _, v -> "Key: ${v.text("Key")}\nSize: ${v.text("Size")}\n" },
    "block put" to { _, v -> v.text("Key") + "\n" },
    "block rm" to { argv, v -> if (argv.flag("quiet") || v.text("Error").isNotEmpty()) "" else "removed ${v.text("Hash")}\n" },
    "resolve" to { _, v -> v.text("Path") + "\n" },
    "name resolve" to { _, v -> v.text("Path") + "\n" },
    "dns" to { _, v -> v.text("Path") + "\n" },
    "name publish" to { _, v -> "Published to ${v.text("Name")}: ${v.text("Value")}\n" },
    "refs" to { _, v -> if (v.text("Err").isEmpty()) v.text("Ref") + "\n" else "" },
    "refs local" to { _, v -> if (v.text("Err").isEmpty()) v.text("Ref") + "\n" else "" },
    "repo gc" to { argv, v -> if (v.text("Error").isNotEmpty()) "" else if (argv.flag("quiet")) v.text("Key") + "\n" else "removed ${v.text("Key")}\n" },
    "stats repo" to { argv, v -> kuboRepoStat(argv, v) },
    "stats bw" to { _, v -> "Bandwidth\nTotalIn: ${humanizeBytes(v.long("TotalIn"))}\nTotalOut: ${humanizeBytes(v.long("TotalOut"))}\nRateIn: ${humanizeBytes(v.long("RateIn"))}/s\nRateOut: ${humanizeBytes(v.long("RateOut"))}/s\n" },
    "dag stat" to { _, v ->
        val stats = v.items("DagStats")
        val width = stats.firstOrNull()?.text("Cid")?.length ?: 3
        buildString {
            append('\n').append("CID".padEnd(width)).append('\t').append("Blocks".padEnd(15)).append("\tSize\n")
            for (d in stats) append(d.text("Cid")).append('\t').append(d.long("NumBlocks").toString().padEnd(15)).append('\t').append(d.long("Size")).append('\n')
            val ratio = (v.field("Ratio") as? Number)?.toDouble() ?: 0.0
            append("\nSummary\nTotal Size: ${v.long("TotalSize")} (${humanizeBytes(v.long("TotalSize"))})\nUnique Blocks: ${v.long("UniqueBlocks")}\n")
            append("Shared Size: ${v.long("SharedSize")} (${humanizeBytes(v.long("SharedSize"))})\nRatio: ${goFixed6(ratio)}\n\n\n")
        }
    },
    "cid bases" to { argv, v ->
        val rows = (v as? List<*>).orEmpty().sortedWith { a, b ->
            val ca = a.long("Code").toInt(); val cb = b.long("Code").toInt()
            val n = ca.toChar().lowercaseChar().compareTo(cb.toChar().lowercaseChar())
            if (n != 0) n else cb.compareTo(ca)
        }
        rows.joinToString("") { r ->
            val code = r.long("Code").toInt()
            val c = if (code in 0x21..0x7e) code.toChar() else ' '
            val prefix = argv.flag("prefix"); val numeric = argv.flag("numeric")
            when {
                prefix && numeric -> "$c ${code.toString().padStart(7)}  ${r.text("Name")}\n"
                prefix -> "$c  ${r.text("Name")}\n"
                numeric -> "${code.toString().padStart(7)}  ${r.text("Name")}\n"
                else -> r.text("Name") + "\n"
            }
        }
    },
    "cid codecs" to { argv, v -> kuboCodeList(argv, v) },
    "cid hashes" to { argv, v -> kuboCodeList(argv, v) },
    "repo stat" to { argv, v ->
        tabwriter(buildList {
            if (!argv.flag("size-only")) add("NumObjects:\t${v.text("NumObjects")}")
            add("RepoSize:\t${v.text("RepoSize")}")
            add("StorageMax:\t${v.text("StorageMax")}")
            if (!argv.flag("size-only")) { add("RepoPath:\t${v.text("RepoPath")}"); add("Version:\t${v.text("Version")}") }
        })
    },
    "repo version" to { argv, v -> if (argv.flag("quiet")) v.text("Version") + "\n" else "ipfs repo version fs-repo@${v.text("Version")}\n" },
    "config" to { _, v -> when (val value = v.field("Value")) { is String -> value + "\n"; else -> goJson(value, "  ") + "\n" } },
    "config show" to { _, v -> goJson(v, "  ") + "\n" },
    "config profile apply" to { _, v -> "" },
    "swarm peers" to { argv, v ->
        v.items("Peers").joinToString("") { p ->
            buildString {
                append(p.text("Addr")).append("/p2p/").append(p.text("Peer"))
                if (argv.flag("latency")) append(' ').append(p.text("Latency"))
                if (argv.flag("direction")) append(' ').append(if ((p.field("Direction") as? Number)?.toInt() == 1) "inbound" else "outbound")
                append('\n')
            }
        }
    },
    "swarm addrs local" to { _, v -> v.items("Strings").joinToString("") { "$it\n" } },
    "swarm addrs listen" to { _, v -> v.items("Strings").joinToString("") { "$it\n" } },
    "swarm connect" to { _, v -> v.items("Strings").joinToString("") { "$it\n" } },
    "swarm disconnect" to { _, v -> v.items("Strings").joinToString("") { "$it\n" } },
    "bootstrap" to { _, v -> v.items("Peers").joinToString("") { "$it\n" } },
    "bootstrap list" to { _, v -> v.items("Peers").joinToString("") { "$it\n" } },
    "bootstrap add" to { _, v -> v.items("Peers").joinToString("") { "added $it\n" } },
    "bootstrap rm" to { _, v -> v.items("Peers").joinToString("") { "removed $it\n" } },
    "bootstrap rm all" to { _, v -> v.items("Peers").joinToString("") { "removed $it\n" } },
    "files ls" to { argv, v ->
        v.items("Entries").joinToString("") { e ->
            if (argv.flag("long")) "${e.text("Name")}${if ((e.field("Type") as? Number)?.toInt() == 1) "/" else ""}\t${e.text("Hash")}\t${e.text("Size")}\n" else e.text("Name") + "\n"
        }
    },
    "files stat" to { argv, v ->
        val mode = v.long("Mode")
        val mtime = v.long("Mtime")
        val format = when {
            argv.flag("hash") -> "<hash>"
            argv.flag("size") -> "<cumulsize>"
            else -> argv.value("format") ?: "<hash>\nSize: <size>\nCumulativeSize: <cumulsize>\nChildBlocks: <childs>\nType: <type>\nMode: <mode> (<mode-octal>)\nMtime: <mtime>"
        }
        format.replace("<hash>", v.text("Hash")).replace("<size>", v.long("Size").toString()).replace("<cumulsize>", v.long("CumulativeSize").toString())
            .replace("<childs>", v.long("Blocks").toString()).replace("<type>", v.text("Type"))
            .replace("<mode>", if (mode == 0L) "not set" else goFileMode(mode).lowercase())
            .replace("<mode-octal>", if (mode == 0L) "not set" else "0" + (mode and 0x1FF).toString(8))
            .replace("<mtime>", if (mtime <= 0) "not set" else goUtcStamp(mtime))
            .replace("<mtime-secs>", if (mtime <= 0) "not set" else mtime.toString())
            .replace("<mtime-nsecs>", if (mtime <= 0) "not set" else v.long("MtimeNsecs").toString()) + "\n"
    },
    "dag put" to { _, v -> v.text("Cid") + "\n" },
    "dag import" to { _, v -> v.field("Root")?.let { r -> "Pinned root\t${r.text("Cid")}\t${r.text("PinErrorMsg").ifEmpty { "success" }}\n" } ?: "" },
    "dag resolve" to { _, v -> v.text("Cid") + v.text("RemPath").let { if (it.isEmpty()) "" else "/$it" } + "\n" },
    "cid base32" to { _, v -> if (v.text("ErrorMsg").isEmpty()) v.text("Formatted") + "\n" else "" },
    "cid format" to { _, v -> if (v.text("ErrorMsg").isEmpty()) v.text("Formatted") + "\n" else "" },
    "pubsub ls" to { _, v -> v.items("Strings").joinToString("") { "$it\n" } },
    "pubsub peers" to { _, v -> v.items("Strings").joinToString("") { "$it\n" } },
    "routing findprovs" to { _, v -> if ((v.field("Type") as? Number)?.toInt() == 4) v.items("Responses").joinToString("") { it.text("ID") + "\n" } else "" },
    "routing findpeer" to { _, v -> if ((v.field("Type") as? Number)?.toInt() == 2) v.items("Responses").flatMap { it.items("Addrs") }.joinToString("") { "$it\n" } else "" },
    "commands" to { argv, v ->
        val out = ArrayList<String>()
        fun walk(prefix: String, cmd: Any?) {
            val here = prefix + cmd.text("Name")
            out += here
            if (prefix.isNotEmpty() && argv.flag("flags")) for (o in cmd.items("Options"))
                out += (o.field("Names") as? List<*>).orEmpty().joinToString(" / ") { n -> "$here " + (if (n.toString().length == 1) "-$n" else "--$n") }
            for (sub in cmd.items("Subcommands")) walk("$here ", sub)
        }
        walk("", v)
        // The ipfs binary's own tree also holds the commands that never reach the daemon (daemon, init, ...).
        for (c in kuboCommands.values) if (c.run == KuboRun.LOCAL) for (n in 1..c.path.size) {
            val here = "ipfs " + c.path.take(n).joinToString(" ")
            if (here !in out) out += here
        }
        out.sorted().joinToString("") { "$it\n" }
    },
)

private fun Any?.long(name: String): Long = when (val x = field(name)) { is Number -> x.toLong(); is String -> x.toLongOrNull() ?: 0L; else -> 0L }

fun kuboRepoStat(argv: KuboArgv, v: Any?): String = tabwriter(buildList {
    fun size(n: String) = if (argv.flag("human")) humanizeBytes(v.long(n)) else v.long(n).toString()
    if (!argv.flag("size-only")) add("NumObjects:\t${v.long("NumObjects")}")
    add("RepoSize:\t${size("RepoSize")}")
    add("StorageMax:\t${size("StorageMax")}")
    if (!argv.flag("size-only")) { add("RepoPath:\t${v.text("RepoPath")}"); add("Version:\t${v.text("Version")}") }
})

private fun kuboCodeList(argv: KuboArgv, v: Any?): String = (v as? List<*>).orEmpty().sortedBy { it.long("Code") }.joinToString("") { r ->
    if (argv.flag("numeric")) "${r.long("Code").toString().padStart(5)}  ${r.text("Name")}\n" else r.text("Name") + "\n"
}

/** go-humanize's Bytes: SI units, one decimal under 10. */
fun humanizeBytes(size: Long): String {
    if (size < 10) return "$size B"
    val units = arrayOf("B", "kB", "MB", "GB", "TB", "PB", "EB")
    var e = 0
    var base = 1.0
    while (e + 1 < units.size && size >= base * 1000) { base *= 1000; e++ }
    val value = kotlin.math.floor(size / base * 10 + 0.5) / 10
    return if (value < 10) "${goFixed(value, 1)} ${units[e]}" else "${kotlin.math.round(value).toLong()} ${units[e]}"
}

fun goFixed(value: Double, digits: Int): String {
    var scale = 1L; repeat(digits) { scale *= 10 }
    val n = kotlin.math.round(kotlin.math.abs(value) * scale).toLong()
    val sign = if (value < 0 && n != 0L) "-" else ""
    return if (digits == 0) "$sign$n" else "$sign${n / scale}.${(n % scale).toString().padStart(digits, '0')}"
}

fun goFixed6(value: Double): String = goFixed(value, 6)

/** Go's os.FileMode.String() of a unixfs mode taken as a FileMode: type letters from the high bits, then rwx. */
fun goFileMode(mode: Long): String = buildString {
    val types = "dalTLDpSugct?"
    for ((i, c) in types.withIndex()) if (mode and (1L shl (31 - i)) != 0L) append(c)
    if (isEmpty()) append('-')
    val rwx = "rwxrwxrwx"
    for (i in 0 until 9) append(if (mode and (1L shl (8 - i)) != 0L) rwx[i] else '-')
}

/** time.Unix(secs).UTC().Format("2 Jan 2006, 15:04:05 MST"). */
fun goUtcStamp(seconds: Long): String {
    val t = kotlinx.datetime.Instant.fromEpochSeconds(seconds).toLocalDateTime(kotlinx.datetime.TimeZone.UTC)
    val month = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")[t.monthNumber - 1]
    fun two(n: Int) = n.toString().padStart(2, '0')
    return "${t.dayOfMonth} $month ${t.year}, ${two(t.hour)}:${two(t.minute)}:${two(t.second)} UTC"
}

/** `ipfs ls` text: a `<hash>:` heading per folder when several were asked, a blank line between them, tabwriter columns. */
fun kuboLsText(argv: KuboArgv, values: List<Any?>): String = buildString {
    val headers = argv.flag("headers")
    val size = argv.value("size") != "false"
    val multiple = argv.arguments.size > 1
    var last = ""
    val lines = ArrayList<String>()
    fun flush() { append(tabwriter(lines)); lines.clear() }
    for (v in values) for (o in v.items("Objects")) {
        if (o.text("Hash") != last) {
            if (multiple) { if (last.isNotEmpty()) { flush(); append('\n') }; flush(); append(o.text("Hash")).append(":\n") }
            if (headers) lines += if (size) "Hash\tSize\tName" else "Hash\tName"
            last = o.text("Hash")
        }
        for (link in o.items("Links")) {
            val type = link.long("Type").toInt()
            val dir = type == 1 || type == 5 || type == 3
            val name = link.text("Name")
            lines += when {
                dir && size -> "${link.text("Hash")}\t-\t$name/"
                dir -> "${link.text("Hash")}\t$name/"
                size -> "${link.text("Hash")}\t${if (argv.flag("size-human") || argv.flag("human")) humanizeBytes(link.long("Size")) else link.long("Size").toString()}\t$name"
                else -> "${link.text("Hash")}\t$name"
            }
        }
    }
    flush()
}

/** Commands whose CLI PostRun prints its own text, so `--enc` does not change what they print. */
val kuboPostRunText: Set<String> = setOf("add", "ls", "block rm", "cid format", "cid base32", "stats bw")

/** Commands whose reply is the content itself (X-Stream-Output), written to stdout as it came. */
val kuboRawCommands: Set<String> = setOf("cat", "block get", "dag get", "dag export", "files read", "object data", "name get", "routing get", "dht get", "multibase encode", "multibase decode", "multibase transcode", "log tail", "pubsub sub", "key export")

/** One tar member, as `ipfs get` writes it out. */
class TarEntry(val name: String, val directory: Boolean, val bytes: ByteArray)

/** A ustar/PAX/GNU tar stream's regular files and directories. */
fun untar(bytes: ByteArray): List<TarEntry> {
    val out = ArrayList<TarEntry>()
    var at = 0
    var longName: String? = null
    fun field(off: Int, len: Int): String { var end = off; while (end < off + len && bytes[end] != 0.toByte()) end++; return bytes.decodeToString(off, end) }
    while (at + 512 <= bytes.size) {
        if ((0 until 512).all { bytes[at + it] == 0.toByte() }) break
        val size = field(at + 124, 12).trim().ifEmpty { "0" }.toLong(8).toInt()
        val type = bytes[at + 156].toInt().toChar()
        val prefix = if (field(at + 257, 6).startsWith("ustar")) field(at + 345, 155) else ""
        val name = longName ?: if (prefix.isEmpty()) field(at, 100) else "$prefix/${field(at, 100)}"
        val data = bytes.copyOfRange(at + 512, at + 512 + size)
        longName = null
        when (type) {
            'x' -> longName = data.decodeToString().lines().firstNotNullOfOrNull { rec -> rec.substringAfter(' ', "").takeIf { it.startsWith("path=") }?.removePrefix("path=") }
            'L' -> longName = data.decodeToString().trimEnd('\u0000')
            '5' -> out += TarEntry(name.trimEnd('/'), true, ByteArray(0))
            '0', '\u0000', '7' -> out += TarEntry(name, false, data)
            else -> Unit
        }
        at += 512 + (size + 511) / 512 * 512
    }
    return out
}
