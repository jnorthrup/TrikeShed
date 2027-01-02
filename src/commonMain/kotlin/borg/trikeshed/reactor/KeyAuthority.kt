@file:OptIn(ExperimentalEncodingApi::class)

package borg.trikeshed.reactor

import borg.trikeshed.ipns.*
import borg.trikeshed.job.*
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.platform.spi.*
import kotlinx.datetime.*
import kotlin.coroutines.CoroutineContext
import kotlin.io.encoding.*

/** The curve a [SignatureScheme] signs on, null for one that is not ECDSA's. */
val SignatureScheme.curve: WeierstrassCurve?
    get() = when (this) {
        SignatureScheme.ecdsa_secp256r1_sha256 -> WeierstrassCurve.P256
        SignatureScheme.ecdsa_secp384r1_sha384 -> WeierstrassCurve.P384
        else -> null
    }

/** A private key that signs under [scheme]: the big-endian scalar of an ECDSA curve, or an Ed25519 seed. */
class SigningKey(val scheme: SignatureScheme, val secret: ByteArray) {
    /** The subjectPublicKey octets: an uncompressed point, or the Ed25519 public key. */
    val publicKey: ByteArray = scheme.curve?.publicKey(secret) ?: if (scheme == SignatureScheme.ed25519) Ed25519.publicKey(secret) else TODO("$scheme private key")

    /** RFC 5280 4.1 SubjectPublicKeyInfo contents, as [X509Certificate] keeps them. */
    val subjectPublicKeyInfo: ByteArray get() = der(0x30, scheme.algorithm!!.publicKeyAlgorithm) + der(0x03, ByteArray(1), publicKey)

    /** RFC 7093 2 method 1: the leftmost 160 bits of the public key's SHA-256. */
    val identifier: ByteArray get() = Sha256Pure.digest(publicKey).copyOf(20)

    /** RFC 5958 PrivateKeyInfo, version 0: RFC 5915's ECPrivateKey with its public key, or RFC 8410's CurvePrivateKey. */
    val pkcs8: ByteArray
        get() = der(
            0x30, derInteger(ByteArray(0)), der(0x30, scheme.algorithm!!.publicKeyAlgorithm),
            der(
                0x04,
                if (scheme.curve == null) der(0x04, secret)
                else der(0x30, derInteger(byteArrayOf(1)), der(0x04, secret), der(0xA1, der(0x03, ByteArray(1), publicKey))),
            ),
        )

    fun sign(message: ByteArray): ByteArray = when (scheme) {
        SignatureScheme.ecdsa_secp256r1_sha256 -> WeierstrassCurve.P256.sign(secret, Sha256Pure.digest(message), ::hmacSha256)
        SignatureScheme.ecdsa_secp384r1_sha384 -> WeierstrassCurve.P384.sign(secret, Sha384Pure.digest(message), ::hmacSha384)
        SignatureScheme.ed25519 -> Ed25519.sign(secret, message)
        else -> TODO("$scheme signature")
    }

    companion object {
        /** The schemes there is a signer for; an RSA key is verified with here, and not signed with. */
        val SCHEMES = s_[SignatureScheme.ecdsa_secp256r1_sha256, SignatureScheme.ecdsa_secp384r1_sha384, SignatureScheme.ed25519]

        fun generate(scheme: SignatureScheme): SigningKey =
            SigningKey(scheme, scheme.curve?.privateKey() ?: ByteArray(32).also { platformGetRandom(it) })

        /** What [SigningKey.pkcs8] writes, and RFC 5958's version 1 with its trailing fields, which are not read. */
        fun pkcs8(encoded: ByteArray): SigningKey {
            val outer = Der(encoded, 0, encoded.size)
            val info = outer.next(0x30)
            outer.end()
            require(info.integer().let { it.isEmpty() || it.contentEquals(byteArrayOf(1)) }) { "PrivateKeyInfo version" }
            val algorithm = info.next(0x30).value()
            val scheme = SCHEMES.view.firstOrNull { it.algorithm!!.publicKeyAlgorithm.contentEquals(algorithm) }
                ?: TODO("private key of algorithm ${algorithm.toHexString()}")
            val key = info.next(0x04)
            if (scheme.curve == null) return SigningKey(scheme, key.next(0x04).value())
            val sequence = key.next(0x30)
            require(sequence.integer().contentEquals(byteArrayOf(1))) { "ECPrivateKey version" }
            return SigningKey(scheme, sequence.next(0x04).value())
        }
    }
}

