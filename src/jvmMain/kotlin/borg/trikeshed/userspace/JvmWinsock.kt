package borg.trikeshed.userspace

import borg.trikeshed.userspace.nio.ByteBuffer
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout

/**
 * Winsock effects for the JVM emulated ring: the Windows counterpart of [JvmSocketSyscalls].
 *
 * SOCKET is a handle that fits an Int here (the facade's descriptor type); sockaddr keeps the portable Linux
 * framing above, so this layer translates the family number (AF_INET6 is 23, not 10) and the option constants
 * (SOL_SOCKET is 0xffff, SO_REUSEADDR 4, SO_ERROR 0x1007). WSAPOLLFD is 16 bytes on x64 against the 8-byte
 * poll(2) records the caller keeps, so [pollRecords] copies in and out.
 */
internal object JvmWinsock {
    private val linker = Linker.nativeLinker()
    private val int = ValueLayout.JAVA_INT
    private val arena = Arena.ofShared()
    private val lookup: SymbolLookup = SymbolLookup.libraryLookup("ws2_32", arena)
    private val WSA = FunctionDescriptor.of(int)

    private object Startup {
        @JvmField val at = linker.downcallHandle(
            lookup.find("WSAStartup").orElseThrow(), FunctionDescriptor.of(int, ValueLayout.JAVA_SHORT, ValueLayout.ADDRESS))
    }
    private object LastError { @JvmField val at = linker.downcallHandle(lookup.find("WSAGetLastError").orElseThrow(), WSA) }
    private object Socket {
        @JvmField val at = linker.downcallHandle(lookup.find("socket").orElseThrow(),
            FunctionDescriptor.of(ValueLayout.JAVA_LONG, int, int, int))
    }
    private object Bind { @JvmField val at = linker.downcallHandle(lookup.find("bind").orElseThrow(),
        FunctionDescriptor.of(int, int, ValueLayout.ADDRESS, int)) }
    private object Listen { @JvmField val at = linker.downcallHandle(lookup.find("listen").orElseThrow(),
        FunctionDescriptor.of(int, int, int)) }
    private object Accept { @JvmField val at = linker.downcallHandle(lookup.find("accept").orElseThrow(),
        FunctionDescriptor.of(ValueLayout.JAVA_LONG, int, ValueLayout.ADDRESS, ValueLayout.ADDRESS)) }
    private object Connect { @JvmField val at = linker.downcallHandle(lookup.find("connect").orElseThrow(),
        FunctionDescriptor.of(int, int, ValueLayout.ADDRESS, int)) }
    private object Close { @JvmField val at = linker.downcallHandle(lookup.find("closesocket").orElseThrow(),
        FunctionDescriptor.of(int, int)) }
    private object Shutdown { @JvmField val at = linker.downcallHandle(lookup.find("shutdown").orElseThrow(),
        FunctionDescriptor.of(int, int, int)) }
    private object Recv { @JvmField val at = linker.downcallHandle(lookup.find("recv").orElseThrow(),
        FunctionDescriptor.of(ValueLayout.JAVA_LONG, int, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, int)) }
    private object Send { @JvmField val at = linker.downcallHandle(lookup.find("send").orElseThrow(),
        FunctionDescriptor.of(ValueLayout.JAVA_LONG, int, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, int)) }
    private object GetOption { @JvmField val at = linker.downcallHandle(lookup.find("getsockopt").orElseThrow(),
        FunctionDescriptor.of(int, int, int, int, ValueLayout.ADDRESS, ValueLayout.ADDRESS)) }
    private object SetOption { @JvmField val at = linker.downcallHandle(lookup.find("setsockopt").orElseThrow(),
        FunctionDescriptor.of(int, int, int, int, ValueLayout.ADDRESS, int)) }
    private object SocketName { @JvmField val at = linker.downcallHandle(lookup.find("getsockname").orElseThrow(),
        FunctionDescriptor.of(int, int, ValueLayout.ADDRESS, ValueLayout.ADDRESS)) }
    private object PeerName { @JvmField val at = linker.downcallHandle(lookup.find("getpeername").orElseThrow(),
        FunctionDescriptor.of(int, int, ValueLayout.ADDRESS, ValueLayout.ADDRESS)) }
    private object Ioctl { @JvmField val at = linker.downcallHandle(lookup.find("ioctlsocket").orElseThrow(),
        FunctionDescriptor.of(int, int, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS)) }
    private object Poll { @JvmField val at = linker.downcallHandle(lookup.find("WSAPoll").orElseThrow(),
        FunctionDescriptor.of(int, ValueLayout.ADDRESS, int, int)) }

    private const val FIONBIO = 0x8004667eL
    private const val AF_INET6_WINDOWS = 23

