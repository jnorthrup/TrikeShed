package borg.trikeshed.agent.keymux

import borg.trikeshed.userspace.nio.file.spi.InMemoryFileOperations
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What a `.env` file says, as Hermes reads it. The answers are measured, not derived: each file below was read by both of Hermes' own
 * readers, python-dotenv 1.2.2 (`hermes_cli/env_loader.py` loads the file into the environment with it) and `agent/secret_scope.py`
 * `_parse_env_text` (its docstring: "THE .env tokenizer"), and both gave the answer written here. The values `Hermes writes` are
 * `hermes_cli/config.py` `_quote_env_value` of the value in the label: a value with `#`, a quote, or whitespace is written double-quoted
 * with `\` and `"` escaped.
 */
class DotenvTest {
    private data class Case(val label: String, val file: String, val answer: Map<String, String>)

    private fun case(label: String, file: String, vararg answer: Pair<String, String>) = Case(label, file, mapOf(*answer))

    private val cases = listOf(
        case("plain", "KEY=value\n", "KEY" to "value"),
        case("two keys", "A=1\nB=2\n", "A" to "1", "B" to "2"),
        case("export", "export KEY=value\n", "KEY" to "value"),
        case("double quoted", "KEY=\"value\"\n", "KEY" to "value"),
        case("single quoted", "KEY='value'\n", "KEY" to "value"),
        case("spaces around =", "KEY = value\n", "KEY" to "value"),
        case("empty", "KEY=\n", "KEY" to ""),
        case("empty quoted", "KEY=\"\"\n", "KEY" to ""),
        case("= inside", "KEY=a=b\n", "KEY" to "a=b"),
        case("trailing spaces", "KEY=value   \n", "KEY" to "value"),
        case("crlf", "KEY=value\r\nOTHER=2\r\n", "KEY" to "value", "OTHER" to "2"),
        case("comments and blanks", "# a comment\n\nKEY=value\n  # indented comment\n", "KEY" to "value"),
        case("last duplicate wins", "KEY=1\nKEY=2\n", "KEY" to "2"),
        case("indented", "   KEY=value\n", "KEY" to "value"),
        case("# with no space before it is the value", "KEY=a#b\n", "KEY" to "a#b"),
        case("url with a fragment", "URL=http://h/p#frag\n", "URL" to "http://h/p#frag"),
        case("# inside double quotes", "KEY=\"a#b\"\n", "KEY" to "a#b"),
        case("padding kept inside quotes", "KEY=\"  padded  \"\n", "KEY" to "  padded  "),
        case("a key", "TOKEN=sk-ant-api03-AbC_dEf.gHi-123==\n", "TOKEN" to "sk-ant-api03-AbC_dEf.gHi-123=="),
        case("a jwt", "TOKEN=eyJhbGciOiJI.eyJzdWIiOiIx.SflKxwRJ\n", "TOKEN" to "eyJhbGciOiJI.eyJzdWIiOiIx.SflKxwRJ"),
        case("backslash in single quotes", "KEY='a\\b'\n", "KEY" to "a\\b"),
        // the shapes the parser got wrong
        case("comment after a bare value", "KEY=value # comment\n", "KEY" to "value"),
        case("comment after a tab", "KEY=value\t# comment\n", "KEY" to "value"),
        case("comment after many spaces", "KEY=value     # comment\n", "KEY" to "value"),
        case("comment after a double-quoted value", "KEY=\"value\" # comment\n", "KEY" to "value"),
        case("comment after a single-quoted value", "KEY='value' # comment\n", "KEY" to "value"),
        case("# inside quotes, then a comment", "KEY=\"a #b\" # c\n", "KEY" to "a #b"),
        case("escaped quote", "KEY=\"a\\\"b\"\n", "KEY" to "a\"b"),
        case("escaped backslash", "KEY=\"a\\\\b\"\n", "KEY" to "a\\b"),
        case("escaped quote then escaped backslash", "KEY=\"a\\\"\\\\b\"\n", "KEY" to "a\"\\b"),
        case("a value that ends in an escaped backslash", "KEY=\"a\\\\\"\n", "KEY" to "a\\"),
        case("a byte order mark before the first name", "\uFEFFKEY=value\nOTHER=2\n", "KEY" to "value", "OTHER" to "2"),
        case("Hermes writes 'has\"quote'", "KEY=\"has\\\"quote\"\n", "KEY" to "has\"quote"),
        case("Hermes writes 'both\\\\\"mixed'", "KEY=\"both\\\\\\\"mixed\"\n", "KEY" to "both\\\"mixed"),
        case("Hermes writes 'a#b c'", "KEY=\"a#b c\"\n", "KEY" to "a#b c"),
        case("Hermes writes 'has#hash'", "KEY=\"has#hash\"\n", "KEY" to "has#hash"),
    )

    @Test fun aFileSaysWhatHermesReadsInIt() {
        val wrong = cases.mapNotNull { c -> parseDotenv(c.file).takeIf { it != c.answer }?.let { "${c.label}: Hermes ${c.answer}, here $it" } }
        assertEquals(emptyList(), wrong)
    }

    @Test fun aKeyFollowedByACommentResolvesWithoutTheComment() = runTest {
        val files = InMemoryFileOperations()
        files.write("/h/auth.json", """{"credential_pool":{"openai":[{"id":"c1","source":"env:OPENAI_API_KEY","priority":0}]}}""".encodeToByteArray())
        files.write("/h/.env", "OPENAI_API_KEY=sk-test # work key\n".encodeToByteArray())
        val source = HermesCredentialSource(hermesHome = "/h", explicitFileOps = files, getenv = { null })
        assertEquals("sk-test", source.read("llm.openai.key".toKeyPath()))
    }
}
