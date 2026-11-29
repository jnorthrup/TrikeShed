package borg.trikeshed.ssh

import borg.trikeshed.ipns.Ed25519
import borg.trikeshed.job.*
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.platform.spi.platformGetRandom
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** An RFC 4253 6.6 public key blob: `string type | type-specific fields`. */
class SshPublicKey(val blob: ByteArray) {
    val type: String get() = SshReader(blob).text()

    /** OpenSSH's SHA256 fingerprint: unpadded base64 of SHA-256 over the blob. */
    @OptIn(ExperimentalEncodingApi::class)
    val fingerprint: String get() = "SHA256:" + Base64.withPadding(Base64.PaddingOption.ABSENT).encode(sha256(blob))

    override fun equals(other: Any?): Boolean = other is SshPublicKey && blob.contentEquals(other.blob)
    override fun hashCode(): Int = blob.contentHashCode()

    companion object {
        /** `ssh-ed25519 AAAA... comment`, the authorized_keys and .pub form without options. */
        @OptIn(ExperimentalEncodingApi::class)
        fun parse(line: String): SshPublicKey {
            val fields = line.trim().split(' ', '\t').filter { it.isNotEmpty() }
            require(fields.size >= 2) { "SSH public key line needs a type and a base64 blob" }
            return SshPublicKey(Base64.decode(fields[1])).also { require(it.type == fields[0]) { "SSH public key type ${fields[0]} differs from its blob ${it.type}" } }
        }
    }
}

/** What accepts a server host key on the client: explicit, never defaulted to yes. */
fun interface SshHostKeyPolicy {
    suspend fun accepts(key: SshPublicKey): Boolean

    companion object {
        /** Only the key whose [SshPublicKey.fingerprint] is one of [fingerprints]. */
        fun pinned(vararg fingerprints: String): SshHostKeyPolicy = SshHostKeyPolicy { it.fingerprint in fingerprints }
    }
}

/** A private key that signs: a server host key or a client identity. */
interface SshSigner {
    val publicKey: SshPublicKey

    /** The signature algorithm names this key signs under, preferred first. */
    val algorithms: List<String>

    /** RFC 4253 6.6 signature blob, `string algorithm | string signature`, over [data]. */
    fun sign(data: ByteArray, algorithm: String = algorithms.first()): ByteArray
}

class SshEd25519Key(val seed: ByteArray) : SshSigner {
    init { require(seed.size == 32) { "Ed25519 seed is 32 bytes" } }

    override val publicKey = SshPublicKey(SshWriter().string("ssh-ed25519").string(Ed25519.publicKey(seed)).bytes())
    override val algorithms = _l["ssh-ed25519"]

    override fun sign(data: ByteArray, algorithm: String): ByteArray {
        require(algorithm == "ssh-ed25519") { "an Ed25519 key signs only ssh-ed25519" }
        return SshWriter().string("ssh-ed25519").string(Ed25519.sign(seed, data)).bytes()
    }

    companion object {
        fun generate(): SshEd25519Key = SshEd25519Key(ByteArray(32).also(::platformGetRandom))

        /** An unencrypted OpenSSH private key file (PROTOCOL.key `openssh-key-v1`) holding one ssh-ed25519 key. */
        @OptIn(ExperimentalEncodingApi::class)
        fun parse(pem: String): SshEd25519Key {
            val body = pem.lines().filter { it.isNotBlank() && !it.startsWith("-----") }.joinToString("")
            val file = SshReader(Base64.decode(body))
            val magic = "openssh-key-v1\u0000".encodeToByteArray()
            require(file.remaining >= magic.size && file.buffer.copyOf(magic.size).contentEquals(magic)) { "not an openssh-key-v1 file" }
            file.at += magic.size
            val cipher = file.text()
            val kdf = file.text()
            file.string()
            require(cipher == "none" && kdf == "none") { "encrypted OpenSSH private keys are not supported" }
            require(file.uint32() == 1) { "one key per file" }
            file.string()
            val private = SshReader(file.string())
            require(private.uint32() == private.uint32()) { "OpenSSH private key check integers differ" }
            require(private.text() == "ssh-ed25519") { "only ssh-ed25519 private keys are supported" }
            private.string()
            val secret = private.string()
            require(secret.size == 64) { "ssh-ed25519 private field is seed | public key" }
            return SshEd25519Key(secret.copyOf(32))
        }
    }
}

/**
 * Verification of RFC 4253 6.6 signature blobs by the key types that have a verifier here: ssh-ed25519, ssh-rsa keys under
 * rsa-sha2-256 and rsa-sha2-512 (RFC 8332), ecdsa-sha2-nistp256 (RFC 5656). ssh-rsa under SHA-1 is not accepted.
 */
fun SshPublicKey.verify(data: ByteArray, signature: ByteArray): Boolean = try {
    val key = SshReader(blob)
    val type = key.text()
    val sig = SshReader(signature)
    val algorithm = sig.text()
    val value = sig.string()
    when (type) {
        "ssh-ed25519" -> algorithm == "ssh-ed25519" && Ed25519.verify(key.string(), data, value)
        "ssh-rsa" -> {
            val e = key.mpint()
            val rsa = RSAPublicKey(key.mpint(), e)
            when (algorithm) {
                "rsa-sha2-256" -> RS256.verify(rsa, data, value)
                "rsa-sha2-512" -> RSASSA_PKCS1_v1_5.verify(rsa, RSASSA_PKCS1_v1_5.SHA512, Sha512Pure.digest(data), value)
                else -> false
            }
        }
        "ecdsa-sha2-nistp256" -> {
            key.string()
            val q = key.string()
            val pair = SshReader(value)
            algorithm == "ecdsa-sha2-nistp256" && WeierstrassCurve.P256.verify(q, sha256(data), pair.mpint(), pair.mpint())
        }
        else -> false
    }
} catch (_: SshException) {
    false
} catch (_: IllegalArgumentException) {
    false
}
