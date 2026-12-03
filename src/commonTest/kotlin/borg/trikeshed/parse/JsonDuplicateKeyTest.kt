package borg.trikeshed.parse

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A name repeated in a JSON object: RFC 8259 leaves the behaviour open; JSON.parse, Jackson, Python's json and PostgreSQL's json and jsonb answer the last value.
 * The reified map keeps every member in source order (a request reader refuses a repeated field by reading them: `BeliefAttentionRequest`), and every lookup of a name answers its last value,
 * so the map and a copy of it agree at every key.
 */
class JsonDuplicateKeyTest {
    @Test
    fun aRepeatedNameAnswersItsLastValue() {
        val map = reifyMap("""{"a":1,"b":2,"a":3}""")
        assertEquals(3.0, map["a"])
        assertEquals(2.0, map["b"])
        assertEquals(3.0, map.getValue("a"))
        assertTrue(map.containsKey("a"))
        assertNull(map["c"])
    }

    @Test
    fun theMapAndACopyOfItAgreeAtEveryKey() {
        for (text in listOf("""{"a":1,"a":2}""", """{"a":1,"b":2,"a":3,"b":4}""", """{"x":null,"x":1,"y":2}""", """{"x":1,"x":null}""")) {
            val map = reifyMap(text)
            val copy = HashMap(map)
            assertEquals(copy.keys, map.keys.toSet(), text)
            for ((k, v) in copy) assertEquals(v, map[k], "$text at $k")
        }
    }

    @Test
    fun everyMemberIsStillThereInSourceOrder() {
        val text = """{"a":1,"b":2,"a":3}"""
        val map = reifyMap(text)
        assertEquals(listOf("a", "b", "a"), map.keys.toList())
        assertEquals(listOf(1.0, 2.0, 3.0), map.values.toList())
        assertEquals(listOf("a" to 1.0, "b" to 2.0, "a" to 3.0), map.entries.map { it.key to it.value })
        assertEquals(map.entries.map { it.key to it.value }, reifyMap(jsonOf(map)).entries.map { it.key to it.value }, "the members survive their own text")
    }

    @Test
    fun aMapOfManyMembersAnswersTheSameWay() {
        val text = "{" + (0 until 12).joinToString(",") { "\"k$it\":$it" } + ",\"k3\":33,\"k0\":100}"
        val map = reifyMap(text)
        assertEquals(100.0, map["k0"])
        assertEquals(33.0, map["k3"])
        assertEquals(11.0, map["k11"])
        assertTrue(map.containsKey("k7"))
        assertNull(map["k12"])
        for ((k, v) in HashMap(map)) assertEquals(v, map[k], "at $k")
    }

    @Test
    fun theRuleHoldsInsideObjectsAndArrays() {
        val nested = reifyMap("""{"o":{"x":1,"x":2},"o":{"y":1,"y":5},"l":[{"z":1,"z":2},{"z":3}]}""")
        val o = nested["o"] as Map<*, *>
        assertNull(o["x"])
        assertEquals(5.0, o["y"])
        val l = nested["l"] as List<*>
        assertEquals(2.0, (l[0] as Map<*, *>)["z"])
        assertEquals(3.0, (l[1] as Map<*, *>)["z"])
    }

    @Test
    fun anObjectWithoutARepeatIsAsItWas() {
        val map = reifyMap("""{"b":1,"a":2,"c":[1,2],"d":{"e":null}}""")
        assertEquals(listOf("b", "a", "c", "d"), map.keys.toList())
        assertEquals(1.0, map["b"])
        assertEquals(2.0, map["a"])
        assertNull((map["d"] as Map<*, *>)["e"])
        assertTrue((map["d"] as Map<*, *>).containsKey("e"))
    }
}
