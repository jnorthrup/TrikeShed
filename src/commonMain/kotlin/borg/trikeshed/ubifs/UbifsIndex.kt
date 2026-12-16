package borg.trikeshed.ubifs

import borg.trikeshed.lib.*

/*
 * The key and the index (key.h, tnc_misc.c).
 *
 * "Keys are 64-bits long. First 32-bits are inode number (parent inode number in case of direntry key). Next 3 bits are node type. The last 29
 * bits are 4KiB offset in case of inode node, and direntry hash in case of a direntry node." On flash the key is two __le32 words, 8 bytes in an
 * index branch (UBIFS_SK_LEN) and 16 in a node (UBIFS_MAX_KEY_LEN, the rest zero). keys_cmp compares the two words as unsigned numbers, the
 * inode number first, so a file's inode node sorts before its data nodes and those by block number.
 *
 *   struct ubifs_idx_node   0 ch (24)   24 child_cnt le16   26 level le16   28 branches[child_cnt]
 *   struct ubifs_branch     0 lnum le32   4 offs le32   8 len le32   12 key (UBIFS_SK_LEN)      20 bytes a branch on an unauthenticated volume
 *
 * The index is a B-tree: the branches of a level-0 node point at leaf nodes (ino, data, dent, xent), the branches of a higher one at index nodes
 * one level down, each branch's key the lowest key under it. The master node names the root.
 */

const val UBIFS_S_KEY_BLOCK_BITS = 29
const val UBIFS_S_KEY_BLOCK_MASK = 0x1FFFFFFFL

/** The key types, which are also the node types of the four keyed nodes. */
enum class UbifsKeyType(val key: Int) {
    UBIFS_INO_KEY(0),
    UBIFS_DATA_KEY(1),
    UBIFS_DENT_KEY(2),
    UBIFS_XENT_KEY(3),
    ;

    /** The node the key names: a key type's number is that node type's. */
    val node: UbifsNodeType get() = UbifsNodeType.of(key)!!

    companion object {
        fun of(key: Int): UbifsKeyType? = entries.firstOrNull { it.key == key }
    }
}

/** A simple key: [inum] is u32[0], [word] is u32[1], the block number or hash under the key type. */
data class UbifsKey(val inum: Inum, val word: Long) : Comparable<UbifsKey> {
    /** key_type: the top 3 bits of the second word; 4 to 7 are no key type. */
    val type: Int get() = (word ushr UBIFS_S_KEY_BLOCK_BITS).toInt()
    val kind: UbifsKeyType? get() = UbifsKeyType.of(type)

    /** key_block and key_hash: the low 29 bits. */
    val block: Long get() = word and UBIFS_S_KEY_BLOCK_MASK

    /** is_hash_key: a hashed key, which may collide. */
    val hashed: Boolean get() = kind == UbifsKeyType.UBIFS_DENT_KEY || kind == UbifsKeyType.UBIFS_XENT_KEY

    /** keys_cmp. */
    override fun compareTo(other: UbifsKey): Int = if (inum != other.inum) inum.compareTo(other.inum) else word.compareTo(other.word)

    companion object {
        /** ino_key_init. */
        fun ino(inum: Inum): UbifsKey = UbifsKey(inum, UbifsKeyType.UBIFS_INO_KEY.key.toLong() shl UBIFS_S_KEY_BLOCK_BITS)

        /** data_key_init: the 4 KiB block [block] of inode [inum]. */
        fun data(inum: Inum, block: Long): UbifsKey {
            require(block in 0..UBIFS_S_KEY_BLOCK_MASK) { "block $block does not fit the key's $UBIFS_S_KEY_BLOCK_BITS bits" }
            return UbifsKey(inum, block or (UbifsKeyType.UBIFS_DATA_KEY.key.toLong() shl UBIFS_S_KEY_BLOCK_BITS))
        }

        /** key_read: the two words at [at]. */
        fun read(bytes: Series<Byte>, at: Int): UbifsKey = UbifsKey(bytes.le32(at), bytes.le32(at + 4))
    }
}

/** One branch of an index node, zbranch's lnum, offs, len and key: where the node under [key] is. */
class UbifsBranch(val key: UbifsKey, val lnum: Lnum, val offs: Offs, val len: Int)

