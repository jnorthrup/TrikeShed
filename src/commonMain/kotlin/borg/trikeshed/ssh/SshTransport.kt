package borg.trikeshed.ssh

import borg.trikeshed.ipns.X25519_BASE_POINT
import borg.trikeshed.ipns.x25519
import borg.trikeshed.job.*
import borg.trikeshed.lib.*
import borg.trikeshed.torrent.PeerStream
import borg.trikeshed.userspace.nio.platform.spi.platformGetRandom
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The algorithms one side offers, each list in preference order; the client's order decides (RFC 4253 7.1). */
class SshPreference(
    val kex: List<String> = SshAlgorithms.kex,
    val hostKey: List<String> = SshAlgorithms.hostKey,
    val cipher: List<String> = SshAlgorithms.cipher,
    val mac: List<String> = SshAlgorithms.mac,
)

/** RFC 4253 7.1 SSH_MSG_KEXINIT after the cookie. */
class SshKexInit(
    val kex: List<String>, val hostKey: List<String>, val cipherC2s: List<String>, val cipherS2c: List<String>,
    val macC2s: List<String>, val macS2c: List<String>, val firstFollows: Boolean,
) {
    companion object {
        fun parse(payload: ByteArray): SshKexInit {
            if (payload.isEmpty() || payload[0].toInt() != SshMessageNumber.KEXINIT.code) throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "expected KEXINIT")
            val r = SshReader(payload, 17)
            val kex = r.nameList()
            val hostKey = r.nameList()
            val cipherC2s = r.nameList()
            val cipherS2c = r.nameList()
            val macC2s = r.nameList()
            val macS2c = r.nameList()
            repeat(4) { r.nameList() }
            return SshKexInit(kex, hostKey, cipherC2s, cipherS2c, macC2s, macS2c, r.boolean())
        }
    }
}

/** One ephemeral key agreement of the negotiated kex method: curve25519-sha256 (RFC 8731) or ecdh-sha2-nistp256 (RFC 5656). */
class SshEphemeral(val kex: String) {
    val curve = kex == "ecdh-sha2-nistp256"
    val secret: ByteArray = if (curve) WeierstrassCurve.P256.privateKey() else ByteArray(32).also(::platformGetRandom)
    val public: ByteArray = if (curve) WeierstrassCurve.P256.publicKey(secret) else x25519(secret, X25519_BASE_POINT)

    fun agree(peer: ByteArray): ByteArray {
        val shared = if (curve) WeierstrassCurve.P256.ecdh(secret, peer) else if (peer.size == 32) x25519(secret, peer) else null
        if (shared == null || shared.all { it == 0.toByte() }) throw SshException(SshDisconnectReason.KEY_EXCHANGE_FAILED, "invalid $kex public value")
        return shared
    }
}

/**
 * RFC 4253 transport over [wire]: identification exchange, binary packets under the negotiated cipher, key exchange and rekeying,
 * strict kex (OpenSSH PROTOCOL, the Terrapin countermeasure). [receive] returns upper-layer packets only; transport messages
 * (IGNORE, DEBUG, UNIMPLEMENTED, DISCONNECT, a peer's KEXINIT) are handled inside it. One coroutine calls [receive]; any number call [send].
 */
