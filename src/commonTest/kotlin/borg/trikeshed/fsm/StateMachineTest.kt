package borg.trikeshed.fsm

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `StateMachine.replay` of StateMachine.kt: the state a series of events leads to, taken from the left; `onExit` of the old state and `onEnter` of the
 * new one fire, in that order, when an event changes the state and not when it leaves it as it was. The file says nothing of the initial state's
 * `onEnter`; the log of these tests shows that `replay` does not call it (the machine starts in its initial state and is not entered into it).
 */
class StateMachineTest {
    private enum class Light : State { RED, GREEN, YELLOW }
    private enum class Tick : Event { NEXT, STAY }

    private val after = mapOf(Light.RED to Light.GREEN, Light.GREEN to Light.YELLOW, Light.YELLOW to Light.RED)

    private fun lights(log: MutableList<String>) = StateMachine<Light, Tick>(
        initialState = Light.RED,
        transitions = { state, tick -> if (tick == Tick.NEXT) after.getValue(state) else state },
        onEnter = { log += "enter $it" },
        onExit = { log += "exit $it" },
    )

    private fun ticks(vararg t: Tick): Series<Tick> = t.toList().toSeries()

    @Test
    fun noEventsLeavesTheInitialStateAndCallsNothing() {
        val log = ArrayList<String>()
        assertEquals(Light.RED, lights(log).replay(ticks()))
        assertEquals(emptyList(), log)
    }

    @Test
    fun eachChangeExitsTheOldStateThenEntersTheNewOne() {
        val log = ArrayList<String>()
        assertEquals(Light.YELLOW, lights(log).replay(ticks(Tick.NEXT, Tick.NEXT)))
        assertEquals(listOf("exit RED", "enter GREEN", "exit GREEN", "enter YELLOW"), log)
    }

    @Test
    fun anEventThatLeavesTheStateAsItWasCallsNothing() {
        val log = ArrayList<String>()
        assertEquals(Light.RED, lights(log).replay(ticks(Tick.STAY, Tick.STAY)))
        assertEquals(emptyList(), log)
        log.clear()
        assertEquals(Light.GREEN, lights(log).replay(ticks(Tick.STAY, Tick.NEXT, Tick.STAY)))
        assertEquals(listOf("exit RED", "enter GREEN"), log)
    }

    @Test
    fun aFullTurnComesBackToTheStateItLeftAndStillCallsForEachMove() {
        val log = ArrayList<String>()
        assertEquals(Light.RED, lights(log).replay(ticks(Tick.NEXT, Tick.NEXT, Tick.NEXT)))
        assertEquals(listOf("exit RED", "enter GREEN", "exit GREEN", "enter YELLOW", "exit YELLOW", "enter RED"), log)
    }

    private data class Word(val text: String) : State
    private data class Letter(val c: Char) : Event

    @Test
    fun theEventsAreAppliedFromTheLeft() {
        val machine = StateMachine<Word, Letter>(Word(""), { word, letter -> Word(word.text + letter.c) })
        assertEquals(Word("abc"), machine.replay(listOf(Letter('a'), Letter('b'), Letter('c')).toSeries()))
    }

    @Test
    fun theDefaultCallbacksDoNothingAndTheMachineIsReusable() {
        val machine = StateMachine<Light, Tick>(Light.RED, { state, tick -> if (tick == Tick.NEXT) after.getValue(state) else state })
        assertEquals(Light.GREEN, machine.replay(ticks(Tick.NEXT)))
        assertEquals(Light.GREEN, machine.replay(ticks(Tick.NEXT)), "a second replay starts again from the initial state")
    }
}
