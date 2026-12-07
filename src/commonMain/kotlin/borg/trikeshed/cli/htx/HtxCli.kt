package borg.trikeshed.cli.htx

import borg.trikeshed.htx.*
import borg.trikeshed.lib.*
import borg.trikeshed.parse.reify
import borg.trikeshed.userspace.nio.file.spi.FileOperations
import borg.trikeshed.userspace.nio.platform.spi.SystemOperations
import borg.trikeshed.userspace.nio.spi.NioSupervisor
import kotlinx.coroutines.delay
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** The process's byte streams, the only thing an entry point hands the CLI. [stdin] is null when there is none to read. */
class HtxCliStdio(val out: (ByteArray) -> Unit, val err: (ByteArray) -> Unit, val stdin: () -> ByteArray?)

/** What the CLI touches outside itself: one HTTP exchange, files, the environment, the process's streams. */
class HtxCliHost(val transport: HtxTransport, val files: FileOperations?, val system: SystemOperations?, val stdio: HtxCliStdio) {
    fun out(text: String) = stdio.out(text.encodeToByteArray())
    fun err(text: String) = stdio.err(text.encodeToByteArray())
    fun getenv(name: String): String? = runCatching { system?.getenv(name) }.getOrNull()
    fun read(path: String): ByteArray? = files?.let { f -> runCatching { if (f.isFile(path)) f.readAllBytes(path) else null }.getOrNull() }
    fun isDir(path: String): Boolean = files?.let { runCatching { it.isDir(path) }.getOrNull() } ?: false
    fun list(path: String): List<String> = files?.let { runCatching { it.listDir(path) }.getOrNull() } ?: emptyList()
}

val HTX_CLI_USAGE: String = """Usage: trikeshed-aria2 [aria2c OPTIONS] [URI | MAGNET | TORRENT_FILE | METALINK_FILE]...
       trikeshed-aria2 rpc [--rpc-url=URL] [--rpc-secret=TOKEN] METHOD [PARAM]...
       trikeshed-aria2 ipfs [ipfs OPTIONS] COMMAND [ARG]...
       trikeshed-aria2 fetch [OPTIONS] URI...

With no mode word, the aria2c command line is submitted to a running aria2 over its RPC interface
(--rpc-url, default http://localhost:6800/jsonrpc; an URL ending in /rpc uses XML-RPC) and the client
waits for the downloads and prints aria2c's Download Results; --rpc-detach prints the GIDs and returns.
rpc calls one aria2.* or system.* method; a PARAM that parses as JSON is sent as that value.
ipfs runs a Kubo command against the daemon's /api/v0 (--api, ${"$"}IPFS_PATH/api, or /ip4/127.0.0.1/tcp/5001).
fetch downloads in this process with the built-in HTX engine.
"""

/** Options this client adds to aria2c's table: where the RPC endpoint is, and whether to wait. */
val aria2ClientOptions: Map<String, Aria2Option> = mapOf(
    "rpc-url" to Aria2Option("rpc-url", null, Aria2Arity.REQUIRED, Aria2Scope.CLIENT),
    "rpc-detach" to Aria2Option("rpc-detach", null, Aria2Arity.OPTIONAL, Aria2Scope.CLIENT),
)

/**
 * The CLI every target runs: picks the mode from the first word and returns the process exit code
 * (aria2c's codes for the aria2 modes, 1 for any `ipfs` error as Kubo's CLI does).
 */
suspend fun runHtxCli(args: List<String>, host: HtxCliHost): Int = when (args.firstOrNull()) {
    "ipfs" -> runKuboCli(args.drop(1), host)
    "rpc" -> runAria2RpcCli(args.drop(1), host)
    "fetch" -> { runAria2Cli(args.drop(1).toTypedArray()); 0 }
    else -> runAria2ClientCli(args, host)
}

