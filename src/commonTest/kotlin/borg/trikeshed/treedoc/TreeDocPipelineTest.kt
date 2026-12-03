package borg.trikeshed.treedoc

import borg.trikeshed.cursor.ColumnMeta
import borg.trikeshed.cursor.Cursor
import borg.trikeshed.cursor.`ColumnMeta↻`
import borg.trikeshed.job.CanonicalCbor
import borg.trikeshed.job.CasStore
import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The TreeDoc pipeline: documents cut into frames of at most [maxFrameBytes], each frame a blob of a content-addressed store, a manifest of
 * (document, frame cid) pairs whose own cid is the archive's id, and two cursors over it (one row per document, one per frame). What it
 * promises: every document comes back byte for byte from the store as stored or reopened from its manifest, the frames are the cuts the
 * size says, the id follows the documents and nothing else, and what a restore refuses (a limit, a damaged chunk, a manifest that is not
 * an archive) it refuses with a named error.
 */
class TreeDocPipelineTest {
    private val frame = 4

    private fun bytesOf(n: Int, seed: Int = 1) = ByteArray(n) { ((it * 31 + seed) and 0xFF).toByte() }
    private fun documents(vararg sizes: Int) = sizes.mapIndexed { i, n -> TreeDocument("d$i", "type/$i", bytesOf(n, i)) }
    private fun series(docs: List<TreeDocument>): Series<TreeDocument> = docs.toSeries()
    private fun pipeline(cas: CasStore = CasStore.inMemory(), size: Int = frame) = TreeDocPipeline(cas, size)

    private fun Series<Any?>.at(k: TreeDocK): Any? = b(k.ordinal)
    private fun Series<Any?>.id(): ContentId = at(TreeDocK.ArchiveId) as ContentId

    @Suppress("UNCHECKED_CAST")
    private fun values(rows: Cursor, i: Int): List<Any?> =
        (rows.b(i) as borg.trikeshed.cursor.ReifiedSplitSeries2<Any?, `ColumnMeta↻`>).leftSeries.let { s -> (0 until s.size).map { s.b(it) } }

    @Suppress("UNCHECKED_CAST")
    private fun names(rows: Cursor, i: Int): List<String> =
        (rows.b(i) as borg.trikeshed.cursor.ReifiedSplitSeries2<Any?, `ColumnMeta↻`>).rightSeries.let { s -> (0 until s.size).map { s.b(it).invoke().name.toString() } }

    private fun docRows(a: Series<Any?>) = a.at(TreeDocK.Documents) as Cursor
    private fun frameRows(a: Series<Any?>) = a.at(TreeDocK.Frames) as Cursor

    @Test
    fun aDocumentIsCutIntoFramesOfAtMostTheFrameSizeAndAnEmptyOneIsOneEmptyFrame() {
        val sizes = intArrayOf(0, 1, 3, 4, 5, 0, 7, 8, 9, 12, 13)
        val archive = pipeline().store(series(documents(*sizes)))
        assertEquals(11, archive.at(TreeDocK.DocumentCount))
        assertEquals(21, archive.at(TreeDocK.FrameCount))
        assertEquals(21, frameRows(archive).size)
        assertEquals(listOf(1, 1, 1, 1, 2, 1, 2, 2, 3, 3, 4), (0 until 11).map { values(docRows(archive), it)[4] }, "frames per document: ceil(size / 4), at least one")
        assertEquals(listOf(0, 1, 2, 3, 4, 6, 7, 9, 11, 14, 17), (0 until 11).map { values(docRows(archive), it)[3] }, "the first frame of each: the frames before it")
        assertEquals(listOf(0, 1, 2, 3, 4, 4, 5, 6, 6, 7, 7, 8, 8, 8, 9, 9, 9, 10, 10, 10, 10),
            (0 until 21).map { values(frameRows(archive), it)[0] }, "each frame names the document it is a cut of, in document order, the empty one at ordinal 5 too")
    }

