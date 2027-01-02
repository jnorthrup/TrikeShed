package borg.trikeshed.reactor

import borg.trikeshed.ipns.*
import borg.trikeshed.job.*
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.platform.spi.*

/** RFC 8446 6 AlertDescription. */
enum class AlertDescription(val code: Int) {
    close_notify(0), unexpected_message(10), bad_record_mac(20), record_overflow(22), handshake_failure(40),
    bad_certificate(42), unsupported_certificate(43), certificate_revoked(44), certificate_expired(45),
    certificate_unknown(46), illegal_parameter(47), unknown_ca(48), access_denied(49), decode_error(50), decrypt_error(51),
    protocol_version(70), insufficient_security(71), internal_error(80), inappropriate_fallback(86), user_canceled(90),
    missing_extension(109), unsupported_extension(110), unrecognized_name(112), bad_certificate_status_response(113),
    unknown_psk_identity(115), certificate_required(116), no_application_protocol(120),
}

/** A fatal alert: [received] from the peer, or raised here with its [cause] (a [CertificateException] for a refused certificate). */
class TlsAlert(val description: Int, val received: Boolean = false, cause: Throwable? = null) :
    Exception("${if (received) "received" else "raised"} ${AlertDescription.entries.firstOrNull { it.code == description }?.name ?: description}", cause) {
    constructor(description: AlertDescription, cause: Throwable? = null) : this(description.code, false, cause)
}

/** rustls' alert for a webpki error (pki_error, then CertificateError into AlertDescription). */
val CertificateError.alert: AlertDescription
    get() = when (this) {
        CertificateError.BadDer, CertificateError.BadDerTime, CertificateError.CertNotValidForName -> AlertDescription.bad_certificate
        CertificateError.CertExpired, CertificateError.CertNotValidYet, CertificateError.InvalidCertValidity -> AlertDescription.certificate_expired
        CertificateError.UnknownIssuer -> AlertDescription.unknown_ca
        CertificateError.InvalidSignatureForPublicKey, CertificateError.UnsupportedSignatureAlgorithm,
        CertificateError.UnsupportedSignatureAlgorithmForPublicKey -> AlertDescription.decrypt_error
        CertificateError.RequiredEkuNotFound -> AlertDescription.unsupported_certificate
        else -> AlertDescription.certificate_unknown
    }

/**
 * RFC 8446 4.2.3 SignatureScheme as rustls 0.23's ring provider offers them, in its order, each with the webpki algorithm
 * that verifies a TLS 1.3 CertificateVerify under it; the rsa_pkcs1 schemes name certificate signatures only.
 */
enum class SignatureScheme(val code: Int, val algorithm: SignatureVerificationAlgorithm?) {
    ecdsa_secp384r1_sha384(0x0503, SignatureVerificationAlgorithm.ECDSA_P384_SHA384),
    ecdsa_secp256r1_sha256(0x0403, SignatureVerificationAlgorithm.ECDSA_P256_SHA256),
    ed25519(0x0807, SignatureVerificationAlgorithm.ED25519),
    rsa_pss_rsae_sha512(0x0806, SignatureVerificationAlgorithm.RSA_PSS_2048_8192_SHA512_LEGACY_KEY),
    rsa_pss_rsae_sha384(0x0805, SignatureVerificationAlgorithm.RSA_PSS_2048_8192_SHA384_LEGACY_KEY),
    rsa_pss_rsae_sha256(0x0804, SignatureVerificationAlgorithm.RSA_PSS_2048_8192_SHA256_LEGACY_KEY),
    rsa_pkcs1_sha512(0x0601, null),
    rsa_pkcs1_sha384(0x0501, null),
    rsa_pkcs1_sha256(0x0401, null),
}

/** RFC 8446 B.4 CipherSuite, null for the TLS 1.2 suites. */
val TlsCipherSuite.codePoint: Int?
    get() = when (this) {
        TlsCipherSuite.TLS_AES_128_GCM_SHA256 -> 0x1301
        TlsCipherSuite.TLS_AES_256_GCM_SHA384 -> 0x1302
        TlsCipherSuite.TLS_CHACHA20_POLY1305_SHA256 -> 0x1303
        else -> null
    }

/** RFC 8446 4.2.7 NamedGroup, null for secp521r1 (no curve here). */
val TlsSupportedGroup.codePoint: Int?
    get() = when (this) {
        TlsSupportedGroup.X25519 -> 0x001D
        TlsSupportedGroup.P256 -> 0x0017
        TlsSupportedGroup.P384 -> 0x0018
        TlsSupportedGroup.P521 -> null
    }

