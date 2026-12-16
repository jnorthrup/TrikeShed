package borg.trikeshed.ubifs

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.Volume

/*
 * The read path from an inode number to its data, over a Volume holding the UBI volume's LEBs end to end (LEB n at byte n * leb_size).
 *
 *   struct ubifs_ino_node, 160 bytes then data_len bytes   24 key[16]   40 creat_sqnum le64   48 size le64   56 atime_sec   64 ctime_sec   72 mtime_sec
 *     80 atime_nsec le32   84 ctime_nsec   88 mtime_nsec   92 nlink   96 uid   100 gid   104 mode   108 flags   112 data_len   116 xattr_cnt
 *    120 xattr_size   124 padding1[4]   128 xattr_names   132 compr_type le16   134 padding2[26]   160 data[]
 *   struct ubifs_data_node, 48 bytes then the data   24 key[16]   40 size le32 (uncompressed)   44 compr_type le16   46 compr_size le16 (only when encrypted)   48 data[]
 *
 * A file's inode node has key (inum, INO); its data nodes (inum, DATA, block), one per 4 KiB block, a block with no node being a hole of zeros (file.c
 * read_block). A data node holds at most UBIFS_BLOCK_SIZE bytes uncompressed; `size` says how many, and the node's data is that many bytes (UBIFS_COMPR_NONE)
 * or a compressed run that expands to them.
 *
 * Not ported: the compressors (LZO, zlib, zstd: a data node under one is TODO), encryption (an encrypted inode is refused), the directory entries (a name
 * to an inode number is a DENT key, hashed with key_r5_hash, whose collisions ubifs_tnc_lookup_nm settles by name), extended attributes, the replay of the
 * journal's buds over the committed index.
 */

const val UBIFS_COMPR_FL = 0x01L
const val UBIFS_XATTR_FL = 0x20L
const val UBIFS_CRYPT_FL = 0x40L

/** S_IFMT and S_IFREG: the file type bits of an inode's mode. */
const val S_IFMT = 0xF000L
const val S_IFREG = 0x8000L

/** key_max_inode_size: the 29 bits of block number of 4 KiB blocks. */
const val UBIFS_MAX_INODE_SIZE = (1L shl UBIFS_S_KEY_BLOCK_BITS) * UBIFS_BLOCK_SIZE

/** An inode node: the fields of ubifs_iget's `ino`. */
class UbifsIno(val node: UbifsNode) {
    val key: UbifsKey get() = UbifsKey.read(node.bytes, UBIFS_CH_SZ)
    val creatSqnum: Sqnum get() = node.bytes.le64(40)
    val size: Long get() = node.bytes.le64(48)
    val atimeSec: Long get() = node.bytes.le64(56)
    val ctimeSec: Long get() = node.bytes.le64(64)
    val mtimeSec: Long get() = node.bytes.le64(72)
    val nlink: Long get() = node.bytes.le32(92)
    val uid: Long get() = node.bytes.le32(96)
    val gid: Long get() = node.bytes.le32(100)
    val mode: Long get() = node.bytes.le32(104)
    val flags: Long get() = node.bytes.le32(108)
    val dataLen: Int get() = node.bytes.le32int(112)
    val comprType: Int get() = node.bytes.le16(132)

    /** The data attached to the inode: [dataLen] bytes after the 160-byte node, a slice. */
    val data: Series<Byte> get() = node.bytes[UBIFS_INO_NODE_SZ until UBIFS_INO_NODE_SZ + dataLen]

    val regular: Boolean get() = mode and S_IFMT == S_IFREG
    val xattr: Boolean get() = flags and UBIFS_XATTR_FL != 0L
    val encrypted: Boolean get() = flags and UBIFS_CRYPT_FL != 0L

