package borg.trikeshed.job

import borg.trikeshed.ipns.Ed25519
import borg.trikeshed.ipns.x25519
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey as JdkRsaPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.EdECPoint
import java.security.spec.EdECPrivateKeySpec
import java.security.spec.EdECPublicKeySpec
import java.security.spec.MGF1ParameterSpec
import java.security.spec.NamedParameterSpec
import java.security.spec.PSSParameterSpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.XECPrivateKeySpec
import java.security.spec.XECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ciphers, the key derivation, the curves and the signatures under the TLS 1.3 client and the SSH transport, each against the
 * JDK's provider of the same algorithm (and against the RFC's own vectors where the JDK has nothing to say): the same bytes out
 * for the same bytes in, and what a verifier must refuse, refused. A pure Kotlin implementation of a primitive is right when it
 * agrees with another implementation across every length and bit pattern, and not before; none of these had a test.
 */
class CryptoDifferentialTest {
    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun ByteArray.flipBit(i: Int): ByteArray = copyOf().also { it[i / 8] = (it[i / 8].toInt() xor (1 shl (i % 8))).toByte() }

    private fun fixed(v: BigInteger, size: Int): ByteArray {
        val b = v.toByteArray()
        val out = ByteArray(size)
        val from = if (b.size > size) b.size - size else 0
        System.arraycopy(b, from, out, size - (b.size - from), b.size - from)
        return out
    }

    private fun stripSign(b: ByteArray): ByteArray = if (b.size > 1 && b[0].toInt() == 0) b.copyOfRange(1, b.size) else b

