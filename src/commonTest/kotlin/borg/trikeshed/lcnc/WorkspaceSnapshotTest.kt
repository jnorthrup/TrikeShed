package borg.trikeshed.lcnc

import kotlin.test.*

/** The document that names a workspace at one instant keeps its identity through the text it is stored as. */
class WorkspaceSnapshotTest {
    private val snapshot = WorkspaceSnapshot(
        atMs = 1_795_810_000_123L,
        note = "quote \" backslash \\ tab\t newline\n \u00e9 \u2603",
        previousCid = null,
        programs = mapOf("b" to mapOf("programCid" to "sha256:b1", "sourceCid" to ""), "a" to mapOf("programCid" to "sha256:a1", "sourceCid" to "sha256:a0")),
        prompts = mapOf("p" to "sha256:p1"),
        projectDbs = listOf(mapOf("name" to "docs", "kind" to "couch", "path" to "/tmp/d", "updateSeq" to 7, "docs" to 3L)),
        receipts = mapOf("a" to mapOf("receiptCid" to "sha256:r1", "runId" to "run-1", "status" to "completed", "sequence" to 4L)),
    )

    @Test fun aSnapshotReadBackFromItsBytesHasTheSameIdentity() {
        val read = assertNotNull(WorkspaceSnapshot.fromJson(snapshot.bytes.decodeToString()))
        assertEquals(snapshot.cid, read.cid)
        assertEquals(snapshot.note, read.note)
        assertEquals(snapshot.previousCid, read.previousCid)
        assertEquals(snapshot.counts(), read.counts())
    }

    @Test fun aSnapshotThatChainsKeepsItsPredecessor() {
        val next = snapshot.copy(previousCid = snapshot.cid, atMs = snapshot.atMs + 1)
        val read = assertNotNull(WorkspaceSnapshot.fromJson(next.bytes.decodeToString()))
        assertEquals(snapshot.cid, read.previousCid)
        assertEquals(next.cid, read.cid)
    }

    @Test fun textThatIsNotASnapshotReadsAsNone() {
        assertNull(WorkspaceSnapshot.fromJson("[]"))
        assertNull(WorkspaceSnapshot.fromJson("""{"kind":"something-else"}"""))
    }
}
