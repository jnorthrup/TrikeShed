package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Which code points the BERT normalizer puts spaces around (`handle_chinese_chars`). The answer is measured, not derived: `tokenizers`
 * 0.23.2's `BertWordPieceTokenizer` (the Rust normalizer the pinned `tokenizer.json` names) was asked about `a<c>b` for every code point
 * of Unicode with the flag on and off, and the 81,264 that differ lie in exactly these seven ranges. The Python reference of BERT (and
 * the tables of this class's first version) say the fifth block of Extension E begins at U+2B820; the Rust normalizer begins it at
 * U+2B920, so the 256 code points U+2B820 to U+2B91F are letters of an ordinary word there.
 */
class BertChineseRangesTest {
    private val tokenizer = BertWordPiece(s_["[PAD]", "[UNK]", "[CLS]", "[SEP]", "[MASK]", "a", "b"])

    private val ranges = listOf(
        0x3400..0x4dbf, 0x4e00..0x9fff, 0xf900..0xfaff, 0x20000..0x2a6df, 0x2a700..0x2b81f, 0x2b920..0x2ceaf, 0x2f800..0x2fa1f,
    )

    /** `a<c>b` is three words (a, the character, b) when the character is split off, and one unknown word when it is not. */
    private fun splitOff(cp: Int): Boolean = tokenizer.sentence("a" + BertWordPiece.scalarString(cp) + "b").ids.size == 5

    @Test fun everyBoundaryOfTheNormalizersSevenRangesIsWhereTokenizersPutsIt() {
        val wrong = ArrayList<String>()
        for (range in ranges) {
            for ((cp, expected) in listOf(range.first - 1 to false, range.first to true, range.last to true, range.last + 1 to false)) {
                if (splitOff(cp) != expected) wrong += "U+${cp.toString(16).uppercase()} should ${if (expected) "" else "not "}be split off"
            }
        }
        assertTrue(wrong.isEmpty(), "${wrong.size} of ${ranges.size * 4} boundary code points differ from tokenizers 0.23.2: $wrong")
    }

    @Test fun theWholeOfTheBlockTokenizersSkipsIsOrdinaryText() {
        val split = (0x2b820..0x2b91f).filter { splitOff(it) }
        assertTrue(split.isEmpty(), "${split.size} of 256 code points U+2B820 to U+2B91F are split off; tokenizers leaves them in the word")
    }
}
