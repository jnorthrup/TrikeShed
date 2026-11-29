package borg.trikeshed.patch

import borg.trikeshed.reactor.xet.Blake3

/** A 32-byte BLAKE3 digest, the identity of a patch; [hash] is [Blake3.hash], chunk tree and parent nodes included. */
class Blake3Hash(val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false
        other as Blake3Hash
        return bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        return bytes.contentHashCode()
    }

    companion object {
        fun hash(data: ByteArray): Blake3Hash = Blake3Hash(Blake3.hash(data))
    }
}
