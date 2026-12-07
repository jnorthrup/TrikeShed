package borg.trikeshed.parse.yaml

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * What [YamlParser] reads, against what PyYAML 6.0.3 reads of the same text (the expected values below are its `safe_load`, written out).
 *
 * A line is taken by moving past it, and the lines [DirectYamlParser.peekLine] skipped to reach it (blank lines, comment lines) are past
 * too: before, the parser moved on by one line, so a line that came after k skipped ones was read k + 1 times (an item of a sequence k + 1
 * times; the words of a continued scalar). A comment that follows a value on its line was part of the value. A block sequence at its key's
 * own indent was not read, and ended the mapping, so the keys after it were lost; and a key that begins with a dash (`-1: y`) was read as a sequence entry. The escapes of a double-quoted scalar, and the doubled
 * quote of a single-quoted one, were kept as written. A comma or a bracket inside a quoted item of a flow collection ended the item.
 *
 * What the parser does not read (block scalars, anchors, `---`, a flow collection over several lines, YAML 1.1 booleans) is not here: those
 * are open rows of the ledger and not tests of what they fail at.
 */
class YamlParserTest {
    private fun check(text: String, expected: Any?) {
        assertEquals(expected, YamlParser.reify(text), "the text <" + text.replace("\n", "\\n") + ">")
    }

    /** The lines of a text, which stops a reader that comes back to a line again and again: a parser that moves on reads a line a few times, and none [limit] times. */
    private class BoundedLines(private val lines: List<String>, private val limit: Int = 10_000) : AbstractList<String>() {
        private var reads = 0
        override val size: Int get() = lines.size
        override fun get(index: Int): String {
            if (++reads > limit) throw AssertionError("the parser read the lines of a text of ${lines.size} lines $limit times and had not finished: it does not move on from line ${index + 1}")
            return lines[index]
        }
    }

    /** [check], after the parser has been shown to finish the text: [YamlParser.reify] has no bound of its own, and a parser that does not finish fills the memory of the JVM. */
    private fun checkMovesOn(text: String, expected: Any?) {
        DirectYamlParser(BoundedLines(text.split("\n"))).parseBlock(0)
        check(text, expected)
    }

    @Test fun blankLinesAndCommentLinesBetweenLinesAreNotLines() {
        // a blank line between two items of a sequence
        check("a:\n  - x\n\n  - y\nb: 1\n", mapOf("a" to listOf("x", "y"), "b" to 1))
        // a comment line between two items
        check("a:\n  - x\n  # note\n  - y\n", mapOf("a" to listOf("x", "y")))
        // three blank lines between two items
        check("a:\n  - x\n\n\n\n  - y\n", mapOf("a" to listOf("x", "y")))
        // a blank line between two mappings of a sequence
        check("a:\n  - k: 1\n    m: 2\n\n  - k: 3\n", mapOf("a" to listOf(mapOf("k" to 1, "m" to 2), mapOf("k" to 3))))
        // a blank line inside a nested sequence
        check("a:\n  b:\n    - 1\n\n    - 2\n\n  c: 3\n", mapOf("a" to mapOf("b" to listOf(1, 2), "c" to 3)))
        // a blank line and a comment line in a top-level sequence
        check("- a\n\n- b\n# c\n- d\n", listOf("a", "b", "d"))
        // comment lines and blank lines between the keys of a mapping
        check("# head\n\na: 1\n\n# mid\nb: 2\n", mapOf("a" to 1, "b" to 2))
        // a blank line before the first nested key
        check("a:\n\n  b: 1\nc: 2\n", mapOf("a" to mapOf("b" to 1), "c" to 2))
        // a blank line between a key and the scalar under it
        check("a:\n\n  text\nb: 1\n", mapOf("a" to "text", "b" to 1))
        // a comment line between a key and the scalar under it
        check("a:\n  # c\n  text\nb: 1\n", mapOf("a" to "text", "b" to 1))
        // a blank line between a dash and the scalar under it
        check("a:\n  -\n\n    text\n  - y\n", mapOf("a" to listOf("text", "y")))
    }

    @Test fun aMappingHasOneEntryForEachKeyWhateverLiesBetweenTheKeys() {
        for ((text, keys) in listOf("# head\n\na: 1\n\n# mid\nb: 2\n" to 2, "a: 1\n\n\n\nb: 2\n\nc: 3\n" to 3, "a:\n\n  b: 1\n  # n\n  c: 2\nd: 3\n" to 2)) {
            val root = YamlParser.parse(text).root as YamlMappingNode
            assertEquals(keys, root.entries.size, "the entries of <" + text.replace("\n", "\\n") + ">")
        }
    }

    @Test fun aContinuedScalarHasEachOfItsWordsOnceWhateverLiesBetweenItsLines() {
        // PyYAML folds a blank line to a newline and this parser joins the lines with a space: the words are what both agree on
        for (text in listOf("a:\n  multi\n\n    line\nb: 1\n", "a:\n  multi\n\n\n\n    line\nb: 1\n")) {
            val root = YamlParser.reify(text) as Map<*, *>
            assertEquals(listOf("multi", "line"), root["a"].toString().split(Regex("\\s+")), "the text <" + text.replace("\n", "\\n") + ">")
            assertEquals(1, root["b"])
        }
    }

