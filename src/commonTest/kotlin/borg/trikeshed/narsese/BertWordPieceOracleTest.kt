package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the BERT WordPiece tokenizer answers for 43 texts, as `tokenizers` 0.23.2's `BertWordPieceTokenizer` answers them (lowercase,
 * clean_text, handle_chinese_chars, no strip_accents: the settings of the pinned bert-base-uncased `tokenizer.json`), over the 102-word
 * vocabulary below, truncation 512. The answers are measured, not derived: each row is the oracle's ids and character offsets (converted
 * from code points to UTF-16 units); the first and last piece are [CLS] and [SEP] at (0, 0). The same comparison over 4,108 texts and
 * 153,359 code points in four positions with the 30,522-word legal-bert vocabulary found 4,107 and 613,325 texts equal and the
 * rest in `BertChineseRangesTest`; one random text differs by an offset, where two combining marks stand out of canonical order (the
 * oracle normalizes to NFD, which sorts them and carries the offsets by position; this class maps one code point at a time).
 */
class BertWordPieceOracleTest {
    private class Case(val text: String, val ids: List<Int>, val offsets: List<Pair<Int, Int>>)

    private fun case(text: String, ids: List<Int>, offsets: List<Pair<Int, Int>>) = Case(text, ids, offsets)

    private val tokenizer = BertWordPiece("[PAD] [UNK] [CLS] [SEP] [MASK] a b c d e f g h i j k l m n o p q r s t u v w x y z 0 1 2 3 4 5 6 7 8 9 ##a ##b ##c ##d ##e ##f ##g ##h ##i ##j ##k ##l ##m ##n ##o ##p ##q ##r ##s ##t ##u ##v ##w ##x ##y ##z ##0 ##1 ##2 ##3 ##4 ##5 ##6 ##7 ##8 ##9 the court held un ##con ##stitution ##al . , \u00a7 - ( ) ' \u4e2d \u6587 resume cafe \u0131 \u00df \u01c6 ing ##ing \u1112 ##\u1161 ##\u11ab".replace(' ', '\n'))