/** [runHtxCli] over the platform's NIO services: its HTTP route, files and environment; [files] overrides the registered filesystem. */
suspend fun runHtxCli(args: List<String>, stdio: HtxCliStdio, files: FileOperations? = null): Int {
    val supervisor = NioSupervisor()
    supervisor.open()
    return try {
        val client = openHtxClientReactorElement(nioSupervisor = supervisor)
        try {
            runHtxCli(args, HtxCliHost({ client.request(it) }, files ?: supervisor.service<FileOperations>(), supervisor.service<SystemOperations>() ?: runCatching { SystemOperations.default }.getOrNull(), stdio))
        } finally { client.close() }
    } finally { supervisor.close() }
}

/** The RPC endpoint the aria2c options name: `--rpc-url`, else localhost at `--rpc-listen-port` over http(s). */
fun aria2RpcEndpoint(argv: Aria2Argv, transport: HtxTransport): Aria2Rpc {
    val url = argv.last("rpc-url") ?: run {
        val secure = argv.last("rpc-secure")?.let { it == "true" } ?: false
        "${if (secure) "https" else "http"}://localhost:${argv.last("rpc-listen-port") ?: "6800"}/jsonrpc"
    }
    return Aria2Rpc(url, transport, argv.last("rpc-secret"), argv.last("rpc-user"), argv.last("rpc-passwd"))
}

/** aria2's util::abbrevSize: 1024-based units up to Gi, one decimal under 10. */
fun aria2AbbrevSize(size: Long): String {
    val units = arrayOf("", "Ki", "Mi", "Gi")
    var t = size
    var unit = 0
    var r = 0L
    while (t >= 1024 && unit + 1 < units.size) { r = t % 1024; t /= 1024; unit++ }
    if (unit + 1 < units.size && t >= 922) { unit++; r = t; t = 0 }
    val digits = t.toString().reversed().chunked(3).joinToString(",").reversed()
    return digits + (if (t < 10 && unit > 0) "." + (r * 10 / 1024) else "") + units[unit]
}

fun aria2Notice(host: HtxCliHost, text: String) {
    val now = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
    fun two(n: Int) = n.toString().padStart(2, '0')
    host.out("\n${two(now.monthNumber)}/${two(now.dayOfMonth)} ${two(now.hour)}:${two(now.minute)}:${two(now.second)} [NOTICE] $text\n")
}

const val ARIA2_USAGE_LINE: String = "Usage: aria2c [OPTIONS] [URI | MAGNET | TORRENT_FILE | METALINK_FILE]..."

/** aria2c's words for a getopt failure: the getopt line, then the usage line (and the parse exception for a missing argument). */
fun aria2OptionErrorText(e: Aria2OptionError): String {
    val message = e.message ?: ""
    return if ("requires an argument" in message) "aria2c: $message\nException: [OptionParser.cc] errorCode=28 Failed to parse command-line options.\n$ARIA2_USAGE_LINE\n"
    else "aria2c: $message\n$ARIA2_USAGE_LINE\nSee 'aria2c -h'.\n"
}

/** One finished download as aria2c's Download Results prints it. */
class Aria2Result(val gid: String, val status: String, val errorCode: Int, val speed: Long, val path: String)

fun aria2DownloadResults(results: List<Aria2Result>): String = buildString {
    append("\nDownload Results:\ngid   |stat|avg speed  |path/URI\n======+====+===========+=======================================================\n")
    for (r in results) append(r.gid.take(6)).append('|').append(r.status.padEnd(4)).append('|')
        .append(aria2AbbrevSize(r.speed).padStart(8)).append("B/s|").append(r.path).append('\n')
    append("\nStatus Legend:\n")
    val legend = linkedMapOf("OK" to "(OK):download completed.", "ERR" to "(ERR):error occurred.", "INPR" to "(INPR):download in-progress.", "RM" to "(RM):download was removed.")
    append(legend.filterKeys { k -> results.any { it.status == k } }.values.joinToString("")).append('\n')
    if (results.any { it.status == "ERR" || it.status == "INPR" })
        append("\naria2 will resume download if the transfer is restarted.\nIf there are any errors, then see the log file. See '-l' option in help/man page for details.\n")
}

