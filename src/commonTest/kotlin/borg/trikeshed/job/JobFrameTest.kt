package borg.trikeshed.job

import borg.trikeshed.parse.confix.confixDoc
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A [JobFrame] reads a request off its JSON document: a Submit frame names its dependencies as an array of job ids, and the reducer takes them as a command's. */
class JobFrameTest {
    private fun frame(json: String) = JobFrame(confixDoc(json))
    private fun id(name: String) = JobId.of(name)

    @Test
    fun aFrameNamesItsDependenciesAsAnArrayOfJobIds() {
        assertEquals(listOf(id("b"), id("c")), frame("""{"operation":"submit","jobId":"a","dependencies":["b","c"]}""").dependencies)
        assertEquals(listOf(id("b")), frame("""{"dependencies": [ "b" ] }""").dependencies)
        assertEquals(listOf(id("b"), id("c")), frame("""{"dependencies":["b","c","b"]}""").dependencies.distinct())
        assertEquals(emptyList(), frame("""{"dependencies":[]}""").dependencies)
        assertEquals(emptyList(), frame("""{"operation":"submit","jobId":"a"}""").dependencies)
        assertEquals(emptyList(), frame("""{"dependencies":null}""").dependencies)
    }

    @Test
    fun onlyAStringIsAJobId() {
        assertEquals(listOf(id("b")), frame("""{"dependencies":[1,{"x":2},null,"b",true,[]]}""").dependencies)
        assertEquals(emptyList(), frame("""{"dependencies":["",""]}""").dependencies)
    }

    @Test
    fun theTextFormThatReadBeforeStillReads() {
        assertEquals(listOf(id("b"), id("c")), frame("""{"dependencies":"[b, c]"}""").dependencies)
    }

    @Test
    fun aSubmitFrameIsReducedWithItsDependencies() {
        val r = JobReducer()
        val submitted = r.reduce(frame("""{"operation":"submit","jobId":"a","idempotencyKey":"k1","dependencies":["b","c"]}"""))
        assertTrue(submitted.accepted)
        assertEquals(listOf(id("b"), id("c")), submitted.snapshot!!.dependencies)
        assertEquals("submitted", submitted.snapshot!!.lifecycle, "its dependencies are not closed")

        // a dependency that has failed blocks the job, as the README states for a submit
        r.reduce(JobCommand.Submit(id("d"), "kd1"))
        r.reduce(JobCommand.Start(id("d"), "kd2", expectedRevision = 1))
        r.reduce(JobCommand.Fail(id("d"), "kd3", expectedRevision = 2, reason = "boom"))
        val blocked = r.reduce(frame("""{"operation":"submit","jobId":"e","idempotencyKey":"k2","dependencies":["d"]}"""))
        assertTrue(blocked.accepted)
        assertEquals("blocked", blocked.snapshot!!.lifecycle)
    }
}
