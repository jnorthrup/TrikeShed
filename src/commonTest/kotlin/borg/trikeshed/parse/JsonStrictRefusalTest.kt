package borg.trikeshed.parse

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * [reifyStrict] refuses what is not exactly one JSON value, and refuses it as one kind of failure: an [IllegalArgumentException]. Its callers
 * take model output, stored rows and request bodies, and catch that one type; a text that ends where a value should begin, inside a string or
 * inside an escape threw an [IllegalStateException] instead, which none of those `catch` blocks held, so an empty tool-call argument
 * string, a reply cut off at the token limit or a raw newline in a string left them as a crash.
 */
class JsonStrictRefusalTest {
    private val documents = listOf(
        """{"a": 1, "b": [true, false, null], "c": {"d": "e"}}""",
        """["x\"y", "a\\b", "\u00e9\n\t", ""]""",
        """{"s": "text with }{ braces and \" quotes", "n": -12.5e+3, "z": 0}""",
        """  [ { } , [ ] , "" ]  """,
        "\"just a string\"",
        "-0.5E-7",
    )

    @Test fun noPrefixOfADocumentFailsAsAnythingButAnIllegalArgument() {
        for (document in documents) for (cut in 0..document.length) {
            val prefix = document.substring(0, cut)
            val refusal = runCatching { reifyStrict(prefix) }.exceptionOrNull() ?: continue
            assertTrue(refusal is IllegalArgumentException, "the text <${prefix.replace("\n", "\\n")}> failed as ${refusal::class.simpleName}: ${refusal.message}")
        }
    }

    @Test fun whatEndsWhereAValueShouldBeginOrInsideAStringIsAnIllegalArgument() {
        for (text in listOf("", " ", "\n", "}", "]", ",", ":", "{\"k\": }", "{\"k\":", "[1,", "\"abc", "\"abc\\", "\"abc\\u00", "\"a\nb\"", "\"a\tb\"", "{\"k\": \"v\u0001\"}")) {
            assertFailsWith<IllegalArgumentException>("the text <${text.replace("\n", "\\n")}>") { reifyStrict(text) }
        }
    }

    @Test fun aValueTheGrammarHoldsIsStillRead() {
        for (document in documents) reifyStrict(document)
    }
}
