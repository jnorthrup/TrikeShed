package borg.trikeshed.userspace.volume

import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.Volume as BlockVolume

interface Volume {
    val blockSize: Int
    val capacity: Long

    suspend fun read(lba: Long, count: Int): ByteArray
    suspend fun write(lba: Long, data: ByteArray)
    suspend fun sync()
}

/**
 * The byte-array face of a block [BlockVolume]: one copy per read, one wrap per write.
 * A block device or a RAID volume can then stand where a pool member is expected.
 */
fun BlockVolume.asByteVolume(): Volume = object : Volume {
    override val blockSize: Int get() = this@asByteVolume.blockSize
    override val capacity: Long get() = this@asByteVolume.capacity
    override suspend fun read(lba: Long, count: Int): ByteArray {
        val buffer = this@asByteVolume.read(lba, count)
        return ByteArray(buffer.remaining()).also { buffer.get(it) }
    }
    override suspend fun write(lba: Long, data: ByteArray) = this@asByteVolume.write(lba, ByteBuffer.wrap(data))
    override suspend fun sync() = this@asByteVolume.sync()
}
