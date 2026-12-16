package borg.trikeshed.ssh

import borg.trikeshed.job.*
import borg.trikeshed.lib.*

/** RFC 4253 6.1: a packet of at most 256 KiB is accepted, as OpenSSH accepts. */
const val SSH_MAX_PACKET = 262144

/** The names this implementation negotiates, in preference order (RFC 4253 7.1, RFC 5656, RFC 8731, OpenSSH PROTOCOL). */
object SshAlgorithms {
    val kex = _l["curve25519-sha256", "curve25519-sha256@libssh.org", "ecdh-sha2-nistp256"]
    val hostKey = _l["ssh-ed25519", "rsa-sha2-512", "rsa-sha2-256", "ecdsa-sha2-nistp256"]

    /** User authentication keys this implementation verifies (RFC 4252 5.6.1, RFC 8332, RFC 5656): a different purpose from the host key. */
    val userKey = _l["ssh-ed25519", "rsa-sha2-512", "rsa-sha2-256", "ecdsa-sha2-nistp256"]
    val cipher = _l["chacha20-poly1305@openssh.com", "aes256-gcm@openssh.com", "aes128-gcm@openssh.com", "aes256-ctr", "aes128-ctr"]
    val mac = _l["hmac-sha2-256-etm@openssh.com", "hmac-sha2-512-etm@openssh.com", "hmac-sha2-256", "hmac-sha2-512"]
    const val strictClient = "kex-strict-c-v00@openssh.com"
    const val strictServer = "kex-strict-s-v00@openssh.com"

    /** Key and IV octets a cipher takes from the RFC 4253 7.2 derivation. */
    fun keyLength(cipher: String): Int = when (cipher) {
        "chacha20-poly1305@openssh.com" -> 64
        "aes256-gcm@openssh.com", "aes256-ctr" -> 32
        "aes128-gcm@openssh.com", "aes128-ctr" -> 16
        else -> throw SshException(SshDisconnectReason.KEY_EXCHANGE_FAILED, "unsupported cipher $cipher")
    }

    fun ivLength(cipher: String): Int = when (cipher) {
        "chacha20-poly1305@openssh.com" -> 0
        "aes256-gcm@openssh.com", "aes128-gcm@openssh.com" -> 12
        else -> 16
    }

    /** A cipher that authenticates itself takes no MAC key. */
    fun aead(cipher: String): Boolean = cipher.startsWith("chacha20") || cipher.endsWith("-gcm@openssh.com")

    fun macKeyLength(mac: String): Int = if ("sha2-512" in mac) 64 else 32

    fun codec(cipher: String, mac: String, key: ByteArray, iv: ByteArray, macKey: ByteArray): SshPacketCodec = when (cipher) {
        "chacha20-poly1305@openssh.com" -> SshChaChaCodec(key)
        "aes256-gcm@openssh.com", "aes128-gcm@openssh.com" -> SshGcmCodec(key, iv)
        else -> SshCtrCodec(key, iv, macKey, macKey.size, mac.endsWith("-etm@openssh.com"))
    }
}

/**
 * One direction of the RFC 4253 6 binary packet protocol. [seal] takes a packet body, `padding_length | payload | padding`,
 * and returns the wire bytes; [total] reports how many wire bytes the next packet occupies once [have] bytes of it are in
 * [wire] (0 while the length is not yet readable); [open] returns the body of one whole packet, or null when it does not authenticate.
 */
interface SshPacketCodec {
    /** The block the body is padded to. */
    val align: Int

    /** True when the 4-byte packet_length is inside the aligned region (no AEAD, no encrypt-then-MAC). */
    val lengthAligned: Boolean
    fun total(sequence: Int, wire: ByteArray, have: Int): Int
    fun open(sequence: Int, wire: ByteArray, total: Int): ByteArray?
    fun seal(sequence: Int, body: ByteArray): ByteArray
}

