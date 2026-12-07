package borg.trikeshed.lcnc

import borg.trikeshed.job.ContentId
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** The council's verdict extractor takes a reply's JSON object and nothing a brace pair of prose looks like, a convening config cannot ask for more seats than a panel holds, and a record cut short at any effect is finished by running it again. */
class CouncilNodesTest {
    private fun verdictOf(reply: String): Map<*, *> = CouncilNodes.ruling(reply)["verdict"] as Map<*, *>

    @Test fun aVerdictObjectIsFoundBesideProseThatHoldsBraces() {
        val granted = """{"disposition":"granted","mistrial":false}"""
        for (reply in listOf(
            "Verdict: $granted (see §{7.2})",
            "{ $granted }",
            "{$granted}",
            "Ruling:\n```json\n$granted\n```\nCited: {Wilkins, 2021} and {see above}",
            "$granted }",
            "{ not json } $granted",
        )) assertEquals("granted", verdictOf(reply)["disposition"], reply)
    }

    @Test fun aMistrialIsNotHiddenByABracePairAfterIt() {
        val ruling = CouncilNodes.ruling("""{"mistrial": true, "disposition": "none"} Cited: {Wilkins, 2021}""")
        assertEquals(true, ruling["mistrial"])
        assertEquals(false, ruling["needsClarification"])
        val clarify = CouncilNodes.ruling("""{"needsClarification": true, "clarificationQuestion": "which section?"} and {see above}""")
        assertEquals(true, clarify["needsClarification"])
        assertEquals("which section?", clarify["clarificationQuestion"])
    }

    @Test fun theLastObjectWinsAndBracesInStringsAreData() {
        assertEquals("second", verdictOf("""{"disposition":"first"} then {"disposition":"second"}""")["disposition"])
        assertEquals("a } b { c", verdictOf("""{"disposition":"a } b { c"}""")["disposition"])
        assertEquals("say \"}\" ok", verdictOf("""x {"disposition":"say \"}\" ok"} y""")["disposition"])
        assertEquals("inner", ((verdictOf("""{"detail":{"disposition":"inner"},"n":1}""")["detail"]) as Map<*, *>)["disposition"])
    }

    @Test fun malformedJsonIsNoVerdictAndBothFlagsAreFalse() {
        for (reply in listOf("""{"mistrial": true,}""", """{"mistrial": true "needsClarification": true}""", "{'mistrial': true}", """{"mistrial": tru}""")) {
            val ruling = CouncilNodes.ruling(reply)
            assertEquals(false, ruling["mistrial"], reply)
            assertEquals(false, ruling["needsClarification"], reply)
            assertEquals(reply, (ruling["verdict"] as Map<*, *>)["disposition"], reply)
        }
    }

    @Test fun personasBeyondTheBoundAreRefusedBeforeTheyAreAllocated() {
        for (experts in listOf(0, -1, 10, 2_000_000_000)) {
            val refused = assertFailsWith<IllegalArgumentException>("experts $experts") {
                CouncilNodes.parseCouncilConfig(mapOf("panels" to listOf(mapOf("name" to "p", "experts" to experts))))
            }
            assertTrue("allowed 1..9" in refused.message.orEmpty(), refused.message)
        }
        assertEquals(9, CouncilNodes.parseCouncilConfig(mapOf("panels" to listOf(mapOf("name" to "p", "experts" to 9)))).panels.single().personas.size)
    }

    // ── council.record: a run that stopped at any effect, run again ───────────────────────────────────────────────

    private val okDialog = CouncilDialog { SeatOutcome.Ok("the take", "m") }
    private val docCid = ContentId.of("the document".encodeToByteArray()).value

    private fun turn(seat: String, text: String): Map<String, Any?> = mapOf("seat" to seat, "panel" to "p1", "role" to "expert", "round" to 1,
        "status" to "ok", "text" to text, "cid" to ContentId.of(text.encodeToByteArray()).value)

    private fun inputs(mistrial: Boolean) = mapOf<String, Any?>(
        "verdict" to mapOf("disposition" to "granted", "needsClarification" to false, "mistrial" to mistrial),
        "transcript" to listOf("panel one transcript", "panel positions"),
        "turns" to listOf(turn("e1", "take one"), turn("e2", "take two")),
        "caseId?" to "case-7", "documentCid?" to docCid,
    )

    /** The in-memory seams, counting every effect and failing the [failAt]th. */
    private fun counting(store: InMemoryRecordStore, failAt: Int, calls: IntArray): RecordSeams {
        val base = RecordSeams.inMemory(store)
        fun tick(name: String) { calls[0]++; if (calls[0] == failAt) throw IllegalStateException("injected at $failAt ($name)") }
        return base.copy(
            casPut = { b -> tick("cas"); base.casPut(b) },
            blackboardPut = { k, f, s -> tick("blackboard"); base.blackboardPut(k, f, s) },
            kifSink = { tick("kif"); base.kifSink(it) },
            couchPut = { i, b -> tick("couch"); base.couchPut(i, b) },
            recordRuling = { c, v, t -> tick("ruling"); base.recordRuling(c, v, t) },
            recordMistrial = { c, r -> tick("mistrial"); base.recordMistrial(c, r) },
        )
    }

    private suspend fun record(seams: RecordSeams, mistrial: Boolean) = CouncilNodes.registry(okDialog, seams).getValue("council.record")
        .run(LcncNode("record", "council.record", params = mapOf("caseId" to "default")), inputs(mistrial))

    /** The in-memory kif and ruling logs append on every call; the production sinks answer the same call once (kif-ledger by content hash, KifKnowledgeBase.assert by string, CouncilCaseRegistry.record by command key), so the logs are compared as sets. */
    private fun finalState(s: InMemoryRecordStore): List<Any?> =
        listOf(s.couch.toSortedMap(), s.blackboard.toSortedMap(), s.blackboardSources.toSortedMap(), s.kif.toSet(), s.rulings.toSet(), s.mistrials.toSet(), s.cas.keys.sorted())

    @Test fun aRecordStoppedAtAnyEffectAndRunAgainEndsAsACleanRunDoes() = runTest {
        for (mistrial in listOf(false, true)) {
            val clean = InMemoryRecordStore()
            val calls = IntArray(1)
            record(counting(clean, -1, calls), mistrial)
            assertEquals(if (mistrial) 11 else 12, calls[0], "effects of a clean record, mistrial=$mistrial (five CAS puts, the journal in three phases, the index twice, the lifecycle, and the ruling's one KIF fact)")
            val wrong = ArrayList<String>()
            for (k in 1..calls[0]) {
                val store = InMemoryRecordStore()
                assertFails("an effect fails at $k") { record(counting(store, k, IntArray(1)), mistrial) }
                if (store.kif.isNotEmpty() && store.rulings.isEmpty()) wrong += "k=$k: a ruling fact is in the bank before the lifecycle committed"
                runCatching { record(RecordSeams.inMemory(store), mistrial) }.onFailure { wrong += "k=$k: the second run failed: ${it.message}" }
                if (finalState(store) != finalState(clean)) wrong += "k=$k: the second run ended in another state than a clean run"
            }
            assertEquals(emptyList(), wrong, "mistrial=$mistrial")
            val kif = clean.kif.size
            assertEquals(if (mistrial) 0 else 1, kif, "a ruling enters the bank once; a mistrial not at all")
        }
    }
}
