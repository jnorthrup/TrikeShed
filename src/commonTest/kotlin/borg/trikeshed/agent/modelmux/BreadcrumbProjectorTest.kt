package borg.trikeshed.agent.modelmux

import borg.trikeshed.job.CasStore
import borg.trikeshed.lib.*
import kotlinx.coroutines.test.runTest
import kotlin.math.ln
import kotlin.random.Random
import kotlin.test.*

/**
 * [BreadcrumbProjector] against the claims its comments make, over 400 random corpora (blank lines, CRLF, CR and LF, indentation,
 * lines shared between documents): the rendered size is the budget's size exactly, an excerpt is its range of the original text
 * and whole lines, a distinct line is shown once, facets of any size give the answer a fresh projection gives, a budget that
 * cannot bind shows every line that holds a question term, and the one line a budget of one line shows is the best by the BM25
 * formula the class states, written out here without the index.
 */
class BreadcrumbProjectorTest {
    private val words = listOf("alpha", "beta", "gamma", "lifecycle", "drain", "close", "cancel", "timeout", "error", "not", "must", "limit", "max", "42", "1024",
        "snake_case", "camelCase", "HTTPServer", "internationalization", "serialization", "reconfiguration", "run", "build", "the", "and", "x", "über", "naïve")

    private fun line(random: Random): String =
        " ".repeat(random.nextInt(0, 4)) + (0 until random.nextInt(1, 8)).joinToString(" ") { words[random.nextInt(words.size)] } + (if (random.nextInt(8) == 0) "  " else "")

    private fun document(random: Random, shared: List<String>): String {
        val terminators = listOf("\n", "\r\n", "\r")
        val eol = terminators[random.nextInt(3)]
        val out = StringBuilder()
        repeat(random.nextInt(1, 14)) { i ->
            val kind = random.nextInt(10)
            out.append(when { kind == 0 -> ""; kind in 1..2 -> shared[random.nextInt(shared.size)]; else -> line(random) })
            if (i < 13 || random.nextBoolean()) out.append(if (random.nextInt(12) == 0) terminators[random.nextInt(3)] else eol)
        }
        return out.toString()
    }

    private suspend fun snapshotOf(files: List<Pair<String, String>>): Pair<ContextSnapshot, SharedContext> {
        val scope = "reel/probe"
        val context = SharedContext(CasStore.inMemory(), null, ContextReadPolicy(allowedScopes = setOf(scope)))
        val documents = ArrayList<ManifestDocument>()
        for ((name, text) in files) { val bytes = text.encodeToByteArray(); context.admit(bytes); documents += ManifestDocument.of(name, bytes) }
        val manifest = BreadcrumbContextManifest.of(scope, BreadcrumbProjector.POLICY, "reel/probe", emptyList(), documents)
        return context.acquire(context.admit(manifest.encode()), scope) to context
    }

    private fun linesOf(p: Projection): List<String> =
        (0 until p.excerpts.size).flatMap { p.excerpts[it].text.lineSequence().map { l -> l.trim() }.filter { l -> l.isNotEmpty() } }

