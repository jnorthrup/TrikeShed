package borg.trikeshed.parse.confix

import borg.trikeshed.lib.*
import borg.trikeshed.rdf.QuadStore
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The constructive-trust legal crate, read by the CLIF/CGIF pipeline: the doctrine axioms and the
 * corpus index scan to sentences, and every source the index names is a sentence.
 *
 * The crate is ~/work/legal-corpus/constructive-trust (imported from the src-coinbase curation);
 * without it beside this checkout the test has nothing to read and says so.
 */
class ClifCorpusTest {
    private val root = File("/Users/jim/work/legal-corpus/constructive-trust/clif")

    private fun src(text: String): Series<Byte> = ByteArraySeries(text.encodeToByteArray())

    private fun sentences(syntax: LogicSyntax, text: String): List<String> =
        syntax.index(src(text), QuadStore()).facet(ConfixIndexK.Sentences).view.toList()

    @Test
    fun theDoctrineAxiomsScanAsSentences() {
        val file = File(root, "doctrine.clif")
        if (!file.exists()) return
        val all = sentences(LogicSyntax.CLIF, file.readText())
        assertTrue(all.size >= 5, "the axioms are sentences: ${all.size}")
        assertTrue(all.any { it.contains("InvoluntaryTrustee") })
        assertTrue(all.any { it.contains("ConstructiveTrust") })
    }

    @Test
    fun theCgifTwinScans() {
        val file = File(root, "doctrine.cgif")
        if (!file.exists()) return
        val all = sentences(LogicSyntax.CGIF, file.readText())
        assertTrue(all.isNotEmpty(), "the CGIF concepts scan")
    }

    @Test
    fun everySourceInTheIndexIsOneSentence() {
        val file = File(root, "index.clif")
        if (!file.exists()) return
        val text = file.readText()
        val sources = text.lineSequence().count { it.startsWith("(Source ") }
        val all = sentences(LogicSyntax.CLIF, text)
        assertTrue(sources > 100, "the corpus is indexed: $sources sources")
        val extras = all.filterNot { it.contains("<Source>") || it.contains("<Corpus>") || it.contains("<Crated>") }
        assertEquals(emptyList(), extras, "every sentence is a Source, Corpus or Crated atom")
        assertEquals(sources + 2, all.size, "one sentence a Source, plus Corpus and Crated")
        assertTrue(all.any { it.contains("pomeroy-v3-1905") })
    }
}