/** RFC 7301 ProtocolName from the IANA ALPN registry. */
val TlsApplicationProtocol.protocolName: String
    get() = when (this) {
        TlsApplicationProtocol.H2 -> "h2"
        TlsApplicationProtocol.HTTP_1_1 -> "http/1.1"
    }

val TlsCipherSuite.hashLength: Int get() = if (this == TlsCipherSuite.TLS_AES_256_GCM_SHA384) 48 else 32

val TlsCipherSuite.keyLength: Int get() = if (this == TlsCipherSuite.TLS_AES_128_GCM_SHA256) 16 else 32

/** The suite's Hash over [messages]. */
fun TlsCipherSuite.hash(messages: ByteArray): ByteArray = if (hashLength == 48) Sha384Pure.digest(messages) else Sha256Pure.digest(messages)

fun TlsCipherSuite.hmac(key: ByteArray, text: ByteArray): ByteArray = if (hashLength == 48) hmacSha384(key, text) else hmacSha256(key, text)

/** RFC 8446 7.1 HKDF-Expand-Label(Secret, Label, Context, Length) with the "tls13 " label prefix. */
fun TlsCipherSuite.hkdfExpandLabel(secret: ByteArray, label: String, context: ByteArray, length: Int): ByteArray {
    val fullLabel = ("tls13 $label").encodeToByteArray()
    val info = byteArrayOf((length shr 8).toByte(), length.toByte(), fullLabel.size.toByte()) + fullLabel + context.size.toByte() + context
    return hkdfExpand(secret, info, length) { key, text -> hmac(key, text) }
}

/** RFC 8446 7.1 Derive-Secret(Secret, Label, Messages). */
fun TlsCipherSuite.deriveSecret(secret: ByteArray, label: String, messages: ByteArray): ByteArray =
    hkdfExpandLabel(secret, label, hash(messages), hashLength)

/** RFC 8446 5.2-5.3 record protection under one traffic secret: write_key and write_iv, the nonce write_iv XOR the 64-bit record sequence number. */
class RecordProtection(val suite: TlsCipherSuite, secret: ByteArray) {
    val key = suite.hkdfExpandLabel(secret, "key", ByteArray(0), suite.keyLength)
    val iv = suite.hkdfExpandLabel(secret, "iv", ByteArray(0), 12)
    val gcm = if (suite == TlsCipherSuite.TLS_CHACHA20_POLY1305_SHA256) null else AesGcm(key)
    var sequence = 0L

    fun nonce(): ByteArray {
        val nonce = iv.copyOf()
        for (i in 0 until 8) nonce[4 + i] = (nonce[4 + i].toInt() xor (sequence ushr (56 - 8 * i)).toInt()).toByte()
        sequence++
        return nonce
    }

    /** TLSCiphertext carrying TLSInnerPlaintext { [content], [type] } without padding. */
    fun seal(type: Int, content: ByteArray): ByteArray {
        val inner = content + type.toByte()
        val length = inner.size + 16
        val header = byteArrayOf(Tls13Endpoint.ContentType.application_data.toByte(), 3, 3, (length shr 8).toByte(), length.toByte())
        val nonce = nonce()
        return header + if (gcm != null) gcm.encrypt(nonce, header, inner) else ChaCha20Poly1305.encrypt(key, nonce, header, inner)
    }

    /** TLSInnerPlaintext of encrypted_record under the record [header], null when it does not authenticate. */
    fun open(header: ByteArray, encrypted: ByteArray): ByteArray? {
        val nonce = nonce()
        return if (gcm != null) gcm.decrypt(nonce, header, encrypted) else ChaCha20Poly1305.decrypt(key, nonce, header, encrypted)
    }
}

/** RFC 8446 4.2.8 KeyShareEntry for [group]: an ephemeral key pair, key_exchange as 4.2.8.2 encodes it. */
class KeyShare(val group: TlsSupportedGroup) {
    val curve = when (group) {
        TlsSupportedGroup.P256 -> WeierstrassCurve.P256
        TlsSupportedGroup.P384 -> WeierstrassCurve.P384
        else -> null
    }
    val privateKey: ByteArray = curve?.privateKey() ?: ByteArray(32).also { platformGetRandom(it) }
    val keyExchange: ByteArray = curve?.publicKey(privateKey) ?: x25519(privateKey, X25519_BASE_POINT)

