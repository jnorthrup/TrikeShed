package borg.trikeshed.cursor.query

import borg.trikeshed.cursor.IOMemento
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * The memento a computed column's value answers to. A number answers to what it holds: on Kotlin/JS `is Int` is true of a fraction, a number
 * beyond the Int range, NaN and an infinity, and a computed column of 0.5 was typed `IoInt`.
 */
class MementoOfTest {
    @Test
    fun aNumberAnswersToWhatItHolds() {
        for (n in listOf(0, 1, -7, 255, Int.MAX_VALUE, Int.MIN_VALUE)) assertEquals(IOMemento.IoInt, mementoOf(n), "$n")
        for (n in listOf(3L, -3L, 1L shl 40, Long.MAX_VALUE)) assertEquals(IOMemento.IoLong, mementoOf(n), "$n")
        for (x in listOf(0.5, -2.5, 0.1, 3.14, 1e-9, 4294967296.5, 1e10, -1e10, 1e300, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY))
            assertEquals(IOMemento.IoDouble, mementoOf(x), "$x")
        assertNotEquals(IOMemento.IoInt, mementoOf(1.5f), "a Float with a fraction is not an Int")
    }

    @Test
    fun theOtherKindsAnswerAsTheyDid() {
        assertEquals(IOMemento.IoNothing, mementoOf(null))
        assertEquals(IOMemento.IoBoolean, mementoOf(true))
        assertEquals(IOMemento.IoString, mementoOf("s"))
        assertEquals(IOMemento.IoBytes, mementoOf(byteArrayOf(1)))
    }
}
