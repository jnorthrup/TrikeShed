package borg.trikeshed.lib

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * byteLineSequence's coroutine (a suspend lambda, written by kir's JVM backend under -PmlnixFrontEnd and reshaped by Son's
 * stage 1) against a plain split of the same bytes: every line, its offset and bytes, in order, for random and edge arrays.
 */
class ByteLineSequenceTest {
    fun expected(b: ByteArray): String {
        val sb = StringBuilder(); var start = 0
        for (i in b.indices) if (b[i] == '\n'.code.toByte()) { sb.append(start).append(':').append(b.copyOfRange(start, i + 1).contentToString()).append(';'); start = i + 1 }
        if (start < b.size) sb.append(start).append(':').append(b.copyOfRange(start, b.size).contentToString()).append(';')
        return sb.toString()
    }

    @Test fun linesAgree() {
        val rnd = kotlin.random.Random(11)
        var wrong = 0
        for (t in 0 until 400) {
            val b = ByteArray(if (t < 8) t else rnd.nextInt(200)) { if (rnd.nextInt(4) == 0) '\n'.code.toByte() else rnd.nextInt(256).toByte() }
            if (t == 3) b.fill('\n'.code.toByte())
            val seq = StringBuilder(); for (j in byteLineSequence(b)) seq.append(j.a).append(':').append(j.b.contentToString()).append(';')
            val itr = StringBuilder(); for (j in byteLineIterable(b)) { itr.append(j.a).append(':').append((0 until j.b.size).toSeries().α { j.b[it] }.toList()).append(';') }
            if (seq.toString() != expected(b) || itr.toString() != expected(b)) wrong++
        }
        assertEquals(0, wrong)
    }
}