    companion object {
        /**
         * validate_inode and ubifs_iget's data_len rule for a regular file: the size within what a key can address, a known compression type, an
         * attached data length within UBIFS_MAX_INO_DATA, and none on a regular file that is not an extended attribute. Stricter than the C
         * in one place: data_len bytes after the node must lie inside it.
         */
        fun parse(node: UbifsNode, inum: Inum): UbifsIno {
            require(node.kind == UbifsNodeType.UBIFS_INO_NODE) { "the node at LEB ${node.lnum}:${node.offs} is ${node.kind}, not UBIFS_INO_NODE" }
            val ino = UbifsIno(node)
            val at = "inode $inum at LEB ${node.lnum}:${node.offs}"
            require(ino.key == UbifsKey.ino(inum)) { "bad key in $at: ${ino.key}" }
            require(ino.size >= 0 && ino.size <= UBIFS_MAX_INODE_SIZE) { "bad $at: inode is too large (${ino.size})" }
            require(ino.comprType < UbifsCompr.entries.size) { "bad $at: unknown compression type ${ino.comprType}" }
            require(ino.dataLen >= 0 && ino.dataLen <= UBIFS_MAX_INO_DATA) { "bad $at: data_len ${ino.dataLen}" }
            require(UBIFS_INO_NODE_SZ + ino.dataLen <= node.len) { "bad $at: data_len ${ino.dataLen} runs past the node's ${node.len} bytes" }
            require(!ino.regular || ino.xattr || ino.dataLen == 0) { "bad $at: a regular file with data_len ${ino.dataLen}" }
            return ino
        }
    }
}

/** A data node: block [key].block of inode [key].inum, [size] bytes once expanded. */
class UbifsDataNode(val node: UbifsNode) {
    val key: UbifsKey get() = UbifsKey.read(node.bytes, UBIFS_CH_SZ)
    val size: Int get() = node.bytes.le32int(40)
    val comprType: Int get() = node.bytes.le16(44)
    val comprSize: Int get() = node.bytes.le16(46)

    /** The data as stored: the node's bytes after its 48-byte header, a slice. */
    val data: Series<Byte> get() = node.bytes[UBIFS_DATA_NODE_SZ until node.len]

    /**
     * read_block's checks and ubifs_decompress's: [size] in 1 to UBIFS_BLOCK_SIZE, a known compression type, and the block's bytes. Under UBIFS_COMPR_NONE
     * they are [data] itself, a slice of the node, and must be [size] of them; a compressor's output is not carried by this port.
     */
    fun bytes(): Series<Byte> {
        val at = "block ${key.block} of inode ${key.inum} at LEB ${node.lnum}:${node.offs}"
        require(size > 0 && size <= UBIFS_BLOCK_SIZE) { "bad data node ($at): size $size" }
        val compr = UbifsCompr.of(comprType) ?: throw IllegalArgumentException("bad data node ($at): invalid compression type $comprType")
        if (compr != UbifsCompr.UBIFS_COMPR_NONE) TODO("$compr data is decompressed by its registered compressor, not ported: $at")
        require(data.size == size) { "bad data node ($at): ${data.size} bytes of data, size $size" }
        return data
    }
}

/** An opened UBIFS volume: the [volume] it reads, its [sb] and [master] nodes, and the [lpt] geometry the superblock gives. */
class UbifsImage(val volume: Volume, val sb: UbifsSuperblock, val lpt: UbifsLptGeometry, val master: UbifsMaster) {
    /** The LEB [lnum]: [UbifsSuperblock.lebSize] bytes. */
    suspend fun leb(lnum: Lnum): Series<Byte> {
        require(lnum >= 0 && lnum < sb.lebCnt) { "LEB $lnum is not one of the ${sb.lebCnt} LEBs of the volume" }
        return volume.readBytes(lnum.toLong() * sb.lebSize, sb.lebSize).toSeries()
    }

    /** [len] bytes at [offs] of LEB [lnum], as a view indexed by LEB offset: the node readers see the LEB they would have read whole. */
    suspend fun window(lnum: Lnum, offs: Offs, len: Int): Series<Byte> {
        require(lnum >= 0 && lnum < sb.lebCnt && offs >= 0 && len >= 0 && offs + len <= sb.lebSize) { "a read of $len bytes at LEB $lnum:$offs is outside the volume" }
        val bytes = volume.readBytes(lnum.toLong() * sb.lebSize + offs, len)
        return (offs + len) j { i: Int -> bytes[i - offs] }
    }

