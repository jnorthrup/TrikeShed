package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u64le

/*
 * The status block (status_flags.h, status_flags.c; reiser4progs libreiser4/status.c), read only. It is the one block of on-disk state
 * the mount reads that has anything to do with how the filesystem was left: format40's mount (disk_format40.c) reads it with
 * reiser4_status_init at FORMAT40_STATUS_BLOCKNR, master + 5, and asks reiser4_status_query what the mount may do.
 *
 * The transaction manager (txnmgr.h, txnmgr.c, ktxnmgrd.h) reads nothing from the disk of its own. reiser4_init_txnmgr, "called on
 * mount", sets atom_count = 0 and id_count = 1, and every atom_id after that comes from that counter: the atom's id is not an
 * on-disk generation, and the log does not record it (the d64 id of the transaction head and of the wander record is never written).
 * ktxnmgrd_context is a wait queue, a lock, a timeout and a thread, no disk state. What the disk gives the transactions is the
 * journal's header (last_committed_tx, read into sbinfo->last_committed_tx by reiser4_journal_replay) and footer, in Reiser4Journal.kt,
 * and format40's `flushes` (disk_format40.h: "number of times super block was flushed", read by no kernel code) and `mkfs_id` are
 * Reiser4Format40Super's, decoded since the first milestone.
 *
 *   reiser4_status  char magic[16] "ReiSeR4StATusBl" with its NUL, d64 status, d64 extended_status, d64 stacktrace[10] (the last ten
 *                   functional calls), char texterror[256] (a C string, zeros when there is no message); 368 bytes at the block's start.
 */

/** FORMAT40_STATUS_BLOCKNR: the status block follows the master superblock by this many blocks. */
const val STATUS_AFTER_MASTER = 5

/** status_flags.h REISER4_STATUS_MAGIC, NUL included (reiser4_status_init compares sizeof). */
val STATUS_MAGIC: ByteArray = "ReiSeR4StATusBl".encodeToByteArray() + 0

/** status_flags.h: the major status values. */
const val STATUS_OK = 0L
const val STATUS_CORRUPTED = 1L
const val STATUS_DAMAGED = 2L
const val STATUS_DESTROYED = 4L
const val STATUS_IOERROR = 8L

/** status_flags.h REISER4_STATUS_MOUNT_*: what reiser4_status_query lets the mount do, and what disk_format40.c does with it. */
enum class Reiser4MountVerdict(val code: Int) {
    /** REISER4_STATUS_MOUNT_OK. */
    Ok(0),

    /** REISER4_STATUS_MOUNT_WARN: mounted with a notice, "mounting with errors". */
    Warn(1),

    /** REISER4_STATUS_MOUNT_RO: a notice, and the mount is forced read-only. */
    ReadOnly(2),

    /** REISER4_STATUS_MOUNT_UNKNOWN: a status the C has no name for. */
    Unknown(-1),
}

class Reiser4Status(val record: Series<Byte>) {
    val magic: Series<Byte> get() = record.field(0, STATUS_MAGIC.size)
    val status: Long get() = record.u64le(16)
    val extendedStatus: Long get() = record.u64le(24)
    val stacktrace: Series<Long> get() = STACK_ENTRIES j { k: Int -> record.u64le(32 + 8 * k) }

    /** texterror up to its first NUL: the message, empty when there is none. */
    val message: Series<Byte> get() {
        val text = record.field(TEXT_AT, TEXT_BYTES)
        var n = 0
        while (n < TEXT_BYTES && text[n] != 0.toByte()) n++
        return text.field(0, n)
    }

    /** reiser4_status_query: the verdict on [status], exact values, not flags. */
    val verdict: Reiser4MountVerdict get() = when (status) {
        STATUS_OK -> Reiser4MountVerdict.Ok
        STATUS_CORRUPTED -> Reiser4MountVerdict.Warn
        STATUS_DAMAGED, STATUS_DESTROYED, STATUS_IOERROR -> Reiser4MountVerdict.ReadOnly
        else -> Reiser4MountVerdict.Unknown
    }

    companion object {
        const val STACK_ENTRIES = 10
        const val TEXT_AT = 112
        const val TEXT_BYTES = 256
        const val BYTES = TEXT_AT + TEXT_BYTES

        /** The status block at the start of [block]: its magic, NUL included, must be "ReiSeR4StATusBl" (reiser4_status_init: -EINVAL, "Wrong magic in status block"). */
        fun parse(block: Series<Byte>): Reiser4Status {
            require(block.size >= BYTES) { "a status block is a magic at 0, status at 16, extended_status at 24, stacktrace at 32 (10 d64), texterror at $TEXT_AT (256 bytes), $BYTES bytes, not ${block.size}" }
            require(block.hasMagic(0, STATUS_MAGIC)) { "not a status block: wrong magic" }
            return Reiser4Status(block.field(0, BYTES))
        }
    }
}

/** The status block, read. */
suspend fun Reiser4Image.status(): Reiser4Status = Reiser4Status.parse(block(masterBlock + STATUS_AFTER_MASTER))
