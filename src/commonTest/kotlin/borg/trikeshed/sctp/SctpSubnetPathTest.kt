package borg.trikeshed.sctp

import borg.trikeshed.context.nuid.Subnet
import borg.trikeshed.lib.s_
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SctpSubnetPathTest {
    val paths = s_[
        SctpSubnetPath(Subnet.parse("lan"), "10.0.0.5:9000"),
        SctpSubnetPath(Subnet.parse("lan.localhost"), "127.0.0.1:9000"),
        SctpSubnetPath(Subnet.parse("global"), "203.0.113.1:9000"),
    ]

    @Test fun theInnermostCoveringPathWins() {
        assertEquals("127.0.0.1:9000", paths.pathFor(Subnet.parse("lan.localhost.node1"))?.address)
        assertEquals("10.0.0.5:9000", paths.pathFor(Subnet.parse("lan.other"))?.address)
    }

    @Test fun anOuterScopeReachesItsOwnPath() {
        assertEquals("203.0.113.1:9000", paths.pathFor(Subnet.parse("global.relay"))?.address)
    }

    @Test fun noCoveringPathIsNull() {
        assertNull(s_[SctpSubnetPath(Subnet.parse("lan"), "10.0.0.5:9000")].pathFor(Subnet.parse("global")))
    }

    @Test fun theElementResolvesAPathIndexByScope() {
        val element = SctpElement(paths = paths)
        assertEquals(1, element.pathFor(Subnet.parse("lan.localhost.node1")))
        assertEquals(0, element.pathFor(Subnet.parse("lan.other")))
        assertNull(element.pathFor(Subnet.parse("mesh.foreign")))
    }
}
