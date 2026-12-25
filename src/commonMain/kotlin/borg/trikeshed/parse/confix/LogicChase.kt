package borg.trikeshed.parse.confix

import borg.trikeshed.collections.IntColumn
import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*
import borg.trikeshed.parse.confix.LogicTerms.Companion.UNBOUND

/** The facts of one relation, stated or denied: their ordinals, and by each argument place the ordinals that hold each term there. */
class LogicRelation {
    val rows: IntColumn = IntColumn(8)
    val places: SeriesBuffer<HashMap<TermCode, IntColumn>> = SeriesBuffer(4)
}

/**
 * [given] implies [head], as the sentence [axiom] of the authority [source] says. A [closed] rule reads `not` as absence
 * from the facts; an open one only as a denial the facts hold, so what no fact settles never fires it.
 */
class LogicRule(val ordinal: Int, val source: TermCode, val axiom: TermCode, val given: TermCode, val head: TermCode, val closed: Boolean)

/** One derivation: the rule, and the facts it met in the order it met them. A denial among them that is no fact is an absence. */
class LogicStep(val rule: LogicRule, val premises: IntArray)

/** One binding under which a question holds: what each variable took, and the facts met. */
class LogicAnswer(val bound: IntArray, val premises: IntArray)

/**
 * The chase over logic sentences: ground atoms and their denials are facts, an implication (or either way of an `iff`) is a
 * rule for each atom it concludes, and every rule fires on every binding until no fact is new. Each fact keeps every
 * derivation of it, so a conclusion's proof is read from [steps] down to the sentences told. An implication that concludes
 * no atom (an `exists`, an `or`, a comparison) concludes nothing here: it is one of the [checks] the facts are held to.
 *
 * What an open sentence says of everyone, that no one is to steal, is read of those the facts say it of: whoever stole, and
 * whoever did not. And `(p)` says, as in IKL, that the proposition `p` holds.
 */
class LogicChase(val terms: LogicTerms = LogicTerms()) {
    /** Terms by ordinal, in the order they were told or derived. */
    val facts: IntColumn = IntColumn()
    val ordinals: HashMap<TermCode, Int> = HashMap()
    /** The authorities that state each fact told; one that is only derived has none. */
    val sources: HashMap<TermCode, IntColumn> = HashMap()
    val relations: HashMap<Int, LogicRelation> = HashMap()
    val rules: SeriesBuffer<LogicRule> = SeriesBuffer()
    val checks: SeriesBuffer<LogicRule> = SeriesBuffer()
    /** What is neither: an atom said of everything, a predicate that is a variable, a conclusion with a variable its premises leave free. */
    val unread: IntColumn = IntColumn()
    val steps: HashMap<TermCode, SeriesBuffer<LogicStep>> = HashMap()
    /** The rule and the premises of every derivation in [steps]. */
    val taken: HashSet<List<Int>> = HashSet()
    val less: TermCode = terms.name("<")
    /** The relations of every [matter] read, stated: what `(p)` may come to. */
    val matters: HashSet<Int> = HashSet()

    fun holds(fact: TermCode): Boolean = fact in ordinals

    /** The relation an atom states: its predicate's code, or `-1 -` that code where the atom is denied. */
    fun relation(atom: TermCode): Int = terms.elements(atom).let { e ->
        if (e != null && e[0] == terms.not) -1 - terms.head(e[1]) else terms.head(atom)
    }

    /** The atom's list, its predicate at 0; a denied atom's own; null for a proposition named by one word. */
    fun atom(term: TermCode): IntArray? = terms.elements(term).let { e -> if (e != null && e[0] == terms.not) terms.elements(e[1]) else e }

    /** Whether [term] is an atom or a denied one: a predicate at its head, not a logical word and not a variable. */
    fun atomic(term: TermCode): Boolean {
        if (term < 0) return false
        val e = terms.elements(term) ?: return true
        return when (e[0]) {
            terms.not -> terms.head(e[1]) != terms.not && atomic(e[1])
            terms.and, terms.or, terms.`if`, terms.iff, terms.forall, terms.exists, terms.equal, terms.that, less -> false
            else -> e[0] >= 0
        }
    }

