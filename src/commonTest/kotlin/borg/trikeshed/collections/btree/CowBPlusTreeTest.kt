package borg.trikeshed.collections.btree

import borg.trikeshed.job.CasStore
import borg.trikeshed.job.ContentId
import borg.trikeshed.job.JobId
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The copy-on-write B+tree against a sorted map: every insert, every lookup, every range, over degrees that split leaves and internals often. */
class CowBPlusTreeTest {
    private val facets = listOf("author", "kind", "tag", "z")
    private val bytes = byteArrayOf(0, 1, -128, -1)

    private fun key(random: Random): BTreeKey = BTreeKey(
        facetId = facets[random.nextInt(facets.size)],
        facetValue = ByteArray(random.nextInt(0, 3)) { bytes[random.nextInt(bytes.size)] },
        jobId = JobId.of("job-${random.nextInt(0, 4)}"),
        revision = random.nextInt(0, 4).toLong(),
    )

    private fun value(store: CasStore, n: Int): BTreeValue = BTreeValue(store.put("blob $n".encodeToByteArray()), n.toLong())

    private fun Map<BTreeKey, BTreeValue>.sortedEntries(): List<Pair<BTreeKey, BTreeValue>> = entries.sortedBy { it.key }.map { it.key to it.value }

    @Test
    fun theKeyOrderIsFacetThenUnsignedBytesThenJobThenRevision() {
        val ordered = listOf(
            BTreeKey("a", byteArrayOf(), JobId("j"), 0),
            BTreeKey("a", byteArrayOf(1), JobId("a"), 0),
            BTreeKey("a", byteArrayOf(1, 0), JobId("a"), 0),
            BTreeKey("a", byteArrayOf(127), JobId("a"), 0),
            BTreeKey("a", byteArrayOf(-128), JobId("a"), 0),
            BTreeKey("a", byteArrayOf(-1), JobId("a"), 0),
            BTreeKey("a", byteArrayOf(-1), JobId("b"), -5),
            BTreeKey("a", byteArrayOf(-1), JobId("b"), 7),
            BTreeKey("b", byteArrayOf(), JobId("a"), 0),
        )
        for (i in ordered.indices) for (j in ordered.indices) assertEquals(i.compareTo(j), ordered[i].compareTo(ordered[j]).coerceIn(-1, 1), "$i vs $j")
        assertEquals(BTreeKey("a", byteArrayOf(1, 2), JobId("j"), 3), BTreeKey("a", byteArrayOf(1, 2), JobId("j"), 3))
        assertEquals(BTreeKey("a", byteArrayOf(1, 2), JobId("j"), 3).hashCode(), BTreeKey("a", byteArrayOf(1, 2), JobId("j"), 3).hashCode())
    }

    @Test
    fun aNodeEncodesAndDecodesToItself() {
        val store = CasStore.inMemory()
        val random = Random(7)
        val keys = List(5) { key(random) }.sorted()
        val leaf = BTreeNode.Leaf(keys, List(5) { value(store, it) })
        assertEquals(leaf, CowBPlusTreeCodec.decode(CowBPlusTreeCodec.encode(leaf)))
        val internal = BTreeNode.Internal(keys.take(3), List(4) { ContentId.of(byteArrayOf(it.toByte())) })
        assertEquals(internal, CowBPlusTreeCodec.decode(CowBPlusTreeCodec.encode(internal)))
        val empty = BTreeNode.Leaf(emptyList(), emptyList())
        assertEquals(empty, CowBPlusTreeCodec.decode(CowBPlusTreeCodec.encode(empty)))
        val wide = BTreeNode.Leaf(listOf(BTreeKey("é日本😀", ByteArray(300) { it.toByte() }, JobId("ジョブ"), Long.MIN_VALUE)), listOf(BTreeValue(ContentId.of(byteArrayOf()), Long.MAX_VALUE)))
        assertEquals(wide, CowBPlusTreeCodec.decode(CowBPlusTreeCodec.encode(wide)))
    }

    @Test
    fun aDamagedNodeIsRefusedNotMisread() {
        val leaf = CowBPlusTreeCodec.encode(BTreeNode.Leaf(listOf(BTreeKey("a", byteArrayOf(1), JobId("j"), 1)), listOf(BTreeValue(ContentId.of(byteArrayOf()), 1))))
        assertFailsWith<IllegalArgumentException> { CowBPlusTreeCodec.decode(byteArrayOf()) }
        for (cut in leaf.indices) assertFailsWith<IllegalArgumentException>("cut at $cut") { CowBPlusTreeCodec.decode(leaf.copyOf(cut)) }
        assertFailsWith<IllegalArgumentException>("magic") { CowBPlusTreeCodec.decode(leaf.copyOf().also { it[0] = 0 }) }
        assertFailsWith<IllegalArgumentException>("version") { CowBPlusTreeCodec.decode(leaf.copyOf().also { it[7] = 9 }) }
        val internal = CowBPlusTreeCodec.encode(BTreeNode.Internal(listOf(BTreeKey("a", byteArrayOf(1), JobId("j"), 1)), List(2) { ContentId.of(byteArrayOf(it.toByte())) }))
        assertEquals(BTreeNode.Internal::class, CowBPlusTreeCodec.decode(internal)::class)
        assertFailsWith<IllegalArgumentException>("a marker that is neither leaf (1) nor internal (0)") { CowBPlusTreeCodec.decode(internal.copyOf().also { it[8] = 2 }) }
    }

