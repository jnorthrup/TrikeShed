package borg.trikeshed.btrfs

import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import borg.trikeshed.parse.confix.*
import borg.trikeshed.rdf.QuadStore
import borg.trikeshed.rdf.TurtleRdf
import borg.trikeshed.userspace.nio.file.spi.JvmFileOperations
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

    @Test fun facetsReadBackThroughCompressedExtentsAndTurtleCgifAndClifShareTrieNodes() {
        val files = JvmFileOperations()
        val root = home.resolve("peg").toString()
        val src = clif.encodeToByteArray()
        val scanned = LogicSyntax.CLIF.index(ByteArraySeries(src), QuadStore())
        val doc = BtrfsPegCache(files, root).use { peg ->
            peg.peg(LogicSyntax.CLIF, src, scanned).also { peg.commit() }
        }
        BtrfsPegCache(files, root).use { peg ->
            assertEquals(4L, peg.trie.size)
            val store = QuadStore()
            val read = assertNotNull(peg.logicIndex(doc, store))
            assertEquals(scanned.facet(ConfixIndexK.Sentences).view.toList(), read.facet(ConfixIndexK.Sentences).view.toList())
            assertEquals(scanned.facet(ConfixIndexK.StructuralHash).view.toList(), read.facet(ConfixIndexK.StructuralHash).view.toList())
            assertEquals(scanned.facet(ConfixIndexK.Atoms).view.toList(), read.facet(ConfixIndexK.Atoms).view.toList())
            assertEquals(scanned.facet(ConfixIndexK.Spans).view.map { it.pair }, read.facet(ConfixIndexK.Spans).view.map { it.pair })

            // Each sentence is a small inode: one inline extent, zstd-compressed when that is smaller.
            for (id in read.facet(ConfixIndexK.StructuralHash).view) {
                assertEquals(PEG_SENTENCE, peg.kind(id))
                val item = assertNotNull(peg.items(id)).view.single().b
                assertEquals(BtrfsExtentType.INLINE, item.type)
                assertContentEquals(read.facet(ConfixIndexK.Sentences).view.first { ContentId.of(it.encodeToByteArray()) == id }.encodeToByteArray(), peg.get(id))
            }

            // The same binary assertion from Turtle and from CGIF is the trie node the CLIF text pegged.
            val turtle = TurtleRdf.parse("<http://ex/Yojo> <http://ex/on> <http://ex/m1> .").triples.single().normalForm()
            assertEquals(peg.put(turtle.encodeToByteArray(), PEG_SENTENCE), read.facet(ConfixIndexK.StructuralHash)[2])
            val cgif = "(\"http://ex/on\" \"http://ex/Yojo\" \"http://ex/m1\")".encodeToByteArray()
            peg.peg(LogicSyntax.CGIF, cgif, LogicSyntax.CGIF.index(ByteArraySeries(cgif), store))
            assertEquals(5L, peg.trie.size)
        }
    }

    @Test fun largeArtifactsSpanCompressedRegularExtentsInThePack() {
        val files = JvmFileOperations()
        val body = (0 until 40_000).toSeries().view.joinToString("\n") { "(burden holder$it counterparty (that (pay holder$it)))" }.encodeToByteArray()
        BtrfsPegCache(files, home.resolve("big").toString(), BtrfsCompression.LZO).use { peg ->
            val id = peg.put(body, 7)
            val items = assertNotNull(peg.items(id))
            assertEquals((body.size + 131071) / 131072, items.size)
            assertTrue(items.view.all { it.b.type == BtrfsExtentType.REG && it.b.compression == BtrfsCompression.LZO })
            assertTrue(peg.pack.size() < body.size / 2)
            assertContentEquals(body, peg.get(id))
            assertEquals(id, peg.put(body, 7))
            assertNull(peg.get(ContentId.of("absent".encodeToByteArray())))
        }
    }
}
