@file:OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)

package borg.trikeshed.userspace.network

import borg.trikeshed.collections.*
import borg.trikeshed.context.Drain
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.selects.*
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.TimeSource

/** A datagram that draws an error, and the error's (type, code). */
typealias IcmpError = Join<Twin<Int>, IpRecv>

/** An echo's answer: the time it took, and the datagram that carried the echo reply. */
typealias EchoAnswer = Join<Duration, Ipv4Datagram>

/** An echo a caller asks for: where to, what it carries, how long its reply is waited for, and where the answer goes. */
class Echo(
    val destination: InAddr, val identifier: Int, val sequenceNumber: Int, val timeToLive: Int, val data: Series<Byte>,
    val limit: Duration, val answer: CompletableDeferred<EchoAnswer?>,
)

/** An echo sent and not yet answered, by its [echoKey]: when it was sent, and when it is given up. */
class EchoWait(val key: Int, val sent: Duration, val expires: Duration, val answer: CompletableDeferred<EchoAnswer?>)

/** What matches an echo reply to its echo: the identifier and the sequence number, 16 bits each (RFC 792). */
fun echoKey(identifier: Int, sequenceNumber: Int): Int = ((identifier and 0xffff) shl 16) or (sequenceNumber and 0xffff)

/**
 * The Internet Control Message Protocol (RFC 792) of one host.
 *
 * One [worker] reads three channels. [input] carries the ICMP datagrams IP delivered: an echo is answered with an echo
 * reply of the same identifier, sequence number and data, from the address it was sent to; an echo reply completes
 * the [Echo] that is waiting for its identifier and sequence number; an error is counted. [errors] carries datagrams
 * that draw an error, each answered, within RFC 1122 3.2.2's limits, with a message quoting its header and 8 bytes.
 * [echoes] carries what callers ask to be sent. Everything goes out through [ip].
 *
 * The echoes waiting are in key order and found by bisect; their deadlines are a heap. The counters are RFC 1213's
 * icmp group, by its names.
 */