    /** Whether [term] is `(p)`: that the proposition the variable p stands for holds. */
    fun proposes(term: TermCode): Boolean = terms.elements(term).let { it != null && it.size == 1 && it[0] < 0 }

    /** What [sentence] says is owed, forbidden or allowed, where it says so of an atom: `(steal x y)` of `(embargo x God (that (steal x y)))`. */
    fun matter(sentence: TermCode): TermCode? = atom(sentence)?.toList()?.firstNotNullOfOrNull { part ->
        terms.elements(part)?.takeIf { it[0] == terms.that && atomic(it[1]) }?.let { if (terms.head(it[1]) == terms.not) terms.elements(it[1])!![1] else it[1] }
    }

    /** File [fact]; false when it is held already. */
    fun tell(fact: TermCode): Boolean {
        if (fact in ordinals) return false
        require(atomic(fact) && terms.ground(fact)) { "not a ground atom: ${terms.text(fact)}" }
        val ordinal = facts.n
        facts.add(fact); ordinals[fact] = ordinal
        val relation = relations.getOrPut(relation(fact)) { LogicRelation() }
        relation.rows.add(ordinal)
        atom(fact)?.let { e ->
            for (i in 1 until e.size) {
                if (relation.places.size < i) relation.places += HashMap()
                relation.places[i - 1].getOrPut(e[i]) { IntColumn(4) }.add(ordinal)
            }
        }
        return true
    }

    /** The variables a search over [given] binds whichever way it holds; an absence binds none. */
    fun binds(given: TermCode, closed: Boolean): Set<Int> {
        val e = terms.elements(given)
        return when {
            atomic(given) -> if (closed && e?.get(0) == terms.not) emptySet() else terms.free(given).toSet()
            e == null -> emptySet()
            e[0] == terms.and -> (1 until e.size).flatMapTo(HashSet()) { binds(e[it], closed) }
            e[0] == terms.or -> (1 until e.size).map { binds(e[it], closed) }.reduce { x, y -> x intersect y }
            e[0] == terms.exists -> binds(e[2], closed)
            e[0] == terms.equal && (terms.ground(e[1]) || terms.ground(e[2])) -> terms.free(given).toSet()
            else -> emptySet()
        }
    }

    /** The relations [formula] reads, each with whether it is read as absent. */
    fun reads(formula: TermCode, closed: Boolean, absent: Boolean = false): Set<Join<Int, Boolean>> {
        val e = terms.elements(formula)
        return when {
            atomic(formula) && !(closed && e?.get(0) == terms.not) -> _s[relation(formula) j absent]
            proposes(formula) -> matters.mapTo(HashSet()) { it j absent }
            !closed && e?.get(0) == terms.not && proposes(e[1]) -> matters.mapTo(HashSet()) { (-1 - it) j absent }
            e == null || e[0] == terms.equal || e[0] == less -> emptySet()
            else -> (1 until e.size).filter { e[it] >= 0 && !(it == 1 && (e[0] == terms.forall || e[0] == terms.exists)) }
                .flatMapTo(HashSet()) { reads(e[it], closed, absent || e[0] != terms.and && e[0] != terms.or && e[0] != terms.exists) }
        }
    }

    /** Whether every atom of [formula] has a predicate that is a name, or [proposes]. */
    fun firstOrder(formula: TermCode): Boolean {
        val e = terms.elements(formula) ?: return formula >= 0
        return when (e[0]) {
            terms.equal, less -> true
            terms.forall, terms.exists -> firstOrder(e[2])
            terms.and, terms.or, terms.not, terms.`if`, terms.iff -> (1 until e.size).all { firstOrder(e[it]) }
            else -> atomic(formula) || proposes(formula)
        }
    }