fun be32(bytes: ByteArray, at: Int): Int =
    ((bytes[at].toInt() and 0xFF) shl 24) or ((bytes[at + 1].toInt() and 0xFF) shl 16) or ((bytes[at + 2].toInt() and 0xFF) shl 8) or (bytes[at + 3].toInt() and 0xFF)

fun putBe32(bytes: ByteArray, at: Int, value: Int) {
    for (i in 0..3) bytes[at + i] = (value ushr (24 - 8 * i)).toByte()
}

fun packetLength(length: Int): Int {
    if (length < 5 || length > SSH_MAX_PACKET) throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "SSH packet length $length")
    return length
}

/** Before the first NEWKEYS: packet_length | body, no protection. */
object SshNoneCodec : SshPacketCodec {
    override val align = 8
    override val lengthAligned = true
    override fun total(sequence: Int, wire: ByteArray, have: Int): Int = if (have < 4) 0 else 4 + packetLength(be32(wire, 0))
    override fun open(sequence: Int, wire: ByteArray, total: Int): ByteArray? = wire.copyOfRange(4, total)
    override fun seal(sequence: Int, body: ByteArray): ByteArray = ByteArray(4 + body.size).also { putBe32(it, 0, body.size); body.copyInto(it, 4) }
}

/**
 * chacha20-poly1305@openssh.com (OpenSSH PROTOCOL.chacha20poly1305): a 64-byte key, K_2 for the payload and the Poly1305 key,
 * K_1 for the length; the nonce is the packet sequence number as 64-bit big endian.
 */
class SshChaChaCodec(key: ByteArray) : SshPacketCodec {
    val main = key.copyOfRange(0, 32)
    val header = key.copyOfRange(32, 64)
    override val align = 8
    override val lengthAligned = false

    fun nonce(sequence: Int): ByteArray = ByteArray(12).also { putBe32(it, 8, sequence) }

    override fun total(sequence: Int, wire: ByteArray, have: Int): Int {
        if (have < 4) return 0
        val length = ChaCha20.encrypt(header, 0, nonce(sequence), wire.copyOf(4))
        return 4 + packetLength(be32(length, 0)) + 16
    }

    fun tag(sequence: Int, wire: ByteArray, length: Int): ByteArray =
        Poly1305(ChaCha20.block(main, 0, nonce(sequence)).copyOf(32)).also { it.update(wire, 0, length) }.finish()

    override fun open(sequence: Int, wire: ByteArray, total: Int): ByteArray? {
        val sealed = total - 16
        if (!constantTimeEquals(tag(sequence, wire, sealed), wire.copyOfRange(sealed, total))) return null
        return ChaCha20.encrypt(main, 1, nonce(sequence), wire.copyOfRange(4, sealed))
    }

    override fun seal(sequence: Int, body: ByteArray): ByteArray {
        val nonce = nonce(sequence)
        val wire = ByteArray(4 + body.size + 16)
        putBe32(wire, 0, body.size)
        ChaCha20.encrypt(header, 0, nonce, wire.copyOf(4)).copyInto(wire)
        ChaCha20.encrypt(main, 1, nonce, body).copyInto(wire, 4)
        tag(sequence, wire, 4 + body.size).copyInto(wire, 4 + body.size)
        return wire
    }
}

/** aes128-gcm@openssh.com and aes256-gcm@openssh.com (RFC 5647 7.1, OpenSSH): packet_length in the clear as AAD, the nonce a fixed field and a big-endian invocation counter. */
class SshGcmCodec(key: ByteArray, iv: ByteArray) : SshPacketCodec {
    val gcm = AesGcm(key)
    val nonce = iv.copyOf(12)
    override val align = 16
    override val lengthAligned = false

    override fun total(sequence: Int, wire: ByteArray, have: Int): Int = if (have < 4) 0 else 4 + packetLength(be32(wire, 0)) + 16

    /** The invocation counter is the last eight nonce octets; it advances by one per packet. */
    fun advance() {
        var i = 11
        while (i >= 4) {
            nonce[i]++
            if (nonce[i] != 0.toByte()) break
            i--
        }
    }

