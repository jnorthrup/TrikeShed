package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import borg.trikeshed.parse.confix.ConfixIndexK
import borg.trikeshed.parse.confix.LogicSyntax
import borg.trikeshed.parse.confix.facet
import borg.trikeshed.rdf.QuadStore

/**
 * A printed-scan relation as the corpus spells it: [head] is the CLIF predicate, [printedFirst] says which argument is
 * the printed atom (the other is the supposition it tests), and [gate] is the relation [SourceAuthority] adjudicates.
 * A partial concord settles as a concord does: the corpus records that the printed text states part of the supposition,
 * and the gate weighs the pair at the printed atom's own truth. A relation row names its two atoms and may carry a note after them.
 */
enum class ScanRelation(val head: String, val printedFirst: Boolean, val gate: PremiseRelation) {
    CONCORDS("concords", true, PremiseRelation.CONCORDS),
    PARTIAL_CONCORD("partialConcord", true, PremiseRelation.CONCORDS),
    CONTRADICTS("contradicts", true, PremiseRelation.CONTRADICTS),
    FALSIFIED_BY("falsifiedBy", false, PremiseRelation.CONTRADICTS),
    OCCLUDES("occludes", false, PremiseRelation.OCCLUDES),
    OMISSION("omission", false, PremiseRelation.OMISSION),
}

/** One tested pair: [supposition] met [printed] under [recorded]; [mirrored] is the recalled tier atom a revision settles. */
data class Adjudication(
    val supposition: String,
    val printed: String,
    val recorded: ScanRelation,
    val verdict: Verdict,
    val mirrored: String?,
)

/** The printed-scan modules of docs/cgifclif/tiers, read by [LogicSyntax.CLIF] and tested by [SourceAuthority]. */
object PrintedScan {

    /**
     * Test every pair the [modules] record. A pair whose side has no truth value refuses the import, and so does a
     * truth value stated twice and a recorded `falsifiedBy` the gate does not uphold; a `contradicts` the gate rules [Verdict.Falsified] is the
     * falsification the corpus axioms then apply (`not eternal`, `needsResettlement`).
     */
    fun adjudicate(modules: Series<Series<Byte>>): Series<Adjudication> {
        val printed = HashMap<String, TruthCoord>()
        val recalled = HashMap<String, TruthCoord>()
        val mirrors = HashMap<String, String>()
        val pairs = mutableListOf<Join<ScanRelation, Twin<String>>>()
        for (module in modules.view) {
            val bytes = (module as? ByteArraySeries)?.bytes ?: ByteArray(module.size) { module[it] }
            val index = LogicSyntax.CLIF.index(module, QuadStore())
            val spans = index.facet(ConfixIndexK.Spans)
            val children = index.facet(ConfixIndexK.DirectChildren)
            fun text(row: Int): String = bytes.decodeToString(spans[row].a, spans[row].b + 1)
            fun name(row: Int): String? = text(row).takeIf { it.length > 1 && it.startsWith('"') }?.drop(1)?.dropLast(1)
            fun truth(row: Series<Int>): Join<String, TruthCoord>? {
                if (row.size != 4) return null
                val id = name(row[1]) ?: return null
                val frequency = text(row[2]).toFloatOrNull() ?: return null
                val confidence = text(row[3]).toFloatOrNull() ?: return null
                return id j TruthCoord(frequency, confidence)
            }
            for (atom in index.facet(ConfixIndexK.Atoms).view) {
                val row = children(atom)
                val head = text(row[0])
                when (head) {
                    "printedTruth" -> truth(row)?.let { (id, t) -> require(printed.put(id, t) == null) { "printedTruth $id is stated twice" } }
                    "memoryTruth" -> truth(row)?.let { (id, t) -> require(recalled.put(id, t) == null) { "memoryTruth $id is stated twice" } }
                    else -> {
                        val first = if (row.size >= 3) name(row[1]) else null
                        val second = if (row.size >= 3) name(row[2]) else null
                        if (first != null && second != null) {
                            if (head == "mirrors") mirrors[first] = second
                            else ScanRelation.entries.firstOrNull { it.head == head }?.let { pairs.add(it j (first j second)) }
                        }
                    }
                }
            }
        }
        return pairs.map { (recorded, ids) ->
            val (first, second) = ids
            val (printedId, suppositionId) = if (recorded.printedFirst) first j second else second j first
            val source = requireNotNull(printed[printedId]) { "${recorded.head}: $printedId has no printedTruth" }
            val recall = requireNotNull(recalled[suppositionId]) { "${recorded.head}: $suppositionId has no memoryTruth" }
            val verdict = SourceAuthority.adjudicate(SourceAuthority.premise(recall.frequency, recall.confidence), source, recorded.gate)
            require(recorded != ScanRelation.FALSIFIED_BY || verdict is Verdict.Falsified) {
                "falsifiedBy $suppositionId by $printedId is recorded, the gate rules $verdict"
            }
            Adjudication(suppositionId, printedId, recorded, verdict, mirrors[suppositionId].takeIf { verdict is Verdict.Revised })
        }.toSeries()
    }
}