    /** The log's journal: commit start, bud references and log head (ubifs_replay_journal's log pass). */
    suspend fun journal(): UbifsJournal = master.journal { leb(it) }

    /** read_znode: the index node of [len] bytes at LEB [lnum]:[offs]. */
    suspend fun idxNode(lnum: Lnum, offs: Offs, len: Int): UbifsIdxNode =
        UbifsIdxNode.parse(UbifsNode.read(window(lnum, offs, len), lnum, offs, len, sb.lebSize, UbifsNodeType.UBIFS_IDX_NODE) { sb.lengths(it) }, sb)

    /**
     * ubifs_lookup_level0 for a key that is not hashed: from the master's root down one branch per level, the branch whose key is the greatest at or
     * below [key], to the level-0 branch that holds [key], or null when none does. A level must be one under its parent's, which the C asserts and which ends
     * a walk over a loop. A directory entry or extended attribute key is hashed and can collide: ubifs_tnc_lookup_nm settles it by name, not ported.
     */
    suspend fun lookup(key: UbifsKey): UbifsBranch? {
        require(key.kind != null && !key.hashed) { "key $key is a hashed or invalid key: the lookup by name (ubifs_tnc_lookup_nm) is not ported" }
        var lnum = master.rootLnum
        var offs = master.rootOffs
        var len = master.rootLen
        var level = UBIFS_MAX_LEVELS + 1
        while (true) {
            val idx = idxNode(lnum, offs, len)
            require(idx.childCnt >= 1) { "the indexing node at LEB $lnum:$offs has no branches" }
            require(idx.level < level) { "the indexing node at LEB $lnum:$offs is level ${idx.level}, not under its parent's level $level" }
            val slot = idx.search(key)
            if (idx.level == 0) return if (slot.exact) idx.branch(slot.n) else null
            val br = idx.branch(if (slot.n < 0) 0 else slot.n)
            lnum = br.lnum
            offs = br.offs
            len = br.len
            level = idx.level
        }
    }

    /** ubifs_tnc_read_node: the leaf node [br] points at, of the type its key's, and with that key. */
    suspend fun node(br: UbifsBranch): UbifsNode {
        val type = requireNotNull(br.key.kind) { "key ${br.key} is no key type" }.node
        val node = UbifsNode.read(window(br.lnum, br.offs, br.len), br.lnum, br.offs, br.len, sb.lebSize, type) { sb.lengths(it) }
        val found = UbifsKey.read(node.bytes, UBIFS_CH_SZ)
        require(found == br.key) { "bad key in node at LEB ${br.lnum}:${br.offs}: looked for ${br.key}, found $found" }
        return node
    }

    /** The inode node of [inum], or null when the index has none. */
    suspend fun inode(inum: Inum): UbifsIno? = lookup(UbifsKey.ino(inum))?.let { UbifsIno.parse(node(it), inum) }

    /** The data node of block [block] of inode [inum], or null: a hole. */
    suspend fun dataNode(inum: Inum, block: Long): UbifsDataNode? = lookup(UbifsKey.data(inum, block))?.let { UbifsDataNode(node(it)) }

    /**
     * The blocks of regular file [inum], one per 4 KiB of its size: each its data node's bytes (a slice of the node, UBIFS_COMPR_NONE) and zeros to the end
     * of the block, as read_block zeroes the rest of a short block; a block with no node is a run of zeros. Each is as long as the file has left to it, the last
     * cut at the file's size. Refused: no such inode, not a regular file, an encrypted one.
     */
    suspend fun blocks(inum: Inum): Series<Series<Byte>> {
        val ino = requireNotNull(inode(inum)) { "no inode node of inode $inum in the index" }
        require(ino.regular) { "inode $inum is not a regular file: mode 0x${ino.mode.toString(16)}" }
        require(!ino.encrypted) { "inode $inum is encrypted: its data nodes hold ciphertext" }
        val beyond = (ino.size + UBIFS_BLOCK_SIZE - 1) / UBIFS_BLOCK_SIZE
        val out = SeriesBuffer<Series<Byte>>()
        for (block in 0 until beyond) {
            val left = minOf(UBIFS_BLOCK_SIZE.toLong(), ino.size - block * UBIFS_BLOCK_SIZE).toInt()
            val data = dataNode(inum, block)
            if (data == null) out.append(left j { _: Int -> 0.toByte() })
            else out.append(data.bytes().let { b -> if (b.size == left) b else left j { i: Int -> if (i < b.size) b[i] else 0.toByte() } })
        }
        return out.drain()
    }

