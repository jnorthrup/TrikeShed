package borg.trikeshed.drone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** MAVLink v1/v2 frames and the GLOBAL_POSITION_INT track. */
class MavlinkTest {
    private fun i32le(v: Int): ByteArray = ByteArray(4) { k -> (v shr (8 * k)).toByte() }

    private fun v1(messageId: Int, sequence: Int, payload: ByteArray): ByteArray =
        byteArrayOf(0xFE.toByte(), payload.size.toByte(), sequence.toByte(), 1, 1, messageId.toByte()) +
            payload + byteArrayOf(0, 0)

    private fun v2(messageId: Int, sequence: Int, payload: ByteArray, incompat: Int = 0): ByteArray =
        byteArrayOf(0xFD.toByte(), payload.size.toByte(), incompat.toByte(), 0, sequence.toByte(), 1, 1) +
            byteArrayOf((messageId and 0xff).toByte(), ((messageId shr 8) and 0xff).toByte(), ((messageId shr 16) and 0xff).toByte()) +
            payload + byteArrayOf(0, 0) + (if (incompat and 0x01 != 0) ByteArray(13) else ByteArray(0))

    /** GLOBAL_POSITION_INT: time, lat, lon, alt, relative alt, vx, vy, vz, hdg (36 bytes). */
    private fun position(lat: Int, lon: Int, alt: Int): ByteArray =
        i32le(0) + i32le(lat) + i32le(lon) + i32le(alt) + ByteArray(20)

    @Test
    fun notMavlinkIsEmpty() {
        assertEquals(emptyList(), ByteArray(0).mavlinkFrames())
        assertEquals(emptyList(), "GIF89a".encodeToByteArray().mavlinkFrames())
        // a frame cut short
        assertEquals(emptyList(), v1(33, 0, position(1, 2, 3)).copyOf(6).mavlinkFrames())
    }

    @Test
    fun v1AndV2FramesWalkByLength() {
        val heartbeat = ByteArray(9)
        val stream = v1(0, 1, heartbeat) + v2(33, 2, position(1, 2, 3)) + v1(24, 3, ByteArray(30))
        val frames = stream.mavlinkFrames()
        assertEquals(listOf(1, 2, 1), frames.map { it.version })
        assertEquals(listOf(0, 33, 24), frames.map { it.messageId })
        assertEquals(listOf(1, 2, 3), frames.map { it.sequence })
        assertEquals(listOf(9, 36, 30), frames.map { it.payloadSize })
    }

    @Test
    fun aSignedV2FrameKeepsTheWalkInStep() {
        val signed = v2(33, 1, position(10, 20, 30), incompat = 0x01)
        val after = v1(0, 2, ByteArray(9))
        val frames = (signed + after).mavlinkFrames()
        assertEquals(listOf(33, 0), frames.map { it.messageId })
        assertEquals(listOf(1, 2), frames.map { it.sequence })
    }

    @Test
    fun theTrackIsThePositionPointsInOrder() {
        val stream = v1(0, 0, ByteArray(9)) +
            v2(33, 1, position(473977418, -1220321914, 125_000)) +
            v1(33, 2, position(473977500, -1220322000, 126_500))
        val track = stream.droneTrack()
        assertEquals(2, track.size)
        assertEquals(47.3977418, track[0].latitude, 1e-9)
        assertEquals(-122.0321914, track[0].longitude, 1e-9)
        assertEquals(125.0, track[0].altitudeM, 1e-9)
        assertEquals(126.5, track[1].altitudeM, 1e-9)
        assertTrue(track[1].latitude > track[0].latitude)
    }

    @Test
    fun aShortPositionPayloadIsNotAPoint() {
        val stream = v1(33, 0, ByteArray(8))
        assertEquals(1, stream.mavlinkFrames().size)
        assertEquals(emptyList(), stream.droneTrack())
    }
}
