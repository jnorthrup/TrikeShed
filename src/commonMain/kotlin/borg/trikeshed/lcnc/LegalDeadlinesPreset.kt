package borg.trikeshed.lcnc

import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import borg.trikeshed.parse.jsonOf

/** The papers of a cause, asked what steps they date, what the rules leave time for and what came late. */
object LegalDeadlinesPreset {
    const val NAME = "preset-legal-deadlines"
    val info = LcncPresetInfo(NAME, "Work out the deadlines in a cause",
        "Reads the dated steps in the papers of one cause and counts the time the Tennessee rules of procedure allow from them.",
        "Retained English inspection CIDs of the papers and an explicit source mode; the parsers and the law run locally.",
        "The steps with their days, the last day left for each further step, and the steps that came late, each proved down to its sentences and the rule.",
        "Set receipts, mode and cause, then Run. A last day is the rule's own: an order may have moved it, and a paper left out is not known.")

    /** What is asked of the cause, by the node that asks it; `x` is who, `y` whom the rule allows. */
    val questions: Map<String, String> = _m[
        "steps" j "(exists (a x d) (step a x %s d))",
        "deadlines" j "(exists (a y t) (deadline a y %s t))",
        "late" j "(exists (a x d) (late a x %s d))",
    ]

    fun build(receiptCids: List<String> = emptyList(), mode: String = "snapshot", cause: String = "cause"): LcncProgram {
        receiptCids.forEach { ContentId(it) }
        require(mode in _s["current", "snapshot"]) { "Choose explicit current or snapshot source mode" }
        require(Regex("[A-Za-z][A-Za-z0-9-]*").matches(cause)) { "Name the cause in letters, digits and hyphens" }
        val asked = questions.entries.withIndex().toList()
        return LcncProgram(NAME, (_l[
            LcncNode("instructions", "note", _m["text" j
                "Choose the retained inspections of one cause's papers, then Run. Only what the papers state with a full date is a step; each answer carries its proof. A last day is counted as Rule 6.01 or App. 21(a) counts, and knows no enlargement (Rule 6.02), no service by mail (6.05) and no paper that is not here. Unreviewed: check the sentence and the rule before relying on a day. The questions name the cause; a different cause name needs the same name in them."],
                x = 40.0, y = 20.0, width = 700.0, height = 190.0),
            LcncNode("receipts", "json.value", _m["value" j jsonOf(receiptCids)], x = 40.0, y = 250.0),
            LcncNode("mode", "text.value", _m["value" j mode], x = 40.0, y = 440.0),
            LcncNode("cause", "text.value", _m["value" j cause], x = 40.0, y = 630.0),
        ] + asked.flatMap { (i, question) -> _l[
            LcncNode(question.key, LegalTiersContract.TYPE, _m["question" j question.value.replace("%s", cause)], x = 420.0, y = 250.0 + i * 230),
            LcncNode("${question.key}-shown", "display", x = 800.0, y = 250.0 + i * 230),
            LcncNode("${question.key}-out", LcncContracts.SCOPE_OUT, _m["name" j question.key, "kind" j "json"], x = 1160.0, y = 250.0 + i * 230),
        ] }).toSeries(), asked.flatMap { (_, question) -> _l[
            LcncWire("receipts", "value", question.key, "receiptCids?"), LcncWire("mode", "value", question.key, "mode?"), LcncWire("cause", "value", question.key, "cause?"),
            LcncWire(question.key, "answers", "${question.key}-shown", "x"), LcncWire(question.key, "answers", "${question.key}-out", "value"),
        ] }.toSeries(), view = LcncView(x = 20.0, y = 20.0, zoom = 0.65), seq = 14)
    }
}
