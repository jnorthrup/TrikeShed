package borg.trikeshed.ubifs

import borg.trikeshed.lib.*
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The log and the journal heads: the commit start node, the reference nodes to the buds, and where the log ends (replay_log_leb). */
class UbifsLogTest {
    fun refusal(body: () -> Unit): String = assertFailsWith<IllegalArgumentException> { body() }.message!!

    fun journal(edit: ByteArray.() -> Unit = {}): UbifsJournal = runBlocking {
        UbifsImage.open(ubifsVolume(ubifsBytes(edit)), LEB_BYTES).journal()
    }

    /** LEB 3, the first log LEB, as erased flash with [pieces] at their offsets, over the fixture's. */
    fun ByteArray.log(vararg pieces: Pair<Int, ByteArray>) = erased(LEB_BYTES).also { leb -> for ((offs, node) in pieces) node.copyInto(leb, offs) }.copyInto(this, at(3))

    /** The reference node of the fixture with [edit] applied and re-sealed. */
    fun ref(sqnum: Long = 3, edit: ByteArray.() -> Unit = {}): ByteArray = REF_NODE.copyOf().also { it.putLe32(8, sqnum); it.edit() }.sealed()

    @Test
    fun theLogHoldsTheCommitStartAndTheBudsReferenceAndEndsAtTheHead() {
        val j = journal()
        println("journal: commit ${j.commit.cmtNo}, ${j.refs.size} bud(s), log head LEB ${j.headLnum}:${j.headOffs}")
        assertEquals(1L, j.commit.cmtNo); assertEquals(2L, j.commit.node.sqnum)
        assertEquals(1, j.refs.size)
        val ref = j.refs[0]
        assertEquals(17, ref.lnum); assertEquals(0, ref.offs); assertEquals(2, ref.jhead); assertEquals(UbifsJhead.UBIFS_DATA_HEAD, ref.head)
        assertEquals(3, j.headLnum); assertEquals(CS_NODE.size + REF_NODE.size, j.headOffs, "the log's empty space starts after its two nodes")
    }

    @Test
    fun theLogRunsOnIntoTheNextLebAndAnOlderOneEndsIt() {
        // LEB 4 starts with a reference node newer than the commit start: the log goes on, and the head moves there
        val onward = journal { ref(sqnum = 7).copyInto(this, at(4)) }
        assertEquals(2, onward.refs.size); assertEquals(4, onward.headLnum); assertEquals(REF_NODE.size, onward.headOffs)
        // LEB 4 starts with one older than it: a committed LEB UBIFS un-mapped and did not erase; the log ended at LEB 3
        val ended = journal { ref(sqnum = 1).copyInto(this, at(4)) }
        assertEquals(1, ended.refs.size); assertEquals(3, ended.headLnum)
    }

    @Test
    fun theLogIsARingOfItsLebs() {
        val sb = UbifsSuperblock.parse(leb0(), LEB_BYTES, VOLUME_LEBS)
        assertEquals(4, sb.nextLogLnum(3)); assertEquals(3, sb.nextLogLnum(4), "the last log LEB is followed by the first")
    }

    @Test
    fun theFirstNodeMustBeTheCommitStartOfTheMastersCommit() {
        assertTrue("wrong commit number 2 expected 1" in refusal { journal { CS_NODE.copyOf().also { it.putLe32(24, 2) }.sealed().copyInto(this, at(3)) } })
        assertTrue("first log node at LEB 3:0 is not CS node" in refusal { journal { log(0 to REF_NODE) } })
        assertTrue("holds no node: not even the commit start node of commit 1" in refusal { journal { erased(LEB_BYTES).copyInto(this, at(3)) } })
    }

    @Test
    fun aReferenceNodeIsHeldToTheJournalHeadsAndTheMainAreaAndTheMinIoUnit() {
        assertTrue("bad reference node at LEB 3:32: head 3 of 3" in refusal { journal { ref { putLe32(32, 3) }.copyInto(this, at(3, 32)) } })
        assertTrue("bud LEB 7:0" in refusal { journal { ref { putLe32(24, 7) }.copyInto(this, at(3, 32)) } })
        assertTrue("bud LEB 18:0" in refusal { journal { ref { putLe32(24, 18) }.copyInto(this, at(3, 32)) } })
        assertTrue("bud LEB 17:4" in refusal { journal { ref { putLe32(28, 4) }.copyInto(this, at(3, 32)) } })
        assertTrue("bud LEB 17:15361" in refusal { journal { ref { putLe32(28, 15361) }.copyInto(this, at(3, 32)) } })
    }

    @Test
    fun aLogLebsFirstNodeIsAtOffsetZeroNotAfterPaddingBytes() {
        val pad = ByteArray(8).also { it.fill(UBIFS_PADDING_BYTE.toByte()) }
        assertTrue("first node is not at zero offset in log LEB 3" in refusal { journal { log(0 to pad, 8 to CS_NODE, 40 to REF_NODE) } })
    }

    @Test
    fun aReferenceNodeIsParsedOnlyFromAReferenceNode() {
        val sb = UbifsSuperblock.parse(leb0(), LEB_BYTES, VOLUME_LEBS)
        val cs = UbifsNode.cut(erased(LEB_BYTES).also { CS_NODE.copyInto(it) }.toSeries(), 3, 0)
        assertTrue("is UBIFS_CS_NODE, not UBIFS_REF_NODE" in refusal { UbifsRef.parse(cs, sb) })
    }

    @Test
    fun onlyReferenceNodesAndALeadingCommitStartBelongInTheLog() {
        assertTrue("unexpected node in log: UBIFS_INO_NODE at LEB 3:32" in refusal { journal { INO_70.copyInto(this, at(3, 32)) } })
        assertTrue("unexpected node in log: a CS node at LEB 3:32" in refusal { journal { log(0 to CS_NODE, 32 to CS_NODE) } })
        assertTrue("bad sqnum 1 at LEB 3:32, commit sqnum 2" in refusal { journal { ref(sqnum = 1).copyInto(this, at(3, 32)) } })
    }
}
