package borg.trikeshed.graal.subvm

import borg.trikeshed.job.Blake2b
import java.security.MessageDigestSpi
import java.security.Provider

/** GraalPy 25.3 sends byte lengths in JCA's bit-length algorithm names. */
object PythonBlake2Provider : Provider("TrikeShedGraalPyBlake2", "1.0", "GraalPy BLAKE2b byte-length bridge") {
    init {
        for (bytes in 1..64) putService(object : Service(this, "MessageDigest", "BLAKE2B-$bytes",
            Digest::class.java.name, emptyList(), emptyMap()) {
            override fun newInstance(constructorParameter: Any?): Any {
                require(constructorParameter == null)
                return Digest(bytes)
            }
        })
    }

    class Digest(bytes: Int) : MessageDigestSpi(), Cloneable {
        private var digest = Blake2b(bytes)
        override fun engineGetDigestLength(): Int = digest.size
        override fun engineUpdate(input: Byte) { digest.update(byteArrayOf(input)) }
        override fun engineUpdate(input: ByteArray, offset: Int, len: Int) { digest.update(input, offset, len) }
        override fun engineDigest(): ByteArray = digest.digest().also { digest.reset() }
        override fun engineReset() = digest.reset()
        public override fun clone(): Any = (super<MessageDigestSpi>.clone() as Digest).also { it.digest = digest.copy() }
    }
}
