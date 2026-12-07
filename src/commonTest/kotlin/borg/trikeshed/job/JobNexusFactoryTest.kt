package borg.trikeshed.job

import borg.trikeshed.dag.FactId
import borg.trikeshed.dag.ReteNetwork
import borg.trikeshed.lib.size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * [JobNexusFactory.open] against [JobNexusBindings]: every component factory the bindings carry is called, in assembly order, and a
 * failure at any stage marks the components opened before it closed and leaves the later ones out of the trace.
 */
class JobNexusFactoryTest {
    private val stages = listOf("scope", "cas", "wal", "index", "rete", "projection", "checkpoint")

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Test
    fun aSuccessfulOpenCallsEveryComponentFactoryInOrder() {
        val called = mutableListOf<String>()
        val bindings = JobNexusBindings(
            parentScope = scope(),
            componentFactories = JobNexusComponentFactories(
                casStoreFactory = CasStoreFactory { called += "cas"; CasStore.inMemory() },
                walFactory = JobLogFactory { called += "wal"; JobLog.inMemory() },
                indexFactory = JobIndexFactory { called += "index"; JobIndex() },
                reteFactory = ReteNetworkFactory { called += "rete"; ReteNetwork() },
                projectionFactory = ProjectionFactory { called += "projection"; JobProjectionEngine() },
                checkpointFactory = CheckpointFactory { called += "checkpoint"; Checkpoint() },
            ),
        )
        val element = JobNexusFactory.open(JobNexusSpec(), bindings)
        try {
            assertEquals(stages.drop(1), called)
            assertEquals(stages, bindings.closeTrace.map { it.component })
            assertTrue(bindings.closeTrace.none { it.closed })
            assertTrue(element.rootJob.isActive && !element.commandChannelClosed)
        } finally {
            element.cancel()
        }
    }

    @Test
    fun aFailureAtAnyStageClosesWhatWasOpenedBeforeIt() {
        val failing = mapOf(
            "cas" to JobNexusComponentFactories(casStoreFactory = FailingCasStoreFactory()),
            "wal" to JobNexusComponentFactories(walFactory = FailingJobLogFactory()),
            "index" to JobNexusComponentFactories(indexFactory = FailingJobIndexFactory()),
            "rete" to JobNexusComponentFactories(reteFactory = FailingReteNetworkFactory()),
            "projection" to JobNexusComponentFactories(projectionFactory = FailingProjectionFactory()),
            "checkpoint" to JobNexusComponentFactories(checkpointFactory = FailingCheckpointFactory()),
        )
        for ((stage, factories) in failing) {
            val bindings = JobNexusBindings(parentScope = scope(), componentFactories = factories)
            assertFailsWith<RuntimeException>(stage) { JobNexusFactory.open(JobNexusSpec(), bindings) }
            assertEquals(stages.takeWhile { it != stage }, bindings.closeTrace.map { it.component }, "the trace after a failure at $stage")
            assertTrue(bindings.closeTrace.all { it.closed }, "everything opened before $stage is closed")
        }
    }

    @Test
    fun theSupervisorRunsTheNetworkItWasGiven() = runTest {
        val network = ReteNetwork()
        val bindings = JobNexusBindings(
            parentScope = backgroundScope,
            componentFactories = JobNexusComponentFactories(reteFactory = ReteNetworkFactory { network }),
        )
        val element = JobNexusFactory.open(JobNexusSpec(), bindings)
        element.submit(JobCommand.Submit(JobId.of("a"), "submit-a"))
        var waited = 0
        while (network.workingMemory.facts(FactId("job-board", "a")).size == 0 && waited++ < 300) delay(10)
        assertEquals(1, network.workingMemory.facts(FactId("job-board", "a")).size, "the job reached the network the bindings named")
    }
}
