package borg.trikeshed.ontology

import borg.trikeshed.lib.view
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Parity with mlnix: the same three KIF files through TrikeShed's classifier and through mlir-nix's
 * kif-masks pipeline (test/mlir/kif-masks.mlir), whose CHECK numbers are sumo.nix's own evaluation
 * (mlir-nix/test/kif/masks-oracle.nix, reproduced here with nix-instantiate).
 *
 * The oracle's class list, with the number of classes disjoint from each:
 *   ?C Agent Animal Canine CognitiveAgent Dog Hominid Human Mammal Oak Organism Plant Primate SentientAgent Tree Vertebrate
 *   [4, 0, 4, 7, 1, 7, 6, 7, 4, 10, 0, 10, 6, 0, 10, 4]   (sum 80, the oracle's disjoint links)
 *
 * The one divergence, measured on both sides: sumo.nix keeps a KIF variable as a string, so it is a
 * class name there - `(subclass ?C Mammal)` makes ?C one, `(partition Agent ?X CognitiveAgent)`
 * gives ?X a mask of its own - while TrikeShed's projection treats an atom starting with `?` as a
 * variable and drops it. So sumo.nix's per-class number is TrikeShed's plus the variables in it:
 * ?X for CognitiveAgent and Human, ?C for Plant, Tree and Oak.
 */
class SumoParityTest {
    /** sumo.nix's class list, in its order, and its disjoint-mask size for each. */
    private val oracle = listOf(
        "?C" to 4, "Agent" to 0, "Animal" to 4, "Canine" to 7, "CognitiveAgent" to 1, "Dog" to 7,
        "Hominid" to 6, "Human" to 7, "Mammal" to 4, "Oak" to 10, "Organism" to 0, "Plant" to 10,
        "Primate" to 6, "SentientAgent" to 0, "Tree" to 10, "Vertebrate" to 4,
    )

    /** The variables in each class's sumo.nix mask (sumo.nix's own mask function, printed by name). */
    private val variableEntries = mapOf("CognitiveAgent" to 1, "Human" to 1, "Plant" to 1, "Tree" to 1, "Oak" to 1)

    private fun classifier(): SumoClassifier? {
        val dir = File("../mlir-nix/test/kif")
        if (!dir.isDirectory) return null
        val text = listOf("taxonomy-a.kif", "taxonomy-b.kif", "taxonomy-c.kif")
            .joinToString("\n") { File(dir, it).readText() }
        return SumoClassifier.parse(text)
    }

    @Test
    fun disjointMasksAgreeWithSumoNixOnceItsVariablesAreRemoved() {
        val classifier = classifier() ?: run {
            println("SumoParityTest: no ../mlir-nix checkout beside this one; not run")
            return
        }
        val mismatches = oracle.filter { it.first != "?C" }.mapNotNull { (name, expected) ->
            val actual = classifier.mask(name, SumoMask.DISJOINT).cardinality
            val want = expected - (variableEntries[name] ?: 0)
            if (actual == want) null else "$name: sumo.nix $expected - ${variableEntries[name] ?: 0} variable(s) = $want, TrikeShed $actual"
        }
        assertEquals(emptyList(), mismatches)
        val total = oracle.filter { it.first != "?C" }.sumOf { (name, expected) ->
            expected - (variableEntries[name] ?: 0)
        }
        assertEquals(80 - 4 - variableEntries.values.sum(), total,
            "the oracle's disjoint links, less ?C's own row and every variable entry")
    }

    @Test
    fun everyClassSumoNixListsIsOneAndTheExtraOnesAreOnlyClassPositionTerms() {
        val classifier = classifier() ?: run {
            println("SumoParityTest: no ../mlir-nix checkout beside this one; not run")
            return
        }
        val listed = oracle.map { it.first }.filter { it != "?C" }
        assertTrue(listed.all { classifier.isClass(it) }, "every class sumo.nix lists is a class")
        assertFalse(classifier.isClass("?C"), "a variable is no class to TrikeShed; sumo.nix keeps the string")
        val extra = classifier.terms.view.filter { classifier.isClass(it) }.toList().toSet() - listed.toSet()
        assertEquals(setOf("Fungus", "Pet", "Philosopher"), extra,
            "sumo.nix's `classes` lists declared classes; TrikeShed also counts a class that only appears in " +
                "class position (Pet as an instance's type, Fungus as a partition part, Philosopher as a domain)")
    }
}
