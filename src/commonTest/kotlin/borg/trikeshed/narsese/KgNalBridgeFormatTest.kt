package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import kotlin.test.*

/** `bridgeToRules` promises: a recognized format whose statements cannot cross refuses; only an unrecognized one is empty. */
class KgNalBridgeFormatTest {
    private val jsonLd = """{"@context":{},"value":"subject"}"""
    private val tripletJson = """[{"subject":"s","predicate":"p","object":"o"}]"""
    private val rdfXml = "<rdf:RDF></rdf:RDF>"

    @Test fun aRecognizedFormatTheBridgeCannotCrossIsRefusedNotEmptied() {
        for ((format, text) in _l[KgFormat.JSON_LD j jsonLd, KgFormat.TRIPLET_JSON j tripletJson, KgFormat.RDF_XML j rdfXml]) {
            assertEquals(format, KgNalBridge.sniff(text))
            assertFailsWith<IllegalArgumentException>(format.name) { KgNalBridge.bridge(text) }
            assertFailsWith<IllegalArgumentException>(format.name) { KgNalBridge.bridgeToRules(text) }
        }
    }

    @Test fun anUnrecognizedFormatCrossesAsNothing() {
        assertNull(KgNalBridge.sniff("unrecognized prose"))
        assertEquals(0, KgNalBridge.bridge("unrecognized prose").size)
        assertEquals(0, KgNalBridge.bridgeToRules("unrecognized prose").size)
    }

    @Test fun theFormatsTheBridgeCanCrossStillCross() {
        assertEquals(1, KgNalBridge.bridge("(pays Tenant Landlord)").size)
        assertEquals(1, KgNalBridge.bridge("<urn:s> <urn:p> <urn:o> .").size)
        assertEquals(1, KgNalBridge.bridgeToRules("(causes Rain Flood)").size)
    }
}
