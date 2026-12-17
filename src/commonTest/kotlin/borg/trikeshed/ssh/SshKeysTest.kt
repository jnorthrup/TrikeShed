package borg.trikeshed.ssh

import borg.trikeshed.ipns.Ed25519
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Keys as they arrive from the outside: an OpenSSH private-key file, a public-key line, and bad versions of both. */
class SshKeysTest {
    /** An `openssh-key-v1` file for one ed25519 key, as ssh-keygen writes it (unencrypted, no key comment). */
    @OptIn(ExperimentalEncodingApi::class)
    fun keyFile(seed: ByteArray, cipher: String = "none", check1: Int = 0x2f3a4b5c, check2: Int = 0x2f3a4b5c, type: String = "ssh-ed25519"): String {
        val public = Ed25519.publicKey(seed)
        val publicBlob = SshWriter().string("ssh-ed25519").string(public).bytes()
        val secret = seed + public
        val inner = SshWriter().uint32(check1).uint32(check2).string(type).string(public).string(secret).bytes()
        val file = SshWriter()
            .raw("openssh-key-v1\u0000".encodeToByteArray())
            .string(cipher).string("none").string(ByteArray(0))
            .uint32(1)
            .string(publicBlob)
            .string(inner)
            .bytes()
        val body = Base64.encode(file)
        return "-----BEGIN OPENSSH PRIVATE KEY-----\n" + body.chunked(70).joinToString("\n") + "\n-----END OPENSSH PRIVATE KEY-----\n"
    }

    val seed = ByteArray(32) { (it * 3 + 1).toByte() }

    @Test fun aKeyFileGivesTheSameKeyAndSigns() {
        val key = SshEd25519Key.parse(keyFile(seed))
        val expected = SshEd25519Key(seed)
        assertEquals(expected.publicKey, key.publicKey)
        assertTrue(key.publicKey.fingerprint.startsWith("SHA256:"))
        assertFalse(key.publicKey.fingerprint.contains('='))
        val signature = key.sign("data".encodeToByteArray())
        assertTrue(key.publicKey.verify("data".encodeToByteArray(), signature))
        assertFalse(key.publicKey.verify("other".encodeToByteArray(), signature))
        assertFalse(SshEd25519Key.generate().publicKey.verify("data".encodeToByteArray(), signature))
    }

    @Test fun anEncryptedKeyFileIsRefused() {
        assertFailsWith<IllegalArgumentException> { SshEd25519Key.parse(keyFile(seed, cipher = "aes256-ctr")) }
    }

    @Test fun mismatchedCheckIntegersAreRefused() {
        assertFailsWith<IllegalArgumentException> { SshEd25519Key.parse(keyFile(seed, check1 = 1, check2 = 2)) }
    }

    @Test fun anotherKeyTypeIsRefused() {
        assertFailsWith<IllegalArgumentException> { SshEd25519Key.parse(keyFile(seed, type = "ssh-rsa")) }
    }

    @Test fun aFileThatIsNotAnOpenSshKeyIsRefused() {
        assertFailsWith<IllegalArgumentException> {
            SshEd25519Key.parse("-----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\n-----END OPENSSH PRIVATE KEY-----\n")
        }
    }

    @Test fun aSeedOfTheWrongSizeIsRefused() {
        assertFailsWith<IllegalArgumentException> { SshEd25519Key(ByteArray(31)) }
    }

    @Test fun aPublicKeyLineIsParsedAndChecked() {
        val key = SshEd25519Key(seed)
        val line = "ssh-ed25519 " + Base64.encode(key.publicKey.blob) + " comment"
        assertEquals(key.publicKey, SshPublicKey.parse(line))
        assertEquals(key.publicKey, SshPublicKey.parse("ssh-ed25519\t" + Base64.encode(key.publicKey.blob)))
        assertFailsWith<IllegalArgumentException> { SshPublicKey.parse("ssh-rsa " + Base64.encode(key.publicKey.blob)) }
        assertFailsWith<IllegalArgumentException> { SshPublicKey.parse("ssh-ed25519") }
    }

    @Test fun aSignatureBlobIsCheckedBeforeItIsTrusted() {
        val key = SshEd25519Key(seed)
        val signature = key.sign("data".encodeToByteArray())
        assertFalse(key.publicKey.verify("data".encodeToByteArray(), signature.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }))
        assertFalse(key.publicKey.verify("data".encodeToByteArray(), ByteArray(0)))
        assertFalse(key.publicKey.verify("data".encodeToByteArray(), SshWriter().string("ssh-ed25519").bytes()))
        val rsa = SshWriter().string("ssh-rsa").string("not a key").bytes()
        assertFalse(SshPublicKey(rsa).verify("data".encodeToByteArray(), signature))
    }

    @Test fun aPublicKeyBlobKnowsItsType() {
        assertEquals("ssh-ed25519", SshEd25519Key(seed).publicKey.type)
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test fun aGeneratedKeySignsItsBlob() {
        val key = SshEd25519Key.generate()
        val blob = key.publicKey.blob
        val reader = SshReader(blob)
        assertEquals("ssh-ed25519", reader.text())
        assertContentEquals(Ed25519.publicKey(key.seed), reader.string())
        val data = ByteArray(100) { it.toByte() }
        assertTrue(key.publicKey.verify(data, key.sign(data)))
    }
}
