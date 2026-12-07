package borg.trikeshed.rdf

import borg.trikeshed.parse.jsonOf
import borg.trikeshed.parse.reifyStrict
import kotlin.test.*

/** The Cypher front end answers what its documentation says, over a store read as a property graph: a label is an rdf:type, a relationship a predicate between nodes, a property a predicate to a literal. */
class CypherSurfaceTest {
    private val ns = RdfVocab.FORGE
    private fun term(local: String) = "<$ns$local>"
    private fun integer(n: Int) = "\"$n\"^^<${RdfVocab.XSD}integer>"

    private val store = QuadStore().apply {
        fun node(id: String, label: String, name: String, age: Int?) {
            add("<urn:$id>", "<${RdfVocab.RDF}type>", term(label))
            add("<urn:$id>", term("name"), "\"$name\"")
            if (age != null) add("<urn:$id>", term("age"), integer(age))
        }
        node("alice", "Person", "Alice", 30)
        node("bob", "Person", "Bob", 9)
        node("carol", "Person", "Carol", 41)
        node("dave", "Robot", "Dave", null)
        node("note", "Note", "a \\\"b\\\" c\\\\d", null)
        add("<urn:alice>", term("knows"), "<urn:bob>")
        add("<urn:bob>", term("knows"), "<urn:carol>")
        add("<urn:alice>", term("admires"), "<urn:carol>")
    }

    private fun answer(statement: String): Map<*, *> {
        val reply = CypherSurface(store).handle("POST", "/db/neo4j/tx/commit", emptyMap(),
            """{"statements":[{"statement":${jsonOf(statement)}}]}""")
        assertEquals(200, reply.status, reply.body)
        return reifyStrict(reply.body) as Map<*, *>
    }

    private fun rows(statement: String): List<List<Any?>> {
        val body = answer(statement)
        assertEquals(emptyList<Any?>(), body["errors"], statement)
        return ((body["results"] as List<*>).single() as Map<*, *>).let { result ->
            (result["data"] as List<*>).map { ((it as Map<*, *>)["row"] as List<*>).toList() }
        }
    }

    private fun refusal(statement: String): String =
        ((answer(statement)["errors"] as List<*>).single() as Map<*, *>)["message"] as String

    private fun names(statement: String): List<Any?> = rows(statement).map { it.single() }

    @Test fun aLabelIsATypeAndAPropertyReadJoinsItsOwnPattern() {
        assertEquals(listOf("Alice", "Bob", "Carol"), names("MATCH (p:Person) RETURN p.name ORDER BY p.name"))
    }

    @Test fun aNodeWithoutTheLabelIsNotMatched() {
        assertEquals(listOf("Dave"), names("MATCH (p:Robot) RETURN p.name"))
    }

    @Test fun aNumberComparesAsANumberAndOrdersAsOne() {
        assertEquals(listOf("Carol", "Alice"), names("MATCH (p:Person) WHERE p.age > 28 RETURN p.name ORDER BY p.age DESC"))
    }

    @Test fun aRelationshipIsAPredicateBetweenTwoNodesInEitherDirection() {
        val pairs = listOf(listOf("Alice", "Bob"), listOf("Bob", "Carol"))
        assertEquals(pairs, rows("MATCH (a:Person)-[:knows]->(b:Person) RETURN a.name, b.name ORDER BY a.name"))
        assertEquals(pairs, rows("MATCH (b:Person)<-[:knows]-(a:Person) RETURN a.name, b.name ORDER BY a.name"))
    }

    @Test fun anUntypedRelationshipIsAnyPredicateButTypeToANode() {
        assertEquals(listOf("Bob", "Carol", "Carol"), names("MATCH (a:Person)-->(b) RETURN b.name ORDER BY b.name"))
    }

    @Test fun aPropertyMapMatchesTheLiteral() {
        assertEquals(listOf(9.0), names("MATCH (p:Person {name: \"Bob\"}) RETURN p.age"))
    }

    @Test fun skipAndLimitSlicePastTheOrder() {
        assertEquals(listOf("Bob"), names("MATCH (p:Person) RETURN p.name ORDER BY p.name SKIP 1 LIMIT 1"))
    }

    @Test fun startsEndsAndContainsReadTheText() {
        assertEquals(listOf("Alice"), names("MATCH (p:Person) WHERE p.name STARTS WITH \"A\" RETURN p.name"))
        assertEquals(listOf("Carol"), names("MATCH (p:Person) WHERE p.name ENDS WITH \"ol\" RETURN p.name"))
        assertEquals(listOf("Bob", "Carol"), names("MATCH (p:Person) WHERE p.name CONTAINS \"o\" RETURN p.name ORDER BY p.name"))
    }

    @Test fun andOrNotAndInCombine() {
        assertEquals(listOf("Alice", "Carol"), names("MATCH (p:Person) WHERE p.age >= 30 AND p.age <= 41 RETURN p.name ORDER BY p.name"))
        assertEquals(listOf("Bob", "Carol"), names("MATCH (p:Person) WHERE p.age IN [9, 41] RETURN p.name ORDER BY p.name"))
        assertEquals(listOf("Alice", "Bob"), names("MATCH (p:Person) WHERE NOT p.name = \"Carol\" RETURN p.name ORDER BY p.name"))
        assertEquals(listOf("Alice", "Bob"), names("MATCH (p:Person) WHERE p.age < 26 OR p.name = \"Alice\" RETURN p.name ORDER BY p.name"))
    }

