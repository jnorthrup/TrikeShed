package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import borg.trikeshed.parse.confix.ConfixIndexK
import borg.trikeshed.parse.confix.LogicSyntax
import borg.trikeshed.parse.confix.facet
import borg.trikeshed.rdf.QuadStore
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The seven-tier legal corpus (docs/cgifclif/tiers) read through the product's own CLIF reader. */
class PrintedScanCorpusTest {
    private val tiers = File("docs/cgifclif/tiers")
    private val printedScans = tiers.listFiles()!!.filter { it.name.startsWith("printed-scan-") && it.extension == "clif" }.sortedBy { it.name }

    private fun module(file: File): Series<Byte> = ByteArraySeries(file.readBytes())

    private fun sentences(file: File): Series<String> =
        LogicSyntax.CLIF.index(module(file), QuadStore()).facet(ConfixIndexK.Sentences)

    @Test fun everyPrintedScanModuleReads() {
        assertEquals(10, printedScans.size)
        for (file in printedScans) sentences(file).size
    }

    @Test fun theTierModuleReadsAsSentencesNotOneFact() {
        val recalled = sentences(File(tiers, "seven-tiers.clif")).view.count { it.startsWith("(<memoryTruth> ") }
        assertEquals(376, recalled)
    }

    @Test fun theCorpusRecordsWhatTheGateSettles() {
        val adjudicated = PrintedScan.adjudicate(printedScans.size j { i: Int -> module(printedScans[i]) })
        assertEquals(
            adjudicated.view.filter { it.verdict is Verdict.Falsified }.map { it.supposition }.toSet(),
            adjudicated.view.filter { it.recorded == ScanRelation.FALSIFIED_BY }.map { it.supposition }.toSet(),
            "every supposition the gate falsifies is recorded falsifiedBy",
        )
        val revised = Regex("""^\(<revisedTruth> <([^>]*)> <([^>]*)> <([^>]*)>\)$""")
        assertEquals(
            adjudicated.view.mapNotNull { a -> (a.verdict as? Verdict.Revised)?.let { "${a.mirrored} ${it.truth.frequency} ${it.truth.confidence}" } }.toSet(),
            sentences(File(tiers, "settled.clif")).view.mapNotNull { s -> revised.find(s)?.destructured?.let { (id, f, c) -> "$id $f $c" } }.toSet(),
            "settled.clif holds the revision of every settled tier atom",
        )
    }

    @Test fun theGateSettlesTheCorpus() {
        val adjudicated = PrintedScan.adjudicate(printedScans.size j { i: Int -> module(printedScans[i]) })
        assertEquals(
            _s["s.maxim-is-rule", "s.equity-subordinate-to-law", "s.clean-hands-any-misconduct", "s.do-equity-justifies-partial-relief"],
            adjudicated.view.filter { it.verdict is Verdict.Falsified }.map { it.supposition }.toSet(),
        )
        val recalled = sentences(File(tiers, "seven-tiers.clif")).view.mapNotNull { Regex("""^\(<memoryTruth> <([^>]*)> """).find(it)?.groupValues?.get(1) }.toSet()
        val settled = adjudicated.view.filter { it.verdict is Verdict.Revised }.map { it.mirrored }
        assertEquals(0, settled.count { it == null || it !in recalled }, "every revision names a recalled tier atom of seven-tiers.clif")
    }
}
