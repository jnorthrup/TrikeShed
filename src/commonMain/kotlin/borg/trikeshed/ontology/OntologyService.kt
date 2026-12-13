package borg.trikeshed.ontology

import borg.trikeshed.kif.KifExpr
import borg.trikeshed.lib.toSeries
import borg.trikeshed.lib.view
import narchy.spacegraph.Disc

/**
 * The ontological service layer: one contract for asking an ontology about itself, so the same
 * question has the same answer in TrikeShed (this Kotlin side, over [SumoHyperarchy]) and in mlnix
 * (the kif dialect's theories, queried through mlnix-kif --query).
 *
 * A class is an Int handle; -1 is a term the ontology does not hold. Paths are root first.
 * [home] is the stationary homing of the Graal: a function of the ontology and the path only, never
 * of what else is loaded, of order, zoom or time.
 */
interface OntologyService {
    /** The ontology's name, as a query names it. */
    val name: String
    /** How many classes it holds. */
    val size: Int

    /** The handle of [term], or -1 when it holds no such class. */
    fun classify(term: String): Int

    /** The class's term name; [c] must be held. */
    fun name(c: Int): String

    /** Direct parents, in the order the corpus declares them. */
    fun parents(c: Int): IntArray

    /** Direct children, in name order. */
    fun children(c: Int): IntArray

    /** Every class reachable upward from [c], [c] itself excluded, cycle-safe. */
    fun ancestors(c: Int): Set<Int>

    /** Every class reachable downward from [c], [c] itself excluded, cycle-safe. */
    fun descendants(c: Int): Set<Int>

    /** The canonical path of [c], root first. */
    fun path(c: Int): List<String>

    /** The home of the last class of [path] on the ground; the empty path is the untyped room. */
    fun home(path: List<String>): Disc
}

/**
 * [OntologyService] over a [SumoHyperarchy]: navigation is the hyperarchy's, and the closure
 * queries walk its edges with a visited set so a cyclic corpus terminates.
 */
class SumoOntologyService(val hyperarchy: SumoHyperarchy) : OntologyService {
    companion object {
        /** The service over a SUO-KIF corpus: its taxonomy projected, then the hyperarchy over its classes. */
        fun of(kif: String): SumoOntologyService =
            SumoOntologyService(SumoHyperarchy.of(SumoClassifier.taxonomy(KifExpr.parseAll(kif))))
    }

    override val name: String get() = "sumo"
    override val size: Int get() = hyperarchy.size

    override fun classify(term: String): Int = hyperarchy.index(term)

    override fun name(c: Int): String {
        require(c in 0 until size) { "no class $c in $name" }
        return hyperarchy.names[c]
    }

    override fun parents(c: Int): IntArray = hyperarchy.parents[c]

    override fun children(c: Int): IntArray = hyperarchy.children[c]

    override fun ancestors(c: Int): Set<Int> = closure(c) { hyperarchy.parents[it] }

    override fun descendants(c: Int): Set<Int> = closure(c) { hyperarchy.children[it] }

    override fun path(c: Int): List<String> = hyperarchy.path(c).view.toList().map { hyperarchy.names[it] }

    override fun home(path: List<String>): Disc = hyperarchy.home(path.toSeries())

    private fun closure(c: Int, next: (Int) -> IntArray): Set<Int> {
        val seen = LinkedHashSet<Int>()
        val queue = ArrayDeque(next(c).toList())
        while (queue.isNotEmpty()) {
            val at = queue.removeFirst()
            if (!seen.add(at)) continue
            queue.addAll(next(at).toList())
        }
        seen.remove(c)
        return seen
    }
}