    init {
        Arena.ofConfined().use { arena ->
            val wsaData = arena.allocate(512, 8)
            val started = Startup.at.invokeExact(0x0202.toShort(), wsaData) as Int
            check(started == 0) { "WSAStartup failed: $started" }
        }
    }

    /** WSA error code to the Linux errno the portable layer above speaks. */
    private fun errno(code: Int): Int = when (code) {
        10022 -> 22; 10024 -> 24; 10035 -> 11; 10036 -> 115; 10037 -> 114; 10038 -> 88; 10039 -> 89
        10040 -> 90; 10041 -> 91; 10042 -> 92; 10043 -> 93; 10044 -> 94; 10045 -> 95; 10046 -> 96
        10047 -> 97; 10048 -> 98; 10049 -> 99; 10050 -> 100; 10051 -> 101; 10052 -> 102; 10053 -> 103
        10054 -> 104; 10055 -> 105; 10056 -> 106; 10057 -> 107; 10058 -> 108; 10060 -> 110; 10061 -> 111
        10062 -> 40; 10063 -> 36; 10064 -> 112; 10065 -> 113
        else -> code
    }

    /** [result] of a Winsock call: the value, or -errno (Linux numbering) on failure. */
    private fun status(result: Int): Int =
        if (result < 0) -errno(LastError.at.invokeExact() as Int) else result

    fun configure(fd: Int): Int = Arena.ofConfined().use { arena ->
        val enabled = arena.allocate(int).also { it.set(int, 0, 1) }
        status(Ioctl.at.invokeExact(fd, FIONBIO, enabled) as Int)
    }

    fun socket(domain: Int, type: Int, protocol: Int): Int {
        if (type and (0xf or 0x800 or 0x80000).inv() != 0) return -22
        val fd = status((Socket.at.invokeExact(domain, type and 0xf, protocol) as Long).toInt())
        if (fd < 0) return fd
        val configured = configure(fd)
        if (configured < 0) { close(fd); return configured }
        return fd
    }

    /** The portable Linux-framed sockaddr in [bytes], with the family Windows expects. */
    private fun native(arena: Arena, bytes: ByteArray, length: Int): Pair<MemorySegment, Int> {
        val family = (bytes[0].toInt() and 255) or ((bytes[1].toInt() and 255) shl 8)
        if (family == 10) { bytes[0] = AF_INET6_WINDOWS.toByte(); bytes[1] = 0 }
        val native = arena.allocate(length.toLong())
        MemorySegment.copy(MemorySegment.ofArray(bytes), 0, native, 0, length.toLong())
        return native to length
    }

    private fun address(buffer: ByteBuffer?, length: Int, at: Long, action: (MemorySegment, Int) -> Int): Int {
        if (length < 2) return -22
        val bytes = when {
            buffer != null -> if (length > buffer.remaining()) return -22 else ByteArray(length).also { buffer.duplicate().get(it) }
            at != 0L -> MemorySegment.ofAddress(at).reinterpret(length.toLong()).toArray(ValueLayout.JAVA_BYTE)
            else -> return -22
        }
        val family = (bytes[0].toInt() and 255) or ((bytes[1].toInt() and 255) shl 8)
        when (family) {
            2 -> if (length != 16) return -22
            10 -> if (length != 28) return -22
            1 -> if (length !in 3..110) return -22
            else -> return -97
        }
        return Arena.ofConfined().use { arena ->
            val (native, size) = native(arena, bytes, length)
            action(native, size)
        }
    }

    fun bind(fd: Int, buffer: ByteBuffer?, length: Int, at: Long = 0L): Int = address(buffer, length, at) { addr, size ->
        status(Bind.at.invokeExact(fd, addr, size) as Int)
    }

    fun listen(fd: Int, backlog: Int): Int = status(Listen.at.invokeExact(fd, backlog) as Int)
    fun close(fd: Int): Int = status(Close.at.invokeExact(fd) as Int)
    fun shutdown(fd: Int, how: Int): Int = status(Shutdown.at.invokeExact(fd, how) as Int)

    fun setOption(fd: Int, buffer: ByteBuffer?, length: Int, level: Int, option: Int, flags: Int): Int {
        if (buffer == null || length < 0 || length > buffer.remaining() || flags != 0) return -22
        val reuse = level == UringOp.SOL_SOCKET && option == UringOp.SO_REUSEADDR
        if (!reuse && (level != UringOp.IPPROTO_TCP || option != UringOp.TCP_NODELAY)) return -92
        return JvmFileSyscalls.native(maxOf(1, length)) { bytes ->
            MemorySegment.copy(MemorySegment.ofArray(buffer.array()), (buffer.arrayOffset() + buffer.position()).toLong(),
                bytes, 0, length.toLong())
            status(SetOption.at.invokeExact(fd, if (reuse) 0xffff else level, if (reuse) 4 else option, bytes, length) as Int)
        }
    }

