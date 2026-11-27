package borg.trikeshed.userspace.nio.channels.spi

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** A sockaddr_un holds a 107-byte name and its NUL; the limit is in bytes, not characters. */
class SockaddrUnixTest {
    @Test
    fun aNameHoldsAtMost107Bytes() {
        assertNotNull(sockaddrUnix("a".repeat(107)))
        assertNull(sockaddrUnix("a".repeat(108)))
        assertNotNull(sockaddrUnix("é".repeat(53)))
        assertNull(sockaddrUnix("é".repeat(60)))
    }
}
