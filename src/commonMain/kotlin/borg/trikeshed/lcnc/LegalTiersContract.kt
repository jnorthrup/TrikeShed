package borg.trikeshed.lcnc

import borg.trikeshed.lib.*

object LegalTiersContract {
    const val TYPE = "document.english.tiers"
    fun contract() = LcncPortContract(TYPE, "Apply the seven legal tiers to the record of a cause, or ask the tiers a question", _l["receiptCids?", "mode?", "cause?", "question?"],
        _l["clauses", "beliefs", "answers", "source", "readers", "unresolved"],
        inputKinds = _m["receiptCids" j "json", "mode" j "text", "cause" j "text", "question" j "text"],
        outputKinds = _m["clauses" j "json", "beliefs" j "json", "answers" j "json", "source" j "json", "readers" j "json", "unresolved" j "json"],
        params = _m["receiptCids" j LcncPortContract.LcncParamSpec(ta = true, ph = "JSON array of up to 32 retained English inspection CIDs, the papers of one cause; blank asks the corpus itself"),
            "mode" j LcncPortContract.LcncParamSpec(opts = _l["snapshot", "current"], ph = "Explicit historical snapshot or checked current source"),
            "cause" j LcncPortContract.LcncParamSpec(v = "cause", ph = "The name the record's cause goes by in the conclusions"),
            "question" j LcncPortContract.LcncParamSpec(ta = true, ph = "One CLIF or CGIF sentence; every binding under which it holds is answered with its proof")])
}
