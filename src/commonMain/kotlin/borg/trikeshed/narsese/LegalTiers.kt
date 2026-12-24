package borg.trikeshed.narsese

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*
import borg.trikeshed.parse.confix.ConfixIndexK
import borg.trikeshed.parse.confix.LogicChase
import borg.trikeshed.parse.confix.LogicSyntax
import borg.trikeshed.parse.confix.TermCode
import borg.trikeshed.parse.confix.facet
import borg.trikeshed.rdf.RdfTerm

/** A tier of the seed manifest: 7 the highest, eternal and divine law; 1 the lowest, positive municipal law. */
typealias DoctrineTier = Int

/** A module of the corpus: the name it is filed under, and its CLIF text. */
typealias LegalModule = Join<String, Series<Byte>>

/** What a doctrine atom does with what it asserts, as the corpus's own axioms conclude it: only [ESTABLISHES] makes a rule of it. */
enum class DoctrineStanding { ESTABLISHES, DEFEATER, OVERRIDDEN, RESETTLEMENT }

/**
 * One recalled atom of the seven tiers as the corpus settles it: what it says and where, its truth (revised where a printed
 * atom met it), the families it shares with the same doctrine of other tiers, and what it [asserts], a term of [LegalTiers.chase].
 */
data class Doctrine(
    val id: String,
    val tier: DoctrineTier,
    val work: String,
    val locator: String,
    val gloss: String,
    val truth: TruthCoord,
    val printed: Series<String>,
    val families: Series<String>,
    val standing: DoctrineStanding,
    val overriddenBy: Series<String>,
    val asserts: TermCode,
)

/**
 * The seven-tier legal ontology of docs/cgifclif as one body: the seed manifest, the tier module and its printed scans, read
 * by [LogicSyntax] and chased by the axioms they state themselves, so which atom establishes, defeats or overrides is a
 * conclusion of the corpus with its derivation in [chase], never a judgment made here.
 */
class LegalTiers(modules: Series<LegalModule>) {
    val chase: LogicChase = LogicChase()

    init {
        for ((name, text) in modules.view) for (sentence in LogicSyntax.CLIF.index(text, chase.terms.store).facet(ConfixIndexK.Sentences).view)
            chase.read(chase.terms.read(sentence), chase.terms.name(name))
        chase.run()
    }

    /** The facts of [relation] about [subject], each as its list. */
    fun of(relation: String, subject: TermCode): Series<IntArray> {
        val terms = chase.terms
        return chase.facts(terms.name(relation), 1, subject) α { terms.elements(it)!! }
    }

    /** A name's IRI or a literal's text. */
    fun lexical(term: TermCode): String = when (val t = chase.terms.store.term(term)) {
        is RdfTerm.Iri -> t.iri
        is RdfTerm.Literal -> t.lexical
        is RdfTerm.BlankNode -> t.id
    }

    fun first(relation: String, subject: TermCode, place: Int = 2): String = of(relation, subject).let { if (it.size == 0) "" else lexical(it[0][place]) }

    fun truth(relation: String, subject: TermCode): TruthCoord? = of(relation, subject).let {
        if (it.size == 0) null else TruthCoord(lexical(it[0][2]).toFloat(), lexical(it[0][3]).toFloat())
    }

    /** The recalled tier atoms, in the order the tier module states them. */
    val doctrines: Series<Doctrine> = chase.terms.let { terms ->
        val out = SeriesBuffer<Doctrine>()
        val asserts = chase.relations[terms.name("asserts")]?.rows ?: return@let emptySeriesOf<Doctrine>()
        for (i in 0 until asserts.n) {
            val (_, d, proposition) = terms.elements(chase.facts[asserts[i]])!!
            val recalled = truth("memoryTruth", d) ?: continue
            val over = chase.facts(terms.name("overrides"), 2, d) α { lexical(terms.elements(it)!![1]) }
            val suppositions = chase.facts(terms.name("mirrors"), 2, d).view.map { terms.elements(it)!![1] }
            val printed = suppositions.flatMap { s -> _l["concords", "partialConcord"].flatMap { r -> chase.facts(terms.name(r), 2, s).view.map { terms.elements(it)!![1] } } }
            out += Doctrine(
                id = lexical(d), tier = first("doctrineTier", d).toInt(), work = first("fromWork", d), locator = first("locator", d), gloss = first("gloss", d),
                truth = truth("revisedTruth", d) ?: recalled,
                printed = printed.map(::lexical).toSeries(), families = of("inFamily", d) α { lexical(it[2]) },
                standing = when {
                    of("needsResettlement", d).size > 0 -> DoctrineStanding.RESETTLEMENT
                    over.size > 0 -> DoctrineStanding.OVERRIDDEN
                    of("defeater", d).size > 0 -> DoctrineStanding.DEFEATER
                    else -> DoctrineStanding.ESTABLISHES
                },
                overriddenBy = over, asserts = proposition,
            )
        }
        out.drain()
    }

    /**
     * What the doctrines that establish assert, as a chase over the same terms, not yet run: each rule under its doctrine's
     * name, open, so it reads a denial only where a document states one. A caller tells it what a document states.
     */
    fun law(): LogicChase = LogicChase(chase.terms).also { law ->
        val established = chase.relations[chase.terms.name("establishes")]?.rows ?: return@also
        for (i in 0 until established.n) {
            val (_, d, proposition) = chase.terms.elements(chase.facts[established[i]])!!
            law.read(chase.terms.elements(proposition)!![1], d, closed = false)
        }
    }
}
