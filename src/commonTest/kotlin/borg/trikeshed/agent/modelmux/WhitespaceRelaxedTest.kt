package borg.trikeshed.agent.modelmux

import borg.trikeshed.parse.jsonOf
import kotlin.test.*

/**
 * [WhitespaceRelaxed] relaxes the whitespace of what a request SAYS: two requests share an identity exactly when the text of their
 * messages is the same after [WhitespaceNormalizer] under the policy. The identity is taken over the request's JSON, where a line break is the
 * two characters `\n`; a normalizer run over that text could not see a line, so a CRLF request and an LF request differed under
 * LINE_ENDINGS_ONLY, a trailing newline and a blank-line run never merged under PROSE, and INDENT_SENSITIVE merged `a\n    b` with `a\n  b`.
 */
class WhitespaceRelaxedTest {
    private fun body(content: String, role: String = "user", model: String = "m") =
        jsonOf(mapOf("model" to model, "messages" to listOf(mapOf("role" to role, "content" to content))))

    private val pairs = listOf(
        "one\r\ntwo" to "one\ntwo", "one\rtwo" to "one\ntwo", "hello\n" to "hello", "one   \ntwo" to "one\ntwo", "one\n\n\n\ntwo" to "one\n\ntwo",
        "a    b" to "a b", "a\tb" to "a b", "a\n    b" to "a\n  b", "  hello" to "hello", "```py\nif x:\n    y()\n```" to "```py\nif x:\n  y()\n```",
        "use `a    b` here" to "use `a b` here", "open /tmp/my  file.txt" to "open /tmp/my file.txt", "def f():\n    return 1" to "def f():\n  return 1",
        "x\n\n  y" to "x\n\ny", "same" to "same", "a\nb" to "a b",
    )

    @Test fun twoRequestsShareAnIdentityExactlyWhenTheirMessagesNormalizeAlike() {
        val wrong = ArrayList<String>()
        for ((name, policy) in listOf("LINE_ENDINGS_ONLY" to WhitespacePolicy.LINE_ENDINGS_ONLY, "PROSE" to WhitespacePolicy.PROSE, "INDENT_SENSITIVE" to WhitespacePolicy.INDENT_SENSITIVE)) {
            val strategy = WhitespaceRelaxed(policy)
            for ((a, b) in pairs) {
                val alike = WhitespaceNormalizer.normalize(a, policy) == WhitespaceNormalizer.normalize(b, policy)
                if ((strategy.identity(body(a)) == strategy.identity(body(b))) != alike) wrong += "$name: ${a.replace("\n", "\\n").replace("\r", "\\r")} vs ${b.replace("\n", "\\n")}: messages alike $alike"
            }
        }
        assertEquals(emptyList(), wrong)
    }

    @Test fun theRequestsAroundTheMessagesAreNotRelaxed() {
        val s = WhitespaceRelaxed(WhitespacePolicy.PROSE)
        assertNotEquals(s.identity(body("x", model = "m")), s.identity(body("x", model = "n")))
        assertNotEquals(s.identity(body("x", role = "user")), s.identity(body("x", role = "assistant")))
        assertEquals(s.identity("""{"model":"m","messages":[{"role":"user","content":"x"}]}"""), s.identity("""{ "model" : "m", "messages" : [ { "role" : "user", "content" : "x" } ] }"""),
            "the layout of the JSON is not what a request says")
    }

    @Test fun aFenceDoesNotLeakIntoTheNextMessageAndTheNamespaceIsNew() {
        val s = WhitespaceRelaxed(WhitespacePolicy.PROSE)
        fun two(first: String, second: String) = jsonOf(mapOf("model" to "m", "messages" to listOf(mapOf("role" to "user", "content" to first), mapOf("role" to "user", "content" to second))))
        assertEquals(s.identity(two("an open ``` fence", "a    b")), s.identity(two("an open ``` fence", "a b")), "a message's unclosed fence ends with the message")
        assertNotEquals(WhitespaceRelaxed(WhitespacePolicy.PROSE).identity(body("x")), ExactContentId.identity(body("x")))
    }
}
