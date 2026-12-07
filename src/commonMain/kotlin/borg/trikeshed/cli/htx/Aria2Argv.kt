package borg.trikeshed.cli.htx

import borg.trikeshed.lib.*

/** A command-line or input-file option error: aria2c exits 28 for these. */
class Aria2OptionError(message: String) : IllegalArgumentException(message)

/**
 * aria2c's command line as getopt_long reads it: options and operands interleave, `--` ends options, a long name
 * may be shortened to an unambiguous prefix, `--name value` and `-xVALUE`/`-x VALUE` fill a required argument, an
 * optional argument only attaches (`--name=VALUE`, `-xVALUE`) and reads `true` when absent, short flags bundle.
 * Values are kept in order; a cumulative option keeps every one.
 */
class Aria2Argv(val options: List<Join<Aria2Option, String>>, val operands: List<String>) {
    fun values(name: String): List<String> = options.filter { it.a.name == name }.map { it.b }
    fun last(name: String): String? = values(name).lastOrNull()
    fun has(name: String): Boolean = options.any { it.a.name == name }

    /** The [scope]'s options as an RPC options struct: last value wins, a cumulative option is an array. */
    fun struct(scope: Aria2Scope): Map<String, Any> = linkedMapOf<String, Any>().also { out ->
        for ((option, value) in options.map { it.pair }) if (option.scope == scope) {
            if (option.cumulative) @Suppress("UNCHECKED_CAST") (out.getOrPut(option.name) { ArrayList<String>() } as MutableList<String>).add(value)
            else out[option.name] = value
        }
    }

    companion object {
        /** [extra] names options outside aria2c's table that this client also reads (`rpc-url`). */
        fun parse(args: List<String>, extra: Map<String, Aria2Option> = emptyMap()): Aria2Argv {
            val options = ArrayList<Join<Aria2Option, String>>()
            val operands = ArrayList<String>()
            var i = 0
            fun long(arg: String) {
                val body = arg.substring(2)
                val key = body.substringBefore('=')
                val option = extra[key] ?: aria2OptionByName[key] ?: run {
                    val matches = (aria2Options.view.map { it.name } + extra.keys).filter { it.startsWith(key) }
                    when (matches.size) {
                        1 -> extra[matches[0]] ?: aria2OptionByName.getValue(matches[0])
                        0 -> throw Aria2OptionError("unrecognized option '--$key'")
                        else -> throw Aria2OptionError("option '--$key' is ambiguous; possibilities: ${matches.joinToString(" ") { "'--$it'" }}")
                    }
                }
                val attached = if ('=' in body) body.substringAfter('=') else null
                val value = when (option.arity) {
                    Aria2Arity.NONE -> { if (attached != null) throw Aria2OptionError("option '--${option.name}' doesn't allow an argument"); "" }
                    Aria2Arity.OPTIONAL -> attached ?: "true"
                    Aria2Arity.REQUIRED -> attached ?: args.getOrNull(++i) ?: throw Aria2OptionError("option '--${option.name}' requires an argument")
                }
                options += option j value
            }
            fun short(arg: String) {
                var k = 1
                while (k < arg.length) {
                    val c = arg[k]
                    val option = aria2OptionByShort[c] ?: throw Aria2OptionError("invalid option -- '$c'")
                    val rest = arg.substring(k + 1)
                    when (option.arity) {
                        Aria2Arity.NONE -> { options += option j ""; k++; continue }
                        Aria2Arity.OPTIONAL -> options += option j rest.ifEmpty { "true" }
                        Aria2Arity.REQUIRED -> options += option j rest.ifEmpty { args.getOrNull(++i) ?: throw Aria2OptionError("option requires an argument -- '$c'") }
                    }
                    return
                }
            }
            while (i < args.size) {
                val arg = args[i]
                when {
                    arg == "--" -> { operands += args.subList(i + 1, args.size); break }
                    arg.startsWith("--") -> long(arg)
                    arg.startsWith("-") && arg.length > 1 -> short(arg)
                    else -> operands += arg
                }
                i++
            }
            return Aria2Argv(options, operands)
        }
    }
}

/** What a submission adds: URIs, a .torrent, a Metalink document. */
enum class Aria2Input { URI, TORRENT, METALINK }

/** One aria2.add* call: its URIs (mirrors of one file, or a torrent's web-seeds), its document bytes, its options. */
data class Aria2Submission(val input: Aria2Input, val uris: List<String>, val document: ByteArray?, val options: Map<String, Any>) {
    val method: String get() = when (input) { Aria2Input.URI -> "aria2.addUri"; Aria2Input.TORRENT -> "aria2.addTorrent"; Aria2Input.METALINK -> "aria2.addMetalink" }
    val params: List<Any?> get() = when (input) {
        Aria2Input.URI -> _l[uris, options]
        Aria2Input.TORRENT -> _l[document, uris, options]
        Aria2Input.METALINK -> _l[document, options]
    }
}