/** aria2c's command line, carried out by a running aria2 over RPC. */
suspend fun runAria2ClientCli(args: List<String>, host: HtxCliHost): Int {
    val argv = try { Aria2Argv.parse(args, aria2ClientOptions) } catch (e: Aria2OptionError) {
        host.err(aria2OptionErrorText(e)); return 28
    }
    if (argv.has("help")) { host.out(HTX_CLI_USAGE); return 0 }
    val rpc = aria2RpcEndpoint(argv, host.transport)
    try {
        if (argv.has("version")) {
            val v = rpc.call("aria2.getVersion") as? Map<*, *> ?: emptyMap<String, Any?>()
            host.out("aria2 version ${v["version"]}\nEnabled Features: ${(v["enabledFeatures"] as? List<*>)?.joinToString(", ") ?: ""}\nRPC endpoint: ${rpc.url}\n")
            return 0
        }
        argv.options.map { it.a }.filter { it.scope == Aria2Scope.PROCESS }.distinct().forEach {
            host.err("--${it.name} is fixed when aria2c starts; RPC cannot set it, so this client ignores it.\n")
        }
        val global = argv.struct(Aria2Scope.GLOBAL)
        val submissions = aria2Submissions(argv, host::read)
        if (submissions.isEmpty() && global.isEmpty()) {
            host.err("Specify at least one URL.\n$ARIA2_USAGE_LINE\nSee 'aria2c -h'.\n"); return 1
        }
        // The daemon validates option values; a value it refuses is aria2c's option error (28).
        val gids = try {
            if (global.isNotEmpty()) rpc.call("aria2.changeGlobalOption", _l[global])
            submissions.flatMap { s -> rpc.call(s.method, s.params).let { r -> if (r is List<*>) r.map { it.toString() } else listOf(r.toString()) } }
        } catch (e: Aria2RpcError) {
            if (e.code == 1 && "Unauthorized" in (e.message ?: "")) throw e
            host.err("Exception: [RPC] errorCode=28 ${e.message}\n$ARIA2_USAGE_LINE\n"); return 28
        }
        if (gids.isEmpty()) return 0
        if (argv.last("rpc-detach")?.let { it == "true" } == true) { gids.forEach { host.out("$it\n") }; return 0 }
        aria2Notice(host, "Downloading ${gids.size} item(s)")
        return aria2Wait(rpc, gids, host)
    } catch (e: Aria2RpcError) {
        host.err("Exception caught: [RPC] errorCode=${e.code} ${e.message}\n"); return if (e.code in 1..32) e.code else 1
    } catch (e: Aria2OptionError) {
        host.err("Exception: [aria2c] errorCode=28 ${e.message}\n"); return 28
    } catch (e: Throwable) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        host.err("Exception caught: cannot reach aria2 RPC at ${rpc.url}: ${e.message}\n"); return 6
    }
}