    @Test fun aCommentThatFollowsAValueIsNotPartOfIt() {
        // a comment after a number
        check("a: 50   # c\n", mapOf("a" to 50))
        // a comment after a word
        check("provider: nous # note\n", mapOf("provider" to "nous"))
        // a comment after a quoted scalar
        check("a: \"x\" # c\n", mapOf("a" to "x"))
        // a quoted scalar keeps the # inside it
        check("a: 'x # y' # c\n", mapOf("a" to "x # y"))
        // a # with no white space before it is part of the text
        check("a: x#y # c\nurl: http://h/p#frag\n", mapOf("a" to "x#y", "url" to "http://h/p#frag"))
        // an apostrophe in plain text opens no quote
        check("a: it's fine # c\n", mapOf("a" to "it's fine"))
        // a comment after a flow sequence
        check("a: [1, \"b # c\", 3]  # n\n", mapOf("a" to listOf(1, "b # c", 3)))
        // a comment after each item
        check("a:\n  - x # one\n  - y # two\n", mapOf("a" to listOf("x", "y")))
        // a comment where the value would be, then a nested block
        check("a:   # only a comment\n  b: 1\n", mapOf("a" to mapOf("b" to 1)))
        // a comment after a dash
        check("a:\n  - # none\n  - y\n", mapOf("a" to listOf(null, "y")))
        // quotes inside a comment
        check("database:\n  journal_mode: \"wal\"  # Supported values: \"wal\", \"delete\"\n", mapOf("database" to mapOf("journal_mode" to "wal")))
        // a doubled quote does not close a single-quoted scalar
        check("a: 'it''s # not a comment' # c\n", mapOf("a" to "it's # not a comment"))
        // a quoted item after a dash
        check("a:\n  - 'x # y' # c\n", mapOf("a" to listOf("x # y")))
    }

    @Test fun aDashAndACommentThatHoldsAColonIsAnEmptyItemAndTheParserMovesOn() {
        // a dash and a comment that holds a colon, alone
        checkMovesOn("- # comment: value", listOf(null))
        // the same under a key, with an item after it
        checkMovesOn("a:\n  - # k: v\n  - y\nb: 1\n", mapOf("a" to listOf(null, "y"), "b" to 1))
        // between two items
        checkMovesOn("- x\n- # c: d\n- z\n", listOf("x", null, "z"))
        // a comment without a colon
        checkMovesOn("- # plain comment\n- y\n", listOf(null, "y"))
        // two colons and a second hash, as the last line
        checkMovesOn("- # a: b # c: d\n", listOf(null))
    }

    @Test fun aBlockSequenceMaySitAtItsKeysOwnIndent() {
        // a sequence at its key's own indent, then a key
        check("a:\n- x\n- y\nb: 1\n", mapOf("a" to listOf("x", "y"), "b" to 1))
        // the same at the end of the text
        check("a:\n- x\n- y\n", mapOf("a" to listOf("x", "y")))
        // mappings in it
        check("a:\n- k: 1\n  m: 2\n- k: 3\nz: 1\n", mapOf("a" to listOf(mapOf("k" to 1, "m" to 2), mapOf("k" to 3)), "z" to 1))
        // one nested in a mapping
        check("a:\n  b:\n  - x\n  - y\n  c: 1\nd: 2\n", mapOf("a" to mapOf("b" to listOf("x", "y"), "c" to 1), "d" to 2))
        // one in a mapping that is an item of a sequence
        check("- a:\n  - x\n  b: 1\n- c: 2\n", listOf(mapOf("a" to listOf("x"), "b" to 1), mapOf("c" to 2)))
        // an empty item
        check("a:\n-\n- y\nb: 1\n", mapOf("a" to listOf(null, "y"), "b" to 1))
        // an empty value before the next item of the enclosing sequence
        check("- a:\n- c: 2\n", listOf(mapOf("a" to null), mapOf("c" to 2)))
    }

    @Test fun aKeyThatBeginsWithADashIsAKeyAndNotASequenceEntry() {
        // a key that begins with a dash ends the sequence before it
        check("a:\n- x\n-1: y\n", mapOf("a" to listOf("x"), "-1" to "y"))
        // a key with no value, then a key that begins with a dash
        check("a:\n-1: y\n", mapOf("a" to null, "-1" to "y"))
        // a key that begins with a dash after a key
        check("a: 1\n-1: y\n", mapOf("a" to 1, "-1" to "y"))
        // a mapping whose first key begins with a dash
        check("-1: y\n-2: z\n", mapOf("-1" to "y", "-2" to "z"))
        // a nested mapping whose keys begin with a dash
        check("a:\n  -1: y\n  -2: z\nb: 3\n", mapOf("a" to mapOf("-1" to "y", "-2" to "z"), "b" to 3))
    }

    @Test fun aQuotedScalarIsTheTextItEncodes() {
        // an escaped quote
        check("a: \"x\\\"y\"\n", mapOf("a" to "x\"y"))
        // an escaped backslash
        check("a: \"C:\\\\dir\\\\f\"\n", mapOf("a" to "C:\\dir\\f"))
        // a newline and a tab
        check("a: \"l1\\nl2\\tT\"\n", mapOf("a" to "l1\nl2\tT"))
        // unicode escapes
        check("a: \"caf\\u00e9 \\U0001F642 \\x41\"\n", mapOf("a" to "caf\u00E9 \uD83D\uDE42 A"))
        // the rest of the escapes
        check("a: \"\\0\\a\\b\\e\\f\\v\\r\\/\\ \\N\\_\\L\\P\"\n", mapOf("a" to "\u0000\u0007\u0008\u001B\u000C\u000B\r/ \u0085\u00A0\u2028\u2029"))
        // a single quote doubled
        check("a: 'it''s'\nb: 'say \"hi\"'\n", mapOf("a" to "it's", "b" to "say \"hi\""))
        // a backslash in single quotes is a backslash
        check("a: 'C:\\dir'\n", mapOf("a" to "C:\\dir"))
        // in items of a sequence
        check("a:\n  - \"x\\\"y\"\n  - 'it''s'\n", mapOf("a" to listOf("x\"y", "it's")))
        // a shell command, as a hook of a config file has it
        check("hooks:\n  - command: \"sh -c 'v=\\\"\${V:-}\\\"; [ -z \\\"\$v\\\" ] && exit 0'\"\n", mapOf("hooks" to listOf(mapOf("command" to "sh -c 'v=\"\${V:-}\"; [ -z \"\$v\" ] && exit 0'"))))
    }

