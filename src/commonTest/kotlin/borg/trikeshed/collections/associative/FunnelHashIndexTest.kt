package borg.trikeshed.collections.associative

import borg.trikeshed.lib.toSeries
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The frozen membership index against the map it stands in for: every key is found at its index, no other key is. */
class FunnelHashIndexTest {
    private class Colliding(val id: Int) {
        override fun hashCode() = 7
        override fun equals(other: Any?) = other is Colliding && other.id == id
    }

    private fun distinctKeys(random: Random, n: Int): List<String> {
        val seen = LinkedHashSet<String>()
        while (seen.size < n) seen.add("k" + random.nextInt().toString(36) + "/" + seen.size)
        return seen.toList()
    }

    @Test
    fun everyKeyIsFoundAtItsIndexAndNoOtherKeyIsFound() {
        val random = Random(20261201)
        for (n in listOf(0, 1, 2, 15, 16, 17, 100, 1000, 20_000)) {
            val keys = distinctKeys(random, n)
            val absent = distinctKeys(random, 300).map { "absent-$it" }
            for (slack in listOf(0.05, 0.2, 0.5)) for (seed in listOf(0L, 1L, -1L, 0x123456789abcdefL)) {
                val index = FunnelHashIndex.build(keys.toSeries(), seed, slack)
                assertEquals(n, index.size())
                for ((position, key) in keys.withIndex()) assertEquals(position, index.get(key), "$n keys, slack $slack, seed $seed: $key")
                for (key in absent) assertNull(index.get(key), "$n keys, slack $slack, seed $seed: $key is absent")
            }
        }
    }

    @Test
    fun keysWithOneHashCodeAreAllFound() {
        val keys = List(3000) { Colliding(it) }
        val index = FunnelHashIndex.build(keys.toSeries(), 0L)
        for ((position, key) in keys.withIndex()) assertEquals(position, index.get(key), "key $position")
        assertNull(index.get(Colliding(-1)))
    }

    @Test
    fun aKeyThatIsInTheIndexIsFoundWhateverTheSeed() {
        // get() runs a loop of 50 to 199 rounds that adds i * seed.toInt(); with 1225 = 0 + 1 + ... + 49 rounds the sum is
        // seed * 1225, and the one int that makes it -1 is the inverse of -1225 modulo 2^32 (Newton's iteration).
        var inverse = 1225
        repeat(5) { inverse *= 2 - 1225 * inverse }
        val seed = -inverse
        assertEquals(-1, seed * 1225)
        val keys = distinctKeys(Random(7), 50)
        val index = FunnelHashIndex.build(keys.toSeries(), seed.toLong())
        repeat(20_000) { assertNotNull(index.get(keys[it % keys.size]), "round $it: ${keys[it % keys.size]} is in the index") }
    }
}
