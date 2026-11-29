package borg.trikeshed.narsese

import borg.trikeshed.lib.*

/** I03: every premise and every evaluation names its context; there is no default union of contexts. */
enum class EvidenceContext { ASSERTED, HYPOTHETICAL, FICTIONAL, DERIVED }

/** I05: absent, opposed and conflicting evidence are three different states, and absence is not opposition. */
enum class ConditionalStatus { PENDING, ELIGIBLE, INELIGIBLE, CONFLICT }

data class ConditionalClause(val antecedent: String, val consequent: String)

data class ConditionalPremise(
    val term: String,
    val polarity: Boolean,
    val context: EvidenceContext = EvidenceContext.ASSERTED,
    val source: String? = null,
)

data class ConditionalEvaluation(
    val status: ConditionalStatus,
    /** Named only when [status] is ELIGIBLE: a denied antecedent says nothing about the consequent. */
    val consequent: String?,
    val context: EvidenceContext,
    val affirmed: Series<ConditionalPremise>,
    val denied: Series<ConditionalPremise>,
)

/**
 * The antecedent's premises as an evaluation in [context] sees them: the asserted ones and its own.
 * A hypothetical premise therefore changes only the hypothetical evaluation, even in a shared list.
 * The same contract is held by `ConditionalEvaluator` in utils/lcnc-demo, against the same fixture.
 */
fun ConditionalClause.evaluate(
    premises: Series<ConditionalPremise>,
    context: EvidenceContext = EvidenceContext.ASSERTED,
): ConditionalEvaluation {
    val seen = premises.filter { it.term == antecedent && (it.context == EvidenceContext.ASSERTED || it.context == context) }
    val affirmed = seen.filter { it.polarity }
    val denied = seen.filter { !it.polarity }
    val status = when {
        affirmed.isNotEmpty() && denied.isNotEmpty() -> ConditionalStatus.CONFLICT
        affirmed.isNotEmpty() -> ConditionalStatus.ELIGIBLE
        denied.isNotEmpty() -> ConditionalStatus.INELIGIBLE
        else -> ConditionalStatus.PENDING
    }
    return ConditionalEvaluation(status, consequent.takeIf { status == ConditionalStatus.ELIGIBLE }, context, affirmed, denied)
}
