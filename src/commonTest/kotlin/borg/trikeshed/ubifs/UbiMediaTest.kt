package borg.trikeshed.ubifs

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * UBI's three records, hand-built (UbifsFixture.kt) and then refused one field at a time. The brief's "VID header with ec, vid_hdr_offset,
 * data_offset" and "volume table record with magic UBI# and version" are the EC header and the VID header and the vtbl record respectively: see UbiMedia.kt.
 */
class UbiMediaTest {
    fun refusal(body: () -> Unit): String = assertFailsWith<IllegalArgumentException> { body() }.message!!

    fun ec(edit: ByteArray.() -> Unit): Series<Byte> = EC_HDR.copyOf().also { it.edit() }.sealedUbi().toSeries()
    fun vid(base: ByteArray = VID_DYNAMIC, edit: ByteArray.() -> Unit): Series<Byte> = base.copyOf().also { it.edit() }.sealedUbi().toSeries()
    fun vtbl(base: ByteArray = VTBL_REC, edit: ByteArray.() -> Unit): Series<Byte> = base.copyOf().also { it.edit() }.sealedUbi().toSeries()

    @Test
    fun theEcHeaderParsesAndItsCrcIsTheKernelsNotZlibs() {
        val hdr = UbiEcHdr.parse(EC_HDR.toSeries(), vidHdrOffset = 64, lebStart = 128)
        assertEquals(UBI_EC_HDR_MAGIC, hdr.magic); assertEquals(0x55424923L, hdr.magic) // "UBI#"
        assertEquals(1, hdr.version); assertEquals(7L, hdr.ec)
        assertEquals(64L, hdr.vidHdrOffset); assertEquals(128L, hdr.dataOffset); assertEquals(0x1234L, hdr.imageSeq)
        assertEquals(EC_HDR.toSeries().crc32le(UBI_CRC32_INIT, 0, 60), hdr.hdrCrc)
        assertNull(UbiEcHdr.refusal(EC_HDR.toSeries()))
    }

    @Test
    fun anEcHeaderIsRefusedForItsMagicVersionLengthCrcAndOffsets() {
        assertTrue("bad magic number: 0x56424923 instead of 0x55424923" in refusal { UbiEcHdr.parse(EC_HDR.copyOf().also { it[0] = 0x56 }.toSeries()) })
        assertTrue("only 0xFF bytes" in refusal { UbiEcHdr.parse(erased(64).toSeries()) }, "an erased PEB is empty, not corrupt")
        assertTrue("incompatible UBI version found: this UBI version is 1, image version is 2" in refusal { UbiEcHdr.parse(ec { this[4] = 2 }) })
        assertTrue("64 bytes, not 63" in refusal { UbiEcHdr.parse(EC_HDR.copyOf(63).toSeries()) })
        assertTrue("bad EC header CRC" in refusal { UbiEcHdr.parse(EC_HDR.copyOf().also { it[40] = 1 }.toSeries()) })
        assertTrue("bad VID header offset 64, expected 128" in refusal { UbiEcHdr.parse(EC_HDR.toSeries(), vidHdrOffset = 128) })
        assertTrue("bad data offset 128, expected 64" in refusal { UbiEcHdr.parse(EC_HDR.toSeries(), lebStart = 64) })
        assertTrue("bad erase counter 2147483648" in refusal { UbiEcHdr.parse(ec { putBe32(12, 0x80000000L) }) }, "ec is 31 bits: 0x80000000 is over UBI_MAX_ERASECOUNTER")
    }

