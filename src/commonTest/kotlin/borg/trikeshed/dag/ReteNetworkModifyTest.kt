package borg.trikeshed.dag

import borg.trikeshed.cursor.BlackboardContext
import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.Join
import borg.trikeshed.lib.Series
import borg.trikeshed.lib.j
import borg.trikeshed.lib.s_
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A modify the network refuses leaves it as it was: the interest counters count only the facts the working memory holds. */
class ReteNetworkModifyTest {
    private class Counting : ReteProduction {
        var evaluations = 0
        override val ruleId = "counting"
        override val salience = 1
        override val interests: Series<Join<String, Any?>> = s_["lifecycle" j ("submitted" as Any?)]
        override fun evaluate(net: ReteNetwork, partitionId: String, fire: (Activation) -> Unit) { evaluations++ }
    }

    private fun cid(text: String) = ContentId.of(text.encodeToByteArray())

    @Test
    fun aModifyOfAFactThatIsNotThereCountsNoInterest() = runTest {
        val net = ReteNetwork()
        val rule = Counting()
        net.register(rule)
        assertFailsWith<IllegalStateException> { net.modify(FactId("p", "x"), mapOf("lifecycle" to "submitted"), cid("v")) }
        // a closed fact on the board: no submitted fact exists, so a rule that wants one has nothing to look at
        net.assert(FactId("p", "y"), mapOf("lifecycle" to "closed"), cid("w"), BlackboardContext("p"))
        assertEquals(0, rule.evaluations, "evaluations on a board with no submitted fact")
    }

    @Test
    fun aModifyOfAFactThatIsThereMovesTheInterestWithIt() = runTest {
        val net = ReteNetwork()
        val rule = Counting()
        net.register(rule)
        net.assert(FactId("p", "x"), mapOf("lifecycle" to "closed"), cid("v1"), BlackboardContext("p"))
        assertEquals(0, rule.evaluations, "a closed fact: no interest")
        net.modify(FactId("p", "x"), mapOf("lifecycle" to "submitted"), cid("v2"))
        assertEquals(1, rule.evaluations, "the fact became a submitted one")
        net.modify(FactId("p", "x"), mapOf("lifecycle" to "closed"), cid("v3"))
        val seen = rule.evaluations
        net.assert(FactId("p", "z"), mapOf("lifecycle" to "closed"), cid("w"), BlackboardContext("p"))
        assertEquals(seen, rule.evaluations, "the fact closed again: the board has no interest left")
    }
}
