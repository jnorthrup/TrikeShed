package borg.trikeshed.ubifs

import borg.trikeshed.lib.*

/*
 * The LEB properties tree (lpt.c): where UBIFS keeps, for every LEB of the main area, how many bytes are free and how many dirty ("The LEB
 * properties tree is implemented as a wandering tree much like the TNC, and the LPT area has its own garbage collection"). A leaf, a pnode,
 * holds the properties of UBIFS_LPT_FANOUT = 4 consecutive LEBs; a nnode holds the 4 (lnum, offs) branches to the nodes under it; the master
 * node names the root nnode. The tree has lpt_hght levels of nnodes, the lowest of which point at pnodes.
 *
 * A node is a little-endian bit stream, the first bit the low bit of byte 0 (ubifs_unpack_bits), packed by the fields' bit widths:
 *
 *   crc16 (16 bits: crc16(-1) of every byte after these two)   type (4 bits: PNODE 0, NNODE 1, LTAB 2, LSAVE 3)   [pnum (pcnt_bits), big model only]
 *   pnode: 4 x { free>>3 (space_bits)  dirty>>3 (space_bits)  index flag (1 bit) }
 *   nnode: 4 x { lnum - lpt_first (lpt_lnum_bits; lpt_last + 1 means not written)  offs (lpt_offs_bits) }
 *
 * A branch with lnum 0 is a node that was never written: its LEBs are all empty (free = leb_size, dirty = 0), as read_pnode makes it.
 * Not ported: the lprops category (ubifs_categorize_lprops, the in-memory index of dirty/free/empty LEBs), the LTAB and the LSAVE table, and
 * the scan of the whole tree.
 */

const val UBIFS_LPT_FANOUT = 4
const val UBIFS_LPT_FANOUT_SHIFT = 2
const val UBIFS_LPT_CRC_BITS = 16
const val UBIFS_LPT_CRC_BYTES = 2
const val UBIFS_LPT_TYPE_BITS = 4

/** The LPT node types (UBIFS_LPT_*). */
enum class UbifsLptNode(val type: Int) {
    UBIFS_LPT_PNODE(0),
    UBIFS_LPT_NNODE(1),
    UBIFS_LPT_LTAB(2),
    UBIFS_LPT_LSAVE(3),
}

/** A position in the LPT or the log: LEB number and offset in it, a node's address. */
typealias LebPos = Twin<Int>

/** One LEB's properties: [free] and [dirty] bytes (multiples of 8), and whether the LEB holds index nodes (LPROPS_INDEX). */
class UbifsLprops(val free: Int, val dirty: Int, val index: Boolean) {
    /** The bytes left: a LEB of [lebSize] bytes less its free and dirty ones, as lprops.c counts them. */
    fun used(lebSize: Int): Int = lebSize - free - dirty
}

/** ubifs_unpack_bits: [nrbits] (1 to 32) bits of this buffer from bit [bitPos], the first bit of the buffer being the low bit of its byte 0. */
fun Series<Byte>.unpackBits(bitPos: Int, nrbits: Int): Long {
    var v = 0L
    for (k in 0 until nrbits) {
        val p = bitPos + k
        if ((u8(p ushr 3) ushr (p and 7)) and 1 != 0) v = v or (1L shl k)
    }
    return v
}

/** do_calc_lpt_geom: the LPT's bit widths, node sizes and height, from the superblock; [sb]'s big_lpt decides the model. */
class UbifsLptGeometry(val sb: UbifsSuperblock) {
    val lptHght: Int
    val pnodeCnt: Int
    val nnodeCnt: Int
    val spaceBits: Int = fls(sb.lebSize) - 3
    val lptLnumBits: Int = fls(sb.lptLebs)
    val lptOffsBits: Int = fls(sb.lebSize - 1)
    val lptSpcBits: Int = fls(sb.lebSize)
    val pcntBits: Int = fls(ceilDiv(sb.maxLebCnt, UBIFS_LPT_FANOUT) - 1)
    val lnumBits: Int = fls(sb.maxLebCnt - 1)
    val pnodeSz: Int
    val nnodeSz: Int
    val ltabSz: Int
    val lsaveSz: Int

    init {
        val maxPnodeCnt = ceilDiv(sb.mainLebs + sb.maxLebCnt - sb.lebCnt, UBIFS_LPT_FANOUT)
        var hght = 1
        var n = UBIFS_LPT_FANOUT
        while (n < maxPnodeCnt) {
            hght += 1
            n = n shl UBIFS_LPT_FANOUT_SHIFT
        }
        lptHght = hght
        pnodeCnt = ceilDiv(sb.mainLebs, UBIFS_LPT_FANOUT)
        var level = ceilDiv(pnodeCnt, UBIFS_LPT_FANOUT)
        var all = level
        for (i in 1 until hght) {
            level = ceilDiv(level, UBIFS_LPT_FANOUT)
            all += level
        }
        nnodeCnt = all
        val head = UBIFS_LPT_CRC_BITS + UBIFS_LPT_TYPE_BITS + (if (sb.bigLpt) pcntBits else 0)
        pnodeSz = (head + (spaceBits * 2 + 1) * UBIFS_LPT_FANOUT + 7) / 8
        nnodeSz = (head + (lptLnumBits + lptOffsBits) * UBIFS_LPT_FANOUT + 7) / 8
        ltabSz = (UBIFS_LPT_CRC_BITS + UBIFS_LPT_TYPE_BITS + sb.lptLebs * lptSpcBits * 2 + 7) / 8
        lsaveSz = (UBIFS_LPT_CRC_BITS + UBIFS_LPT_TYPE_BITS + lnumBits * sb.lsaveCnt + 7) / 8
    }

