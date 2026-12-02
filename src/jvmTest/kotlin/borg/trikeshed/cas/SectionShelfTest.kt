package borg.trikeshed.cas

import borg.trikeshed.lib.*
import borg.trikeshed.tilting.zran.ZstdDecoder
import borg.trikeshed.userspace.nio.file.spi.JvmFileOperations
import java.nio.file.Files
import kotlin.test.*

class SectionShelfTest {
    private val files = JvmFileOperations()
    private val root = Files.createTempDirectory("section-shelf").toString()

    private fun shelf(name: String = "book.readings") = SectionShelf(files, files.resolvePath(root, name))

    private fun loose(shelf: SectionShelf, k: Int, text: String) {
        files.mkdirs(shelf.directory)
        files.write(files.resolvePath(shelf.directory, "$k.json"), text)
    }

    private fun text(shelf: SectionShelf, k: Int) = shelf.read(k)?.decodeToString()

    @Test fun aSealedShelfReadsBackWhatWasLoose() {
        val s = shelf()
        loose(s, 0, """[{"text":"zero"}]"""); loose(s, 2, """[{"text":"two"}]""")
        s.seal()
        assertTrue(files.isFile(s.pack)); assertFalse(files.isDir(s.directory), "the loose directory is gone")
        assertEquals(_l[0, 2], s.ordinals().toList())
        assertEquals("""[{"text":"zero"}]""", text(s, 0)); assertEquals("""[{"text":"two"}]""", text(s, 2))
        assertNull(s.read(1)); assertFalse(s.has(1)); assertTrue(s.has(2)); assertNull(s.read(3))
    }

    @Test fun aPackIsOneSeekableZstdFileWhoseContentIsTheSectionsInOrder() {
        val s = shelf()
        loose(s, 0, "alpha"); loose(s, 1, "beta"); loose(s, 3, "delta")
        s.seal()
        // What `zstd -d` emits: the frames, the empty one for ordinal 2 contributing nothing, the seek table skipped.
        assertEquals("alphabetadelta", ZstdDecoder().decompress(files.readAllBytes(s.pack)).decodeToString())
    }

    @Test fun aLooseFileBesideAPackIsReadFirstAndMergedByTheNextSeal() {
        val s = shelf()
        loose(s, 0, "old zero"); loose(s, 2, "old two")
        s.seal()
        val before = s.stamp(0)
        loose(s, 0, "new zero"); loose(s, 1, "one")
        assertEquals("new zero", text(s, 0)); assertEquals("one", text(s, 1)); assertEquals("old two", text(s, 2))
        assertNotEquals(before, s.stamp(0), "a section's stamp follows the bytes it reads from")
        s.seal()
        assertFalse(files.isDir(s.directory))
        assertEquals(_l["new zero", "one", "old two"], (0..2).toSeries().view.map { text(s, it) })
    }

    @Test fun publishReplacesTheWholeShelf() {
        val s = shelf("book.jev")
        loose(s, 0, "stale"); loose(s, 5, "stale five"); s.seal(); loose(s, 1, "stale loose")
        val stage = files.resolvePath(root, ".stage")
        files.mkdirs(stage)
        for (k in 0 until 3) files.write(files.resolvePath(stage, "$k.json"), "table $k")
        s.publish(stage, 3)
        assertFalse(files.isDir(s.directory))
        assertEquals(_l[0, 1, 2], s.ordinals().toList())
        assertEquals(_l["table 0", "table 1", "table 2"], (0..2).toSeries().view.map { text(s, it) })
        assertNull(s.read(5))
    }

    @Test fun eachGivesTheSectionsAscendingAcrossPackAndLoose() {
        val s = shelf()
        loose(s, 4, "four"); loose(s, 1, "one"); s.seal(); loose(s, 3, "three")
        val seen = mutableListOf<String>()
        s.each { k, bytes -> seen.add("$k=${bytes.decodeToString()}") }
        assertEquals(_l["1=one", "3=three", "4=four"], seen)
    }

    @Test fun aFileThatIsNoPackHoldsNothing() {
        val s = shelf()
        files.write(s.pack, "this is not a seekable zstd file")
        assertTrue(s.ordinals().isEmpty()); assertNull(s.read(0)); assertFalse(s.has(0))
    }

    @Test fun deleteRemovesThePackAndTheDirectory() {
        val s = shelf()
        loose(s, 0, "zero"); s.seal(); loose(s, 1, "one")
        s.delete()
        assertFalse(files.exists(s.pack)); assertFalse(files.exists(s.directory)); assertNull(s.read(0))
    }
}
