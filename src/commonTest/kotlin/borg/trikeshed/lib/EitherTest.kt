package borg.trikeshed.lib

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An [Either] is a left or a right of the value it holds, and each combinator keeps the side and applies its function to its own side only.
 * The model is a side and a value, and every combinator is checked against it over both sides and a function that answers a value.
 * A null value is another matter: the sides are read as `leftOrNull != null`, so `Either.left(null)` is no left and `fold` over it throws
 * (a gap, C79: every caller in `src` stores a String or an Int, and none maps to null); the last test pins what it does today.
 */
class EitherTest {
    private data class Model(val left: Boolean, val value: Any?)

    private fun model(e: Either<*, *>): Model = if (e.isLeft) Model(true, e.leftOrNull) else Model(false, e.rightOrNull)

    private val eithers: List<Pair<Model, Either<Any?, Any?>>> = listOf("a", "", "z").map { Model(true, it) to Either.left<Any?, Any?>(it) } +
        listOf(1, 0, -1).map { Model(false, it) to Either.right<Any?, Any?>(it) }

    @Test
    fun theSideIsWhichFactoryMadeIt() {
        for ((m, e) in eithers) {
            assertEquals(m.left, e.isLeft, "isLeft of $m")
            assertEquals(!m.left, e.isRight, "isRight of $m")
            assertEquals(m, model(e), "$m")
        }
    }

    @Test
    fun foldTakesTheBranchOfItsSideAndAnswersWhatTheBranchAnswers() {
        for ((m, e) in eithers) {
            assertEquals(if (m.left) "L:${m.value}" else "R:${m.value}", e.fold({ "L:$it" }, { "R:$it" }), "fold $m")
            assertEquals(if (m.left) 1 else 2, e.fold({ 1 }, { 2 }), "fold $m")
        }
    }

    @Test
    fun theCombinatorsKeepTheSideAndApplyTheirFunctionToTheirOwnSideOnly() {
        for ((m, e) in eithers) for (answer in listOf<Any?>("x", 7)) {
            assertEquals(if (m.left) Model(true, answer) else m, model(e.mapLeft { answer }), "mapLeft -> $answer of $m")
            assertEquals(if (m.left) m else Model(false, answer), model(e.mapRight { answer }), "mapRight -> $answer of $m")
            assertEquals(model(e.mapRight { answer }), model(e.map { answer }), "map is mapRight of $m")
            assertEquals(if (m.left) Model(false, answer) else m, model(e.flatMapLeft { Either.right<Any?, Any?>(answer) }), "flatMapLeft -> right $answer of $m")
            assertEquals(if (m.left) Model(true, answer) else m, model(e.flatMapLeft { Either.left<Any?, Any?>(answer) }), "flatMapLeft -> left $answer of $m")
            assertEquals(if (m.left) m else Model(true, answer), model(e.flatMapRight { Either.left<Any?, Any?>(answer) }), "flatMapRight -> left $answer of $m")
            assertEquals(if (m.left) m else Model(false, answer), model(e.flatMapRight { Either.right<Any?, Any?>(answer) }), "flatMapRight -> right $answer of $m")
        }
    }

    @Test
    fun aFunctionOfTheOtherSideIsNeverCalled() {
        // each of the five operations calls the function of the side the value holds, and the other side's not at all:
        // on a left, mapLeft, flatMapLeft and fold; on a right, mapRight, flatMapRight and fold: 3 calls a value
        for ((m, e) in eithers) {
            var calls = 0
            var other = 0
            if (m.left) {
                e.mapLeft { calls++; it }
                e.mapRight { other++; it }
                e.flatMapLeft { calls++; Either.left<Any?, Any?>(it) }
                e.flatMapRight { other++; Either.right<Any?, Any?>(it) }
            } else {
                e.mapLeft { other++; it }
                e.mapRight { calls++; it }
                e.flatMapLeft { other++; Either.left<Any?, Any?>(it) }
                e.flatMapRight { calls++; Either.right<Any?, Any?>(it) }
            }
            e.fold({ if (m.left) calls++ else other++ }, { if (m.left) other++ else calls++ })
            assertEquals(3, calls, "the functions of its own side, for $m")
            assertEquals(0, other, "the functions of the other side, for $m")
        }
    }

    @Test
    fun aNullValueIsNoSideAndFoldOverItThrowsToday() {
        val left = Either.left<String?, Int?>(null)
        val right = Either.right<String?, Int?>(null)
        assertEquals(listOf(false, false, false, false), listOf(left.isLeft, left.isRight, right.isLeft, right.isRight))
        assertTrue(runCatching { left.fold({ 1 }, { 2 }) }.exceptionOrNull() is NullPointerException)
        assertTrue(runCatching { Either.left<String, Int>("a").mapLeft<String?> { null }.fold({ 1 }, { 2 }) }.exceptionOrNull() is NullPointerException)
    }
}
