package borg.trikeshed.drone

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*

/*
 * Drone telemetry as a key: MAVLink frames, and the flight track in them.
 *
 * The bytes are a Series<Byte>; a frame's payload is a slice of it, and the frames are drained
 * from a SeriesBuffer. A frame is v1 (`FE len seq sys comp msgid payload crc`) or v2 (`FD len
 * incompat compat seq sys comp msgid:3 payload crc [signature:13]`), walked by its length field -
 * the checksum is not checked, as the other keys here do not check - and a byte that is not a
 * magic ends the walk. [droneTrack] takes the GLOBAL_POSITION_INT (33) points in order: degrees
 * from degE7, altitude from millimetres.
 */

/** The magic a frame starts with, and what it decides: the header before the payload and the fixed trailer after. */
enum class MavlinkVersion(val magic: Int, val headerBytes: Int, val trailerBytes: Int) {
    V1(0xFE, 6, 2),
    V2(0xFD, 10, 2);

    companion object {
        fun of(magic: Int): MavlinkVersion? = entries.firstOrNull { it.magic == magic }
    }
}

/** GLOBAL_POSITION_INT: lat, lon, alt (mm), relative alt, vx, vy, vz, hdg. */
val GLOBAL_POSITION_INT = 33

data class MavlinkFrame(
    val version: MavlinkVersion,
    val messageId: Int,
    val sequence: Int,
    val systemId: Int,
    val componentId: Int,
    /** The payload, a slice of the framed bytes. */
    val payload: Series<Byte>,
)

data class TrackPoint(val latitude: Double, val longitude: Double, val altitudeM: Double)

/** A little-endian 32-bit word at [at]: a shift loop, not a Series wrapper (the wrapper costs a lambda an element). */
fun Series<Byte>.i32le(at: Int): Int {
    var v = 0
    for (k in 0 until 4) v = v or ((this[at + k].toInt() and 0xff) shl (8 * k))
    return v
}

/** Every MAVLink frame, in order, until a byte that is not a magic or a truncated frame. */
fun Series<Byte>.mavlinkFrames(): Series<MavlinkFrame> {
    val out = SeriesBuffer<MavlinkFrame>()
    var at = 0
    while (at < size) {
        val version = MavlinkVersion.of(this[at].toInt() and 0xff) ?: break
        if (size - at < 2) break
        val length = this[at + 1].toInt() and 0xff
        val total = version.headerBytes + length + version.trailerBytes
        if (size - at < total) break
        val v1 = version == MavlinkVersion.V1
        val sequence = this[at + if (v1) 2 else 4].toInt() and 0xff
        val systemId = this[at + if (v1) 3 else 5].toInt() and 0xff
        val componentId = this[at + if (v1) 4 else 6].toInt() and 0xff
        val messageId = if (v1) this[at + 5].toInt() and 0xff
        else (this[at + 7].toInt() and 0xff) or ((this[at + 8].toInt() and 0xff) shl 8) or ((this[at + 9].toInt() and 0xff) shl 16)
        val payloadAt = at + version.headerBytes
        out.append(MavlinkFrame(version, messageId, sequence, systemId, componentId, this[payloadAt until payloadAt + length]))
        at += total + (if (!v1 && this[at + 2].toInt() and 0x01 != 0) 13 else 0)
    }
    return out.drain()
}

/** The GLOBAL_POSITION_INT points of the stream, in order. */
fun Series<Byte>.droneTrack(): Series<TrackPoint> =
    mavlinkFrames().filter { it.messageId == GLOBAL_POSITION_INT && it.payload.size >= 16 }
        .α { f -> TrackPoint(f.payload.i32le(4) / 1e7, f.payload.i32le(8) / 1e7, f.payload.i32le(12) / 1000.0) }

/** The ByteArray bridges. */
fun ByteArray.mavlinkFrames(): Series<MavlinkFrame> = toSeries().mavlinkFrames()
fun ByteArray.droneTrack(): Series<TrackPoint> = toSeries().droneTrack()