    /** What [sentence] says, filed under the authority [source]: its facts told, its implications rules or checks. */
    fun read(sentence: TermCode, source: TermCode = sentence, closed: Boolean = true, given: IntArray = LogicTerms.NONE, axiom: TermCode = sentence) {
        val e = terms.elements(sentence)
        when (e?.get(0)) {
            terms.forall -> read(e[2], source, closed, given, axiom)
            terms.and -> for (i in 1 until e.size) read(e[i], source, closed, given, axiom)
            terms.`if` -> read(e[2], source, closed, given + e[1], axiom)
            terms.iff -> { read(e[2], source, closed, given + e[1], axiom); read(e[1], source, closed, given + e[2], axiom) }
            else -> {
                val body = if (given.size == 1) given[0] else terms.list(_a[terms.and] + given)
                val matter = if (atomic(sentence)) matter(sentence) else null
                if (matter != null) matters += relation(matter)
                fun bindsAll(more: IntArray = LogicTerms.NONE): Boolean = (binds(body, closed) + more.toSet()).containsAll(terms.free(sentence).toList())
                when {
                    given.isEmpty() && atomic(sentence) && terms.ground(sentence) -> { tell(sentence); sources.getOrPut(sentence) { IntColumn(1) }.add(source) }
                    !closed && matter != null && firstOrder(body) && !bindsAll() && bindsAll(terms.free(matter)) ->
                        read(sentence, source, closed, given + terms.list(_a[terms.or, matter, terms.list(_a[terms.not, matter])]), axiom)
                    given.isEmpty() || !firstOrder(body) || !firstOrder(sentence) -> unread.add(axiom)
                    !atomic(sentence) -> checks += LogicRule(checks.size, source, axiom, body, sentence, closed)
                    bindsAll() -> rules += LogicRule(rules.size, source, axiom, body, sentence, closed)
                    else -> unread.add(axiom)
                }
            }
        }
    }

    /** The rules in firing order: one that reads a relation as absent waits for every rule that concludes it. */
    fun levels(): List<List<LogicRule>> {
        val level = HashMap<Int, Int>()
        val reads = Array(rules.size) { reads(rules[it].given, rules[it].closed) }
        var round = 0
        do {
            var moved = false
            require(round++ <= rules.size) { "a relation is concluded from its own absence" }
            for (rule in rules.view) {
                val at = reads[rule.ordinal].maxOfOrNull { (r, absent) -> (level[r] ?: 0) + if (absent) 1 else 0 } ?: 0
                val head = relation(rule.head)
                if (at > (level[head] ?: 0)) { level[head] = at; moved = true }
            }
        } while (moved)
        return rules.view.groupBy { level[relation(it.head)] ?: 0 }.entries.sortedBy { it.key }.map { it.value }
    }

    /** Fire every rule on every binding until no fact is new; [limit] bounds the facts a chase may come to hold. */
    fun run(limit: Int = 1 shl 20): LogicChase {
        for (level in levels()) do {
            val before = facts.n
            for (rule in level) {
                val search = LogicSearch(this, maxOf(terms.width(rule.given), terms.width(rule.head)), rule.closed)
                val met = SeriesBuffer<Join<TermCode, IntArray>>()
                search.one(rule.given) { met += terms.instance(rule.head, search.bound) j search.used.toIntArray(); false }
                // The order premises are met in follows what was cheapest that round; the derivation is the same one.
                for ((head, premises) in met.view) if (taken.add(_l[rule.ordinal] + premises.sorted())) {
                    steps.getOrPut(head) { SeriesBuffer(2) } += LogicStep(rule, premises)
                    if (tell(head)) require(facts.n <= limit) { "the chase passed $limit facts" }
                }
            }
        } while (facts.n != before)
        return this
    }

    /** Every way a check's given holds of the facts and what it concludes does not. */
    fun unmet(): Series<LogicStep> {
        val out = SeriesBuffer<LogicStep>()
        for (check in checks.view) {
            val search = LogicSearch(this, maxOf(terms.width(check.given), terms.width(check.head)), check.closed)
            search.one(check.given) { if (!search.holds(check.head)) out += LogicStep(check, search.used.toIntArray()); false }
        }
        return out.drain()
    }

    /** The facts of [relation] that hold [term] at argument [place], counted from 1. */
    fun facts(relation: TermCode, place: Int, term: TermCode): Series<TermCode> {
        val at = relations[relation]?.places?.takeIf { it.size >= place }?.get(place - 1)?.get(term) ?: return emptySeriesOf()
        val held = facts
        return at.series α { held[it] }
    }

