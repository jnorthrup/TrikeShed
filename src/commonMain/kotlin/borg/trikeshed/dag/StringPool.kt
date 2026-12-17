package borg.trikeshed.dag

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.collections.associative.LinearHashMap
import borg.trikeshed.lib.get
import borg.trikeshed.lib.size

/**
 * The Rete's string pool: one dense code per distinct String, so a hot table keyed by
 * field names, partition ids or activation ids compares Ints instead of hashing text.
 *
 * Codes are assigned in first-intern order from 0; a code is an index, not a
 * sentinel, so [text] of any code the pool returned reads back the same String.
 * The pool is not thread-safe: the Rete's writers are serialized by its write lock.
 */
class StringPool {
    private val byText = LinearHashMap<String, Int>()
    private val byCode = SeriesBuffer<String>()

    val size: Int get() = byCode.size

    /** The code of [text], interning it once. */
    fun code(text: String): Int = byText[text] ?: run {
        val c = byCode.size
        byCode += text
        byText[text] = c
        c
    }

    /** The String under [code]. */
    fun text(code: Int): String = byCode[code]
}