    @Test fun aQuotedItemOfAFlowCollectionIsOneItemWhateverItHolds() {
        // a comma in a quoted item of a flow sequence
        check("a: [1, \"b, c\", 3]\n", mapOf("a" to listOf(1, "b, c", 3)))
        // a comma in a quoted value of a flow mapping
        check("a: {k: \"v, w\", n: 1}\n", mapOf("a" to mapOf("k" to "v, w", "n" to 1)))
        // a bracket in a quoted item
        check("a: [\"x]\", 'y}', 2]\n", mapOf("a" to listOf("x]", "y}", 2)))
        // an escaped quote and a comma in an item
        check("a: [\"p\\\", q\", r]\n", mapOf("a" to listOf("p\", q", "r")))
        // a doubled quote and a comma in an item
        check("a: ['p'', q', r]\n", mapOf("a" to listOf("p', q", "r")))
    }

    @Test fun whatWasReadAsPyyamlReadsItStillIs() {
        // nesting and flow collections
        check("a:\n  b:\n    c: 1\n  d: [1, 2]\nz: {k: v}\n", mapOf("a" to mapOf("b" to mapOf("c" to 1), "d" to listOf(1, 2)), "z" to mapOf("k" to "v")))
        // the scalar types
        check("i: 5\nf: 1.5\nt: true\nn: null\nt2: ~\ns: hello\ne:\n", mapOf("i" to 5, "f" to 1.5, "t" to true, "n" to null, "t2" to null, "s" to "hello", "e" to null))
        // a sequence of mappings
        check("a:\n  - k: 1\n    m: 2\n  - k: 3\n", mapOf("a" to listOf(mapOf("k" to 1, "m" to 2), mapOf("k" to 3))))
        // a quoted key and a colon in a value
        check("\"200\": ok\nurl: http://x.y:80/p\n", mapOf("200" to "ok", "url" to "http://x.y:80/p"))
    }

    @Test fun numbersReadAsPyyamlReadsThem() {
        // a word spelled like the end of a number has no mantissa: it is a word
        check("a: e5\nb: E3\nc: -e5\n", mapOf("a" to "e5", "b" to "E3", "c" to "-e5"))
        // a decimal is the double nearest to it, whatever its integer part
        check("a: 1.14\nb: 1.36\nc: 1.57\n", mapOf("a" to 1.14, "b" to 1.36, "c" to 1.57))
        // the smallest Long is an integer, not a double
        check("a: -9223372036854775808\n", mapOf("a" to Long.MIN_VALUE))
        // digits and a trailing point are a float
        check("a: 5.\n", mapOf("a" to 5.0))
    }

    @Test fun aBlockScalarIsTheTextItHolds() {
        // literal: the lines as they are, and one final break (clip)
        check("a: |\n  x\n  y\n", mapOf("a" to "x\ny\n"))
        // strip drops the final break, keep holds every blank line that follows
        check("a: |-\n  x\n  y\n", mapOf("a" to "x\ny"))
        check("a: |+\n  x\n\n\nb: 1\n", mapOf("a" to "x\n\n\n", "b" to 1))
        // a text that does not end in a line feed has no final break to keep
        check("a: |\n  x", mapOf("a" to "x"))
        // what follows it, and a block scalar that holds nothing
        check("a: |\n  x\nb: 2\n", mapOf("a" to "x\n", "b" to 2))
        check("a: |\nb: 1\n", mapOf("a" to "", "b" to 1))
        // the text is not typed, not split at a colon, not cut at a hash
        check("a: |\n  123\n", mapOf("a" to "123\n"))
        check("a: |\n  b: c\n", mapOf("a" to "b: c\n"))
        check("a: |\n  # not a comment\n  b\n", mapOf("a" to "# not a comment\nb\n"))
        // a comment on the header line is a comment
        check("a: | # note\n  x\n", mapOf("a" to "x\n"))
        // blank lines before, inside and after
        check("a: |\n\n  x\n\n  y\n\n", mapOf("a" to "\nx\n\ny\n"))
        check("a: |+\n\n  x\n", mapOf("a" to "\nx\n"))
        // a line that is only spaces, longer than the indent, holds the spaces beyond it
        check("a: |\n  x\n   \n  y\n", mapOf("a" to "x\n \ny\n"))
        // lines indented further keep their spaces
        check("a: |\n  one\n   two\n    three\n", mapOf("a" to "one\n two\n  three\n"))
        // an indentation indicator, with and without a chomping sign
        check("a: |2\n    x\n", mapOf("a" to "  x\n"))
        check("a: |1\n  x\n", mapOf("a" to " x\n"))
        check("a: |-2\n    x\n", mapOf("a" to "  x"))
        // in a mapping that is nested, and in a sequence
        check("a:\n  b: |\n    x\n    y\n  c: 1\nd: 2\n", mapOf("a" to mapOf("b" to "x\ny\n", "c" to 1), "d" to 2))
        check("- |\n  a\n- b\n", listOf("a\n", "b"))
        check("- k: |\n    a\n  m: 1\n", listOf(mapOf("k" to "a\n", "m" to 1)))
        check("a:\n  - |\n    x\n  - >-\n    y\n    z\n", mapOf("a" to listOf("x\n", "y z")))
        // a blank line of exactly the indent in spaces, and blank lines after a strip
        check("a: |\n  x\n  \n  y\n", mapOf("a" to "x\n\ny\n"))
        check("a: |-\n  x\n\n\nb: 1\n", mapOf("a" to "x", "b" to 1))
        // an indentation indicator with a blank line before the text
        check("a: |2\n\n    x\n", mapOf("a" to "\n  x\n"))
        // a line of more spaces than the indent, before the text, holds the rest of them
        check("a: |2\n      \n    x\n", mapOf("a" to "    \n  x\n"))
        // the key after it is shorter than the indent and is not a blank line
        check("a: |\n    x\nb: 1\n", mapOf("a" to "x\n", "b" to 1))
        // two in a row
        check("a: |\n  x\n  y\nb: |\n  z\n", mapOf("a" to "x\ny\n", "b" to "z\n"))
        // carriage returns are line breaks
        check("a: |\r\n  x\r\n  y\r\n", mapOf("a" to "x\ny\n"))
    }

