package borg.trikeshed.f2fs

import borg.trikeshed.lib.*
import borg.trikeshed.media.u32le
import borg.trikeshed.media.u64le

/*
 * struct f2fs_node (f2fs_fs.h, node.h): one block, a union of three layouts ending in the same footer, the
 * last sizeof(struct node_footer) = 24 bytes of the block.
 *
 *   inode:     struct f2fs_inode (i_addr[] data block pointers), then at blocksize - 24 - 20 the five node ids
 *              i_nid[]: direct(2), indirect(2), double_indirect(1)
 *   direct:    __le32 addr[(blocksize - 24) / 4] data block pointers
 *   indirect:  __le32 nid[(blocksize - 24) / 4] node ids
 */

const val NODE_FOOTER_BYTES = 24
const val DEF_NIDS_PER_INODE = 5
const val SIZE_OF_I_NID = 20
const val OFFSET_OF_END_OF_I_EXT = 360
const val DEFAULT_INLINE_XATTR_ADDRS = 50

/** f2fs_fs.h: the i_inline flag bits this reader acts on. */
const val F2FS_INLINE_XATTR = 0x01
const val F2FS_INLINE_DATA = 0x02
const val F2FS_INLINE_DENTRY = 0x04
const val F2FS_EXTRA_ATTR = 0x20

/** node.h: the footer's flag word carries cold, fsync and dentry marks in the low three bits and the node's offset in the file's node tree above them. */
const val OFFSET_BIT_SHIFT = 3

/** One node block, whichever of the three layouts it is. */
class F2fsNode(val block: Series<Byte>) {
    val footerAt: Int get() = block.size - NODE_FOOTER_BYTES

    /** struct node_footer: the node id, the owning inode, the flag word, the checkpoint version and the next node block. */
    val nid: Nid get() = block.u32le(footerAt)
    val ino: Nid get() = block.u32le(footerAt + 4)
    val flag: Long get() = block.u32le(footerAt + 8)
    val cpVer: Long get() = block.u64le(footerAt + 12)
    val nextBlkaddr: BlockAddr get() = block.u32le(footerAt + 20)

    /** IS_INODE: an inode's footer names itself. */
    val isInode: Boolean get() = nid == ino

    /** ofs_of_node: the node's offset in its file's node tree. */
    val offsetInTree: Int get() = (flag shr OFFSET_BIT_SHIFT).toInt()

    /** How many pointers a direct or indirect node holds: addr[] or nid[], DEF_ADDRS_PER_BLOCK. */
    val pointersPerBlock: Int get() = (block.size - NODE_FOOTER_BYTES) / 4

    /** Data block address [k] of a direct node. */
    fun addr(k: Int): BlockAddr {
        require(k in 0 until pointersPerBlock) { "address $k is outside a direct node's $pointersPerBlock addresses" }
        return block.u32le(k * 4)
    }

    /** Node id [k] of an indirect node; 0 is no node. */
    fun nidAt(k: Int): Nid {
        require(k in 0 until pointersPerBlock) { "node id $k is outside an indirect node's $pointersPerBlock ids" }
        return block.u32le(k * 4)
    }
}

/** struct f2fs_inode over a node block known to be an inode, read as [sb]'s features say. */
class F2fsInode(val node: F2fsNode, val sb: F2fsSuperblock) {
    val block: Series<Byte> get() = node.block

    val mode: Int get() = block.u16le(0)

    /** The F2FS_INLINE_* and F2FS_EXTRA_ATTR bits. */
    val inline: Int get() = block.u8(3)
    val links: Long get() = block.u32le(12)
    val size: Long get() = block.u64le(16)

    /** The file's size in blocks, node blocks included. */
    val blocks: Long get() = block.u64le(24)
    val xattrNid: Nid get() = block.u32le(76)
    val flags: Long get() = block.u32le(80)
    val pino: Nid get() = block.u32le(84)
    val nameLen: Long get() = block.u32le(88)

    /** i_name, the 255 bytes the record holds; [nameLen] of them are the name. */
    val name: Series<Byte> get() = block.field(92, 255)

    /** get_extra_isize: the bytes of the extra attribute area, which follows the old attributes at [OFFSET_OF_END_OF_I_EXT]. */
    val extraIsize: Int get() = if (inline and F2FS_EXTRA_ATTR != 0) block.u16le(OFFSET_OF_END_OF_I_EXT) else 0

    /** get_inline_xattr_addrs: how many of the inode's address words are the inline xattr (inode.c do_read_inode). */
    val inlineXattrSize: Int
        get() = when {
            sb.hasFeature(F2FS_FEATURE_FLEXIBLE_INLINE_XATTR) -> block.u16le(OFFSET_OF_END_OF_I_EXT + 2)
            inline and (F2FS_INLINE_XATTR or F2FS_INLINE_DENTRY) != 0 -> DEFAULT_INLINE_XATTR_ADDRS
            else -> 0
        }

    /** DEF_ADDRS_PER_INODE: the address words an inode of this block size has before the extra attributes and the inline xattr take theirs. */
    val defAddrsPerInode: Int get() = (block.size - OFFSET_OF_END_OF_I_EXT - SIZE_OF_I_NID - NODE_FOOTER_BYTES) / 4

    /** addrs_per_page(inode, true): the data block pointers the inode itself holds. */
    val addrsPerInode: Int get() = defAddrsPerInode - extraIsize / 4 - inlineXattrSize

    /** Data block address [k] of the inode, from i_addr: after the extra attributes. */
    fun addr(k: Int): BlockAddr {
        require(k in 0 until addrsPerInode) { "address $k is outside the inode's $addrsPerInode addresses" }
        return block.u32le(OFFSET_OF_END_OF_I_EXT + extraIsize + 4 * k)
    }

    /** F2FS_INODE_NIDS: node id [k] of i_nid, at the end of the block before the footer; 0 is no node. */
    fun nidAt(k: Int): Nid {
        require(k in 0 until DEF_NIDS_PER_INODE) { "i_nid $k is outside the inode's $DEF_NIDS_PER_INODE ids" }
        return block.u32le(block.size - NODE_FOOTER_BYTES - SIZE_OF_I_NID + 4 * k)
    }

    companion object {
        /** An inode node: refused when the footer does not name itself (f2fs_sanity_check_node_footer, NODE_TYPE_INODE). */
        fun of(node: F2fsNode, sb: F2fsSuperblock): F2fsInode {
            require(node.isInode) { "node ${node.nid} is not an inode: its footer names inode ${node.ino}" }
            return F2fsInode(node, sb)
        }
    }
}
