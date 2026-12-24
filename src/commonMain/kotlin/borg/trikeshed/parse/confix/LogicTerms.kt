package borg.trikeshed.parse.confix

import borg.trikeshed.collections.IntColumn
import borg.trikeshed.job.ContentId
import borg.trikeshed.lib._a
import borg.trikeshed.rdf.QuadStore
import borg.trikeshed.rdf.RdfTerm
import kotlinx.datetime.LocalDate

/**
 * A term as one code of a [QuadStore] pool: a name, a literal or a logical word is its lexeme's code, a list its normal
 * form's. No pool code is negative, so the variable `?n` is `-1 - n`.
 */
typealias TermCode = Int

/**
 * The normal forms [ConfixIndexK.Sentences] holds, read back as terms over one pool. A list is interned by its normal form
 * and keeps its elements, so equal terms of a CLIF text, a CGIF text and a Turtle triple are one code, and a term's [cid]
 * is the [ConfixIndexK.StructuralHash] of the sentence it is.
 */
class LogicTerms(val store: QuadStore = QuadStore()) {
    /** The elements of each list, its head first. */
    val lists: HashMap<TermCode, IntArray> = HashMap()
    /** The variables free in each list, ascending; a list whose variables its own quantifiers bind has no entry. */
    val free: HashMap<TermCode, IntArray> = HashMap()

    val and: TermCode = store.intern("and")
    val or: TermCode = store.intern("or")
    val not: TermCode = store.intern("not")
    val `if`: TermCode = store.intern("if")
    val iff: TermCode = store.intern("iff")
    val that: TermCode = store.intern("that")
    val equal: TermCode = store.intern("=")
    val forall: TermCode = store.intern("forall")
    val exists: TermCode = store.intern("exists")

    fun name(iri: String): TermCode = store.intern(RdfTerm.Iri(iri).toTurtle())
    fun literal(text: String): TermCode = store.intern(RdfTerm.Literal(text).toTurtle())
    fun text(term: TermCode): String = if (term < 0) "?${-1 - term}" else store.lexeme(term)
    /** A name's IRI, a literal's own text, any other term's normal form. */
    fun lexical(term: TermCode): String = if (term < 0 || term in lists) text(term) else when (val t = store.term(term)) {
        is RdfTerm.Iri -> t.iri
        is RdfTerm.Literal -> t.lexical
        is RdfTerm.BlankNode -> t.id
    }
    fun cid(term: TermCode): ContentId = ContentId.of(text(term).encodeToByteArray())
    fun elements(term: TermCode): IntArray? = if (term < 0) null else lists[term]
    /** The head of a list, a term's own code otherwise. */
    fun head(term: TermCode): TermCode = elements(term)?.getOrNull(0) ?: term
    fun free(term: TermCode): IntArray = if (term < 0) _a[-1 - term] else free[term] ?: NONE
    fun ground(term: TermCode): Boolean = free(term).isEmpty()

    fun list(elements: IntArray): TermCode {
        val term = store.intern(elements.joinToString(" ", "(", ")") { text(it) })
        if (term !in lists) {
            lists[term] = elements
            val open = HashSet<Int>()
            for (e in elements) for (v in free(e)) open.add(v)
            if (elements.size == 3 && (elements[0] == forall || elements[0] == exists)) for (v in free(elements[1])) open.remove(v)
            if (open.isNotEmpty()) free[term] = open.toIntArray().also { it.sort() }
        }
        return term
    }

    /** One more than the highest variable anywhere in [term]: the bindings a search over it needs. */
    fun width(term: TermCode): Int = if (term < 0) -term else elements(term)?.maxOfOrNull { width(it) } ?: 0

    /** The term [normalForm] writes. A name's own text may hold `<` and `>` (the relation `<` is `<<>`): the `>` that ends it ends the term. */
    fun read(normalForm: String): TermCode {
        val s = normalForm
        val stack = ArrayList<IntColumn>()
        var root: TermCode? = null
        fun put(term: TermCode) { if (stack.isEmpty()) { require(root == null) { "a second term in $s" }; root = term } else stack.last().add(term) }
        fun ends(i: Int): Boolean = i >= s.length || s[i] == ' ' || s[i] == ')'
        var i = 0
        while (i < s.length) {
            val start = i
            when (s[i]) {
                ' ' -> { i++; continue }
                '(' -> { stack.add(IntColumn(4)); i++; continue }
                ')' -> { i++; require(stack.isNotEmpty()) { "an unopened list in $s" }; put(list(stack.removeAt(stack.lastIndex).toIntArray())); continue }
                '<' -> { i += 2; while (i <= s.length && !(s[i - 1] == '>' && ends(i))) i++ }
                '"' -> { i++; while (i < s.length && s[i] != '"') i += if (s[i] == '\\') 2 else 1; i++; while (!ends(i)) i++ }
                else -> while (!ends(i)) i++
            }
            require(i <= s.length) { "an unended term in $s" }
            val token = s.substring(start, i)
            put(if (token[0] == '?') -1 - token.substring(1).toInt() else store.intern(token))
        }
        return requireNotNull(root?.takeIf { stack.isEmpty() }) { "not one term: $s" }
    }

    /** [pattern] with its bound variables replaced; a variable no binding holds stays. */
    fun instance(pattern: TermCode, bound: IntArray): TermCode = when {
        pattern < 0 -> bound.getOrElse(-1 - pattern) { UNBOUND }.let { if (it == UNBOUND) pattern else it }
        ground(pattern) -> pattern
        else -> elements(pattern)!!.let { e -> list(IntArray(e.size) { instance(e[it], bound) }) }
    }

    /** The number a numeral or a decimal name writes, else null. */
    fun number(term: TermCode): Double? = if (term < 0) null else text(term).let {
        if (it[0] == '"') it.substring(1).substringBefore('"') else it.removeSurrounding("<", ">")
    }.toDoubleOrNull()

    /** The day a name or a literal of the form 2026-03-03 writes, else null. */
    fun date(term: TermCode): LocalDate? = if (term < 0 || term in lists) null else lexical(term).let { text ->
        if (text.length == 10 && text.indices.all { if (it == 4 || it == 7) text[it] == '-' else text[it].isDigit() }) LocalDate.Formats.ISO.parseOrNull(text) else null
    }

    /** Whether [x] is the lesser number or the earlier day; a number and a day do not compare. */
    fun less(x: TermCode, y: TermCode): Boolean {
        val a = number(x); val b = number(y)
        if (a != null && b != null) return a < b
        return (date(x) ?: return false) < (date(y) ?: return false)
    }

    companion object {
        val NONE: IntArray = IntArray(0)
        /** What a binding holds before a search binds it: no term's code. */
        const val UNBOUND: Int = Int.MIN_VALUE
    }
}