    /**
     * ubifs_pnode_lookup and ubifs_lpt_lookup: the properties of main-area LEB [lnum], walked down the LPT from the master's root nnode. A branch that
     * was never written is a run of empty LEBs.
     */
    suspend fun lprops(lnum: Lnum): UbifsLprops {
        require(lnum >= sb.mainFirst && lnum < sb.lebCnt) { "LEB $lnum is not in the main area ${sb.mainFirst}..${sb.lebCnt - 1}" }
        val i = lnum - sb.mainFirst
        val pnum = i ushr UBIFS_LPT_FANOUT_SHIFT
        val path = pnum shl UBIFS_LPT_FANOUT_SHIFT
        var level = lpt.lptHght
        var num = 1
        var branches = nnode(master.lptLnum, master.lptOffs, level, num)
        var shft = lpt.lptHght * UBIFS_LPT_FANOUT_SHIFT
        for (h in 1 until lpt.lptHght) {
            val iip = (path ushr shft) and (UBIFS_LPT_FANOUT - 1)
            shft -= UBIFS_LPT_FANOUT_SHIFT
            val child = branches[iip]
            val childNum = lpt.childNum(num, level, iip)
            level -= 1
            branches = nnode(child.a, child.b, level, childNum)
            num = childNum
        }
        val leaf = branches[(path ushr shft) and (UBIFS_LPT_FANOUT - 1)]
        val props = if (leaf.a == 0) lpt.emptyPnode() else lpt.unpackPnode(pieces(leaf.a, leaf.b, lpt.pnodeSz), pnum)
        return props[i and (UBIFS_LPT_FANOUT - 1)]
    }

    /** The 4 branches of the nnode at [lnum]:[offs]: read_nnode's, or empty ones when [lnum] is 0 (never written). */
    suspend fun nnode(lnum: Lnum, offs: Offs, level: Int, num: Int): Series<LebPos> =
        if (lnum == 0) UBIFS_LPT_FANOUT j { _: Int -> 0 j 0 } else lpt.unpackNnode(pieces(lnum, offs, lpt.nnodeSz), level, num)

    /** [len] bytes at LEB [lnum]:[offs] from byte 0 of a buffer: an LPT node, which is bit-packed from its first byte. */
    suspend fun pieces(lnum: Lnum, offs: Offs, len: Int): Series<Byte> {
        require(lnum >= 0 && lnum < sb.lebCnt && offs >= 0 && offs + len <= sb.lebSize) { "an LPT node of $len bytes at LEB $lnum:$offs is outside the volume" }
        return volume.readBytes(lnum.toLong() * sb.lebSize + offs, len).toSeries()
    }

    companion object {
        /**
         * Open the UBIFS volume on [volume]: LEB n of it is the [lebSize] bytes at n * lebSize (UBI's usable_leb_size), LEB 0 the superblock, LEBs 1 and 2 the
         * master area. Refused with the reason of whichever of ubifs_read_superblock, scan_for_master and validate_master refuses first.
         */
        suspend fun open(volume: Volume, lebSize: Int): UbifsImage {
            val volumeLebs = (volume.blockSize.toLong() * volume.capacity / lebSize).toInt()
            val sb = UbifsSuperblock.parse(volume.readBytes(0, lebSize).toSeries(), lebSize, volumeLebs)
            val lpt = UbifsLptGeometry(sb)
            fun lebAt(lnum: Lnum) = lnum.toLong() * lebSize
            val master = UbifsMaster.read(
                volume.readBytes(lebAt(UBIFS_MST_LNUM), lebSize).toSeries(),
                volume.readBytes(lebAt(UBIFS_MST_LNUM + 1), lebSize).toSeries(),
                sb, lpt,
            )
            return UbifsImage(volume, sb, lpt, master)
        }
    }
}
