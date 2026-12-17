package borg.trikeshed.ssh

import borg.trikeshed.job.Aes
import borg.trikeshed.job.ChaCha20
import borg.trikeshed.job.Poly1305
import kotlin.test.Test
import kotlin.test.assertContentEquals

/**
 * The published vectors of the primitives SSH runs on: FIPS 197 C.1-C.3 for AES, RFC 8439 2.3.2 for the
 * ChaCha20 block and 2.5.2 for Poly1305. Each is the standard's own numbers, not this implementation's output.
 */
class SshCryptoVectorTest {
    fun String.hex(): ByteArray = filterNot { it.isWhitespace() }.let { text -> ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() } }

    @Test fun aesEncryptsTheFips197Blocks() {
        assertContentEquals(
            "69c4e0d86a7b0430d8cdb78070b4c55a".hex(),
            Aes("000102030405060708090a0b0c0d0e0f".hex()).encryptBlock("00112233445566778899aabbccddeeff".hex()),
        )
        assertContentEquals(
            "dda97ca4864cdfe06eaf70a0ec0d7191".hex(),
            Aes("000102030405060708090a0b0c0d0e0f1011121314151617".hex()).encryptBlock("00112233445566778899aabbccddeeff".hex()),
        )
        assertContentEquals(
            "8ea2b7ca516745bfeafc49904b496089".hex(),
            Aes("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f".hex()).encryptBlock("00112233445566778899aabbccddeeff".hex()),
        )
    }

    @Test fun chacha20BlockMatchesRfc8439() {
        val key = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f".hex()
        val nonce = "000000090000004a00000000".hex()
        assertContentEquals(
            """
            10f1e7e4d13b5915500fdd1fa32071c4
            c7d1f4c733c068030422aa9ac3d46c4e
            d2826446079faa0914c2d705d98b02a2
            b5129cd1de164eb9cbd083e8a2503c4e
            """.hex(),
            ChaCha20.block(key, 1, nonce),
        )
    }

    @Test fun poly1305MatchesRfc8439() {
        val key = "85d6be7857556d337f4452fe42d506a80103808afb0db2fd4abff6af4149f51b".hex()
        val message = "Cryptographic Forum Research Group".encodeToByteArray()
        val mac = Poly1305(key).also { it.update(message, 0, message.size) }.finish()
        assertContentEquals("a8061dc1305136c6c22b8baf0c0127a9".hex(), mac)
    }
}
