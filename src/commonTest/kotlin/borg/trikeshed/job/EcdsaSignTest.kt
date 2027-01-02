package borg.trikeshed.job

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/** RFC 6979 A.2.5 (P-256 with SHA-256) and A.2.6 (P-384 with SHA-384): the signatures of "sample" and "test". */
class EcdsaSignTest {
    fun signature(r: String, s: String): ByteArray = der(0x30, derInteger(r.hexToByteArray()), derInteger(s.hexToByteArray()))

    @Test fun p256() {
        val key = "c9afa9d845ba75166b5c215767b1d6934e50c3db36e89b127b8a622b120f6721".hexToByteArray()
        fun sign(text: String) = WeierstrassCurve.P256.sign(key, Sha256Pure.digest(text.encodeToByteArray()), ::hmacSha256)
        assertContentEquals(signature("efd48b2aacb6a8fd1140dd9cd45e81d69d2c877b56aaf991c34d0ea84eaf3716", "f7cb1c942d657c41d436c7a1b6e29f65f3e900dbb9aff4064dc4ab2f843acda8"), sign("sample"))
        assertContentEquals(signature("f1abb023518351cd71d881567b1ea663ed3efcf6c5132b354f28d3b0b7d38367", "019f4113742a2b14bd25926b49c649155f267e60d3814b4c0cc84250e46f0083"), sign("test"))
        assertTrue(WeierstrassCurve.P256.verify(WeierstrassCurve.P256.publicKey(key), Sha256Pure.digest("test".encodeToByteArray()), sign("test")))
    }

    @Test fun p384() {
        val key = "6b9d3dad2e1b8c1c05b19875b6659f4de23c3b667bf297ba9aa47740787137d896d5724e4c70a825f872c9ea60d2edf5".hexToByteArray()
        fun sign(text: String) = WeierstrassCurve.P384.sign(key, Sha384Pure.digest(text.encodeToByteArray()), ::hmacSha384)
        assertContentEquals(
            signature("94edbb92a5ecb8aad4736e56c691916b3f88140666ce9fa73d64c4ea95ad133c81a648152e44acf96e36dd1e80fabe46", "99ef4aeb15f178cea1fe40db2603138f130e740a19624526203b6351d0a3a94fa329c145786e679e7b82c71a38628ac8"),
            sign("sample"),
        )
        assertContentEquals(
            signature("8203b63d3c853e8d77227fb377bcf7b7b772e97892a80f36ab775d509d7a5feb0542a7f0812998da8f1dd3ca3cf023db", "ddd0760448d42d8a43af45af836fce4de8be06b485e9b61b827c2f13173923e06a739f040649a667bf3b828246baa5a5"),
            sign("test"),
        )
    }
}
