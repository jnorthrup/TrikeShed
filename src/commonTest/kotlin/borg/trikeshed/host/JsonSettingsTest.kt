package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class JsonSettingsTest {
    @Test
    fun flatValuesStayText() {
        assertEquals(
            mapOf("name" to "host", "port" to "8082", "secure" to "true", "none" to "null"),
            JsonSettings.parse("""{ "name": "host", "port": 8082, "secure": true, "none": null }"""),
        )
    }

    @Test
    fun nestedObjectsAreDottedKeys() {
        assertEquals(
            mapOf("model.name" to "q4", "model.limit" to "10", "top" to "1"),
            JsonSettings.parse("""{"model": {"name": "q4", "limit": 10}, "top": 1}"""),
        )
    }

    @Test
    fun anArrayIsKeptRaw() {
        assertEquals(
            mapOf("tags" to """[ "a", { "b": 1 } ]"""),
            JsonSettings.parse("""{"tags": [ "a", { "b": 1 } ]}"""),
        )
    }

    @Test
    fun aStringIsUnescaped() {
        assertEquals(mapOf("s" to "a\"b\\c\nd\t\u00e9"), JsonSettings.parse("""{"s": "a\"b\\c\nd\t\u00e9"}"""))
    }

    @Test
    fun anEmptyObjectIsRaw() {
        assertEquals(mapOf("a" to "{}"), JsonSettings.parse("""{"a": {}}"""))
    }

    @Test
    fun malformedJsonSaysWhyAndWhere() {
        for (bad in listOf("{", "{\"a\"}", "{\"a\": }", "{\"a\": 1} x", "{\"a\": wat}", "[1]")) {
            val e = assertFailsWith<IllegalArgumentException>(bad) { JsonSettings.parse(bad) }
            assertEquals(true, e.message.orEmpty().contains("at "), e.message)
        }
    }
}
