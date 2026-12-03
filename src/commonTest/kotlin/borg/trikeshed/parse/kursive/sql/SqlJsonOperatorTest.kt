package borg.trikeshed.parse.kursive.sql

import borg.trikeshed.cursor.query.Catalog
import borg.trikeshed.cursor.query.CursorTable
import borg.trikeshed.cursor.query.PostgrestSurface
import borg.trikeshed.cursor.query.rowsCursor
import borg.trikeshed.parse.reify
import kotlin.test.Test
import kotlin.test.assertEquals

/** What `->` and `->>` answer for the members of a JSON document, by what PostgreSQL's documentation says for json: the text of a scalar is the text it was written with, and a repeated name answers its last value. */
class SqlJsonOperatorTest {
    private val surface = PostgrestSurface(Catalog(listOf({ listOf(
        CursorTable("t") { rowsCursor(listOf("id", "j"), listOf(mapOf("id" to 1L, "j" to """{"a":1,"a":2,"b":{"c":1,"c":2},"n":null}""")), mapOf("id" to "bigint", "j" to "text")) },
    ) })))

    private fun one(sql: String): Any? {
        val reply = surface.sql(sql)
        assertEquals(200, reply.status, "$sql: ${reply.body}")
        @Suppress("UNCHECKED_CAST")
        return (reify(reply.body) as List<Map<String, Any?>>).single().values.single()
    }

    @Test
    fun theTextOfANumberIsTheNumberAsItWasWritten() {
        assertEquals("1", one("""select '{"a":1}' ->> 'a'"""))
        assertEquals("-7", one("""select '{"a":-7}' ->> 'a'"""))
        assertEquals("1.50", one("""select '{"a":1.50}' ->> 'a'"""))
        assertEquals("1e2", one("""select '{"a":1e2}' ->> 'a'"""))
        assertEquals("12345678901234567890", one("""select '{"a":12345678901234567890}' ->> 'a'"""))
        assertEquals("20", one("""select '{"a":[10,20]}' -> 'a' ->> 1"""))
    }

    @Test
    fun theOtherScalarsAndTheContainersKeepTheirText() {
        assertEquals("x", one("""select '{"a":"x"}' ->> 'a'"""))
        assertEquals("say \"hi\"", one("""select '{"a":"say \"hi\""}' ->> 'a'"""))
        assertEquals("true", one("""select '{"a":true}' ->> 'a'"""))
        assertEquals(null, one("""select '{"a":null}' ->> 'a'"""))
        assertEquals("""{"b":1}""", one("""select '{"a":{"b":1}}' ->> 'a'"""))
        assertEquals("[1,2]", one("""select '{"a":[1,2]}' ->> 'a'"""))
    }

    @Test
    fun aRepeatedNameAnswersItsLastValue() {
        assertEquals("2", one("""select '{"a":1,"a":2}' ->> 'a'"""))
        assertEquals(2.0, one("""select '{"a":1,"a":2}' -> 'a'"""))
        assertEquals("2", one("select j ->> 'a' from t"))
        assertEquals("2", one("select j -> 'b' ->> 'c' from t"))
        assertEquals(null, one("select j ->> 'n' from t"))
        assertEquals("8", one("""select '{"a":{"b":9,"b":8}}' -> 'a' ->> 'b'"""))
    }
}