    @Test fun aFoldedBlockScalarJoinsItsLines() {
        // a break between two lines is a space, a blank line is a break
        check("a: >\n  x\n  y\n\n  z\n", mapOf("a" to "x y\nz\n"))
        check("a: >\n\n  x\n  y\n\n\n  z\n", mapOf("a" to "\nx y\n\nz\n"))
        // a line indented further is not folded into its neighbours
        check("a: >\n  x\n    y\n  z\n", mapOf("a" to "x\n  y\nz\n"))
        check("a: >\n  one\n   two\n  three\n", mapOf("a" to "one\n two\nthree\n"))
        check("a: >\n  x\n\n    y\n  z\n", mapOf("a" to "x\n\n  y\nz\n"))
        // the three chomping signs, and an indentation indicator
        check("a: >-\n  x\n  y\n", mapOf("a" to "x y"))
        check("a: >+\n  x\n  y\n\n", mapOf("a" to "x y\n\n"))
        check("a: >\n  x\n  y\n\n\n", mapOf("a" to "x y\n"))
        check("a: >2\n   x\n  y\n", mapOf("a" to " x\ny\n"))
        // a blank line of exactly the indent in spaces, a strip with blank lines after, and two in a row
        check("a: >\n  x\n  \n  y\n", mapOf("a" to "x\ny\n"))
        check("a: >-\n  x\n\n\nb: 1\n", mapOf("a" to "x", "b" to 1))
        check("a: >\n  x\n  y\nb: >\n  z\n", mapOf("a" to "x y\n", "b" to "z\n"))
        // the items of a catalog entry: a folded scalar that holds a colon
        check("- >-\n  A session-scoped /yolo and one-shot runs\n  plugins: there Hermes passes\n- >-\n  Real boards need\n",
            listOf("A session-scoped /yolo and one-shot runs plugins: there Hermes passes", "Real boards need"))
    }

    @Test fun aByteOrderMarkIsNotPartOfTheFirstKey() {
        check("\uFEFFname: x\nb: y\n", mapOf("name" to "x", "b" to "y"))
    }

    @Test fun aScalarThatContinuesOnTheNextLinesIsOneScalar() {
        // a plain scalar goes on over the lines indented further: a break is a space, a blank line is a break
        check("a: x\n  y\n", mapOf("a" to "x y"))
        check("a: x\n  y\n  z\nb: 2\n", mapOf("a" to "x y z", "b" to 2))
        check("a: x\n  y\n\n  z\n", mapOf("a" to "x y\nz"))
        check("a: x\n\n  y\nb: 2\n", mapOf("a" to "x\ny", "b" to 2))
        check("a: x\n\nb: 2\n", mapOf("a" to "x", "b" to 2))
        // the spaces at the ends of the lines are not part of it, the spaces inside are
        check("a: x   \n   y  \nb: 1\n", mapOf("a" to "x y", "b" to 1))
        check("a: x  y\n  z\n", mapOf("a" to "x  y z"))
        // a comment line ends it; what continues it is text, a dash and a number included, and it is a string once joined
        check("a: x\n  # c\nb: 1\n", mapOf("a" to "x", "b" to 1))
        // the same when the scalar begins on the line after its key (a text that goes on after the comment line is one PyYAML refuses)
        check("a:\n  multi\n  # c\nb: 1\n", mapOf("a" to "multi", "b" to 1))
        check("a: x\n  - y\n", mapOf("a" to "x - y"))
        check("a: 1\n  2\n", mapOf("a" to "1 2"))
        // a comment at the end of a continuation line ends the scalar
        check("a: x\n  y # c\nb: 1\n", mapOf("a" to "x y", "b" to 1))
        // in a nested mapping, an item of a sequence and a mapping that is an item
        check("a:\n  b: x\n    y\n  c: 1\n", mapOf("a" to mapOf("b" to "x y", "c" to 1)))
        check("- x\n  y\n- z\n", listOf("x y", "z"))
        check("- a: x\n    y\n  b: 1\n", listOf(mapOf("a" to "x y", "b" to 1)))
        check("a: x\n  y\n  z\nb: |\n  q\n", mapOf("a" to "x y z", "b" to "q\n"))
    }

    @Test fun aQuotedScalarGoesOnToItsClosingQuote() {
        check("a: 'x\n  y'\n", mapOf("a" to "x y"))
        check("a: \"x\n  y\"\n", mapOf("a" to "x y"))
        check("a: 'it''s\n  ok'\n", mapOf("a" to "it's ok"))
        check("a: 'x\n\n  y'\n", mapOf("a" to "x\ny"))
        check("a: 'x  \n  y'\n", mapOf("a" to "x y"))
        check("a: '1\n  2'\n", mapOf("a" to "1 2"))
        check("a: 'a: b\n  c'\nd: 1\n", mapOf("a" to "a: b c", "d" to 1))
        // what follows the closing quote is a comment
        check("a: 'x\n  y' # c\nb: 1\n", mapOf("a" to "x y", "b" to 1))
        check("a: \"x\n  y\" # c\nb: 1\n", mapOf("a" to "x y", "b" to 1))
        // a backslash ends a line of a double-quoted scalar, and takes the break with it; two do not
        check("a: \"x\\\n  y\"\n", mapOf("a" to "xy"))
        check("a: \"x\\\n  y\\\n  z\"\n", mapOf("a" to "xyz"))
        check("a: \"p\\\\\n  q\"\n", mapOf("a" to "p\\ q"))
        // a single-quoted scalar has no escapes, so its backslash is a backslash; a double-quoted one escapes its quote
        check("a: 'x\\\n  y'\n", mapOf("a" to "x\\ y"))
        check("a: \"x\\\"\n  y\"\n", mapOf("a" to "x\" y"))
        check("a: \"x \\\" y\n  z\"\nb: 1\n", mapOf("a" to "x \" y z", "b" to 1))
        // a hash inside the quotes of a continuation line is text
        check("a: 'x\n  y # z'\n", mapOf("a" to "x y # z"))
        check("a: \"x\n  y # z\"\n", mapOf("a" to "x y # z"))
        // an item of a sequence
        check("- 'a\n  b'\n- c\n", listOf("a b", "c"))
        // a quoted scalar that closes on its line is as before
        check("a: 'x'\nb: \"y\"\n", mapOf("a" to "x", "b" to "y"))
    }