    @Test
    fun insertsAndLookupsAndRangesAreTheSortedMapsOwn() = runTest {
        for (degree in intArrayOf(3, 4, 5, 8)) for (seed in 0 until 6) {
            val random = Random(degree * 100 + seed)
            val store = CasStore.inMemory()
            val tree = CowBPlusTree(store, degree)
            val model = HashMap<BTreeKey, BTreeValue>()
            var root: ContentId? = null
            val roots = mutableListOf<Pair<ContentId, Map<BTreeKey, BTreeValue>>>()
            repeat(150) { step ->
                val k = key(random)
                val v = value(store, step)
                root = tree.insert(root, k, v)
                model[k] = v
                if (step % 25 == 0) roots.add(root!! to HashMap(model))
                if (step % 10 == 9) {
                    val at = "degree $degree seed $seed step $step"
                    for ((mk, mv) in model) assertEquals(mv, tree.get(root!!, mk), "get $mk $at")
                    repeat(6) { val probe = key(random); assertEquals(model[probe], tree.get(root!!, probe), "probe $probe $at") }
                    repeat(3) {
                        val a = key(random); val b = key(random)
                        val (lo, hi) = if (a <= b) a to b else b to a
                        assertEquals(model.sortedEntries().filter { it.first >= lo && it.first <= hi }, tree.range(root!!, lo, hi), "range $lo..$hi $at")
                    }
                    assertEquals(model.sortedEntries(), tree.range(root!!, model.keys.min(), model.keys.max()), "full range $at")
                }
            }
            for ((oldRoot, snapshot) in roots) for ((mk, mv) in snapshot) assertEquals(mv, tree.get(oldRoot, mk), "an earlier root still reads its own state, degree $degree seed $seed")
        }
    }

    @Test
    fun anAbsentKeyIsNull() = runTest {
        val store = CasStore.inMemory()
        val tree = CowBPlusTree(store, 3)
        var root: ContentId? = null
        for (i in 0 until 40) root = tree.insert(root, BTreeKey("k", byteArrayOf(i.toByte()), JobId("j"), 0), value(store, i))
        assertNull(tree.get(root!!, BTreeKey("k", byteArrayOf(100), JobId("j"), 0)))
        assertNull(tree.get(root!!, BTreeKey("a", byteArrayOf(), JobId("j"), 0)))
        assertNull(tree.get(root!!, BTreeKey("z", byteArrayOf(), JobId("j"), 0)))
        assertEquals(emptyList(), tree.range(root!!, BTreeKey("k", byteArrayOf(50), JobId("j"), 0), BTreeKey("k", byteArrayOf(60), JobId("j"), 0)))
    }

    @Test
    fun theDeltaBetweenTwoRootsCarriesJustTheNewNodesAndRebuildsTheTree() = runTest {
        val source = CasStore.inMemory()
        val tree = CowBPlusTree(source, 3)
        var first: ContentId? = null
        for (i in 0 until 30) first = tree.insert(first, BTreeKey("k", byteArrayOf(i.toByte()), JobId("j"), 0), value(source, i))
        var second = first
        for (i in 30 until 36) second = tree.insert(second, BTreeKey("k", byteArrayOf(i.toByte()), JobId("j"), 0), value(source, i))
        val full = tree.send(null, second!!)
        val delta = tree.send(first, second)
        assertTrue(delta.size < full.size, "the delta (${delta.size} nodes) is smaller than the whole tree (${full.size})")
        val remote = CowBPlusTree(CasStore.inMemory(), 3)
        val received = remote.recv(full)
        assertEquals(second, received, "the last block of a full send is the root")
        for (i in 0 until 36) assertEquals(i.toLong(), remote.get(received, BTreeKey("k", byteArrayOf(i.toByte()), JobId("j"), 0))?.sequence, "key $i on the receiving side")
        val patched = CowBPlusTree(CasStore.inMemory(), 3)
        patched.recv(tree.send(null, first!!))
        assertEquals(second, patched.recv(delta), "a delta on top of the earlier tree ends at the later root")
        for (i in 0 until 36) assertEquals(i.toLong(), patched.get(second, BTreeKey("k", byteArrayOf(i.toByte()), JobId("j"), 0))?.sequence, "key $i after the delta")
        assertFailsWith<IllegalArgumentException> { remote.recv(emptyList()) }
    }

    @Test
    fun aDegreeBelowThreeIsRefused() {
        assertFailsWith<IllegalArgumentException> { CowBPlusTree(CasStore.inMemory(), 2) }
    }
}
