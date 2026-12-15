package borg.trikeshed.host

import borg.trikeshed.userspace.UringOp
import borg.trikeshed.userspace.containment.Layer2MetadataPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MetadataFacadeTest {
    private val strict = Layer2MetadataPolicy(
        rejectedXattrOps = setOf(UringOp.SETXATTR, UringOp.GETXATTR),
        quantizeTimestamps = true,
        timestampQuantumSeconds = 3600L,
        syntheticEpoch = 0L,
        virtualizeInodes = true,
    )
    private val open = Layer2MetadataPolicy()

    @Test
    fun timesLandOnTheGrid() {
        val f = MetadataFacade(strict, 1L)
        assertEquals(3600L, f.stamp(3661L))
        assertEquals(0L, f.stamp(3599L))
        assertEquals(-3600L, f.stamp(-1L))
        assertEquals(0L, f.stamp(0L))
        assertEquals(3600L, f.stamp(3600L))
    }

    @Test
    fun theEpochMovesTheGrid() {
        val f = MetadataFacade(strict.copy(syntheticEpoch = 1000L), 1L)
        assertEquals(1000L, f.stamp(1001L))
        assertEquals(4600L, f.stamp(4601L))
    }

    @Test
    fun theOpenPolicyChangesNothing() {
        val f = MetadataFacade(open, 1L)
        val m = FileMetadata("a", mtimeSeconds = 1234L, inode = 7L, xattrs = mapOf("user.k" to "v"))
        assertEquals(m, f.view(m))
    }

    @Test
    fun inodesArePermutedPerRunWithoutCollisions() {
        val a = MetadataFacade(strict, 1L)
        val b = MetadataFacade(strict, 2L)
        assertEquals(a.permute(42L), a.permute(42L))
        assertTrue(a.permute(42L) != b.permute(42L))
        assertEquals(1000, (0L until 1000L).map { a.permute(it) }.toSet().size)
    }

    @Test
    fun xattrsAreDroppedAndTheirOpsRefused() {
        val f = MetadataFacade(strict, 1L)
        assertEquals(emptyMap(), f.view(FileMetadata("a", xattrs = mapOf("user.k" to "v"))).xattrs)
        assertTrue(f.rejects(UringOp.SETXATTR))
        assertFalse(f.rejects(UringOp.READ))
        assertFalse(MetadataFacade(open, 1L).rejects(UringOp.SETXATTR))
    }

    @Test
    fun theMaximumPolicyIsStrict() {
        val m = FileMetadata("a", mtimeSeconds = 3661L, inode = 7L, xattrs = mapOf("user.k" to "v"))
        val v = MetadataFacade.MAXIMUM.view(m)
        assertEquals(3600L, v.mtimeSeconds)
        assertTrue(v.inode != 7L)
        assertEquals(emptyMap(), v.xattrs)
    }
}