    @Test fun anApostropheInsideAPlainScalarOrKeyIsNotAQuote() {
        check("a: it's x\n", mapOf("a" to "it's x"))
        check("it's: 1\nb: 2\n", mapOf("it's" to 1, "b" to 2))
        check("- it's x: y\n", listOf(mapOf("it's x" to "y")))
        // a colon that is not followed by white space is part of the text
        check("- http://x.y\n", listOf("http://x.y"))
        // a colon and a space inside quotes do not end the key
        check("- \"a: b\"\n", listOf("a: b"))
        check("\"a: b\": c\n", mapOf("a: b" to "c"))
        check("- The dashboard tab needs Hermes' web extra: pip install \"hermes-agent[web]\".\n",
            listOf(mapOf("The dashboard tab needs Hermes' web extra" to "pip install \"hermes-agent[web]\".")))
    }

    @Test fun aScalarThatContinuesSpansItsLines() {
        val root = YamlParser.parse("a: x\n  y\nb: 1\nc: 'p\n  q'\n").root as YamlMappingNode
        assertEquals(1 to 2, root.entries[0].span.let { it.a to it.b })
        assertEquals(1 to 2, root.entries[0].value.span.let { it.a to it.b })
        assertEquals(3 to 3, root.entries[1].span.let { it.a to it.b })
        assertEquals(4 to 5, root.entries[2].value.span.let { it.a to it.b })
        val items = YamlParser.parse("- x\n- y\n  z\n").root as YamlSequenceNode
        assertEquals(1 to 3, items.span.let { it.a to it.b })
        // a scalar that begins on the line after its key spans from its own first line, past the blank line before it
        val next = YamlParser.parse("a:\n\n  x\n  y\n").root as YamlMappingNode
        assertEquals(3 to 4, next.entries[0].value.span.let { it.a to it.b })
    }

    @Test fun aDocumentMarkerIsNotText() {
        // the start of a document, before a mapping, a sequence, a flow collection, and with a comment on its line
        check("---\na: 1\nb: [x, y]\n", mapOf("a" to 1, "b" to listOf("x", "y")))
        check("---\n- a\n- b\n", listOf("a", "b"))
        check("--- # c\na: 1\n", mapOf("a" to 1))
        check("---  \na: 1\n", mapOf("a" to 1))
        // comments and a directive before it
        check("# head\n%YAML 1.2\n---\na: 1\n", mapOf("a" to 1))
        // blank lines before it
        check("\n# c\n\n---\na: 1\n", mapOf("a" to 1))
        // a scalar on the marker's line, and one that goes on below it
        check("--- text\n", "text")
        check("--- text\n  more\n", "text more")
        // an empty document is no value
        check("---\n", null)
        // the end of a document
        check("a: 1\n...\n", mapOf("a" to 1))
        check("---\na: |\n  x\n  y\n...\n", mapOf("a" to "x\ny\n"))
        // the lines of a block scalar that keeps its breaks end where the text does
        check("---\na: |+\n  x\n", mapOf("a" to "x\n"))
        check("---\na: |+\n  x\n\n\n...\n", mapOf("a" to "x\n\n\n"))
        check("---\na: 1\n...\n\n# end\n", mapOf("a" to 1))
        // dashes that are not a marker: a key, an item, a line of a block scalar, the middle of a line
        check("---a: 1\n", mapOf("---a" to 1))
        check("abc ---: 1\n", mapOf("abc ---" to 1))
        // the end marker ends a scalar that goes on to the end of the text
        check("--- text\n...\n", "text")
        check("- ---\n", listOf("---"))
        check("a: |\n  ---\n  x\n", mapOf("a" to "---\nx\n"))
    }

    @Test fun aSecondDocumentIsRefusedAndNotDropped() {
        // PyYAML's safe_load: "expected a single document in the stream" (or, after an end marker, "expected '<document start>'")
        for (text in listOf("---\na: 1\n---\nb: 2\n", "a: 1\n---\nb: 2\n", "---\n---\na: 1\n", "a: 1\n...\n---\nb: 2\n", "a: 1\n---\n", "---\na: 1\n...\nb: 2\n")) {
            assertFailsWith<IllegalArgumentException>("the text <" + text.replace("\n", "\\n") + ">") { YamlParser.reify(text) }
        }
    }

    @Test fun theCoreScalarsAreReadInEverySpellingYamlGivesThem() {
        check("a: True\nb: TRUE\nc: False\nd: FALSE\ne: Null\nf: NULL\n", mapOf("a" to true, "b" to true, "c" to false, "d" to false, "e" to null, "f" to null))
        // a spelling it has not given them is text
        check("a: tRue\nb: nULL\nc: TRue\nd: fALSE\n", mapOf("a" to "tRue", "b" to "nULL", "c" to "TRue", "d" to "fALSE"))
        // hexadecimal, signed or not
        check("a: 0x1F\nb: 0xff\nc: 0xFFFFFFFF\nd: 0x000000ff\ne: -0x1F\nf: +0x1\n", mapOf<String, Any?>("a" to 31, "b" to 255, "c" to 4294967295L, "d" to 255, "e" to -31, "f" to 1))
        check("a: 0x\nb: 0xG1\nc: 0x1.5\nd: 0X1F\n", mapOf("a" to "0x", "b" to "0xG1", "c" to "0x1.5", "d" to "0X1F"))
        // a sign belongs before the 0x, and what follows it is hexadecimal digits
        check("a: 0x-1F\nb: 0x+1F\n", mapOf("a" to "0x-1F", "b" to "0x+1F"))
        // the edges of an Int
        check("a: 0x7FFFFFFF\nb: 0x80000000\nc: -0x80000000\nd: -0x80000001\n", mapOf<String, Any?>("a" to Int.MAX_VALUE, "b" to 2147483648L, "c" to Int.MIN_VALUE, "d" to -2147483649L))
        // in a flow collection and as an item
        check("a: [True, 0x10, NULL]\nb:\n  - FALSE\n  - 0xA\n", mapOf("a" to listOf(true, 16, null), "b" to listOf(false, 10)))
    }

