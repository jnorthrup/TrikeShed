package borg.trikeshed.procedural

import borg.trikeshed.lib.*
import borg.trikeshed.narsese.LegalModule
import borg.trikeshed.narsese.LegalTiers
import borg.trikeshed.narsese.Modality
import java.io.File
import kotlin.test.*

/** The charter and today's enactments as a module beside the seven-tier corpus: the corpus's own axioms read it, and the daemon does not. */
class ProceduralCorpusTest {
    /** A work of the corpus and the rows filed under it. One the seed manifest already describes has no title here. */
    private class Work(val key: String, val title: String?, val date: String, val tier: Int, val holds: (Term) -> Boolean)

    private val works = _l[
        Work("bank-charter-1816", "An Act to incorporate the subscribers to the Bank of the United States, 3 Stat. 266", "1816", 4) { it.authority == Authority.CHARTER },
        Work("us-organic-corpus", null, "", 4) { it.authority == Authority.STATUTE && it.cite.startsWith(CONSTITUTION) },
        Work("us-enactments-2026", "Enactments of the United States and of the States, as read December 24, 2026", "2026", 1) { it.authority == Authority.STATUTE && !it.cite.startsWith(CONSTITUTION) }]

    private fun camel(name: String, upper: Boolean) = name.lowercase().split('_').joinToString("") { it.replaceFirstChar(Char::uppercase) }.let { if (upper) it else it.replaceFirstChar(Char::lowercase) }
    private fun quoted(text: String) = "'" + text.replace("'", "\\'") + "'"

    private val atoms: List<Join<String, Join<Work, Term>>> = works.flatMap { work ->
        val seen = HashMap<String, Int>()
        Terms.all.rows.toList().filter(work.holds).map { row ->
            val place = if (row.authority == Authority.CHARTER) "s" + row.cite.substringAfter("s. ").replace(" art. ", "-") else row.cite.substringBefore(",").lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
            val key = "${work.key}.$place.${row.subject.name.lowercase().replace('_', '-')}"
            val nth = seen.merge(key, 1, Int::plus)!!
            (if (nth == 1) key else "$key-$nth") j (work j row)
        }
    }

    fun module(): String = buildString {
        append("(cl-module \"https://trikeshed.local/legal-seven-tiers-procedural/v1\")\n(cl-imports \"https://trikeshed.local/legal-seven-tiers/v1\")\n\n")
        append("(cl-comment 'The bank charter of 1816 and the enactments of today that meet it: the Federal Reserve, the tax collector, the public debt and STRIPS, the Securities and Exchange Commission and EDGAR, and Pub. L. 119-21. A projection of borg.trikeshed.procedural.Terms, held equal to it by ProceduralCorpusTest: change the table, not this file. The gloss is the printed words. It stays out of tiers/, where LegalTiersWire applies every module to papers as law in force: the charter expired in 1836.')\n")
        for (work in works) if (work.title != null) append("\n(hasRole \"${work.key}\" primary) (title \"${work.key}\" ${quoted(work.title)}) (workDate \"${work.key}\" '${work.date}')\n")
        for ((id, atom) in atoms) {
            val (work, row) = atom
            val deontic = when (row.force!!) { Modality.MUST -> "burden"; Modality.MUST_NOT -> "embargo"; else -> "permit" }
            val given = listOfNotNull("(${camel(row.from.name, true)} x)", "(${camel(row.to.name, true)} y)", row.given?.let { "(${camel(it.name, false)} x y)" })
            append("\n(Doctrine \"$id\") (fromWork \"$id\" \"${work.key}\") (doctrineTier \"$id\" ${work.tier}) (locator \"$id\" ${quoted(row.cite)})\n(gloss \"$id\" ${quoted(row.quote)})\n")
            append("(asserts \"$id\" (that (forall (x y) (if (and ${given.joinToString(" ")}) ($deontic x y (that (${camel(row.subject.name, false)} x y)))))))\n")
            append("(printedTruth \"$id\" 0.85 0.6) (provenance \"$id\" printed)\n")
        }
    }

    @Test fun theCorpusFileIsTheTable() = assertEquals(module(), File(MODULE).readText())

    @Test fun theCorpusEstablishesEveryRowByItsOwnAxioms() {
        val corpus = File("docs/cgifclif")
        val files = _l["seed-manifest/manifest.clif", "tiers/seven-tiers.clif", MODULE.removePrefix("docs/cgifclif/")]
        val tiers = LegalTiers(files.size j { i: Int -> (files[i] j (ByteArraySeries(File(corpus, files[i]).readBytes()) as Series<Byte>)) as LegalModule })
        val chase = tiers.chase
        assertEquals(emptyList(), chase.unread.toIntArray().map(chase.terms::text))
        assertEquals(emptyList(), chase.unmet().toList().map { it.premises.map(chase.terms::text) })
        assertEquals(Terms.all.rows.toList().count { it.authority == Authority.CHARTER || it.authority == Authority.STATUTE }, atoms.map { it.a }.toSet().size)
        for ((id, _) in atoms) assertEquals(1, tiers.of("establishes", chase.terms.name(id)).size, id)
    }

    companion object {
        const val CONSTITUTION = "U.S. Const."
        const val MODULE = "docs/cgifclif/charter/procedural.clif"
    }
}
