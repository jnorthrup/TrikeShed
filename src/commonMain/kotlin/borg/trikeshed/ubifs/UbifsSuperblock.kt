package borg.trikeshed.ubifs

import borg.trikeshed.lib.*

/*
 * struct ubifs_sb_node (ubifs-media.h), 4096 bytes, at offset 0 of LEB 0 (UBIFS_SB_LNUM). All little-endian.
 *
 *    0 ch (24)   24 padding[2]   26 key_hash u8   27 key_fmt u8   28 flags le32   32 min_io_size   36 leb_size   40 leb_cnt
 *   44 max_leb_cnt   48 max_bud_bytes le64   56 log_lebs   60 lpt_lebs   64 orph_lebs   68 jhead_cnt   72 fanout   76 lsave_cnt
 *   80 fmt_version   84 default_compr le16   86 padding1[2]   88 rp_uid   92 rp_gid   96 rp_size le64   104 time_gran
 *  108 uuid[16]   124 ro_compat_version   128 hmac[64]   192 hmac_wkm[64]   256 hash_algo le16   258 hash_mst[64]   322 padding2[3774]
 *
 * sb.c's ubifs_read_superblock reads it with ubifs_read_node (type, length 4096, crc), refuses a format version it cannot read, an unknown
 * key format, an unknown flag and an authenticated volume (no key is given here), derives the area boundaries, and validate_sb checks the
 * geometry; each refusal below carries the C's error number where the C has one. The device values the C compares the node's to come from the
 * caller or, for min_io_size, from the node itself, so that one comparison ("min. I/O unit mismatch") is not made: UBI's min I/O is not on
 * a Volume. Not applied: the in-memory auto-resize of leb_cnt to the volume's size (mount-time bookkeeping, nothing on flash changes).
 */

const val UBIFS_FORMAT_VERSION = 5
const val UBIFS_RO_COMPAT_VERSION = 0

/** UBIFS_MIN_LEB_SZ: "Minimum logical eraseblock size in bytes". */
const val UBIFS_MIN_LEB_SZ = 15 * 1024

/** The area layout: one superblock LEB, two master LEBs, then the log. */
const val UBIFS_SB_LEBS = 1
const val UBIFS_MST_LEBS = 2
const val UBIFS_SB_LNUM = 0
const val UBIFS_MST_LNUM = UBIFS_SB_LNUM + UBIFS_SB_LEBS
const val UBIFS_LOG_LNUM = UBIFS_MST_LNUM + UBIFS_MST_LEBS

/** The minimums validate_sb holds each area to. */
const val UBIFS_MIN_LOG_LEBS = 2
const val UBIFS_MIN_BUD_LEBS = 3
const val UBIFS_MIN_LPT_LEBS = 2
const val UBIFS_MIN_ORPH_LEBS = 1
const val UBIFS_MIN_MAIN_LEBS = UBIFS_MIN_BUD_LEBS + 6
const val UBIFS_MIN_LEB_CNT = UBIFS_SB_LEBS + UBIFS_MST_LEBS + UBIFS_MIN_LOG_LEBS + UBIFS_MIN_LPT_LEBS + UBIFS_MIN_ORPH_LEBS + UBIFS_MIN_MAIN_LEBS

const val UBIFS_MIN_FANOUT = 3
const val UBIFS_MAX_LEVELS = 512
const val UBIFS_MAX_JHEADS = 1

/** NONDATA_JHEADS_CNT: the GC head and the base head; the superblock's jhead_cnt counts the data heads. */
const val NONDATA_JHEADS_CNT = 2

/** sb.c's DEFAULT_LSAVE_CNT. */
const val DEFAULT_LSAVE_CNT = 256

/** The superblock flags (UBIFS_FLG_*), and UBIFS_FLG_MASK: the bits this software knows. */
const val UBIFS_FLG_BIGLPT = 0x02L
const val UBIFS_FLG_SPACE_FIXUP = 0x04L
const val UBIFS_FLG_DOUBLE_HASH = 0x08L
const val UBIFS_FLG_ENCRYPTION = 0x10L
const val UBIFS_FLG_AUTHENTICATION = 0x20L
const val UBIFS_FLG_MASK = UBIFS_FLG_BIGLPT or UBIFS_FLG_SPACE_FIXUP or UBIFS_FLG_DOUBLE_HASH or UBIFS_FLG_ENCRYPTION or UBIFS_FLG_AUTHENTICATION

/** The directory-entry hash function of a volume (UBIFS_KEY_HASH_*). */
enum class UbifsKeyHash(val keyHash: Int) {
    UBIFS_KEY_HASH_R5(0),
    UBIFS_KEY_HASH_TEST(1),
    ;

    companion object {
        fun of(keyHash: Int): UbifsKeyHash? = entries.firstOrNull { it.keyHash == keyHash }
    }
}