    /** [term] and every fact its derivations rest on, each once, nearest first. */
    fun support(term: TermCode): Series<TermCode> {
        val out = LinkedHashSet<TermCode>()
        var level: Collection<TermCode> = _l[term]
        while (level.isNotEmpty()) level = level.filter { out.add(it) }
            .flatMap { fact -> steps[fact]?.view?.flatMap { it.premises.toList() } ?: emptyList() }
        return out.toList().toSeries()
    }

    /**
     * [term] and every fact its derivations rest on, nearest first, each a row under its content id: the authorities that state
     * it, and each rule that concludes it from which premises. What a closed rule met as absent is a row that says so.
     */
    fun proof(term: TermCode): Series<Map<String, Any?>> = support(term).let { facts ->
        facts.size j { i: Int ->
            val fact = facts[i]
            _m["cid" j terms.cid(fact).value, "fact" j terms.text(fact), "absent" j !holds(fact),
                "statedBy" j (sources[fact]?.toIntArray()?.map(terms::lexical) ?: emptyList()),
                "from" j (steps[fact]?.view?.map { step ->
                    _m["authority" j terms.lexical(step.rule.source), "axiom" j terms.text(step.rule.axiom),
                        "premises" j step.premises.map { terms.cid(it).value }]
                } ?: emptyList())]
        }
    }

    /** Every binding under which [question] holds of the facts; [most] bounds the facts the search may walk. */
    fun ask(question: TermCode, closed: Boolean = true, most: Int = Int.MAX_VALUE): Series<LogicAnswer> {
        require(firstOrder(question)) { "a predicate is a variable: ${terms.text(question)}" }
        val out = SeriesBuffer<LogicAnswer>()
        val search = LogicSearch(this, terms.width(question), closed, most)
        search.one(question) { out += LogicAnswer(search.bound.copyOf(), search.used.toIntArray()); false }
        return out.drain()
    }
}

/** One search over a chase's facts, of which it walks at most [most]: the bindings so far, the trail that undoes them, and the facts met. */
class LogicSearch(val chase: LogicChase, width: Int, val closed: Boolean, val most: Int = Int.MAX_VALUE) {
    val terms: LogicTerms = chase.terms
    val bound: IntArray = IntArray(width) { UNBOUND }
    val trail: IntColumn = IntColumn(8)
    val used: IntColumn = IntColumn(8)
    var walked: Int = 0

    fun undo(mark: Int) { while (trail.n > mark) bound[trail[--trail.n]] = UNBOUND }

    /** Bind [pattern]'s variables so it is [term]; the caller undoes a match that fails part way. */
    fun match(pattern: TermCode, term: TermCode): Boolean {
        if (pattern < 0) {
            val v = -1 - pattern
            if (bound[v] != UNBOUND) return bound[v] == term
            bound[v] = term; trail.add(v)
            return true
        }
        if (pattern == term) return true
        if (terms.ground(pattern)) return false
        val p = terms.elements(pattern)!!
        val t = terms.elements(term) ?: return false
        return p.size == t.size && p.indices.all { match(p[it], t[it]) }
    }

    /** Whether a variable of [term] is still to be bound. */
    fun open(term: TermCode): Boolean = terms.free(term).any { bound[it] == UNBOUND }

    /** The ordinals that can meet [atom] as bound: the shortest list its settled arguments leave, null when there is none. */
    fun candidates(atom: TermCode): IntColumn? {
        val relation = chase.relations[chase.relation(atom)] ?: return null
        var least = relation.rows
        val e = chase.atom(atom) ?: return least
        if (e.size - 1 > relation.places.size) return null
        for (i in 1 until e.size) if (!open(e[i])) {
            val at = relation.places[i - 1][terms.instance(e[i], bound)] ?: return null
            if (at.n < least.n) least = at
        }
        return least
    }

    /** The facts meeting [goal] next would walk. What reads an unbound variable without binding it waits for the goals that do. */
    fun cost(goal: TermCode): Int = when {
        chase.atomic(goal) && !(closed && terms.head(goal) == terms.not) -> candidates(goal)?.n ?: 0
        terms.head(goal) == terms.and || terms.head(goal) == terms.exists || !open(goal) -> 0
        terms.head(goal) == terms.not -> Int.MAX_VALUE - 1
        else -> Int.MAX_VALUE - 2
    }

