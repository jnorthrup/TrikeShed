package borg.trikeshed.ssh

import borg.trikeshed.job.Aes
import borg.trikeshed.job.AesGcm
import borg.trikeshed.job.ChaCha20
import borg.trikeshed.job.ChaCha20Poly1305
import borg.trikeshed.job.hmacSha256
import borg.trikeshed.job.hmacSha512
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue

/**
 * The SSH crypto primitives against the JDK's own implementations of the same standards: AES, CTR, GCM,
 * HMAC-SHA2, ChaCha20 and ChaCha20-Poly1305 agree byte for byte on random inputs.
 */
class SshCryptoDifferentialTest {
    val random = SecureRandom()

    fun bytes(size: Int): ByteArray = ByteArray(size).also { random.nextBytes(it) }

    @Test fun aesMatchesTheJdk() {
        for (size in listOf(16, 24, 32)) {
            val key = bytes(size)
            repeat(20) {
                val block = bytes(16)
                val jdk = Cipher.getInstance("AES/ECB/NoPadding").apply {
                    init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
                }
                assertContentEquals(jdk.doFinal(block), Aes(key).encryptBlock(block), "key $size")
            }
        }
    }

    @Test fun ctrMatchesTheJdk() {
        for (size in listOf(16, 32)) {
            val key = bytes(size)
            val iv = bytes(16)
            val input = bytes(1000)
            val jdk = Cipher.getInstance("AES/CTR/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            }
            val ours = ByteArray(input.size)
            Aes(key).gctr(iv, be32(iv, 12), input, 0, input.size, ours, 0)
            assertContentEquals(jdk.doFinal(input), ours, "key $size")
        }
    }

    @Test fun gcmMatchesTheJdk() {
        for (size in listOf(16, 32)) {
            val key = bytes(size)
            val nonce = bytes(12)
            val aad = bytes(37)
            val plain = bytes(333)
            val jdk = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                updateAAD(aad)
            }
            val ours = AesGcm(key).encrypt(nonce, aad, plain)
            assertContentEquals(jdk.doFinal(plain), ours, "key $size")
            assertContentEquals(plain, AesGcm(key).decrypt(nonce, aad, ours))
            assertEquals(null, AesGcm(key).decrypt(nonce, aad, ours.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }))
        }
    }

    @Test fun hmacMatchesTheJdk() {
        for (size in listOf(1, 16, 64, 129)) {
            val key = bytes(size)
            val text = bytes(1000)
            for ((ours, name) in listOf(::hmacSha256 to "HmacSHA256", ::hmacSha512 to "HmacSHA512")) {
                val jdk = Mac.getInstance(name).apply { init(SecretKeySpec(key, name)) }
                assertContentEquals(jdk.doFinal(text), ours(key, text), "$name key $size")
            }
        }
    }

    @Test fun chacha20MatchesTheJdk() {
        val key = bytes(32)
        val nonce = bytes(12)
        val input = bytes(777)
        val jdk = Cipher.getInstance("ChaCha20").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "ChaCha20"), javax.crypto.spec.ChaCha20ParameterSpec(nonce, 0))
        }
        assertContentEquals(jdk.doFinal(input), ChaCha20.encrypt(key, 0, nonce, input))
    }

    @Test fun chacha20Poly1305MatchesTheJdk() {
        val available = runCatching { Cipher.getInstance("ChaCha20-Poly1305") }.isSuccess
        assumeTrue(available, "this JDK has no ChaCha20-Poly1305 cipher")
        val key = bytes(32)
        val nonce = bytes(12)
        val aad = bytes(11)
        val plain = bytes(500)
        val jdk = Cipher.getInstance("ChaCha20-Poly1305").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce))
            updateAAD(aad)
        }
        val ours = ChaCha20Poly1305.encrypt(key, nonce, aad, plain)
        assertContentEquals(jdk.doFinal(plain), ours)
        assertContentEquals(plain, ChaCha20Poly1305.decrypt(key, nonce, aad, ours))
    }
}