    @Test fun aValueOnTheNextLineGoesOnOverTheLinesUnderItsKey() {
        check("if:\n  github.event_name == 'push' ||\n  github.repository\nb: 1\n", mapOf("if" to "github.event_name == 'push' || github.repository", "b" to 1))
        check("a:\n  x\n  y\n  z\nb: 1\n", mapOf("a" to "x y z", "b" to 1))
        check("a:\n  \"x\n  y\"\nb: 1\n", mapOf("a" to "x y", "b" to 1))
        check("a:\n  b:\n    x\n    y\n  c: 1\n", mapOf("a" to mapOf("b" to "x y", "c" to 1)))
        // a line indented by one more than its key goes on too
        check("a:\n x\n y\nb: 1\n", mapOf("a" to "x y", "b" to 1))
        check("-\n x\n y\n- z\n", listOf("x y", "z"))
        // an item whose scalar begins on the next line
        check("-\n  x\n  y\n- z\n", listOf("x y", "z"))
        // a root scalar
        check("text\nmore\n", "text more")
    }

    @Test fun aFlowCollectionMayGoOnOverSeveralLines() {
        check("a: [1,\n  2,\n  3]\nb: {x: 1,\n  y: 2}\nc: 4\n", mapOf("a" to listOf(1, 2, 3), "b" to mapOf("x" to 1, "y" to 2), "c" to 4))
        // it may begin on the line after its key or dash, one item to a line, with its brackets alone
        check("github:\n  [\n    A,\n    B,\n    C\n  ]\nd: 1\n", mapOf("github" to listOf("A", "B", "C"), "d" to 1))
        check("a:\n  {\n    k: v,\n    m: n\n  }\nz: 1\n", mapOf("a" to mapOf("k" to "v", "m" to "n"), "z" to 1))
        check("- [a,\n  b]\n- {k: v,\n  m: n}\n- z\n", listOf(listOf("a", "b"), mapOf("k" to "v", "m" to "n"), "z"))
        // nested, with comments and blank lines between its lines
        check("a: [[1, 2],\n  [3, 4]]\n", mapOf("a" to listOf(listOf(1, 2), listOf(3, 4))))
        check("a: [\n  1, # one\n\n  # skipped\n  2\n]\nb: 1\n", mapOf("a" to listOf(1, 2), "b" to 1))
        // a bracket inside a quoted item is text
        check("a: [\"x]\",\n  'y}']\n", mapOf("a" to listOf("x]", "y}")))
        // an item that goes on over lines is one scalar
        check("a: [one\n  two, three]\n", mapOf("a" to listOf("one two", "three")))
        // what follows the closing bracket is a comment
        check("a: [1,\n  2] # c\nb: 1\n", mapOf("a" to listOf(1, 2), "b" to 1))
    }

    @Test fun aFlowCollectionAtTheRootIsTheDocument() {
        check("{\"a\": 1, \"b\": [1, 2, {\"c\": \"d\"}],\n \"e\": \"f:g\", \"h:i\": 2}\n", mapOf("a" to 1, "b" to listOf(1, 2, mapOf("c" to "d")), "e" to "f:g", "h:i" to 2))
        check("[1, 2,\n 3]\n", listOf(1, 2, 3))
        check("{\n  \"name\": \"x\",\n  \"tags\": [\"a\", \"b\"],\n  \"n\": -1.5e3,\n  \"ok\": true,\n  \"none\": null\n}\n", mapOf("name" to "x", "tags" to listOf("a", "b"), "n" to -1500.0, "ok" to true, "none" to null))
        // the escapes of a quoted string
        check("{\"s\": \"a\\\"b\\\\c\\u00e9\\n\"}\n", mapOf("s" to "a\"b\\c\u00e9\n"))
        // empty collections
        check("{}\n", mapOf<String, Any?>())
        check("[]\n", listOf<Any?>())
        check("a: {}\nb: []\n", mapOf("a" to mapOf<String, Any?>(), "b" to listOf<Any?>()))
    }

    @Test fun aKeyOfAFlowMappingMayHoldAColonAndAnItemMayBeAPair() {
        check("{\"h:i\": 2, 'j:k': 3, \"l\":4}\n", mapOf("h:i" to 2, "j:k" to 3, "l" to 4))
        check("a: [cron: \"40 1 * * *\"]\nb: [x: 1, y]\n", mapOf("a" to listOf(mapOf("cron" to "40 1 * * *")), "b" to listOf(mapOf("x" to 1), "y")))
        // a pair with no value
        check("{a: 1, b:}\n", mapOf("a" to 1, "b" to null))
        // a colon that no white space follows is text in a plain scalar
        check("a: [http://x.y, b:c]\n", mapOf("a" to listOf("http://x.y", "b:c")))
    }

    @Test fun aFlowCollectionThatIsNeverClosedIsRefusedAndNotReadAsFarAsTheTextGoes() {
        for (text in listOf("a: [1, 2\nb: 3\n", "a: {x: 1\n", "[1, 2\n")) {
            assertFailsWith<IllegalArgumentException>("the text <" + text.replace("\n", "\\n") + ">") { YamlParser.reify(text) }
        }
    }