/** What a TLS server proves itself with: its certificate [chain], end entity first, and the end entity's [privateKey]. */
class TlsIdentity(val chain: Series<ByteArray>, val privateKey: SigningKey) {
    init {
        require(chain.size > 0 && X509Certificate(chain[0]).subjectPublicKeyInfo.contentEquals(privateKey.subjectPublicKeyInfo)) { "the first certificate is not the private key's" }
    }

    val certificatePem: String get() = chain.view.joinToString("") { pem("CERTIFICATE", it) }
    val privateKeyPem: String get() = pem("PRIVATE KEY", privateKey.pkcs8)

    companion object {
        /** From the PEM text that [TlsConfig.certificateFile] and [TlsConfig.privateKeyFile] hold. */
        fun pem(certificates: String, privateKey: String): TlsIdentity =
            TlsIdentity(pemSections(certificates, "CERTIFICATE").toSeries(), SigningKey.pkcs8(pemSections(privateKey, "PRIVATE KEY").first()))
    }
}

/** RFC 5280 4.1.2.5 Time: UTCTime through 2049, GeneralizedTime after. */
fun certificateTime(seconds: Long): ByteArray {
    val time = Instant.fromEpochSeconds(seconds).toLocalDateTime(TimeZone.UTC)
    val digits = (s_[time.monthNumber, time.dayOfMonth, time.hour, time.minute, time.second] α { it.toString().padStart(2, '0') }).view.joinToString("") + "Z"
    return if (time.year < 2050) der(0x17, ((time.year % 100).toString().padStart(2, '0') + digits).encodeToByteArray())
    else der(0x18, (time.year.toString() + digits).encodeToByteArray())
}

/** RFC 5280 4.1.2.4 Name contents of one commonName. */
fun commonName(name: String): ByteArray = der(0x31, der(0x30, der(0x06, byteArrayOf(0x55, 4, 3)), der(0x0C, name.encodeToByteArray())))

/** RFC 5280 4.1 Extension id-ce [id] (2.5.29.[id]) with the DER [value]. */
fun certificateExtension(id: Int, critical: Boolean, value: ByteArray): ByteArray =
    der(0x30, der(0x06, byteArrayOf(0x55, 0x1d, id.toByte())), if (critical) der(0x01, byteArrayOf(-1)) else ByteArray(0), der(0x04, value))

/** RFC 5280 4.1 Certificate, version 3, with a random 127-bit serial number, over [issuer]'s and [subject]'s Name contents, signed by [signer]. */
fun signedCertificate(
    issuer: ByteArray, subject: ByteArray, subjectPublicKeyInfo: ByteArray, notBefore: Long, notAfter: Long,
    extensions: Series<ByteArray>, signer: SigningKey,
): ByteArray {
    val serial = ByteArray(16).also { platformGetRandom(it) }
    serial[0] = (serial[0].toInt() and 0x7F or 0x40).toByte()
    val algorithm = der(0x30, signer.scheme.algorithm!!.signatureAlgorithm)
    val tbs = der(
        0x30, der(0xA0, derInteger(byteArrayOf(2))), derInteger(serial), algorithm, der(0x30, issuer),
        der(0x30, certificateTime(notBefore), certificateTime(notAfter)), der(0x30, subject), der(0x30, subjectPublicKeyInfo),
        der(0xA3, der(0x30, *extensions.toArray())),
    )
    return der(0x30, tbs, algorithm, der(0x03, ByteArray(1), signer.sign(tbs)))
}

/**
 * A private certificate authority as an Element, found by its [Key]: a self-signed CA [certificate] and its [privateKey], under
 * which [issue] makes a server its [TlsIdentity]. Peers trust it by [certificatePem]. Where the private key is kept is its
 * holder's: [privateKeyPem] is its text, and [Key.pem] reads both back.
 */