    /** Every way [goals] hold together, the cheapest met first; stops when [then] says so. */
    fun all(goals: IntArray, then: () -> Boolean): Boolean {
        if (goals.isEmpty()) return then()
        var pick = 0
        var least = Int.MAX_VALUE
        for (i in goals.indices) { val c = cost(goals[i]); if (c < least) { least = c; pick = i } }
        return one(goals[pick]) { all(IntArray(goals.size - 1) { goals[if (it < pick) it else it + 1] }, then) }
    }

    fun not(term: TermCode): TermCode = if (terms.head(term) == terms.not) terms.elements(term)!![1] else terms.list(_a[terms.not, term])

    /** What `(p)` says as bound, or `(not (p))` denies: the atom p proposes. Null while p stands for none. */
    fun proposed(term: TermCode): TermCode? = terms.elements(bound[-1 - terms.elements(term)!![0]].takeIf { it != UNBOUND } ?: return null)
        ?.takeIf { it[0] == terms.that && chase.atomic(it[1]) && terms.ground(it[1]) }?.get(1)

    /** Every way [goal] holds; stops when [then] says so. */
    fun one(goal: TermCode, then: () -> Boolean): Boolean {
        val e = terms.elements(goal) ?: return meet(goal, then)
        if (chase.proposes(goal)) return one(proposed(goal) ?: return false, then)
        if (e[0] == terms.not && chase.proposes(e[1])) return one(not(proposed(e[1]) ?: return false), then)
        return when (e[0]) {
            terms.and -> all(e.copyOfRange(1, e.size), then)
            terms.exists -> one(e[2], then)
            terms.or -> (1 until e.size).any { one(e[it], then) }
            terms.`if` -> one(not(e[1]), then) || one(e[2], then)
            terms.iff -> all(_a[e[1], e[2]], then) || all(_a[not(e[1]), not(e[2])], then)
            terms.forall -> one(terms.list(_a[terms.not, terms.list(_a[terms.exists, e[1], not(e[2])])]), then)
            terms.equal -> { val mark = trail.n; (equal(e[1], e[2]) && then()).also { if (!it) undo(mark) } }
            chase.less -> terms.less(terms.instance(e[1], bound), terms.instance(e[2], bound)) && then()
            terms.not -> if (closed) !holds(e[1]) && used(goal, then) else denied(goal, e[1], then)
            else -> meet(goal, then)
        }
    }

    /** Every way the facts deny [term], where [goal] is its denial: an atom's denial is a fact, a connective's is its parts'. */
    fun denied(goal: TermCode, term: TermCode, then: () -> Boolean): Boolean {
        val e = terms.elements(term)
        return when {
            chase.atomic(term) -> meet(goal, then)
            e == null -> false
            e[0] == terms.and -> (1 until e.size).any { one(not(e[it]), then) }
            e[0] == terms.or -> all(IntArray(e.size - 1) { not(e[it + 1]) }, then)
            e[0] == terms.`if` -> all(_a[e[1], not(e[2])], then)
            else -> false
        }
    }

    fun equal(x: TermCode, y: TermCode): Boolean =
        if (!open(x)) match(y, terms.instance(x, bound)) else !open(y) && match(x, terms.instance(y, bound))

    /** [goal] as it is bound, met by [then]. */
    fun used(goal: TermCode, then: () -> Boolean): Boolean {
        used.add(terms.instance(goal, bound))
        return then().also { used.n-- }
    }

    /** Every fact that is [atom]; one told while the search runs is not met by it. */
    fun meet(atom: TermCode, then: () -> Boolean): Boolean {
        val at = candidates(atom) ?: return false
        for (k in 0 until at.n) {
            require(walked++ < most) { "the search walks more than $most facts" }
            val fact = chase.facts[at[k]]
            val mark = trail.n
            if (match(atom, fact) && used(fact, then)) return true
            undo(mark)
        }
        return false
    }

    /** Whether [formula] holds some way as bound; the search is left as it was. */
    fun holds(formula: TermCode): Boolean {
        val mark = trail.n
        val kept = used.n
        return one(formula) { true }.also { undo(mark); used.n = kept }
    }
}