class IcmpElement(
    parent: CoroutineScope,
    val timeSource: TimeSource,
    val ip: SendChannel<IpSend>,
    capacity: Int = 64,
) : CoroutineContext.Element, Drain {
    companion object Key : CoroutineContext.Key<IcmpElement> {
        fun open(scope: CoroutineScope, timeSource: TimeSource, ip: SendChannel<IpSend>, capacity: Int = 64): IcmpElement =
            IcmpElement(scope, timeSource, ip, capacity)

        /** How much of a datagram's data an error quotes after its header (RFC 792). */
        const val QUOTED_BYTES = 8
    }

    override val key: CoroutineContext.Key<*> get() = Key

    val supervisor: CompletableJob = SupervisorJob(parent.coroutineContext[Job])
    val scope = CoroutineScope(parent.coroutineContext + supervisor + this)
    val epoch = timeSource.markNow()

    /** The time since this element was opened: what an echo's time and deadline are counted in. */
    val now: Duration get() = epoch.elapsedNow()

    /** The ICMP datagrams IP delivered. */
    val input = Channel<IpRecv>(capacity)

    /** The datagrams that draw an error. */
    val errors = Channel<IcmpError>(capacity)

    /** The echoes callers ask for. Admission is the send; a closed channel admits nothing. */
    val echoes = Channel<Echo>(capacity)

    val waits = SortedSeries<EchoWait> { a, b -> a.key.compareTo(b.key) }

    /** The waits' deadlines, soonest first. */
    var timers = MinHeap(16)

    var icmpInMsgs = 0L
    var icmpInErrors = 0L
    var icmpInDestUnreachs = 0L
    var icmpInTimeExcds = 0L
    var icmpInEchos = 0L
    var icmpInEchoReps = 0L
    var icmpOutMsgs = 0L
    var icmpOutErrors = 0L
    var icmpOutDestUnreachs = 0L
    var icmpOutTimeExcds = 0L
    var icmpOutEchos = 0L
    var icmpOutEchoReps = 0L

    /**
     * Each turn begins with the waits whose time is up. When its channels are closed and emptied no reply can come:
     * every echo still waiting is answered with none. However it ends, it leaves its channels closed and no echo
     * unanswered, one admitted and not yet taken up included.
     */
    val worker: Job = scope.launch {
        try {
            while (true) {
                if (timers.size > 0) expire()
                val receiving = !input.isClosedForReceive
                val reporting = !errors.isClosedForReceive
                val asking = !echoes.isClosedForReceive
                if (!receiving && !reporting && !asking) break
                select<Unit> {
                    if (receiving) input.onReceiveCatching { it.getOrNull()?.let { (datagram, broadcast) -> receive(datagram, broadcast) } }
                    if (reporting) errors.onReceiveCatching { it.getOrNull()?.let { (kind, offending) -> error(kind.a, kind.b, offending.a, offending.b) } }
                    if (asking) echoes.onReceiveCatching { it.getOrNull()?.let { asked -> echo(asked) } }
                    if (timers.size > 0) onTimeout(timers.minKey.nanoseconds - now) {}
                }
            }
        } finally {
            echoes.close()
            errors.close()
            input.close()
            while (true) (echoes.tryReceive().getOrNull() ?: break).answer.complete(null)
            for (wait in waits) wait.answer.complete(null)
        }
    }

    /**
     * An echo to [destination] and its answer: the reply's datagram and the time from the send to it, or null when
     * none came within [limit]. [data] is read when the link writes the frame. Refused, by the exception a closed
     * channel throws, once the element is drained. The answer is a child of [supervisor], as every admitted piece of
     * work is: a drain joins it, and when the stack's parent fails it is cancelled with the stack, and so is the wait
     * for it.
     */
    suspend fun echo(
        destination: Ipv4, identifier: Int, sequenceNumber: Int, data: Series<Byte>, limit: Duration,
        timeToLive: Int = IpElement.TIME_TO_LIVE,
    ): EchoAnswer? {
        val answer = CompletableDeferred<EchoAnswer?>(supervisor)
        try {
            echoes.send(Echo(destination.toSeries().inAddr, identifier, sequenceNumber, timeToLive, data, limit, answer))
        } catch (refused: Throwable) {
            answer.cancel()
            throw refused
        }
        return answer.await()
    }

    /** An echo goes out and its wait begins; one whose identifier and sequence number are already waited for is answered with none. */
    fun echo(echo: Echo) {
        val key = echoKey(echo.identifier, echo.sequenceNumber)
        val at = waits.bisect { it.key.compareTo(key) }
        val message = icmpMessage(IcmpMessage.ECHO, 0, echo.identifier, echo.sequenceNumber, echo.data)
        if (at < waits.size && waits[at].key == key || !send(0, echo.destination, echo.timeToLive, message)) {
            echo.answer.complete(null)
            return
        }
        icmpOutEchos++
        val sent = now
        waits.append(EchoWait(key, sent, sent + echo.limit, echo.answer))
        timers = timers.withRoom()
        timers.push((sent + echo.limit).inWholeNanoseconds, key.toLong())
    }

    /** The waits whose time is up are answered with none. */
    fun expire() {
        val now = now
        while (timers.size > 0 && timers.minKey <= now.inWholeNanoseconds) {
            val key = timers.minPayload.toInt()
            timers.popMin()
            val at = waits.bisect { it.key.compareTo(key) }
            if (at < waits.size && waits[at].key == key && waits[at].expires <= now) waits.removeAt(at).answer.complete(null)
        }
    }

    /** RFC 792's messages as they arrive. One that came by broadcast is ignored, as NOS ignores it (icmp.c:60-65) and RFC 1122 3.2.2.6 allows. */
    fun receive(datagram: Ipv4Datagram, broadcast: Boolean) {
        icmpInMsgs++
        val message = IcmpMessage(datagram.payload)
        if (broadcast || !message.valid) { icmpInErrors++; return }
        when (message.type) {
            IcmpMessage.ECHO -> {
                icmpInEchos++
                val reply = icmpMessage(IcmpMessage.ECHO_REPLY, 0, message.identifier, message.sequenceNumber, message.payload)
                if (send(datagram.destinationAddress.inAddr, datagram.sourceAddress.inAddr, IpElement.TIME_TO_LIVE, reply)) icmpOutEchoReps++
            }
            IcmpMessage.ECHO_REPLY -> {
                icmpInEchoReps++
                val key = echoKey(message.identifier, message.sequenceNumber)
                val at = waits.bisect { it.key.compareTo(key) }
                if (at < waits.size && waits[at].key == key) waits.removeAt(at).let { it.answer.complete(now - it.sent j datagram) }
            }
            IcmpMessage.DESTINATION_UNREACHABLE -> icmpInDestUnreachs++
            IcmpMessage.TIME_EXCEEDED -> icmpInTimeExcds++
        }
    }

    /**
     * An error about [offending], sent to its source and quoting its header and the first 8 bytes of its data. RFC
     * 1122 3.2.2 has none sent about an ICMP error, about a datagram that came by broadcast or for a multicast
     * address, about a fragment other than the first, or to a source that is not one host: 0.0.0.0, 127.0.0.0/8, a
     * multicast or class E address, the limited broadcast.
     */
    fun error(type: Int, code: Int, offending: Ipv4Datagram, broadcast: Boolean) {
        val source = offending.sourceAddress.inAddr
        val data = offending.payload
        if (broadcast || offending.fragmentOffset != 0 || offending.destinationAddress.inAddr ushr 28 == 14L ||
            source == 0L || source ushr 24 == 127L || source ushr 28 >= 14L ||
            offending.protocol == Ipv4Datagram.ICMP && (data.size == 0 || IcmpMessage(data).error)
        ) return
        val message = icmpMessage(type, code, 0, 0, offending.header + data[0 until minOf(QUOTED_BYTES, data.size)])
        if (!send(0, source, IpElement.TIME_TO_LIVE, message)) return
        when (type) {
            IcmpMessage.DESTINATION_UNREACHABLE -> icmpOutDestUnreachs++
            IcmpMessage.TIME_EXCEEDED -> icmpOutTimeExcds++
        }
    }

    /** Whether IP took the message. */
    fun send(source: InAddr, destination: InAddr, timeToLive: Int, message: Series<Byte>): Boolean {
        val taken = ip.trySend(IpSend(source, destination, Ipv4Datagram.ICMP, timeToLive, message)).isSuccess
        if (taken) icmpOutMsgs++ else icmpOutErrors++
        return taken
    }

    override suspend fun drain() {
        echoes.close()
        errors.close()
        input.close()
        worker.join()
        supervisor.complete()
        supervisor.join()
    }
}
