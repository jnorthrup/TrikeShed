package borg.trikeshed.narsese

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*
import borg.trikeshed.parse.confix.ConfixIndexK
import borg.trikeshed.parse.confix.LogicChase
import borg.trikeshed.parse.confix.LogicSyntax
import borg.trikeshed.parse.confix.TermCode
import borg.trikeshed.parse.confix.facet

/** A tier of the seed manifest: 7 the highest, eternal and divine law; 1 the lowest, positive municipal law. */
typealias DoctrineTier = Int

/** A module of the corpus: the name it is filed under, and its CLIF text. */
typealias LegalModule = Join<String, Series<Byte>>

/** What a doctrine atom does with what it asserts, as the corpus's own axioms conclude it: only [ESTABLISHES] makes a rule of it. */
enum class DoctrineStanding { ESTABLISHES, DEFEATER, OVERRIDDEN, RESETTLEMENT }

/**
 * One atom of the seven tiers that asserts something, as the corpus settles it: what it says and where, its truth (that of its own
 * print, or as recalled and then revised where a printed atom met it), the [printed] atoms that truth rests on, the families it
 * shares with the same doctrine of other tiers, and what it [asserts], a term of [LegalTiers.chase].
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
 * conclusion of the corpus with its derivation in [chase], never a judgment made here. The [lexicon] says how a document's
 * clauses come to the doctrines' own predicates; it is no part of the corpus's settling and is read into the [law] alone. So is
 * the [root], which says how the words of duty stand to each other.
 */
class LegalTiers(modules: Series<LegalModule>, val lexicon: Series<LegalModule> = emptySeriesOf(), val root: Series<LegalModule> = emptySeriesOf()) {
    val chase: LogicChase = LogicChase()

    init {
        for (module in modules.view) read(module, chase, closed = true)
        chase.run()
    }

    /** Every sentence of [module], filed under its name in [into], which shares this corpus's terms. */
    fun read(module: LegalModule, into: LogicChase, closed: Boolean) {
        for (sentence in LogicSyntax.CLIF.index(module.b, chase.terms.store).facet(ConfixIndexK.Sentences).view)
            into.read(chase.terms.read(sentence), chase.terms.name(module.a), closed)
    }

    /** The facts of [relation] about [subject], each as its list. */
    fun of(relation: String, subject: TermCode): Series<IntArray> {
        val terms = chase.terms
        return chase.facts(terms.name(relation), 1, subject) α { terms.elements(it)!! }
    }

    fun first(relation: String, subject: TermCode, place: Int = 2): String = of(relation, subject).let { if (it.size == 0) "" else chase.terms.lexical(it[0][place]) }

    fun truth(relation: String, subject: TermCode): TruthCoord? = of(relation, subject).let {
        if (it.size == 0) null else TruthCoord(chase.terms.lexical(it[0][2]).toFloat(), chase.terms.lexical(it[0][3]).toFloat())
    }

    /** The atoms that assert something and have a truth, in the order the modules state them. */
    val doctrines: Series<Doctrine> = chase.terms.let { terms ->
        val out = SeriesBuffer<Doctrine>()
        val asserts = chase.relations[terms.name("asserts")]?.rows ?: return@let emptySeriesOf<Doctrine>()
        for (i in 0 until asserts.n) {
            val (_, d, proposition) = terms.elements(chase.facts[asserts[i]])!!
            val print = truth("printedTruth", d)
            val stated = print ?: truth("memoryTruth", d) ?: continue
            val over = chase.facts(terms.name("overrides"), 2, d) α { terms.lexical(terms.elements(it)!![1]) }
            val suppositions = chase.facts(terms.name("mirrors"), 2, d).view.map { terms.elements(it)!![1] }
            val printed = suppositions.flatMap { s -> _l["concords", "partialConcord"].flatMap { r -> chase.facts(terms.name(r), 2, s).view.map { terms.elements(it)!![1] } } }
            out += Doctrine(
                id = terms.lexical(d), tier = first("doctrineTier", d).toInt(), work = first("fromWork", d), locator = first("locator", d), gloss = first("gloss", d),
                truth = truth("revisedTruth", d) ?: stated,
                printed = (if (print == null) printed else _l[d] + printed).map(terms::lexical).toSeries(), families = of("inFamily", d) α { terms.lexical(it[2]) },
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
     * What the doctrines that establish assert, with the [lexicon] and the [root], as a chase over the same terms, not yet run. A
     * doctrine's rule goes by the doctrine's name and is open, as the root is: it reads a denial only where a document states one. The lexicon's are
     * closed: a parse is whole, so an object it does not show is not there. A caller tells it what a document states.
     */
    fun law(): LogicChase = LogicChase(chase.terms).also { law ->
        for (module in lexicon.view) read(module, law, closed = true)
        for (module in root.view) read(module, law, closed = false)
        val established = chase.relations[chase.terms.name("establishes")]?.rows ?: return@also
        for (i in 0 until established.n) {
            val (_, d, proposition) = chase.terms.elements(chase.facts[established[i]])!!
            law.read(chase.terms.elements(proposition)!![1], d, closed = false)
        }
    }
}