/** UBIFS_SIMPLE_KEY_FMT: the one key format. */
const val UBIFS_SIMPLE_KEY_FMT = 0

/** The compression of a data node and a volume's default (UBIFS_COMPR_*). */
enum class UbifsCompr(val compr: Int) {
    UBIFS_COMPR_NONE(0),
    UBIFS_COMPR_LZO(1),
    UBIFS_COMPR_ZLIB(2),
    UBIFS_COMPR_ZSTD(3),
    ;

    companion object {
        fun of(compr: Int): UbifsCompr? = entries.firstOrNull { it.compr == compr }
    }
}

/** The superblock node, and the geometry it declares: a field is read from the node, the area boundaries are derived as ubifs_read_superblock derives them. */
class UbifsSuperblock(val node: UbifsNode) {
    val keyHash: Int get() = node.bytes.u8(26)
    val keyFmt: Int get() = node.bytes.u8(27)
    val flags: Long get() = node.bytes.le32(28)
    val minIoSize: Int get() = node.bytes.le32int(32)
    val lebSize: Int get() = node.bytes.le32int(36)
    val lebCnt: Int get() = node.bytes.le32int(40)
    val maxLebCnt: Int get() = node.bytes.le32int(44)
    val maxBudBytes: Long get() = node.bytes.le64(48)
    val logLebs: Int get() = node.bytes.le32int(56)
    val lptLebs: Int get() = node.bytes.le32int(60)
    val orphLebs: Int get() = node.bytes.le32int(64)

    /** c->jhead_cnt: the superblock's count of data heads and the two heads that hold no data. */
    val jheadCnt: Int get() = node.bytes.le32int(68) + NONDATA_JHEADS_CNT
    val fanout: Int get() = node.bytes.le32int(72)
    val lsaveCnt: Int get() = node.bytes.le32int(76)
    val fmtVersion: Int get() = node.bytes.le32int(80)
    val defaultCompr: Int get() = node.bytes.le16(84)
    val rpUid: Long get() = node.bytes.le32(88)
    val rpGid: Long get() = node.bytes.le32(92)
    val rpSize: Long get() = node.bytes.le64(96)
    val timeGran: Long get() = node.bytes.le32(104)
    val uuid: Series<Byte> get() = node.bytes[108 until 124]
    val roCompatVersion: Int get() = node.bytes.le32int(124)
    val hashAlgo: Int get() = node.bytes.le16(256)

    val bigLpt: Boolean get() = flags and UBIFS_FLG_BIGLPT != 0L
    val spaceFixup: Boolean get() = flags and UBIFS_FLG_SPACE_FIXUP != 0L
    val doubleHash: Boolean get() = flags and UBIFS_FLG_DOUBLE_HASH != 0L
    val encrypted: Boolean get() = flags and UBIFS_FLG_ENCRYPTION != 0L
    val authenticated: Boolean get() = flags and UBIFS_FLG_AUTHENTICATION != 0L

    /** The areas, in LEB numbers: the log, the LPT, the orphans, then the main area to the end. */
    val logLast: Lnum get() = UBIFS_LOG_LNUM + logLebs - 1
    val lptFirst: Lnum get() = UBIFS_LOG_LNUM + logLebs
    val lptLast: Lnum get() = lptFirst + lptLebs - 1
    val orphFirst: Lnum get() = lptLast + 1
    val orphLast: Lnum get() = orphFirst + orphLebs - 1
    val mainLebs: Int get() = lebCnt - UBIFS_SB_LEBS - UBIFS_MST_LEBS - logLebs - lptLebs - orphLebs
    val mainFirst: Lnum get() = lebCnt - mainLebs

    /** c->ranges: the lengths a node of [type] has on this volume. */
    fun lengths(type: UbifsNodeType): IntRange = type.lengths(lebSize, fanout)