    @Test fun aProjectionHoldsWhatItsClassStates() = runTest {
        val wrong = ArrayList<String>()
        val warm = ProjectionFacets()
        val cold = ProjectionFacets(maxDocumentLines = 0, maxFeatureLines = 0, maxIndexedLines = 0, maxSpines = 0, maxTerms = 0)
        for (seed in 1..400) {
            val random = Random(seed)
            val shared = List(3) { line(random) }
            val files = List(random.nextInt(1, 5)) { "f$it.txt" to document(random, shared) }
            val (snapshot, context) = snapshotOf(files)
            val question = (0 until random.nextInt(1, 4)).joinToString(" ") { words[random.nextInt(words.size)] }
            val budget = ProjectionBudget(maxChars = random.nextInt(0, 500), maxLines = random.nextInt(1, 9), neighborLines = random.nextInt(0, 3))
            fun note(message: String) { if (wrong.size < 8) wrong += "seed $seed q='$question' $budget: $message" }

            val p = BreadcrumbProjector.project(snapshot, question, budget)
            val same = listOf(BreadcrumbProjector.project(snapshot, question, budget, warm), BreadcrumbProjector.project(snapshot, question, budget, warm),
                BreadcrumbProjector.project(snapshot, question, budget, cold))
            if (same.any { it.render() != p.render() }) note("facets changed the answer")
            if (p.charsUsed != p.render().length || p.charsUsed > budget.maxChars) note("charsUsed ${p.charsUsed}, rendered ${p.render().length}, budget ${budget.maxChars}")

            var shownLines = 0
            for (k in 0 until p.excerpts.size) {
                val e = p.excerpts[k]
                val text = files.first { it.first == e.document }.second
                if (text.substring(e.range.start, e.range.end) != e.text) { note("an excerpt is not its range of the document"); continue }
                val startsLine = e.range.start == 0 || text[e.range.start - 1] == '\n' || text[e.range.start - 1] == '\r'
                val endsLine = e.range.end == text.length || text[e.range.end] == '\n' || text[e.range.end] == '\r'
                if (!startsLine || !endsLine) note("an excerpt clips a line: ${e.range} of ${text.length}")
                val raw = text.lineSequence().toList()
                val own = e.text.lineSequence().toList()
                if (raw.getOrNull(e.firstLine) != own.first() || raw.getOrNull(e.lastLine) != own.last() || own.size != e.lastLine - e.firstLine + 1) note("firstLine and lastLine do not number the excerpt as lineSequence does")
                shownLines += own.count { it.isNotBlank() }
            }
            if (shownLines > budget.maxLines) note("$shownLines lines shown")
            val shown = linesOf(p)
            if (shown.size != shown.toSet().size) note("a line is shown twice: ${shown.groupBy { it }.filter { it.value.size > 1 }.keys}")

            val all = BreadcrumbProjector.project(snapshot, question, ProjectionBudget(maxChars = 1_000_000, maxLines = 100_000, neighborLines = 0), context.facets)
            val terms = BreadcrumbProjector.tokens(question).toSet()
            val holding = files.flatMap { (_, t) -> t.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && BreadcrumbProjector.tokens(it).any { tok -> tok in terms } } }.toSet()
            if (!linesOf(all).toSet().containsAll(holding)) note("with room for all, ${holding - linesOf(all).toSet()} are not shown")
            if (all.omittedCandidates != 0 || all.droppedConstraints != 0) note("room for all, yet omitted ${all.omittedCandidates}, dropped ${all.droppedConstraints}")

            val query = BreadcrumbProjector.tokens(question).distinct()
            val distinct = LinkedHashMap<String, List<String>>()
            for ((_, t) in files) for (l in t.lineSequence()) { val trimmed = l.trim(); if (trimmed.isNotEmpty()) distinct.getOrPut(trimmed) { BreadcrumbProjector.tokens(trimmed) } }
            if (distinct.isEmpty() || query.isEmpty()) continue
            val n = distinct.size
            val avg = maxOf(1.0, distinct.values.sumOf { it.size }.toDouble() / n)
            val weights = query.map { term -> val df = distinct.values.count { term in it }; ln(1.0 + (n - df + 0.5) / (df + 0.5)) * (1.0 + 0.05 * minOf(term.length, 12)) }
            fun score(tokens: List<String>): Double {
                var s = 0.0
                for (qi in query.indices) {
                    val tf = tokens.count { it == query[qi] }
                    if (tf == 0) continue
                    s += weights[qi] * (tf * (BreadcrumbProjector.K1 + 1.0)) / (tf + BreadcrumbProjector.K1 * (1.0 - BreadcrumbProjector.B + BreadcrumbProjector.B * tokens.size / avg))
                }
                if (s > 0.0 && tokens.isNotEmpty() && tokens[0] in BreadcrumbProjector.ACTION) s *= 1.1
                return s
            }
            class Occurrence(val score: Double, val document: Int, val ordinal: Int, val text: String)
            val occurrences = ArrayList<Occurrence>()
            files.forEachIndexed { d, (_, t) ->
                var ordinal = 0
                for (l in t.lineSequence()) {
                    val trimmed = l.trim()
                    if (trimmed.isEmpty()) continue
                    val s = score(distinct.getValue(trimmed))
                    if (s > 0.0) occurrences += Occurrence(s, d, ordinal, trimmed)
                    ordinal++
                }
            }
            val best = occurrences.minWithOrNull(compareBy<Occurrence>({ -it.score }, { it.document }, { it.ordinal }))
            val one = linesOf(BreadcrumbProjector.project(snapshot, question, ProjectionBudget(maxChars = 1_000_000, maxLines = 1, neighborLines = 0), context.facets))
            if (one != listOfNotNull(best?.text)) note("the best line is '${best?.text}', shown $one")
        }
        assertEquals(emptyList(), wrong)
    }
}
