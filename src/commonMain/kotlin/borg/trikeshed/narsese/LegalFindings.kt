package borg.trikeshed.narsese

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.collections.bits.RoaringSeries
import borg.trikeshed.lib.*
import borg.trikeshed.parse.confix.LogicChase
import borg.trikeshed.parse.confix.LogicStep
import borg.trikeshed.parse.confix.TermCode

/** What a document's clauses come to under one doctrine: the [conclusion] its rule draws, by one [step], from the clauses at [basis] and no fewer. */
class LegalFinding(val conclusion: TermCode, val doctrine: Doctrine, val step: LogicStep, val basis: RoaringSeries, val evidence: EvidenceCoord) {
    val truth: TruthCoord get() = Nal.truthOf(evidence)
}

/**
 * One statement and the [findings] for it and against it. Where they conflict the highest tier decides, as it does between the
 * corpus's own families, and only its side counts; at one tier both sides count and the statement is not [settled]. The
 * [evidence] is NARS's: the surest finding, and each further one revised into it that shares no doctrine and no sentence with
 * what is counted already, so one sentence is never two observations, whatever doctrines and parsers read it.
 */
class LegalBelief(val statement: TermCode, val findings: Series<LegalFinding>, val evidence: EvidenceCoord, val settled: Boolean) {
    val truth: TruthCoord get() = Nal.truthOf(evidence)
}

/**
 * The law of [tiers] applied to what [clauses] state of [cause]. [law] holds every fact and every derivation of it, from the
 * clauses' own atoms up; [findings] are the conclusions the doctrines draw, and [beliefs] what those come to.
 */
class LegalFindings(val tiers: LegalTiers, val clauses: Series<StatedClause>, cause: String) {
    val law: LogicChase = tiers.law()

    init {
        val terms = law.terms
        law.tell(terms.list(_a[terms.name("Cause"), terms.name(cause)]))
        for (clause in clauses.view) {
            for (atom in clause.atoms.view) law.read(atom, terms.name(clause.name))
            for (kind in clause.kinds.view) law.tell(kind)
        }
        LegalPeriods(law).tell(clauses.view.flatMap { it.atoms.view.flatMap { atom -> terms.elements(atom)!!.filter { terms.date(it) != null } } }.toSet())
        law.run()
    }

    /**
     * The clauses each fact rests on, by ordinal: every least set of them that is enough for some derivation of it, the
     * smallest [BASES] kept. A fact that is law and no document's, like a tier's own `(partOf ...)`, rests on the empty set.
     */
    val bases: HashMap<TermCode, List<RoaringSeries>> by lazy { HashMap<TermCode, List<RoaringSeries>>().also { bases ->
        val ordinals = HashMap<TermCode, Int>()
        for ((i, clause) in clauses.view.withIndex()) ordinals[law.terms.name(clause.name)] = i
        for (i in 0 until law.facts.n) {
            val told = law.sources[law.facts[i]]?.toIntArray()?.map { s -> ordinals[s]?.let { RoaringSeries.singleton(it) } ?: RoaringSeries.EMPTY }
            bases[law.facts[i]] = least(told ?: if (law.facts[i] in law.steps) emptyList() else _l[RoaringSeries.EMPTY])
        }
        do {
            var moved = false
            for (i in 0 until law.facts.n) {
                val fact = law.facts[i]
                val held = bases.getValue(fact)
                val met = least(held + (law.steps[fact]?.view?.flatMap { together(it, bases) } ?: continue))
                if (met != held) { bases[fact] = met; moved = true }
            }
        } while (moved)
    } }

    /** What [step] rests on: one basis of each fact it met, taken together every way. What it met as absent no clause states. */
    fun together(step: LogicStep, bases: Map<TermCode, List<RoaringSeries>>): List<RoaringSeries> =
        step.premises.fold(_l[RoaringSeries.EMPTY]) { all, premise -> least(all.flatMap { x -> (bases[premise] ?: _l[RoaringSeries.EMPTY]).map { x or it } }) }

