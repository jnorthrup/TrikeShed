package borg.trikeshed.btrfs

import borg.trikeshed.cas.HashTrie
import borg.trikeshed.job.CasStore
import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import borg.trikeshed.parse.confix.*
import borg.trikeshed.rdf.QuadStore
import borg.trikeshed.rdf.TurtleRdf
import borg.trikeshed.userspace.nio.file.spi.JvmFileOperations
import kotlinx.coroutines.*
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.*

class BtrfsPegCacheTest {
    @TempDir lateinit var home: Path

    val clif: String = """
        (cl:text deontic-root
          (forall (x y p) (iff (burden x y p) (claim y x p)))
          (forall (x y p) (iff (permit x y p) (noright y x p)))
          ("http://ex/on" "http://ex/Yojo" "http://ex/m1"))
    """.trimIndent()

    fun trie(name: String): HashTrie = JvmFileOperations().let { it.resolvePath(home.toString(), name).also(it::mkdirs).let { root -> HashTrie(it, root) } }

    fun body(n: Int): ByteArray = (0 until n).toSeries().view.joinToString("\n") { "(burden holder$it counterparty (that (pay holder$it)))" }.encodeToByteArray()

    @Test fun facetsReadBackThroughCompressedExtentsAndTurtleCgifAndClifShareTrieNodes() {
        val cas = CasStore.inMemory()
        val src = clif.encodeToByteArray()
        val scanned = LogicSyntax.CLIF.index(ByteArraySeries(src), QuadStore())
        val doc = trie("trie").use { BtrfsPegCache(cas, it).run { peg(LogicSyntax.CLIF, src, scanned).also { commit() } } }
        trie("trie").use { trie ->
            val peg = BtrfsPegCache(cas, trie)
            // Three sentences and the document, each an inline inode pinned by two rows; no batch.
            assertEquals(8L, trie.size)
            val store = QuadStore()
            val read = assertNotNull(peg.logicIndex(doc, store))
            assertEquals(scanned.facet(ConfixIndexK.Sentences).view.toList(), read.facet(ConfixIndexK.Sentences).view.toList())
            assertEquals(scanned.facet(ConfixIndexK.StructuralHash).view.toList(), read.facet(ConfixIndexK.StructuralHash).view.toList())
            assertEquals(scanned.facet(ConfixIndexK.Atoms).view.toList(), read.facet(ConfixIndexK.Atoms).view.toList())
            assertEquals(scanned.facet(ConfixIndexK.Spans).view.map { it.pair }, read.facet(ConfixIndexK.Spans).view.map { it.pair })

            for (id in read.facet(ConfixIndexK.StructuralHash).view) {
                assertEquals(PEG_SENTENCE, peg.kind(id))
                assertEquals(BtrfsExtentType.INLINE, assertNotNull(peg.items(id)).view.single().b.type)
                assertContentEquals(read.facet(ConfixIndexK.Sentences).view.first { ContentId.of(it.encodeToByteArray()) == id }.encodeToByteArray(), peg.get(id))
            }

            val turtle = TurtleRdf.parse("<http://ex/Yojo> <http://ex/on> <http://ex/m1> .").triples.single().normalForm()
            assertEquals(peg.put(turtle.encodeToByteArray(), PEG_SENTENCE), read.facet(ConfixIndexK.StructuralHash)[2])
            val cgif = "(\"http://ex/on\" \"http://ex/Yojo\" \"http://ex/m1\")".encodeToByteArray()
            peg.peg(LogicSyntax.CGIF, cgif, LogicSyntax.CGIF.index(ByteArraySeries(cgif), store))
            assertEquals(10L, trie.size)
        }
    }

    @Test fun largeArtifactsBatchAsCompressedRegularExtentsKeyedByDiskBytenr() {
        val body = body(40_000)
        trie("big").use { trie ->
            val peg = BtrfsPegCache(CasStore.inMemory(), trie, BtrfsCompression.LZO)
            val id = peg.put(body, 7)
            val items = assertNotNull(peg.items(id))
            assertEquals((body.size + 131071) / 131072, items.size)
            assertTrue(items.view.all { it.b.type == BtrfsExtentType.REG && it.b.compression == BtrfsCompression.LZO })
            for ((_, e) in items.view) assertEquals(e.diskNumBytes.toInt(), assertNotNull(trie.get(e.diskBytenr)).length)
            assertTrue(items.view.sumOf { it.b.diskNumBytes } < body.size / 2)
            assertEquals(7, peg.kind(id))
            assertContentEquals(body, peg.get(id))
            val rows = trie.size
            assertEquals(id, peg.put(body, 7))
            assertEquals(rows, trie.size)
            assertNull(peg.get(ContentId.of("absent".encodeToByteArray())))
        }
    }

    @Test fun residentBatchesEvictFromTheMinEndOfATunableOrder() {
        val a = body(2000); val b = body(2000).reversedArray()
        trie("order").use { trie ->
            val cas = CasStore.inMemory()
            val writer = BtrfsPegCache(cas, trie)
            val ia = writer.put(a, 1).also { writer.commit() }
            val ib = writer.put(b, 1)
            val ba = assertNotNull(writer.items(ia)).view.single().b.diskBytenr
            val bb = assertNotNull(writer.items(ib)).view.single().b.diskBytenr
            assertEquals(1L, trie.get(ba)!!.offset); assertEquals(2L, trie.get(bb)!!.offset)
            val one = maxOf(trie.get(ba)!!.length, trie.get(bb)!!.length).toLong()

            // Generation order: the older generation leaves first, however recently it was read.
            val byGeneration = BtrfsPegCache(cas, trie, resident = one)
            for (id in s_[ib, ia, ib, ia].view) assertContentEquals(if (id == ia) a else b, byGeneration.get(id))
            assertTrue(bb in byGeneration.hot); assertFalse(ba in byGeneration.hot)
            assertTrue(byGeneration.held <= one)

            // Tuned to read recency: the batch read last stays.
            val byRecency = BtrfsPegCache(cas, trie, resident = one, order = BtrfsPegCache.RECENCY)
            for (id in s_[ib, ia, ib, ia].view) byRecency.get(id)
            assertTrue(ba in byRecency.hot); assertFalse(bb in byRecency.hot)
            assertEquals(ba, byRecency.hottest())
        }
    }

    @Test fun mountsOverOneTrieAndCasSeeEachOtherWithoutReopenAndCoroutinesShareOneResidentSet() = runBlocking {
        trie("mounts").use { trie ->
            val cas = CasStore.inMemory()
            val left = BtrfsPegCache(cas, trie)
            val right = BtrfsPegCache(cas, trie)
            val bodies = (0 until 8).toSeries() α { body(2000 + it * 500) }
            val ids = bodies α { left.put(it, 3) }
            for (i in 0 until ids.size) assertContentEquals(bodies[i], right.get(ids[i]))
            withContext(right + Dispatchers.Default) {
                (0 until 64).toSeries().view.map { k ->
                    async { assertContentEquals(bodies[k % 8], coroutineContext[BtrfsPegCache]!!.get(ids[k % 8])) }
                }.awaitAll()
            }
            assertEquals(right.keys.entries().size, right.hot.entries().size)
            assertEquals(right.hot.entries().view.sumOf { it.b.size.toLong() }, right.held)
        }
    }
}