    private val cases = listOf(
        case("The Court held", listOf(2, 77, 78, 79, 3), listOf(0 to 0, 0 to 3, 4 to 9, 10 to 14, 0 to 0)),
        case("unconstitutional", listOf(2, 80, 81, 82, 83, 3), listOf(0 to 0, 0 to 2, 2 to 5, 5 to 14, 14 to 16, 0 to 0)),
        case("UNCONSTITUTIONAL", listOf(2, 80, 81, 82, 83, 3), listOf(0 to 0, 0 to 2, 2 to 5, 5 to 14, 14 to 16, 0 to 0)),
        case("\u00a7 1-304(a).", listOf(2, 86, 32, 87, 34, 67, 71, 88, 5, 89, 84, 3), listOf(0 to 0, 0 to 1, 2 to 3, 3 to 4, 4 to 5, 5 to 6, 6 to 7, 7 to 8, 8 to 9, 9 to 10, 10 to 11, 0 to 0)),
        case("r\u00e9sum\u00e9", listOf(2, 93, 3), listOf(0 to 0, 0 to 6, 0 to 0)),
        case("caf\u00e9 cafe\u0301", listOf(2, 94, 94, 3), listOf(0 to 0, 0 to 4, 5 to 9, 0 to 0)),
        case("\u4e2d\u6587", listOf(2, 91, 92, 3), listOf(0 to 0, 0 to 1, 1 to 2, 0 to 0)),
        case("a\u4e2db", listOf(2, 5, 91, 6, 3), listOf(0 to 0, 0 to 1, 1 to 2, 2 to 3, 0 to 0)),
        case("\ud55c\uae00", listOf(2, 1, 3), listOf(0 to 0, 0 to 2, 0 to 0)),
        case("\ud55c", listOf(2, 100, 101, 102, 3), listOf(0 to 0, 0 to 1, 0 to 1, 0 to 1, 0 to 0)),
        case("\ud83d\ude00", listOf(2, 1, 3), listOf(0 to 0, 0 to 2, 0 to 0)),
        case("a\ud83d\ude00b", listOf(2, 1, 3), listOf(0 to 0, 0 to 4, 0 to 0)),
        case("a\u200bb", listOf(2, 5, 42, 3), listOf(0 to 0, 0 to 1, 2 to 3, 0 to 0)),
        case("a\u00a0b", listOf(2, 5, 6, 3), listOf(0 to 0, 0 to 1, 2 to 3, 0 to 0)),
        case("x".repeat(100), listOf(2, 28) + List(99) { 64 } + listOf(3), listOf(0 to 0) + List(100) { it to it + 1 } + listOf(0 to 0)),
        case("x".repeat(101), listOf(2, 1, 3), listOf(0 to 0, 0 to 101, 0 to 0)),
        case("[CLS] a [SEP] b [MASK]", listOf(2, 2, 5, 3, 6, 4, 3), listOf(0 to 0, 0 to 5, 6 to 7, 8 to 13, 14 to 15, 16 to 22, 0 to 0)),
        case("\ufb01", listOf(2, 1, 3), listOf(0 to 0, 0 to 1, 0 to 0)),
        case("\u01c5", listOf(2, 97, 3), listOf(0 to 0, 0 to 1, 0 to 0)),
        case("\u0130", listOf(2, 13, 3), listOf(0 to 0, 0 to 1, 0 to 0)),
        case("\u0131", listOf(2, 95, 3), listOf(0 to 0, 0 to 1, 0 to 0)),
        case("\u00df", listOf(2, 96, 3), listOf(0 to 0, 0 to 1, 0 to 0)),
        case("\u212a", listOf(2, 15, 3), listOf(0 to 0, 0 to 1, 0 to 0)),
        case("a\u0000b", listOf(2, 5, 42, 3), listOf(0 to 0, 0 to 1, 2 to 3, 0 to 0)),
        case("a\u0007b", listOf(2, 5, 42, 3), listOf(0 to 0, 0 to 1, 2 to 3, 0 to 0)),
        case("a\u0009b\u000ac", listOf(2, 5, 6, 7, 3), listOf(0 to 0, 0 to 1, 2 to 3, 4 to 5, 0 to 0)),
        case("\uff21", listOf(2, 1, 3), listOf(0 to 0, 0 to 1, 0 to 0)),
        case("a\u0320", listOf(2, 5, 3), listOf(0 to 0, 0 to 1, 0 to 0)),
        case("a\u0301\u0302b", listOf(2, 5, 42, 3), listOf(0 to 0, 0 to 1, 3 to 4, 0 to 0)),
        case("walking", listOf(2, 27, 83, 51, 99, 3), listOf(0 to 0, 0 to 1, 1 to 3, 3 to 4, 4 to 7, 0 to 0)),
        case("it's", listOf(2, 13, 60, 90, 23, 3), listOf(0 to 0, 0 to 1, 1 to 2, 2 to 3, 3 to 4, 0 to 0)),
        case("x.y,z", listOf(2, 28, 84, 29, 85, 30, 3), listOf(0 to 0, 0 to 1, 1 to 2, 2 to 3, 3 to 4, 4 to 5, 0 to 0)),
        case("a!b", listOf(2, 5, 1, 6, 3), listOf(0 to 0, 0 to 1, 1 to 2, 2 to 3, 0 to 0)),
        case("a\$b", listOf(2, 5, 1, 6, 3), listOf(0 to 0, 0 to 1, 1 to 2, 2 to 3, 0 to 0)),
        case("a`b", listOf(2, 5, 1, 6, 3), listOf(0 to 0, 0 to 1, 1 to 2, 2 to 3, 0 to 0)),
        case("  a   b  ", listOf(2, 5, 6, 3), listOf(0 to 0, 2 to 3, 6 to 7, 0 to 0)),
        case("", listOf(2, 3), listOf(0 to 0, 0 to 0)),
        case("...", listOf(2, 84, 84, 84, 3), listOf(0 to 0, 0 to 1, 1 to 2, 2 to 3, 0 to 0)),
        case("a\ufffdb", listOf(2, 5, 42, 3), listOf(0 to 0, 0 to 1, 2 to 3, 0 to 0)),
        case("\ud7ff\ue000", listOf(2, 1, 3), listOf(0 to 0, 0 to 1, 0 to 0)),
        case("\ud86e\udc20 \ud86e\udd20 \ud86e\udc1f", listOf(2, 1, 1, 1, 3), listOf(0 to 0, 0 to 2, 3 to 5, 6 to 8, 0 to 0)),
        case("\u01c8 \u01cb \u01f2", listOf(2, 1, 1, 1, 3), listOf(0 to 0, 0 to 1, 2 to 3, 4 to 5, 0 to 0)),
        case("\u03a3", listOf(2, 1, 3), listOf(0 to 0, 0 to 1, 0 to 0)),
        case("a" + "b".repeat(99) + "c", listOf(2, 1, 3), listOf(0 to 0, 0 to 101, 0 to 0)),
    )

    @Test fun everyTextIsTokenizedAsTokenizersDoes() {
        val wrong = ArrayList<String>()
        for (c in cases) {
            val got = tokenizer.sentence(c.text)
            val ids = (0 until got.ids.size).map { got.ids[it] }
            val offsets = (0 until got.offsets.size).map { got.offsets[it].let { p -> p.a to p.b } }
            if (ids != c.ids || offsets != c.offsets) wrong += "${c.text.map { if (it.code in 32..126) it.toString() else ("\\u" + it.code.toString(16).padStart(4, '0')) }.joinToString("").take(40)}: ids $ids offsets $offsets, tokenizers says ${c.ids} ${c.offsets}"
        }
        assertEquals(emptyList(), wrong, "${wrong.size} of ${cases.size} texts differ from tokenizers")
    }
}