    @Test
    fun everyDocumentComesBackByteForByteAsStoredAndAsReopenedFromItsManifest() {
        val cas = CasStore.inMemory()
        val p = pipeline(cas)
        val docs = documents(0, 1, 3, 4, 5, 0, 7, 8, 9, 12, 13)
        val archive = p.store(series(docs))
        val reopened = p.open(archive.at(TreeDocK.ManifestCid) as ContentId, 100, 1000, 100_000)
        for ((i, doc) in docs.withIndex()) {
            assertContentEquals(doc.bytes, p.restoreDocument(archive, i), "as stored: ${doc.path}")
            assertContentEquals(doc.bytes, p.restoreDocument(reopened, i), "as reopened: ${doc.path}")
        }
        assertEquals(archive.at(TreeDocK.DocumentCount), reopened.at(TreeDocK.DocumentCount))
        assertEquals(archive.at(TreeDocK.FrameCount), reopened.at(TreeDocK.FrameCount))
        assertEquals(archive.id(), reopened.id())
        assertEquals((0 until 11).map { values(docRows(archive), it) }, (0 until 11).map { values(docRows(reopened), it) }, "the document rows are the same rows")
        assertEquals((0 until 21).map { values(frameRows(archive), it) }, (0 until 21).map { values(frameRows(reopened), it) }, "the frame rows are the same rows")
    }

    @Test
    fun archiveAndReplayAreStoreAndRestoreDocumentOverTheSameFrames() = runTest {
        val docs = documents(0, 5, 0, 9)
        val viaStore = pipeline().store(series(docs))
        val p = pipeline()
        val viaArchive = p.archive(series(docs))
        assertEquals(viaStore.id(), viaArchive.id())
        assertEquals(viaStore.at(TreeDocK.FrameCount), viaArchive.at(TreeDocK.FrameCount))
        assertEquals((0 until 4).map { values(docRows(viaStore), it) }, (0 until 4).map { values(docRows(viaArchive), it) }, "the same document rows, the empty ones included")
        assertEquals(7, viaStore.at(TreeDocK.FrameCount))
        assertEquals((0 until 7).map { values(frameRows(viaStore), it) }, (0 until 7).map { values(frameRows(viaArchive), it) }, "and the same frame rows")
        for ((i, doc) in docs.withIndex()) assertContentEquals(doc.bytes, p.replay(viaArchive, i))
        assertFailsWith<IllegalArgumentException> { p.replay(viaArchive, -1) }
        assertFailsWith<IllegalArgumentException> { p.replay(viaArchive, 4) }
    }

    @Test
    fun theIdFollowsTheDocumentsTheirPathsTheirTypesAndTheirOrderAndNothingElse() {
        val docs = documents(1, 5, 9)
        val base = pipeline().store(series(docs)).id()
        assertEquals(base, pipeline().store(series(docs)).id(), "the same documents in a fresh store")
        assertNotEquals(base, pipeline().store(series(listOf(docs[1], docs[0], docs[2]))).id(), "another order")
        assertNotEquals(base, pipeline().store(series(docs.take(2))).id(), "one document fewer")
        assertNotEquals(base, pipeline().store(series(listOf(docs[0].copy(path = "other"), docs[1], docs[2]))).id(), "another path")
        assertNotEquals(base, pipeline().store(series(listOf(docs[0], docs[1].copy(mediaType = "other/type"), docs[2]))).id(), "another media type")
        assertNotEquals(base, pipeline().store(series(listOf(docs[0], docs[1], docs[2].copy(bytes = bytesOf(9, 77))))).id(), "other bytes")
        assertNotEquals(base, pipeline(size = 3).store(series(docs)).id(), "other cuts of the same bytes: the frames are in the manifest")
    }

    @Test
    fun anArchiveOfNoDocumentsIsAnArchiveAndTwoDocumentsOfOneContentShareTheirFrames() {
        val p = pipeline()
        val none = p.store(series(emptyList()))
        assertEquals(0, none.at(TreeDocK.DocumentCount))
        assertEquals(0, none.at(TreeDocK.FrameCount))
        val reopened = p.open(none.at(TreeDocK.ManifestCid) as ContentId, 0, 0, 1000)
        assertEquals(0, reopened.at(TreeDocK.DocumentCount))
        assertEquals(none.id(), reopened.id())
        val twins = p.store(series(listOf(TreeDocument("a", "x", bytesOf(9)), TreeDocument("b", "x", bytesOf(9)))))
        assertEquals(listOf(0, 3), (0..1).map { values(docRows(twins), it)[3] }, "each has frames of its own in the archive")
        assertEquals(values(frameRows(twins), 0)[1], values(frameRows(twins), 3)[1], "and they name the same blob")
        for (i in 0..1) assertContentEquals(bytesOf(9), p.restoreDocument(twins, i))
    }

