package borg.trikeshed.cli.htx

import borg.trikeshed.cas.IpfsBridge
import borg.trikeshed.context.Drain
import borg.trikeshed.htx.*
import borg.trikeshed.ipns.IpnsCid
import borg.trikeshed.job.Sha256
import borg.trikeshed.lib.*
import borg.trikeshed.torrent.Sha1Stream
import borg.trikeshed.transfer.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.channels.FileChannel
import borg.trikeshed.userspace.nio.file.StandardOpenOption
import borg.trikeshed.userspace.nio.file.spi.FileOperations
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.CoroutineContext
import kotlin.time.TimeSource

/** Bytes [from, until) of the file; [until] is -1 while the length is unknown. [ranged] asks for them with a Range. */
class Aria2Span(val from: Long, val until: Long, val ranged: Boolean)

/** Body bytes of one span, bound for [offset] of the file. */
class Aria2Write(val offset: Long, val bytes: ByteArray)

/** What the mirrors say of the file: its [length] (-1 unknown) and whether one served a byte range. */
class Aria2Probe(val length: Long, val ranged: Boolean)

/** One URI of the file: [gate] holds its `max-connection-per-server` slots, [strikes] its failures since its last good span. */
class Aria2Mirror(val uri: String, val gate: Semaphore, val traffic: SourceTraffic) {
    var strikes = 0
}

/**
 * One file from its mirrors, as aria2c takes one over HTTP, on the HTX client reactor.
 *
 * The file is cut into spans of whole `piece-length` pieces, `split` of them or fewer so none is under
 * `min-split-size`. Spans are admitted by a send on [spans]; `split` workers take them, each span from the mirror
 * with a free connection slot and the fewest recent failures, at most `max-connection-per-server` connections to
 * a mirror. A span's body streams through an [HtxBodySink] as it arrives and is sent on [writes] to one writer,
 * which puts it at its offset in the file and sets the pieces it completes in the `.aria2` control file. A span that
 * fails resumes from its last written byte on the next mirror after a backoff (`retry-wait` seconds, else 250 ms
 * doubling to 8 s), up to `max-tries` times per mirror; only a span that exhausts every mirror fails the file.
 * Before the first span the file gets its length by `file-allocation`. The control file is saved at most once a
 * second while spans land and when the download stops short; a later run with it present fetches only the pieces it
 * lacks, and it is removed when the file is complete and verified.
 *
 * [fetch] is the same download into memory, for callers that take the bytes; [read] is one byte range on demand.
 * The `checksum` (`sha-256=…` or `sha-1=…`) and pinned length are checked over the written file, read back in order.
 *
 * Drain stops admission and joins the downloads in flight under [supervisor].
 */