    companion object {
        /**
         * The superblock node of [leb0], LEB 0 of a volume of [volumeLebs] LEBs of [lebSize] bytes (UBI's usable_leb_size and size), refused when
         * ubifs_read_node refuses it (the type, the 4096 length, the crc), when its format cannot be read, or when validate_sb refuses its geometry.
         */
        fun parse(leb0: Series<Byte>, lebSize: Int, volumeLebs: Int): UbifsSuperblock {
            require(lebSize >= UBIFS_MIN_LEB_SZ) { "too small LEBs ($lebSize bytes), min. is $UBIFS_MIN_LEB_SZ bytes" }
            require(volumeLebs >= UBIFS_MIN_LEB_CNT) { "too few LEBs ($volumeLebs), min. is $UBIFS_MIN_LEB_CNT" }
            val node = UbifsNode.read(leb0, UBIFS_SB_LNUM, 0, UBIFS_SB_NODE_SZ, lebSize, UbifsNodeType.UBIFS_SB_NODE) { it.lengths(lebSize, UBIFS_MIN_FANOUT) }
            val sb = UbifsSuperblock(node)
            require(sb.fmtVersion <= UBIFS_FORMAT_VERSION || sb.roCompatVersion <= UBIFS_RO_COMPAT_VERSION) {
                "on-flash format version is w${sb.fmtVersion}/r${sb.roCompatVersion}, but software only supports up to version w$UBIFS_FORMAT_VERSION/r$UBIFS_RO_COMPAT_VERSION"
            }
            require(sb.fmtVersion >= 3) { "on-flash format version ${sb.fmtVersion} is not supported" }
            require(sb.keyFmt == UBIFS_SIMPLE_KEY_FMT) { "unsupported key format ${sb.keyFmt}" }
            require(!sb.authenticated) { "authenticated FS found, but no key given" }
            require(sb.flags and UBIFS_FLG_MASK.inv() == 0L) { "Unknown feature flags found: 0x${(sb.flags and UBIFS_FLG_MASK.inv()).toString(16)}" }
            sb.validate(lebSize, volumeLebs)
            return sb
        }
    }

    /** validate_sb, in the C's order; an error number is the C's. */
    fun validate(lebSize: Int, volumeLebs: Int) {
        fun failed(err: Int, why: String): Nothing = throw IllegalArgumentException("bad superblock, error $err: $why")
        if (UbifsKeyHash.of(keyHash) == null) failed(2, "key_hash $keyHash is neither R5 0 nor TEST 1")
        require(this.lebSize == lebSize) { "LEB size mismatch: ${this.lebSize} in superblock, $lebSize real" }
        require(minIoSize > 0 && minIoSize and (minIoSize - 1) == 0) { "bad min. I/O size $minIoSize" }
        if (logLebs < UBIFS_MIN_LOG_LEBS || lptLebs < UBIFS_MIN_LPT_LEBS || orphLebs < UBIFS_MIN_ORPH_LEBS || mainLebs < UBIFS_MIN_MAIN_LEBS) {
            failed(4, "log $logLebs, lpt $lptLebs, orph $orphLebs, main $mainLebs LEBs under the minimums $UBIFS_MIN_LOG_LEBS, $UBIFS_MIN_LPT_LEBS, $UBIFS_MIN_ORPH_LEBS, $UBIFS_MIN_MAIN_LEBS")
        }
        val minLebCnt = UBIFS_SB_LEBS + UBIFS_MST_LEBS + logLebs + lptLebs + orphLebs + jheadCnt + 6
        require(lebCnt >= minLebCnt && lebCnt <= volumeLebs) { "bad LEB count: $lebCnt in superblock, $volumeLebs on UBI volume, $minLebCnt minimum required" }
        require(maxLebCnt >= lebCnt) { "max. LEB count $maxLebCnt less than LEB count $lebCnt" }
        require(maxBudBytes >= lebSize.toLong() * UBIFS_MIN_BUD_LEBS) { "too small journal ($maxBudBytes bytes), must be at least ${lebSize.toLong() * UBIFS_MIN_BUD_LEBS} bytes" }
        val mainBytes = lebSize.toLong() * mainLebs
        require(maxBudBytes <= mainBytes) { "too large journal size ($maxBudBytes bytes), only $mainBytes bytes available in the main area" }
        if (jheadCnt < NONDATA_JHEADS_CNT + 1 || jheadCnt > NONDATA_JHEADS_CNT + UBIFS_MAX_JHEADS) failed(9, "jhead_cnt $jheadCnt")
        if (fanout < UBIFS_MIN_FANOUT || idxNodeSz(fanout) > lebSize) failed(10, "fanout $fanout: an index node of it is ${idxNodeSz(fanout)} bytes in a LEB of $lebSize")
        if (lsaveCnt < 0 || (lsaveCnt > DEFAULT_LSAVE_CNT && lsaveCnt > maxLebCnt - UBIFS_SB_LEBS - UBIFS_MST_LEBS - logLebs - lptLebs - orphLebs)) failed(11, "lsave_cnt $lsaveCnt")
        if (defaultCompr >= UbifsCompr.entries.size) failed(13, "default_compr $defaultCompr")
        if (rpSize < 0 || mainBytes < rpSize) failed(14, "rp_size $rpSize against $mainBytes bytes of main area")
        if (timeGran > 1000000000 || timeGran < 1) failed(15, "time_gran $timeGran")
        if (!doubleHash && fmtVersion >= 5) failed(16, "format version $fmtVersion without UBIFS_FLG_DOUBLE_HASH")
        if (encrypted && fmtVersion < 5) failed(17, "an encrypted volume of format version $fmtVersion")
    }
}
