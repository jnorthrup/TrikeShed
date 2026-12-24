package borg.trikeshed.lcnc

import borg.trikeshed.lib.*

object LegalTiersContract {
    const val TYPE = "document.english.tiers"
    fun contract() = LcncPortContract(TYPE, "Apply the seven legal tiers to a retained English inspection, or ask the tiers a question", _l["inspectionCid?", "question?"],
        _l["clauses", "beliefs", "answers", "source", "readers", "unresolved"],
        inputKinds = _m["inspectionCid" j "id", "question" j "text"],
        outputKinds = _m["clauses" j "json", "beliefs" j "json", "answers" j "json", "source" j "json", "readers" j "json", "unresolved" j "json"],
        params = _m["inspectionCid" j LcncPortContract.LcncParamSpec(ph = "Retained English inspection CID; blank asks the corpus itself"),
            "mode" j LcncPortContract.LcncParamSpec(opts = _l["snapshot", "current"], ph = "Explicit historical snapshot or checked current source"),
            "cause" j LcncPortContract.LcncParamSpec(v = "cause", ph = "The name the record's cause goes by in the conclusions"),
            "question" j LcncPortContract.LcncParamSpec(ta = true, ph = "One CLIF or CGIF sentence; every binding under which it holds is answered with its proof")])
}
