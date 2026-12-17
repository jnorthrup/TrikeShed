package borg.trikeshed.dag

import borg.trikeshed.cursor.BlackboardContext
import borg.trikeshed.lib.Join
import borg.trikeshed.lib.Series
import borg.trikeshed.lib.j
import borg.trikeshed.lib.iterator
import borg.trikeshed.lib.α
import borg.trikeshed.lib.toList
import borg.trikeshed.lib.toSeries
import borg.trikeshed.lib.s_
import borg.trikeshed.lib.plus
import borg.trikeshed.lib.emptySeriesOf

/**
 * JobDependencyProduction — behavior-preserving extraction of the network's
 * old hardcoded evaluateRules: submitted jobs start when dependency-free or
 * when every dependency token is closed; a failed dependency blocks. The
 * declared interest ("lifecycle" ⋈ "submitted") IS the old submittedCount
 * short-circuit, now expressed through the generalized gate.
 */
class JobDependencyProduction : ReteProduction {

    companion object {
        const val START_RULE = "start-job"
        const val BLOCK_RULE = "block-job"

        /** The ids of the two rule versions: digests of constants, taken once and not for every activation of every op. */
        private val START_VERSION = borg.trikeshed.job.ContentId.of("rule-start-v1".encodeToByteArray())
        private val BLOCK_VERSION = borg.trikeshed.job.ContentId.of("rule-block-v1".encodeToByteArray())
    }

    override val ruleId: String = "job-dependency"
    override val salience: Int = 100

    override val interests: Series<Join<String, Any?>> = 1 j { _: Int -> "lifecycle" j ("submitted" as Any?) }

    override fun evaluate(net: ReteNetwork, partitionId: String, fire: (Activation) -> Unit) {
        val jobs = net.workingMemory.query(BlackboardContext(partitionId), "lifecycle" j "submitted")

        for (jobFact in jobs) {
            @Suppress("UNUSED_VARIABLE")
            val jobId = jobFact.fields["jobId"] as? String ?: continue
            @Suppress("UNCHECKED_CAST")
            val deps = jobFact.fields["dependencies"] as? List<String> ?: emptyList()

            if (deps.isEmpty()) {
                fire(start(jobFact, emptySeriesOf()))
                continue
            }

            // A dependency is the job fact of that id on the same board: the supervisor asserts a job as FactId(board, jobId).
            // Its `dependencies` list names them; no fact holds a `dependsOn` for a beta memory to join.
            val found = ArrayList<ReteStoredFact>(deps.size)
            for (dep in deps) for (fact in net.workingMemory.facts(FactId(partitionId, dep))) found += fact

            val anyFailed = found.firstOrNull { it.fields["lifecycle"] == "failed" }
            if (anyFailed != null) {
                fire(block(jobFact, s_[anyFailed]))
                continue
            }

            if (found.size == deps.size && found.all { it.fields["lifecycle"] == "closed" }) {
                fire(start(jobFact, found.toSeries()))
            }
        }
    }

    private fun start(jobFact: ReteStoredFact, supportFacts: Series<ReteStoredFact>): Activation = Activation(
        activationId = "start-${jobFact.factId.b}",
        ruleId = START_RULE,
        ruleKind = ReteRuleKind.JOB_START,
        ruleVersionCid = START_VERSION,
        salience = 100,
        sequence = (jobFact.fields["revision"] as? Long) ?: 0L,
        supportCids = (s_[jobFact.versionCid] + supportFacts.α { it.versionCid }).toList(),
        bindings = mapOf("jobId" to (jobFact.fields["jobId"] as String)),
    )

    private fun block(jobFact: ReteStoredFact, supportFacts: Series<ReteStoredFact>): Activation = Activation(
        activationId = "block-${jobFact.factId.b}",
        ruleId = BLOCK_RULE,
        ruleKind = ReteRuleKind.JOB_BLOCK,
        ruleVersionCid = BLOCK_VERSION,
        salience = 100,
        sequence = (jobFact.fields["revision"] as? Long) ?: 0L,
        supportCids = (s_[jobFact.versionCid] + supportFacts.α { it.versionCid }).toList(),
        bindings = mapOf("jobId" to (jobFact.fields["jobId"] as String), "reason" to "dependency failed"),
    )
}