/** Polls each download (and the downloads a torrent or Metalink is followed by) until none is waiting or active. */
suspend fun aria2Wait(rpc: Aria2Rpc, gids: List<String>, host: HtxCliHost): Int {
    val started = Clock.System.now().toEpochMilliseconds()
    val pending = ArrayDeque(gids)
    val results = ArrayList<Aria2Result>()
    val keys = _l["gid", "status", "errorCode", "errorMessage", "completedLength", "files", "followedBy"]
    while (pending.isNotEmpty()) {
        val round = pending.toList()
        pending.clear()
        var waiting = false
        for (gid in round) {
            val s = rpc.call("aria2.tellStatus", gid, keys) as? Map<*, *> ?: continue
            val status = s["status"].toString()
            val files = (s["files"] as? List<*>).orEmpty().map { it as? Map<*, *> ?: emptyMap<String, Any?>() }
            val first = files.firstOrNull()
            val path = (first?.get("path")?.toString()?.takeIf { it.isNotEmpty() }
                ?: ((first?.get("uris") as? List<*>)?.firstOrNull() as? Map<*, *>)?.get("uri")?.toString() ?: "") +
                if (files.size > 1) " (${files.size - 1}more)" else ""
            val elapsed = maxOf(1L, Clock.System.now().toEpochMilliseconds() - started)
            val speed = (s["completedLength"]?.toString()?.toLongOrNull() ?: 0L) * 1000 / elapsed
            when (status) {
                "active", "waiting" -> { pending += gid; waiting = true }
                "paused" -> results += Aria2Result(gid, "INPR", 0, speed, path)
                "complete" -> {
                    val followed = (s["followedBy"] as? List<*>).orEmpty().map { it.toString() }
                    if (followed.isEmpty()) { results += Aria2Result(gid, "OK", 0, speed, path); aria2Notice(host, "Download complete: $path") }
                    else pending += followed
                }
                "removed" -> results += Aria2Result(gid, "RM", 0, speed, path)
                else -> {
                    val code = s["errorCode"]?.toString()?.toIntOrNull() ?: 1
                    aria2Notice(host, "Download GID#$gid not complete: ${s["errorMessage"] ?: ""}")
                    results += Aria2Result(gid, "ERR", code, speed, path)
                }
            }
        }
        if (waiting) delay(500)
    }
    host.out(aria2DownloadResults(results))
    return results.lastOrNull { it.status == "ERR" }?.errorCode ?: if (results.any { it.status == "INPR" }) 7 else 0
}

/** A `rpc` parameter: JSON when it parses as JSON, otherwise the word itself. */
fun aria2RpcParam(word: String): Any? {
    val t = word.trim()
    if (t.isEmpty()) return word
    // A bare number stays a word: GIDs are hex digits; the methods that take integers convert their own positions.
    val looksJson = t[0] in "[{\"" || t == "true" || t == "false" || t == "null"
    if (!looksJson) return word
    return runCatching { reify(t.encodeToByteArray()) { n -> n.toLongOrNull() ?: n.toDouble() } }.getOrNull() ?: word
}

/**
 * `rpc METHOD PARAM...` in the manner of aria2's own aria2rpc client: METHOD may drop its `aria2.` prefix; for the
 * add methods bare URIs gather into the URI array and a TORRENT or METALINK path is read and sent as base64;
 * tell* methods gather bare keys into the keys array; aria2c `--name=value` options become the options struct.
 * The result prints as JSON.
 */
