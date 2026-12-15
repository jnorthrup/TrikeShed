package borg.trikeshed.host

/**
 * A flat view of a JSON settings object: nested objects become dotted keys ("model.name"),
 * and the values stay text - a string is unescaped, a number, true, false or null is kept as
 * JSON spells it, and an array or an empty object is kept as its raw JSON. A binding parses
 * the text; [Settings] never does.
 */
object JsonSettings {
    fun parse(text: String): Map<String, String> = Reader(text).document()

    /**
     * The inverse of [parse]: dotted keys become nested objects again, and a value that the
     * reader gives back unchanged is written as JSON (a number, true, an array), anything else
     * as a quoted string. A key that is both a value and a prefix keeps the object.
     */
    fun write(values: Map<String, String>): String {
        val root = linkedMapOf<String, Any>()
        for ((key, value) in values) {
            val parts = key.split('.')
            var node: MutableMap<String, Any> = root
            for (part in parts.dropLast(1)) {
                @Suppress("UNCHECKED_CAST")
                node = (node[part] as? MutableMap<String, Any>)
                    ?: linkedMapOf<String, Any>().also { node[part] = it }
            }
            node[parts.last()] = value
        }
        return render(root)
    }

    private fun render(node: Map<String, Any>): String =
        node.entries.joinToString(", ", "{", "}") { (k, v) ->
            @Suppress("UNCHECKED_CAST")
            quote(k) + ": " + if (v is Map<*, *>) render(v as Map<String, Any>) else rawOrQuoted(v.toString())
        }

    /** [s] as JSON when the reader gives it back unchanged, quoted otherwise. */
    private fun rawOrQuoted(s: String): String =
        if (runCatching { parse("{\"k\": $s}")["k"] == s }.getOrDefault(false)) s else quote(s)

    private fun quote(s: String): String = buildString {
        append('"')
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (c < ' ') append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c)
            }
        }
        append('"')
    }

    private class Reader(val text: String) {
        var i = 0
        val out = LinkedHashMap<String, String>()

        fun document(): Map<String, String> {
            ws()
            if (peek() != '{') fail("a settings document is one JSON object")
            value("")
            ws()
            if (i < text.length) fail("text after the object")
            return out
        }

        fun value(prefix: String) {
            ws()
            when (peek()) {
                '{' -> {
                    i++
                    ws()
                    if (peek() == '}') {
                        i++
                        if (prefix.isNotEmpty()) out[prefix] = "{}"
                        return
                    }
                    while (true) {
                        ws()
                        val key = string()
                        ws()
                        expect(':')
                        value(join(prefix, key))
                        ws()
                        when (peek()) {
                            ',' -> i++
                            '}' -> { i++; return }
                            else -> fail("expected , or } in an object")
                        }
                    }
                }
                '[' -> out[prefix] = raw()
                '"' -> out[prefix] = string()
                else -> out[prefix] = scalar()
            }
        }

        fun raw(): String {
            val start = i
            var depth = 0
            while (i < text.length) {
                when (val c = text[i]) {
                    '"' -> { string(); continue }
                    '[', '{' -> depth++
                    ']', '}' -> { depth--; if (depth == 0) { i++; return text.substring(start, i) } }
                    else -> {}
                }
                i++
            }
            fail("an array or object does not end")
        }

        fun scalar(): String {
            val start = i
            while (i < text.length && text[i] !in " \t\r\n,}]") i++
            val word = text.substring(start, i)
            val ok = word == "true" || word == "false" || word == "null" ||
                (word.isNotEmpty() && (word[0] == '-' || word[0].isDigit()) &&
                    word.count { it == '.' || it == 'e' || it == 'E' || it == '+' || it == '-' } <= 2 &&
                    word.all { it.isDigit() || it in "-+.eE" })
            if (!ok) fail("not a JSON value: \"$word\"")
            return word
        }

        fun string(): String {
            if (peek() != '"') fail("expected a string")
            i++
            val b = StringBuilder()
            while (true) {
                if (i >= text.length) fail("a string does not end")
                when (val c = text[i++]) {
                    '"' -> return b.toString()
                    '\\' -> {
                        if (i >= text.length) fail("a string does not end")
                        when (val e = text[i++]) {
                            '"' -> b.append('"')
                            '\\' -> b.append('\\')
                            '/' -> b.append('/')
                            'b' -> b.append('\b')
                            'f' -> b.append('\u000C')
                            'n' -> b.append('\n')
                            'r' -> b.append('\r')
                            't' -> b.append('\t')
                            'u' -> {
                                if (i + 4 > text.length) fail("a \\u escape needs four hex digits")
                                val hex = text.substring(i, i + 4)
                                val code = hex.toIntOrNull(16) ?: fail("a \\u escape needs four hex digits")
                                b.append(code.toChar())
                                i += 4
                            }
                            else -> fail("unknown escape \\$e")
                        }
                    }
                    else -> b.append(c)
                }
            }
        }

        fun join(prefix: String, key: String): String = if (prefix.isEmpty()) key else "$prefix.$key"

        fun ws() {
            while (i < text.length && text[i] in " \t\r\n") i++
        }

        fun peek(): Char = if (i < text.length) text[i] else '\u0000'

        fun expect(c: Char) {
            if (peek() != c) fail("expected $c")
            i++
        }

        fun fail(why: String): Nothing =
            throw IllegalArgumentException("$why at $i: ${text.substring(maxOf(0, i - 20), minOf(text.length, i + 20))}")
    }
}
