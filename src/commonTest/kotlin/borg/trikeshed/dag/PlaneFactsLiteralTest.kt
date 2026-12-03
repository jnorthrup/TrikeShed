package borg.trikeshed.dag

import borg.trikeshed.job.ContentId
import borg.trikeshed.rdf.RdfTerm
import borg.trikeshed.rdf.RdfVocab
import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The RDF projection of a fact types each number it holds: an integer as xsd:integer, a fraction as xsd:double. On Kotlin/JS `is Int` is true of a
 * fraction, a number beyond the Int range, NaN and an infinity, and a field of 0.5 was projected as `"0.5"^^xsd:integer`.
 */
class PlaneFactsLiteralTest {
    private val integer = RdfVocab.XSD + "integer"
    private val double = RdfVocab.XSD + "double"

    private fun literals(fields: Map<String, Any?>): Map<String, RdfTerm.Literal> {
        val fact = PlaneFacts.fact("p", "f", fields, ContentId.of(byteArrayOf(1)))
        val byPredicate = fields.keys.associateBy { PlaneFacts.fieldIri(it) }
        val triples = PlaneFacts.toTriples(fact)
        return (0 until triples.size).associate { i -> val t = triples[i]; byPredicate.getValue(t.p) to (t.o as RdfTerm.Literal) }
    }

    @Test
    fun anIntegerIsAnIntegerAndAFractionIsADouble() {
        val lit = literals(mapOf(
            "whole" to 7, "negative" to -3, "zero" to 0, "max" to Int.MAX_VALUE, "min" to Int.MIN_VALUE, "long" to (1L shl 40), "longMax" to Long.MAX_VALUE,
            "half" to 0.5, "tenth" to 0.1, "negativeHalf" to -2.5, "pi" to 3.14, "beyondInt" to 4294967296.5, "ten" to 1e10, "huge" to 1e300,
            "nan" to Double.NaN, "up" to Double.POSITIVE_INFINITY, "down" to Double.NEGATIVE_INFINITY,
        ))
        for (name in listOf("whole", "negative", "zero", "max", "min", "long", "longMax")) assertEquals(integer, lit.getValue(name).datatype, name)
        for (name in listOf("half", "tenth", "negativeHalf", "pi", "beyondInt", "ten", "huge", "nan", "up", "down")) assertEquals(double, lit.getValue(name).datatype, name)
        assertEquals("0.5", lit.getValue("half").lexical)
        assertEquals("-2.5", lit.getValue("negativeHalf").lexical)
        assertEquals("7", lit.getValue("whole").lexical)
    }

    @Test
    fun theOtherScalarsAreProjectedAsTheyWere() {
        val lit = literals(mapOf("flag" to true, "text" to "t", "id" to ContentId.of(byteArrayOf(2))))
        assertEquals(RdfVocab.XSD + "boolean", lit.getValue("flag").datatype)
        assertEquals("true", lit.getValue("flag").lexical)
        assertEquals(null, lit.getValue("text").datatype)
        assertEquals("t", lit.getValue("text").lexical)
        assertEquals(null, lit.getValue("id").datatype)
    }
}
