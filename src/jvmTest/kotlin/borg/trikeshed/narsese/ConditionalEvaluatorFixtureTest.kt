package borg.trikeshed.narsese

import borg.trikeshed.lib.*
import borg.trikeshed.parse.reifyStrict
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

/**
 * One contract, two implementations: utils/lcnc-demo/tests/test_lcnc.py (EvidenceStateTests) evaluates this fixture
 * through the Python ConditionalEvaluator; this reads the same file, so the lanes cannot drift apart unseen.
 */
class ConditionalEvaluatorFixtureTest {
    private val fixture = reifyStrict(Files.readString(Path.of("utils/lcnc-demo/fixtures/f05-release-clause.json"))) as Map<*, *>
    private val clauseRow = fixture["clause"] as Map<*, *>
    private val clause = ConditionalClause(clauseRow["antecedent"] as String, clauseRow["consequent"] as String)

    private fun context(name: Any?) = EvidenceContext.valueOf((name as String).uppercase())
    private fun premises(rows: Any?): Series<ConditionalPremise> = (rows as List<*>).map { value ->
        val row = value as Map<*, *>
        ConditionalPremise(row["term"] as String, row["polarity"] as Boolean, context(row["context"]), row["source"] as? String)
    }.toSeries()

    @Test fun everyEvidenceStateOfTheFixtureReadsAsItsExpectedStatus() {
        val states = fixture["evidenceStates"] as List<*>
        assertEquals(4, states.size)
        for (value in states) {
            val state = value as Map<*, *>
            val evaluation = clause.evaluate(premises(state["premises"]))
            assertEquals(ConditionalStatus.valueOf((state["expected"] as String).uppercase()), evaluation.status, state["id"] as String)
        }
    }

    @Test fun missingEvidenceIsNotANegativePremise() {
        val evaluation = clause.evaluate(emptySeriesOf())
        assertEquals(ConditionalStatus.PENDING, evaluation.status)
        assertNull(evaluation.consequent)
        assertEquals(0, evaluation.denied.size)
    }

    @Test fun onlyAnEligibleClauseNamesItsConsequent() {
        val states = (fixture["evidenceStates"] as List<*>).associate { (it as Map<*, *>)["id"] to premises(it["premises"]) }
        assertEquals(clause.consequent, clause.evaluate(states.getValue("state-affirmed")).consequent)
        assertNull(clause.evaluate(states.getValue("state-denied")).consequent)
        assertNull(clause.evaluate(states.getValue("state-conflict")).consequent)
    }

    @Test fun aHypotheticalPremiseIsInvisibleToTheAssertedContext() {
        val hypothetical = premises((fixture["hypothetical"] as Map<*, *>)["premises"])
        assertEquals(ConditionalStatus.PENDING, clause.evaluate(hypothetical, EvidenceContext.ASSERTED).status)
        assertEquals(ConditionalStatus.INELIGIBLE, clause.evaluate(hypothetical, EvidenceContext.HYPOTHETICAL).status)
    }

    @Test fun aHypotheticalBranchStillSeesWhatIsAsserted() {
        val affirmed = premises((fixture["evidenceStates"] as List<*>)[1].let { (it as Map<*, *>)["premises"] })
        val both = (affirmed.view.toList() + premises((fixture["hypothetical"] as Map<*, *>)["premises"]).view.toList()).toSeries()
        assertEquals(ConditionalStatus.ELIGIBLE, clause.evaluate(both, EvidenceContext.ASSERTED).status)
        assertEquals(ConditionalStatus.CONFLICT, clause.evaluate(both, EvidenceContext.HYPOTHETICAL).status)
    }
}