suspend fun runAria2RpcCli(args: List<String>, host: HtxCliHost): Int {
    val argv = try { Aria2Argv.parse(args, aria2ClientOptions) } catch (e: Aria2OptionError) {
        host.err(aria2OptionErrorText(e)); return 28
    }
    val words = argv.operands
    if (words.isEmpty()) { host.out(HTX_CLI_USAGE); return if (argv.has("help")) 0 else 1 }
    val method = words[0].let { if ('.' in it) it else if (it == "multicall" || it.startsWith("list")) "system.$it" else "aria2.$it" }
    val rest = words.drop(1).map(::aria2RpcParam)
    val options = argv.struct(Aria2Scope.DOWNLOAD) + argv.struct(Aria2Scope.GLOBAL) + argv.struct(Aria2Scope.PROCESS)
    fun ints(list: List<Any?>) = list.map { (it as? String)?.toLongOrNull() ?: it }
    val params: List<Any?> = try {
        when (method) {
            "aria2.addUri" -> if (rest.firstOrNull() is List<*>) rest else {
                // aria2rpc's form: the URIs, then an optional insert position.
                val position = (rest.lastOrNull() as? String)?.takeIf { w -> w.all { it.isDigit() } }?.toLong()
                val uris = (if (position != null) rest.dropLast(1) else rest).map { it.toString() }
                _l[uris, options] + (position?.let { _l[it] } ?: emptyList())
            }
            "aria2.addTorrent" -> {
                val path = rest.firstOrNull() as? String ?: throw Aria2OptionError("addTorrent needs a .torrent file")
                _l[host.read(path) ?: throw Aria2OptionError("$path: file not found"), rest.drop(1).filterIsInstance<String>(), options]
            }
            "aria2.addMetalink" -> {
                val path = rest.firstOrNull() as? String ?: throw Aria2OptionError("addMetalink needs a Metalink file")
                _l[host.read(path) ?: throw Aria2OptionError("$path: file not found"), options]
            }
            "aria2.tellStatus" -> _l[rest.getOrNull(0)] + (rest.drop(1).let { if (it.isEmpty()) emptyList() else if (it[0] is List<*>) it else _l[it] })
            "aria2.tellActive" -> if (rest.isEmpty()) emptyList() else if (rest[0] is List<*>) rest else _l[rest]
            "aria2.tellWaiting", "aria2.tellStopped" -> ints(rest.take(2)) + rest.drop(2).let { if (it.isEmpty()) emptyList() else if (it[0] is List<*>) it else _l[it] }
            "aria2.changePosition" -> _l[rest.getOrNull(0), (rest.getOrNull(1) as? Long) ?: rest.getOrNull(1)?.toString()?.toLongOrNull(), rest.getOrNull(2)]
            "aria2.changeOption" -> _l[rest.getOrNull(0), (rest.getOrNull(1) as? Map<*, *>) ?: options]
            "aria2.changeGlobalOption" -> _l[(rest.getOrNull(0) as? Map<*, *>) ?: options]
            else -> rest
        }
    } catch (e: Aria2OptionError) { host.err("${e.message}\n"); return 28 }
    val rpc = aria2RpcEndpoint(argv, host.transport)
    return try {
        host.out(goJson(rpc.call(method, params), "  ") + "\n"); 0
    } catch (e: Aria2RpcError) {
        host.err("Error: code=${e.code} ${e.message}\n"); 1
    } catch (e: Throwable) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        host.err("Error: cannot reach aria2 RPC at ${rpc.url}: ${e.message}\n"); 6
    }
}

/** The API address `ipfs` would use: `--api`, else the `api` file of `$IPFS_PATH` (or `~/.ipfs`), else the default. */
fun kuboApiAddress(argv: KuboArgv, host: HtxCliHost): String {
    argv.value("api")?.let { return it }
    val repo = argv.value("repo-dir") ?: host.getenv("IPFS_PATH") ?: host.getenv("HOME")?.let { "$it/.ipfs" }
    return repo?.let { host.read("$it/api")?.decodeToString()?.trim()?.takeIf(String::isNotEmpty) } ?: "/ip4/127.0.0.1/tcp/5001"
}

/** The multipart parts for one file operand: the file, or with [recursive] a directory and everything under it. */
fun kuboFileParts(path: String, recursive: Boolean, hidden: Boolean, host: HtxCliHost): List<KuboPart> {
    val trimmed = path.trimEnd('/').ifEmpty { "/" }
    val base = trimmed.substringAfterLast('/')
    if (host.isDir(trimmed)) {
        if (!recursive) throw KuboCliError("'$path' is a directory, use the '-r' flag to specify directories")
        val parts = ArrayList<KuboPart>()
        fun walk(dir: String, rel: String) {
            parts += KuboPart(rel, true, ByteArray(0))
            for (child in host.list(dir).map { it.substringAfterLast('/') }.sorted()) {
                if (!hidden && child.startsWith(".")) continue
                val full = "$dir/$child"
                if (host.isDir(full)) walk(full, "$rel/$child")
                else parts += KuboPart("$rel/$child", false, host.read(full) ?: throw KuboCliError("open $full: cannot read"))
            }
        }
        walk(trimmed, base)
        return parts
    }
    return listOf(KuboPart(base, false, host.read(trimmed) ?: throw KuboCliError("lstat $path: no such file or directory")))
}

