package borg.trikeshed.userspace.network

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The address grammar's two productions for a link and a subnet. */
class MacPrefixGrammarTest {
    @Test
    fun macTakesSixHexOctets() {
        assertEquals("52550a000202", parseWhole("52:55:0a:00:02:02") { mac() }!!.toSeries().hex)
        assertEquals("ffffffffffff", parseWhole("FF:ff:Ff:fF:ff:ff") { mac() }!!.toSeries().hex)
        assertEquals("020000000a01", parseWhole(" 2:0:0:0:a:1 ") { mac() }!!.toSeries().hex)
        for (text in s_["", "52:55:0a:00:02", "52:55:0a:00:02:02:01", "52:55:0a:00:02:", ":52:55:0a:00:02:02", "52:55:0a:00:02:0g",
            "525:5:0a:00:02:02", "52-55-0a-00-02-02", "52550a000202"].view) {
            assertNull(parseWhole(text) { mac() }, text)
        }
    }

    @Test
    fun aHexdigitIsAsciiAsADigitIs() {
        // Arabic-Indic 52, fullwidth 52, a fullwidth A, Tamil 1: digits to Char.digitToIntOrNull, none to this grammar.
        for (text in s_["٥٢:55:0a:00:02:02", "５２:55:0a:00:02:02", "52:55:0Ａ:00:02:02", "௧:0:0:0:0:1"].view) {
            assertNull(parseWhole(text) { mac() }, text)
        }
        assertNull(parseWhole("１") { hex8() })
        assertNull(parseWhole("2001:db8::１") { ipv6() })
        assertEquals("20010db8000000000000000000000001", parseWhole("2001:db8::1") { ipv6() }!!.toSeries().hex)
        assertNull(parseWhole("10.0.2.15/８") { prefix() })
    }

    @Test
    fun prefixIsAnAddressAndItsBits() {
        val subnet = parseWhole("10.0.2.15/24") { prefix() }!!
        assertEquals("0a00020f", subnet.a.toSeries().hex)
        assertEquals(24, subnet.b)
        assertEquals(0, parseWhole("0.0.0.0/0") { prefix() }!!.b)
        assertEquals(8, parseWhole("10.0.0.0/8") { prefix() }!!.b)
        assertEquals(8, parseWhole("10.0.0.0/08") { prefix() }!!.b)
        assertEquals(30, parseWhole("10.0.2.12/30") { prefix() }!!.b)
        assertEquals(31, parseWhole("10.0.2.14/31") { prefix() }!!.b)
        assertEquals(32, parseWhole("10.0.2.15/32") { prefix() }!!.b)
        assertEquals(32, parseWhole("10.0.2.15") { prefix() }!!.b)
        for (text in s_["10.0.2.15/33", "10.0.2.15/", "10.0.2.15/-1", "10.0.2.15/024", "10.0.2/24", "/24", "10.0.2.15/2 4", "10.0.2.15/24/8"].view) {
            assertNull(parseWhole(text) { prefix() }, text)
        }
    }

    @Test
    fun aProductionThatRefusesLeavesThePositionWhereItWas() {
        val subnet = CharSeries("10.0.2.15/33")
        assertNull(subnet.prefix())
        assertEquals(0, subnet.pos)
        val link = CharSeries("52:55:0a:00:02:")
        assertNull(link.mac())
        assertEquals(0, link.pos)
        // A production takes what it can read and leaves the rest where it stopped; parseWhole is what refuses a remainder.
        val followed = CharSeries("52:55:0a:00:02:02,10.0.2.15/24")
        assertEquals("52550a000202", followed.mac()!!.toSeries().hex)
        assertEquals(17, followed.pos)
    }

    @Test
    fun aListOfPrefixesKeepsEachAddressAndItsBits() {
        val prefixes = parseWhole("10.0.0.0/8,10.0.2.0/24,10.0.2.12/30,10.0.2.15") { list { prefix() } }!!
        assertEquals("0a000000/8 0a000200/24 0a00020c/30 0a00020f/32", (prefixes α { "${it.a.toSeries().hex}/${it.b}" }).view.joinToString(" "))
    }
}
