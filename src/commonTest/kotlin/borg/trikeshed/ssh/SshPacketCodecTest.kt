package borg.trikeshed.ssh

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * One direction of the RFC 4253 binary packet protocol, per negotiated cipher and MAC: a sealed body opens back,
 * the length is readable from a prefix and from every fragment of it, a tampered byte does not authenticate, and
 * the sequence number is where the cipher says it is. Each direction has its own codec, as a connection does.
 */
class SshPacketCodecTest {
    val keyBytes = ByteArray(64) { (it * 11 + 3).toByte() }
    val ivBytes = ByteArray(16) { (it * 5 + 1).toByte() }
    val macBytes = ByteArray(64) { (it * 7 + 2).toByte() }

    fun codec(cipher: String, mac: String): SshPacketCodec = SshAlgorithms.codec(
        cipher, mac,
        keyBytes.copyOf(SshAlgorithms.keyLength(cipher)),
        ivBytes.copyOf(SshAlgorithms.ivLength(cipher)),
        if (mac.isEmpty()) ByteArray(0) else macBytes.copyOf(SshAlgorithms.macKeyLength(mac)),
    )

    /** A sender and a receiver of one direction: the same key material, each advancing on its own packets. */
    fun direction(cipher: String, mac: String): Pair<SshPacketCodec, SshPacketCodec> = codec(cipher, mac) to codec(cipher, mac)

    fun combinations(): List<Pair<String, String>> = SshAlgorithms.cipher.flatMap { cipher ->
        if (SshAlgorithms.aead(cipher)) listOf(cipher to "") else SshAlgorithms.mac.map { cipher to it }
    }

    /** A body the codec's own framing accepts: at least 6 bytes (padding_length, one payload byte, four of padding), padded to its block. */
    fun body(codec: SshPacketCodec, wanted: Int): ByteArray {
        var size = maxOf(wanted, 6)
        val step = codec.align
        if (codec.lengthAligned) while ((4 + size) % step != 0) size++
        else while (size % step != 0) size++
        return ByteArray(size) { (it * 13 + size).toByte() }
    }

    val wanted = listOf(6, 7, 8, 15, 16, 17, 63, 64, 65, 1000)

    @Test fun everyCodecSealsAndOpens() {
        for ((cipher, mac) in combinations()) for (size in wanted) {
            val (sender, receiver) = direction(cipher, mac)
            val body = body(sender, size)
            val wire = sender.seal(7, body)
            assertEquals(wire.size, receiver.total(7, wire, wire.size), "$cipher $mac ${body.size}")
            assertContentEquals(body, receiver.open(7, wire, wire.size), "$cipher $mac ${body.size}")
        }
    }

    @Test fun theLengthIsReadableFromAnyPrefix() {
        for ((cipher, mac) in combinations()) {
            val (sender, _) = direction(cipher, mac)
            val wire = sender.seal(0, body(sender, 40))
            for (have in 0 until wire.size) {
                val (_, receiver) = direction(cipher, mac)
                val total = receiver.total(0, wire, have)
                if (have < 4) assertEquals(0, total, "$cipher $mac at $have")
                else if (cipher.startsWith("aes") && !cipher.contains("gcm") && !mac.endsWith("-etm@openssh.com") && have < 16) assertEquals(0, total, "$cipher $mac at $have")
                else assertEquals(wire.size, total, "$cipher $mac at $have")
            }
        }
    }

    @Test fun aTamperedPacketDoesNotAuthenticate() {
        for ((cipher, mac) in combinations()) {
            val (sender, _) = direction(cipher, mac)
            val wire = sender.seal(9, body(sender, 50))
            for (at in listOf(wire.size - 1, wire.size / 2, 4, 5)) {
                val tampered = wire.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
                val (_, receiver) = direction(cipher, mac)
                val opened = runCatching {
                    receiver.total(9, tampered, tampered.size)
                    receiver.open(9, tampered, tampered.size)
                }
                assertTrue(opened.getOrNull() == null || opened.isFailure, "$cipher $mac: byte $at of ${wire.size} authenticated")
            }
        }
    }

    @Test fun theSequenceNumberIsInTheCipherWhereTheSpecPutsIt() {
        for ((cipher, mac) in combinations()) {
            val (sender, _) = direction(cipher, mac)
            val body = body(sender, 20)
            val wire = sender.seal(5, body)
            val (_, receiver) = direction(cipher, mac)
            receiver.total(5, wire, wire.size)
            if (cipher.contains("gcm")) {
                // RFC 5647: the GCM nonce is the IV and the invocation counter, not the sequence number.
                assertContentEquals(body, receiver.open(6, wire, wire.size))
            } else {
                assertNull(receiver.open(6, wire, wire.size), "$cipher $mac accepted the wrong sequence")
            }
        }
    }

    @Test fun consecutivePacketsKeepTheirStateInStep() {
        for ((cipher, mac) in combinations()) {
            val (sender, receiver) = direction(cipher, mac)
            for (sequence in 0 until 5) {
                val body = body(sender, 33 + sequence)
                val wire = sender.seal(sequence, body)
                assertEquals(wire.size, receiver.total(sequence, wire, wire.size), "$cipher $mac packet $sequence")
                assertContentEquals(body, receiver.open(sequence, wire, wire.size), "$cipher $mac packet $sequence")
            }
        }
    }

    @Test fun theAlignmentFlagsMatchTheFraming() {
        assertTrue(SshNoneCodec.lengthAligned)
        assertTrue(codec("aes128-ctr", "hmac-sha2-256").lengthAligned)
        assertFalse(codec("aes128-ctr", "hmac-sha2-256-etm@openssh.com").lengthAligned)
        assertFalse(codec("aes128-gcm@openssh.com", "").lengthAligned)
        assertFalse(codec("chacha20-poly1305@openssh.com", "").lengthAligned)
        assertEquals(8, SshNoneCodec.align)
        assertEquals(16, codec("aes128-ctr", "hmac-sha2-256").align)
    }

    @Test fun theBareCodecFramesAndBounds() {
        val body = ByteArray(13) { it.toByte() }
        val wire = SshNoneCodec.seal(0, body)
        assertEquals(4 + body.size, wire.size)
        assertEquals(wire.size, SshNoneCodec.total(0, wire, 4))
        assertEquals(0, SshNoneCodec.total(0, wire, 3))
        assertContentEquals(body, SshNoneCodec.open(0, wire, wire.size))
        assertFailsWith<SshException> { SshNoneCodec.total(0, byteArrayOf(0, 0, 0, 4), 4) }
        assertFailsWith<SshException> { SshNoneCodec.total(0, byteArrayOf(0, 4, 0, 1), 4) }
    }
}