    /** check_lpt_crc and check_lpt_type: why the [len] bytes of [buf] are not an LPT node of [type], or null. */
    fun refusal(buf: Series<Byte>, len: Int, type: UbifsLptNode): String? {
        if (buf.size < len) return "an LPT $type is $len bytes, the buffer holds ${buf.size}: truncated"
        val crc = buf.unpackBits(0, UBIFS_LPT_CRC_BITS).toInt()
        val calc = buf.crc16(0xffff, UBIFS_LPT_CRC_BYTES, len - UBIFS_LPT_CRC_BYTES)
        if (crc != calc) return "invalid crc in LPT node: crc ${crc.toString(16)} calc ${calc.toString(16)}"
        val found = buf.unpackBits(UBIFS_LPT_CRC_BITS, UBIFS_LPT_TYPE_BITS).toInt()
        if (found != type.type) return "invalid type ($found) in LPT node type ${type.type}"
        return null
    }

    /**
     * unpack_pnode and validate_pnode: the 4 LEB properties of a pnode of [buf], at pnode number [pnum] (checked against the stored one in the
     * big model). Each free and dirty is a multiple of 8, free of the min. I/O unit, and a LEB holds no more than its size.
     */
    fun unpackPnode(buf: Series<Byte>, pnum: Int): Series<UbifsLprops> {
        refusal(buf, pnodeSz, UbifsLptNode.UBIFS_LPT_PNODE)?.let { throw IllegalArgumentException(it) }
        var pos = UBIFS_LPT_CRC_BITS + UBIFS_LPT_TYPE_BITS
        if (sb.bigLpt) {
            val num = buf.unpackBits(pos, pcntBits).toInt()
            require(num == pnum) { "pnode number $num is not the $pnum its place in the tree gives" }
            pos += pcntBits
        }
        val out = mutableListOf<UbifsLprops>() // four, built once and read: a Series from the end
        for (i in 0 until UBIFS_LPT_FANOUT) {
            val free = (buf.unpackBits(pos, spaceBits) shl 3).toInt()
            val dirty = (buf.unpackBits(pos + spaceBits, spaceBits) shl 3).toInt()
            val index = buf.unpackBits(pos + 2 * spaceBits, 1) != 0L
            pos += 2 * spaceBits + 1
            require(free >= 0 && free <= sb.lebSize && free % sb.minIoSize == 0 && free and 7 == 0 && dirty >= 0 && dirty <= sb.lebSize && dirty and 7 == 0 && dirty + free <= sb.lebSize) {
                "bad pnode $pnum: LEB property $i has free $free and dirty $dirty in a LEB of ${sb.lebSize} bytes (min. I/O unit ${sb.minIoSize})"
            }
            out += UbifsLprops(free, dirty, index)
        }
        return out.toSeries()
    }

    /** The properties of a pnode that was never written: every LEB empty. */
    fun emptyPnode(): Series<UbifsLprops> = UBIFS_LPT_FANOUT j { _: Int -> UbifsLprops(sb.lebSize, 0, false) }

    /**
     * unpack_nnode and validate_nnode: the 4 branches of an nnode of [buf] at [level] (lpt_hght at the root, one less each step down) and
     * number [num] (checked against the stored one in the big model). A branch's lnum is in the LPT area, or 0 for a node never written, with offs 0.
     */
    fun unpackNnode(buf: Series<Byte>, level: Int, num: Int): Series<LebPos> {
        refusal(buf, nnodeSz, UbifsLptNode.UBIFS_LPT_NNODE)?.let { throw IllegalArgumentException(it) }
        var pos = UBIFS_LPT_CRC_BITS + UBIFS_LPT_TYPE_BITS
        if (sb.bigLpt) {
            val stored = buf.unpackBits(pos, pcntBits).toInt()
            require(stored == num) { "nnode number $stored is not the $num its place in the tree gives" }
            pos += pcntBits
        }
        require(level >= 1) { "an nnode at level $level: the levels are 1 to $lptHght" }
        val maxOffs = if (level == 1) sb.lebSize - pnodeSz else sb.lebSize - nnodeSz
        val out = mutableListOf<LebPos>()
        for (i in 0 until UBIFS_LPT_FANOUT) {
            var lnum = buf.unpackBits(pos, lptLnumBits).toInt() + sb.lptFirst
            val offs = buf.unpackBits(pos + lptLnumBits, lptOffsBits).toInt()
            pos += lptLnumBits + lptOffsBits
            if (lnum == sb.lptLast + 1) lnum = 0
            if (lnum == 0) require(offs == 0) { "bad nnode branch $i: an unwritten branch has offs $offs, not 0" }
            else require(lnum >= sb.lptFirst && lnum <= sb.lptLast && offs >= 0 && offs <= maxOffs) {
                "bad nnode branch $i: LEB $lnum:$offs outside the LPT area ${sb.lptFirst}..${sb.lptLast}, offs up to $maxOffs"
            }
            out += lnum j offs
        }
        return out.toSeries()
    }

    /** calc_nnode_num_from_parent: the number of the child at [iip] of an nnode numbered [parentNum] at [parentLevel]. */
    fun childNum(parentNum: Int, parentLevel: Int, iip: Int): Int {
        val shft = (lptHght - parentLevel) * UBIFS_LPT_FANOUT_SHIFT
        return (parentNum xor (1 shl shft)) or ((UBIFS_LPT_FANOUT + iip) shl shft)
    }
}
