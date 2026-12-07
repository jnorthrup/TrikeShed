package borg.trikeshed.cli.htx

import borg.trikeshed.htx.*
import borg.trikeshed.lib.*
import borg.trikeshed.transfer.TransferState
import borg.trikeshed.userspace.nio.file.spi.JvmFileOperations
import kotlinx.coroutines.runBlocking
import java.security.MessageDigest
import kotlin.test.*

/**
 * [Aria2Options.length] is the length a file is pinned at, and a mirror that names another length is not read: the fetch fails on the
 * probe, before the file is allocated or any of it requested. Before, the engine took the length from the first mirror that gave one,
 * allocated an array of it, read all of it, and only then compared it with the pin, so a mirror that named a gigabyte for a file pinned at
 * a kilobyte cost a gigabyte; and one that named nothing was asked for the whole of an array's size whatever the pin said.
 */
class HtxAria2PinTest {
    /**
     * A file of [size] zeros. [declared]: it names its length in a `Content-Range` and a HEAD and serves ranges; else it names none and
     * answers every request with the whole file. Like the transport, it refuses an answer that does not fit the limit a request names.
     */
    class Mirror(val size: Int, val declared: Boolean) : HtxRouteService {
        var requests = 0
        var served = 0L
        var largestLimit = 0

        override suspend fun exchange(state: HtxExchangeState, request: HtxRequest): HtxExchangeResult {
            synchronized(this) {
                requests++
                largestLimit = maxOf(largestLimit, request.maxResponseBytes)
            }
            val range = request.range
            val response = when {
                request.method == HtxMethod.HEAD -> HtxResponse(200, ByteSeries(ByteArray(0)), if (declared) htxHeaders("Content-Length" j "$size") else htxHeaders())
                range == null || !declared -> answer(200, size, htxHeaders(), request)
                range.startInclusive >= size -> HtxResponse(416, ByteSeries(ByteArray(0)), htxHeaders("Content-Range" j "bytes */$size"))
                else -> {
                    val end = minOf(range.endInclusive.toInt(), size - 1)
                    answer(206, end - range.startInclusive.toInt() + 1, htxHeaders("Content-Range" j "bytes ${range.startInclusive}-$end/$size"), request)
                }
            }
            return state.copy(response = response) j emptySeriesOf()
        }

        private fun answer(status: Int, count: Int, headers: HtxHeaders, request: HtxRequest): HtxResponse {
            require(count + HEADERS <= request.maxResponseBytes) { "HTX response byte limit exceeded" }
            synchronized(this) { served += count }
            return HtxResponse(status, ByteSeries(ByteArray(count)), headers)
        }

        companion object {
            const val HEADERS = 200
        }
    }

    private fun engine(mirror: Mirror, pinned: Long, split: Int = 4, checksum: String? = null) = HtxAria2Engine(
        Aria2Options(uris = _l["http://mirror.invalid/file.bin"], split = split, maxConnectionPerServer = 4, minSplitSize = 65536, length = pinned, checksum = checksum),
        HtxClientReactorElement(mirror), JvmFileOperations(),
    )

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun aMirrorThatNamesAnotherLengthThanThePinIsRefusedBeforeItIsRead(): Unit = runBlocking {
        // (what the mirror holds, what the file is pinned at): longer than the pin by a lot, longer in ranges, shorter
        for ((size, pinned) in listOf(8 shl 20 to 1000L, 4 * 65536 to 2L * 65536, 1000 to 4L * 65536)) {
            val mirror = Mirror(size, declared = true)
            val engine = engine(mirror, pinned)
            val refusal = assertFailsWith<IllegalStateException>("a mirror of $size bytes, a file pinned at $pinned") { engine.fetch() }
            assertTrue("length differs" in refusal.message.orEmpty(), "refused as <${refusal.message}>")
            assertEquals(TransferState.ERROR, engine.row().state)
            assertTrue(mirror.served <= 1, "a mirror of $size bytes served ${mirror.served} bytes to a fetch pinned at $pinned")
            assertTrue(mirror.largestLimit <= 1 + HtxAria2Engine.HEADER_ROOM, "a request named a limit of ${mirror.largestLimit} for a fetch pinned at $pinned")
        }
    }

    @Test fun aMirrorThatNamesNoLengthIsAskedForNoMoreThanThePin(): Unit = runBlocking {
        val mirror = Mirror(4 shl 20, declared = false)
        val engine = engine(mirror, pinned = 1000)
        assertFailsWith<IllegalStateException> { engine.fetch() }
        assertEquals(TransferState.ERROR, engine.row().state)
        assertTrue(mirror.served <= 1000, "a mirror of 4 MiB that names no length served ${mirror.served} bytes to a fetch pinned at 1,000")
        assertTrue(mirror.largestLimit <= 1000 + HtxAria2Engine.HEADER_ROOM, "a request named a limit of ${mirror.largestLimit} for a fetch pinned at 1,000")
    }

    @Test fun aFilePinnedAtItsLengthComesWholeInRangesAndInOneRequest(): Unit = runBlocking {
        for (declared in listOf(true, false)) for (size in listOf(0, 1, 1000, 4 * 65536 + 7)) {
            val bytes = engine(Mirror(size, declared), pinned = size.toLong()).fetch()
            assertContentEquals(ByteArray(size), bytes, "a file of $size bytes, its length ${if (declared) "named" else "not named"} by the mirror")
        }
        // pinned together with its digest, as `MirrorMux` pins what a catalog gives
        // Resumable transfers split at piece boundaries, so the fixture needs three full pieces.
        val size = 3 * Aria2Control.PIECE_LENGTH
        val mirror = Mirror(size, declared = true)
        val engine = engine(mirror, pinned = size.toLong(), split = 3, checksum = "sha-256=${sha256(ByteArray(size))}")
        assertContentEquals(ByteArray(size), engine.fetch())
        assertEquals(TransferState.COMPLETE, engine.row().state)
        assertEquals(size.toLong(), engine.row().total)
        assertEquals(4, mirror.requests, "one probe and three ranges of a file of $size bytes")
    }
}