class KeyAuthority(val certificate: ByteArray, val privateKey: SigningKey, val time: () -> Long = CLOCK) : CoroutineContext.Element {
    companion object Key : CoroutineContext.Key<KeyAuthority> {
        const val DAY = 86400L

        /** Seconds since 1970. */
        val CLOCK: () -> Long = { Clock.System.now().epochSeconds }

        /** An authority called [name] that begins now: no intermediates below it, for [days]. */
        fun generate(
            name: String, scheme: SignatureScheme = SignatureScheme.ecdsa_secp256r1_sha256, days: Int = 3650, time: () -> Long = CLOCK,
        ): KeyAuthority {
            val key = SigningKey.generate(scheme)
            val now = time()
            val extensions = s_[
                certificateExtension(19, true, der(0x30, der(0x01, byteArrayOf(-1)), derInteger(ByteArray(0)))), // cA, pathLenConstraint 0
                certificateExtension(15, true, der(0x03, byteArrayOf(1, 0x06))), // keyCertSign, cRLSign
                certificateExtension(14, false, der(0x04, key.identifier)),
            ]
            val subject = commonName(name)
            return KeyAuthority(signedCertificate(subject, subject, key.subjectPublicKeyInfo, now - DAY, now + days * DAY, extensions, key), key, time)
        }

        /** An authority from the PEM text of its CERTIFICATE and its PRIVATE KEY. */
        fun pem(certificate: String, privateKey: String, time: () -> Long = CLOCK): KeyAuthority =
            TlsIdentity.pem(certificate, privateKey).let { KeyAuthority(it.chain[0], it.privateKey, time) }
    }

    override val key: CoroutineContext.Key<KeyAuthority> get() = Key

    val authority = X509Certificate(certificate)
    val certificatePem: String get() = pem("CERTIFICATE", certificate)
    val privateKeyPem: String get() = pem("PRIVATE KEY", privateKey.pkcs8)

    /** What a client verifies this authority's identities against. */
    val anchor: TrustAnchor get() = TrustAnchor.of(certificate)

    /**
     * A new private key under [scheme] and its certificate for [names], DNS names (`*.` for any one label) and IP addresses, from
     * now for [days] or as long as the authority lasts.
     */
    fun issue(names: Series<String>, days: Int = 90, scheme: SignatureScheme = SignatureScheme.ecdsa_secp256r1_sha256): TlsIdentity {
        require(names.size > 0) { "an identity needs a name" }
        val alternatives = names α { name ->
            val address = ipAddress(name)
            if (address != null) der(0x87, address) else {
                val dns = name.encodeToByteArray()
                require(isValidDnsId(dns, DnsIdRole.Presented, true)) { "not a DNS name or an IP address: $name" }
                der(0x82, dns)
            }
        }
        val key = SigningKey.generate(scheme)
        val now = time()
        val issuerIdentifier = authority.subjectKeyIdentifier?.let { Der(it, 0, it.size).next(0x04).value() } ?: privateKey.identifier
        val extensions = s_[
            certificateExtension(17, false, der(0x30, *alternatives.toArray())),
            certificateExtension(15, true, der(0x03, byteArrayOf(7, 0x80.toByte()))), // digitalSignature
            certificateExtension(37, false, der(0x30, der(0x06, ID_KP_SERVER_AUTH))),
            certificateExtension(14, false, der(0x04, key.identifier)),
            certificateExtension(35, false, der(0x30, der(0x80, issuerIdentifier))),
        ]
        val leaf = signedCertificate(
            authority.subject, commonName(names[0]), key.subjectPublicKeyInfo, maxOf(now - DAY, authority.notBefore),
            minOf(now + days * DAY, authority.notAfter), extensions, privateKey,
        )
        return TlsIdentity(s_[leaf], key)
    }

    /** The identity of [names] for as long as it is asked for: [issue]d at the first call, and again when a third of its [days] is left. */
    fun identity(names: Series<String>, days: Int = 90): () -> TlsIdentity {
        var held: Join<TlsIdentity, Long>? = null
        return {
            val now = time()
            held?.takeIf { now < it.b }?.a ?: issue(names, days).also { held = it j (now + days * DAY * 2 / 3) }
        }
    }
}
