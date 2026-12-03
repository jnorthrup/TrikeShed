package borg.trikeshed.job

import borg.trikeshed.parse.confix.Syntax
import borg.trikeshed.parse.confix.confixDoc
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A state command's `expectedRevision` is "an exact nonnegative Long" (its refusal says so), and a revision that is not one is refused. Read from CBOR
 * it is a number the decoder hands over as a Long or as a Double, and on Kotlin/JS a Double is also an `is Int`: the branch for an Int cut it, so
 * a revision of 0.5 was the revision 0, NaN was 0 and 1e300 was Long.MAX_VALUE.
 */
class JobStateRevisionTest {
    private val stateCid = ContentId.of(byteArrayOf(1)).value

    private fun command(revision: Any?): JobCommand.State = JobFrame(confixDoc(CanonicalCbor.encodeMap(mapOf<String, Any?>(
        "operation" to "state", "jobId" to "a", "idempotencyKey" to "k", "stateCid" to stateCid, "priorStateCid" to null, "expectedRevision" to revision,
    )), Syntax.CBOR)).stateCommand()

    private fun revisionOf(revision: Any?): Long? = try { command(revision).expectedRevision } catch (e: IllegalArgumentException) { null }

    @Test
    fun aRevisionThatIsNotAWholeNumberIsRefusedNotCutToOne() {
        for (x in listOf(0.5, -0.5, 1.5, 0.1, 0.999, 4294967296.5, 1e300, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1.0, -1e10))
            assertEquals(null, revisionOf(x), "$x")
    }

    @Test
    fun aRevisionThatIsAWholeNumberIsRead() {
        assertEquals(0L, revisionOf(0))
        assertEquals(5L, revisionOf(5))
        assertEquals(2L, revisionOf(2.0))
        assertEquals(0L, revisionOf(0.0))
        assertEquals(10_000_000_000L, revisionOf(1e10))
        assertEquals(4294967296L, revisionOf(4294967296.0))
        assertEquals(1L shl 40, revisionOf(1L shl 40))
        assertEquals(Long.MAX_VALUE, revisionOf(Long.MAX_VALUE))
    }

    @Test
    fun theRestOfTheCommandIsReadAsItWas() {
        val read = command(7)
        assertEquals(JobId.of("a"), read.jobId)
        assertEquals("k", read.idempotencyKey)
        assertEquals(stateCid, read.stateCid)
        assertEquals(null, read.priorStateCid)
        assertEquals(7L, read.expectedRevision)
    }
}
