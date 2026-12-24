package borg.trikeshed.parse.confix

import borg.trikeshed.collections.ChunkedMutableSeries
import borg.trikeshed.cursor.*
import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import borg.trikeshed.rdf.QuadStore
import borg.trikeshed.rdf.RdfTerm
import borg.trikeshed.rdf.RdfTriple

/** A binding in scope: the variable's position in its sentence's normal form, and the row that binds it. */
typealias LogicBinding = Join<Int, Int>

/**
 * ISO/IEC 24707 logic texts as Confix syntaxes: CLIF (Annex A) and CGIF (Annex B), each scanned once into the flat
 * geometry of [Syntax.FlatIndex] with the existing tags (a list `( )` is IoArray, a CGIF concept or context `[ ]` or
 * `~[ ]` is IoObject and opens at its `~`, a name or quoted string is IoString, a numeral IoLong; `/* */` comments make
 * no row and a CGIF `:` is read back from the source). The logic facets ([ConfixIndexK.Symbols], [ConfixIndexK.Binders],
 * [ConfixIndexK.Atoms], [ConfixIndexK.Sentences], [ConfixIndexK.StructuralHash]) are computed lazily over that index.
 *
 * The normal form both readings write, and Turtle's [normalForm] writes, is an S-expression over QuadStore lexemes:
 * a name is the IRI `<name>`, a quoted string `'s'` the literal `"s"`, a numeral an xsd:integer literal; bound
 * variables are `?n` in binding order; `and`/`or` flatten and drop when unary; directly nested like quantifiers merge;
 * restricted quantifiers expand (`forall ((x T)) s` to `forall (x) (if (T x) s)`, `exists` to a conjunction). A CGIF
 * graph is the CLIF `exists` over its defining labels of the conjunction of its nodes; `~[G]` is `not`.
 */
enum class LogicSyntax {
    CLIF, CGIF;

    fun scan0(src: Series<Byte>): Join<Cursor, Syntax.FlatIndex> {
        val cgif = this == CGIF
        val b = (src as? ByteArraySeries)?.bytes ?: ByteArray(src.size) { src[it] }
        val opens = Syntax.JSON.series()
        val closes = Syntax.JSON.series()
        val tags = ChunkedMutableSeries<IOMemento>()
        fun add(open: Int, close: Int, tag: IOMemento) { opens.add(open); closes.add(close); tags.add(tag) }
        var stack = IntArray(64); var depth = 0
        fun ch(i: Int): Char = if (i < b.size) (b[i].toInt() and 255).toChar() else '\u0000'
        fun space(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000c'
        fun delimiter(c: Char) = space(c) || c == '(' || c == ')' || c == '\'' || c == '"' ||
            (cgif && (c == '[' || c == ']' || c == ':'))
        fun push(i: Int) { if (depth == stack.size) stack = stack.copyOf(depth * 2); stack[depth++] = i }
        fun pop(i: Int, tag: IOMemento) {
            require(depth > 0) { "$name unbalanced closer at byte $i" }
            val open = stack[--depth]
            val opened = if (ch(open) == '(') IOMemento.IoArray else IOMemento.IoObject
            require(opened == tag) { "$name unbalanced closer at byte $i" }
            add(open, i, tag)
        }
        var i = 0
        while (i < b.size) {
            val c = ch(i)
            when {
                space(c) -> i++
                c == '/' && ch(i + 1) == '*' -> {
                    var e = i + 2
                    while (e < b.size && !(ch(e) == '*' && ch(e + 1) == '/')) e++
                    require(e < b.size) { "$name unterminated comment at byte $i" }
                    i = e + 2
                }
                c == '(' -> { push(i); i++ }
                c == ')' -> { pop(i, IOMemento.IoArray); i++ }
                cgif && c == '[' -> { push(i); i++ }
                cgif && c == '~' && ch(i + 1) == '[' -> { push(i); i += 2 }
                cgif && c == ']' -> { pop(i, IOMemento.IoObject); i++ }
                cgif && c == ':' -> i++
                c == '\'' || c == '"' -> {
                    var e = i + 1
                    while (e < b.size && ch(e) != c) e += if (ch(e) == '\\') 2 else 1
                    require(e < b.size) { "$name unterminated string at byte $i" }
                    add(i, e, IOMemento.IoString)
                    i = e + 1
                }
                else -> {
                    val start = i
                    while (i < b.size && !delimiter(ch(i))) i++
                    add(start, i - 1, if ((start until i).all { ch(it) in '0'..'9' }) IOMemento.IoLong else IOMemento.IoString)
                }
            }
        }
        require(depth == 0) { "$name unbalanced: ${depth} open at byte ${b.size}" }
        return Syntax.JSON.buildTree(opens, closes, tags)
    }

    /** Scan [src] and index it, interning its names into [store]'s pool. */
    fun index(src: Series<Byte>, store: QuadStore): ConfixIndex {
        val (tree, flat) = scan0(src)
        return facets(Syntax.JSON.indexed(flat, src, tree), src, store)
    }

    /** The logic facets over an existing geometry index, as scanned or as read back from storage. */
    fun facets(base: ConfixIndex, src: Series<Byte>, store: QuadStore): ConfixIndex {
        val reading by lazy { LogicReading(this, base, src, store) }
        return base.a j { operation: Any ->
            when (operation) {
                ConfixIndexK.Symbols -> reading.symbols.size j { i: Int -> reading.symbols[i] }
                ConfixIndexK.Binders -> ({ row: Int -> reading.binders[row].takeIf { it >= 0 } })
                ConfixIndexK.Atoms -> reading.atoms.size j { i: Int -> reading.atoms[i] }
                ConfixIndexK.Sentences -> reading.sentences.size j { i: Int -> reading.sentences[i] }
                ConfixIndexK.StructuralHash -> reading.sentences.size j { i: Int -> ContentId.of(reading.sentences[i].encodeToByteArray()) }
                else -> base.b(operation)
            }
        }
    }
}

/** A ground triple as the normal form of the binary atom `(p s o)`: the CAS key a CLIF or CGIF reading of it shares. */
fun RdfTriple.normalForm(): String = "(${p.toTurtle()} ${s.toTurtle()} ${o.toTurtle()})"

/** One walk of a [LogicSyntax] index in sentence order: it fills every logic facet. */
class LogicReading(val syntax: LogicSyntax, index: ConfixIndex, src: Series<Byte>, val store: QuadStore) {
    val bytes: ByteArray = (src as? ByteArraySeries)?.bytes ?: ByteArray(src.size) { src[it] }
    val spans: Series<Twin<Int>> = index.facet(ConfixIndexK.Spans)
    val tags: Series<IOMemento> = index.facet(ConfixIndexK.Tags)
    val childOf: (Int) -> Series<Int> = index.facet(ConfixIndexK.DirectChildren)
    val symbols: IntArray = IntArray(spans.size) { -1 }
    val binders: IntArray = IntArray(spans.size) { -1 }
    val atoms: MutableList<Int> = mutableListOf()
    val sentences: MutableList<String> = mutableListOf()
    var next: Int = 0

    init {
        val depths = index.facet(ConfixIndexK.Depths)
        val roots = (0 until spans.size).filter { depths[it] == 0 }
        when (syntax) {
            LogicSyntax.CLIF -> for (row in roots) clifText(row)
            LogicSyntax.CGIF -> {
                val (vars, parts) = graph(roots, emptyMap(), null)
                if (vars.isEmpty()) sentences.addAll(parts) else sentences.add(closed(vars, parts))
            }
        }
    }

    fun kids(row: Int): List<Int> = childOf(row).view.toList()
    fun token(row: Int): Boolean = tags[row] != IOMemento.IoArray && tags[row] != IOMemento.IoObject
    fun text(row: Int): String = bytes.decodeToString(spans[row].a, spans[row].b + 1)
    fun quoted(row: Int): Boolean = token(row) && bytes[spans[row].a].let { it == '\''.code.toByte() || it == '"'.code.toByte() }
    /** A logical word or operator name: an unquoted token, else null. */
    fun word(row: Int): String? = if (token(row) && !quoted(row)) text(row) else null
    /** The head word of a list; the `cl-text`, `cl-module`, `cl-comment` keywords of the seven-tier corpus and the `cl:` ones of the scan spec are one head, spelled `cl:`. */
    fun head(row: Int): String? =
        (if (tags[row] == IOMemento.IoArray) childOf(row).let { if (it.size > 0) word(it[0]) else null } else null)
            ?.let { if (it.startsWith("cl-")) "cl:" + it.substring(3) else it }

    fun unescape(s: String): String = buildString { var k = 0; while (k < s.length) { if (s[k] == '\\' && k + 1 < s.length) k++; append(s[k]); k++ } }

    fun lexeme(row: Int): String {
        val t = text(row)
        return when {
            t.startsWith('\'') -> RdfTerm.Literal(unescape(t.substring(1, t.length - 1))).toTurtle()
            t.startsWith('"') -> RdfTerm.Iri(unescape(t.substring(1, t.length - 1))).toTurtle()
            tags[row] == IOMemento.IoLong -> RdfTerm.Literal(t, XSD_INTEGER).toTurtle()
            else -> RdfTerm.Iri(t).toTurtle()
        }
    }

    fun symbol(row: Int): String = lexeme(row).also { symbols[row] = store.intern(it) }

    fun junction(op: String, parts: List<String>): String = if (parts.size == 1) parts[0] else "($op${parts.joinToString("") { " $it" }})"

    fun closed(vars: List<Int>, parts: List<String>): String =
        junction("and", parts).let { if (vars.isEmpty()) it else "(exists (${vars.joinToString(" ") { "?$it" }}) $it)" }

    // ── CLIF ──────────────────────────────────────────────────────────

    fun clifText(row: Int) {
        val k = if (tags[row] == IOMemento.IoArray) kids(row) else emptyList()
        when (head(row)) {
            "cl:text", "cl:module" -> for (c in k.drop(if (k.size > 1 && token(k[1])) 2 else 1))
                if (head(c) != "cl:imports" && head(c) != "cl:excludes") clifText(c)
            "and" -> for (c in k.drop(1)) clifText(c)
            "cl:comment" -> if (k.size > 2) clifText(k[2])
            else -> { next = 0; sentences.add(clif(row, emptyMap())) }
        }
    }

    fun clifParts(op: String, rows: List<Int>, env: Map<String, LogicBinding>): List<String> =
        rows.flatMap { if (head(it) == op) clifParts(op, kids(it).drop(1), env) else listOf(clif(it, env)) }

    fun clif(row: Int, env: Map<String, LogicBinding>): String {
        if (token(row)) return term(row, env).also { atoms.add(row) }
        val k = kids(row)
        require(k.isNotEmpty()) { "CLIF empty sentence at byte ${spans[row].a}" }
        return when (val op = head(row)) {
            "and", "or" -> junction(op!!, clifParts(op, k.drop(1), env))
            "not", "that" -> "($op ${clif(k[1], env)})"
            "if", "iff" -> "($op ${clif(k[1], env)} ${clif(k[2], env)})"
            "=" -> "(= ${term(k[1], env)} ${term(k[2], env)})"
            "forall", "exists" -> quantified(op!!, row, env)
            "cl:comment" -> if (k.size > 2) clif(k[2], env) else "(and)"
            "cl:text", "cl:module" -> junction("and", k.drop(if (k.size > 1 && token(k[1])) 2 else 1).map { clif(it, env) })
            else -> "(${k.joinToString(" ") { term(it, env) }})".also { atoms.add(row) }
        }
    }

    fun quantified(op: String, row: Int, env: Map<String, LogicBinding>): String {
        var scope = env
        val vars = mutableListOf<Int>()
        val restrictions = mutableListOf<Join<Int, Int>>()
        var body = row
        while (head(body) == op) {
            val k = kids(body)
            for (binder in kids(k[1])) {
                val name = if (token(binder)) binder else kids(binder)[0]
                val n = next++
                vars.add(n); scope = scope + (text(name) to (n j body)); binders[name] = body
                if (!token(binder)) restrictions.add(kids(binder)[1] j n)
            }
            body = k[2]
        }
        val bound = restrictions.map { (type, n) -> "(${term(type, scope)} ?$n)" }
        val inner = when {
            op == "forall" && bound.isNotEmpty() -> "(if ${junction("and", bound)} ${clif(body, scope)})"
            op == "forall" -> clif(body, scope)
            else -> junction("and", bound + clifParts("and", listOf(body), scope))
        }
        return "($op (${vars.joinToString(" ") { "?$it" }}) $inner)"
    }

    /** A term as it stands, except that a `(that s)` among a sentence's arguments names the proposition `s` in its own normal form. */
    fun term(row: Int, env: Map<String, LogicBinding>): String {
        if (!token(row)) return if (head(row) == "that") clif(row, env) else "(${kids(row).joinToString(" ") { term(it, env) }})"
        val bound = if (quoted(row)) null else env[text(row)]
        return if (bound != null) "?${bound.a}".also { binders[row] = bound.b } else symbol(row)
    }

    // ── CGIF ──────────────────────────────────────────────────────────

    fun negated(row: Int): Boolean = bytes[spans[row].a] == '~'.code.toByte()
    fun context(row: Int): Boolean = kids(row).any { !token(it) }

    /** A concept's type label and referents: tokens before the `:` are the type; without one, `*x`/`?x` are referents. */
    fun concept(row: Int): Pair<Int?, List<Int>> {
        val k = kids(row)
        var colon = -1
        var p = spans[row].a + 1
        var quote = 0.toByte()
        while (p < spans[row].b && colon < 0) {
            val c = bytes[p]
            if (quote != 0.toByte()) { if (c == '\\'.code.toByte()) p++ else if (c == quote) quote = 0 }
            else if (c == '\''.code.toByte() || c == '"'.code.toByte()) quote = c
            else if (c == ':'.code.toByte()) colon = p
            p++
        }
        if (colon >= 0) return k.firstOrNull { spans[it].b < colon } to k.filter { spans[it].a > colon }
        val refs = k.filter { label(it) != null }
        return k.firstOrNull { label(it) == null } to refs
    }

    /** `*x` and `?x`: the label's mark and name, else null. */
    fun label(row: Int): Pair<Char, String>? =
        if (quoted(row)) null else text(row).takeIf { it.length > 1 && (it[0] == '*' || it[0] == '?') }?.let { it[0] to it.substring(1) }

    /** One CGIF context: its defining labels (and anonymous concepts) in text order, then each node's conjuncts. */
    fun graph(nodes: List<Int>, env: Map<String, LogicBinding>, single: Int?): Pair<List<Int>, List<String>> {
        var scope = env
        val vars = mutableListOf<Int>()
        val anonymous = mutableMapOf<Int, Int>()
        fun define(row: Int) {
            val (mark, name) = label(row) ?: return
            if (mark != '*') return
            val n = next++
            vars.add(n); scope = scope + (name to (n j row)); binders[row] = row
        }
        for (node in nodes) when {
            tags[node] == IOMemento.IoArray -> kids(node).drop(1).forEach(::define)
            (node == single || !negated(node)) && !context(node) -> {
                val (type, refs) = concept(node)
                refs.forEach(::define)
                if (refs.isEmpty() && type != null) anonymous[node] = next++.also { vars.add(it) }
            }
        }
        return vars to nodes.flatMap { node(it, scope, anonymous, single) }
    }

    fun node(row: Int, env: Map<String, LogicBinding>, anonymous: Map<Int, Int>, single: Int?): List<String> {
        if (tags[row] == IOMemento.IoArray) {
            val k = kids(row)
            return listOf("(${symbol(k[0])}${k.drop(1).joinToString("") { " " + cgifTerm(it, env) }})").also { atoms.add(row) }
        }
        if (row != single && negated(row)) {
            val (vars, parts) = if (context(row)) graph(kids(row), env, null) else graph(listOf(row), env, row)
            return listOf("(not ${closed(vars, parts)})")
        }
        if (context(row)) return graph(kids(row), env, null).let { (vars, parts) -> if (vars.isEmpty()) parts else listOf(closed(vars, parts)) }
        val (type, refs) = concept(row)
        val subject = anonymous[row]?.let { "?$it" } ?: refs.firstOrNull()?.let { cgifTerm(it, env) } ?: return emptyList()
        val typed = if (type == null) emptyList() else listOf("(${symbol(type)} $subject)").also { atoms.add(row) }
        return typed + refs.drop(1).map { "(= $subject ${cgifTerm(it, env)})" }
    }

    fun cgifTerm(row: Int, env: Map<String, LogicBinding>): String {
        val (_, name) = label(row) ?: return symbol(row)
        val bound = env[name] ?: throw IllegalArgumentException("CGIF unbound coreference label ${text(row)} at byte ${spans[row].a}")
        binders[row] = bound.b
        return "?${bound.a}"
    }

    companion object {
        const val XSD_INTEGER: String = "http://www.w3.org/2001/XMLSchema#integer"
    }
}
