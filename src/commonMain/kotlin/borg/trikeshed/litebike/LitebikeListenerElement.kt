@file:Suppress("UNCHECKED_CAST")

package borg.trikeshed.litebike

import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CompletableDeferred
import kotlin.coroutines.CoroutineContext
import borg.trikeshed.context.Drain
import borg.trikeshed.litebike.taxonomy.Protocol
import borg.trikeshed.litebike.taxonomy.ProtocolMark
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * LitebikeListenerElement — the CCEK multiprotocol listener, ported from
 * `../litebike/src/universal_listener.rs` + `reactor.rs`.
 *
 * The Rust shape, on wire-stable identifiers:
 *   pub fn register_channel(&self, protocol_id: u8, sender: Sender<ChannelMessage>)
 *   pub fn submit_read(&self, fd: RawFd, buf: &mut [u8], protocol_id: u8)
 *   pub fn submit_write(...)
 *   pub fn submit_batch(&self) -> io::Result<u64>
 *
 * The Kotlin shape, ported with the existing TrikeShed CCEK plumbing:
 *   - Lifecycle through the fanout worker and channel: [open] launches the
 *     worker, [close] closes the channel and cancels the supervisor.
 *   - Channel slots keyed by the byte-stable `Protocol.id` (Http=1,
 *     Socks5=2, ..., WebSocket=7).
 *   - `accept(bytes: ByteArray)` is the single inbound boundary.
 *   - Numeric IDs match litebike's `protocol_to_spec_id` exactly so the
 *     same wire table is honored on both sides of the FFI.
 *
 * This is the listener the JVM bind adapter hands bytes to. It does not
 * own a port; bind is platform-native (`JvmLitebikeBindAdapter` reads
 * from an `AsynchronousServerSocketChannel`). Zero NIO lives here.
 */
