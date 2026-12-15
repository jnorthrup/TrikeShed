package borg.trikeshed.host

import borg.trikeshed.agent.modelmux.QuotaLegion
import borg.trikeshed.modelmux.ModelResponseReceipt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class QuotaGateTest {
    private fun receipt(status: Int, tokens: Int) =
        ModelResponseReceipt.mint("model", "anthropic", "hash", "chat", status, 5, inputTokens = tokens)

    @Test
    fun anExhaustedKeyIsRefusedUntilReinstated() {
        val gate = QuotaGate(QuotaLegion(), "k1", "anthropic") { 1_000L }
        assertIs<QuotaGate.Admission.Admitted>(gate.admit())
        gate.exhaust()
        assertIs<QuotaGate.Admission.Refused>(gate.admit())
        gate.reinstate()
        assertIs<QuotaGate.Admission.Admitted>(gate.admit())
    }

    @Test
    fun a429ReceiptExhaustsTheKey() {
        val gate = QuotaGate(QuotaLegion(), "k1", "anthropic") { 1_000L }
        gate.meter(receipt(429, 0))
        assertIs<QuotaGate.Admission.Refused>(gate.admit())
    }

    @Test
    fun theLegionSetsTheLimit() {
        assertEquals(0L, QuotaGate(QuotaLegion(), "k1", "anthropic") { 0L }.limit())
        assertEquals(500L, QuotaGate(QuotaLegion(defaultLimit = 500L), "k1", "anthropic") { 0L }.limit())
    }
}
