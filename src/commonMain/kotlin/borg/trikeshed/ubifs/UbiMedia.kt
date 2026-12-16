package borg.trikeshed.ubifs

import borg.trikeshed.lib.*

/*
 * UBI's on-flash headers (drivers/mtd/ubi/ubi-media.h): "This file defines the layout of UBI headers and all the other UBI on-flash
 * data structures". Every word is __be32, __be64 or __be16 and the structs are __packed; each is checked in the order of
 * io.c's ubi_io_read_ec_hdr / ubi_io_read_vid_hdr and vtbl.c's vtbl_check. The CRC is crc32(UBI_CRC32_INIT, hdr, size - 4).
 *
 *   ubi_ec_hdr  64 bytes   0 magic be32 "UBI#"   4 version u8   5 padding1[3]   8 ec be64   16 vid_hdr_offset be32
 *                          20 data_offset be32   24 image_seq be32   28 padding2[32]   60 hdr_crc be32
 *   ubi_vid_hdr 64 bytes   0 magic be32 "UBI!"   4 version u8   5 vol_type u8   6 copy_flag u8   7 compat u8   8 vol_id be32
 *                          12 lnum be32   16 padding1[4]   20 data_size be32   24 used_ebs be32   28 data_pad be32
 *                          32 data_crc be32   36 padding2[4]   40 sqnum be64   48 padding3[12]   60 hdr_crc be32
 *   ubi_vtbl_record 172    0 reserved_pebs be32   4 alignment be32   8 data_pad be32   12 vol_type u8   13 upd_marker u8
 *                          14 name_len be16   16 name[128]   144 flags u8   145 padding[23]   168 crc be32
 *
 * The brief's "VID header (magic UBI!, ec, vid_hdr_offset, data_offset)" and "volume table record (magic UBI#, version, vol type)"
 * mix the three records up: ec, vid_hdr_offset, data_offset, image_seq and the checked version are the EC header's (UBI#); the VID
 * header (UBI!) carries vol_id, lnum, data_size and the rest and its version is never checked on read (only the EC header's is,
 * io.c validate_ec_hdr and attach.c); the volume table record has no magic and no version, only a CRC and a vol_type.
 */

/** UBI_VERSION: "The version of UBI images supported by this implementation". */
const val UBI_VERSION = 1

/** UBI_MAX_ERASECOUNTER: "The highest erase counter value supported by this implementation". */
const val UBI_MAX_ERASECOUNTER = 0x7FFFFFFFL

/** UBI_CRC32_INIT: "The initial CRC32 value used when calculating CRC checksums". */
const val UBI_CRC32_INIT = 0xFFFFFFFFL

/** UBI_EC_HDR_MAGIC: erase counter header magic number, ASCII "UBI#". */
const val UBI_EC_HDR_MAGIC = 0x55424923L

/** UBI_VID_HDR_MAGIC: volume identifier header magic number, ASCII "UBI!". */
const val UBI_VID_HDR_MAGIC = 0x55424921L

const val UBI_EC_HDR_SIZE = 64
const val UBI_VID_HDR_SIZE = 64
const val UBI_VTBL_RECORD_SIZE = 172

/** UBI_MAX_VOLUMES, UBI_VOL_NAME_MAX. */
const val UBI_MAX_VOLUMES = 128
const val UBI_VOL_NAME_MAX = 127

/** UBI_INTERNAL_VOL_START: "Starting ID of internal volumes: 0x7fffefff. There is reserved room for 4096 internal volumes." */
const val UBI_INTERNAL_VOL_START = 0x7FFFFFFF - 4096

/** UBI_LAYOUT_VOLUME_ID: the layout volume holds the volume table. */
const val UBI_LAYOUT_VOLUME_ID = UBI_INTERNAL_VOL_START

/** The volume type of a VID header and a volume table record. */
enum class UbiVolType(val volType: Int) {
    UBI_VID_DYNAMIC(1),
    UBI_VID_STATIC(2),
    ;

    companion object {
        fun of(volType: Int): UbiVolType? = entries.firstOrNull { it.volType == volType }
    }
}

/** The compatibility of an internal volume (a user volume's is 0). */
enum class UbiCompat(val compat: Int) {
    UBI_COMPAT_DELETE(1),
    UBI_COMPAT_RO(2),
    UBI_COMPAT_PRESERVE(4),
    UBI_COMPAT_REJECT(5),
    ;

    companion object {
        fun of(compat: Int): UbiCompat? = entries.firstOrNull { it.compat == compat }
    }
}