    override fun open(sequence: Int, wire: ByteArray, total: Int): ByteArray? =
        gcm.decrypt(nonce, wire.copyOf(4), wire.copyOfRange(4, total)).also { advance() }

    override fun seal(sequence: Int, body: ByteArray): ByteArray {
        val aad = ByteArray(4).also { putBe32(it, 0, body.size) }
        return (aad + gcm.encrypt(nonce, aad, body)).also { advance() }
    }
}

/**
 * aes128-ctr and aes256-ctr (RFC 4344) under an HMAC-SHA-2 MAC (RFC 6668), plain or encrypt-then-MAC (OpenSSH PROTOCOL):
 * the MAC covers the sequence number and either the plaintext packet or, for -etm, the length and the ciphertext.
 */
class SshCtrCodec(key: ByteArray, iv: ByteArray, val macKey: ByteArray, val macLength: Int, val etm: Boolean) : SshPacketCodec {
    val aes = Aes(key)
    val counter = iv.copyOf(16)
    var head: ByteArray? = null
    override val align = 16
    override val lengthAligned = !etm

    fun mac(sequence: Int, vararg parts: ByteArray): ByteArray {
        val text = ByteArray(4).also { putBe32(it, 0, sequence) } + parts.fold(ByteArray(0)) { a, b -> a + b }
        return if (macLength == 64) hmacSha512(macKey, text) else hmacSha256(macKey, text)
    }

    /** The key stream of the 128-bit big-endian counter over [bytes] in place; GCTR runs between low-word wraps. */
    fun crypt(bytes: ByteArray, from: Int = 0, count: Int = bytes.size) {
        var done = 0
        while (done < count) {
            val low = be32(counter, 12).toLong() and 0xFFFFFFFFL
            val blocks = minOf((count - done + 15) / 16L, (1L shl 32) - low)
            val take = minOf(count - done, (blocks * 16).toInt())
            aes.gctr(counter, low.toInt(), bytes, from + done, take, bytes, from + done)
            var carry = blocks
            var i = 15
            while (carry != 0L && i >= 0) {
                carry += counter[i].toLong() and 0xFF
                counter[i] = carry.toByte()
                carry = carry ushr 8
                i--
            }
            done += take
        }
    }

    override fun total(sequence: Int, wire: ByteArray, have: Int): Int {
        if (etm) return if (have < 4) 0 else 4 + packetLength(be32(wire, 0)) + macLength
        if (have < 16) return 0
        val first = head ?: wire.copyOf(16).also { crypt(it); head = it }
        val length = packetLength(be32(first, 0))
        if ((4 + length) % 16 != 0) throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "SSH packet is not block aligned")
        return 4 + length + macLength
    }

    override fun open(sequence: Int, wire: ByteArray, total: Int): ByteArray? {
        val sealed = total - macLength
        val tag = wire.copyOfRange(sealed, total)
        if (etm) {
            if (!constantTimeEquals(mac(sequence, wire.copyOf(sealed)), tag)) return null
            return wire.copyOfRange(4, sealed).also { crypt(it) }
        }
        val plain = ByteArray(sealed)
        requireNotNull(head).copyInto(plain)
        wire.copyInto(plain, 16, 16, sealed)
        crypt(plain, 16, sealed - 16)
        head = null
        if (!constantTimeEquals(mac(sequence, plain), tag)) return null
        return plain.copyOfRange(4, sealed)
    }

    override fun seal(sequence: Int, body: ByteArray): ByteArray {
        val length = ByteArray(4).also { putBe32(it, 0, body.size) }
        if (etm) {
            val cipher = body.copyOf().also { crypt(it) }
            return length + cipher + mac(sequence, length, cipher)
        }
        val plain = length + body
        val tag = mac(sequence, plain)
        crypt(plain)
        return plain + tag
    }
}
