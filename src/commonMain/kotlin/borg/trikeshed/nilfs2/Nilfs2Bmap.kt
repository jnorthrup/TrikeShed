package borg.trikeshed.nilfs2

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le

/*
 * struct nilfs_inode (nilfs2_ondisk.h) carries the file's block map in i_bmap, 56 bytes at offset 56. Its first byte
 * says which map it is (bmap.c nilfs_bmap_read): NILFS_BMAP_LARGE set is a B-tree whose root node is the 56 bytes
 * (btree.c), clear is the direct map (direct.c): a nilfs_direct_node header word then NILFS_DIRECT_NBLOCKS pointers.
 * A pointer of 0 is NILFS_BMAP_INVALID_PTR: a hole. Every file's pointers but the DAT's own are virtual block
 * numbers (NILFS_BMAP_USE_VBN) which the DAT translates; the DAT's are physical.
 */

/** NILFS_INODE_BMAP_SIZE words of i_bmap: NILFS_BMAP_SIZE bytes. */
const val NILFS_BMAP_SIZE = 56
const val NILFS_BMAP_LARGE = 0x01
const val NILFS_BMAP_INVALID_PTR = 0L

/** NILFS_DIRECT_NBLOCKS: the pointers a direct map holds after its 8-byte header. */
const val NILFS_DIRECT_NBLOCKS = NILFS_BMAP_SIZE / 8 - 1

const val NILFS_BTREE_NODE_ROOT = 0x01
const val NILFS_BTREE_LEVEL_DATA = 0
const val NILFS_BTREE_LEVEL_NODE_MIN = 1

/** NILFS_BTREE_LEVEL_MAX: a node's level is below this. */
const val NILFS_BTREE_LEVEL_MAX = 14

/** sizeof(struct nilfs_btree_node): flags, level, nchildren, pad. */
const val NILFS_BTREE_NODE_HEADER_BYTES = 8

/** NILFS_BTREE_NODE_EXTRA_PAD_SIZE: a block node's keys start this far past its header; the root's do not. */
const val NILFS_BTREE_NODE_EXTRA_PAD_BYTES = 8

/** NILFS_BTREE_ROOT_NCHILDREN_MAX: (NILFS_BMAP_SIZE - header) / (key + ptr). */
const val NILFS_BTREE_ROOT_NCHILDREN_MAX = (NILFS_BMAP_SIZE - NILFS_BTREE_NODE_HEADER_BYTES) / 16

/** NILFS_BTREE_NODE_NCHILDREN_MAX(nodesize). */
fun nilfsBtreeNodeNchildrenMax(nodeSize: Int): Int = (nodeSize - NILFS_BTREE_NODE_HEADER_BYTES - NILFS_BTREE_NODE_EXTRA_PAD_BYTES) / 16

/** struct nilfs_inode: 128 bytes, a slice of the block (or checkpoint, or super root) that holds it. */
class NilfsInode(val bytes: Series<Byte>) {
    val blocks: Long get() = bytes.u64le(0)
    val size: Long get() = bytes.u64le(8)
    val ctime: Long get() = bytes.u64le(16)
    val mtime: Long get() = bytes.u64le(24)
    val uid: Long get() = bytes.u32le(40)
    val gid: Long get() = bytes.u32le(44)
    val mode: Int get() = bytes.u16le(48)
    val linksCount: Int get() = bytes.u16le(50)
    val flags: Long get() = bytes.u32le(52)

    /** i_bmap: the root of the file's block map. */
    val bmap: Series<Byte> get() = bytes.field(56, NILFS_BMAP_SIZE)
    val xattr: Long get() = bytes.u64le(112)
    val generation: Long get() = bytes.u32le(120)

    companion object {
        fun parse(bytes: Series<Byte>): NilfsInode {
            require(bytes.size >= NILFS_MIN_INODE_SIZE) { "a nilfs2 inode is at least $NILFS_MIN_INODE_SIZE bytes, not ${bytes.size}" }
            return NilfsInode(bytes)
        }
    }
}

/** One node of the B-tree: the 56 bytes of the root, or a block. [ncmax] is the capacity its keys and pointers are laid out for. */
class NilfsBtreeNode(val bytes: Series<Byte>, val ncmax: Int) {
    val flags: Int get() = bytes.u8(0)
    val level: Int get() = bytes.u8(1)
    val nchildren: Int get() = bytes.u16le(2)
    val root: Boolean get() = flags and NILFS_BTREE_NODE_ROOT != 0

    /** Where the key array starts (nilfs_btree_node_dkeys): the root's right after the header, a block's after the extra pad. */
    val keysAt: Int get() = NILFS_BTREE_NODE_HEADER_BYTES + if (root) 0 else NILFS_BTREE_NODE_EXTRA_PAD_BYTES

    fun key(index: Int): Long = bytes.u64le(keysAt + 8 * index)

    /** nilfs_btree_node_get_ptr: the pointer array follows the [ncmax] keys. */
    fun ptr(index: Int): Long = bytes.u64le(keysAt + 8 * (ncmax + index))

    /**
     * nilfs_btree_node_lookup: a binary search for [key] over the [nchildren] keys. The result is whether the key was found
     * and the child index: on a miss, the child that would hold it (an internal node) or the slot it would take (level 1).
     */
    fun lookup(key: Long): Join<Boolean, Int> {
        var low = 0
        var high = nchildren - 1
        var index = 0
        var s = 0
        while (low <= high) {
            index = (low + high) / 2
            val nkey = key(index)
            if (nkey == key) {
                s = 0
                break
            } else if (nkey.toULong() < key.toULong()) {
                low = index + 1
                s = -1
            } else {
                high = index - 1
                s = 1
            }
        }
        if (s != 0) {
            if (level > NILFS_BTREE_LEVEL_NODE_MIN) {
                if (s > 0 && index > 0) index--
            } else if (s < 0) index++
        }
        return (s == 0) j index
    }

