package borg.trikeshed.kanban.module

import borg.trikeshed.context.nuid.*
import borg.trikeshed.couch.*
import borg.trikeshed.dag.*
import borg.trikeshed.graal.ConfixBlackboard
import borg.trikeshed.module.*
import borg.trikeshed.parse.*
import borg.trikeshed.userspace.nio.file.spi.JvmFileOperations
import borg.trikeshed.util.oroboros.CouchAttachmentGateway
import borg.trikeshed.util.oroboros.FileCasStore
import kotlinx.coroutines.*
import java.nio.file.Path
import kotlin.test.*

/**
 * What a run request that misses the value budget is answered (ledger row S21). A payload the client can cut down is a 413; the budget's own clock
 * running out is the server's and is a 503, because 413 tells a client that retrying cannot help.
 */
class LcncRunBudgetStatusTest {
    @org.junit.jupiter.api.io.TempDir lateinit var directory: Path

    @Test fun everyWayAValueMissesItsBudgetIsNamedAndOnlyTheClockIsTheServers() {
        val tight = ValueBudget(maxNodes = 10, maxChars = 100, maxDepth = 3)
        val misses = linkedMapOf(
            "depth_limit" to tight.violation((1..6).fold<Int, Any>("leaf") { inner, _ -> listOf(inner) }),
            "work_limit" to ValueBudget(maxNodes = 10).violation(List(11) { it }),
            "payload_limit" to ValueBudget(maxChars = 100).violation("x".repeat(101)),
            "unsupported_value" to tight.violation(Any()),
            "time_limit" to ValueBudget(maxMillis = -1).violation(listOf(1)),
        )
        for ((name, named) in misses) assertEquals(name, named, "ValueBudget names the miss $name")
        for (name in misses.keys - "time_limit") assertEquals(413, valueBudgetStatus(name), name)
        assertEquals(503, valueBudgetStatus("time_limit"))
        assertEquals("source_receipt_payload_limit", sourceReceiptLimit("work_limit"))
        assertEquals("source_receipt_time_limit", sourceReceiptLimit("time_limit"))
    }

    /** Posts [body] to `/api/lcnc/run` of a module that [configure] has set up, in a database and a state directory of its own; the status and the body of the answer. */
    private fun post(body: String, configure: KanbanModule.() -> Unit = {}): Pair<Int, String> = runBlocking {
        val home = directory.resolve("run-${runs++}")
        val files = JvmFileOperations()
        val cas = FileCasStore(files, home.resolve("cas").toString())
        val owner = SupervisorJob(coroutineContext[Job])
        val scope = CoroutineScope(Dispatchers.IO + owner + files)
        val store = CouchStoreFactory.casBacked(cas)
        val ctx = ModuleContext(Couch("run-budget", store, cas), ReteNetwork(), ReteProductionRegistry(),
            null, null, ConfixBlackboard.empty(), cas, CouchAttachmentGateway(store, cas),
            ModuleRouteRegistry(), scope, { 123L }, home.toFile())
        var handle: ModuleHandle? = null
        try {
            handle = KanbanModule().apply(configure).open(ctx)
            val path = "/api/lcnc/run"
            val response = withTimeout(30_000) {
                requireNotNull(ctx.routes.match(path)?.route("POST", path, "POST $path HTTP/1.1\r\n\r\n$body", null))
            }
            response.status to response.body
        } finally {
            withContext(NonCancellable) {
                handle?.drain()
                owner.cancelAndJoin()
            }
        }
    }

    private var runs = 0

    @Test fun aRunRequestWithMoreThanTheBudgetHoldsIsStillA413() {
        val (status, answer) = post(jsonOf(mapOf("program" to "nothing", "inputs" to mapOf("text" to "x".repeat(200_000)))))
        assertEquals(413, status, answer.take(120))
        assertTrue("payload_limit" in answer, answer.take(120))
    }

    @Test fun aRunRequestWhoseBudgetRanOutOfTimeIsA503AndTheSameRequestWithTimeToSpareIsNot() {
        val request = jsonOf(mapOf("program" to "nothing", "inputs" to mapOf("text" to "x")))
        val (status, answer) = post(request) { inputBudget = ValueBudget(maxMillis = -1) }
        assertEquals(503, status, answer.take(120))
        assertTrue("time_limit" in answer, answer.take(120))
        val (control, controlAnswer) = post(request)
        assertEquals(404, control, "the budget passes the request on to the program it names: ${controlAnswer.take(120)}")
        assertTrue("no_such_program" in controlAnswer, controlAnswer.take(120))
    }
}