/** ubifs_search_zbranch's answer: [exact] when a branch holds the key, else the slot of the closest branch to its left, -1 when all are greater. */
class UbifsSlot(val exact: Boolean, val n: Int)

/** An index node: its [node] bytes, and its branches. */
class UbifsIdxNode(val node: UbifsNode) {
    val childCnt: Int get() = node.bytes.le16(24)
    val level: Int get() = node.bytes.le16(26)

    /** ubifs_idx_branch(i) and its key. */
    fun branch(i: Int): UbifsBranch {
        val at = UBIFS_IDX_NODE_SZ + (UBIFS_BRANCH_SZ + UBIFS_SK_LEN) * i
        return UbifsBranch(UbifsKey.read(node.bytes, at + UBIFS_BRANCH_SZ), node.bytes.le32int(at), node.bytes.le32int(at + 4), node.bytes.le32int(at + 8))
    }

    val branches: Series<UbifsBranch> get() = childCnt j { i: Int -> branch(i) }

    /** ubifs_search_zbranch: a binary search of the branches for [key]. */
    fun search(key: UbifsKey): UbifsSlot {
        var beg = 0
        var end = childCnt
        while (end > beg) {
            val mid = (beg + end) ushr 1
            val cmp = key.compareTo(branch(mid).key)
            if (cmp > 0) beg = mid + 1 else if (cmp < 0) end = mid else return UbifsSlot(true, mid)
        }
        return UbifsSlot(false, end - 1)
    }

    companion object {
        /**
         * read_znode: [node] as an index node of [sb]'s volume, refused when its child count or level is over what the superblock allows, when a
         * branch is outside the main area, has a key that is no key type, or (at level 0) a length its key type's node cannot have, or when
         * the keys are not in order. Stricter than the C in one place: the C reads child_cnt branches out of a buffer that may be longer than the
         * node, here a node too short to hold them is refused.
         */
        fun parse(node: UbifsNode, sb: UbifsSuperblock): UbifsIdxNode {
            val idx = UbifsIdxNode(node)
            val at = "LEB ${node.lnum}:${node.offs}"
            require(node.kind == UbifsNodeType.UBIFS_IDX_NODE) { "the node at $at is ${node.kind}, not UBIFS_IDX_NODE" }
            require(idx.childCnt <= sb.fanout && idx.level <= UBIFS_MAX_LEVELS) { "bad indexing node at $at: current fanout ${sb.fanout}, branch count ${idx.childCnt}, max levels $UBIFS_MAX_LEVELS, znode level ${idx.level}" }
            require(idxNodeSz(idx.childCnt) <= node.len) { "bad indexing node at $at: ${idx.childCnt} branches take ${idxNodeSz(idx.childCnt)} bytes, the node is ${node.len}: truncated" }
            for (i in 0 until idx.childCnt) {
                val br = idx.branch(i)
                require(br.lnum >= sb.mainFirst && br.lnum < sb.lebCnt && br.offs >= 0 && br.offs + br.len <= sb.lebSize && br.offs and 7 == 0) {
                    "bad branch $i of the indexing node at $at: LEB ${br.lnum}:${br.offs} length ${br.len} in a main area of LEBs ${sb.mainFirst} to ${sb.lebCnt - 1}"
                }
                val kind = br.key.kind ?: throw IllegalArgumentException("bad key type at slot $i of the indexing node at $at: ${br.key.type}")
                if (idx.level == 0) {
                    val range = sb.lengths(kind.node)
                    require(br.len in range) { "bad target node (type ${kind.key}) length (${br.len}) at slot $i of the indexing node at $at: have to be in range of ${range.first}-${range.last}" }
                }
            }
            for (i in 0 until idx.childCnt - 1) {
                val cmp = idx.branch(i).key.compareTo(idx.branch(i + 1).key)
                require(cmp <= 0) { "bad key order (keys $i and ${i + 1}) in the indexing node at $at" }
                require(cmp != 0 || idx.branch(i).key.hashed) { "keys $i and ${i + 1} are not hashed but equivalent in the indexing node at $at" }
            }
            return idx
        }
    }
}
