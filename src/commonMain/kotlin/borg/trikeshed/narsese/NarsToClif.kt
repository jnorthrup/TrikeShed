package borg.trikeshed.narsese

import borg.trikeshed.lib.ByteArraySeries
import borg.trikeshed.lib.Join
import borg.trikeshed.lib.Series
import borg.trikeshed.lib.TupleDescription
import borg.trikeshed.lib.get
import borg.trikeshed.lib.j
import borg.trikeshed.lib.s_
import borg.trikeshed.parse.confix.ConfixIndexK
import borg.trikeshed.parse.confix.LogicSyntax
import borg.trikeshed.rdf.QuadStore

/**
 * NARS surface text coerced to the CLIF config form, for parsing through Confix
 * ([LogicSyntax.CLIF]) instead of a bespoke Narsese grammar.
 *
 * A belief is a [Join] of its CLIF text, the semantic tuple of its statement (the role of
 * each argument, named by [TupleDescription]), and its truth value: CLIF carries the
 * content, the tuple specifier carries the arity and roles that NARS structural rules match
 * on, and [TruthCoord] keeps the evidence-derived confidence.
 *
 * Read: `<S --> P>`, `<S <-> P>`, `<S ==> P>`, `<S =/> P>`, `<S =|> P>`, `<S <=> P>`,
 * products `(*, a, b)`, sets `{a}` / `[a]` as atoms, a truth suffix `{f c}` or `%f;c%`
 * (absent: (1.0, 0.9), the NAL input default). A term with spaces is quoted for CLIF.
 * A conjunction or disjunction inside a statement, and unbalanced text, are refused.
 */
object NarsToClif {

    /** One coerced statement: CLIF text, the semantic roles of its tuple, and truth. */
    data class ClifBelief(val clif: String, val roles: Series<String>, val truth: TruthCoord) {
        /** The tuple noun of the roles' arity (`Pair`, `Triple`, ...), from [TupleDescription]. */
        val arityName: String get() = TupleDescription.tupleNounsUS.description[roles.a]
    }

    /** The NAL input default when a statement carries no truth suffix. */
    val INPUT_TRUTH: TruthCoord = TruthCoord(1f, 0.9f)

    /** Coerce one Narsese statement. Throws IllegalArgumentException on text it cannot read. */
    fun coerce(text: String): ClifBelief {
        var body = text.trim()
        require(body.isNotEmpty()) { "empty statement" }
        var truth = INPUT_TRUTH
        val brace = body.lastIndexOf('{').takeIf { it > 0 && body.endsWith("}") }
        val percent = body.dropLast(1).lastIndexOf('%').takeIf { it >= 0 && body.endsWith("%") }
        when {
            brace != null -> {
                val parts = body.substring(brace + 1, body.length - 1).trim().split(',', ' ', ';').filter { it.isNotEmpty() }
                require(parts.size == 2) { "truth suffix needs two numbers: $body" }
                truth = TruthCoord(parts[0].toFloat(), parts[1].toFloat())
                body = body.substring(0, brace).trim()
            }
            percent != null -> {
                val parts = body.substring(percent + 1, body.length - 1).split(';').filter { it.isNotEmpty() }
                require(parts.size == 2) { "truth suffix needs two numbers: $body" }
                truth = TruthCoord(parts[0].toFloat(), parts[1].toFloat())
                body = body.substring(0, percent).trim()
            }
        }
        val (clif, roles) = statement(body)
        return ClifBelief(clif, roles, truth)
    }

    /** The CLIF sentences of a belief, read by Confix; throws when the CLIF does not scan. */
    @Suppress("UNCHECKED_CAST")
    fun validate(belief: ClifBelief): Series<String> =
        LogicSyntax.CLIF.index(ByteArraySeries(belief.clif.encodeToByteArray()), QuadStore())
            .b(ConfixIndexK.Sentences as Any) as Series<String>

    private fun statement(text: String): Pair<String, Series<String>> {
        require(text.startsWith('<') && text.endsWith('>')) { "a statement is <...>: $text" }
        val inner = text.substring(1, text.length - 1)
        val cut = topLevelCopula(inner)
        val left = term(inner.substring(0, cut.first).trim())
        val right = term(inner.substring(cut.second + 1).trim())
        return when (val copula = copulaAt(inner, cut)) {
            NalCopula.INHERITANCE -> "(Inheritance $left $right)" to s_["subject", "predicate"]
            NalCopula.SIMILARITY -> "(Similarity $left $right)" to s_["left", "right"]
            NalCopula.IMPLICATION -> "(Implication $left $right)" to s_["premise", "conclusion"]
            NalCopula.PREDICTIVE_IMPLICATION -> "(PredictiveImplication $left $right)" to s_["premise", "conclusion"]
            NalCopula.CONCURRENT_IMPLICATION -> "(ConcurrentImplication $left $right)" to s_["premise", "conclusion"]
            NalCopula.EQUIVALENCE -> "(Equivalence $left $right)" to s_["left", "right"]
            NalCopula.PRODUCT -> "(Product $left $right)" to s_["element", "element"]
        }
    }

    private fun copulaAt(inner: String, cut: Pair<Int, Int>): NalCopula =
        NalCopula.entries.first { inner.startsWith(it.symbol, cut.first) && it != NalCopula.PRODUCT }

    /** (start, end) of the copula at the top level of [inner] (outside brackets and sets). */
    private fun topLevelCopula(inner: String): Pair<Int, Int> {
        var depth = 0
        var i = 0
        var best: Pair<Int, Int>? = null
        while (i < inner.length) {
            when (inner[i]) {
                '(', '{', '[' -> depth++
                ')', '}', ']' -> depth--
            }
            if (depth == 0) {
                for (symbol in listOf("=/>", "=|>", "<=>", "-->", "<->", "==>")) {
                    if (inner.startsWith(symbol, i)) best = i to i + symbol.length - 1
                }
            }
            i++
        }
        return best ?: throw IllegalArgumentException("no copula at the top level: <$inner>")
    }

    private fun term(text: String): String = when {
        text.isEmpty() -> throw IllegalArgumentException("empty term")
        text.startsWith('(') && text.endsWith(')') -> {
            val parts = splitTop(text.substring(1, text.length - 1))
            require(parts.firstOrNull()?.trim() == "*") { "only a product (*, a, b) is read: $text" }
            val rest = parts.drop(1).map { term(it.trim()) }
            require(rest.size >= 2) { "a product needs two terms: $text" }
            "(Product ${rest.joinToString(" ")})"
        }
        text.startsWith('{') && text.endsWith('}') -> "'${text.replace("'", "\\'")}'"
        text.startsWith('[') && text.endsWith(']') -> "'${text.replace("'", "\\'")}'"
        text.any { it == '&' || it == '|' } && !text.contains(' ') ->
            throw IllegalArgumentException("conjunction or disjunction is not read: $text")
        text.any { it.isWhitespace() } || text.any { it in "()'\"" } ->
            "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'"
        else -> text
    }

    /** Split on commas at the top level of [text]. */
    private fun splitTop(text: String): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        var start = 0
        var i = 0
        while (i < text.length) {
            when (text[i]) {
                '(', '{', '[' -> depth++
                ')', '}', ']' -> depth--
                ',' -> if (depth == 0) { out.add(text.substring(start, i)); start = i + 1 }
            }
            i++
        }
        out.add(text.substring(start))
        return out
    }
}