/** The `ipfs` command line against a Kubo daemon's HTTP RPC. */
suspend fun runKuboCli(args: List<String>, host: HtxCliHost): Int {
    fun fail(message: String): Int { host.err("Error: $message\n"); return 1 }
    val argv = try { KuboArgv.parse(args) } catch (e: KuboCliError) { return fail(e.message ?: "") }
    val command = argv.command
    if (command == null || argv.flag("help") || argv.flag("h") || command.run == KuboRun.GROUP) {
        val path = argv.path
        host.out(buildString {
            append("USAGE\n  ipfs").append(if (path.isEmpty()) "" else " " + path.joinToString(" ")).append(" - ")
            append(if (command?.run == KuboRun.LOCAL) "runs only in the ipfs binary, against its own repo.\n" else "Kubo HTTP RPC command.\n")
            command?.arguments?.takeIf { it.isNotEmpty() }?.let { append("\n  ARGUMENTS\n"); it.forEach { a -> append("    <${a.name}>${if (a.variadic) "..." else ""}\n") } }
            val children = kuboChildren(path)
            if (children.isNotEmpty()) { append("\n  SUBCOMMANDS\n"); children.forEach { append("    ipfs ${(path + it).joinToString(" ")}\n") } }
        })
        return 0
    }
    if (command.run == KuboRun.LOCAL)
        return fail("\"ipfs ${argv.path.joinToString(" ")}\" runs inside the ipfs binary against its own repo; this client only speaks the daemon's HTTP RPC")

    val parts = ArrayList<KuboPart>()
    val strings = ArrayList<String>()
    var files = false
    var operands = argv.arguments
    try {
        for ((index, def) in command.arguments.withIndex()) {
            val take = when {
                def.variadic -> operands
                operands.isNotEmpty() -> operands.take(1)
                else -> emptyList()
            }
            operands = operands.drop(take.size)
            if (def.file) {
                files = true
                if (take.isEmpty()) {
                    if (def.stdin) host.stdio.stdin()?.let { parts += KuboPart(argv.value("stdin-name") ?: "", false, it) }
                    else if (def.required) throw KuboCliError("argument \"${def.name}\" is required")
                } else for (p in take) {
                    if (p == "-") parts += KuboPart(argv.value("stdin-name") ?: "", false, host.stdio.stdin() ?: ByteArray(0))
                    else parts += kuboFileParts(p, argv.flag("recursive"), argv.flag("hidden"), host)
                }
            } else if (take.isNotEmpty()) strings += take
            else if (def.stdin && index == command.arguments.lastIndex) {
                val lines = host.stdio.stdin()?.decodeToString()?.lines()?.map { it.trimEnd('\r') }?.filter { it.isNotEmpty() }.orEmpty()
                if (lines.isEmpty() && def.required) throw KuboCliError("argument \"${def.name}\" is required")
                strings += if (def.variadic) lines else lines.take(1)
            } else if (def.required) throw KuboCliError("argument \"${def.name}\" is required")
        }
        if (operands.isNotEmpty()) throw KuboCliError("expected ${command.arguments.size} argument(s), got ${argv.arguments.size}")
    } catch (e: KuboCliError) { return fail(e.message ?: "") }

    val rpc = try { KuboRpc(kuboApiBase(kuboApiAddress(argv, host)), host.transport, argv.value("api-auth")) } catch (e: KuboCliError) { return fail(e.message ?: "") }
    val reply = try {
        rpc.post(command.endpoint, kuboQuery(argv, strings), if (files) parts else null)
    } catch (e: KuboApiError) {
        fail(e.message ?: "")
        // go-ipfs-cmds' ErrClient (code 1): the request itself was wrong, so the CLI points at the help.
        if (e.code == 1) host.err("Use 'ipfs ${argv.path.joinToString(" ")} --help' for information about this command\n")
        return 1
    } catch (e: Throwable) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        return fail("cannot connect to the api. Is the daemon running? To run as a standalone CLI command remove the api file in `${'$'}IPFS_PATH/api`")
    }
    val key = argv.path.joinToString(" ")
    if (key == "get") return kuboGet(argv, strings, reply.body, host)
    if (!reply.json || key in kuboRawCommands) { host.stdio.out(reply.body); return 0 }
    var values = kuboValues(reply.body)
    var status = 0
    // A CLI PostRun prints text whatever --enc says; others re-emit through the chosen encoder.
    val encoding = if (key in kuboPostRunText) "text" else argv.value("encoding") ?: "text"
    if (encoding != "text" && encoding != "json") return fail("encoding \"$encoding\" is not supported by this client (text and json are)")
    if (key == "dag stat") values = values.takeLast(1)
    if (key == "pin add") values = values.filter { it.field("Pins") != null }
    values.firstOrNull { (it as? Map<*, *>)?.let { m -> m["Type"] == "error" && m["Message"] != null } == true }?.let {
        values = values.takeWhile { v -> v !== it }
        status = 1
    }
    val failure = if (status == 1) kuboValues(reply.body).first { (it as? Map<*, *>)?.get("Type") == "error" }.field("Message") else null
    if (key == "ls" && encoding == "text") host.out(kuboLsText(argv, values))
    else if (key == "add" && argv.flag("quieter")) values.lastOrNull { it.field("Hash") != null }?.let { host.out(it.text("Hash") + "\n") }
    else for (value in values) {
        when {
            encoding == "json" -> host.out(goJson(value) + "\n")
            key in kuboTextRenderers -> host.out(kuboTextRenderers.getValue(key)(argv, value))
            command.text && (value as? Map<*, *>)?.keys == setOf("Strings") -> value.items("Strings").forEach { host.out("$it\n") }
            else -> host.out(goJson(value) + "\n")
        }
        if (encoding == "text") {
            if (key == "block rm" && value.text("Error").isNotEmpty() && value.text("Hash").isNotEmpty()) { host.err("cannot remove ${value.text("Hash")}: ${value.text("Error")}\n"); status = 1 }
            if ((key == "cid format" || key == "cid base32") && value.text("ErrorMsg").isNotEmpty()) { host.err("${value.text("CidStr")}: ${value.text("ErrorMsg")}\n"); status = 1 }
            if (key.startsWith("refs") && value.text("Err").isNotEmpty()) { host.err("${value.text("Err")}\n"); status = 1 }
        }
    }
    failure?.let { host.err("Error: $it\n") }
    if (key == "block rm" && status == 1 && failure == null) host.err("Error: some blocks not removed\n")
    if ((key == "cid format" || key == "cid base32") && status == 1 && failure == null) host.err("Error: errors while displaying some entries\n")
    return status
}

