package borg.trikeshed.narsese

import borg.trikeshed.cas.SectionShelf
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.file.spi.JvmFileOperations
import java.nio.file.Files
import kotlin.test.*

/** The judgments a book's tables hold as a pack read the same as loose ones, and a retained revision keeps its pack. */
class BertSenseCorpusShelfTest {
    private val files = JvmFileOperations()
    private val books = Files.createTempDirectory("corpus-shelf").toString()

    private fun table(source: String, sense: String) =
        """{"senses":[{"lemma":"word","source":"$source","sentence":"a word","sense":"$sense","probabilities":{"$sense":0.9,"other":0.1}}]}"""

    private fun put(shelf: SectionShelf, k: Int, text: String) {
        files.mkdirs(shelf.directory); files.write(files.resolvePath(shelf.directory, "$k.json"), text)
    }

    @Test fun aPackedTableIsReadAndARetainedPackIsReadFromHistory() {
        val active = SectionShelf(files, files.resolvePath(books, "book.jev"))
        put(active, 1, table("first", "a")); put(active, 2, table("second", "b"))
        active.seal()
        val corpus = BertSenseCorpus(files, books)
        assertEquals(_l["first", "second"], corpus.labels(s_["book"]).view.map { it.source })

        // A new revision: the pack goes to history by rename, a loose table of the new revision lands beside the old pack's name.
        corpus.retain("book", "100")
        assertTrue(files.isFile(files.resolvePath(books, "book.jev.history", "100.zst")))
        assertFalse(files.exists(active.pack))
        put(active, 1, table("first", "c"))
        val labels = corpus.labels(s_["book"])
        assertEquals(_m["first" j "c", "second" j "b"], labels.view.associate { it.source to it.sense }, "the later judgment replaces the retained one; the retained pack still gives the rest")
    }
}
