package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** NARS surface text coerced to CLIF, then read back by Confix (LogicSyntax.CLIF). */
class NarsToClifTest {

    @Test fun inheritanceIsAPairWithSubjectAndPredicate() {
        val b = NarsToClif.coerce("<cat --> animal>")
        assertEquals("(Inheritance cat animal)", b.clif)
        assertEquals(listOf("subject", "predicate"), b.roles.view.toList())
        assertEquals("Pair", b.arityName)
        assertEquals(1f, b.truth.frequency, 1e-4f)
        assertEquals(0.9f, b.truth.confidence, 1e-4f)
    }

    @Test fun truthSuffixIsReadInBothForms() {
        assertEquals(0.8f, NarsToClif.coerce("<a --> b> {0.8 0.6}").truth.frequency, 1e-4f)
        assertEquals(0.6f, NarsToClif.coerce("<a --> b> {0.8 0.6}").truth.confidence, 1e-4f)
        assertEquals(0.7f, NarsToClif.coerce("<a --> b> %0.3;0.7%").truth.confidence, 1e-4f)
    }

    @Test fun implicationAndSimilarityNameTheirRoles() {
        val imp = NarsToClif.coerce("<rain ==> wet>")
        assertEquals("(Implication rain wet)", imp.clif)
        assertEquals(listOf("premise", "conclusion"), imp.roles.view.toList())
        val sim = NarsToClif.coerce("<a <-> b>")
        assertEquals("(Similarity a b)", sim.clif)
        assertEquals(listOf("left", "right"), sim.roles.view.toList())
    }

    @Test fun productTermsNest() {
        val b = NarsToClif.coerce("<(*, a, b) --> c>")
        assertEquals("(Inheritance (Product a b) c)", b.clif)
        assertEquals("Pair", b.arityName)
    }

    @Test fun aTermWithSpacesIsQuoted() {
        assertEquals("(Inheritance 'black bird' bird)", NarsToClif.coerce("<black bird --> bird>").clif)
    }

    @Test fun everyCoercedFormScansThroughConfix() {
        for (text in listOf("<cat --> animal>", "<rain ==> wet>", "<a <-> b>", "<(*, a, b) --> c>",
                           "<black bird --> bird>", "<a =/> b>", "<a =|> b>", "<a <=> b>")) {
            val b = NarsToClif.coerce(text)
            assertTrue(NarsToClif.validate(b).size >= 1, "$text -> ${b.clif}")
        }
    }

    @Test fun unreadableTextIsRefused() {
        for (text in listOf("", "cat", "<a>", "<a --> >", "(a)")) {
            assertFailsWith<IllegalArgumentException>(text) { NarsToClif.coerce(text) }
        }
    }
}