class SshTransport(
    val wire: PeerStream,
    val server: Boolean,
    val preference: SshPreference = SshPreference(),
    val hostKeys: List<SshSigner> = emptyList(),
    val hostKeyPolicy: SshHostKeyPolicy? = null,
    val rekeyBytes: Long = 1L shl 30,
    val identification: String = "SSH-2.0-TrikeShed",
) {
    var inCodec: SshPacketCodec = SshNoneCodec
    var outCodec: SshPacketCodec = SshNoneCodec
    var inSeq = SshSequenceNumber(0)
    var outSeq = SshSequenceNumber(0)
    var rx = ByteArray(65536)
    var rxLen = 0
    var peerIdentification = ""
    var sessionId = ByteArray(0)
    var strict = false
    var peerHostKey: SshPublicKey? = null
    var volume = 0L
    var packets = 0L
    val sendLock = Mutex()
    val roundLock = Mutex()
    var round: CompletableDeferred<ByteArray>? = null

    /** The sequence number of the packet [receive] returned last, for an UNIMPLEMENTED reply. */
    val lastInbound: Int get() = inSeq.seq - 1

    suspend fun fill() {
        val chunk = wire.read(65536)
        if (chunk.isEmpty()) throw SshException(SshDisconnectReason.CONNECTION_LOST, "connection closed")
        if (rxLen + chunk.size > rx.size) rx = rx.copyOf(maxOf(rx.size * 2, rxLen + chunk.size))
        chunk.copyInto(rx, rxLen)
        rxLen += chunk.size
    }

    suspend fun readPacket(): ByteArray {
        while (true) {
            val total = inCodec.total(inSeq.seq, rx, rxLen)
            if (total > 0 && rxLen >= total) {
                val body = inCodec.open(inSeq.seq, rx, total) ?: throw SshException(SshDisconnectReason.MAC_ERROR, "SSH packet failed authentication")
                rx.copyInto(rx, 0, total, rxLen)
                rxLen -= total
                inSeq = inSeq.next()
                val padding = body[0].toInt() and 0xFF
                val length = body.size - 1 - padding
                if (length < 1 || padding < 4) throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "SSH packet padding")
                return body.copyOfRange(1, 1 + length)
            }
            if (total > rx.size) rx = rx.copyOf(total)
            fill()
        }
    }

    /** The caller holds [sendLock], or is the sole user of the transport during key exchange. */
    suspend fun writePacket(payload: ByteArray) {
        val align = outCodec.align
        val lengthField = if (outCodec.lengthAligned) 4 else 0
        var padding = align - ((lengthField + 1 + payload.size) % align)
        if (padding < 4) padding += align
        val body = ByteArray(1 + payload.size + padding)
        body[0] = padding.toByte()
        payload.copyInto(body, 1)
        val fill = ByteArray(padding).also(::platformGetRandom)
        fill.copyInto(body, 1 + payload.size)
        val bytes = outCodec.seal(outSeq.seq, body)
        outSeq = outSeq.next()
        volume += bytes.size
        packets++
        wire.write(bytes)
    }

    /** RFC 4253 4.2: both sides send their identification line; a client skips the server's banner lines before it. */
    suspend fun exchangeIdentification() {
        wire.write("$identification\r\n".encodeToByteArray())
        while (true) {
            var newline = -1
            for (i in 0 until rxLen) if (rx[i] == '\n'.code.toByte()) { newline = i; break }
            if (newline >= 0) {
                val line = rx.copyOf(newline).decodeToString().trimEnd('\r')
                rx.copyInto(rx, 0, newline + 1, rxLen)
                rxLen -= newline + 1
                if (line.startsWith("SSH-")) {
                    if (!line.startsWith("SSH-2.0-") && !line.startsWith("SSH-1.99-")) throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "unsupported SSH protocol version: $line")
                    if (line.length > 255) throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "identification line too long")
                    peerIdentification = line
                    return
                }
                if (server) throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "a client opens with its SSH identification")
            } else if (rxLen > 65536) throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "no SSH identification")
            else fill()
        }
    }

    fun kexInit(first: Boolean): ByteArray {
        val kex = if (first) preference.kex + (if (server) SshAlgorithms.strictServer else SshAlgorithms.strictClient) else preference.kex
        val hostKey = if (server) preference.hostKey.filter { name -> hostKeys.any { name in it.algorithms } } else preference.hostKey
        val none = _l["none"]
        val empty = emptyList<String>()
        return SshWriter().byte(SshMessageNumber.KEXINIT.code).raw(ByteArray(16).also(::platformGetRandom))
            .nameList(kex).nameList(hostKey).nameList(preference.cipher).nameList(preference.cipher)
            .nameList(preference.mac).nameList(preference.mac).nameList(none).nameList(none).nameList(empty).nameList(empty)
            .boolean(false).uint32(0).bytes()
    }

    fun disconnected(packet: ByteArray): SshException {
        val r = SshReader(packet, 1)
        val reason = r.uint32()
        return SshException(reason, "peer disconnected: ${r.text()}")
    }

    /** The next packet numbered [expected] of a key exchange; IGNORE and DEBUG are skipped unless strict kex forbids them. */
    suspend fun readKex(expected: SshMessageNumber): ByteArray {
        while (true) {
            val packet = readPacket()
            val type = packet[0].toInt()
            if (type == expected.code) return packet
            if (type == SshMessageNumber.DISCONNECT.code) throw disconnected(packet)
            if (!strict && (type == SshMessageNumber.IGNORE.code || type == SshMessageNumber.DEBUG.code)) continue
            throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "unexpected message $type during key exchange")
        }
    }

    fun pick(what: String, client: List<String>, server: List<String>): String =
        client.firstOrNull { it in server } ?: throw SshException(SshDisconnectReason.KEY_EXCHANGE_FAILED, "no common $what")

    suspend fun runKex(ours: ByteArray, theirs: ByteArray, first: Boolean) {
        val clientInit = if (server) theirs else ours
        val serverInit = if (server) ours else theirs
        val c = SshKexInit.parse(clientInit)
        val s = SshKexInit.parse(serverInit)
        val kex = pick("key exchange", c.kex.filter { it in SshAlgorithms.kex }, s.kex)
        val hostAlgorithm = pick("host key algorithm", c.hostKey, s.hostKey)
        val cipherC2s = pick("cipher", c.cipherC2s, s.cipherC2s)
        val cipherS2c = pick("cipher", c.cipherS2c, s.cipherS2c)
        val macC2s = if (SshAlgorithms.aead(cipherC2s)) "" else pick("mac", c.macC2s, s.macC2s)
        val macS2c = if (SshAlgorithms.aead(cipherS2c)) "" else pick("mac", c.macS2c, s.macS2c)
        val peer = if (server) c else s
        if (peer.firstFollows && (peer.kex.first() != kex || peer.hostKey.first() != hostAlgorithm)) readPacket()

        val shared: ByteArray
        val hash: ByteArray
        if (server) {
            val signer = hostKeys.firstOrNull { hostAlgorithm in it.algorithms } ?: throw SshException(SshDisconnectReason.KEY_EXCHANGE_FAILED, "no host key for $hostAlgorithm")
            val clientPublic = SshReader(readKex(SshMessageNumber.KEX_ECDH_INIT), 1).string()
            val ephemeral = SshEphemeral(kex)
            shared = ephemeral.agree(clientPublic)
            val blob = signer.publicKey.blob
            hash = exchangeHash(clientInit, serverInit, blob, clientPublic, ephemeral.public, shared)
            writePacket(SshWriter().byte(SshMessageNumber.KEX_ECDH_REPLY.code).string(blob).string(ephemeral.public).string(signer.sign(hash, hostAlgorithm)).bytes())
        } else {
            val ephemeral = SshEphemeral(kex)
            writePacket(SshWriter().byte(SshMessageNumber.KEX_ECDH_INIT.code).string(ephemeral.public).bytes())
            val reply = SshReader(readKex(SshMessageNumber.KEX_ECDH_REPLY), 1)
            val blob = reply.string()
            val serverPublic = reply.string()
            val signature = reply.string()
            shared = ephemeral.agree(serverPublic)
            hash = exchangeHash(clientInit, serverInit, blob, ephemeral.public, serverPublic, shared)
            val key = SshPublicKey(blob)
            if (SshReader(signature).text() != hostAlgorithm || !key.verify(hash, signature)) throw SshException(SshDisconnectReason.KEY_EXCHANGE_FAILED, "host key signature does not verify")
            val known = peerHostKey
            if (known != null) {
                if (known != key) throw SshException(SshDisconnectReason.HOST_KEY_NOT_VERIFIABLE, "host key changed during rekey")
            } else if (hostKeyPolicy?.accepts(key) != true) throw SshException(SshDisconnectReason.HOST_KEY_NOT_VERIFIABLE, "host key ${key.fingerprint} not accepted")
            peerHostKey = key
        }
        if (first) sessionId = hash
        val k = SshWriter().mpint(shared).bytes()
        fun derive(letter: Char, length: Int): ByteArray {
            var out = sha256(k + hash + _a[letter.code.toByte()] + sessionId)
            while (out.size < length) out += sha256(k + hash + out)
            return out.copyOf(length)
        }
        fun codec(cipher: String, mac: String, iv: Char, key: Char, macKey: Char) =
            SshAlgorithms.codec(cipher, mac, derive(key, SshAlgorithms.keyLength(cipher)), derive(iv, SshAlgorithms.ivLength(cipher)),
                derive(macKey, if (mac.isEmpty()) 0 else SshAlgorithms.macKeyLength(mac)))
        val c2s = codec(cipherC2s, macC2s, 'A', 'C', 'E')
        val s2c = codec(cipherS2c, macS2c, 'B', 'D', 'F')

        writePacket(_a[SshMessageNumber.NEWKEYS.code.toByte()])
        outCodec = if (server) s2c else c2s
        if (strict) outSeq = SshSequenceNumber(0)
        volume = 0
        packets = 0
        readKex(SshMessageNumber.NEWKEYS)
        inCodec = if (server) c2s else s2c
        if (strict) inSeq = SshSequenceNumber(0)
    }

    /** RFC 5656 4 / RFC 8731 3.1: SHA-256 over the identifications, both KEXINITs, the host key, both public values and K. */
    fun exchangeHash(clientInit: ByteArray, serverInit: ByteArray, hostKey: ByteArray, clientPublic: ByteArray, serverPublic: ByteArray, shared: ByteArray): ByteArray {
        val clientIdentification = if (server) peerIdentification else identification
        val serverIdentification = if (server) identification else peerIdentification
        return sha256(SshWriter().string(clientIdentification).string(serverIdentification).string(clientInit).string(serverInit)
            .string(hostKey).string(clientPublic).string(serverPublic).mpint(shared).bytes())
    }

    /** Identification, then the first key exchange; afterwards [send] and [receive] run under the new keys. */
    suspend fun handshake() {
        exchangeIdentification()
        val mine = CompletableDeferred<ByteArray>()
        roundLock.withLock { round = mine }
        sendLock.lock()
        try {
            val init = kexInit(true)
            writePacket(init)
            mine.complete(init)
            var skipped = false
            var theirs = readPacket()
            while (theirs[0].toInt() != SshMessageNumber.KEXINIT.code) {
                when (theirs[0].toInt()) {
                    SshMessageNumber.DISCONNECT.code -> throw disconnected(theirs)
                    SshMessageNumber.IGNORE.code, SshMessageNumber.DEBUG.code -> skipped = true
                    else -> throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "expected KEXINIT")
                }
                theirs = readPacket()
            }
            val names = SshKexInit.parse(theirs).kex
            strict = if (server) SshAlgorithms.strictClient in names else SshAlgorithms.strictServer in names
            if (strict && skipped) throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "strict kex: KEXINIT was not the first packet")
            runKex(init, theirs, true)
        } finally {
            roundLock.withLock { round = null }
            sendLock.unlock()
        }
    }

    /** The peer sent KEXINIT mid-session: answer with ours if this side has not started a round, then exchange. */
    suspend fun rekey(theirs: ByteArray) {
        val own = CompletableDeferred<ByteArray>()
        val mine = roundLock.withLock { round ?: own.also { round = it } }
        if (mine === own) {
            sendLock.lock()
            try {
                val init = kexInit(false)
                writePacket(init)
                own.complete(init)
            } catch (failure: Throwable) {
                own.completeExceptionally(failure)
                roundLock.withLock { round = null }
                sendLock.unlock()
                throw failure
            }
        }
        try {
            runKex(mine.await(), theirs, false)
        } finally {
            roundLock.withLock { round = null }
            sendLock.unlock()
        }
    }

    /** This side's volume or packet count is due: send KEXINIT and hold [sendLock] until the reader finishes the exchange. */
    suspend fun startRekey() {
        val mine = CompletableDeferred<ByteArray>()
        if (roundLock.withLock { if (round == null) { round = mine; false } else true }) return
        sendLock.lock()
        try {
            val init = kexInit(false)
            writePacket(init)
            mine.complete(init)
        } catch (failure: Throwable) {
            mine.completeExceptionally(failure)
            roundLock.withLock { round = null }
            sendLock.unlock()
            throw failure
        }
    }

    suspend fun send(payload: ByteArray) {
        sendLock.withLock { writePacket(payload) }
        if (volume >= rekeyBytes || packets >= (1L shl 31)) startRekey()
    }

    suspend fun receive(): ByteArray {
        while (true) {
            val packet = readPacket()
            when (packet[0].toInt()) {
                SshMessageNumber.DISCONNECT.code -> throw disconnected(packet)
                SshMessageNumber.IGNORE.code, SshMessageNumber.DEBUG.code, SshMessageNumber.UNIMPLEMENTED.code -> Unit
                SshMessageNumber.KEXINIT.code -> rekey(packet)
                SshMessageNumber.NEWKEYS.code -> throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "unexpected NEWKEYS")
                else -> return packet
            }
        }
    }

    /**
     * DISCONNECT when the send side is free, then the wire closes.
     */
    suspend fun disconnect(reason: Int, description: String) {
        if (sendLock.tryLock()) {
            try { runCatching { writePacket(SshWriter().byte(SshMessageNumber.DISCONNECT.code).uint32(reason).string(description).string("").bytes()) } }
            finally { sendLock.unlock() }
        }
        closeWire()
    }

    /**
     * Closes the wire. A wire that cannot close (its socket ring was closed before this connection was drained) has nothing left to close, and what
     * called this goes on: the reader joins, the open channels shut down, the supervisor completes (S70).
     */
    suspend fun closeWire() {
        try { wire.close() } catch (failure: kotlin.coroutines.cancellation.CancellationException) { throw failure } catch (_: Throwable) { }
    }
}