    @Test fun aFlowCollectionSpansItsLines() {
        val root = YamlParser.parse("a: [1,\n  2]\nb: 1\n").root as YamlMappingNode
        assertEquals(1 to 2, root.entries[0].value.span.let { it.a to it.b })
        assertEquals(1 to 2, root.entries[0].span.let { it.a to it.b })
        assertEquals(3 to 3, root.entries[1].span.let { it.a to it.b })
    }

    @Test fun anAliasIsTheNodeItsAnchorNames() {
        // an anchor on a mapping, a sequence and a scalar, and the alias of each
        check("x: &a\n  k: 1\ny: *a\nz: &s text\nw: *s\nv: &l\n  - 1\n  - 2\nu: *l\n",
            mapOf("x" to mapOf("k" to 1), "y" to mapOf("k" to 1), "z" to "text", "w" to "text", "v" to listOf(1, 2), "u" to listOf(1, 2)))
        // in a sequence
        check("- &a one\n- *a\n- &m\n  k: v\n- *m\n", listOf("one", "one", mapOf("k" to "v"), mapOf("k" to "v")))
        // before a plain scalar of punctuation, a quoted scalar, a flow collection and a block scalar
        check("a: &f tests(/\\w*)*/x|y\nb: &q \"x y\"\nc: &l [1, 2]\nd: &t |\n  one\n  two\ne: *f\nf: *q\ng: *l\nh: *t\n",
            mapOf("a" to "tests(/\\w*)*/x|y", "b" to "x y", "c" to listOf(1, 2), "d" to "one\ntwo\n", "e" to "tests(/\\w*)*/x|y", "f" to "x y", "g" to listOf(1, 2), "h" to "one\ntwo\n"))
        // in a flow collection
        check("a: &x 1\nb: [*x, *x]\nc: {k: *x}\nd: {k: *x, m: 2}\n", mapOf("a" to 1, "b" to listOf(1, 1), "c" to mapOf("k" to 1), "d" to mapOf("k" to 1, "m" to 2)))
        // text that ends as an anchor's name does is no alias
        check("a: &x 1\nb: yx\nc: x\n", mapOf("a" to 1, "b" to "yx", "c" to "x"))
        // an anchor met again names the latest
        check("a: &x 1\nb: *x\nc: &x 2\nd: *x\n", mapOf("a" to 1, "b" to 1, "c" to 2, "d" to 2))
        // an anchor inside a mapping that is an item, and an alias inside another item
        check("- k: &v 1\n- m: *v\n", listOf(mapOf("k" to 1), mapOf("m" to 1)))
    }

    @Test fun aMergeKeyTakesTheEntriesOfTheMappingsItNames() {
        check("base: &b\n  k: 1\n  m: 2\nd:\n  <<: *b\n  m: 3\n", mapOf("base" to mapOf("k" to 1, "m" to 2), "d" to mapOf("k" to 1, "m" to 3)))
        // the key's own entries win whatever their order
        check("a: &a {k: 1}\nb:\n  m: 2\n  <<: *a\n  k: 9\n", mapOf("a" to mapOf("k" to 1), "b" to mapOf("m" to 2, "k" to 9)))
        check("a: &a {k: 1}\nb:\n  k: 9\n  <<: *a\n", mapOf("a" to mapOf("k" to 1), "b" to mapOf("k" to 9)))
        // a list of mappings: the first has the last word
        check("a: &a\n  k: 1\n  m: 1\nb: &b\n  m: 2\n  n: 2\nc:\n  <<: [*a, *b]\n  z: 0\n",
            mapOf("a" to mapOf("k" to 1, "m" to 1), "b" to mapOf("m" to 2, "n" to 2), "c" to mapOf("k" to 1, "m" to 1, "n" to 2, "z" to 0)))
        // in a mapping that is an item of a sequence
        check("- &d\n  k: 1\n- <<: *d\n  m: 2\n", listOf(mapOf("k" to 1), mapOf("k" to 1, "m" to 2)))
        // a list that holds nothing merges nothing, and the key is gone
        check("a:\n  <<: []\n  k: 1\n", mapOf("a" to mapOf("k" to 1)))
        // a mapping written in the key's place
        check("a:\n  <<: {k: 1}\n  m: 2\n", mapOf("a" to mapOf("k" to 1, "m" to 2)))
    }

    @Test fun anAliasSpansItsOwnLine() {
        val root = YamlParser.parse("x: &a\n  k: 1\ny: *a\nz:\n  - *a\n").root as YamlMappingNode
        assertEquals(2 to 2, root.entries[0].value.span.let { it.a to it.b })
        assertEquals(3 to 3, root.entries[1].value.span.let { it.a to it.b })
        assertEquals(5 to 5, (root.entries[2].value as YamlSequenceNode).items[0].span.let { it.a to it.b })
        // the alias of a scalar and of a sequence is of its own line too
        val more = YamlParser.parse("s: &s text\nt: *s\nl: &l\n  - 1\nm: *l\n").root as YamlMappingNode
        assertEquals(2 to 2, more.entries[1].value.span.let { it.a to it.b })
        assertEquals(5 to 5, more.entries[3].value.span.let { it.a to it.b })
    }

    @Test fun aMappingThatIsAnItemHoldsAllItsKeysWhateverSpacesFollowTheDash() {
        check("-   repo: x\n    rev: 1\n    hooks:\n    -   id: a\n    -   id: b\n-   repo: y\n    rev: 2\n",
            listOf(mapOf("repo" to "x", "rev" to 1, "hooks" to listOf(mapOf("id" to "a"), mapOf("id" to "b"))), mapOf("repo" to "y", "rev" to 2)))
        check("a:\n  -    k: 1\n       m: 2\n  - n: 3\n", mapOf("a" to listOf(mapOf("k" to 1, "m" to 2), mapOf("n" to 3))))
        // one space, as before
        check("- k: 1\n  m: 2\n- n: 3\n", listOf(mapOf("k" to 1, "m" to 2), mapOf("n" to 3)))
    }

