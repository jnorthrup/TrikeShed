package borg.trikeshed.ssh

/** RFC 4251 5 writer: byte, boolean, uint32, uint64, string, mpint and name-list in network byte order. */
class SshWriter(initial: Int = 256) {
    var buffer = ByteArray(initial)
    var size = 0

    fun reserve(count: Int) {
        if (size + count > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, size + count))
    }

    fun byte(value: Int): SshWriter {
        reserve(1)
        buffer[size++] = value.toByte()
        return this
    }

    fun boolean(value: Boolean): SshWriter = byte(if (value) 1 else 0)

    fun uint32(value: Int): SshWriter {
        reserve(4)
        for (shift in 24 downTo 0 step 8) buffer[size++] = (value ushr shift).toByte()
        return this
    }

    fun uint64(value: Long): SshWriter = uint32((value ushr 32).toInt()).uint32(value.toInt())

    fun raw(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): SshWriter {
        reserve(to - from)
        bytes.copyInto(buffer, size, from, to)
        size += to - from
        return this
    }

    fun string(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): SshWriter = uint32(to - from).raw(bytes, from, to)

    fun string(text: String): SshWriter = string(text.encodeToByteArray())

    /** RFC 4251 5 mpint of the non-negative big-endian [magnitude]: no leading zero bytes, one 0x00 ahead of a set high bit. */
    fun mpint(magnitude: ByteArray): SshWriter {
        var first = 0
        while (first < magnitude.size && magnitude[first] == 0.toByte()) first++
        val pad = first < magnitude.size && magnitude[first] < 0
        uint32(magnitude.size - first + if (pad) 1 else 0)
        if (pad) byte(0)
        return raw(magnitude, first)
    }

    fun nameList(names: List<String>): SshWriter = string(names.joinToString(","))

    fun bytes(): ByteArray = buffer.copyOf(size)
}

/** RFC 4251 5 reader over [buffer] from [at] to [end]; a short or malformed field is a protocol error. */
class SshReader(val buffer: ByteArray, var at: Int = 0, val end: Int = buffer.size) {
    val remaining: Int get() = end - at

    fun need(count: Int) {
        if (count < 0 || count > end - at) throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "truncated or oversized SSH field")
    }

    fun byte(): Int {
        need(1)
        return buffer[at++].toInt() and 0xFF
    }

    fun boolean(): Boolean = byte() != 0

    fun uint32(): Int {
        need(4)
        var value = 0
        repeat(4) { value = (value shl 8) or (buffer[at++].toInt() and 0xFF) }
        return value
    }

    fun uint64(): Long = (uint32().toLong() shl 32) or (uint32().toLong() and 0xFFFFFFFFL)

    fun string(): ByteArray {
        val count = uint32()
        need(count)
        return buffer.copyOfRange(at, at + count).also { at += count }
    }

    fun text(): String = string().decodeToString()

    fun nameList(): List<String> = text().let { if (it.isEmpty()) emptyList() else it.split(',') }

    /** The non-negative mpint's magnitude without its sign byte; a negative number is refused. */
    fun mpint(): ByteArray {
        val bytes = string()
        if (bytes.isNotEmpty() && bytes[0] < 0) throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "negative mpint")
        return if (bytes.isNotEmpty() && bytes[0] == 0.toByte()) bytes.copyOfRange(1, bytes.size) else bytes
    }

    fun rest(): ByteArray = buffer.copyOfRange(at, end).also { at = end }
}