class LitebikeListenerElement(
    parentJob: Job? = null,
    val maxBatch: Int = 64,
) : CoroutineContext.Element, Drain {

    companion object Key : CoroutineContext.Key<LitebikeListenerElement>
    override val key: CoroutineContext.Key<LitebikeListenerElement> = Key
    val supervisor: CompletableJob = SupervisorJob(parentJob)
    /** The fanout worker, launched at [open]. */
    var worker: Job? = null

    /** Inbound wire-level message; the unit of fanout. */
    data class ChannelMessage(
        val protocolId: UByte,
        val sequenceId: Long,
        val payload: ByteArray,
        val respond: (suspend (ByteArray) -> Unit)? = null,
        /** Completed by the consumer after it no longer retains the request. */
        val completion: CompletableDeferred<Unit>? = null,
        /** The address of the machine that sent it, as the transport saw it (`127.0.0.1`, `203.0.113.9`, `::1`); null when it did not say. */
        val peer: String? = null,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other == null || this::class != other::class) return false

            other as ChannelMessage

            if (protocolId != other.protocolId) return false
            if (sequenceId != other.sequenceId) return false
            if (!payload.contentEquals(other.payload)) return false
            if (respond != other.respond) return false
            if (completion != other.completion) return false
            if (peer != other.peer) return false

            return true
        }

        override fun hashCode(): Int {
            var result = protocolId.hashCode()
            result = 31 * result + sequenceId.hashCode()
            result = 31 * result + payload.contentHashCode()
            result = 31 * result + (respond?.hashCode() ?: 0)
            result = 31 * result + (completion?.hashCode() ?: 0)
            result = 31 * result + (peer?.hashCode() ?: 0)
            return result
        }
    }

    /** Per-protocol inbox. Each registered worker drains via [ChannelWorkgroupSlot.consume]. */
    class ChannelWorkgroupSlot(val protocol: Protocol) {
        private val inbox: Channel<ChannelMessage> = Channel(Channel.BUFFERED, onUndeliveredElement = {
            it.completion?.complete(Unit)
        })

        /** Consume one message at a time; suspending when empty. */
        suspend fun consume(): ChannelMessage = inbox.receive()

        /** Try one message, non-blocking. */
        fun tryConsume(): ChannelMessage? = inbox.tryReceive().getOrNull()

        /** Suspend until a message arrives or the slot closes. */
        suspend fun offer(msg: ChannelMessage) { inbox.send(msg) }

        /** Close the slot. Outstanding sends will fail; consumers drain what's left. */
        fun close() { inbox.close() }

        /** Stop a removed slot and release ownership of its undelivered messages. */
        fun cancel() { inbox.cancel() }
    }

    // ── registry ──────────────────────────────────────────────────

    private val registryMutex: Mutex = Mutex()

    /** Map: protocol id (UByte) → slot. One slot per protocol; deterministic IDs. */
    private val registry: MutableMap<UByte, ChannelWorkgroupSlot> = mutableMapOf()
    private val mutableSubscribers: MutableList<CoroutineContext.Element> = mutableListOf()
    private val fanoutChannel = Channel<LitebikeFanoutEvent>(capacity = maxBatch)

    val fanoutSubscribers: List<CoroutineContext.Element>
        get() = mutableSubscribers.toList()

    fun subscribe(observer: CoroutineContext.Element) { mutableSubscribers.add(observer) }
    fun unsubscribe(observer: CoroutineContext.Element) { mutableSubscribers.remove(observer) }

    /**
     * Register a worker bound to a single protocol. Idempotent on
     * `protocol`. Returns the slot; callers consume via `slot.consume()`
     * (matching litebike's `register_channel(protocol_id, sender)` +
     * `consume_each`).
     */
    suspend fun register(protocol: Protocol): ChannelWorkgroupSlot = registryMutex.withLock {
        check(worker != null && !fanoutChannel.isClosedForSend) {
            "LitebikeListenerElement must be open before register()"
        }
        val existing = registry[protocol.id]
        if (existing != null) return@withLock existing
        val slot = ChannelWorkgroupSlot(protocol)
        registry[protocol.id] = slot
        slot
    }

    /** Ensure all known protocols are registered and no unknown protocols are present. */
    suspend fun verifyRegistry() = registryMutex.withLock {
        val registeredIds = registry.keys
        for (proto in Protocol.entries) {
            check(registeredIds.contains(proto.id)) { "Protocol ${proto.name} is not registered in LitebikeListenerElement" }
        }
        for (id in registeredIds) {
            check(Protocol.fromId(id) != null) { "Unknown protocol ID $id found in LitebikeListenerElement registry" }
        }
    }

    /** Drop the slot for [protocol.id]. */
    suspend fun unregister(protocol: Protocol) {
        val slot = registryMutex.withLock { registry.remove(protocol.id) }
        slot?.close()
    }

    // ── lifecycle overrides ───────────────────────────────────────

    suspend fun open() {
        if (worker == null && !fanoutChannel.isClosedForSend) {
            worker = CoroutineScope(currentCoroutineContext() + this + supervisor).launch {
                for (event in fanoutChannel) {
                    for (subscriber in fanoutSubscribers.toList()) {
                        if (subscriber is LitebikeFanoutEventSink) {
                            runCatching { subscriber.onLitebikeFanoutEvent(event) }
                        }
                    }
                }
            }
        }
    }

    /** Verify the registered slots of an open listener. */
    suspend fun activate() {
        if (worker != null && !fanoutChannel.isClosedForSend) verifyRegistry()
    }

    override suspend fun drain() = close()

    suspend fun close() {
        if (worker != null && !fanoutChannel.isClosedForSend) {
            supervisor.cancel()
            fanoutChannel.close()
            registryMutex.withLock {
                registry.values.forEach { it.close() }
                registry.clear()
                mutableSubscribers.clear()
            }
        }
    }

    // ── accept / dispatch ─────────────────────────────────────────

    private val sequenceCounter: kotlinx.coroutines.sync.Mutex = Mutex()
    private var sequence: Long = 0L

    private suspend fun nextSequenceId(): Long = sequenceCounter.withLock {
        sequence = if (sequence == Long.MAX_VALUE) 0L else sequence + 1L
        sequence
    }

    /**
     * R05 — pre-allocate a sequence id without emitting. The JVM bind
     * adapter calls this before calling [acceptWithSequence] so the
     * originating connection can be stamped with the same id the
     * worker will see on its inbound [ChannelMessage].
     */
    internal suspend fun nextSequenceIdForEmit(): Long = nextSequenceId()

    /**
     * R05 — accept [payload] with a caller-supplied [sequenceId]. Same
     * semantics as [accept] but skips sequence-id allocation so the
     * caller can correlate the inbound message with a side table of
     * originating sockets.
     */
    internal suspend fun acceptWithSequence(
        protocol: Protocol,
        payload: ByteArray,
        sequenceId: Long,
    ): Boolean = acceptWithSequence(protocol.id, payload, sequenceId)

    /**
     * UByte overload of [acceptWithSequence].
     */
    internal suspend fun acceptWithSequence(
        protocolId: UByte,
        payload: ByteArray,
        sequenceId: Long,
    ): Boolean {
        check(worker != null && !fanoutChannel.isClosedForSend) {
            "LitebikeListenerElement must be open before accept()"
        }
        val slot = registry[protocolId] ?: return false
        val proto = Protocol.fromId(protocolId)
        val msg = ChannelMessage(protocolId, sequenceId, payload)
        slot.offer(msg)
        val event = LitebikeFanoutEvent(
            protocol = proto ?: return true,
            sequenceId = sequenceId,
            payloadSize = payload.size,
            accepted = true,
            subscriberCount = fanoutSubscribers.size,
            epochMillis = kotlinx.datetime.Clock.System.now().toEpochMilliseconds(),
        )
        fireFanoutEvent(event)
        return true
    }

    /**
     * Classify [bytes] and offer the resulting [ChannelMessage] to the
     * matching protocol's slot. Litebike classifies via RBCursive;
     * here we trust the caller's protocol tag (the wire decoder lives
     * on the JVM bind adapter). Returns true if a slot was found.
     *
     * After the slot offer, fires a [LitebikeFanoutEvent] to every
     * CCEK subscriber — this is the bridge SCTP / HTX elements use to
     * observe inbound protocol traffic.
     */
    suspend fun accept(protocolId: UByte, payload: ByteArray,
                       respond: (suspend (ByteArray) -> Unit)? = null): Boolean =
        acceptMessage(protocolId, payload, respond, null, null)

    /**
     * The same, naming the machine the bytes came from ([ChannelMessage.peer]). `respond` stays the last parameter of the overloads that
     * have a default for it: a call that ends in a lambda (`accept(protocol, bytes) { reply -> … }`) binds the lambda to it.
     */
    suspend fun accept(protocolId: UByte, payload: ByteArray, respond: (suspend (ByteArray) -> Unit)?, peer: String?): Boolean =
        acceptMessage(protocolId, payload, respond, null, peer)

    /** The supplied completion owns an admitted payload until its consumer finishes. */
    suspend fun accept(protocolId: UByte, payload: ByteArray, respond: (suspend (ByteArray) -> Unit)?,
                       completion: CompletableDeferred<Unit>): Boolean =
        withContext(NonCancellable) { acceptMessage(protocolId, payload, respond, completion, null) }

    suspend fun accept(protocolId: UByte, payload: ByteArray, respond: (suspend (ByteArray) -> Unit)?,
                       completion: CompletableDeferred<Unit>, peer: String?): Boolean =
        withContext(NonCancellable) { acceptMessage(protocolId, payload, respond, completion, peer) }

    private suspend fun acceptMessage(protocolId: UByte, payload: ByteArray, respond: (suspend (ByteArray) -> Unit)?,
                                      completion: CompletableDeferred<Unit>?, peer: String?): Boolean {
        if (worker == null || fanoutChannel.isClosedForSend) {
            completion?.complete(Unit)
            error("LitebikeListenerElement must be open before accept()")
        }
        val slot = registry[protocolId] ?: run { completion?.complete(Unit); return false }
        val proto = Protocol.fromId(protocolId)
        val sequenceId = try { nextSequenceId() } catch (failure: Throwable) {
            completion?.complete(Unit)
            throw failure
        }
        val msg = ChannelMessage(protocolId, sequenceId, payload, respond, completion, peer)
        try { slot.offer(msg) } catch (failure: Throwable) {
            completion?.complete(Unit)
            throw failure
        }
        // Bridge: notify every CCEK subscriber of the fanout event.
        val event = LitebikeFanoutEvent(
            protocol = proto ?: return true,
            sequenceId = sequenceId,
            payloadSize = payload.size,
            accepted = true,
            subscriberCount = fanoutSubscribers.size,
            epochMillis = kotlinx.datetime.Clock.System.now().toEpochMilliseconds(),
        )
        fireFanoutEvent(event)
        return true
    }

    /**
     * Convenience overload: caller did the protocol detection and has a
     * `Protocol` enum value. Same behavior.
     */
    suspend fun accept(protocol: Protocol, payload: ByteArray,
                       respond: (suspend (ByteArray) -> Unit)? = null): Boolean =
        accept(protocol.id, payload, respond)

    suspend fun accept(protocol: Protocol, payload: ByteArray, respond: (suspend (ByteArray) -> Unit)?, peer: String?): Boolean =
        accept(protocol.id, payload, respond, peer)

    suspend fun accept(protocol: Protocol, payload: ByteArray, respond: (suspend (ByteArray) -> Unit)?,
                       completion: CompletableDeferred<Unit>): Boolean =
        accept(protocol.id, payload, respond, completion)

    suspend fun accept(protocol: Protocol, payload: ByteArray, respond: (suspend (ByteArray) -> Unit)?,
                       completion: CompletableDeferred<Unit>, peer: String?): Boolean =
        accept(protocol.id, payload, respond, completion, peer)

    /**
     * Notify every CCEK subscriber of [event]. Subscribers may implement
     * the explicit [LitebikeFanoutEventSink] interface. No reflection —
     * the duck-typed `onFanoutEvent(frame)` path that `HtxElement` uses
     * is reached by wrapping `HtxElement` in a small adapter if/when
     * someone bridges the two. Keeping this KMP-safe keeps the listener
     * compilable on JS and wasm, not just JVM.
     */
    suspend fun fireFanoutEvent(event: LitebikeFanoutEvent) {
        val result = fanoutChannel.trySend(event)
        if (result.isFailure) {
            println("WARNING: LitebikeFanoutEvent subscriber is slow, applying backpressure")
            fanoutChannel.send(event)
        }
    }

    /**
     * Snapshot of the registry for diagnostics and the `/api/cap`
     * endpoint. Returns protocol IDs and their RFC markers.
     */
    fun snapshot(): List<ProtocolMark> = registry.keys
        .mapNotNull { Protocol.fromId(it) }
        .map { ProtocolMark.forProtocol(it) }

    /** Structured-concurrency fanout: launch exactly one consumer for each
     *  registered slot. Mirrors litebike's `consume_each` per channel and
     *  stops a slot consumer when [block] returns false or the slot closes. */
    suspend fun fanoutChannels(block: suspend (Protocol, ChannelMessage) -> Boolean) {
        check(worker != null && !fanoutChannel.isClosedForSend) {
            "LitebikeListenerElement must be open before fanoutChannels()"
        }
        val slots = registryMutex.withLock { registry.values.toList() }
        kotlinx.coroutines.coroutineScope {
            slots.forEach { slot ->
                launch {
                    try {
                        while (true) {
                            val msg = slot.consume()
                            if (!block(slot.protocol, msg)) break
                        }
                    } catch (_: kotlinx.coroutines.channels.ClosedReceiveChannelException) {
                        // slot closed — exit normally
                    }
                }
            }
        }
    }
}