    /** RFC 8446 7.4: the ECDH x-coordinate, or the X25519 output refused when all zero; null for an invalid peer share. */
    fun sharedSecret(peer: ByteArray): ByteArray? {
        if (curve != null) return curve.ecdh(privateKey, peer)
        if (peer.size != 32) return null
        val shared = x25519(privateKey, peer)
        return if (shared.fold(0) { acc, b -> acc or b.toInt() } == 0) null else shared
    }
}

/**
 * RFC 8446 TLS 1.3 client connection: the full (EC)DHE handshake (no PSK, no 0-RTT) over [groups] with one key share and
 * HelloRetryRequest, the AEAD [cipherSuites], the server authenticated by [verifyServerCertificate] against [anchors]
 * ([serverName] checked when [verifyName]) and by CertificateVerify under one of [signatureSchemes] (fewer than all
 * offers every scheme for certificates in signature_algorithms_cert), an empty client Certificate when one is
 * requested, then NewSessionTicket (ignored) and KeyUpdate. Records go out unpadded.
 */
class Tls13Client(
    val serverName: String,
    val verifyName: Boolean,
    val anchors: Series<TrustAnchor>,
    val cipherSuites: List<TlsCipherSuite>,
    val groups: List<TlsSupportedGroup>,
    val applicationProtocols: List<String>,
    val time: () -> Long,
    val signatureSchemes: List<SignatureScheme> = SignatureScheme.entries,
) : Tls13Endpoint() {
    /** RFC 8446 A.1 client states. */
    enum class State { START, WAIT_SH, WAIT_EE, WAIT_CERT_CR, WAIT_CERT, WAIT_CV, WAIT_FINISHED, CONNECTED }

    var state = State.START
    val random = ByteArray(32).also { platformGetRandom(it) }
    var keyShare = KeyShare(groups.first())
    var offered = emptySet<Int>()
    override val connected: Boolean get() = state == State.CONNECTED
    override val negotiating: Boolean get() = state != State.START && !connected
    var certificateRequestContext: ByteArray? = null
    var endEntity: X509Certificate? = null

    init {
        require(cipherSuites.isNotEmpty() && cipherSuites.all { it.codePoint != null }) { "TLS 1.3 cipher suites" }
        require(groups.isNotEmpty() && groups.all { it.codePoint != null }) { "TLS 1.3 key exchange groups" }
    }

    /** The first flight: ClientHello in a TLSPlaintext record. */
    fun clientHello(): ByteArray {
        check(state == State.START) { "ClientHello already sent" }
        val hello = clientHelloMessage(null)
        transcript = hello
        state = State.WAIT_SH
        return record(ContentType.handshake, hello, 0x0301)
    }

    fun clientHelloMessage(cookie: ByteArray?): ByteArray {
        val extensions = LinkedHashMap<Int, ByteArray>()
        if (ipAddress(serverName) == null) extensions[ExtensionType.server_name] = vector16(byteArrayOf(0) + vector16(serverName.removeSuffix(".").encodeToByteArray()))
        extensions[ExtensionType.supported_versions] = vector8(u16(0x0304))
        extensions[ExtensionType.supported_groups] = vector16(concat(groups.map { u16(it.codePoint!!) }))
        extensions[ExtensionType.signature_algorithms] = vector16(concat(signatureSchemes.map { u16(it.code) }))
        if (signatureSchemes != SignatureScheme.entries)
            extensions[ExtensionType.signature_algorithms_cert] = vector16(concat(SignatureScheme.entries.map { u16(it.code) }))
        extensions[ExtensionType.key_share] = vector16(u16(keyShare.group.codePoint!!) + vector16(keyShare.keyExchange))
        if (applicationProtocols.isNotEmpty())
            extensions[ExtensionType.application_layer_protocol_negotiation] = vector16(concat(applicationProtocols.map { vector8(it.encodeToByteArray()) }))
        if (cookie != null) extensions[ExtensionType.cookie] = vector16(cookie)
        offered = extensions.keys.toSet()
        val body = u16(0x0303) + random + vector8(ByteArray(0)) + vector16(concat(cipherSuites.map { u16(it.codePoint!!) })) +
            vector8(byteArrayOf(0)) + vector16(concat(extensions.map { (type, data) -> u16(type) + vector16(data) }))
        return handshakeMessage(HandshakeType.client_hello, body)
    }

    override fun handshake(message: ByteArray) {
        val type = message[0].toInt() and 0xFF
        val body = Reader(message, 4)
        val expected = when (state) {
            State.WAIT_SH -> type == HandshakeType.server_hello
            State.WAIT_EE -> type == HandshakeType.encrypted_extensions
            State.WAIT_CERT_CR -> type == HandshakeType.certificate_request || type == HandshakeType.certificate
            State.WAIT_CERT -> type == HandshakeType.certificate
            State.WAIT_CV -> type == HandshakeType.certificate_verify
            State.WAIT_FINISHED -> type == HandshakeType.finished
            State.CONNECTED -> type == HandshakeType.new_session_ticket || type == HandshakeType.key_update
            State.START -> false
        }
        if (!expected) throw TlsAlert(AlertDescription.unexpected_message)
        when (type) {
            HandshakeType.server_hello -> serverHello(message, body)
            HandshakeType.encrypted_extensions -> encryptedExtensions(message, body)
            HandshakeType.certificate_request -> certificateRequest(message, body)
            HandshakeType.certificate -> certificate(message, body)
            HandshakeType.certificate_verify -> certificateVerify(message, body)
            HandshakeType.finished -> finished(message, body)
            HandshakeType.new_session_ticket -> newSessionTicket(body)
            HandshakeType.key_update -> keyUpdate(body)
        }
    }

    /** 4.2: an extension the ClientHello did not offer is unsupported_extension; an offered one this message may not carry, illegal_parameter. */
    fun permit(extensions: Map<Int, ByteArray>, allowed: Set<Int>, unsolicited: Set<Int> = emptySet()) {
        for (type in extensions.keys) {
            if (type in unsolicited) continue
            if (type !in offered) throw TlsAlert(AlertDescription.unsupported_extension)
            if (type !in allowed) throw TlsAlert(AlertDescription.illegal_parameter)
        }
    }

    fun serverHello(message: ByteArray, body: Reader) {
        if (body.u16() != 0x0303) throw TlsAlert(AlertDescription.protocol_version)
        val serverRandom = body.bytes(32)
        if (body.vector8().isNotEmpty()) throw TlsAlert(AlertDescription.illegal_parameter)
        val code = body.u16()
        val selected = cipherSuites.firstOrNull { it.codePoint == code } ?: throw TlsAlert(AlertDescription.illegal_parameter)
        if (body.u8() != 0) throw TlsAlert(AlertDescription.illegal_parameter)
        // a ServerHello without extensions negotiates TLS 1.2 or below
        if (body.remaining == 0) throw TlsAlert(AlertDescription.protocol_version)
        val extensions = extensions(body)
        body.end()
        val version = extensions[ExtensionType.supported_versions] ?: throw TlsAlert(AlertDescription.protocol_version)
        if (!version.contentEquals(u16(0x0304))) throw TlsAlert(AlertDescription.illegal_parameter)
        if (serverRandom.contentEquals(HELLO_RETRY_REQUEST)) return helloRetryRequest(message, selected, extensions)
        if (retried && selected != suite) throw TlsAlert(AlertDescription.illegal_parameter)
        permit(extensions, setOf(ExtensionType.supported_versions, ExtensionType.key_share))
        val share = Reader(extensions[ExtensionType.key_share] ?: throw TlsAlert(AlertDescription.missing_extension))
        val group = share.u16()
        val keyExchange = share.vector16()
        share.end()
        if (group != keyShare.group.codePoint) throw TlsAlert(AlertDescription.illegal_parameter)
        val shared = keyShare.sharedSecret(keyExchange) ?: throw TlsAlert(AlertDescription.illegal_parameter)
        suite = selected
        transcript += message
        handshakeSecrets(shared)
        read = RecordProtection(selected, serverHandshakeTrafficSecret)
        write = RecordProtection(selected, clientHandshakeTrafficSecret)
        keyChange()
        state = State.WAIT_EE
    }

    /** 4.1.4: the requested group's share (and any cookie) in a second ClientHello, ClientHello1 replaced in the transcript by message_hash. */
    fun helloRetryRequest(message: ByteArray, selected: TlsCipherSuite, extensions: Map<Int, ByteArray>) {
        if (retried) throw TlsAlert(AlertDescription.unexpected_message)
        retried = true
        permit(extensions, setOf(ExtensionType.supported_versions, ExtensionType.key_share), setOf(ExtensionType.cookie))
        val requested = extensions[ExtensionType.key_share]?.let { data -> Reader(data).run { u16().also { end() } } }
        val cookie = extensions[ExtensionType.cookie]?.let { data -> Reader(data).run { vector16().also { end() } } }
        if (requested == null && cookie == null) throw TlsAlert(AlertDescription.illegal_parameter)
        if (requested != null) {
            val group = groups.firstOrNull { it.codePoint == requested } ?: throw TlsAlert(AlertDescription.illegal_parameter)
            if (group == keyShare.group) throw TlsAlert(AlertDescription.illegal_parameter)
            keyShare = KeyShare(group)
        }
        suite = selected
        val hello1 = selected.hash(transcript)
        transcript = handshakeMessage(HandshakeType.message_hash, hello1) + message
        val hello = clientHelloMessage(cookie)
        transcript += hello
        outgoing += record(ContentType.handshake, hello)
    }

    fun encryptedExtensions(message: ByteArray, body: Reader) {
        val extensions = extensions(body)
        body.end()
        permit(extensions, setOf(ExtensionType.server_name, ExtensionType.supported_groups, ExtensionType.application_layer_protocol_negotiation))
        extensions[ExtensionType.server_name]?.let { if (it.isNotEmpty()) throw TlsAlert(AlertDescription.decode_error) }
        extensions[ExtensionType.application_layer_protocol_negotiation]?.let { data ->
            val list = Reader(data).run { reader(u16()).also { end() } }
            val name = list.vector8().decodeToString()
            list.end()
            if (name !in applicationProtocols) throw TlsAlert(AlertDescription.illegal_parameter)
            applicationProtocol = name
        }
        transcript += message
        state = State.WAIT_CERT_CR
    }

    fun certificateRequest(message: ByteArray, body: Reader) {
        val context = body.vector8()
        val extensions = extensions(body)
        body.end()
        if (ExtensionType.signature_algorithms !in extensions) throw TlsAlert(AlertDescription.missing_extension)
        certificateRequestContext = context
        transcript += message
        state = State.WAIT_CERT
    }

    fun certificate(message: ByteArray, body: Reader) {
        if (body.vector8().isNotEmpty()) throw TlsAlert(AlertDescription.illegal_parameter)
        val list = body.reader(body.u24())
        body.end()
        val chain = ArrayList<ByteArray>()
        while (list.remaining > 0) {
            val data = list.vector24()
            if (data.isEmpty()) throw TlsAlert(AlertDescription.decode_error)
            // CertificateEntry extensions answer ClientHello ones; none were offered
            if (list.vector16().isNotEmpty()) throw TlsAlert(AlertDescription.unsupported_extension)
            chain += data
        }
        if (chain.isEmpty()) throw TlsAlert(AlertDescription.decode_error)
        endEntity = try {
            verifyServerCertificate(chain, anchors, if (verifyName) serverName.removeSuffix(".") else null, time())
        } catch (e: CertificateException) {
            throw TlsAlert(e.error.alert, e)
        }
        transcript += message
        state = State.WAIT_CV
    }

    fun certificateVerify(message: ByteArray, body: Reader) {
        val code = body.u16()
        val signature = body.vector16()
        body.end()
        val algorithm = signatureSchemes.firstOrNull { it.code == code }?.algorithm ?: throw TlsAlert(AlertDescription.illegal_parameter)
        try {
            verifySignature(algorithm, endEntity!!.subjectPublicKeyInfo, certificateVerifyContent(), signature)
        } catch (e: CertificateException) {
            throw TlsAlert(e.error.alert, e)
        }
        transcript += message
        state = State.WAIT_FINISHED
    }

    fun finished(message: ByteArray, body: Reader) {
        val selected = suite!!
        val received = body.bytes(selected.hashLength)
        body.end()
        if (!constantTimeEquals(verifyData(serverHandshakeTrafficSecret), received)) throw TlsAlert(AlertDescription.decrypt_error)
        transcript += message
        val (client, server) = applicationSecrets()
        writeSecret = client
        readSecret = server
        read = RecordProtection(selected, readSecret)
        keyChange()
        val flight = ArrayList<ByteArray>()
        certificateRequestContext?.let { context ->
            val certificate = handshakeMessage(HandshakeType.certificate, vector8(context) + u24(0))
            transcript += certificate
            flight += certificate
        }
        val clientFinished = handshakeMessage(HandshakeType.finished, verifyData(clientHandshakeTrafficSecret))
        transcript += clientFinished
        flight += clientFinished
        outgoing += write!!.seal(ContentType.handshake, concat(flight))
        write = RecordProtection(selected, writeSecret)
        state = State.CONNECTED
    }

    fun newSessionTicket(body: Reader) {
        body.bytes(8)
        body.vector8()
        if (body.vector16().isEmpty()) throw TlsAlert(AlertDescription.decode_error)
        body.vector16()
        body.end()
    }
}