    fun name(fd: Int, buffer: ByteBuffer?, length: Int, peer: Int): Int {
        if (buffer == null || buffer.isReadOnly() || length < 0 || length > buffer.remaining() || peer !in 0..1) return -22
        return Arena.ofConfined().use { arena ->
            val storage = arena.allocate(128, 8)
            val size = arena.allocate(int).also { it.set(int, 0, 128) }
            val result = status((if (peer == 0) SocketName.at else PeerName.at).invokeExact(fd, storage, size) as Int)
            if (result < 0) return@use result
            val count = size.get(int, 0)
            if (count !in 2..128) return@use -75
            val bytes = storage.asSlice(0, count.toLong()).toArray(ValueLayout.JAVA_BYTE)
            val family = storage.get(ValueLayout.JAVA_SHORT, 0).toInt() and 65535
            val portable = when (family) {
                1, 2 -> family
                AF_INET6_WINDOWS -> 10
                else -> return@use -97
            }
            bytes[0] = portable.toByte()
            bytes[1] = 0
            bytes.copyInto(buffer.array(), buffer.arrayOffset() + buffer.position(), 0, minOf(count, length))
            0
        }
    }

    fun accept(fd: Int): Int {
        val client = status((Accept.at.invokeExact(fd, MemorySegment.NULL, MemorySegment.NULL) as Long).toInt())
        if (client < 0) return client
        val configured = configure(client)
        if (configured < 0) { close(client); return configured }
        return client
    }

    fun connectStart(fd: Int, buffer: ByteBuffer?, length: Int, at: Long = 0L): Int = address(buffer, length, at) { addr, size ->
        val result = status(Connect.at.invokeExact(fd, addr, size) as Int)
        // Windows reports a pending nonblocking connect as WSAEWOULDBLOCK; the facade waits on -EINPROGRESS.
        if (result == -11) -115 else result
    }

    fun connectFinish(fd: Int): Int = Arena.ofConfined().use { arena ->
        val error = arena.allocate(int)
        val bytes = arena.allocate(int).also { it.set(int, 0, 4) }
        val queried = status(GetOption.at.invokeExact(fd, 0xffff, 0x1007, error, bytes) as Int)
        if (queried < 0) queried else -errno(error.get(int, 0))
    }

    fun transfer(fd: Int, buffer: ByteBuffer?, length: Int, read: Boolean, flags: Int): Int {
        if (buffer == null || length < 0 || length > buffer.remaining() || read && buffer.isReadOnly()) return -22
        if (flags != 0) return -95
        val heap = buffer.array()
        val start = buffer.arrayOffset() + buffer.position()
        return JvmFileSyscalls.native(maxOf(1, length)) { bytes ->
            if (!read) MemorySegment.copy(MemorySegment.ofArray(heap), start.toLong(), bytes, 0, length.toLong())
            val result = status(((if (read) Recv.at else Send.at).invokeExact(fd, bytes, length.toLong(), 0) as Long).toInt())
            if (result > 0) {
                if (read) MemorySegment.copy(bytes, 0, MemorySegment.ofArray(heap), start.toLong(), result.toLong())
                buffer.position(buffer.position() + result)
            }
            result
        }
    }

    fun transferAt(fd: Int, address: Long, length: Int, read: Boolean, flags: Int): Int {
        if (length < 0) return -22
        if (flags != 0) return -95
        val bytes = MemorySegment.ofAddress(address).reinterpret(length.toLong())
        return status(((if (read) Recv.at else Send.at).invokeExact(fd, bytes, length.toLong(), 0) as Long).toInt())
    }

    /** poll(2) records (int fd, short events, short revents) against WSAPOLLFD: SOCKET is 8 bytes on x64. */
    fun pollRecords(records: MemorySegment, count: Int, timeout: Int): Int = Arena.ofConfined().use { arena ->
        val native = arena.allocate(count * 16L, 8)
        val array = IntArray(count) { records.get(int, it * 8L) }
        val events = ShortArray(count) { records.get(ValueLayout.JAVA_SHORT, it * 8L + 4) }
        for (index in 0 until count) {
            native.set(ValueLayout.JAVA_LONG, index * 16L, array[index].toLong())
            native.set(ValueLayout.JAVA_SHORT, index * 16L + 8, events[index])
        }
        val result = status(Poll.at.invokeExact(native, count, timeout) as Int)
        if (result > 0) for (index in 0 until count) {
            records.set(ValueLayout.JAVA_SHORT, index * 8L + 6, native.get(ValueLayout.JAVA_SHORT, index * 16L + 10))
        }
        result
    }
}