    @Test
    fun aesAgreesWithTheJdkAtEveryKeySizeAndGcmSealsAndOpensAsTheJdkDoes() {
        val random = Random(20261202)
        for (keyLength in listOf(16, 24, 32)) repeat(40) { n ->
            val key = random.nextBytes(keyLength)
            val block = random.nextBytes(16)
            val ecb = Cipher.getInstance("AES/ECB/NoPadding").also { it.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) }.doFinal(block)
            assertContentEquals(ecb, Aes(key).encryptBlock(block), "AES-${keyLength * 8} block")
            val nonce = random.nextBytes(12)
            val aad = random.nextBytes(if (n % 5 == 0) 0 else random.nextInt(0, 70))
            val plaintext = random.nextBytes(when (n % 8) { 0 -> 0; 1 -> 15; 2 -> 16; 3 -> 17; 4 -> 31; 5 -> 32; else -> random.nextInt(0, 300) })
            val jdk = Cipher.getInstance("AES/GCM/NoPadding").also {
                it.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                it.updateAAD(aad)
            }.doFinal(plaintext)
            val gcm = AesGcm(key)
            val label = "AES-${keyLength * 8}-GCM of ${plaintext.size} bytes under ${aad.size} of aad"
            assertContentEquals(jdk, gcm.encrypt(nonce, aad, plaintext), label)
            assertContentEquals(plaintext, gcm.decrypt(nonce, aad, jdk), "open of $label")
            if (aad.isNotEmpty()) assertNull(gcm.decrypt(nonce, aad.flipBit(0), jdk), "aad of $label")
            assertNull(gcm.decrypt(nonce, aad, jdk.copyOf(minOf(15, jdk.size - 1))), "shorter than a tag: $label")
            // a flipped bit anywhere in a short sealed message, the tag included, is refused
            if (jdk.size <= 40) for (bit in 0 until jdk.size * 8) assertNull(gcm.decrypt(nonce, aad, jdk.flipBit(bit)), "bit $bit of $label")
        }
    }

    @Test
    fun chacha20Poly1305SealsAndOpensAsTheJdkDoes() {
        val random = Random(20261203)
        repeat(300) { n ->
            val key = random.nextBytes(32)
            val nonce = random.nextBytes(12)
            val aad = random.nextBytes(if (n % 5 == 0) 0 else random.nextInt(0, 70))
            val plaintext = random.nextBytes(when (n % 8) { 0 -> 0; 1 -> 15; 2 -> 16; 3 -> 17; 4 -> 63; 5 -> 64; 6 -> 65; else -> random.nextInt(0, 300) })
            val jdk = Cipher.getInstance("ChaCha20-Poly1305").also {
                it.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce))
                it.updateAAD(aad)
            }.doFinal(plaintext)
            val label = "ChaCha20-Poly1305 of ${plaintext.size} bytes under ${aad.size} of aad"
            assertContentEquals(jdk, ChaCha20Poly1305.encrypt(key, nonce, aad, plaintext), label)
            assertContentEquals(plaintext, ChaCha20Poly1305.decrypt(key, nonce, aad, jdk), "open of $label")
            if (aad.isNotEmpty()) assertNull(ChaCha20Poly1305.decrypt(key, nonce, aad.flipBit(0), jdk), "aad of $label")
            assertNull(ChaCha20Poly1305.decrypt(key, nonce, aad, jdk.copyOf(minOf(15, jdk.size - 1))), "shorter than a tag: $label")
            if (jdk.size <= 40) for (bit in 0 until jdk.size * 8) assertNull(ChaCha20Poly1305.decrypt(key, nonce, aad, jdk.flipBit(bit)), "bit $bit of $label")
        }
    }

    private fun jdkHmac(algorithm: String, key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance(algorithm).also { it.init(SecretKeySpec(if (key.isEmpty()) ByteArray(1) else key, algorithm)) }.doFinal(data)

    /** RFC 5869 over the JDK's HMAC alone: PRK = HMAC(salt or HashLen zeros, IKM), T(i) = HMAC(PRK, T(i-1) | info | i). */
    private fun jdkHkdf(algorithm: String, hashLength: Int, salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = jdkHmac(algorithm, if (salt.isEmpty()) ByteArray(hashLength) else salt, ikm)
        val out = java.io.ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < length) { t = jdkHmac(algorithm, prk, t + info + byteArrayOf(i.toByte())); out.write(t); i++ }
        return out.toByteArray().copyOf(length)
    }

    @Test
    fun hkdfIsRfc5869AndTheJdksHmacAtEveryLengthAndRefusesMoreThan255Blocks() {
        val ikm = ByteArray(22) { 0x0b }
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            hkdfExpand(hkdfExtract(ByteArray(13) { it.toByte() }, ikm), ByteArray(10) { (0xf0 + it).toByte() }, 42).joinToString("") { "%02x".format(it) },
            "RFC 5869 A.1",
        )
        assertEquals(
            "8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8",
            hkdfExpand(hkdfExtract(ByteArray(0), ikm), ByteArray(0), 42).joinToString("") { "%02x".format(it) },
            "RFC 5869 A.3, an empty salt and no info",
        )
        val random = Random(20261204)
        repeat(120) { n ->
            val salt = random.nextBytes(if (n % 4 == 0) 0 else random.nextInt(1, 100))
            val secret = random.nextBytes(random.nextInt(0, 100))
            val info = random.nextBytes(if (n % 3 == 0) 0 else random.nextInt(1, 80))
            val length = when (n % 6) { 0 -> 1; 1 -> 32; 2 -> 33; 3 -> 64; 4 -> 255 * 32; else -> random.nextInt(1, 300) }
            assertContentEquals(jdkHkdf("HmacSHA256", 32, salt, secret, info, length), hkdfExpand(hkdfExtract(salt, secret), info, length), "HKDF-SHA256 length $length")
            if (length <= 255 * 48) assertContentEquals(
                jdkHkdf("HmacSHA384", 48, salt, secret, info, length),
                hkdfExpand(hkdfExtract(salt, secret, ::hmacSha384), info, length, ::hmacSha384),
                "HKDF-SHA384 length $length",
            )
        }
        assertFailsWith<IllegalArgumentException>("255 x HashLen + 1") { hkdfExpand(ByteArray(32), ByteArray(0), 255 * 32 + 1) }
    }

    private fun ecParameters(name: String): ECParameterSpec = AlgorithmParameters.getInstance("EC").also { it.init(ECGenParameterSpec(name)) }.getParameterSpec(ECParameterSpec::class.java)

    private fun uncompressed(w: ECPoint, size: Int): ByteArray = byteArrayOf(4) + fixed(w.affineX, size) + fixed(w.affineY, size)

    @Test
    fun p256AndP384DeriveKeysAgreeSecretsAndVerifyEcdsaAsTheJdkDoes() {
        val random = Random(20261205)
        for ((curve, jdkName, size) in listOf(Triple(WeierstrassCurve.P256, "secp256r1", 32), Triple(WeierstrassCurve.P384, "secp384r1", 48))) {
            val parameters = ecParameters(jdkName)
            val generator = KeyPairGenerator.getInstance("EC").also { it.initialize(ECGenParameterSpec(jdkName)) }
            val keys = KeyFactory.getInstance("EC")
            repeat(8) {
                val pair = generator.generateKeyPair()
                val d = fixed((pair.private as java.security.interfaces.ECPrivateKey).s, size)
                val q = uncompressed((pair.public as ECPublicKey).w, size)
                assertContentEquals(q, curve.publicKey(d), "$jdkName public key of ${d.joinToString("") { "%02x".format(it) }}")
                // the secret both ways against the JDK's agreement, and a point off the curve refused
                val ours = curve.privateKey()
                val ourQ = curve.publicKey(ours)
                val jdkOurs = keys.generatePublic(ECPublicKeySpec(ECPoint(BigInteger(1, ourQ.copyOfRange(1, 1 + size)), BigInteger(1, ourQ.copyOfRange(1 + size, 1 + 2 * size))), parameters))
                val jdkSecret = KeyAgreement.getInstance("ECDH").also { it.init(pair.private); it.doPhase(jdkOurs, true) }.generateSecret()
                assertContentEquals(jdkSecret, curve.ecdh(d, ourQ), "$jdkName ecdh")
                assertContentEquals(jdkSecret, curve.ecdh(ours, q), "$jdkName ecdh the other way")
                assertNull(curve.ecdh(ours, q.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }), "$jdkName point off the curve")
            }
            repeat(12) { n ->
                val pair = generator.generateKeyPair()
                val q = uncompressed((pair.public as ECPublicKey).w, size)
                val digestLength = listOf(20, 28, 32, 48, 64)[n % 5]
                val digest = random.nextBytes(digestLength)
                val signature = Signature.getInstance("NONEwithECDSA").also { it.initSign(pair.private); it.update(digest) }.sign()
                val label = "$jdkName ECDSA over a digest of $digestLength bytes"
                assertTrue(curve.verify(q, digest, signature), label)
                // the digest is read to its leftmost [size] bytes: a flipped bit there is refused
                assertFalse(curve.verify(q, digest.flipBit(random.nextInt(minOf(digestLength, size) * 8)), signature), "digest bit of $label")
                val flipped = signature.flipBit(random.nextInt(signature.size * 8))
                val jdkVerdict = try { Signature.getInstance("NONEwithECDSA").also { it.initVerify(pair.public); it.update(digest) }.verify(flipped) } catch (_: java.security.SignatureException) { false }
                assertEquals(jdkVerdict, curve.verify(q, digest, flipped), "signature bit of $label")
                val other = generator.generateKeyPair()
                assertFalse(curve.verify(uncompressed((other.public as ECPublicKey).w, size), digest, signature), "another key: $label")
            }
        }
    }

    private fun jdkX25519(k: ByteArray, u: ByteArray): ByteArray {
        val keys = KeyFactory.getInstance("XDH")
        val priv = keys.generatePrivate(XECPrivateKeySpec(NamedParameterSpec.X25519, k))
        val pub = keys.generatePublic(XECPublicKeySpec(NamedParameterSpec.X25519, BigInteger(1, u.reversedArray())))
        return KeyAgreement.getInstance("XDH").also { it.init(priv); it.doPhase(pub, true) }.generateSecret()
    }

    @Test
    fun x25519IsRfc7748AndTheJdksAgreementForAnyScalar() {
        assertEquals(
            "c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552",
            x25519(hex("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4"), hex("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c")).joinToString("") { "%02x".format(it) },
            "RFC 7748 5.2",
        )
        // 5.2: one and a thousand iterations of (k, u) = (X25519(k, u), k) from the base point
        var k = ByteArray(32).also { it[0] = 9 }
        var u = k.copyOf()
        for (i in 1..1000) {
            val next = x25519(k, u); u = k; k = next
            if (i == 1) assertEquals("422c8e7a6227d7bca1350b3e2bb7279f7897b87bb6854b783c60e80311ae3079", k.joinToString("") { "%02x".format(it) }, "RFC 7748 5.2, 1 iteration")
        }
        assertEquals("684cf59ba83309552800ef566f2f4d3c1c3887c49360e3875f2eb94d99532c51", k.joinToString("") { "%02x".format(it) }, "RFC 7748 5.2, 1,000 iterations")
        // 6.1: two parties agree
        val base = ByteArray(32).also { it[0] = 9 }
        val alice = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val bob = hex("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", x25519(alice, base).joinToString("") { "%02x".format(it) }, "RFC 7748 6.1 Alice's public key")
        assertEquals("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f", x25519(bob, base).joinToString("") { "%02x".format(it) }, "RFC 7748 6.1 Bob's public key")
        assertEquals("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742", x25519(alice, x25519(bob, base)).joinToString("") { "%02x".format(it) }, "RFC 7748 6.1 shared")
        assertContentEquals(x25519(alice, x25519(bob, base)), x25519(bob, x25519(alice, base)))
        val random = Random(20261206)
        val generator = KeyPairGenerator.getInstance("X25519")
        repeat(150) {
            val peer = (generator.generateKeyPair().public as java.security.interfaces.XECPublicKey).u.toByteArray().reversedArray().copyOf(32)
            val d = random.nextBytes(32)
            assertContentEquals(jdkX25519(d, peer), x25519(d, peer), "scalar ${d.joinToString("") { "%02x".format(it) }}")
            // the clamp: bits 0 to 2 and 255 are cleared and bit 254 set before the ladder, so a scalar and its clamped form answer alike
            val clamped = d.copyOf().also { it[0] = (it[0].toInt() and 248).toByte(); it[31] = ((it[31].toInt() and 127) or 64).toByte() }
            assertContentEquals(x25519(clamped, peer), x25519(d, peer), "clamp of scalar ${d.joinToString("") { "%02x".format(it) }}")
        }
    }

    private fun edPublicKey(publicKey: ByteArray) = KeyFactory.getInstance("Ed25519").generatePublic(
        EdECPublicKeySpec(NamedParameterSpec.ED25519, publicKey.copyOf().let { y ->
            val odd = (y[31].toInt() and 0x80) != 0
            y[31] = (y[31].toInt() and 0x7f).toByte()
            EdECPoint(odd, BigInteger(1, y.reversedArray()))
        }),
    )

    @Test
    fun ed25519IsRfc8032AndTheJdksSignatureAndRefusesWhatVerifyStrictRefuses() {
        for ((secret, message, signature) in listOf(
            Triple("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60", "", "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b"),
            Triple("4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb", "72", "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00"),
            Triple("c5aa8df43f9f837bedb7442f31dcb7b166d38535076f094b85ce3a2e0b4458f7", "af82", "6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac18ff9b538d16f290ae67f760984dc6594a7c15e9716ed28dc027beceea1ec40a"),
        )) assertEquals(signature, Ed25519.sign(hex(secret), hex(message)).joinToString("") { "%02x".format(it) }, "RFC 8032 7.1 key $secret")
        val random = Random(20261207)
        val keys = KeyFactory.getInstance("Ed25519")
        repeat(80) { n ->
            val seed = random.nextBytes(32)
            val message = random.nextBytes(when (n % 6) { 0 -> 0; 1 -> 1; 2 -> 63; 3 -> 64; 4 -> 65; else -> random.nextInt(0, 400) })
            val jdkPrivate = keys.generatePrivate(EdECPrivateKeySpec(NamedParameterSpec.ED25519, seed))
            val jdkSignature = Signature.getInstance("Ed25519").also { it.initSign(jdkPrivate); it.update(message) }.sign()
            assertContentEquals(jdkSignature, Ed25519.sign(seed, message), "signature of ${message.size} bytes by ${seed.joinToString("") { "%02x".format(it) }}")
            val publicKey = Ed25519.publicKey(seed)
            // the key derived from the seed is the key the JDK's own signature verifies under
            assertTrue(Signature.getInstance("Ed25519").also { it.initVerify(edPublicKey(publicKey)); it.update(message) }.verify(jdkSignature), "derived public key of seed $n")
            assertTrue(Ed25519.verify(publicKey, message, jdkSignature), "verify of a signature of ${message.size} bytes")
            val flipped = jdkSignature.flipBit(random.nextInt(512))
            val jdkVerdict = try { Signature.getInstance("Ed25519").also { it.initVerify(edPublicKey(publicKey)); it.update(message) }.verify(flipped) } catch (_: java.security.SignatureException) { false }
            assertEquals(jdkVerdict, Ed25519.verify(publicKey, message, flipped), "a bit of the signature flipped")
            if (message.isNotEmpty()) assertFalse(Ed25519.verify(publicKey, message.flipBit(random.nextInt(message.size * 8)), jdkSignature), "a bit of the message flipped")
            assertFalse(Ed25519.verify(publicKey.flipBit(random.nextInt(255)), message, jdkSignature), "a key one bit away")
            assertFalse(Ed25519.verify(publicKey, message, jdkSignature.copyOf(63)), "a signature of 63 bytes")
            assertFalse(Ed25519.verify(publicKey.copyOf(31), message, jdkSignature), "a key of 31 bytes")
        }
        // verify_strict: S below L, and no key of small order. The malleable twin of a signature (S + L) is refused.
        val seed = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        val publicKey = Ed25519.publicKey(seed)
        val signature = Ed25519.sign(seed, ByteArray(0))
        assertTrue(Ed25519.verify(publicKey, ByteArray(0), signature))
        val s = BigInteger(1, signature.copyOfRange(32, 64).reversedArray())
        val l = BigInteger(1, Ed25519.L.reversedArray())
        val twin = signature.copyOf().also { fixed(s + l, 32).reversedArray().copyInto(it, 32) }
        assertFalse(Ed25519.verify(publicKey, ByteArray(0), twin), "S + L")
        // the identity as the key and as R, with S = 0, satisfies the plain equation for every message; dalek's strict check does not
        val identity = ByteArray(32).also { it[0] = 1 }
        assertFalse(Ed25519.verify(identity, byteArrayOf(1, 2, 3), identity + ByteArray(32)), "a key of small order")
        assertTrue(Ed25519.isWeak(identity))
        assertFalse(Ed25519.isWeak(publicKey))
    }

    @Test
    fun rsaSignsPkcs1BytesForBytesAsTheJdkDoesAndVerifiesPkcs1AndPssAndNotOneAsTheOther() {
        val random = Random(20261208)
        for ((bits, exponent) in listOf(2048 to 65537L, 1024 to 3L)) {
            val generator = KeyPairGenerator.getInstance("RSA").also { it.initialize(RSAKeyGenParameterSpec(bits, BigInteger.valueOf(exponent))) }
            val pair = generator.generateKeyPair()
            val jdkPublic = pair.public as JdkRsaPublicKey
            val private = RSAPrivateKey.pkcs8(pair.private.encoded)
            val label = "RSA-$bits e=$exponent"
            assertContentEquals(stripSign(jdkPublic.modulus.toByteArray()), private.modulus, "$label modulus read from PKCS#8")
            assertEquals(jdkPublic.publicExponent, BigInteger(1, private.publicExponent), "$label exponent read from PKCS#8")
            val public = RSAPublicKey(stripSign(jdkPublic.modulus.toByteArray()), stripSign(jdkPublic.publicExponent.toByteArray()))
            val hash: (ByteArray) -> ByteArray = { Sha256Pure.digest(it) }
            repeat(6) { n ->
                val message = random.nextBytes(when (n % 3) { 0 -> 0; 1 -> 1; else -> random.nextInt(0, 500) })
                val pkcs1 = Signature.getInstance("SHA256withRSA").also { it.initSign(pair.private); it.update(message) }.sign()
                assertContentEquals(pkcs1, RS256.sign(private, message), "$label signature of ${message.size} bytes")
                assertTrue(RS256.verify(public, message, pkcs1), "$label verify")
                assertFalse(RS256.verify(public, message, pkcs1.flipBit(random.nextInt(pkcs1.size * 8))), "$label a bit of the signature")
                if (message.isNotEmpty()) assertFalse(RS256.verify(public, message.flipBit(random.nextInt(message.size * 8)), pkcs1), "$label a bit of the message")
                assertFalse(RS256.verify(public, message, pkcs1.copyOf(pkcs1.size - 1)), "$label one byte short")
                assertFalse(RS256.verify(public, message, byteArrayOf(0) + pkcs1), "$label one byte long")
                val pss = Signature.getInstance("RSASSA-PSS").also {
                    it.setParameter(PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1)); it.initSign(pair.private); it.update(message)
                }.sign()
                assertTrue(RSASSA_PSS.verify(public, hash, message, pss), "$label PSS verify")
                assertFalse(RSASSA_PSS.verify(public, hash, message, pss.flipBit(random.nextInt(pss.size * 8))), "$label a bit of the PSS signature")
                assertFalse(RSASSA_PSS.verify(public, hash, message, pkcs1), "$label a PKCS#1 signature as PSS")
                assertFalse(RS256.verify(public, message, pss), "$label a PSS signature as PKCS#1")
            }
            val other = generator.generateKeyPair()
            val foreign = Signature.getInstance("SHA256withRSA").also { it.initSign(other.private); it.update(byteArrayOf(1)) }.sign()
            assertFalse(RS256.verify(public, byteArrayOf(1), foreign), "$label another key's signature")
        }
    }
}
