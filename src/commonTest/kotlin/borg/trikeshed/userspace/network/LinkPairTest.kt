package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** The test link: two ends back to back, and what a test may do to a frame between them. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkPairTest {
    @Test
    fun aFrameArrivesAfterEachDelayItIsGivenSoIsLostDuplicatedOrOvertaken() = runTest {
        val pair = LinkPair.open(this, GUEST_STATION j GATEWAY_STATION) { _, frame ->
            when (frame[0].toInt()) {
                1 -> emptySeries()
                2 -> s_[1.milliseconds, 2.milliseconds]
                3 -> s_[9.milliseconds]
                else -> s_[3.milliseconds]
            }
        }
        val arrived = mutableListOf<String>()
        val reader = launch { for (frame in pair.ends.b.rx) arrived += "$currentTime ${frame.hex}" }
        for (frame in s_["0155", "0255", "0355", "0455"].view) pair.ends.a.tx.send(hex(frame))
        delay(20.milliseconds)
        pair.drain()
        reader.join()
        assertEquals(_l["1 0255", "2 0255", "3 0455", "9 0355"], arrived)
        assertTrue(pair.supervisor.isCompleted)
    }

    @Test
    fun aFrameIsCopiedWhereThePairWritesItAndNotReadAgain() = runTest {
        val pair = LinkPair.open(this, GUEST_STATION j GATEWAY_STATION)
        val room = hex(ICMP_ECHO).toArray()
        var reads = 0
        pair.ends.a.tx.send(room.size j { i: Int -> reads++; room[i] })
        val received = pair.ends.b.rx.receive()
        assertEquals(room.size, reads)
        room.fill(0)
        assertEquals(ICMP_ECHO, received.hex)
        assertEquals(room.size, reads)
        pair.drain()
    }

    @Test
    fun aFrameThatCannotBeReadIsCountedAndTheNextIsCarried() = runTest {
        val pair = LinkPair.open(this, GUEST_STATION j GATEWAY_STATION)
        // a frame whose room its owner took back before the pair wrote it
        val gone: Series<Byte> = 60 j { _: Int -> throw IllegalStateException("its room was given back") }
        pair.ends.a.tx.send(gone)
        pair.ends.a.tx.send(hex(ICMP_ECHO))
        assertEquals(ICMP_ECHO, pair.ends.b.rx.receive().hex)
        assertEquals(1L, pair.discards)
        assertTrue(pair.carriers.a.isActive)
        pair.drain()
        assertTrue(pair.carriers.a.isCompleted && !pair.carriers.a.isCancelled)
    }

    @Test
    fun anEndWithNoRoomTakesNoFrameAndAnEndGivenUpHearsNoMore() = runTest {
        val pair = LinkPair.open(this, GUEST_STATION j GATEWAY_STATION, capacity = 2)
        for (frame in s_["0155", "0255", "0355"].view) {
            pair.ends.a.tx.send(hex(frame))
            runCurrent()
        }
        assertEquals(1L, pair.discards)
        pair.ends.b.tx.close()
        runCurrent()
        assertEquals("0155", pair.ends.b.rx.receive().hex)
        assertEquals("0255", pair.ends.b.rx.receive().hex)
        assertTrue(pair.ends.b.rx.receiveCatching().isClosed)
        pair.ends.a.tx.send(hex("0455"))
        runCurrent()
        assertEquals(2L, pair.discards)
        assertFalse(pair.supervisor.isCompleted)
        pair.drain()
        assertTrue(pair.supervisor.isCompleted)
        assertFalse(pair.ends.a.tx.trySend(hex("0555")).isSuccess)
    }
}