/** The bytes of [size] at [at] are all 0xFF: ubi_check_pattern(buf, 0xFF, size), a PEB the erase left empty. */
fun Series<Byte>.erased(at: Int, size: Int): Boolean {
    for (k in at until at + size) if (this[k] != 0xff.toByte()) return false
    return true
}

fun hexOf(v: Long): String = "0x" + v.toString(16)

/** struct ubi_ec_hdr: the erase counter header at the start of a physical eraseblock. */
class UbiEcHdr(val bytes: Series<Byte>) {
    val magic: Long get() = bytes.be32(0)
    val version: Int get() = bytes.u8(4)
    val ec: Long get() = bytes.be64(8)
    val vidHdrOffset: Long get() = bytes.be32(16)
    val dataOffset: Long get() = bytes.be32(20)
    val imageSeq: Long get() = bytes.be32(24)
    val hdrCrc: Long get() = bytes.be32(60)

    companion object {
        /**
         * Why [bytes] are not an EC header, or null when they are one: the C's order, the magic (an all-0xFF header is an empty PEB,
         * not a corrupt one), hdr_crc, then validate_ec_hdr's version and ec range. [vidHdrOffset] and [lebStart] are the device's
         * (`ubi->vid_hdr_offset`, `ubi->leb_start`) that validate_ec_hdr compares the header's to; null compares nothing.
         */
        fun refusal(bytes: Series<Byte>, vidHdrOffset: Long? = null, lebStart: Long? = null): String? {
            if (bytes.size < UBI_EC_HDR_SIZE) return "an EC header is magic 0, version 4, ec 8, vid_hdr_offset 16, data_offset 20, image_seq 24, hdr_crc 60: $UBI_EC_HDR_SIZE bytes, not ${bytes.size}"
            val hdr = UbiEcHdr(bytes)
            if (hdr.magic != UBI_EC_HDR_MAGIC) {
                return if (bytes.erased(0, UBI_EC_HDR_SIZE)) "no EC header found, only 0xFF bytes: an empty PEB"
                else "bad magic number: ${hexOf(hdr.magic)} instead of ${hexOf(UBI_EC_HDR_MAGIC)}"
            }
            val crc = bytes.crc32le(UBI_CRC32_INIT, 0, UBI_EC_HDR_SIZE - 4)
            if (hdr.hdrCrc != crc) return "bad EC header CRC, calculated ${hexOf(crc)}, read ${hexOf(hdr.hdrCrc)}"
            if (hdr.version != UBI_VERSION) return "node with incompatible UBI version found: this UBI version is $UBI_VERSION, image version is ${hdr.version}"
            if (vidHdrOffset != null && hdr.vidHdrOffset != vidHdrOffset) return "bad VID header offset ${hdr.vidHdrOffset}, expected $vidHdrOffset"
            if (lebStart != null && hdr.dataOffset != lebStart) return "bad data offset ${hdr.dataOffset}, expected $lebStart"
            if (hdr.ec < 0 || hdr.ec > UBI_MAX_ERASECOUNTER) return "bad erase counter ${hdr.ec}"
            return null
        }

        fun parse(bytes: Series<Byte>, vidHdrOffset: Long? = null, lebStart: Long? = null): UbiEcHdr {
            refusal(bytes, vidHdrOffset, lebStart)?.let { throw IllegalArgumentException(it) }
            return UbiEcHdr(bytes[0 until UBI_EC_HDR_SIZE])
        }
    }
}

/** struct ubi_vid_hdr: the volume identifier header, `vid_hdr_offset` into a physical eraseblock. */
class UbiVidHdr(val bytes: Series<Byte>) {
    val magic: Long get() = bytes.be32(0)
    val version: Int get() = bytes.u8(4)
    val volType: Int get() = bytes.u8(5)
    val copyFlag: Int get() = bytes.u8(6)
    val compat: Int get() = bytes.u8(7)
    val volId: Long get() = bytes.be32(8)
    val lnum: Long get() = bytes.be32(12)
    val dataSize: Long get() = bytes.be32(20)
    val usedEbs: Long get() = bytes.be32(24)
    val dataPad: Long get() = bytes.be32(28)
    val dataCrc: Long get() = bytes.be32(32)
    val sqnum: Long get() = bytes.be64(40)
    val hdrCrc: Long get() = bytes.be32(60)

    /** The volume type's name in the header file, null for a number it has none for. */
    val kind: UbiVolType? get() = UbiVolType.of(volType)

