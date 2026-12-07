package borg.trikeshed.userspace.volume

import java.io.RandomAccessFile

/**
 * A pool member backed by one file: a datalake pool can live on any filesystem the JVM can open, a Windows path
 * included, so the Mac's clone occupies Windows storage by pointing members at it. [capacity] is the file's
 * current length in blocks; a write past the end grows the file.
 */
class JvmFileVolume(val path: String, override val blockSize: Int = 4096) : Volume {
    private val file = RandomAccessFile(path, "rw")

    override val capacity: Long get() = file.length() / blockSize

    override suspend fun read(lba: Long, count: Int): ByteArray {
        require(lba >= 0 && count >= 0) { "negative range" }
        val bytes = ByteArray(count * blockSize)
        file.seek(lba * blockSize)
        file.readFully(bytes)
        return bytes
    }

    override suspend fun write(lba: Long, data: ByteArray) {
        require(lba >= 0 && data.size % blockSize == 0) { "a member write is whole blocks at a non-negative lba" }
        file.seek(lba * blockSize)
        file.write(data)
    }

    override suspend fun sync() = file.fd.sync()

    /** Claims [blocks] blocks of the filesystem now (sparse where the filesystem allows), so a pool can plan on them. */
    fun reserve(blocks: Long) {
        if (file.length() < blocks * blockSize) file.setLength(blocks * blockSize)
    }

    fun close() = file.close()
}
