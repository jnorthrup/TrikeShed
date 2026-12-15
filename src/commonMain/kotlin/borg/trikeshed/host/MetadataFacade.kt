package borg.trikeshed.host

import borg.trikeshed.userspace.UringOp
import borg.trikeshed.userspace.containment.ContainmentPolicy
import borg.trikeshed.userspace.containment.Layer2MetadataPolicy

/** What a stat-like view answers: a name, a size, three times, an inode and any extended attributes. */
data class FileMetadata(
    val name: String,
    val size: Long = 0,
    val mtimeSeconds: Long = 0,
    val ctimeSeconds: Long = 0,
    val atimeSeconds: Long = 0,
    val inode: Long = 0,
    val xattrs: Map<String, String> = emptyMap(),
)

/**
 * Doc 04 §2 applied: what TrikeShed's [Layer2MetadataPolicy] describes, done to a metadata value.
 * Times land on the policy's grid counted from its synthetic epoch, inodes are permuted per run,
 * and extended attributes are dropped and their ops refused. It is pure and reads no clock: the
 * same metadata, policy and seed always give the same view.
 */
class MetadataFacade(val policy: Layer2MetadataPolicy, val seed: Long) {
    fun view(m: FileMetadata): FileMetadata = FileMetadata(
        name = m.name,
        size = m.size,
        mtimeSeconds = stamp(m.mtimeSeconds),
        ctimeSeconds = stamp(m.ctimeSeconds),
        atimeSeconds = stamp(m.atimeSeconds),
        inode = if (policy.virtualizeInodes) permute(m.inode) else m.inode,
        xattrs = if (policy.rejectedXattrOps.isEmpty()) m.xattrs else emptyMap(),
    )

    /** A time on the quantum's grid, counted from the synthetic epoch; unchanged when not quantized. */
    fun stamp(t: Long): Long {
        val q = policy.timestampQuantumSeconds
        if (!policy.quantizeTimestamps || q <= 0) return t
        val shifted = t - policy.syntheticEpoch
        // floor division: Kotlin's / truncates toward zero for a negative numerator
        val floor = if (shifted >= 0) shifted / q else -((-shifted + q - 1) / q)
        return policy.syntheticEpoch + floor * q
    }

    /** A bijection of the inode space: distinct inodes stay distinct, and the run's seed decides where each lands. */
    fun permute(inode: Long): Long = (inode xor seed) * ODD

    /** Whether the policy rejects this operation. */
    fun rejects(op: UringOp): Boolean = op in policy.rejectedXattrOps

    companion object {
        /** The strictest policy TrikeShed defines, with seed 0. */
        val MAXIMUM = MetadataFacade(ContainmentPolicy.MAXIMUM.layer2Metadata, 0L)

        /** Odd, so multiplication is a bijection modulo 2^64. */
        private const val ODD = -7046029254386353131L
    }
}
