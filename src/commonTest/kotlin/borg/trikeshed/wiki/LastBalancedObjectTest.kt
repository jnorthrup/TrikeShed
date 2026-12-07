package borg.trikeshed.wiki

import borg.trikeshed.parse.reifyStrict
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * [WikiNodes.lastBalancedObject] reads the object a model ends its reply with: of the braces in the reply, the last pair that holds,
 * strictly, one JSON object. A reply is prose around code, and code holds braces in strings, so a pair is found with the quotes counted
 * and what is inside it is taken as JSON only if it is JSON; before, a brace in a string ended the object, and a pair of braces that was
 * not JSON at all (`{oops}`, `{a=1}`) was read as an empty one.
 */
class LastBalancedObjectTest {
    private fun answer(text: String): Map<String, Any?>? = WikiNodes.lastBalancedObject(text)

    @Test fun proseAroundAnObjectIsLeftOutOfIt() {
        assertEquals(mapOf("script" to "go()"), answer("Here you go:\n{\"script\": \"go()\"}\nDone."))
        assertEquals(mapOf("a" to 1.0), answer("{\"a\": 1}"))
        assertEquals(emptyMap(), answer("an empty one: {}"))
    }

    @Test fun aBraceInAStringIsDataAndNeverTheEndOfTheObject() {
        for (value in listOf("a } b", "a { b", "}", "{", "if (x) { y(); }", "say \"}\" now", "back\\slash", "a\\", "\\\"}", "{\"nested\": \"text\"}")) {
            val json = "{\"s\": ${quote(value)}}"
            assertEquals(mapOf("s" to value), answer("before $json after"), "the object $json")
            assertEquals(mapOf("s" to value), answer(json), "the object $json alone")
        }
    }

    @Test fun theLastObjectWinsAndAnEarlierOneIsNotReadInsteadOfIt() {
        assertEquals(mapOf("b" to 2.0), answer("{\"a\": 1} and then {\"b\": 2}"))
        assertEquals(mapOf("a" to 1.0), answer("{\"a\": 1} and then {oops}"))
        assertEquals(mapOf("outer" to mapOf("inner" to 1.0)), answer("{\"outer\": {\"inner\": 1}}"))
        assertEquals(mapOf("inner" to 1.0), answer("{\"outer\": {\"inner\": 1}, trailing garbage"))
    }

    @Test fun bracesThatAreNotAJsonObjectAreNotAnObject() {
        for (text in listOf("", "no braces", "{oops}", "{a=1}", "{'k': 'v'}", "{\"k\" 1}", "{\"k\": }", "{\"k\": 1,}", "{,}", "}{", "a lone } brace", "an open { brace", "[1, 2]", "see {n}", "say \"}\" now")) {
            assertNull(answer(text), "no object in <$text>")
        }
    }

    /** Of every substring that begins with `{`, ends with `}` and is, strictly, one JSON object, the one that ends last. */
    private fun oracle(text: String): Map<*, *>? {
        for (end in text.length - 1 downTo 0) {
            if (text[end] != '}') continue
            for (start in 0..end) {
                if (text[start] != '{') continue
                val parsed = runCatching { reifyStrict(text.substring(start, end + 1)) }.getOrNull()
                if (parsed is Map<*, *>) return parsed
            }
        }
        return null
    }

    @Test fun anyMixOfProseAndObjectsAnswersWhatTheBruteForceOfEverySubstringAnswers() {
        val random = Random(20261202)
        val prose = listOf("The answer is", "Here you go:", "Done.", "See {n}", "and then {x, y}", "set {a: 1} aside", "use {'k': 'v'} here", "a lone } brace", "an open { brace",
            "x = {}", "{oops}", "{a=1}", "{\"k\" 1}", "{\"k\": }", "{\"k\": 1,}", "{,}", "[1, 2, 3]", "text\nover lines", "}{", "{{}}", "say \"hi", "it's", "a \\ b")
        val objects = listOf("{\"script\": \"go()\"}", "{\"a\": 1}", "{\"a\": {\"b\": [1, 2, {\"c\": null}]}}", "{\"s\": \"a } b\"}", "{\"s\": \"a { b\"}", "{\"s\": \"}\"}", "{\"s\": \"{\"}",
            "{\"s\": \"say \\\"}\\\" now\"}", "{\"s\": \"a\\\\\"}", "{\"s\": \"if (x) { y(); }\"}", "{\"s\": \"function(){ return \\\"}\\\"; }\"}", "{}", "{\"k\": \"v\", \"n\": 2.5, \"t\": true}",
            "{\"act\": \"say\", \"text\": \"{braces} in text\"}", "{\"u\": \"\\u007d\"}")
        repeat(1500) { n ->
            val text = List(random.nextInt(1, 6)) { if (random.nextInt(3) == 0) objects.random(random) else prose.random(random) }.joinToString(if (n % 2 == 0) " " else "\n")
            val want = oracle(text)
            val got = answer(text)
            assertEquals(want?.entries?.map { it.key.toString() to it.value }, got?.entries?.map { it.key to it.value }, "the text <${text.replace("\n", "\\n")}>")
        }
    }

    /** [value] as a JSON string literal. */
    private fun quote(value: String): String = buildString {
        append('"')
        for (c in value) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            else -> append(c)
        }
        append('"')
    }
}
