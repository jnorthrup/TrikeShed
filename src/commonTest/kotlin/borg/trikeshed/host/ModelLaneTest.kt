package borg.trikeshed.host

import borg.trikeshed.lib.view
import borg.trikeshed.lib.toSeries
import borg.trikeshed.modelmux.ModelUsage
import borg.trikeshed.modelmux.Prompt
import borg.trikeshed.modelmux.PromptMessage
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ModelLaneTest {
    @Test
    fun aLaneAnswersAndNamesItsProvider() {
        runTest {
            val lane = ModelLane(AnswerWorker("mock") { p -> p.messages.view.joinToString(" ") { it.content } })
            val reply = lane.complete(Prompt(listOf(PromptMessage.User("hi")).toSeries(), modelId = "m"))
            assertEquals("hi", reply.content)
            assertEquals("mock", reply.providerId)
            assertEquals(ModelUsage(promptTokens = 1, completionTokens = 2), reply.usage)
        }
    }

    @Test
    fun aLaneListsItsProviders() {
        runTest {
            val lane = ModelLane(AnswerWorker("mock") { "x" })
            assertEquals(listOf("mock"), lane.providers().view.map { it.id })
        }
    }
}
