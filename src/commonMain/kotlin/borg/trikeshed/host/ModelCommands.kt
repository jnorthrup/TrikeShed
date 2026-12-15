package borg.trikeshed.host

import borg.trikeshed.lib.toSeries
import borg.trikeshed.modelmux.ModelResponse
import borg.trikeshed.modelmux.Prompt
import borg.trikeshed.modelmux.PromptMessage

/**
 * The model commands over a [ModelLane]: `model <text>` asks the lane and prints the answer.
 * [ask] is the binding's call - commonMain has no blocking model call - so a binding runs the
 * suspend [ModelLane.complete] on its dispatcher and passes the result in. With a [gate], a
 * call the legion refuses never reaches the lane; metering the receipt stays the binding's.
 */
fun Host.installModelCommands(
    lane: ModelLane,
    gate: QuotaGate? = null,
    ask: (ModelLane, Prompt) -> ModelResponse,
) {
    commands.register(
        Command("model", description = "ask the model") { args ->
            val admission = gate?.admit()
            if (args.isBlank()) {
                CommandResult(2, err = "model: what should I ask?\n")
            } else if (admission is QuotaGate.Admission.Refused) {
                CommandResult(1, err = "model: ${admission.why}\n")
            } else {
                val response = ask(lane, Prompt(listOf(PromptMessage.User(args)).toSeries(), "default"))
                CommandResult(0, response.content)
            }
        },
    )
}
