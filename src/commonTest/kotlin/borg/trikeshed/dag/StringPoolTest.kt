package borg.trikeshed.dag

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class StringPoolTest {
    @Test
    fun aTextIsOneDenseCode() {
        val pool = StringPool()
        val job = pool.code("jobId")
        val reason = pool.code("reason")
        assertEquals(0, job)
        assertEquals(1, reason)
        assertEquals(job, pool.code("jobId"))
        assertEquals(2, pool.size)
    }

    @Test
    fun everyCodeReadsBackItsText() {
        val pool = StringPool()
        val texts = s_["lifecycle", "submitted", "closed", "", "a partition id"]
        for (text in texts.view) pool.code(text)
        for (code in 0 until pool.size) assertEquals(texts[code], pool.text(code))
    }

    @Test
    fun distinctTextsStayDistinct() {
        val pool = StringPool()
        assertNotEquals(pool.code("jobId"), pool.code("jobid"))
        assertNotEquals(pool.code(""), pool.code(" "))
        assertTrue(pool.size == 4)
    }
}
