package borg.trikeshed.reactor

import borg.trikeshed.job.*
import borg.trikeshed.lib.*

/**
 * One end of an RFC 8446 connection, a [Tls13Client] or a [Tls13Server]: the record layer, the handshake messages put together
 * from it, the key schedule, and what either end does once connected. The caller moves the bytes: [receive] takes the peer's,
 * then [outgoing] and [applicationData] are drained.
 */
sealed class Tls13Endpoint {
    /** RFC 8446 B.1 ContentType. */
    object ContentType {
        const val change_cipher_spec = 20
        const val alert = 21
        const val handshake = 22
        const val application_data = 23
    }

    /** RFC 8446 B.3 HandshakeType. */
    object HandshakeType {
        const val client_hello = 1
        const val server_hello = 2
        const val new_session_ticket = 4
        const val encrypted_extensions = 8
        const val certificate = 11
        const val certificate_request = 13
        const val certificate_verify = 15
        const val finished = 20
        const val key_update = 24
        const val message_hash = 254
    }

    /** RFC 8446 4.2 ExtensionType. */
    object ExtensionType {
        const val server_name = 0
        const val supported_groups = 10
        const val signature_algorithms = 13
        const val application_layer_protocol_negotiation = 16
        const val supported_versions = 43
        const val cookie = 44
        const val signature_algorithms_cert = 50
        const val key_share = 51
    }

    /** RFC 8446 3 presentation-language reader; running past [limit] is a decode_error. */
    class Reader(val bytes: ByteArray, var at: Int = 0, val limit: Int = bytes.size) {
        val remaining: Int get() = limit - at

        fun u8(): Int {
            if (at >= limit) throw TlsAlert(AlertDescription.decode_error)
            return bytes[at++].toInt() and 0xFF
        }

        fun u16(): Int = (u8() shl 8) or u8()

        fun u24(): Int = (u8() shl 16) or u16()

        fun bytes(n: Int): ByteArray {
            if (n > remaining) throw TlsAlert(AlertDescription.decode_error)
            return bytes.copyOfRange(at, at + n).also { at += n }
        }

        fun vector8(): ByteArray = bytes(u8())

        fun vector16(): ByteArray = bytes(u16())

        fun vector24(): ByteArray = bytes(u24())

        fun reader(n: Int): Reader {
            if (n > remaining) throw TlsAlert(AlertDescription.decode_error)
            return Reader(bytes, at, at + n).also { at += n }
        }

        fun end() {
            if (at != limit) throw TlsAlert(AlertDescription.decode_error)
        }
    }

    companion object {
        /** RFC 8446 4.1.3: SHA-256 of "HelloRetryRequest". */
        val HELLO_RETRY_REQUEST = "cf21ad74e59a6111be1d8c021e65b891c2a211167abb8c5e079e09e2c8a8339c".hexToByteArray()

        /** rustls' MAX_HANDSHAKE_SIZE. */
        const val MAX_HANDSHAKE_SIZE = 0xffff

        fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())

