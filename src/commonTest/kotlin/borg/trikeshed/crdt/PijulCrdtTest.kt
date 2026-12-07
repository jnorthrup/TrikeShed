package borg.trikeshed.crdt

import borg.trikeshed.patch.Blake3Hash
import borg.trikeshed.pijul.Change
import borg.trikeshed.pijul.Patch
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** The patch graph's stated properties: a patch applied twice changes nothing, concurrent patches render the same in any apply order, same-anchor inserts sit in id order. */
class PijulCrdtTest {
    private fun id(name: String): Blake3Hash = Blake3Hash.hash(name.encodeToByteArray())

    /** The base: one insert per line, as FunnelResidualMerge seeds it, so every line is a vertex a later patch can anchor to. */
    private fun base(lines: List<String>): Patch {
        var at = 0
        return Patch(id("base"), lines.map { line -> Change.Insert(at, line + "\n").also { at += line.length + 1 } }, emptyList())
    }

    private fun render(base: Patch, others: List<Patch>): String = PijulCrdt().also { crdt -> crdt.apply(base); others.forEach { crdt.apply(it) } }.render()

    private fun <T> permutations(items: List<T>): List<List<T>> =
        if (items.size <= 1) listOf(items) else items.indices.flatMap { i -> permutations(items.filterIndexed { j, _ -> j != i }).map { listOf(items[i]) + it } }

    private fun unsigned(a: ByteArray, b: ByteArray): Int {
        for (i in a.indices) { val c = (a[i].toInt() and 0xFF).compareTo(b[i].toInt() and 0xFF); if (c != 0) return c }
        return 0
    }

    @Test
    fun theBasePatchRendersItsLines() {
        val lines = listOf("alpha", "beta", "gamma", "delta")
        assertEquals("alpha\nbeta\ngamma\ndelta\n", render(base(lines), emptyList()))
    }

    @Test
    fun aPatchAppliedTwiceChangesNothing() {
        repeat(80) { seed ->
            val random = Random(seed)
            val lines = List(random.nextInt(2, 7)) { "line$it" }
            val length = lines.sumOf { it.length + 1 }
            val patches = List(random.nextInt(1, 4)) { p ->
                val changes = List(random.nextInt(1, 4)) {
                    if (random.nextBoolean()) Change.Insert(random.nextInt(0, length + 1), "ins$p$it\n") else Change.Delete(random.nextInt(0, length), random.nextInt(1, 8))
                }
                Patch(id("seed$seed-patch$p"), changes, emptyList())
            }
            val once = render(base(lines), patches)
            val twice = render(base(lines), patches.flatMap { listOf(it, it) })
            val repeated = render(base(lines), patches + patches.shuffled(random) + patches)
            assertEquals(once, twice, "each patch twice in a row, seed $seed")
            assertEquals(once, repeated, "all patches three times over, seed $seed")
        }
    }

    @Test
    fun concurrentPatchesRenderTheSameInEveryApplyOrder() {
        val disagreements = mutableListOf<String>()
        repeat(150) { seed ->
            val random = Random(1000 + seed)
            val lines = List(random.nextInt(2, 7)) { "line$it" }
            val length = lines.sumOf { it.length + 1 }
            val patches = List(random.nextInt(2, 5)) { p ->
                val changes = List(random.nextInt(1, 4)) {
                    if (random.nextInt(3) != 0) Change.Insert(random.nextInt(0, length + 1), "<$p.$it>") else Change.Delete(random.nextInt(0, length), random.nextInt(1, 8))
                }
                Patch(id("seed$seed-patch$p"), changes, emptyList())
            }
            val renders = permutations(patches).map { render(base(lines), it) }
            if (renders.toSet().size != 1) disagreements.add("seed $seed: ${renders.toSet().size} different renders of ${patches.size} patches")
        }
        assertEquals(emptyList(), disagreements.take(6), "${disagreements.size} of 150 sets of concurrent patches depend on the apply order")
    }

    @Test
    fun insertsAtOneAnchorSitInTheOrderOfTheirPatchIds() {
        val lines = listOf("one", "two", "three")
        val patches = List(5) { p -> Patch(id("anchor-$p"), listOf(Change.Insert(4, "[$p]")), emptyList()) }
        val expected = patches.sortedWith { a, b -> unsigned(a.id.bytes, b.id.bytes) }.joinToString("") { (it.changes[0] as Change.Insert).content }
        for (order in permutations(patches)) {
            val text = render(base(lines), order)
            assertEquals(expected, text.lines().joinToString("") { it }.let { flat -> Regex("\\[\\d\\]").findAll(flat).joinToString("") { m -> m.value } }, "the five inserts after the same line, applied in order ${order.map { (it.changes[0] as Change.Insert).content }}")
        }
    }

    @Test
    fun aDeletedVertexStaysDeletedWhateverArrivesAfter() {
        val lines = listOf("keep", "drop", "keep too")
        val delete = Patch(id("delete"), listOf(Change.Delete(5, 4)), emptyList())
        val insertAfterIt = Patch(id("after"), listOf(Change.Insert(5, "[after]")), emptyList())
        for (order in permutations(listOf(delete, insertAfterIt))) {
            val text = render(base(lines), order)
            assertEquals(false, "drop" in text, "the deleted line is gone, order ${order.map { it.id.bytes[0] }}")
            assertEquals(true, "[after]" in text, "a patch aimed after the dead line still lands")
            assertEquals(true, "keep\n" in text && "keep too\n" in text)
        }
    }

    @Test
    fun twoInsertsAtOnePositionOfOnePatchBothLand() {
        val lines = listOf("aa", "bb", "cc")
        val two = Patch(id("two"), listOf(Change.Insert(3, "P\n"), Change.Insert(3, "Q\n")), emptyList())
        assertEquals("aa\nbb\nP\nQ\ncc\n", render(base(lines), listOf(two)), "both inserts at base position 3, in the order the patch lists them")
        assertEquals("aa\nbb\nP\nQ\ncc\n", render(base(lines), listOf(two, two)), "the same patch twice")
        val first = Patch(id("first"), listOf(Change.Insert(0, "aa\n"), Change.Insert(0, "bb\n")), emptyList())
        assertEquals("aa\nbb\n", PijulCrdt().also { it.apply(first) }.render(), "the first patch builds the base: two inserts at 0")
    }

    @Test
    fun aDeleteThatNamesNoVertexDeletesNothing() {
        val lines = listOf("aa", "bb", "cc")
        val whole = "aa\nbb\ncc\n"
        val misses = mutableListOf<String>()
        for ((pos, length) in listOf(3 to 0, 0 to 0, 4 to 0, 9 to 2, 100 to 5, 3 to -2)) {
            val delete = Patch(id("nothing$pos,$length"), listOf(Change.Delete(pos, length)), emptyList())
            val after = render(base(lines), listOf(delete))
            if (after != whole) misses.add("Delete($pos, $length) after the base left ${after.replace("\n", "/")}")
            val inBase = Patch(id("base"), lines.mapIndexed { i, l -> Change.Insert(i * 3, l + "\n") } + Change.Delete(pos, length), emptyList())
            val within = PijulCrdt().also { it.apply(inBase) }.render()
            if (within != whole) misses.add("Delete($pos, $length) inside the base patch left ${within.replace("\n", "/")}")
        }
        assertEquals(emptyList(), misses, "a delete of no characters, or past the end, names no vertex")
    }
}
