package borg.trikeshed.kernel

import borg.trikeshed.context.StreamHandle
import borg.trikeshed.lib.j
import borg.trikeshed.userspace.volume.Volume
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PoolSeedingTest {
    class Member(override val capacity: Long = 1000, override val blockSize: Int = 512) : Volume {
        val image = ByteArray((capacity * blockSize).toInt())
        override suspend fun read(lba: Long, count: Int): ByteArray {
            val at = (lba * blockSize).toInt()
            return image.copyOfRange(at, at + count * blockSize)
        }
        override suspend fun write(lba: Long, data: ByteArray) {
            data.copyInto(image, (lba * blockSize).toInt())
        }
        override suspend fun sync() {}
    }

    @Test fun aRequestRoundTrips() {
        val range = blockRequest(blockRequest(7, 3))
        assertEquals(7L, range?.a)
        assertEquals(3, range?.b)
        assertNull(blockRequest("block x 3".encodeToByteArray()))
        assertNull(blockRequest("hello".encodeToByteArray()))
    }

    @Test fun aNewNodePullsABlockRangeFromItsParent() = runTest {
        val parentMember = Member().also { it.image.fill(3) }
        val parent = StoragePool("parent", 1 j { parentMember })
        val newMember = Member()
        val requests = Channel<ByteArray>(Channel.BUFFERED)
        val responses = Channel<ByteArray>(Channel.BUFFERED)
        val server = launch { serveBlocks(parent, requests, responses) }
        val bytes = pullBlocks(requests, responses, lba = 2, count = 4)
        assertEquals(4 * 512, bytes.size)
        assertEquals(3, bytes[0].toInt())
        newMember.write(2, bytes)
        assertEquals(3, newMember.image[2 * 512].toInt())
        assertEquals(0, newMember.image[512].toInt())
        requests.close()
        server.join()
    }

    @Test fun theExchangeRidesOneStreamHandle() = runTest {
        val parent = StoragePool("parent", 1 j { Member().also { it.image.fill(5) } })
        val toParent = Channel<ByteArray>(Channel.BUFFERED)
        val toChild = Channel<ByteArray>(Channel.BUFFERED)
        val child = StreamHandle(0, send = toParent, recv = toChild)
        val server = StreamHandle(0, send = toChild, recv = toParent)
        val serving = launch { serveBlocks(parent, server) }
        val bytes = pullBlocks(child, lba = 1, count = 2)
        assertEquals(2 * 512, bytes.size)
        assertEquals(5, bytes[0].toInt())
        child.send.close()
        serving.join()
    }
}
