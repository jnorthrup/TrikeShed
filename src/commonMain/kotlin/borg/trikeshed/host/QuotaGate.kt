package borg.trikeshed.host

import borg.trikeshed.agent.modelmux.QuotaLegion
import borg.trikeshed.modelmux.ModelResponseReceipt

/**
 * Admission for the model lane: a call goes through only while its key is available in the
 * legion, and its receipt is metered back. The legion is TrikeShed's [QuotaLegion]; the host
 * holds one key id and its provider, and the clock is injected so a test can move it.
 */
class QuotaGate(
    private val legion: QuotaLegion,
    private val keyId: String,
    private val provider: String,
    private val now: () -> Long,
) {
    sealed class Admission {
        data object Admitted : Admission()
        data class Refused(val why: String) : Admission()
    }

    /** Whether a call may go now, and why not when it may not. */
    fun admit(): Admission =
        if (legion.isAvailable(keyId, now())) Admission.Admitted
        else Admission.Refused("quota exhausted or the key is benched for $provider")

    /** Meter one call's receipt against the key: a 429 exhausts it, tokens are charged. */
    fun meter(receipt: ModelResponseReceipt) = legion.applyReceipt(keyId, provider, receipt, now())

    /** An out-of-band exhaustion signal (a 429 the caller saw). */
    fun exhaust() = legion.exhaust(keyId, provider, now())

    /** After backoff: the key re-enters the legion. */
    fun reinstate() = legion.reinstate(keyId)

    /** The per-key budget for this provider (0 = unmetered). */
    fun limit(): Long = legion.limitFor(provider)
}
