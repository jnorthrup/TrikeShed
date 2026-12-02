package borg.trikeshed.cas

import borg.trikeshed.job.CasStore
import borg.trikeshed.lib.*
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The line taxonomy against its own doc: the sha-256 of each trimmed line, a stamp of the neighbours' first bytes with `00` at the edges,
 * a spine fingerprint over the linked keys, and the inverted index against the O(n x m) overlap it stands in for.
 */
class LineCasTest {
    private val vocab = listOf("import a.b", "}", "{", "fun f()", "return x", "val y = 1", "// c", "日本語", "é", "end", "line with  inner  spaces", "x")

    private fun sha(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    private fun nodes(spine: LineSpine): List<LineNode> = List(spine.size) { spine[it] }

    /** Blank, padded and tab-led lines under `\n`, `\r\n` and `\r`, with and without a last newline. */
    private fun text(random: Random): String = buildString {
        repeat(random.nextInt(0, 14)) {
            val line = vocab[random.nextInt(vocab.size)]
            append(when (random.nextInt(8)) { 0 -> ""; 1 -> "   "; 2 -> "\t$line  "; 3 -> "  $line"; else -> line })
            append(when (random.nextInt(5)) { 0 -> "\r\n"; 1 -> "\r"; else -> "\n" })
        }
        if (random.nextBoolean()) append(vocab[random.nextInt(vocab.size)])
    }

    /** Content hex, stamp hex and ordinal of each non-blank line, from the doc and the JDK only. */
    private fun model(text: String): List<Triple<String, String, Int>> {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val hex = lines.map(::sha)
        return lines.indices.map { i ->
            Triple(hex[i], (if (i > 0) hex[i - 1].take(2) else "00") + (if (i < lines.lastIndex) hex[i + 1].take(2) else "00"), i)
        }
    }

    private fun LineSpine.triples() = nodes(this).map { Triple(it.contentCid.hex, it.stamp.hex, it.ordinal) }

    @Test
    fun everyLineIsItsTrimmedHashStampedByItsNeighboursAndTheSpineFingerprintsTheKeys() {
        val random = Random(20261201)
        repeat(400) {
            val text = text(random)
            val expected = model(text)
            val spine = LineCas.spine(text)
            assertEquals(expected, spine.triples(), "spine of: ${text.take(60)}")
            val keys = expected.joinToString("\n") { "${it.second}:${it.first}" }
            assertEquals(sha(if (expected.isEmpty()) "" else keys), LineCas.spineCid(spine).hex, "spineCid of: ${text.take(60)}")
        }
    }

    @Test
    fun spineIntoAgreesWithSpineAndLeavesEachTrimmedLineRecoverable() {
        val random = Random(7)
        repeat(100) {
            val text = text(random)
            val cas = CasStore.inMemory()
            val into = LineCas.spineInto(cas, text)
            assertEquals(model(text), into.triples())
            for (n in nodes(into)) assertContentEquals(
                text.lineSequence().map { it.trim() }.first { sha(it) == n.contentCid.hex }.encodeToByteArray(), cas.get(n.contentCid),
            )
        }
    }

    @Test
    fun aGradeNeedsTheSameLineAndNamesWhichNeighbourAgrees() {
        fun node(content: String, stamp: String) = LineNode(LineCas.contentOf(content), NeighborStamp(stamp), 0)
        val a = node("x", "aabb")
        assertEquals(MatchGrade.LINKED, LineCas.matchGrade(a, node("x", "aabb")))
        assertEquals(MatchGrade.PARTIAL_PREV, LineCas.matchGrade(a, node("x", "aacc")))
        assertEquals(MatchGrade.PARTIAL_NEXT, LineCas.matchGrade(a, node("x", "ccbb")))
        assertEquals(MatchGrade.CONTENT_ONLY, LineCas.matchGrade(a, node("x", "ccdd")))
        assertNull(LineCas.matchGrade(a, node("y", "aabb")))
        // proximity: linked 1.0, partial 0.45, content only 0.12, over the longer spine
        val one: LineSpine = 1 j { _: Int -> a }
        assertEquals(1.0, LineCas.proximity(one, 1 j { _: Int -> node("x", "aabb") }))
        assertEquals(0.45, LineCas.proximity(one, 1 j { _: Int -> node("x", "aacc") }))
        assertEquals(0.12, LineCas.proximity(one, 1 j { _: Int -> node("x", "ccdd") }))
        assertEquals(0.0, LineCas.proximity(one, 0 j { _: Int -> error("empty") }))
    }

    @Test
    fun theIndexAnswersWhatTheNaiveOverlapAnswers() {
        val random = Random(11)
        val index = LineCasIndex()
        val spines = LinkedHashMap<String, LineSpine>()
        repeat(25) { val t = text(random); spines[index.ingest(t).hex] = LineCas.spine(t) }
        repeat(60) {
            val probe = LineCas.spine(text(random))
            val density = index.linkDensity(probe)
            val got = HashMap<String, OverlapCounts>()
            for (i in 0 until density.size) got[density[i].a.hex] = density[i].b
            for ((hex, spine) in spines) assertEquals(LineCas.overlapCounts(probe, spine), got[hex] ?: OverlapCounts.ZERO, "doc $hex")
            for (i in 0 until probe.size) assertEquals(
                spines.values.sumOf { s -> (0 until s.size).count { LineCas.matchGrade(probe[i], s[it]) != null } },
                index.linkMatch(probe[i], MatchGrade.CONTENT_ONLY).size,
            )
            val known = spines.values.flatMap { s -> nodes(s).map { it.contentCid.hex } }.toSet()
            val residual = index.residualsOf(probe)
            assertEquals(nodes(probe).filter { it.contentCid.hex !in known }.map { it.ordinal }, (0 until residual.size).map { residual[it].ordinal })
        }
    }

    @Test
    fun aDocumentIngestedTwiceIsHeldAndCountedOnce() {
        val text = "alpha\nbeta\ngamma\n"
        val once = LineCasIndex().also { it.ingest(text) }
        val twice = LineCasIndex().also { it.ingest(text); it.ingest(text) }
        val probe = LineCas.spine(text)
        fun density(ix: LineCasIndex) = ix.linkDensity(probe).let { d -> List(d.size) { d[it].a.hex to d[it].b } }
        assertEquals(density(once), density(twice))
        for (i in 0 until probe.size) assertEquals(
            once.linkMatch(probe[i], MatchGrade.CONTENT_ONLY).size, twice.linkMatch(probe[i], MatchGrade.CONTENT_ONLY).size, "hits of line $i",
        )
        assertEquals(once.snapshot(), twice.snapshot())
        // the same spine through the other entry point, with its zoom codes minted: still one document
        val third = LineCasIndex().also { it.ingest(text); it.ingestSpine(LineCas.spineInto(CasStore.inMemory(), text)) }
        assertEquals(density(once), density(third))
        assertEquals(1, third.documentCount)
    }

    @Test
    fun aSnapshotRestoresToTheSameSnapshotAndTheSameAnswers() {
        val random = Random(13)
        val index = LineCasIndex()
        repeat(25) { index.ingest(text(random)) }
        val snapshot = index.snapshot()
        val back = LineCasIndex.restore(snapshot)
        assertEquals(snapshot, back.snapshot())
        assertEquals(index.documentCount, back.documentCount)
        assertEquals(index.contentKeyCount, back.contentKeyCount)
        repeat(20) {
            val probe = LineCas.spine(text(random))
            fun answer(ix: LineCasIndex) = ix.linkDensity(probe).let { d -> (0 until d.size).map { d[it].a.hex to d[it].b } }.sortedBy { it.first }
            assertEquals(answer(index), answer(back))
        }
    }
}