    @Test
    fun aRestoreStopsAtTheByteLimitItIsGivenAndOnlyThere() {
        val p = pipeline()
        val archive = p.store(series(documents(0, 4, 13)))
        assertEquals(13, p.restoreDocument(archive, 2, 13).size)
        assertFailsWith<IllegalArgumentException> { p.restoreDocument(archive, 2, 12) }
        assertEquals(4, p.restoreDocument(archive, 1, 4).size)
        assertFailsWith<IllegalArgumentException> { p.restoreDocument(archive, 1, 3) }
        assertEquals(0, p.restoreDocument(archive, 0, 0).size)
        assertFailsWith<IllegalArgumentException> { p.restoreDocument(archive, 0, -1) }
        assertFailsWith<IllegalArgumentException> { p.restoreDocument(archive, -1) }
        assertFailsWith<IllegalArgumentException> { p.restoreDocument(archive, 3) }
    }

    @Test
    fun anArchiveIsOpenedOnlyWithinTheLimitsItIsGivenAndOnlyIfItIsThere() {
        val cas = CasStore.inMemory()
        val p = pipeline(cas)
        val archive = p.store(series(documents(1, 5, 9)))   // 3 documents, 1 + 2 + 3 = 6 frames
        val cid = archive.at(TreeDocK.ManifestCid) as ContentId
        assertEquals(6, p.open(cid, 3, 6, 100_000).at(TreeDocK.FrameCount))
        assertFailsWith<IllegalArgumentException> { p.open(cid, 2, 6, 100_000) }
        assertFailsWith<IllegalArgumentException> { p.open(cid, 3, 5, 100_000) }
        val size = cas.get(cid)!!.size
        p.open(cid, 3, 6, size)
        assertFailsWith<IllegalArgumentException> { p.open(cid, 3, 6, size - 1) }
        assertFailsWith<IllegalArgumentException> { p.open(cid, -1, 6, 100_000) }
        assertFailsWith<IllegalArgumentException> { p.open(cid, 3, 6, 0) }
        assertFailsWith<NoSuchElementException> { p.open(ContentId.of(byteArrayOf(9, 9, 9)), 3, 6, 100_000) }
    }

    @Test
    fun aDamagedChunkIsRefusedAndNeverReturnedAsTheDocument() {
        val cas = CasStore.inMemory()
        val p = pipeline(cas)
        val archive = p.store(series(listOf(TreeDocument("v", "t", bytesOf(9, 5)))))
        cas.corrupt(values(frameRows(archive), 1)[1] as ContentId)
        assertFailsWith<IllegalStateException> { p.restoreDocument(archive, 0) }
        val other = pipeline(CasStore.inMemory()).store(series(listOf(TreeDocument("v", "t", bytesOf(9, 5)))))
        val gone = pipeline(CasStore.inMemory())   // a store that does not hold the chunks of that archive
        assertFailsWith<IllegalStateException> { gone.restoreDocument(other, 0) }
    }

    @Test
    fun aFrameSizeThatCutsNothingIsRefusedWhenThePipelineIsMade() {
        assertFailsWith<IllegalArgumentException> { TreeDocPipeline(CasStore.inMemory(), 0) }
        assertFailsWith<IllegalArgumentException> { TreeDocPipeline(CasStore.inMemory(), -1) }
        TreeDocPipeline(CasStore.inMemory(), 1)
    }

