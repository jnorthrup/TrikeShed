package borg.trikeshed.drone

/**
 * Drone telemetry as a key: MAVLink frames, and the flight track in them.
 *
 * A frame is v1 (`FE len seq sys comp msgid payload crc`) or v2 (`FD len incompat compat seq sys
 * comp msgid:3 payload crc [signature:13]`), walked by its length field - the checksum is not
 * checked, as the other keys here do not check - and a byte that is not a magic ends the walk.
 * [droneTrack] takes the GLOBAL_POSITION_INT (33) points in order: degrees from degE7, altitude
 * from millimetres.
 */
data class MavlinkFrame(
    val version: Int,
    val messageId: Int,
    val sequence: Int,
    val systemId: Int,
    val componentId: Int,
    /** Where the payload starts, and how many bytes it has. */
    val payload: Int,
    val payloadSize: Int,
)

data class TrackPoint(val latitude: Double, val longitude: Double, val altitudeM: Double)

private fun ByteArray.i32le(at: Int): Int =
    (this[at].toInt() and 0xff) or ((this[at + 1].toInt() and 0xff) shl 8) or
        ((this[at + 2].toInt() and 0xff) shl 16) or ((this[at + 3].toInt() and 0xff) shl 24)

/** Every MAVLink frame, in order, until a byte that is not a magic or a truncated frame. */
fun ByteArray.mavlinkFrames(): List<MavlinkFrame> {
    val out = ArrayList<MavlinkFrame>()
    var at = 0
    while (at < size) {
        val magic = this[at].toInt() and 0xff
        if (magic != 0xFE && magic != 0xFD) break
        if (size - at < 2) break
        val length = this[at + 1].toInt() and 0xff
        if (magic == 0xFE) {
            if (size - at < 8 + length) break
            out += MavlinkFrame(1, this[at + 5].toInt() and 0xff, this[at + 2].toInt() and 0xff,
                this[at + 3].toInt() and 0xff, this[at + 4].toInt() and 0xff, at + 6, length)
            at += 8 + length
        } else {
            if (size - at < 12 + length) break
            val incompat = this[at + 2].toInt() and 0xff
            val messageId = (this[at + 7].toInt() and 0xff) or ((this[at + 8].toInt() and 0xff) shl 8) or
                ((this[at + 9].toInt() and 0xff) shl 16)
            out += MavlinkFrame(2, messageId, this[at + 4].toInt() and 0xff,
                this[at + 5].toInt() and 0xff, this[at + 6].toInt() and 0xff, at + 10, length)
            at += 12 + length + (if (incompat and 0x01 != 0) 13 else 0)
        }
    }
    return out
}

/** The GLOBAL_POSITION_INT points of the stream, in order. */
fun ByteArray.droneTrack(): List<TrackPoint> =
    mavlinkFrames().filter { it.messageId == 33 && it.payloadSize >= 16 }.map { f ->
        TrackPoint(
            latitude = i32le(f.payload + 4) / 1e7,
            longitude = i32le(f.payload + 8) / 1e7,
            altitudeM = i32le(f.payload + 12) / 1000.0,
        )
    }