    /** The sets that hold no other of [sets], smallest first. */
    fun least(sets: List<RoaringSeries>): List<RoaringSeries> {
        val out = ArrayList<RoaringSeries>()
        for (x in sets.sortedBy { it.cardinality }) if (out.none { it.andNot(x).isEmpty() }) out.add(x)
        return out.take(BASES)
    }

    /**
     * One finding for each doctrine, conclusion and basis. A clause is one input judgment however many of its atoms a rule
     * met, so a conclusion from `n` clauses is deduced from the doctrine's truth and `n` such judgments together.
     */
    val findings: Series<LegalFinding> by lazy { law.terms.let { terms ->
        val doctrines = tiers.doctrines.view.associateBy { terms.name(it.id) }
        val out = SeriesBuffer<LegalFinding>()
        for (i in 0 until law.facts.n) for (step in law.steps[law.facts[i]]?.view ?: continue) {
            val doctrine = doctrines[step.rule.source] ?: continue
            for (basis in together(step, bases)) if (!basis.isEmpty()) {
                var confidence = 1f
                repeat(basis.cardinality) { confidence *= NarsToClif.INPUT_TRUTH.confidence }
                out += LegalFinding(law.facts[i], doctrine, step, basis, Nal.deduce(doctrine.truth, TruthCoord(1f, confidence)))
            }
        }
        out.drain()
    } }

    val beliefs: Series<LegalBelief> by lazy { law.terms.let { terms ->
        findings.view.groupBy { if (terms.head(it.conclusion) == terms.not) terms.elements(it.conclusion)!![1] else it.conclusion }.map { (statement, borne) ->
            val (affirmed, denied) = borne.partition { it.conclusion == statement }
            fun height(side: List<LegalFinding>): DoctrineTier = side.maxOfOrNull { it.doctrine.tier } ?: 0
            val above = height(affirmed) - height(denied)
            var evidence = EvidenceCoord(0, 0)
            val sentences = HashSet<ClauseSource>()
            val counted = HashSet<String>()
            for (f in (if (above > 0) affirmed else if (above < 0) denied else borne).sortedByDescending { it.truth.confidence })
                if (f.doctrine.id !in counted && f.basis.toIntArray().none { clauses[it].sentence in sentences }) {
                    counted.add(f.doctrine.id); f.basis.toIntArray().mapTo(sentences) { clauses[it].sentence }
                    evidence = revise(evidence, if (f.conclusion == statement) f.evidence else EvidenceCoord(f.evidence.negative, f.evidence.positive))
                }
            LegalBelief(statement, borne.toSeries(), evidence, above != 0)
        }.toSeries()
    } }

    /** A clause as a row: where it stands in which document, and who reads it so. */
    fun row(clause: StatedClause): Map<String, Any?> = _m["name" j clause.name, "denied" j clause.denied, "text" j clause.text, "begin" j clause.begin, "end" j clause.end,
        "quote" j clause.quote, "readers" j clause.readers.toList()]

    /** Every clause, and the beliefs with their findings and proofs, terms by content id. */
    fun report(): Map<String, Any?> = law.terms.let { terms ->
        _m["clauses" j clauses.view.map(::row),
            "beliefs" j beliefs.view.map { belief ->
                _m["statement" j terms.text(belief.statement), "statementCid" j terms.cid(belief.statement).value,
                    "frequency" j belief.truth.frequency, "confidence" j belief.truth.confidence, "settled" j belief.settled,
                    "findings" j belief.findings.view.map { f ->
                        _m["denies" j (f.conclusion != belief.statement), "doctrine" j f.doctrine.id, "tier" j f.doctrine.tier, "work" j f.doctrine.work,
                            "locator" j f.doctrine.locator, "gloss" j f.doctrine.gloss, "frequency" j f.truth.frequency, "confidence" j f.truth.confidence,
                            "clauses" j f.basis.toIntArray().map { clauses[it].name }, "premises" j f.step.premises.map { terms.cid(it).value }]
                    },
                    "proof" j belief.findings.view.map { it.conclusion }.distinct().flatMap { law.proof(it).view }.distinctBy { it["cid"] }]
            }]
    }

    companion object {
        /** The bases kept of one fact: a record that says a thing twenty ways is known by its shortest eight. */
        const val BASES = 8
    }
}
