package borg.trikeshed.ontology

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The service contract over a small SUMO hyperarchy: B⊑A, C⊑B, D⊑A, E⊑A and B⊑E (B has two parents). */
class OntologyServiceTest {
    private fun service() = SumoOntologyService(
        SumoHyperarchy(
            arrayOf("A", "B", "C", "D", "E"),
            intArrayOf(1, 0, 2, 1, 3, 0, 4, 0, 1, 4),
        ),
    )

    private fun contains(outer: narchy.spacegraph.Disc, inner: narchy.spacegraph.Disc): Boolean =
        hypot(inner.x - outer.x, inner.y - outer.y) + inner.r <= outer.r + 1e-9

    @Test
    fun classifyAndNameAreInverse() {
        val service = service()
        assertEquals(2, service.classify("C"))
        assertEquals("C", service.name(2))
        assertEquals(-1, service.classify("NotAClass"))
        assertFailsWith<IllegalArgumentException> { service.name(-1) }
        assertEquals(5, service.size)
        assertEquals("sumo", service.name)
    }

    @Test
    fun parentsKeepDeclarationOrderAndChildrenNameOrder() {
        val service = service()
        assertEquals(listOf(0, 4), service.parents(1).toList(), "B's parents as the corpus declares them")
        assertEquals(listOf(1, 3, 4), service.children(0).toList(), "A's children in name order")
    }

    @Test
    fun closuresAreTransitiveAndCycleSafe() {
        val service = service()
        assertEquals(setOf(0, 1, 4), service.ancestors(2), "C up through B to A and E, then A again")
        assertEquals(setOf(1, 2, 3, 4), service.descendants(0))
        val cyclic = SumoOntologyService(SumoHyperarchy(arrayOf("X", "Y"), intArrayOf(0, 1, 1, 0)))
        assertEquals(setOf(1), cyclic.ancestors(0), "the class itself is excluded even through a cycle")
        assertEquals(setOf(1), cyclic.descendants(0))
    }

    @Test
    fun pathIsCanonicalRootFirst() {
        val service = service()
        assertEquals(listOf("A", "B", "C"), service.path(2))
        assertEquals(listOf("A"), service.path(0))
    }

    @Test
    fun homeIsStationaryAndNested() {
        val service = service()
        val parent = service.home(listOf("A"))
        val child = service.home(listOf("A", "B"))
        assertTrue(contains(parent, child), "a child's home lies inside its parent's home")
        val rebuilt = service()
        assertEquals(parent, rebuilt.home(listOf("A")), "the same ontology homes a class the same, whatever else is loaded")
        assertEquals(child, rebuilt.home(listOf("A", "B")))
        assertEquals(service.hyperarchy.untyped, service.home(emptyList()))
    }

    @Test
    fun inducedClassHomesInsideItsParentsRoom() {
        val service = service()
        val induced = service.home(listOf("A", "NotAClass"))
        assertTrue(contains(service.hyperarchy.room(0), induced))
        assertTrue(contains(service.hyperarchy.ground, induced))
    }

    @Test
    fun theServiceReadsAKifCorpus() {
        val kif = """
            (subclass Dog Canine)
            (subclass Canine Mammal)
            (subclass Cat Mammal)
        """.trimIndent()
        val service = SumoOntologyService.of(kif)
        assertEquals(4, service.size, "Dog, Canine, Mammal and Cat are all classes")
        assertEquals(setOf("Canine", "Mammal"), service.ancestors(service.classify("Dog")).map { service.name(it) }.toSet(), "Dog up through Canine to Mammal")
        assertEquals(listOf("Mammal", "Canine", "Dog"), service.path(service.classify("Dog")))
        assertEquals(service.home(listOf("Mammal", "Canine")), SumoOntologyService.of(kif).home(listOf("Mammal", "Canine")),
            "the same corpus homes a class the same")
    }
}