/** `ipfs get`: the daemon's tar stream unpacked under `-o` (default: the path's last segment), or kept whole with `-a` / `-C` (the daemon gzips). */
fun kuboGet(argv: KuboArgv, strings: List<String>, tar: ByteArray, host: HtxCliHost): Int {
    val files = host.files ?: run { host.err("Error: no filesystem on this target\n"); return 1 }
    val name = strings.firstOrNull()?.trimEnd('/')?.substringAfterLast('/') ?: "out"
    val out = argv.value("output") ?: name
    if (argv.flag("archive") || argv.flag("compress")) {
        val tarred = if (!argv.flag("archive") || out.endsWith(".tar") || out.endsWith(".tar.gz")) out else "$out.tar"
        val file = if (argv.flag("compress") && !tarred.endsWith(".gz")) "$tarred.gz" else tarred
        host.out("Saving archive to $file\n")
        files.write(file, tar)
        return 0
    }
    host.out("Saving file(s) to $out\n")
    for (entry in untar(tar)) {
        val rel = entry.name.substringAfter('/', "")
        val target = if (rel.isEmpty()) out else "$out/$rel"
        if (entry.directory) files.mkdirs(target)
        else { target.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let(files::mkdirs); files.write(target, entry.bytes) }
    }
    return 0
}

private fun Any?.field(name: String): Any? = (this as? Map<*, *>)?.get(name)
private fun Any?.items(name: String): List<Any?> = (field(name) as? List<*>) ?: emptyList()
private fun Any?.text(name: String): String = when (val v = field(name)) { null -> ""; is Map<*, *> -> v["/"]?.toString() ?: ""; else -> v.toString() }
