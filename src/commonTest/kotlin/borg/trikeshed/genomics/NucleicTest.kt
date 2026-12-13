package borg.trikeshed.genomics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
        assertEquals("seq1", records[0].id)
        assertEquals("the first one", records[0].description)
        assertEquals("ACGTACGT", records[0].sequence)
        assertEquals(8, records[0].length)
        assertEquals("seq2", records[1].id)
        assertEquals("", records[1].description)
    }

    @Test
    fun fastaDropsWhitespaceAndIgnoresTextBeforeTheFirstHeader() {
        val records = "not a record\n>a\nAC GT\n".fasta()
        assertEquals(1, records.size)
        assertEquals("ACGT", records[0].sequence)
        assertEquals(emptyList(), "".fasta())
    }

    @Test
    fun gcIsTheFractionOfGuanineAndCytosine() {
        assertEquals(0.5, FastaRecord("a", "", "ACGT").gc)
        assertEquals(1.0, FastaRecord("a", "", "ggcc").gc)
        assertEquals(0.0, FastaRecord("a", "", "ATAT").gc)
        assertEquals(0.0, FastaRecord("a", "", "").gc)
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
        assertEquals("r1", records[0].id)
        assertEquals("ACGT", records[0].sequence)
        assertEquals("IIII", records[0].quality)
        assertTrue(records[0].wellFormed)
        assertEquals("r2", records[1].id)
    }

    @Test
    fun fastqMarksAMismatchedQuality() {
        val record = "@r\nACGT\n+\nII".fastq().single()
        assertEquals("II", record.quality)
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
