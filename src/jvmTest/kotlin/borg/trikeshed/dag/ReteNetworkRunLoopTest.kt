package borg.trikeshed.dag

import borg.trikeshed.cursor.BlackboardContext
import borg.trikeshed.job.ContentId
import borg.trikeshed.job.JobCommand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The daemon runs [ReteNetwork.run] on one pool thread while another asserts the job facts and a third moves the started jobs to
 * active (the supervisor's fact consumer). The agenda is a plain map: the writers touch it under the network's lock, so the
 * run loop must pop under it too.
 */
class ReteNetworkRunLoopTest {
    private val board = BlackboardContext("job-board")

    private fun fields(id: String, lifecycle: String, revision: Long) =
        mapOf<String, Any?>("jobId" to id, "revision" to revision, "lifecycle" to lifecycle, "dependencies" to emptyList<String>())

    @Test
    fun theRunLoopStartsEveryAdmittedJobOnceWhileTheWritersAddAndMoveThem() = runBlocking {
        val net = ReteNetwork()
        val commands = Channel<JobCommand>(Channel.UNLIMITED)
        val jobs = 5_000
        val run = launch(Dispatchers.Default) { net.run(commands) }
        launch(Dispatchers.Default) {
            for (i in 0 until jobs) {
                val id = "j$i"
                net.assert(FactId("job-board", id), fields(id, "submitted", 1), ContentId.of("v1-$id".encodeToByteArray()), board)
            }
        }
        val started = mutableListOf<String>()
        val mover = launch(Dispatchers.Default) {
            for (command in commands) {
                val id = (command as JobCommand.Start).jobId.value
                synchronized(started) { started += id }
                net.modify(FactId("job-board", id), fields(id, "active", 2), ContentId.of("v2-$id".encodeToByteArray()))
                if (synchronized(started) { started.size } == jobs) commands.close()
            }
        }
        mover.join()
        net.close()
        run.join()
        assertEquals(jobs, started.size, "commands")
        assertEquals(jobs, started.toSet().size, "jobs started, each once")
    }
}
