package borg.trikeshed.patch

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Blake3Hash is the identity of a patch, and its comment says it is BLAKE3. The inputs are the BLAKE3 test-vector inputs (byte i is i % 251) at
 * the lengths where its structure changes: a short block, a block boundary (63, 64, 65), a chunk boundary (1023, 1024, 1025), the first parent
 * node (2049) and an unbalanced tree of many chunks (31745). Expected values were produced by the reference C implementation (libblake3 1.8.7)
 * on 2026-11-27; those for 0, 1, 1025 and 5000 equal the ones `XetHashingTest` takes from the `blake3` Python package.
 */
class Blake3HashTest {
    private fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    private fun pattern(n: Int) = ByteArray(n) { (it % 251).toByte() }

    private val published = mapOf(
        0 to "af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262",
        1 to "2d3adedff11b61f14c886e35afa036736dcd87a74d27b5c1510225d0f592e213",
        2 to "7b7015bb92cf0b318037702a6cdd81dee41224f734684c2c122cd6359cb1ee63",
        3 to "e1be4d7a8ab5560aa4199eea339849ba8e293d55ca0a81006726d184519e647f",
        63 to "e9bc37a594daad83be9470df7f7b3798297c3d834ce80ba85d6e207627b7db7b",
        64 to "4eed7141ea4a5cd4b788606bd23f46e212af9cacebacdc7d1f4c6dc7f2511b98",
        65 to "de1e5fa0be70df6d2be8fffd0e99ceaa8eb6e8c93a63f2d8d1c30ecb6b263dee",
        1023 to "10108970eeda3eb932baac1428c7a2163b0e924c9a9e25b35bba72b28f70bd11",
        1024 to "42214739f095a406f3fc83deb889744ac00df831c10daa55189b5d121c855af7",
        1025 to "d00278ae47eb27b34faecf67b4fe263f82d5412916c1ffd97c8cb7fb814b8444",
        2048 to "e776b6028c7cd22a4d0ba182a8bf62205d2ef576467e838ed6f2529b85fba24a",
        2049 to "5f4d72f40d7a5f82b15ca2b2e44b1de3c2ef86c426c95c1af0b6879522563030",
        3073 to "7124b49501012f81cc7f11ca069ec9226cecb8a2c850cfe644e327d22d3e1cd3",
        5000 to "ee78d92070de3df1c57c37002abf0a6b1a6589acdeef4d8ffac7cf3d9e8f2836",
        8192 to "aae792484c8efe4f19e2ca7d371d8c467ffb10748d8a5a1ae579948f718a2a63",
        8193 to "bab6c09cb8ce8cf459261398d2e7aef35700bf488116ceb94a36d0f5f1b7bc3b",
        31745 to "5c80ce0c3bbe9a6f432a1c6c2ccbde45923d23249386988a30f512d23919eb98",
    )

    @Test
    fun theTestVectorInputsHashToTheirPublishedValues() {
        val differ = published.filter { (n, want) -> hex(Blake3Hash.hash(pattern(n)).bytes) != want }.keys.toList()
        assertEquals(emptyList(), differ, "input lengths whose hash is not BLAKE3's (of ${published.size})")
    }
}
