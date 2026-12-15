package borg.trikeshed.host

import borg.trikeshed.lib.Series
import borg.trikeshed.lib.size
import borg.trikeshed.lib.toSeries
import borg.trikeshed.modelmux.ModelResponse
import borg.trikeshed.modelmux.ModelUsage
import borg.trikeshed.modelmux.ModelWorker
import borg.trikeshed.modelmux.Prompt
import borg.trikeshed.modelmux.ProviderDescriptor

/**
 * The host's model seam: TrikeShed's [ModelWorker], named for its place in the host. The host
 * holds one lane and never reaches a provider itself, so a ModelMux-backed worker, a registry
 * worker or a mock all fit behind it.
 */
class ModelLane(val worker: ModelWorker) {
    suspend fun complete(prompt: Prompt): ModelResponse = worker.invoke(prompt)

    suspend fun providers(): Series<ProviderDescriptor> = worker.providers()
}

/**
 * A worker that answers from a function: what a host starts with, and what a test uses. [id] is
 * the provider it reports, so a receipt names who answered. Its usage counts are not tokens: the
 * prompt's message count and the answer's length.
 */
class AnswerWorker(
    private val id: String,
    private val answer: (Prompt) -> String,
) : ModelWorker {
    override suspend fun invoke(prompt: Prompt): ModelResponse {
        val text = answer(prompt)
        return ModelResponse(
            content = text,
            usage = ModelUsage(promptTokens = prompt.messages.size, completionTokens = text.length),
            providerId = id,
        )
    }

    override suspend fun providers(): Series<ProviderDescriptor> =
        listOf(ProviderDescriptor(id, id, costPer1kTokens = 0.0, averageLatencyMs = 0L)).toSeries()
}
