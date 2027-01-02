package borg.trikeshed.reactor

import borg.trikeshed.job.*
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.platform.spi.*

/**
 * RFC 8446 TLS 1.3 server connection: the full (EC)DHE handshake (no PSK, no 0-RTT, no client certificate) over [groups], with
 * HelloRetryRequest for a client that has sent no share of one; the first of the AEAD [cipherSuites] the client has; [identity]
 * proved by CertificateVerify under its key's own signature scheme; the first of [applicationProtocols] the client offers, when
 * it offers any; then KeyUpdate. No ticket is given, so no client has a PSK of this server's, or early data. Records go out
 * unpadded.
 */
class Tls13Server(
    val identity: TlsIdentity,
    val cipherSuites: List<TlsCipherSuite>,
    val groups: List<TlsSupportedGroup>,
    val applicationProtocols: List<String>,
) : Tls13Endpoint() {
    /** RFC 8446 A.2 server states, those a full handshake waits in. */
    enum class State { START, WAIT_FINISHED, CONNECTED }

    var state = State.START

    /** The group a HelloRetryRequest asked for. */
    var requested: TlsSupportedGroup? = null
    override val connected: Boolean get() = state == State.CONNECTED
    override val negotiating: Boolean get() = state == State.WAIT_FINISHED || retried && !connected

    init {
        require(cipherSuites.isNotEmpty() && cipherSuites.all { it.codePoint != null }) { "TLS 1.3 cipher suites" }
        require(groups.isNotEmpty() && groups.all { it.codePoint != null }) { "TLS 1.3 key exchange groups" }
    }

    override fun handshake(message: ByteArray) {
        val type = message[0].toInt() and 0xFF
        val body = Reader(message, 4)
        when {
            state == State.START && type == HandshakeType.client_hello -> clientHello(message, body)
            state == State.WAIT_FINISHED && type == HandshakeType.finished -> finished(message, body)
            state == State.CONNECTED && type == HandshakeType.key_update -> keyUpdate(body)
            else -> throw TlsAlert(AlertDescription.unexpected_message)
        }
    }

    /** A list of 16-bit code points that fills [data]. */
    fun codes(data: ByteArray): Series<Int> {
        if (data.isEmpty() || data.size % 2 != 0) throw TlsAlert(AlertDescription.decode_error)
        return data.size / 2 j { i: Int -> ((data[2 * i].toInt() and 0xFF) shl 8) or (data[2 * i + 1].toInt() and 0xFF) }
    }

    /** The one vector16 of the extension [type], which a certificate handshake cannot do without (9.2). */
    fun required(extensions: Map<Int, ByteArray>, type: Int): ByteArray =
        Reader(extensions[type] ?: throw TlsAlert(AlertDescription.missing_extension)).run { vector16().also { end() } }

    fun clientHello(message: ByteArray, body: Reader) {
        body.u16() // legacy_version: supported_versions says which
        body.bytes(32)
        val sessionId = body.vector8()
        val suites = codes(body.vector16())
        val compression = body.vector8()
        if (sessionId.size > 32) throw TlsAlert(AlertDescription.decode_error)
        // a ClientHello without extensions is TLS 1.2's or older
        if (body.remaining == 0) throw TlsAlert(AlertDescription.protocol_version)
        val extensions = extensions(body)
        body.end()
        val versions = extensions[ExtensionType.supported_versions]?.let { data -> codes(Reader(data).run { vector8().also { end() } }) }
        if (versions == null || versions.view.none { it == 0x0304 }) throw TlsAlert(AlertDescription.protocol_version)
        if (!compression.contentEquals(ByteArray(1))) throw TlsAlert(AlertDescription.illegal_parameter)
        val schemes = codes(required(extensions, ExtensionType.signature_algorithms))
        val offeredGroups = codes(required(extensions, ExtensionType.supported_groups))
        val shares = Reader(extensions[ExtensionType.key_share] ?: throw TlsAlert(AlertDescription.missing_extension)).run { reader(u16()).also { end() } }
        val keyExchanges = LinkedHashMap<Int, ByteArray>()
        while (shares.remaining > 0) if (keyExchanges.put(shares.u16(), shares.vector16()) != null) throw TlsAlert(AlertDescription.illegal_parameter)

        val selected = cipherSuites.firstOrNull { suite -> suites.view.any { it == suite.codePoint } } ?: throw TlsAlert(AlertDescription.handshake_failure)
        if (retried && selected != suite) throw TlsAlert(AlertDescription.illegal_parameter)
        if (schemes.view.none { it == identity.privateKey.scheme.code }) throw TlsAlert(AlertDescription.handshake_failure)
        val mutual = groups.filter { group -> offeredGroups.view.any { it == group.codePoint } }
        val group = mutual.firstOrNull { it.codePoint in keyExchanges }
        if (group == null && !retried && mutual.isNotEmpty()) return helloRetryRequest(message, sessionId, selected, mutual.first())
        if (group == null || retried && group != requested) throw TlsAlert(if (retried) AlertDescription.illegal_parameter else AlertDescription.handshake_failure)
        extensions[ExtensionType.application_layer_protocol_negotiation]?.let { data ->
            val list = Reader(data).run { reader(u16()).also { end() } }
            val offered = ArrayList<String>()
            while (list.remaining > 0) offered += list.vector8().decodeToString()
            if (applicationProtocols.isNotEmpty())
                applicationProtocol = applicationProtocols.firstOrNull { it in offered } ?: throw TlsAlert(AlertDescription.no_application_protocol)
        }

        suite = selected
        transcript += message
        val keyShare = KeyShare(group)
        val shared = keyShare.sharedSecret(keyExchanges[group.codePoint!!]!!) ?: throw TlsAlert(AlertDescription.illegal_parameter)
        serverHello(ByteArray(32).also { platformGetRandom(it) }, sessionId, u16(group.codePoint!!) + vector16(keyShare.keyExchange))
        handshakeSecrets(shared)
        read = RecordProtection(selected, clientHandshakeTrafficSecret)
        write = RecordProtection(selected, serverHandshakeTrafficSecret)
        keyChange()
        val flight = ArrayList<ByteArray>()
        fun send(type: Int, content: ByteArray) {
            val sent = handshakeMessage(type, content)
            transcript += sent
            flight += sent
        }
        send(HandshakeType.encrypted_extensions, vector16(applicationProtocol?.let {
            extension(ExtensionType.application_layer_protocol_negotiation, vector16(vector8(it.encodeToByteArray())))
        } ?: ByteArray(0)))
        val entries = concat((identity.chain α { u24(it.size) + it + u16(0) }).toList())
        send(HandshakeType.certificate, vector8(ByteArray(0)) + u24(entries.size) + entries)
        send(HandshakeType.certificate_verify, u16(identity.privateKey.scheme.code) + vector16(identity.privateKey.sign(certificateVerifyContent())))
        send(HandshakeType.finished, verifyData(serverHandshakeTrafficSecret))
        outgoing += protect(ContentType.handshake, concat(flight))
        val (client, server) = applicationSecrets()
        readSecret = client
        writeSecret = server
        write = RecordProtection(selected, writeSecret)
        state = State.WAIT_FINISHED
    }

    /** 4.1.3: ServerHello with the [share] extension, a HelloRetryRequest under that [random]; a change_cipher_spec follows the first of them for a client in compatibility mode (D.4). */
    fun serverHello(random: ByteArray, sessionId: ByteArray, share: ByteArray) {
        val hello = handshakeMessage(
            HandshakeType.server_hello,
            u16(0x0303) + random + vector8(sessionId) + u16(suite!!.codePoint!!) + 0 +
                vector16(extension(ExtensionType.supported_versions, u16(0x0304)) + extension(ExtensionType.key_share, share)),
        )
        transcript += hello
        outgoing += record(ContentType.handshake, hello)
        if (sessionId.isNotEmpty() && (!retried || random === HELLO_RETRY_REQUEST)) outgoing += record(ContentType.change_cipher_spec, byteArrayOf(1))
    }

    /** 4.1.4: [group]'s share asked for, the ClientHello replaced in the transcript by message_hash. */
    fun helloRetryRequest(message: ByteArray, sessionId: ByteArray, selected: TlsCipherSuite, group: TlsSupportedGroup) {
        retried = true
        suite = selected
        requested = group
        transcript = handshakeMessage(HandshakeType.message_hash, selected.hash(message))
        serverHello(HELLO_RETRY_REQUEST, sessionId, u16(group.codePoint!!))
    }

    fun finished(message: ByteArray, body: Reader) {
        val selected = suite!!
        val received = body.bytes(selected.hashLength)
        body.end()
        if (!constantTimeEquals(verifyData(clientHandshakeTrafficSecret), received)) throw TlsAlert(AlertDescription.decrypt_error)
        transcript += message
        read = RecordProtection(selected, readSecret)
        keyChange()
        state = State.CONNECTED
    }
}
