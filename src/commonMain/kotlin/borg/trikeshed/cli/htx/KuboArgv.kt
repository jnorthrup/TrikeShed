package borg.trikeshed.cli.htx

/** A command-line error the way `ipfs` words it; the CLI prints `Error: <message>` and exits 1. */
class KuboCliError(message: String) : IllegalArgumentException(message)

/**
 * An `ipfs` command line as go-ipfs-cmds' cli.Parse reads it: subcommand names descend the tree until the first
 * positional argument, options may sit anywhere and resolve against the root's and every ancestor's options, a bool
 * option takes no value unless attached (`--pin=false`), any other takes the attached value or the next word,
 * short bools bundle (`-rq`), `--` ends options, and a non-repeating option given twice is an error.
 * [options] are keyed by each option's canonical (first) name.
 */
class KuboArgv(val command: KuboCommand?, val path: List<String>, val options: Map<String, List<String>>, val arguments: List<String>) {
    fun has(name: String): Boolean = name in options
    fun value(name: String): String? = options[name]?.lastOrNull()
    fun flag(name: String): Boolean = value(name)?.let { it == "true" } ?: false

    companion object {
        fun parse(args: List<String>): KuboArgv {
            val path = ArrayList<String>()
            val positional = ArrayList<String>()
            val options = LinkedHashMap<String, MutableList<String>>()
            var defs = optionTable(path)

            fun set(key: String, raw: String?, attached: Boolean): Boolean {
                val option = defs[key] ?: throw KuboCliError("unknown option \"$key\"")
                val name = option.name
                val value: String
                var consumed = false
                if (option.type == KuboType.BOOL) {
                    value = if (attached) when (raw!!.lowercase()) {
                        "true", "1", "t" -> "true"
                        "false", "0", "f" -> "false"
                        else -> throw KuboCliError("option \"$key\": strconv.ParseBool: parsing \"$raw\": invalid syntax")
                    } else "true"
                } else {
                    value = raw ?: throw KuboCliError("missing argument for option \"$key\"")
                    consumed = !attached
                    when (option.type) {
                        KuboType.INT -> value.toLongOrNull() ?: throw KuboCliError("could not convert value \"$value\" to type \"int\" (for option \"-$key\")")
                        KuboType.UINT -> value.toULongOrNull() ?: throw KuboCliError("could not convert value \"$value\" to type \"uint\" (for option \"-$key\")")
                        KuboType.FLOAT -> value.toDoubleOrNull() ?: throw KuboCliError("could not convert value \"$value\" to type \"float64\" (for option \"-$key\")")
                        else -> Unit
                    }
                }
                val slot = options.getOrPut(name) { ArrayList() }
                if (slot.isNotEmpty() && option.type != KuboType.STRINGS) throw KuboCliError("multiple values for option \"$name\"")
                slot += value
                return consumed
            }

            var i = 0
            while (i < args.size) {
                val param = args[i]
                when {
                    param == "--" -> { positional += args.subList(i + 1, args.size); break }
                    param.startsWith("--") -> {
                        val body = param.substring(2)
                        val attached = '=' in body
                        val next = if (attached) body.substringAfter('=') else args.getOrNull(i + 1)
                        if (set(body.substringBefore('='), next, attached)) i++
                    }
                    param.startsWith("-") && param != "-" -> {
                        val body = param.substring(1)
                        val attached = '=' in body
                        val keys = body.substringBefore('=')
                        for ((j, c) in keys.withIndex()) {
                            if (j < keys.length - 1) {
                                val option = defs[c.toString()] ?: throw KuboCliError("unknown option \"$c\"")
                                if (option.type != KuboType.BOOL) { if (set(c.toString(), keys.substring(j + 1), true)) i++; break }
                                set(c.toString(), null, false)
                            } else {
                                val next = if (attached) body.substringAfter('=') else args.getOrNull(i + 1)
                                if (set(c.toString(), next, attached)) i++
                            }
                        }
                    }
                    else -> {
                        val child = (path + param).joinToString(" ")
                        if (positional.isEmpty() && kuboCommands.containsKey(child)) {
                            path += param
                            defs = optionTable(path)
                        } else {
                            if (path.isEmpty()) throw KuboCliError("Unknown Command \"$param\"")
                            positional += param
                        }
                    }
                }
                i++
            }
            return KuboArgv(kuboCommands[path.joinToString(" ")], path, options, positional)
        }

        fun optionTable(path: List<String>): Map<String, KuboOption> = HashMap<String, KuboOption>().also { table ->
            for (option in kuboOptionsFor(path)) for (n in option.names) table[n] = option
        }
    }
}