    companion object {
        /** The root in [bytes] (an inode's i_bmap), refused as nilfs_btree_root_broken refuses it. */
        fun root(bytes: Series<Byte>): NilfsBtreeNode {
            require(bytes.size >= NILFS_BMAP_SIZE) { "a nilfs2 bmap root is $NILFS_BMAP_SIZE bytes, not ${bytes.size}" }
            val node = NilfsBtreeNode(bytes, NILFS_BTREE_ROOT_NCHILDREN_MAX)
            require(node.level >= NILFS_BTREE_LEVEL_NODE_MIN && node.level < NILFS_BTREE_LEVEL_MAX) { "bad btree root: level ${node.level}" }
            require(node.nchildren <= NILFS_BTREE_ROOT_NCHILDREN_MAX) { "bad btree root: ${node.nchildren} children, at most $NILFS_BTREE_ROOT_NCHILDREN_MAX" }
            require(node.nchildren > 0 || node.level == NILFS_BTREE_LEVEL_NODE_MIN) { "bad btree root: level ${node.level} with no children" }
            return node
        }

        /**
         * The node in block [bytes], refused as nilfs_btree_node_broken and nilfs_btree_bad_node refuse it: [level] is the level
         * its parent said, the node is not a root, holds one to the block's maximum of children, and its keys ascend.
         */
        fun block(bytes: Series<Byte>, level: Int): NilfsBtreeNode {
            val node = NilfsBtreeNode(bytes, nilfsBtreeNodeNchildrenMax(bytes.size))
            require(node.level >= NILFS_BTREE_LEVEL_NODE_MIN && node.level < NILFS_BTREE_LEVEL_MAX) { "bad btree node: level ${node.level}" }
            require(!node.root) { "bad btree node: flags 0x${node.flags.toString(16)} mark a root" }
            require(node.nchildren > 0 && node.nchildren <= node.ncmax) { "bad btree node: ${node.nchildren} children, one to ${node.ncmax}" }
            for (i in 1 until node.nchildren) {
                require(node.key(i - 1).toULong() < node.key(i).toULong()) { "bad btree node: unsorted keys at index ${i - 1} (${node.key(i - 1)}) and $i (${node.key(i)})" }
            }
            require(node.level == level) { "btree level mismatch: the node is at level ${node.level}, its parent said $level" }
            return node
        }
    }
}

/**
 * A file's block map: its [root] (the inode's i_bmap) and [fetch], which turns a pointer into the block it names - a DAT's
 * pointer is already physical, every other file's goes through the DAT first. A B-tree block node's capacity comes from the block's size.
 */
class NilfsBmap(val root: Series<Byte>, val fetch: suspend (Long) -> Series<Byte>) {
    val large: Boolean get() = root.u8(0) and NILFS_BMAP_LARGE != 0

    fun directPtr(key: Long): Long = root.u64le(NILFS_BTREE_NODE_HEADER_BYTES + 8 * key.toInt())

    /**
     * nilfs_bmap_lookup: the pointer for data block [key] (a block offset in the file), or null where the file has a hole. A direct
     * map answers keys 0 until NILFS_DIRECT_NBLOCKS; a B-tree is walked from its root to level 1 as nilfs_btree_do_lookup does.
     */
    suspend fun lookup(key: Long): Long? {
        if (!large) {
            if (key < 0 || key >= NILFS_DIRECT_NBLOCKS) return null
            return directPtr(key).takeIf { it != NILFS_BMAP_INVALID_PTR }
        }
        var node = NilfsBtreeNode.root(root)
        var level = node.level
        if (node.nchildren <= 0) return null
        var (found, index) = node.lookup(key)
        var ptr = if (index < node.ncmax) node.ptr(index) else NILFS_BMAP_INVALID_PTR
        while (--level >= NILFS_BTREE_LEVEL_NODE_MIN) {
            node = NilfsBtreeNode.block(fetch(ptr), level)
            if (!found) {
                val hit = node.lookup(key)
                found = hit.a
                index = hit.b
            } else index = 0
            ptr = if (index < node.ncmax) node.ptr(index) else NILFS_BMAP_INVALID_PTR
        }
        return if (found) ptr else null
    }

    /** Every (key, pointer) of the data level in key order: the direct map's mapped slots, or the B-tree's level-1 nodes walked left to right. */
    suspend fun entries(): Series<Join<Long, Long>> {
        val out = mutableListOf<Join<Long, Long>>()
        if (!large) {
            for (key in 0 until NILFS_DIRECT_NBLOCKS) {
                val ptr = directPtr(key.toLong())
                if (ptr != NILFS_BMAP_INVALID_PTR) out += key.toLong() j ptr
            }
        } else collect(NilfsBtreeNode.root(root), out)
        return out.toSeries()
    }

    suspend fun collect(node: NilfsBtreeNode, out: MutableList<Join<Long, Long>>) {
        for (i in 0 until node.nchildren) {
            if (node.level == NILFS_BTREE_LEVEL_NODE_MIN) out += node.key(i) j node.ptr(i)
            else collect(NilfsBtreeNode.block(fetch(node.ptr(i)), node.level - 1), out)
        }
    }
}