class HtxAria2Engine(
    val options: Aria2Options,
    val clientReactor: HtxClientReactorElement,
    val fileOps: FileOperations,
    parentJob: Job? = null,
) : CoroutineContext.Element, Drain {
    override val key: CoroutineContext.Key<*> get() = Key
    val supervisor: CompletableJob = SupervisorJob(parentJob)

    /** Exchanges made and body bytes received by this engine. */
    var requests = 0
    var received = 0L
    /** What asked for this file, where its content lands in the store, and the SUMO class of that content; set by the caller. */
    var context: TransferContext? = null
    var content: String? = null
    var contentClass: String? = null
    /** The row's counters, under [observation]. */
    val observation = Mutex()
    val mirrors = options.uris.associateWith { Aria2Mirror(it, Semaphore(maxOf(1, options.maxConnectionPerServer)), SourceTraffic()) }
    val down = TransferRate()
    var state = TransferState.WAITING
    var total: Long? = null
    var completed = 0L
    var failure: String? = null
    /** The pieces of the download in flight; null while its length is unknown. */
    var control: Aria2Control? = null

    /** The path the file is written to. */
    val outPath: String
        get() {
            val name = options.out ?: options.uris.first().substringBefore('?').substringAfterLast('/')
            return options.dir?.let { fileOps.resolvePath(it, name) } ?: name
        }

    val controlPath: String get() = "$outPath.aria2"

    override suspend fun drain() {
        supervisor.complete()
        supervisor.join()
    }

    /** Fetches the file into [outPath], resuming from its control file, and verifies it; returns its path. */
    suspend fun execute(): String {
        require(options.uris.isNotEmpty()) { "No URIs provided" }
        val path = outPath
        if (options.continueDownload && options.checksum != null && fileOps.exists(path) && !fileOps.exists(controlPath) &&
            runCatching { verify(fileOps.readAllBytes(path)) }.isSuccess) return path
        return running {
            val probe = probe()
            options.dir?.let(fileOps::mkdirs)
            val resumed = if (probe.ranged && probe.length >= 0 && fileOps.exists(path) && fileOps.exists(controlPath))
                Aria2Control.decode(fileOps.readAllBytes(controlPath))?.takeIf { it.totalLength == probe.length } else null
            val pieces = resumed ?: Aria2Control.of(options.pieceLength, maxOf(0, probe.length))
            val file = FileChannel.open(path, if (resumed != null) _s[StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.CREATE]
                else _s[StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING])
            val save: suspend () -> Unit = { if (probe.ranged && probe.length >= 0) fileOps.writeAtomically(controlPath, pieces.encode()) }
            try {
                if (resumed == null && probe.length > 0) allocate(file, probe.length)
                save()
                download(probe, pieces, save) { offset, bytes ->
                    val buffer = ByteBuffer.wrap(bytes)
                    var at = offset
                    while (buffer.hasRemaining()) at += file.write(buffer, at)
                }
                verify(file)
            } catch (stopped: Throwable) {
                withContext(NonCancellable) { save() }
                throw stopped
            } finally {
                file.close()
            }
            if (fileOps.exists(controlPath)) fileOps.deleteRecursively(controlPath)
            observation.withLock { total = pieces.totalLength.takeIf { probe.length >= 0 } ?: completed }
            path
        }
    }

<<<<<<< HEAD
    /**
     * The file's bytes, verified against the checksum when one is given; in one request when no mirror serves it in ranges.
     * A pinned length is the file's length: a mirror that names another is refused on the probe, before the file is allocated or
     * any of it asked for, and one that names none is asked for no more than the pin.
     */
    suspend fun fetch(): ByteArray {
        require(options.uris.isNotEmpty()) { "No URIs provided" }
        observation.withLock { state = TransferState.ACTIVE; failure = null }
        try {
            val declared = length()
            val pinned = options.length
            check(pinned == null || declared < 0 || declared == pinned) { "length differs: a mirror names $declared bytes, pinned $pinned" }
            val length = pinned ?: declared
            observation.withLock { total = length.takeIf { it >= 0 } }
            val bytes = if (length > options.minSplitSize && options.split > 1) {
                try { ranges(length) } catch (cancelled: CancellationException) { throw cancelled } catch (unranged: IllegalStateException) { whole(length) }
            } else whole(length)
            verify(bytes)
            observation.withLock { state = TransferState.COMPLETE; total = bytes.size.toLong(); completed = bytes.size.toLong() }
            return bytes
        } catch (cancelled: CancellationException) {
            observation.withLock { state = TransferState.WAITING }
            throw cancelled
        } catch (failed: Exception) {
            observation.withLock { state = TransferState.ERROR; failure = failed.message }
            throw failed
||||||| 079edba22
    /** The file's bytes, verified against the checksum when one is given; in one request when no mirror serves it in ranges. */
    suspend fun fetch(): ByteArray {
        require(options.uris.isNotEmpty()) { "No URIs provided" }
        observation.withLock { state = TransferState.ACTIVE; failure = null }
        try {
            val length = length()
            observation.withLock { total = length.takeIf { it >= 0 } }
            val bytes = if (length > options.minSplitSize && options.split > 1) {
                try { ranges(length) } catch (cancelled: CancellationException) { throw cancelled } catch (unranged: IllegalStateException) { whole(length) }
            } else whole(length)
            verify(bytes)
            observation.withLock { state = TransferState.COMPLETE; total = bytes.size.toLong(); completed = bytes.size.toLong() }
            return bytes
        } catch (cancelled: CancellationException) {
            observation.withLock { state = TransferState.WAITING }
            throw cancelled
        } catch (failed: Exception) {
            observation.withLock { state = TransferState.ERROR; failure = failed.message }
            throw failed
=======
    /** The file's bytes, verified against the checksum when one is given; held in memory, so under 2 GiB. */
    suspend fun fetch(): ByteArray = running {
        val probe = probe()
        require(probe.length <= MAX_BYTES) { "${probe.length} bytes do not fit one array: execute() writes them to a file" }
        val pieces = Aria2Control.of(options.pieceLength, maxOf(0, probe.length))
        val held = if (probe.length >= 0) null else HtxBodyBuffer(MAX_BYTES.toInt())
        val out = ByteArray(maxOf(0, probe.length).toInt())
        download(probe, pieces, {}) { offset, bytes ->
            if (held != null) held.chunk(bytes, 0, bytes.size) else bytes.copyInto(out, offset.toInt())
>>>>>>> c9834b83302782261f10f03204c81cca3504b47c
        }
        val bytes = held?.series()?.toArray() ?: out
        verify(bytes)
        observation.withLock { total = bytes.size.toLong() }
        bytes
    }

    /** [fetch], then the bytes put into [store] as an IPFS file; its root CID is returned and becomes the row's [content]. */
    suspend fun fetch(store: IpfsBridge): IpnsCid {
        val root = store.putFile(fetch(), outPath.substringAfterLast('/'), context, contentClass)
        observation.withLock { content = root.toString() }
        return root
    }

    /** [body] with the row ACTIVE, then COMPLETE; ERROR with its message when it fails, WAITING when cancelled. */
    suspend fun <T> running(body: suspend () -> T): T {
        observation.withLock { state = TransferState.ACTIVE; failure = null; completed = 0 }
        try {
            return body().also { observation.withLock { state = TransferState.COMPLETE } }
        } catch (cancelled: CancellationException) {
            observation.withLock { state = TransferState.WAITING }
            throw cancelled
        } catch (failed: Exception) {
            observation.withLock { state = TransferState.ERROR; failure = failed.message }
            throw failed
        }
    }

    /**
     * The spans [pieces] lacks admitted to `split` workers, their bytes sent to one writer that [put]s them and sets
     * the pieces they complete, [save] called at most once a second meanwhile. Returns when every span is written.
     */
    suspend fun download(probe: Aria2Probe, pieces: Aria2Control, save: suspend () -> Unit, put: suspend (Long, ByteArray) -> Unit) {
        val plan = plan(probe, pieces)
        observation.withLock {
            control = pieces.takeIf { probe.length >= 0 }
            total = probe.length.takeIf { it >= 0 }
            completed = (0 until pieces.pieces).sumOf { if (pieces.has(it)) pieces.length(it).toLong() else 0L }
        }
        val spans = Channel<Aria2Span>(Channel.UNLIMITED)
        plan.forEach { spans.send(it) }
        spans.close()
        val writes = Channel<Aria2Write>(WRITE_DEPTH)
        val run = Job(supervisor)
        try {
            withContext(run + this) {
                val writer = launch {
                    var saved = TimeSource.Monotonic.markNow()
                    for (write in writes) {
                        put(write.offset, write.bytes)
                        observation.withLock {
                            if (probe.length >= 0) pieces.wrote(write.offset, write.bytes.size)
                            completed += write.bytes.size
                        }
                        if (saved.elapsedNow().inWholeMilliseconds >= SAVE_MS) { save(); saved = TimeSource.Monotonic.markNow() }
                    }
                }
                (0 until minOf(maxOf(1, options.split), maxOf(1, plan.size))).map {
                    launch { for (span in spans) span(span, probe.length, writes) }
                }.joinAll()
                writes.close()
                writer.join()
            }
        } finally {
            run.complete()
        }
    }

    /** Spans covering what [pieces] lacks: runs of missing pieces cut at the split step; the whole file in one when ranges are not served. */
    fun plan(probe: Aria2Probe, pieces: Aria2Control): List<Aria2Span> {
        if (!probe.ranged || probe.length < 0) return _l[Aria2Span(0, probe.length, false)]
        if (probe.length == 0L) return emptyList()
        val pieceLength = pieces.pieceLength.toLong()
        val wide = if (probe.length > options.minSplitSize && options.split > 1)
            maxOf(options.minSplitSize, (probe.length + options.split - 1) / options.split) else probe.length
        val step = (wide + pieceLength - 1) / pieceLength * pieceLength
        val out = ArrayList<Aria2Span>()
        for (run in pieces.missing()) {
            var from = run.first
            while (from <= run.last) {
                val until = minOf(run.last + 1, from + step)
                out += Aria2Span(from, until, true)
                from = until
            }
        }
        return out
    }

    /** One span written whole: tried on mirror after mirror, from the byte the last try reached, until it lands or every mirror is spent. */
    suspend fun span(span: Aria2Span, length: Long, writes: Channel<Aria2Write>) {
        var at = span.from
        var tries = 0
        val failures = ArrayList<String>()
        while (true) {
            val mirror = mirror(span, tries)
            try {
                mirror.gate.acquire()
                try {
                    stream(mirror, span, at, length, writes) { at = it }
                } finally { mirror.gate.release() }
                observation.withLock { mirror.strikes = 0; mirror.traffic.failure = null }
                return
            } catch (failed: Exception) {
                // A cancelled span ends here; a timeout from the exchange below is one more failed try.
                currentCoroutineContext().ensureActive()
                tries++
                failures += "${mirror.uri}: ${failed.message}"
                observation.withLock { mirror.strikes++; mirror.traffic.failure = failures.last() }
                if (!span.ranged && at > span.from)
                    error("bytes from ${span.from} cannot resume at $at without ranges: ${failures.joinToString("; ")}")
                if (options.maxTries > 0 && tries >= options.maxTries * mirrors.size)
                    error("bytes ${span.from}-${if (span.until < 0) "" else span.until - 1} failed on every mirror: ${failures.joinToString("; ")}")
                delay(if (options.retryWait > 0) options.retryWait * 1000L else minOf(BACKOFF_MS shl minOf(tries - 1, 5), 8_000L))
            }
        }
    }

    /** The mirror for a span's next try: one with a free slot first, then the fewest strikes, turning with the span and its tries. */
    suspend fun mirror(span: Aria2Span, tries: Int): Aria2Mirror = observation.withLock {
        val uris = options.uris
        val step = maxOf(1, options.pieceLength)
        val order = uris.indices.toSeries() α { uris[((span.from / step).toInt() + tries + it) % uris.size] }
        order.view.map { mirrors.getValue(it) }.minWith(compareBy({ if (it.gate.availablePermits > 0) 0 else 1 }, { it.strikes }))
    }

    /**
     * One exchange for [span] from [at] with [mirror]: a 206 whose Content-Range starts at [at] (a 200 of the whole
     * file when unranged), its body sent on [writes] as it arrives; [reached] follows the bytes sent. A route service
     * that leaves the sink unopened has its whole body sent once it returns.
     */
    suspend fun stream(mirror: Aria2Mirror, span: Aria2Span, at: Long, length: Long, writes: Channel<Aria2Write>, reached: (Long) -> Unit) {
        val want = if (span.until < 0) -1 else span.until - at
        var position = at
        var accepted = false
        var refused: String? = null
        val accept: HtxBodyChunk = { bytes, offset, count ->
            check(want < 0 || position + count - at <= want) { "more than the $want bytes asked for" }
            writes.send(Aria2Write(position, bytes.copyOfRange(offset, offset + count)))
            position += count
            reached(position)
            observation.withLock { received += count; mirror.traffic.down.add(count.toLong()); mirror.traffic.completed += count; down.add(count.toLong()) }
        }
        val open: suspend (HtxResponseHead) -> Boolean = { head ->
            refused = refusal(head, span, at, length)
            accepted = refused == null
            accepted
        }
        val request = parseHtxRequest(mirror.uri, range = if (span.ranged) HtxRange(at, span.until - 1) else null, method = HtxMethod.GET).copy(
            maxResponseBytes = HEADER_ROOM.toInt(), timeoutMs = Int.MAX_VALUE.toLong(), idleTimeoutMs = options.timeout * 1000L)
        val response = withContext(HtxBodySink(open, accept)) { clientReactor.request(request) }
        observation.withLock { requests++ }
        if (!accepted) {
            if (!open(HtxResponseHead(response.status, response.headers))) error(refused ?: "status ${response.status}")
            val body = response.body.toArray()
            accept(body, 0, body.size)
        }
        check(want < 0 || position - at == want) { "${position - at} bytes for ${want}" }
    }

    /** Why [head] is not the answer to [span] from [at]; null when it is. */
    fun refusal(head: HtxResponseHead, span: Aria2Span, at: Long, length: Long): String? {
        if (!span.ranged) {
            if (head.status != 200) return "status ${head.status}"
            val size = head.headers.headerValue("Content-Length")?.trim()?.toLongOrNull()
            return if (length >= 0 && size != null && size != length) "$size bytes for $length" else null
        }
        if (head.status != 206) return "status ${head.status} for a range"
        val range = head.headers.headerValue("Content-Range")?.trim() ?: return "206 without Content-Range"
        val first = range.substringAfter("bytes ", "").substringBefore('-').trim().toLongOrNull()
        val whole = range.substringAfter('/', "").trim().toLongOrNull()
        return when {
            first != at -> "Content-Range $range for bytes from $at"
            length >= 0 && whole != null && whole != length -> "Content-Range $range for a $length-byte file"
            else -> null
        }
    }

    /** The file's length by `file-allocation`: nothing, fallocate (else zeros, for prealloc), ftruncate or fallocate. */
    fun allocate(file: FileChannel, length: Long) {
        when (options.fileAllocation) {
            Aria2FileAllocation.NONE -> Unit
            Aria2FileAllocation.TRUNC -> file.ftruncate(length)
            Aria2FileAllocation.FALLOC -> file.fallocate(0, length)
            Aria2FileAllocation.PREALLOC -> try { file.fallocate(0, length) } catch (unsupported: Exception) {
                val zeros = ByteArray(minOf(length, ZERO_BLOCK.toLong()).toInt())
                var at = 0L
                while (at < length) {
                    val buffer = ByteBuffer.wrap(zeros, 0, minOf(length - at, zeros.size.toLong()).toInt())
                    while (buffer.hasRemaining()) at += file.write(buffer, at)
                }
            }
        }
    }

    /** What the mirrors say of the file: the total a one-byte range names in its `Content-Range`, else a HEAD's `Content-Length`. */
    suspend fun probe(): Aria2Probe {
        var length = -1L
        for (uri in options.uris) {
            try {
                val ranged = exchange(uri, HtxRange(0, 0), HtxMethod.GET, 1)
                if (ranged.status == 206) ranged.headers.headerValue("Content-Range")?.substringAfter('/', "")?.trim()?.toLongOrNull()?.let { return Aria2Probe(it, true) }
            } catch (cancelled: CancellationException) { throw cancelled } catch (failed: Exception) { }
            if (length >= 0) continue
            val response = try { exchange(uri, null, HtxMethod.HEAD, 0) } catch (cancelled: CancellationException) { throw cancelled } catch (failed: Exception) { continue }
            if (response.status in 200..299) response.headers.headerValue("Content-Length")?.trim()?.toLongOrNull()?.let { length = it }
        }
        return Aria2Probe(length, false)
    }

    /** The file's length from [probe]; -1 when no mirror gives one. */
    suspend fun length(): Long = probe().length

    /** Bytes [offset, offset + count) of the file, from the first mirror, taken in turn from [first], that answers 206 with exactly that many. */
    suspend fun read(offset: Long, count: Int, first: Int = 0): ByteArray {
        require(options.uris.isNotEmpty()) { "No URIs provided" }
        require(offset >= 0 && count > 0) { "range $offset+$count" }
        val failures = ArrayList<String>()
        for (turn in options.uris.indices) {
            val uri = options.uris[(first + turn) % options.uris.size]
            try {
                val response = exchange(uri, HtxRange(offset, offset + count - 1), HtxMethod.GET, count)
                val bytes = response.body.toArray()
                if (response.status == 206 && bytes.size == count) return bytes.also {
                    observation.withLock { mirrors.getValue(uri).traffic.let { it.completed += count; it.failure = null } }
                }
                failures += "$uri: status ${response.status}, ${bytes.size} bytes for $count"
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failed: Exception) { failures += "$uri: $failed" }
            observation.withLock { mirrors.getValue(uri).traffic.failure = failures.last() }
        }
        error("bytes $offset-${offset + count - 1} failed on every mirror: ${failures.joinToString("; ")}")
    }

    /** One buffered exchange with [uri]: room for [body] bytes and the headers, idle no longer than `timeout`. */
    suspend fun exchange(uri: String, range: HtxRange?, method: HtxMethod, body: Int): HtxResponse {
        val response = clientReactor.request(parseHtxRequest(uri, range = range, method = method).copy(
            maxResponseBytes = minOf(Int.MAX_VALUE.toLong(), body.toLong() + HEADER_ROOM).toInt(),
            timeoutMs = maxOf(HtxRequest.DEFAULT_TIMEOUT_MS, body.toLong() * 1000 / SLOWEST), idleTimeoutMs = options.timeout * 1000L))
        observation.withLock {
            requests++
            received += response.body.rem
            mirrors[uri]?.traffic?.down?.add(response.body.rem.toLong())
            down.add(response.body.rem.toLong())
        }
        return response
    }

    /** This file as a transfer row: its mirrors are the sources, its aria2 pieces the pieces. */
    suspend fun row(): Transfer = observation.withLock {
        Transfer(options.uris.first(), outPath.substringAfterLast('/'), TransferProtocol.HTTP, state, total, completed, down.now(), 0,
            control?.takeIf { it.pieces > 0 }?.let { TransferPieces(it.pieces, it.have, it.pieceLength) },
            options.uris.map { uri ->
                val traffic = mirrors.getValue(uri).traffic
                TransferSource(uri, TransferProtocol.HTTP, if (uri.startsWith("https:")) TransferTransport.TLS else TransferTransport.TCP,
                    when {
                        traffic.down.now() > 0 -> TransferState.ACTIVE
                        traffic.failure != null -> TransferState.ERROR
                        traffic.completed > 0 && state == TransferState.COMPLETE -> TransferState.COMPLETE
                        else -> TransferState.WAITING
                    }, traffic.down.now(), 0, traffic.completed)
            }.toSeries(), context, content, contentClass, failure.takeIf { state == TransferState.ERROR })
    }

    /** Fails unless [bytes] has the pinned length and the `checksum` option's digest; what is not pinned is not checked. */
    fun verify(bytes: ByteArray) = verify(bytes, options.checksum, options.length)

    /** [verify] over [file] read back in order, one block at a time. */
    fun verify(file: FileChannel) {
        options.length?.let { check(file.size() == it) { "length differs: ${file.size()} bytes, pinned $it" } }
        val pin = options.checksum ?: return
        val type = pin.substringBefore('=').lowercase()
        val sha256 = if (type == "sha-256") Sha256() else null
        val sha1 = if (type == "sha-1") Sha1Stream() else null
        require(sha256 != null || sha1 != null) { "checksum type $type is not supported: sha-256 and sha-1 are" }
        val block = ByteArray(ZERO_BLOCK)
        var at = 0L
        while (true) {
            val buffer = ByteBuffer.wrap(block)
            val n = file.read(buffer, at)
            if (n <= 0) break
            sha256?.update(block, 0, n)
            sha1?.update(block, 0, n)
            at += n
        }
        pinned(sha256?.digest() ?: sha1!!.digest(), pin, at)
    }

    companion object Key : CoroutineContext.Key<HtxAria2Engine> {
        /** Fails unless [bytes] has [length] and the digest [checksum] names (`sha-256=…` or `sha-1=…`); a null is not checked. */
        fun verify(bytes: ByteArray, checksum: String?, length: Long?) {
            length?.let { check(bytes.size.toLong() == it) { "length differs: ${bytes.size} bytes, pinned $it" } }
            val pin = checksum ?: return
            val digest = when (val type = pin.substringBefore('=').lowercase()) {
                "sha-256" -> borg.trikeshed.job.sha256(bytes)
                "sha-1" -> Sha1Stream().update(bytes).digest()
                else -> throw IllegalArgumentException("checksum type $type is not supported: sha-256 and sha-1 are")
            }
            pinned(digest, pin, bytes.size.toLong())
        }

        /** Fails unless [digest] is the hex [pin] names. */
        fun pinned(digest: ByteArray, pin: String, size: Long) {
            val actual = digest.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
            check(actual == pin.substringAfter('=').trim().lowercase()) {
                "checksum differs: ${pin.substringBefore('=')} of $size bytes is $actual, pinned ${pin.substringAfter('=')}"
            }
        }

        /** The most one in-memory file holds. */
        const val MAX_BYTES: Long = Int.MAX_VALUE.toLong() - 64
        /** Response bytes allowed beyond the body: status line and headers, or a refused answer's page. */
        const val HEADER_ROOM: Long = 64 * 1024
        /** The slowest link a buffered request's time budget allows for, in bytes a second. */
        const val SLOWEST: Long = 64 * 1024
        /** Body chunks queued for the writer before the spans wait on it. */
        const val WRITE_DEPTH = 64
        /** The control file is saved no more often than this while spans land. */
        const val SAVE_MS = 1000L
        /** The first retry's wait when `retry-wait` is 0; it doubles per try. */
        const val BACKOFF_MS = 250L
        /** Bytes per zero write for prealloc, and per read when the file is verified. */
        const val ZERO_BLOCK = 1024 * 1024
    }
}
