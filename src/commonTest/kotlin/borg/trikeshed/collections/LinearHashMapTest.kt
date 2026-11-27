package borg.trikeshed.collections

import borg.trikeshed.collections.associative.LinearHashMap
import borg.trikeshed.collections.associative.LinkedLinearHashMap
import borg.trikeshed.lib.*
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** The open-addressing maps against java.util's: random set, remove and get over a key space small enough to collide and to leave tombstones. */
class LinearHashMapTest {
    /** Three hash values for sixty keys: every probe sequence is long and every removal leaves a tombstone on a shared path. */
    private data class Key(val id: Int) {
        override fun hashCode(): Int = id % 3
        override fun equals(other: Any?): Boolean = other is Key && other.id == id
    }

    @Test
    fun theUnorderedMapAnswersAsAHashMapDoes() {
        repeat(150) { seed ->
            val random = Random(seed)
            val map = LinearHashMap<Key, Int>(random.nextInt(1, 40))
            val model = HashMap<Key, Int>()
            repeat(500) { step ->
                val key = Key(random.nextInt(0, 60))
                val at = "seed $seed step $step key ${key.id}"
                when (random.nextInt(5)) {
                    0, 1 -> { val value = random.nextInt(); assertEquals(model.put(key, value), map.set(key, value), "set $at") }
                    2 -> assertEquals(model.remove(key), map.remove(key), "remove $at")
                    3 -> assertEquals(model[key], map[key], "get $at")
                    else -> assertEquals(key in model, key in map, "contains $at")
                }
                assertEquals(model.size, map.count, "count $at")
            }
            val entries = map.entries()
            assertEquals(model.entries.map { it.key to it.value }.toSet(), (0 until entries.size).map { entries[it].a to entries[it].b }.toSet(), "entries seed $seed")
            assertEquals(model.size, entries.size, "entries size seed $seed")
        }
    }

    @Test
    fun theOrderedMapKeepsTheOrderALinkedHashMapKeeps() {
        repeat(150) { seed ->
            val random = Random(seed)
            val map = LinkedLinearHashMap<Key, Int>(random.nextInt(1, 40))
            val model = LinkedHashMap<Key, Int>()
            repeat(500) { step ->
                val key = Key(random.nextInt(0, 60))
                val at = "seed $seed step $step key ${key.id}"
                when (random.nextInt(4)) {
                    0, 1 -> { val value = random.nextInt(); assertEquals(model.put(key, value), map.set(key, value), "set $at") }
                    2 -> assertEquals(model.remove(key), map.remove(key), "remove $at")
                    else -> assertEquals(model[key], map[key], "get $at")
                }
                if (step % 25 == 0) {
                    val ordered = map.entriesInOrder()
                    assertEquals(model.entries.map { it.key to it.value }, (0 until ordered.size).map { ordered[it].a to ordered[it].b }, "order $at")
                }
            }
            val ordered = map.entriesInOrder()
            assertEquals(model.entries.map { it.key to it.value }, (0 until ordered.size).map { ordered[it].a to ordered[it].b }, "order seed $seed")
            val selected = map.entriesInOrder { key, value -> (key.id + value) % 2 == 0 }
            assertEquals(model.entries.filter { (it.key.id + it.value) % 2 == 0 }.map { it.key to it.value }, (0 until selected.size).map { selected[it].a to selected[it].b }, "selection seed $seed")
            val seen = mutableListOf<Pair<Key, Int>>()
            map.forEachInOrder { key, value -> seen.add(key to value) }
            assertEquals(model.entries.map { it.key to it.value }, seen, "forEachInOrder seed $seed")
        }
    }
}