    @Test
    fun aVidHeaderParsesDynamicAndStatic() {
        val dyn = UbiVidHdr.parse(VID_DYNAMIC.toSeries(), LEB_BYTES)
        assertEquals(UBI_VID_HDR_MAGIC, dyn.magic); assertEquals(0x55424921L, dyn.magic) // "UBI!"
        assertEquals(UbiVolType.UBI_VID_DYNAMIC, dyn.kind); assertEquals(3L, dyn.volId); assertEquals(5L, dyn.lnum)
        assertEquals(0, dyn.copyFlag); assertEquals(0, dyn.compat); assertEquals(0x99L, dyn.sqnum); assertEquals(0L, dyn.dataSize)
        val static = UbiVidHdr.parse(VID_STATIC.toSeries(), LEB_BYTES)
        assertEquals(UbiVolType.UBI_VID_STATIC, static.kind); assertEquals(4096L, static.dataSize)
        assertEquals(1L, static.usedEbs); assertEquals(0xcafeL, static.dataCrc)
    }

    @Test
    fun aVidHeaderIsRefusedForItsMagicLengthCrcAndEachCheckOfValidateVidHdr() {
        assertTrue("bad magic number" in refusal { UbiVidHdr.parse(VID_DYNAMIC.copyOf().also { it[3] = 0x20 }.toSeries(), LEB_BYTES) })
        assertTrue("only 0xFF bytes" in refusal { UbiVidHdr.parse(erased(64).toSeries(), LEB_BYTES) })
        assertTrue("64 bytes, not 40" in refusal { UbiVidHdr.parse(VID_DYNAMIC.copyOf(40).toSeries(), LEB_BYTES) })
        assertTrue("bad VID header CRC" in refusal { UbiVidHdr.parse(VID_DYNAMIC.copyOf().also { it[50] = 1 }.toSeries(), LEB_BYTES) })
        assertTrue("bad copy_flag 2" in refusal { UbiVidHdr.parse(vid { this[6] = 2 }, LEB_BYTES) })
        assertTrue("negative values" in refusal { UbiVidHdr.parse(vid { putBe32(12, 0x80000000L) }, LEB_BYTES) })
        assertTrue("bad vol_id 200" in refusal { UbiVidHdr.parse(vid { putBe32(8, 200) }, LEB_BYTES) })
        assertTrue("bad compat 1: a user volume's is 0" in refusal { UbiVidHdr.parse(vid { this[7] = 1 }, LEB_BYTES) })
        assertTrue("bad compat 0: an internal volume's" in refusal { UbiVidHdr.parse(vid { putBe32(8, UBI_LAYOUT_VOLUME_ID.toLong()) }, LEB_BYTES) })
        assertTrue("bad vol_type 3" in refusal { UbiVidHdr.parse(vid { this[5] = 3 }, LEB_BYTES) })
        assertTrue("bad data_pad 8000" in refusal { UbiVidHdr.parse(vid { putBe32(28, 8000) }, LEB_BYTES) })
        assertTrue("non-zero data_size 5" in refusal { UbiVidHdr.parse(vid { putBe32(20, 5) }, LEB_BYTES) })
        assertTrue("non-zero data CRC" in refusal { UbiVidHdr.parse(vid { putBe32(32, 9) }, LEB_BYTES) })
        assertTrue("bad used_ebs 2" in refusal { UbiVidHdr.parse(vid { putBe32(24, 2) }, LEB_BYTES) })
        assertTrue("zero data_size of a copy" in refusal { UbiVidHdr.parse(vid { this[6] = 1 }, LEB_BYTES) })
    }

    @Test
    fun aStaticVolumesHeaderIsHeldToItsUsedEbs() {
        assertTrue("zero used_ebs" in refusal { UbiVidHdr.parse(vid(VID_STATIC) { putBe32(24, 0) }, LEB_BYTES) })
        assertTrue("zero data_size" in refusal { UbiVidHdr.parse(vid(VID_STATIC) { putBe32(20, 0) }, LEB_BYTES) })
        assertTrue("too high lnum 1 for 1 used_ebs" in refusal { UbiVidHdr.parse(vid(VID_STATIC) { putBe32(12, 1) }, LEB_BYTES) })
        assertTrue("bad data_size 20000: over the LEB size 15360" in refusal { UbiVidHdr.parse(vid(VID_STATIC) { putBe32(20, 20000) }, LEB_BYTES) })
        // lnum 0 of 3 used_ebs is not the last, so it fills the usable LEB; 4096 does not
        assertTrue("fills the usable LEB size 15360" in refusal { UbiVidHdr.parse(vid(VID_STATIC) { putBe32(24, 3) }, LEB_BYTES) })
    }

