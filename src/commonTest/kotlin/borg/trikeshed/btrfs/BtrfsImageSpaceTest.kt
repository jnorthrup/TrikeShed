package borg.trikeshed.btrfs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The growth arithmetic of the image: more volume is more free data, up to the snapshot's own budget. */
class BtrfsImageSpaceTest {
    private val mib = 1024L * 1024

    private fun snapshot(dataBytes: Int = 0): BtrfsImageSnapshot =
        BtrfsImageSnapshot(
            1uL,
            "t",
            if (dataBytes == 0) emptyList() else listOf(BtrfsImageEntry("f", ByteArray(dataBytes))),
        )

    @Test
    fun moreVolumeIsMoreFreeData() {
        val small = BtrfsFilesystemImage.space(128 * mib, snapshot())
        val big = BtrfsFilesystemImage.space(1024 * mib, snapshot())
        assertEquals(128 * mib / 4096, small.totalBlocks)
        assertEquals(80 * mib / 4096, small.allocatedBlocks) // the reserved data prefix
        assertEquals(small.totalBlocks - 80 * mib / 4096, small.freeDataBlocks)
        assertEquals(1024 * mib / 4096, big.totalBlocks)
        assertTrue(big.freeDataBlocks > small.freeDataBlocks)
    }

    @Test
    fun theSnapshotBudgetCapsWhatGrows() {
        // 256 MiB of snapshot data is the ceiling however big the volume is
        assertEquals(256 * mib / 4096, BtrfsFilesystemImage.space(1024 * mib, snapshot()).availableDataBlocks)
        assertEquals((256 - 1) * mib / 4096, BtrfsFilesystemImage.space(1024 * mib, snapshot(1 shl 20)).availableDataBlocks)
        // under the volume's own free blocks the budget is what binds
        val small = BtrfsFilesystemImage.space(128 * mib, snapshot())
        assertEquals(small.freeDataBlocks, small.availableDataBlocks)
    }

    @Test
    fun theDataGroupCanBeFull() {
        // a 128 MiB volume has 32768 sectors: 20480 reserved, 12288 for extents
        val files = List(12288) { BtrfsImageEntry("f$it", ByteArray(1)) }
        val full = BtrfsFilesystemImage.space(128 * mib, BtrfsImageSnapshot(1uL, "t", files))
        assertEquals(0L, full.freeDataBlocks)
        assertFailsWith<IllegalArgumentException> {
            BtrfsFilesystemImage.space(128 * mib, BtrfsImageSnapshot(1uL, "t", files + BtrfsImageEntry("more", ByteArray(1))))
        }
    }

    @Test
    fun theCapacityIsBoundedAndAligned() {
        assertFailsWith<IllegalArgumentException> { BtrfsFilesystemImage.space(4096, snapshot()) }
        assertFailsWith<IllegalArgumentException> { BtrfsFilesystemImage.space(128 * mib + 1, snapshot()) }
        assertFailsWith<IllegalArgumentException> { BtrfsFilesystemImage.space(257L * 1024 * mib, snapshot()) }
    }
}
