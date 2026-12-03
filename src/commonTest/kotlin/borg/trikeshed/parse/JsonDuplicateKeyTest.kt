package borg.trikeshed.parse

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A name repeated in a JSON object: RFC 8259 leaves the behaviour open and every reader in use (JSON.parse, Jackson, Python, PostgreSQL's json and jsonb) answers the last value.
 * The reified map is a [Map]: one entry for a name, its keys a set, and a copy of it the same map.
 */
class JsonDuplicateKeyTest {
    @Test
    fun aRepeatedNameKeepsItsFirstPlaceAndItsLastValue() {
        val map = reifyMap("""{"a":1,"b":2,"a":3}""")
        assertEquals(listOf("a", "b"), map.keys.toList())
        assertEquals(2, map.size)
        assertEquals(3.0, map["a"])
        assertEquals(2.0, map["b"])
        assertEquals(listOf(3.0, 2.0), map.values.toList())
        assertEquals(listOf("a" to 3.0, "b" to 2.0), map.entries.map { it.key to it.value })
    }

    @Test
    fun theMapIsWhatACopyOfItIs() {
        for (text in listOf("""{"a":1,"a":2}""", """{"a":1,"b":2,"a":3,"b":4}""", """{"x":null,"x":1,"y":2}""")) {
            val map = reifyMap(text)
            val copy = HashMap(map)
            assertEquals(copy.size, map.size, text)
            assertEquals(copy, map, text)
            assertEquals(map, copy, text)
            assertEquals(copy.hashCode(), map.hashCode(), text)
            for ((k, v) in copy) assertEquals(v, map[k], "$text at $k")
            assertEquals(map, reifyMap(jsonOf(map)), "$text through its own text")
        }
    }

    @Test
    fun aMapOfManyMembersReadsTheSameWay() {
        val text = "{" + (0 until 12).joinToString(",") { "\"k$it\":$it" } + ",\"k3\":33,\"k0\":100}"
        val map = reifyMap(text)
        assertEquals((0 until 12).map { "k$it" }, map.keys.toList())
        assertEquals(12, map.size)
        assertEquals(100.0, map["k0"])
        assertEquals(33.0, map["k3"])
        assertEquals(11.0, map["k11"])
        assertEquals(HashMap(map), map)
    }

    @Test
    fun theRuleHoldsInsideObjectsAndArrays() {
        val nested = reifyMap("""{"o":{"x":1,"x":2},"o":{"y":1,"y":5},"l":[{"z":1,"z":2},{"z":3}]}""")
        assertEquals(listOf("o", "l"), nested.keys.toList())
        val o = nested["o"] as Map<*, *>
        assertEquals(listOf("y"), o.keys.toList())
        assertEquals(5.0, o["y"])
        val l = nested["l"] as List<*>
        assertEquals(2.0, (l[0] as Map<*, *>)["z"])
        assertEquals(1, (l[0] as Map<*, *>).size)
    }

    @Test
    fun anObjectWithoutARepeatIsAsItWas() {
        val map = reifyMap("""{"b":1,"a":2,"c":[1,2],"d":{"e":null}}""")
        assertEquals(listOf("b", "a", "c", "d"), map.keys.toList())
        assertEquals(listOf(1.0, 2.0, listOf(1.0, 2.0)), map.values.take(3).toList())
        assertNull((map["d"] as Map<*, *>)["e"])
        assertEquals(true, (map["d"] as Map<*, *>).containsKey("e"))
    }
}