    @Test fun aFlowCollectionHasNoItemWhereItsTextHasNone() {
        // a comma after the last item, white space and line breaks alone
        check("a: [1, 2, ]\nb: [ ]\nc: [\n]\nd: { }\n", mapOf("a" to listOf(1, 2), "b" to listOf<Any?>(), "c" to listOf<Any?>(), "d" to mapOf<String, Any?>()))
        // an item of a mapping that has no colon is a key with no value
        check("a: {x, y: 1}\nb: {z}\n", mapOf("a" to mapOf("x" to null, "y" to 1), "b" to mapOf("z" to null)))
    }

    @Test fun aQuotedKeyIsTheTextItEncodes() {
        check("\"a\\\\b\": 1\n'it''s': 2\n\"tab\\there\": 3\n\"\\u00e9\": 4\n", mapOf("a\\b" to 1, "it's" to 2, "tab\there" to 3, "\u00e9" to 4))
    }

    @Test fun aSequenceMayBeTheItemOfASequence() {
        check("- - a\n  - b\n- - c\n", listOf(listOf("a", "b"), listOf("c")))
        check("a:\n  - - x\n    - y\n  - z\n", mapOf("a" to listOf(listOf("x", "y"), "z")))
        check("- - - deep\n", listOf(listOf(listOf("deep"))))
        check("- - k: 1\n    m: 2\n  - n\n", listOf(listOf(mapOf("k" to 1, "m" to 2), "n")))
    }

    @Test fun anAnchorAloneOnALineNamesTheNodeThatFollowsIt() {
        // a block mapping on the lines below it, at the anchor's own indent
        check("x-services:\n    &base\n    d: 1\n    e: 2\nservices:\n    a: *base\n", mapOf("x-services" to mapOf("d" to 1, "e" to 2), "services" to mapOf("a" to mapOf("d" to 1, "e" to 2))))
        // a flow collection or a scalar after it on its line, and an alias alone
        check("a:\n  &l [\n    x,\n    y\n  ]\nb: *l\n", mapOf("a" to listOf("x", "y"), "b" to listOf("x", "y")))
        check("a:\n  &s text\nb: *s\nc:\n  *s\n", mapOf("a" to "text", "b" to "text", "c" to "text"))
        // a flow collection with a pair in it after the anchor, and a scalar that goes on over lines
        check("a:\n  &l [x: 1]\nb: *l\nc:\n  &m {y: 2}\nd: *m\n", mapOf("a" to listOf(mapOf("x" to 1)), "b" to listOf(mapOf("x" to 1)), "c" to mapOf("y" to 2), "d" to mapOf("y" to 2)))
        check("x:\n  &s\n  multi\n  line\ny: 1\n", mapOf("x" to "multi line", "y" to 1))
        // an alias alone on the line after a dash, and an item after it
        check("s: &s text\na:\n  -\n    *s\n  - x\n", mapOf("s" to "text", "a" to listOf("text", "x")))
    }

    @Test fun aTextWhoseAliasesExpandPastTheLimitIsRefused() {
        // each level is a list of the one before it twice, so n levels are 2^(n+2) - 1 nodes
        fun doubling(n: Int) = buildString { append("l0: &l0 [x, x]\n"); for (i in 1..n) append("l$i: &l$i [*l${i - 1}, *l${i - 1}]\n") }
        // 10 levels are 4,095 nodes, and read
        assertEquals(11, (YamlParser.parse(doubling(10)).root as YamlMappingNode).entries.size)
        // 24 levels are 67 million nodes, which a few hundred bytes of text must not be able to ask for: refused as the aliases are read
        assertFailsWith<IllegalArgumentException> { YamlParser.parse(doubling(24)) }
        // three hundred aliases of a small mapping, merged, are not a bomb
        val many = buildString { append("base: &b {k: 1, m: 2}\n"); for (i in 0 until 300) append("s$i:\n  <<: *b\n  n: $i\n") }
        assertEquals(301, (YamlParser.parse(many).root as YamlMappingNode).entries.size)
    }

    @Test fun theLimitIsWhatTheAliasesCostInAll() {
        fun aliases(base: String, count: Int) = base + (0 until count).joinToString("") { "s$it: *b\n" }
        // a list of 999 items is 1,000 nodes: a thousand aliases of it are the limit, and one more is over it
        val list = "b: &b [" + "x, ".repeat(998) + "x]\n"
        assertEquals(1001, (YamlParser.parse(aliases(list, 1000)).root as YamlMappingNode).entries.size)
        assertFailsWith<IllegalArgumentException> { YamlParser.parse(aliases(list, 1001)) }
        // a mapping of 499 pairs is 1 + 2 * 499 = 999 nodes
        val map = "b: &b {" + (0 until 498).joinToString("") { "k$it: 1, " } + "k498: 1}\n"
        assertEquals(1002, (YamlParser.parse(aliases(map, 1001)).root as YamlMappingNode).entries.size)
        assertFailsWith<IllegalArgumentException> { YamlParser.parse(aliases(map, 1002)) }
    }

    @Test fun aTagDecidesHowItsScalarReads() {
        // the standard tags of YAML's own type library, as PyYAML's safe_load reads them
        check("!!str 123", "123")
        check("!!int '42'", 42)
        check("!!float 1", 1.0)
        check("!!bool 'true'", true)
        check("!!null ''", null)
        check("!!seq [1, 2]", listOf(1, 2))
        check("!!map {a: 1}", mapOf("a" to 1))
        check("a: !!str 123", mapOf("a" to "123"))
        // a tag of the application's own: PyYAML refuses it; this reader drops the tag and reads its node (a decision)
        check("!REF foo", "foo")
    }

    @Test fun anExplicitKeyIsAKey() {
        // `? key` and the `: value` under it, as PyYAML reads them
        check("? key\n: value\n", mapOf("key" to "value"))
        check("? key\n", mapOf("key" to null))
        check("? a\n: 1\n? b\n: 2\n", mapOf("a" to 1, "b" to 2))
    }
}
