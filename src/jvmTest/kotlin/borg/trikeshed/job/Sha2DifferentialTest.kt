package borg.trikeshed.job

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals

/** The pure-Kotlin SHA-2 family and HMAC against the JDK's providers, at the padding boundaries of each block size. */
class Sha2DifferentialTest {
    private val random = Random(20261201)
    private val lengths = (0..300).toList() + listOf(511, 512, 513, 1023, 1024, 1025, 4095, 4096, 4097, 100_000)

    private fun digest(name: String, input: ByteArray): ByteArray = MessageDigest.getInstance(name).digest(input)

    @Test
    fun sha256AtEveryLength() {
        for (n in lengths) {
            val input = random.nextBytes(n)
            assertContentEquals(digest("SHA-256", input), sha256(input), "SHA-256, $n bytes")
        }
    }

    @Test
    fun sha256InTwoPiecesAtEveryCut() {
        for (n in listOf(0, 1, 55, 56, 57, 63, 64, 65, 119, 120, 127, 128, 129, 1000)) {
            val input = random.nextBytes(n)
            val expected = digest("SHA-256", input)
            for (cut in 0..n) {
                assertContentEquals(expected, Sha256().update(input, 0, cut).update(input, cut, n - cut).digest(), "SHA-256, $n bytes cut at $cut")
            }
        }
    }

    @Test
    fun sha384AndSha512AtEveryLength() {
        for (n in lengths) {
            val input = random.nextBytes(n)
            assertContentEquals(digest("SHA-384", input), Sha384Pure.digest(input), "SHA-384, $n bytes")
            assertContentEquals(digest("SHA-512", input), Sha512Pure.digest(input), "SHA-512, $n bytes")
        }
    }

    @Test
    fun hmacAgainstTheJdkAcrossTheBlockSizes() {
        val keyLengths = listOf(1, 20, 63, 64, 65, 127, 128, 129, 200)
        val textLengths = listOf(0, 1, 63, 64, 100, 128, 1000)
        for (k in keyLengths) for (t in textLengths) {
            val key = random.nextBytes(k)
            val text = random.nextBytes(t)
            fun mac(algorithm: String) = Mac.getInstance(algorithm).also { it.init(SecretKeySpec(key, algorithm)) }.doFinal(text)
            assertContentEquals(mac("HmacSHA256"), hmacSha256(key, text), "HMAC-SHA-256, key $k, text $t")
            assertContentEquals(mac("HmacSHA384"), hmacSha384(key, text), "HMAC-SHA-384, key $k, text $t")
            assertContentEquals(mac("HmacSHA512"), hmacSha512(key, text), "HMAC-SHA-512, key $k, text $t")
        }
    }

    /** `SecretKeySpec` refuses an empty key; RFC 2104 zero-pads the key to the block, so one zero byte is the same key. */
    @Test
    fun hmacWithAnEmptyKeyIsTheZeroPaddedKey() {
        val text = random.nextBytes(100)
        for ((algorithm, pure) in listOf<Pair<String, (ByteArray, ByteArray) -> ByteArray>>(
            "HmacSHA256" to ::hmacSha256, "HmacSHA384" to ::hmacSha384, "HmacSHA512" to ::hmacSha512,
        )) {
            val expected = Mac.getInstance(algorithm).also { it.init(SecretKeySpec(byteArrayOf(0), algorithm)) }.doFinal(text)
            assertContentEquals(expected, pure(ByteArray(0), text), "$algorithm, empty key")
        }
    }
}
