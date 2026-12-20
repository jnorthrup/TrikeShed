package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** ICMP through the pair: the gateway stack at end 1 answering literal frames, and two stacks asking each other. */
@OptIn(ExperimentalCoroutinesApi::class)
class IcmpElementTest {
    @Test
    fun anEchoIsAnsweredToItsSourceOnceItsStationIsResolved() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val guest = pair.ends.a.tx
        guest.send(hex(ICMP_ECHO))
        delay(100.milliseconds)
        assertEquals(_l["0 $ICMP_ECHO", "1 $GATEWAY_ARP_REQUEST"], frames)
        guest.send(hex(GUEST_ARP_REPLY))
        delay(100.milliseconds)
        assertEquals(_l["0 $ICMP_ECHO", "1 $GATEWAY_ARP_REQUEST", "0 $GUEST_ARP_REPLY", "1 $ECHO_REPLY_FIRST"], frames)
        assertEquals(1L, gateway.icmp.icmpInMsgs)
        assertEquals(1L, gateway.icmp.icmpInEchos)
        assertEquals(1L, gateway.icmp.icmpOutEchoReps)
        assertEquals(1L, gateway.icmp.icmpOutMsgs)
        gateway.drain()
        pair.drain()
    }

    @Test
    fun anEchoThatCameByBroadcastOrWithABadChecksumIsCountedAndNotAnswered() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val guest = pair.ends.a.tx
        guest.send(hex(ARP_REQUEST))
        guest.send(EthernetFrame.BROADCAST + hex(ICMP_ECHO)[6 until 60])
        guest.send(hex(ICMP_ECHO).patched(14 + 20 + 12, 0x22))
        delay(100.milliseconds)
        assertEquals(2L, gateway.icmp.icmpInMsgs)
        assertEquals(2L, gateway.icmp.icmpInErrors)
        assertEquals(0L, gateway.icmp.icmpOutMsgs)
        assertEquals(_l["1 $ARP_REPLY"], frames.filter { it.startsWith("1 ") })
        gateway.drain()
        pair.drain()
    }

    @Test
    fun anEchoReplyAnswersOnlyTheEchoOfItsIdentifierAndSequenceNumber() = runTest {
        val frames = mutableListOf<String>()
        val pair = wire(frames)
        val guest = stack(pair.ends.a, GUEST_PREFIX)
        val gateway = stack(pair.ends.b, GATEWAY_PREFIX)
        val slow = async { guest.icmp.echo(ipv4("10.0.2.99"), 0x4e4f, 1, emptySeries(), 2.seconds) }
        val same = async { guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 1, emptySeries(), 2.seconds) }
        val other = async { guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 2, hex("6b61397121"), 2.seconds) }
        // the second asks for an identifier and sequence number already waited for: answered with none, and never sent
        assertNull(same.await())
        assertEquals(0L, currentTime)
        val answer = other.await()!!
        assertEquals(20.milliseconds, answer.a)
        assertEquals("0a000202", answer.b.sourceAddress.hex)
        assertEquals(2, IcmpMessage(answer.b.payload).sequenceNumber)
        assertEquals("6b61397121", IcmpMessage(answer.b.payload).payload.hex)
        assertNull(slow.await())
        assertEquals(2000L, currentTime)
        assertEquals(2L, guest.icmp.icmpOutEchos)
        assertEquals(1L, guest.icmp.icmpInEchoReps)
        assertEquals(0, guest.icmp.waits.size)
        // once answered or given up, the identifier and sequence number may be asked again
        assertNotNull(guest.icmp.echo(ipv4("10.0.2.2"), 0x4e4f, 1, emptySeries(), 2.seconds))
        guest.drain()
        gateway.drain()
        pair.drain()
    }
}