    companion object {
        /**
         * Why [bytes] are not a VID header, or null when they are one: the magic, hdr_crc, then validate_vid_hdr over [lebSize], the
         * device's `ubi->leb_size` (the EC header's data_offset taken from the PEB size). Each word the C holds in an `int` is checked as
         * that `int`, so a value of 2^31 and up is the C's "negative values".
         */
        fun refusal(bytes: Series<Byte>, lebSize: Int): String? {
            if (bytes.size < UBI_VID_HDR_SIZE) return "a VID header is magic 0, version 4, vol_type 5, vol_id 8, lnum 12, data_size 20, used_ebs 24, data_pad 28, data_crc 32, sqnum 40, hdr_crc 60: $UBI_VID_HDR_SIZE bytes, not ${bytes.size}"
            val hdr = UbiVidHdr(bytes)
            if (hdr.magic != UBI_VID_HDR_MAGIC) {
                return if (bytes.erased(0, UBI_VID_HDR_SIZE)) "no VID header found, only 0xFF bytes: an unmapped PEB"
                else "bad magic number: ${hexOf(hdr.magic)} instead of ${hexOf(UBI_VID_HDR_MAGIC)}"
            }
            val crc = bytes.crc32le(UBI_CRC32_INIT, 0, UBI_VID_HDR_SIZE - 4)
            if (hdr.hdrCrc != crc) return "bad VID header CRC, calculated ${hexOf(crc)}, read ${hexOf(hdr.hdrCrc)}"
            val volId = bytes.be32(8).toInt()
            val lnum = bytes.be32(12).toInt()
            val dataSize = bytes.be32(20).toInt()
            val usedEbs = bytes.be32(24).toInt()
            val dataPad = bytes.be32(28).toInt()
            val dataCrc = bytes.be32(32).toInt()
            val usableLebSize = lebSize - dataPad
            if (hdr.copyFlag != 0 && hdr.copyFlag != 1) return "bad copy_flag ${hdr.copyFlag}"
            if (volId < 0 || lnum < 0 || dataSize < 0 || usedEbs < 0 || dataPad < 0) return "negative values: vol_id ${hdr.volId}, lnum ${hdr.lnum}, data_size ${hdr.dataSize}, used_ebs ${hdr.usedEbs}, data_pad ${hdr.dataPad}"
            if (volId >= UBI_MAX_VOLUMES && volId < UBI_INTERNAL_VOL_START) return "bad vol_id $volId: neither a user volume (under $UBI_MAX_VOLUMES) nor an internal one (from $UBI_INTERNAL_VOL_START)"
            if (volId < UBI_INTERNAL_VOL_START && hdr.compat != 0) return "bad compat ${hdr.compat}: a user volume's is 0"
            if (volId >= UBI_INTERNAL_VOL_START && UbiCompat.of(hdr.compat) == null) return "bad compat ${hdr.compat}: an internal volume's is DELETE 1, RO 2, PRESERVE 4 or REJECT 5"
            if (hdr.kind == null) return "bad vol_type ${hdr.volType}"
            if (dataPad >= lebSize / 2) return "bad data_pad $dataPad: not under half the LEB size $lebSize"
            if (dataSize > lebSize) return "bad data_size $dataSize: over the LEB size $lebSize"
            if (hdr.kind == UbiVolType.UBI_VID_STATIC) {
                if (usedEbs == 0) return "zero used_ebs in a static volume"
                if (dataSize == 0) return "zero data_size in a static volume"
                if (lnum < usedEbs - 1) {
                    if (dataSize != usableLebSize) return "bad data_size $dataSize: lnum $lnum is not the last of $usedEbs, so it fills the usable LEB size $usableLebSize"
                } else if (lnum > usedEbs - 1) return "too high lnum $lnum for $usedEbs used_ebs"
            } else {
                if (hdr.copyFlag == 0) {
                    if (dataCrc != 0) return "non-zero data CRC ${hexOf(hdr.dataCrc)} in a dynamic volume's LEB that is not a copy"
                    if (dataSize != 0) return "non-zero data_size $dataSize in a dynamic volume's LEB that is not a copy"
                } else if (dataSize == 0) return "zero data_size of a copy"
                if (usedEbs != 0) return "bad used_ebs $usedEbs: a dynamic volume's is 0"
            }
            return null
        }

        fun parse(bytes: Series<Byte>, lebSize: Int): UbiVidHdr {
            refusal(bytes, lebSize)?.let { throw IllegalArgumentException(it) }
            return UbiVidHdr(bytes[0 until UBI_VID_HDR_SIZE])
        }
    }
}

