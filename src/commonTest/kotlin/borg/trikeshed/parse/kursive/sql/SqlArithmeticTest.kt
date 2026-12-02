package borg.trikeshed.parse.kursive.sql

import borg.trikeshed.cursor.query.Catalog
import borg.trikeshed.cursor.query.PostgrestSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Integral SQL arithmetic stays a Long or is an error, as PostgreSQL's bigint is: it never wraps. */
class SqlArithmeticTest {
    @Test
    fun anIntegralResultOutsideALongIsAnError() {
        assertFailsWith<ArithmeticException> { SqlRuntime.add(Long.MAX_VALUE, 1) }
        assertFailsWith<ArithmeticException> { SqlRuntime.add(Long.MIN_VALUE, -1) }
        assertFailsWith<ArithmeticException> { SqlRuntime.sub(Long.MIN_VALUE, 1) }
        assertFailsWith<ArithmeticException> { SqlRuntime.sub(Long.MAX_VALUE, -1) }
        assertFailsWith<ArithmeticException> { SqlRuntime.mul(Long.MAX_VALUE, 2) }
        assertFailsWith<ArithmeticException> { SqlRuntime.mul(4611686018427387904L, 2) }
        assertFailsWith<ArithmeticException> { SqlRuntime.mul(3037000500L, 3037000500L) }
        assertFailsWith<ArithmeticException> { SqlRuntime.mul(Long.MIN_VALUE, -1) }
        assertFailsWith<ArithmeticException> { SqlRuntime.mul(-1, Long.MIN_VALUE) }
        assertFailsWith<ArithmeticException> { SqlRuntime.div(Long.MIN_VALUE, -1) }
    }

    @Test
    fun theSurfaceAnswersItWithPostgresqlsNumericValueOutOfRange() {
        val reply = PostgrestSurface(Catalog()).sql("select 9223372036854775807 + 1")
        assertEquals(400, reply.status)
        assertTrue("\"code\":\"22003\"" in reply.body && "bigint out of range" in reply.body, reply.body)
    }

    @Test
    fun aResultThatFitsIsExact() {
        assertEquals(Long.MAX_VALUE, SqlRuntime.add(Long.MAX_VALUE - 1, 1))
        assertEquals(Long.MIN_VALUE, SqlRuntime.add(Long.MIN_VALUE + 1, -1))
        assertEquals(Long.MIN_VALUE, SqlRuntime.sub(Long.MIN_VALUE + 1, 1))
        assertEquals(Long.MAX_VALUE, SqlRuntime.sub(-1, Long.MIN_VALUE))
        assertEquals(Long.MIN_VALUE, SqlRuntime.mul(Long.MIN_VALUE, 1))
        assertEquals(-4611686018427387904L, SqlRuntime.mul(2305843009213693952L, -2))
        assertEquals(3037000499L * 3037000499L, SqlRuntime.mul(3037000499L, 3037000499L))
        assertEquals(0L, SqlRuntime.mul(Long.MIN_VALUE, 0))
        assertEquals(0L, SqlRuntime.mod(Long.MIN_VALUE, -1))
        assertEquals(3L, SqlRuntime.add(1, 2))
        assertEquals(7.5, SqlRuntime.add(7, 0.5))
        assertEquals(null, SqlRuntime.add(null, 1))
    }
}
