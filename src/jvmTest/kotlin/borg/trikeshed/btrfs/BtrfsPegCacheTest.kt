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

    @Test fun residentBatchesAreAHeapKeyedByDiskBytenrEvictingTheFartherEnd() {
        trie("resident").use { trie ->
            val cas = CasStore.inMemory()
            val writer = BtrfsPegCache(cas, trie)
            val bodies = (0 until 6).toSeries() α { body(1500 + it * 50) }
            val ids = bodies α { writer.put(it, 1) }
            val bytenrs = ids α { assertNotNull(writer.items(it)).view.single().b.diskBytenr }
            val one = (bytenrs α { trie.get(it)!!.length.toLong() }).view.max()

            val peg = BtrfsPegCache(cas, trie, resident = 3 * one)
            for (i in 0 until ids.size) {
                assertContentEquals(bodies[i], peg.get(ids[i]))
                // The batch just read is held; whatever left was at the heap end farther from it.
                assertNotNull(peg.resident(bytenrs[i]))
                assertTrue(peg.held <= peg.resident)
            }
            val held = bytenrs.view.sorted().filter { peg.resident(it) != null }
            assertEquals(peg.heap.size, held.size)
            assertEquals(held.first(), peg.heap.minKey)
            assertEquals(held.last(), peg.heap.maxKey)
            for (b in bytenrs.view) assertEquals(b in held, peg.heap.indexOf(b) >= 0)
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
            assertEquals((0 until right.heap.size).sumOf { right.slots[right.heap.payload(it).toInt()]!!.size.toLong() }, right.held)
        }
    }
}