    @Test
    fun aManifestThatIsNotAnArchiveIsRefusedByName() {
        val cas = CasStore.inMemory()
        val p = pipeline(cas)
        val chunk = bytesOf(3)
        val chunkCid = cas.put(chunk).value
        val doc = mapOf("path" to "p", "mediaType" to "t", "cid" to ContentId.of(chunk).value)
        fun open(manifest: Map<String, Any?>) = p.open(cas.put(CanonicalCbor.encodeMap(manifest)), 5, 5, 1000)
        fun frame(ordinal: Int, cid: String = chunkCid) = mapOf("doc" to ordinal, "cid" to cid)
        assertEquals(1, open(mapOf("docs" to listOf(doc), "frames" to listOf(frame(0)))).at(TreeDocK.DocumentCount) as Int)
        assertFailsWith<IllegalArgumentException>("a frame of a document that is not there") { open(mapOf("docs" to listOf(doc), "frames" to listOf(frame(1)))) }
        assertFailsWith<IllegalArgumentException>("a negative document") { open(mapOf("docs" to listOf(doc), "frames" to listOf(frame(-1)))) }
        assertFailsWith<IllegalArgumentException>("a document ordinal that is not a whole number") { open(mapOf("docs" to listOf(doc), "frames" to listOf(mapOf("doc" to 0.5, "cid" to chunkCid)))) }
        assertFailsWith<IllegalArgumentException>("a document ordinal that wraps to 0 as an Int") { open(mapOf("docs" to listOf(doc), "frames" to listOf(mapOf("doc" to 4294967296L, "cid" to chunkCid)))) }
        assertFailsWith<IllegalArgumentException>("frames out of document order") { open(mapOf("docs" to listOf(doc, doc), "frames" to listOf(frame(1), frame(0)))) }
        assertFailsWith<IllegalArgumentException>("a document with no frame") { open(mapOf("docs" to listOf(doc), "frames" to emptyList<Any?>())) }
        assertFailsWith<IllegalArgumentException>("a frame cid that is not a cid") { open(mapOf("docs" to listOf(doc), "frames" to listOf(frame(0, "not-a-cid")))) }
        assertFailsWith<IllegalStateException>("no documents") { open(mapOf("frames" to emptyList<Any?>())) }
        assertFailsWith<IllegalStateException>("no frames") { open(mapOf("docs" to emptyList<Any?>())) }
    }

    @Test
    fun theRowsOfADocumentAreWhatWasStoredWhateverTheCallerDoesWithItsArrayAfterwards() = runTest {
        for (way in listOf("store", "archive")) {
            val p = pipeline(CasStore.inMemory())
            val bytes = bytesOf(9, 3)
            val original = bytes.copyOf()
            val archive = if (way == "store") p.store(series(listOf(TreeDocument("a", "t", bytes)))) else p.archive(series(listOf(TreeDocument("a", "t", bytes))))
            val cid = ContentId.of(original)
            assertEquals(cid, values(docRows(archive), 0)[2], way)
            bytes[0] = (bytes[0] + 1).toByte()   // the caller reuses its buffer
            assertEquals(cid, values(docRows(archive), 0)[2], "$way: the cid the archive reports for the document is the stored one")
            assertContentEquals(original, p.restoreDocument(archive, 0), "$way: and the document is what was stored")
            assertContentEquals(original, p.open(archive.at(TreeDocK.ManifestCid) as ContentId, 5, 5, 1000).let { p.restoreDocument(it, 0) }, "$way: and so is the one opened from the manifest")
        }
    }

    @Test
    fun aDocumentWhoseFramesAreNotTheBytesItsManifestNamesIsRefusedAtRestoreNotReturned() = runTest {
        val cas = CasStore.inMemory()
        val p = pipeline(cas)
        val chunk = bytesOf(3)
        val chunkCid = cas.put(chunk).value
        val other = ContentId.of(bytesOf(3, 99)).value
        val doc = mapOf("path" to "p", "mediaType" to "t", "cid" to other)   // names bytes the one frame does not hold
        val opened = p.open(cas.put(CanonicalCbor.encodeMap(mapOf("docs" to listOf(doc), "frames" to listOf(mapOf("doc" to 0, "cid" to chunkCid))))), 5, 5, 1000)
        assertFailsWith<IllegalStateException> { p.restoreDocument(opened, 0) }
        assertFailsWith<IllegalStateException> { p.replay(opened, 0) }
    }

    @Test
    fun theFramesOfAnArchiveAreNamedByTheSchemaOfTheirEnum() {
        val archive = pipeline().store(series(documents(5)))
        assertEquals(TreeDocFrameColumn.entries.map { it.name }, names(frameRows(archive), 0))
        assertEquals(listOf("DOCUMENT_ORDINAL", "PAYLOAD"), names(frameRows(archive), 0))
    }

    @Test
    fun theColumnsOfADocumentRowAreNamedForWhatTheyHoldAndNoTwoAlike() {
        val archive = pipeline().store(series(documents(5)))
        assertEquals(listOf("path", "mediaType", "cid", "firstFrame", "frameCount"), names(docRows(archive), 0))
        val p = pipeline()
        val opened = p.open(p.store(series(documents(5))).at(TreeDocK.ManifestCid) as ContentId, 5, 5, 100_000)
        assertEquals(names(docRows(archive), 0), names(docRows(opened), 0), "an opened archive names its columns as a stored one does")
        assertTrue(names(docRows(archive), 0).toSet().size == 5)
    }
}