/**
 * The downloads aria2c would start for these operands: magnet URIs and each .torrent or Metalink file alone,
 * the remaining URIs as mirrors of one file unless `-Z` makes each its own; `-T` names a torrent whose web-seeds
 * the URIs are, `-M` a Metalink; `-i` adds the input file's entries. [read] gives a local file's bytes or null.
 */
fun aria2Submissions(argv: Aria2Argv, read: (String) -> ByteArray?): List<Aria2Submission> {
    val options = argv.struct(Aria2Scope.DOWNLOAD)
    val out = ArrayList<Aria2Submission>()
    val uris = ArrayList<String>()
    val sequential = argv.last("force-sequential")?.let { it == "true" } ?: false
    for (operand in argv.operands) {
        val bytes = if ("://" in operand || operand.startsWith("magnet:")) null else read(operand)
        when {
            operand.startsWith("magnet:") -> out += Aria2Submission(Aria2Input.URI, _l[operand], null, options)
            bytes != null && isTorrent(operand, bytes) -> out += Aria2Submission(Aria2Input.TORRENT, emptyList(), bytes, options)
            bytes != null && isMetalink(operand, bytes) -> out += Aria2Submission(Aria2Input.METALINK, emptyList(), bytes, options)
            else -> uris += operand
        }
    }
    argv.last("torrent-file")?.let { path ->
        out.add(0, Aria2Submission(Aria2Input.TORRENT, uris.toList(), read(path) ?: throw Aria2OptionError("$path: torrent file not found"), options))
        uris.clear()
    }
    argv.last("metalink-file")?.let { path ->
        out.add(0, Aria2Submission(Aria2Input.METALINK, emptyList(), read(path) ?: throw Aria2OptionError("$path: Metalink file not found"), options))
    }
    if (uris.isNotEmpty()) {
        if (sequential) uris.forEach { out += Aria2Submission(Aria2Input.URI, _l[it], null, options) }
        else out += Aria2Submission(Aria2Input.URI, uris.toList(), null, options)
    }
    argv.last("input-file")?.let { path ->
        val text = (read(path) ?: throw Aria2OptionError("$path: input file not found")).decodeToString()
        out += aria2InputFile(text, options, read)
    }
    return out
}

/** `.torrent` by name or a bencoded dictionary's first byte, as aria2's ProtocolDetector guesses. */
fun isTorrent(path: String, bytes: ByteArray): Boolean = path.endsWith(".torrent", true) || (bytes.isNotEmpty() && bytes[0] == 'd'.code.toByte() && !isMetalink(path, bytes))

fun isMetalink(path: String, bytes: ByteArray): Boolean =
    path.endsWith(".metalink", true) || path.endsWith(".meta4", true) ||
        bytes.decodeToString(0, minOf(bytes.size, 512)).let { it.trimStart().startsWith("<?xml") && "metalink" in it }

/**
 * aria2's input file (`-i`): a line of TAB-separated URIs is one download, the indented `name=value` lines after it
 * are its options over [defaults]; `#` lines and blank lines are skipped. A line naming a .torrent or Metalink file
 * adds that document.
 */
fun aria2InputFile(text: String, defaults: Map<String, Any>, read: (String) -> ByteArray?): List<Aria2Submission> {
    val out = ArrayList<Aria2Submission>()
    var uris: List<String>? = null
    var options = LinkedHashMap<String, Any>()
    fun flush() {
        val entry = uris ?: return
        val single = entry.singleOrNull()
        val bytes = single?.takeIf { "://" !in it && !it.startsWith("magnet:") }?.let(read)
        out += when {
            bytes != null && isTorrent(single, bytes) -> Aria2Submission(Aria2Input.TORRENT, emptyList(), bytes, options)
            bytes != null && isMetalink(single, bytes) -> Aria2Submission(Aria2Input.METALINK, emptyList(), bytes, options)
            else -> Aria2Submission(Aria2Input.URI, entry, null, options)
        }
        uris = null
    }
    for (line in text.lines()) {
        val stripped = line.trimEnd('\r')
        if (stripped.isBlank() || stripped.startsWith("#")) continue
        if (stripped[0] == ' ' || stripped[0] == '\t') {
            if (uris == null) continue
            val pair = stripped.trim()
            val name = pair.substringBefore('=')
            val option = aria2OptionByName[name] ?: throw Aria2OptionError("input file: unrecognized option '$name'")
            if (option.scope != Aria2Scope.DOWNLOAD) throw Aria2OptionError("input file: option '$name' is not allowed in an input file")
            val value = pair.substringAfter('=', "")
            if (option.cumulative) @Suppress("UNCHECKED_CAST") (options.getOrPut(name) { ArrayList<String>() } as MutableList<String>).add(value)
            else options[name] = value
        } else {
            flush()
            uris = stripped.split('\t').filter { it.isNotEmpty() }
            options = LinkedHashMap<String, Any>(defaults).also { copy ->
                for ((k, v) in defaults) if (v is List<*>) copy[k] = ArrayList(v)
            }
        }
    }
    flush()
    return out
}