/** struct ubi_vtbl_record: one slot of the volume table in the layout volume. */
class UbiVtblRecord(val bytes: Series<Byte>) {
    val reservedPebs: Long get() = bytes.be32(0)
    val alignment: Long get() = bytes.be32(4)
    val dataPad: Long get() = bytes.be32(8)
    val volType: Int get() = bytes.u8(12)
    val updMarker: Int get() = bytes.u8(13)
    val nameLen: Int get() = bytes.be16(14)
    val flags: Int get() = bytes.u8(144)
    val crc: Long get() = bytes.be32(168)

    /** The volume's name: [nameLen] bytes of the 128-byte name field, a slice. */
    val name: Series<Byte> get() = bytes[16 until 16 + nameLen]

    val kind: UbiVolType? get() = UbiVolType.of(volType)

    /** reserved_pebs 0: "Empty records contain all zeroes and the CRC checksum of those zeroes." */
    val empty: Boolean get() = reservedPebs == 0L

    companion object {
        /**
         * Why [bytes] are not a volume table record, or null when they are one: vtbl_check's CRC, then, for a record in use, its checks
         * 3 to 12 in order over the device's [lebSize], [minIoSize] and [goodPebCount]. An empty record must be all zeros. The C numbers its
         * failures; the number is in the message.
         */
        fun refusal(bytes: Series<Byte>, lebSize: Int, minIoSize: Int, goodPebCount: Int): String? {
            if (bytes.size < UBI_VTBL_RECORD_SIZE) return "a volume table record is reserved_pebs 0, alignment 4, data_pad 8, vol_type 12, upd_marker 13, name_len 14, name 16, flags 144, crc 168: $UBI_VTBL_RECORD_SIZE bytes, not ${bytes.size}"
            val rec = UbiVtblRecord(bytes)
            val crc = bytes.crc32le(UBI_CRC32_INIT, 0, UBI_VTBL_RECORD_SIZE - 4)
            if (rec.crc != crc) return "bad CRC at record: ${hexOf(crc)}, not ${hexOf(rec.crc)}"
            if (rec.empty) return if (bytes.zeroed(0, UBI_VTBL_RECORD_SIZE - 4)) null else "volume table check failed: error 2, a record with reserved_pebs 0 is not all zeros"
            val reserved = bytes.be32(0).toInt()
            val alignment = bytes.be32(4).toInt()
            val dataPad = bytes.be32(8).toInt()
            if (reserved < 0 || alignment < 0 || dataPad < 0) return "volume table check failed: error 3, negative reserved_pebs ${rec.reservedPebs}, alignment ${rec.alignment} or data_pad ${rec.dataPad}"
            if (alignment > lebSize || alignment == 0) return "volume table check failed: error 4, alignment $alignment against LEB size $lebSize"
            if (alignment != 1 && alignment and (minIoSize - 1) != 0) return "volume table check failed: error 5, alignment $alignment is not a multiple of the min. I/O unit $minIoSize"
            if (dataPad != lebSize % alignment) return "volume table check failed: error 6, bad data_pad $dataPad, has to be ${lebSize % alignment}"
            if (rec.kind == null) return "volume table check failed: error 7, vol_type ${rec.volType}"
            if (rec.updMarker != 0 && rec.updMarker != 1) return "volume table check failed: error 8, upd_marker ${rec.updMarker}"
            if (reserved > goodPebCount) return "volume table check failed: error 9, too large reserved_pebs $reserved, good PEBs $goodPebCount"
            if (rec.nameLen > UBI_VOL_NAME_MAX) return "volume table check failed: error 10, name_len ${rec.nameLen} over $UBI_VOL_NAME_MAX"
            if (bytes.u8(16) == 0) return "volume table check failed: error 11, an empty name"
            var nul = 0 // strnlen(name, name_len + 1)
            while (nul < rec.nameLen + 1 && bytes.u8(16 + nul) != 0) nul++
            if (nul != rec.nameLen) return "volume table check failed: error 12, name_len ${rec.nameLen} against a name of $nul bytes before its NUL"
            return null
        }

        fun parse(bytes: Series<Byte>, lebSize: Int, minIoSize: Int, goodPebCount: Int): UbiVtblRecord {
            refusal(bytes, lebSize, minIoSize, goodPebCount)?.let { throw IllegalArgumentException(it) }
            return UbiVtblRecord(bytes[0 until UBI_VTBL_RECORD_SIZE])
        }
    }
}

/** The [size] bytes at [at] are all zero. */
fun Series<Byte>.zeroed(at: Int, size: Int): Boolean {
    for (k in at until at + size) if (this[k] != 0.toByte()) return false
    return true
}