        fun u24(v: Int) = byteArrayOf((v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

        fun vector8(b: ByteArray) = byteArrayOf(b.size.toByte()) + b

        fun vector16(b: ByteArray) = u16(b.size) + b

        fun concat(parts: List<ByteArray>): ByteArray {
            val out = ByteArray(parts.sumOf { it.size })
            var at = 0
            for (part in parts) {
                part.copyInto(out, at)
                at += part.size
            }
            return out
        }

        /** Handshake { msg_type, length, body }. */
        fun handshakeMessage(type: Int, body: ByteArray) = byteArrayOf(type.toByte()) + u24(body.size) + body

        fun extension(type: Int, data: ByteArray) = u16(type) + vector16(data)

        /** TLSPlaintext; [version] is 0x0301 for an initial ClientHello (5.1). */
        fun record(type: Int, fragment: ByteArray, version: Int = 0x0303) = byteArrayOf(type.toByte(), (version shr 8).toByte(), version.toByte()) + u16(fragment.size) + fragment
    }

    /** Both Finished messages have been checked: application data flows. */
    abstract val connected: Boolean

    /** What was negotiated, once [connected]; the peer's certificate is a client's to see. */
    val session: TlsSession?
        get() {
            if (!connected) return null
            val peer = (this as? Tls13Client)?.endEntity
            return TlsSession(
                protocol = TlsProtocol.TLS13,
                cipherSuite = suite,
                peerCertificate = peer?.let { TlsPeerCertificate(subject = rfc4514(it.subject), issuer = rfc4514(it.issuer)) },
                verified = peer != null,
                applicationProtocol = TlsApplicationProtocol.entries.firstOrNull { it.protocolName == applicationProtocol },
            )
        }

    /** The first ClientHello has gone by, and the peer's Finished has not. */
    abstract val negotiating: Boolean

    /** One whole handshake message from the peer. */
    abstract fun handshake(message: ByteArray)

    var transcript = ByteArray(0)
    var suite: TlsCipherSuite? = null
    var retried = false
    var handshakeSecret = ByteArray(0)
    var clientHandshakeTrafficSecret = ByteArray(0)
    var serverHandshakeTrafficSecret = ByteArray(0)
    /** The application traffic secret the peer writes under, then ours. */
    var readSecret = ByteArray(0)
    var writeSecret = ByteArray(0)
    var read: RecordProtection? = null
    var write: RecordProtection? = null
    var applicationProtocol: String? = null
    /** A close_notify arrived: what follows is ignored (6.1). */
    var closed = false
    /** Handshake bytes awaiting the rest of their message. */
    var handshakeMessages = ByteArray(0)
    /** Records to send, drained by the caller. */
    val outgoing = ArrayList<ByteArray>()
    /** Application data received, drained by the caller. */
    val applicationData = ArrayList<ByteArray>()

    /** Consumes the whole records at the front of [input] and returns how many bytes they span. */
    fun receive(input: ByteArray): Int {
        var at = 0
        while (input.size - at >= 5) {
            // 5: no other type is a record, and its length would be waited for
            if (input[at] !in ContentType.change_cipher_spec..ContentType.application_data) throw TlsAlert(AlertDescription.unexpected_message)
            val length = ((input[at + 3].toInt() and 0xFF) shl 8) or (input[at + 4].toInt() and 0xFF)
            if (length > 16384 + 256) throw TlsAlert(AlertDescription.record_overflow)
            if (input.size - at - 5 < length) break
            val header = input.copyOfRange(at, at + 5)
            val fragment = input.copyOfRange(at + 5, at + 5 + length)
            at += 5 + length
            if (!closed) receiveRecord(header, fragment)
        }
        return at
    }

    fun receiveRecord(header: ByteArray, fragment: ByteArray) {
        val type = header[0].toInt() and 0xFF
        if (type == ContentType.change_cipher_spec) {
            // 5: one unprotected 0x01 between the first ClientHello and the peer's Finished is dropped
            if (fragment.size == 1 && fragment[0] == 1.toByte() && negotiating) return
            throw TlsAlert(AlertDescription.unexpected_message)
        }
        val protection = read
        val contentType: Int
        val content: ByteArray
        if (protection == null) {
            if (type != ContentType.handshake && type != ContentType.alert) throw TlsAlert(AlertDescription.unexpected_message)
            if (fragment.size > 16384) throw TlsAlert(AlertDescription.record_overflow)
            contentType = type
            content = fragment
        } else {
            if (type != ContentType.application_data) throw TlsAlert(AlertDescription.unexpected_message)
            val inner = protection.open(header, fragment) ?: throw TlsAlert(AlertDescription.bad_record_mac)
            var end = inner.size
            while (end > 0 && inner[end - 1] == 0.toByte()) end--
            if (end == 0) throw TlsAlert(AlertDescription.unexpected_message)
            if (end - 1 > 16384) throw TlsAlert(AlertDescription.record_overflow)
            contentType = inner[end - 1].toInt() and 0xFF
            content = inner.copyOf(end - 1)
        }
        when (contentType) {
            ContentType.alert -> {
                if (handshakeMessages.isNotEmpty()) throw TlsAlert(AlertDescription.unexpected_message)
                if (content.size != 2) throw TlsAlert(AlertDescription.decode_error)
                val description = content[1].toInt() and 0xFF
                if (description == AlertDescription.close_notify.code) closed = true
                else throw TlsAlert(description, received = true)
            }
            ContentType.handshake -> {
                if (content.isEmpty()) throw TlsAlert(AlertDescription.unexpected_message)
                handshakeMessages += content
                while (handshakeMessages.size >= 4) {
                    val length = ((handshakeMessages[1].toInt() and 0xFF) shl 16) or ((handshakeMessages[2].toInt() and 0xFF) shl 8) or (handshakeMessages[3].toInt() and 0xFF)
                    if (length > MAX_HANDSHAKE_SIZE) throw TlsAlert(AlertDescription.decode_error)
                    if (handshakeMessages.size < 4 + length) break
                    val message = handshakeMessages.copyOf(4 + length)
                    handshakeMessages = handshakeMessages.copyOfRange(4 + length, handshakeMessages.size)
                    handshake(message)
                }
            }
            ContentType.application_data -> {
                if (!connected || handshakeMessages.isNotEmpty()) throw TlsAlert(AlertDescription.unexpected_message)
                if (content.isNotEmpty()) applicationData += content
            }
            else -> throw TlsAlert(AlertDescription.unexpected_message)
        }
    }

    /** An extensions block; a repeated type is an illegal_parameter. */
    fun extensions(body: Reader): Map<Int, ByteArray> {
        val list = body.reader(body.u16())
        val extensions = LinkedHashMap<Int, ByteArray>()
        while (list.remaining > 0) {
            val type = list.u16()
            if (extensions.put(type, list.vector16()) != null) throw TlsAlert(AlertDescription.illegal_parameter)
        }
        return extensions
    }

    /** 5.1: a message preceding a key change ends its record. */
    fun keyChange() {
        if (handshakeMessages.isNotEmpty()) throw TlsAlert(AlertDescription.unexpected_message)
    }

    /** 7.1: the handshake traffic secrets from the (EC)DHE secret [shared], over the transcript through ServerHello. */
    fun handshakeSecrets(shared: ByteArray) {
        val selected = suite!!
        val zeros = ByteArray(selected.hashLength)
        val earlySecret = hkdfExtract(zeros, zeros) { key, text -> selected.hmac(key, text) }
        handshakeSecret = hkdfExtract(selected.deriveSecret(earlySecret, "derived", ByteArray(0)), shared) { key, text -> selected.hmac(key, text) }
        clientHandshakeTrafficSecret = selected.deriveSecret(handshakeSecret, "c hs traffic", transcript)
        serverHandshakeTrafficSecret = selected.deriveSecret(handshakeSecret, "s hs traffic", transcript)
    }

    /** 7.1: the client's and the server's application traffic secrets, over the transcript through the server's Finished. */
    fun applicationSecrets(): Twin<ByteArray> {
        val selected = suite!!
        val masterSecret = hkdfExtract(selected.deriveSecret(handshakeSecret, "derived", ByteArray(0)), ByteArray(selected.hashLength)) { key, text -> selected.hmac(key, text) }
        return selected.deriveSecret(masterSecret, "c ap traffic", transcript) j selected.deriveSecret(masterSecret, "s ap traffic", transcript)
    }

    /** 4.4.3: what the server's CertificateVerify signs, over the transcript through its Certificate. */
    fun certificateVerifyContent(): ByteArray =
        ByteArray(64) { 0x20 } + "TLS 1.3, server CertificateVerify".encodeToByteArray() + 0 + suite!!.hash(transcript)

    /** 4.4.4: the Finished verify_data of the end whose handshake traffic secret is [secret], over the transcript before it. */
    fun verifyData(secret: ByteArray): ByteArray {
        val selected = suite!!
        return selected.hmac(selected.hkdfExpandLabel(secret, "finished", ByteArray(0), selected.hashLength), selected.hash(transcript))
    }

    /** 4.6.3: the peer's next traffic secret, and when update_requested ours after a KeyUpdate under the current one. */
    fun keyUpdate(body: Reader) {
        val request = body.u8()
        body.end()
        if (request > 1) throw TlsAlert(AlertDescription.illegal_parameter)
        val selected = suite!!
        readSecret = selected.hkdfExpandLabel(readSecret, "traffic upd", ByteArray(0), selected.hashLength)
        read = RecordProtection(selected, readSecret)
        keyChange()
        if (request == 1) {
            outgoing += write!!.seal(ContentType.handshake, handshakeMessage(HandshakeType.key_update, byteArrayOf(0)))
            writeSecret = selected.hkdfExpandLabel(writeSecret, "traffic upd", ByteArray(0), selected.hashLength)
            write = RecordProtection(selected, writeSecret)
        }
    }

    /** [content] under the current write protection, in records of at most 2^14 octets. */
    fun protect(type: Int, content: ByteArray): ByteArray {
        val records = ArrayList<ByteArray>()
        var at = 0
        while (at < content.size) {
            val end = minOf(content.size, at + 16384)
            records += write!!.seal(type, content.copyOfRange(at, end))
            at = end
        }
        return concat(records)
    }

    /** Application data as records. */
    fun seal(plaintext: ByteArray): ByteArray {
        check(connected) { "TLS 1.3 handshake not complete" }
        return protect(ContentType.application_data, plaintext)
    }

    /** close_notify under the current write protection; nothing before the ClientHello. */
    fun closeNotify(): ByteArray = if (connected || negotiating) alert(AlertDescription.close_notify.code, level = 1) else ByteArray(0)

    /** 6: an alert record, fatal unless it is close_notify, under the current write protection. */
    fun alert(description: Int, level: Int = 2): ByteArray {
        val content = byteArrayOf(level.toByte(), description.toByte())
        return write?.seal(ContentType.alert, content) ?: record(ContentType.alert, content)
    }
}
