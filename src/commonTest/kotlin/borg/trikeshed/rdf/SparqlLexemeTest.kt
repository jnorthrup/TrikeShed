package borg.trikeshed.rdf

import borg.trikeshed.parse.reifyStrict
import kotlin.test.*

/** A store holds a number as the lexeme it was written with: what reads it must still order numbers as numbers, and find a quote or a backslash where one was written. */
class SparqlLexemeTest {
    private val ns = RdfVocab.FORGE
    private fun term(local: String) = "<$ns$local>"
    private fun integer(n: Int) = "\"$n\"^^<${RdfVocab.XSD}integer>"

    private val store = QuadStore().apply {
        add("<urn:zed>", term("age"), integer(100)); add("<urn:zed>", term("name"), "\"Zed\"")
        add("<urn:amy>", term("age"), integer(9)); add("<urn:amy>", term("name"), "\"Amy\"")
        add("<urn:bob>", term("age"), integer(30)); add("<urn:bob>", term("name"), "\"a \\\"b\\\" c\\\\d\"")
        add("<urn:zed>", term("knows"), "<urn:amy>")
        add("<urn:amy>", term("knows"), "<urn:bob>")
    }

    private fun rows(text: String): List<List<String>> {
        val reply = SparqlSurface(store).answer(text, emptyList(), emptyList(), "json", "")
        assertEquals(200, reply.status, reply.body)
        val results = (reifyStrict(reply.body) as Map<*, *>)["results"] as Map<*, *>
        return (results["bindings"] as List<*>).map { row ->
            (row as Map<*, *>).entries.sortedBy { it.key.toString() }.map { (_, v) -> (v as Map<*, *>)["value"].toString() }
        }
    }

    private val pairs = "?a <${ns}knows> ?b . ?a <${ns}age> ?x . ?b <${ns}age> ?y ."

    @Test fun twoVariablesOrderAsNumbersWhenBothAreNumbers() {
        assertEquals(listOf(listOf("urn:zed", "urn:amy")), rows("SELECT ?a ?b WHERE { $pairs FILTER(?x > ?y) }"))
        assertEquals(listOf(listOf("urn:amy", "urn:bob")), rows("SELECT ?a ?b WHERE { $pairs FILTER(?x < ?y) }"))
    }

    @Test fun twoVariablesOrderAsTextWhenTheyAreNot() {
        val names = "?a <${ns}knows> ?b . ?a <${ns}name> ?x . ?b <${ns}name> ?y ."
        assertEquals(listOf(listOf("urn:zed", "urn:amy")), rows("SELECT ?a ?b WHERE { $names FILTER(?x > ?y) }"))
        assertEquals(listOf(listOf("urn:amy", "urn:bob")), rows("SELECT ?a ?b WHERE { $names FILTER(?x < ?y) }"))
    }

    @Test fun minAndMaxAreTheNumberOfNumbers() {
        assertEquals(listOf(listOf("100.0", "9.0")), rows("SELECT (MIN(?x) AS ?lo) (MAX(?x) AS ?hi) WHERE { ?a <${ns}age> ?x }"))
    }

    @Test fun minAndMaxAreTheTextOfText() {
        assertEquals(listOf(listOf("a \"b\" c\\d", "Amy")), rows("SELECT (MIN(?n) AS ?lo) (MAX(?n) AS ?hi) WHERE { ?a <${ns}name> ?n }"))
    }

    @Test fun aNeedleWithAQuoteOrABackslashIsFoundAsItWasWritten() {
        val written = listOf(listOf("a \"b\" c\\d"))
        assertEquals(written, rows("SELECT ?n WHERE { ?a <${ns}name> ?n . FILTER(CONTAINS(?n, \"\\\"b\\\"\")) }"))
        assertEquals(written, rows("SELECT ?n WHERE { ?a <${ns}name> ?n . FILTER(STRSTARTS(?n, \"a \\\"b\")) }"))
        assertEquals(written, rows("SELECT ?n WHERE { ?a <${ns}name> ?n . FILTER(STRENDS(?n, \"c\\\\d\")) }"))
    }
}
