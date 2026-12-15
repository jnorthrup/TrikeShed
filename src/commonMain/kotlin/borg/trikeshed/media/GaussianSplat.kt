package borg.trikeshed.media

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*

/*
 * A Gaussian splat cloud as a key: the `.splat` record format - no header, 32 bytes a splat:
 * position (3 f32le), scale (3 f32le), color (4 u8: r, g, b, a), rotation (4 u8: the quaternion
 * x, y, z, w, each 0..255 standing for 0..1). A file of whole records is a Series<Splat>; a last
 * partial record is not one and is ignored, as WebP keeps what a truncated file showed.
 *
 * The bytes are a Series<Byte>, a record is a slice of them decoded field by field, and the
 * records are drained from a SeriesBuffer.
 */

data class Splat(
    val x: Float,
    val y: Float,
    val z: Float,
    val scaleX: Float,
    val scaleY: Float,
    val scaleZ: Float,
    val red: Int,
    val green: Int,
    val blue: Int,
    val alpha: Int,
    val rotationX: Int,
    val rotationY: Int,
    val rotationZ: Int,
    val rotationW: Int,
)

const val SPLAT_RECORD_BYTES = 32

/** A little-endian f32 at [at]. */
fun Series<Byte>.f32le(at: Int): Float = Float.fromBits(u32le(at).toInt())

/** The whole records of the bytes, in order. */
fun Series<Byte>.splat(): Series<Splat> {
    val records = SeriesBuffer<Splat>()
    var at = 0
    while (at + SPLAT_RECORD_BYTES <= size) {
        records.append(
            Splat(
                x = f32le(at),
                y = f32le(at + 4),
                z = f32le(at + 8),
                scaleX = f32le(at + 12),
                scaleY = f32le(at + 16),
                scaleZ = f32le(at + 20),
                red = this[at + 24].toInt() and 0xff,
                green = this[at + 25].toInt() and 0xff,
                blue = this[at + 26].toInt() and 0xff,
                alpha = this[at + 27].toInt() and 0xff,
                rotationX = this[at + 28].toInt() and 0xff,
                rotationY = this[at + 29].toInt() and 0xff,
                rotationZ = this[at + 30].toInt() and 0xff,
                rotationW = this[at + 31].toInt() and 0xff,
            ),
        )
        at += SPLAT_RECORD_BYTES
    }
    return records.drain()
}

private fun putF32(out: ByteArray, at: Int, v: Float) {
    val bits = v.toBits()
    for (k in 0 until 4) out[at + k] = ((bits ushr (8 * k)) and 0xff).toByte()
}

/** The records back as bytes: the inverse of [splat], one record each, no tail. */
fun Series<Splat>.splatBytes(): Series<Byte> {
    val out = ByteArray(size * SPLAT_RECORD_BYTES)
    for (k in 0 until size) {
        val s = this[k]
        val at = k * SPLAT_RECORD_BYTES
        putF32(out, at, s.x)
        putF32(out, at + 4, s.y)
        putF32(out, at + 8, s.z)
        putF32(out, at + 12, s.scaleX)
        putF32(out, at + 16, s.scaleY)
        putF32(out, at + 20, s.scaleZ)
        out[at + 24] = s.red.toByte()
        out[at + 25] = s.green.toByte()
        out[at + 26] = s.blue.toByte()
        out[at + 27] = s.alpha.toByte()
        out[at + 28] = s.rotationX.toByte()
        out[at + 29] = s.rotationY.toByte()
        out[at + 30] = s.rotationZ.toByte()
        out[at + 31] = s.rotationW.toByte()
    }
    return out.toSeries()
}

/** The ByteArray bridge. */
fun ByteArray.splat(): Series<Splat> = toSeries().splat()
