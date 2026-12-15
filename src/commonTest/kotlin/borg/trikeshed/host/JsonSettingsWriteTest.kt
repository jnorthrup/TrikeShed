package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals

class JsonSettingsWriteTest {
    @Test
    fun whatWasReadIsWrittenBack() {
        val text = """{"model": {"name": "a", "port": 8082}, "list": [1, 2], "flag": true, "empty": {}, "s": "he said \"hi\"\n"}"""
        val read = JsonSettings.parse(text)
        assertEquals(read, JsonSettings.parse(JsonSettings.write(read)))
    }

    @Test
    fun dottedKeysNestAgain() {
        assertEquals("""{"a": {"b": "x"}}""", JsonSettings.write(mapOf("a.b" to "x")))
    }

    @Test
    fun aStringIsQuotedAndAJsonValueIsRaw() {
        assertEquals(
            """{"n": 1, "t": true, "s": "1x"}""",
            JsonSettings.write(mapOf("n" to "1", "t" to "true", "s" to "1x")),
        )
    }

    @Test
    fun aQuoteIsEscaped() {
        assertEquals("""{"s": "a\"b"}""", JsonSettings.write(mapOf("s" to "a\"b")))
        assertEquals("a\"b", JsonSettings.parse(JsonSettings.write(mapOf("s" to "a\"b")))["s"])
    }
}
