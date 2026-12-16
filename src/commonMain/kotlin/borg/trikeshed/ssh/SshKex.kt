package borg.trikeshed.ssh

import borg.trikeshed.ipns.X25519_BASE_POINT
import borg.trikeshed.ipns.x25519
import borg.trikeshed.job.*
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.platform.spi.platformGetRandom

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