    @Test fun aggregatesGroupByTheOtherItems() {
        assertEquals(listOf(listOf(3.0)), rows("MATCH (p:Person) RETURN count(*)"))
        assertEquals(listOf(listOf(9.0, 41.0, 80.0)), rows("MATCH (p:Person) RETURN min(p.age), max(p.age), sum(p.age)"))
        assertEquals(listOf(listOf("Alice", 2.0), listOf("Bob", 1.0)), rows("MATCH (a:Person)-->(b) RETURN a.name, count(*) ORDER BY a.name"))
    }

    @Test fun distinctNamesTheValuesOnce() {
        assertEquals(listOf("Alice", "Bob"), names("MATCH (a:Person)-->(b) RETURN DISTINCT a.name ORDER BY a.name"))
    }

    @Test fun theColumnsAreNamedAsTheStatementSpellsThem() {
        val result = ((answer("MATCH (p:Person) RETURN p.name AS who, p.age ORDER BY p.age")["results"] as List<*>).single() as Map<*, *>)
        assertEquals(listOf("who", "p.age"), result["columns"])
    }

    @Test fun whatTheSubsetDoesNotCarryIsRefusedByName() {
        assertTrue("relationship variables" in refusal("MATCH (a)-[r:knows]->(b) RETURN a"))
        assertTrue("OPTIONAL" in refusal("OPTIONAL MATCH (a) RETURN a"))
        assertTrue("IS NULL" in refusal("MATCH (p:Person) WHERE p.age IS NULL RETURN p.name"))
        assertTrue("undirected" in refusal("MATCH (a)--(b) RETURN a"))
        assertTrue("alternative" in refusal("MATCH (a)-[:knows|likes]->(b) RETURN a"))
        assertTrue("variable-length" in refusal("MATCH (a)-[:knows*]->(b) RETURN a"))
    }

    @Test fun aStatementThatIsNotCypherIsASyntaxErrorAndTheTransactionStillAnswers() {
        val reply = CypherSurface(store).handle("POST", "/db/neo4j/tx/commit", emptyMap(),
            """{"statements":[{"statement":"MATCH (p:Person RETURN p"},{"statement":"MATCH (p:Robot) RETURN p.name"}]}""")
        assertEquals(200, reply.status)
        val body = reifyStrict(reply.body) as Map<*, *>
        assertEquals(1, (body["errors"] as List<*>).size)
        assertEquals("Neo.ClientError.Statement.SyntaxError", ((body["errors"] as List<*>).single() as Map<*, *>)["code"])
        assertEquals(1, (body["results"] as List<*>).size)
    }

    @Test fun aTransactionIsPostedAndHasStatements() {
        assertEquals(405, CypherSurface(store).handle("GET", "/db/neo4j/tx/commit", emptyMap(), "").status)
        assertEquals(400, CypherSurface(store).handle("POST", "/db/neo4j/tx/commit", emptyMap(), "{}").status)
    }

    @Test fun twoPropertiesOrderAsNumbersWhenBothAreNumbers() {
        assertEquals(listOf(listOf("Alice", "Bob")), rows("MATCH (a:Person)-[:knows]->(b:Person) WHERE a.age > b.age RETURN a.name, b.name"))
        assertEquals(listOf(listOf("Bob", "Carol")), rows("MATCH (a:Person)-[:knows]->(b:Person) WHERE a.age < b.age RETURN a.name, b.name"))
    }

    @Test fun twoPropertiesOrderAsTextWhenTheyAreNot() {
        val ascending = listOf(listOf("Alice", "Bob"), listOf("Bob", "Carol"))
        assertEquals(ascending, rows("MATCH (a:Person)-[:knows]->(b:Person) WHERE a.name < b.name RETURN a.name, b.name ORDER BY a.name"))
        assertEquals(emptyList(), rows("MATCH (a:Person)-[:knows]->(b:Person) WHERE a.name > b.name RETURN a.name, b.name"))
    }

    @Test fun minAndMaxAreTheNumberOfNumbersAndTheTextOfText() {
        assertEquals(listOf(listOf("Alice", "Carol")), rows("MATCH (p:Person) RETURN min(p.name), max(p.name)"))
        assertEquals(listOf(listOf(9.0, 41.0)), rows("MATCH (p:Person) RETURN min(p.age), max(p.age)"))
    }

    @Test fun aNeedleWithAQuoteOrABackslashIsFoundAsItWasWritten() {
        val written = "a \"b\" c\\d"
        assertEquals(listOf(written), names("MATCH (n:Note) WHERE n.name CONTAINS \"\\\"b\\\"\" RETURN n.name"))
        assertEquals(listOf(written), names("MATCH (n:Note) WHERE n.name STARTS WITH \"a \\\"b\" RETURN n.name"))
        assertEquals(listOf(written), names("MATCH (n:Note) WHERE n.name ENDS WITH \"c\\\\d\" RETURN n.name"))
        assertEquals(emptyList(), names("MATCH (n:Note) WHERE n.name CONTAINS \"c\\\\\\\\d\" RETURN n.name"))
    }
}
