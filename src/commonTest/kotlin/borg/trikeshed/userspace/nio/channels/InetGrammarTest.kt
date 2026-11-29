package borg.trikeshed.userspace.nio.channels

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The network address grammar PRELOAD.md states, production by production. */
class InetGrammarTest {
    fun hex(octets: ByteArray) = octets.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    @Test
    fun portsKeepTheirBounds() {
        assertEquals(0, parseWhole("0") { port() })
        assertEquals(65535, parseWhole("65535") { port() })
        assertEquals(80, parseWhole("00080") { port() })
        assertEquals(80, parseWhole("  80 ") { port() })
        assertNull(parseWhole("65536") { port() })
        assertNull(parseWhole("123456") { port() })
        assertNull(parseWhole("") { port() })
        assertNull(parseWhole("8o") { port() })
    }

    @Test
    fun portRangesRunLowToHigh() {
        assertEquals(10000..48999, parseWhole("10000-48999") { portRange() })
        assertEquals(80..80, parseWhole("80") { portRange() })
        assertNull(parseWhole("80-79") { portRange() })
        assertNull(parseWhole("80-") { portRange() })
        assertNull(parseWhole("80-65536") { portRange() })
    }

    @Test
    fun ipv4TakesFourOctets() {
        assertEquals("c0a832c9", hex(parseWhole("192.168.50.201") { ipv4() }!!))
        assertNull(parseWhole("256.1.1.1") { ipv4() })
        assertNull(parseWhole("1.2.3") { ipv4() })
        assertNull(parseWhole("1.2.3.4.5") { ipv4() })
        assertNull(parseWhole("1.2.3.") { ipv4() })
        assertNull(parseWhole("1.2.3.0004") { ipv4() })
    }

    @Test
    fun ipv4RangeRunsTheLastOctetToTheSecond() {
        val range = parseWhole("192.168.50.201-208") { ipv4Range() }!!
        assertEquals(8, range.size)
        assertEquals("c0a832c9", hex(range[0]))
        assertEquals("c0a832d0", hex(range[7]))
        assertEquals(1, parseWhole("10.0.0.1") { ipv4Range() }!!.size)
        assertNull(parseWhole("192.168.50.201-200") { ipv4Range() })
        assertNull(parseWhole("192.168.50.201-256") { ipv4Range() })
    }

    @Test
    fun ipv6ReadsRfc4291Text() {
        assertEquals("00000000000000000000000000000000", hex(parseWhole("::") { ipv6() }!!))
        assertEquals("00000000000000000000000000000001", hex(parseWhole("::1") { ipv6() }!!))
        assertEquals("00010000000000000000000000000000", hex(parseWhole("1::") { ipv6() }!!))
        assertEquals("20010db8000000000000000000000001", hex(parseWhole("2001:db8::1") { ipv6() }!!))
        assertEquals("20010db800000000000000000000000a", hex(parseWhole("2001:DB8::A") { ipv6() }!!))
        assertEquals("00010002000300040005000600070008", hex(parseWhole("1:2:3:4:5:6:7:8") { ipv6() }!!))
        assertEquals("00000000000000000000ffffc0a83201", hex(parseWhole("::ffff:192.168.50.1") { ipv6() }!!))
        assertEquals("00010002000300040005000601020304", hex(parseWhole("1:2:3:4:5:6:1.2.3.4") { ipv6() }!!))
    }

    @Test
    fun ipv6RefusesWhatTheRfcRefuses() {
        for (text in _l["1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9", "1::2::3", ":1:2:3:4:5:6:7", "1:2:3:4:5:6:7:", "12345::", "g::",
            "1:2:3:4:5:6:7:8::", ":::", "::ffff:1.2.3.4.5", "1:2:3:4:5:6:7:1.2.3.4"]) {
            assertNull(parseWhole(text) { ipv6() }, text)
        }
    }

    @Test
    fun endpointsPutTheIpv6InBrackets() {
        val v4 = parseWhole("127.0.0.1:3000") { endpoint() }!!
        assertEquals("7f000001", hex(v4.a))
        assertEquals(3000, v4.b)
        val v6 = parseWhole("[::1]:3001") { endpoint() }!!
        assertEquals("00000000000000000000000000000001", hex(v6.a))
        assertEquals(3001, v6.b)
        assertNull(parseWhole("::1:3001") { endpoint() })
        assertNull(parseWhole("[::1]") { endpoint() })
        assertNull(parseWhole("1.2.3.4:65536") { endpoint() })
        assertNull(parseWhole("1.2.3.4:") { endpoint() })
    }

    @Test
    fun listsAndSctpEndpoints() {
        val pair = parseWhole("127.0.0.1:3000,[::1]:3001") { list { endpoint() } }!!
        assertEquals(_l[3000, 3001], (pair α { it.b }).toList())
        assertNull(parseWhole("127.0.0.1:3000,") { list { endpoint() } })
        val multihomed = parseWhole("10.0.0.1,[2001:db8::1]:9899") { sctpEndpoint() }!!
        assertEquals(_l["0a000001", "20010db8000000000000000000000001"], (multihomed.a α { hex(it) }).toList())
        assertEquals(9899, multihomed.b)
        assertNull(parseWhole("10.0.0.1,[2001:db8::1]") { sctpEndpoint() })
    }

    @Test
    fun sockaddrPicksTheFamilyBySize() {
        val v4 = parseWhole("127.0.0.1:3000") { endpoint() }!!.sockaddr
        assertEquals(16, v4.size)
        assertEquals(SocketDomain.AF_INET.posix.toByte(), v4[0])
        assertEquals(0x0B.toByte(), v4[2])
        assertEquals(0xB8.toByte(), v4[3])
        val v6 = parseWhole("[::1]:3001") { endpoint() }!!.sockaddr
        assertEquals(28, v6.size)
        assertEquals(SocketDomain.AF_INET6.posix.toByte(), v6[0])
    }
}