    @Test
    fun aVidHeadersVersionIsNotCheckedOnReadAsTheCDoesNot() {
        // io.c validate_vid_hdr has no version check; only the EC header's version is held to UBI_VERSION
        assertEquals(9, UbiVidHdr.parse(vid { this[4] = 9 }, LEB_BYTES).version)
    }

    @Test
    fun aVolumeTableRecordParsesAndNamesItsVolume() {
        val rec = UbiVtblRecord.parse(VTBL_REC.toSeries(), LEB_BYTES, 8, 1000)
        assertEquals(100L, rec.reservedPebs); assertEquals(1L, rec.alignment); assertEquals(0L, rec.dataPad)
        assertEquals(UbiVolType.UBI_VID_DYNAMIC, rec.kind); assertEquals(0, rec.updMarker); assertEquals(6, rec.nameLen); assertEquals(0, rec.flags)
        assertContentEquals("rootfs".encodeToByteArray(), rec.name.toArray())
        assertFalse(rec.empty)
        val empty = UbiVtblRecord.parse(VTBL_EMPTY.toSeries(), LEB_BYTES, 8, 1000)
        assertTrue(empty.empty)
    }

    @Test
    fun aVolumeTableRecordIsRefusedForItsLengthCrcAndEachCheckOfVtblCheck() {
        fun refused(record: Series<Byte>, good: Int = 1000) = refusal { UbiVtblRecord.parse(record, LEB_BYTES, 8, good) }
        assertTrue("172 bytes, not 171" in refused(VTBL_REC.copyOf(171).toSeries()))
        assertTrue("bad CRC at record" in refused(VTBL_REC.copyOf().also { it[60] = 1 }.toSeries()))
        assertTrue("error 2" in refused(vtbl(VTBL_EMPTY) { this[100] = 1 }), "a record with reserved_pebs 0 must be all zeros")
        assertTrue("error 3" in refused(vtbl { putBe32(0, 0x80000001L) }))
        assertTrue("error 4" in refused(vtbl { putBe32(4, 0) }))
        assertTrue("error 5" in refused(vtbl { putBe32(4, 3) }), "alignment 3 is not a multiple of the min. I/O unit 8")
        assertTrue("error 6" in refused(vtbl { putBe32(8, 5) }), "data_pad must be the LEB size modulo the alignment, 0")
        assertTrue("error 7" in refused(vtbl { this[12] = 0 }))
        assertTrue("error 8" in refused(vtbl { this[13] = 2 }))
        assertTrue("error 9" in refused(VTBL_REC.toSeries(), good = 99), "100 reserved PEBs of 99 good ones")
        assertTrue("error 10" in refused(vtbl { this[15] = 200.toByte() }))
        assertTrue("error 11" in refused(vtbl { this[16] = 0 }))
        assertTrue("error 12" in refused(vtbl { this[15] = 7 }), "name_len 7, a name of 6 bytes before its NUL")
    }

    @Test
    fun alignedRecordsCheckTheirDataPadAgainstTheLebSize() {
        // alignment 2048 on a 15360-byte LEB: data_pad is 15360 % 2048 = 1024
        assertNull(UbiVtblRecord.refusal(vtbl { putBe32(4, 2048); putBe32(8, 1024) }, LEB_BYTES, 8, 1000))
        assertTrue("error 6" in refusal { UbiVtblRecord.parse(vtbl { putBe32(4, 2048); putBe32(8, 0) }, LEB_BYTES, 8, 1000) })
    }
}
