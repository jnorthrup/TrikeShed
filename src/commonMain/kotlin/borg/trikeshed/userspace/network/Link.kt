package borg.trikeshed.userspace.network

import borg.trikeshed.context.Drain
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

/**
 * An interface's way to its medium: Ethernet II frames, whole, with neither preamble nor frame check sequence, each
 * carrying at most [mtu] bytes after its header. A frame [rx] hands up is never written again, so slices of it may be
 * held. A frame sent into [tx] is read once, when the link writes it. Closing [tx] gives the link up: what was sent is
 * written, and then the link closes [rx].
 */
class Link(val mac: Mac, val mtu: Int, val rx: ReceiveChannel<Series<Byte>>, val tx: SendChannel<Series<Byte>>)

/**
 * Two [Link]s back to back in memory: what one end sends the other receives. For each frame an end sends, [arrival]
 * says after what delays it reaches the other end: none loses it, more than one duplicates it, and a frame given less
 * delay than one sent before it overtakes it. An end with no room takes no frame, as a full receive ring takes none.
 */
class LinkPair(
    parent: CoroutineScope,
    macs: Twin<Mac>,
    mtu: Int,
    capacity: Int,
    val arrival: (end: Int, frame: Series<Byte>) -> Series<Duration>,
) : CoroutineContext.Element, Drain {
    companion object Key : CoroutineContext.Key<LinkPair> {
        fun open(
            scope: CoroutineScope,
            macs: Twin<Mac>,
            mtu: Int = 1500,
            capacity: Int = 64,
            arrival: (end: Int, frame: Series<Byte>) -> Series<Duration> = { _, _ -> s_[Duration.ZERO] },
        ): LinkPair = LinkPair(scope, macs, mtu, capacity, arrival)
    }

    override val key: CoroutineContext.Key<*> get() = Key

    val supervisor: CompletableJob = SupervisorJob(parent.coroutineContext[Job])
    val scope = CoroutineScope(parent.coroutineContext + supervisor + this)

    /** What each end has sent and the pair has not yet written. */
    val sent: Twin<Channel<Series<Byte>>> = Channel<Series<Byte>>(capacity) j Channel(capacity)

    /** What has reached each end and it has not yet taken. */
    val received: Twin<Channel<Series<Byte>>> = Channel<Series<Byte>>(capacity) j Channel(capacity)

    /** End 0 and end 1. */
    val ends: Twin<Link> = Link(macs.a, mtu, received.a, sent.a) j Link(macs.b, mtu, received.b, sent.b)

    /** Frames that reached an end which had no room, or had been given up, and frames that could not be read to be written. */
    var discards = 0L

    val carriers: Twin<Job> = carrier(0, sent.a, received.b, received.a) j carrier(1, sent.b, received.a, received.b)

    /**
     * End [end]'s frames, each copied where it is written and then on its way to the [far] end for as long as
     * [arrival] says. A frame is first read here, so here is where one that cannot be read is found: it is counted and
     * the next is taken. When the end closes its [tx] it has given the link up, and its own [near] side is closed;
     * however the carrier ends, both are left closed.
     */
    fun carrier(end: Int, tx: ReceiveChannel<Series<Byte>>, far: SendChannel<Series<Byte>>, near: SendChannel<Series<Byte>>): Job =
        scope.launch {
            try {
                for (frame in tx) {
                    val written = try {
                        frame.toArray().toSeries()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (unreadable: Exception) {
                        discards++
                        continue
                    }
                    for (after in arrival(end, written).view) launch {
                        delay(after)
                        if (!far.trySend(written).isSuccess) discards++
                    }
                }
            } finally {
                tx.cancel()
                near.close()
            }
        }

    /** Both ends are given up; a frame still on its way arrives at a closed end and is counted. */
    override suspend fun drain() {
        sent.a.close()
        sent.b.close()
        carriers.a.join()
        carriers.b.join()
        supervisor.complete()
        supervisor.join()
    }
}

/**
 * IEEE 802.3's repeater, in memory: any number of [Link]s, its [members], and what one sends every other receives. For
 * each frame a member sends and each other member, [arrival], told which sent it and which is to receive it, says
 * after what delays it reaches that one: none loses it there, more than one duplicates it, and a frame given less delay
 * than one sent before it overtakes it. A member with no room takes no frame, as a full receive ring takes none.
 */
class Repeater(
    parent: CoroutineScope,
    macs: Series<Mac>,
    mtu: Int,
    capacity: Int,
    val arrival: (sender: Int, receiver: Int, frame: Series<Byte>) -> Series<Duration>,
) : CoroutineContext.Element, Drain {
    companion object Key : CoroutineContext.Key<Repeater> {
        fun open(
            scope: CoroutineScope,
            macs: Series<Mac>,
            mtu: Int = 1500,
            capacity: Int = 64,
            arrival: (sender: Int, receiver: Int, frame: Series<Byte>) -> Series<Duration> = { _, _, _ -> s_[Duration.ZERO] },
        ): Repeater = Repeater(scope, macs, mtu, capacity, arrival)
    }

    override val key: CoroutineContext.Key<*> get() = Key

    val supervisor: CompletableJob = SupervisorJob(parent.coroutineContext[Job])
    val scope = CoroutineScope(parent.coroutineContext + supervisor + this)

    /** What each member has sent and the repeater has not yet written. */
    val sent: Series<Channel<Series<Byte>>> = (macs α { Channel<Series<Byte>>(capacity) }).toArray().toSeries()

    /** What has reached each member and it has not yet taken. */
    val received: Series<Channel<Series<Byte>>> = (macs α { Channel<Series<Byte>>(capacity) }).toArray().toSeries()

    val members: Series<Link> = (macs.size j { member: Int -> Link(macs[member], mtu, received[member], sent[member]) }).toArray().toSeries()

    /** Frames that reached a member which had no room, or had given the repeater up, and frames that could not be read to be written. */
    var discards = 0L

    val carriers: Series<Job> = ((0 until macs.size).toSeries() α { carrier(it) }).toArray().toSeries()

    /**
     * Member [sender]'s frames, each copied where it is written and then on its way to every other member for as long
     * as [arrival] says. A frame that cannot be read is counted and the next is taken. When the member closes its
     * [Link.tx] it has given the repeater up, and what reaches it is closed; however the carrier ends, both are left
     * closed.
     */
    fun carrier(sender: Int): Job = scope.launch {
        try {
            for (frame in sent[sender]) {
                val written = try {
                    frame.toArray().toSeries()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (unreadable: Exception) {
                    discards++
                    continue
                }
                for (receiver in 0 until received.size) if (receiver != sender) for (after in arrival(sender, receiver, written).view) launch {
                    delay(after)
                    if (!received[receiver].trySend(written).isSuccess) discards++
                }
            }
        } finally {
            sent[sender].cancel()
            received[sender].close()
        }
    }

    /** Every member is given up; a frame still on its way arrives at a closed member and is counted. */
    override suspend fun drain() {
        for (tx in sent.view) tx.close()
        for (carrier in carriers.view) carrier.join()
        supervisor.complete()
        supervisor.join()
    }
}
