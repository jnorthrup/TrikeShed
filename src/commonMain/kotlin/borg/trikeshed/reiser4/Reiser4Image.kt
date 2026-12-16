package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.Volume

/*
 * The Volume glue: the reiser4 image as blocks of a borg.trikeshed.userspace.nio.Volume (BtrfsImageIo's
 * counterpart for reading). The master superblock sits at REISER4_MASTER_OFFSET (65536), the format40
 * superblock one block after it; both are read as bytes of the volume and handed to the parsers. A block read
 * is one ByteArray, and everything above it is a slice of that array.
 */

/** [size] bytes at byte offset [at] of this volume: whole blocks are read, the wanted run is cut out. */
suspend fun Volume.readBytes(at: Long, size: Int): ByteArray {
    require(at >= 0 && size >= 0 && at <= blockSize.toLong() * capacity - size) { "a read of $size bytes at $at is outside the volume" }
    val skip = (at % blockSize).toInt()
    val count = ((skip.toLong() + size + blockSize - 1) / blockSize).toInt()
    val buffer = read(at / blockSize, count)
    val all = ByteArray(count * blockSize)
    require(buffer.remaining() == all.size) { "short volume read: ${buffer.remaining()} of ${all.size} bytes" }
    buffer.get(all)
    return if (skip == 0 && size == all.size) all else all.copyOfRange(skip, skip + size)
}

/** [bytes] written at byte offset [at]: whole blocks of the volume only, the write is not split or padded. */
suspend fun Volume.writeBytes(at: Long, bytes: ByteArray) {
    require(at >= 0 && bytes.isNotEmpty() && at % blockSize == 0L && bytes.size % blockSize == 0 && at <= blockSize.toLong() * capacity - bytes.size) {
        "a write of ${bytes.size} bytes at $at is not whole blocks of the volume's $blockSize inside its $capacity blocks"
    }
    write(at / blockSize, ByteBuffer.wrap(bytes))
}

class Reiser4Image private constructor(val volume: Volume, val master: Reiser4MasterSuper, val format: Reiser4Format40Super) {
    val blockSize: Int get() = master.blockSize

    /** The master superblock's block (progs REISER4_MASTER_BLOCKNR): the fixed blocks follow it - format40 +1, the first bitmap block +2, the journal header +3 and footer +4. */
    val masterBlock: Long get() = REISER4_MASTER_OFFSET.toLong() / blockSize

    /** The format40 superblock's block: the one after the master's. */
    val formatBlock: Long get() = master.format40Offset / blockSize

    /** The width of a key in this image's nodes, by format40's large-keys flag. */
    val keyBytes: Int get() = if (format.largeKeys) Reiser4Key.LARGE_KEY_BYTES else Reiser4Key.KEY_BYTES

    /** Filesystem block [nr] as the bytes of the volume. */
    suspend fun block(nr: Long): Series<Byte> {
        require(nr >= 0 && nr < format.blockCount) { "block $nr is outside the filesystem's ${format.blockCount} blocks" }
        return volume.readBytes(nr * blockSize, blockSize).toSeries()
    }

    /** The node at block [nr], which must be at [level] and of the node plugin the format40 superblock names. */
    suspend fun node(nr: Long, level: Int): Reiser4Node {
        val node = Reiser4Node.parse(block(nr), keyBytes)
        require(node.kind.pluginId == format.nodePluginId) { "block $nr is a ${node.kind}, the superblock's node plugin is ${format.nodePluginId}" }
        require(node.level == level) { "block $nr is at level ${node.level}, its parent said $level" }
        return node
    }

    /**
     * Filesystem block [nr] written in place through the volume, then synced. One block, no journal and no ordering:
     * a crash between this and the rest of an edit leaves the tree as the write left it (see [Reiser4Transaction]).
     */
    suspend fun writeBlock(nr: Long, bytes: Series<Byte>) {
        require(nr >= 0 && nr < format.blockCount) { "block $nr is outside the filesystem's ${format.blockCount} blocks" }
        require(bytes.size == blockSize) { "block $nr is $blockSize bytes, not ${bytes.size}" }
        volume.writeBytes(nr * blockSize, bytes.toArray())
        volume.sync()
    }

    /** [node] written as block [nr]: of the node plugin the format40 superblock names and the image's key width. */
    suspend fun writeNode(nr: Long, node: Reiser4Node) {
        require(node.kind.pluginId == format.nodePluginId) { "a ${node.kind} is not the superblock's node plugin ${format.nodePluginId}" }
        require(node.keyBytes == keyBytes) { "the node's keys are ${node.keyBytes} bytes, the image's $keyBytes" }
        writeBlock(nr, node.bytes)
    }

    /** format40's block through [edit] and written back (through the volume, as [writeBlock]): the superblock a commit then stamps with its generation. */
    suspend fun editFormat(edit: ByteArray.() -> Unit) {
        writeBlock(formatBlock, block(formatBlock).toArray().also(edit).toSeries())
    }

    /** The root: format40's root block, at format40's tree height. */
    suspend fun root(): Reiser4Node = node(format.rootBlock, format.treeHeight)

    companion object {
        /**
         * The image on [volume]. With [replay] the journal is replayed first, as the kernel's mount does (reiser4_journal_replay, then the
         * superblock is read again): a log that cannot be replayed refuses the open, with the transactions before the one that cannot be taken already
         * replayed and flushed, as the kernel's mount leaves them, and nothing of that one written. Without it the volume is only read.
         */
        suspend fun open(volume: Volume, replay: Boolean = false): Reiser4Image {
            val image = read(volume)
            return if (replay && image.replay().size > 0) read(volume) else image
        }

        suspend fun read(volume: Volume): Reiser4Image {
            val master = Reiser4MasterSuper.parse(volume.readBytes(REISER4_MASTER_OFFSET.toLong(), Reiser4MasterSuper.BYTES).toSeries())
            val format = Reiser4Format40Super.parse(volume.readBytes(master.format40Offset, Reiser4Format40Super.BYTES).toSeries())
            val volumeBlocks = volume.blockSize.toLong() * volume.capacity / master.blockSize
            require(format.blockCount in 1..volumeBlocks) { "the filesystem claims ${format.blockCount} blocks, the volume holds $volumeBlocks" }
            require(format.treeHeight >= 1) { "tree height ${format.treeHeight}" }
            return Reiser4Image(volume, master, format)
        }
    }
}
