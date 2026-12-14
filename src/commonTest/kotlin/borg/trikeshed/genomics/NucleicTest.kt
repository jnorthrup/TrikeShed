package borg.trikeshed.genomics

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The series text of a record field, at the stdlib boundary. */
fun Chars.string(): String = CharSeries(this).asString()

/** FASTA, FASTQ and the reverse complement. */
class NucleicTest {
    @Test
    fun fastaRecordsKeepIdDescriptionAndSequence() {
        val records = """
            >seq1 the first one
            ACGT
            ACGT
            >seq2
            GGCC
        """.trimIndent().fasta()
        assertEquals(2, records.size)
        assertEquals("seq1", records[0].id.string())
        assertEquals("the first one", records[0].description.string())
        assertEquals("ACGTACGT", records[0].sequence.string())
        assertEquals(8, records[0].length)
        assertEquals("seq2", records[1].id.string())
        assertEquals("", records[1].description.string())
    }

    @Test
    fun fastaDropsWhitespaceAndIgnoresTextBeforeTheFirstHeader() {
        val records = "not a record\n>a\nAC GT\n".fasta()
        assertEquals(1, records.size)
        assertEquals("ACGT", records[0].sequence.string())
        assertEquals(0, "".fasta().size)
    }

    @Test
    fun gcIsTheFractionOfGuanineAndCytosine() {
        assertEquals(0.5, FastaRecord("a".toSeries(), emptySeries(), "ACGT".toSeries()).gc)
        assertEquals(1.0, FastaRecord("a".toSeries(), emptySeries(), "ggcc".toSeries()).gc)
        assertEquals(0.0, FastaRecord("a".toSeries(), emptySeries(), "ATAT".toSeries()).gc)
        assertEquals(0.0, FastaRecord("a".toSeries(), emptySeries(), emptySeries()).gc)
    }

    @Test
    fun fastqRecordsAreFourLines() {
        val records = """
            @r1 a read
            ACGT
            +
            IIII
            @r2
            GG
            +
            !!
        """.trimIndent().fastq()
        assertEquals(2, records.size)
        assertEquals("r1", records[0].id.string())
        assertEquals("ACGT", records[0].sequence.string())
        assertEquals("IIII", records[0].quality.string())
        assertTrue(records[0].wellFormed)
        assertEquals("r2", records[1].id.string())
    }

    @Test
    fun fastqMarksAMismatchedQuality() {
        val record = "@r\nACGT\n+\nII".fastq()[0]
        assertEquals("II", record.quality.string())
        assertFalse(record.wellFormed)
    }

    @Test
    fun reverseComplementPairsTheCodes() {
        assertEquals("ACGT", "ACGT".reverseComplement())
        assertEquals("TTAC", "GTAA".reverseComplement())
        assertEquals("NN", "NN".reverseComplement())
        assertEquals("RY", "RY".reverseComplement())
    }
}
