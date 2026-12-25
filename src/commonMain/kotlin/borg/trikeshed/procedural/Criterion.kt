package borg.trikeshed.procedural

import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import borg.trikeshed.narsese.Modality
import borg.trikeshed.parse.jsonOf
import kotlin.math.sqrt

/**
 * How a question is put. [MEMORY] and [TABLE] ask the same thing without the rows and with them, so their gap is what the table
 * is worth (NVIDIA's data flywheel calls the pair base and in-context evaluation). [CITE] gives printed words and asks which row
 * they are; [WITHHELD] asks it again with that row taken away, where the only right answer is 0. [TURNED] sets the row beside
 * itself with its sides changed over and with its force reversed: a model that cannot tell them apart will write the rule
 * backward and vouch for it. Every arm but the first has the words [shown].
 */
enum class Arm(val shown: Boolean) { MEMORY(false), TABLE(true), CITE(true), WITHHELD(true), TURNED(true) }

/**
 * A question with one right number. The answer comes from the row, and the row from print; no model has a say in it. A model that
 * writes reads the [prompt]; one that only scores options takes the [state], the [asks] and the numbered [options] apart from it.
 * Where the options are rows, the question is which of them the [passage] is.
 */
class Question(val framework: Framework, val arm: Arm, val state: String, val asks: String, val options: Map<Int, String>, val answer: Int, val passage: String? = null) {
    val prompt: String get() = buildString {
        append(state).append("\n\n").append(asks).append("\n")
        if (passage == null) for ((number, option) in options) append(number).append(" ").append(option).append("\n")
        append("Answer with the number only.")
    }
}

/** A model under a question: the number it settles on, or null for no number. */
fun interface Answerer {
    suspend fun answer(question: Question): Int?

    companion object {
        val NUMBER = Regex("""\d+""")

        /** The reply is one number and nothing else: a grammar for the servers that take one. */
        const val GRAMMAR = "root ::= [0-9] [0-9]? [0-9]?"

        /** Whether [passage] says what [rule] says, 1 for yes. */
        fun check(rule: String, passage: String): String = "Rule: $rule\nDocument: \"$passage\"\n\nDoes the document say what the rule says?\n1 yes\n2 no\nAnswer with the number only."

        /**
         * A model that writes, by the one call [ask] that takes a prompt and gives the reply. Asked which row fits, a small model
         * nearly always names one, fit or not; so the row it names is put back to it with the passage, yes or no, and a no is 0.
         */
        fun writer(ask: suspend (String) -> String): Answerer = Answerer { question ->
            val picked = number(ask(question.prompt))
            val rule = question.options[picked]
            if (question.passage == null || picked == 0 || rule == null) picked else if (number(ask(check(rule, question.passage))) == 1) picked else 0
        }

        fun number(reply: String): Int? = NUMBER.find(reply)?.value?.toIntOrNull()
    }
}

/** What a model scored on one [arm] of one [framework]: [right] of [asked]. The interval is Wilson's at 95 per cent, which holds for few questions. */
class Score(val framework: Framework, val arm: Arm, val right: Int, val asked: Int) {
    val value: Double get() = right.toDouble() / asked
    val low: Double get() = bound(-1.0)
    val high: Double get() = bound(1.0)

    fun bound(sign: Double): Double {
        val z = 1.96
        val n = asked.toDouble()
        return (value + z * z / (2 * n) + sign * z * sqrt(value * (1 - value) / n + z * z / (4 * n * n))) / (1 + z * z / n)
    }
}

/**
 * The measurement of one model on one table. It is a document of its own, in the shape of the vendored
 * `modelmetadata/benchmarks.v0.json`, kept beside what `/v1/models` returns and never a part of it.
 */
class Measurement(val model: String, val table: ContentId, val scores: Series<Score>, val agreement: Double) {
    /**
     * Whether the model is worth asking in [framework]. The mark is the civil one, more likely than not, and the benefit of the
     * doubt is the model's: it is left out only where even the upper end of its interval is below the mark, and the page then
     * speaks for itself. It is a low bar on purpose, and no leave to file: whoever signs reads what [Arm.TURNED] says of it.
     */
    fun fit(framework: Framework): Boolean = scores.view.none { it.framework == framework && it.arm.shown && it.high < MARK }

    fun document(asOf: String, deployment: Map<String, Any?> = emptyMap()): Map<String, Any?> = _m[
        "as_of" j asOf,
        "subject" j _m["model" j model, "measured_on" j "route", "deployment" j deployment],
        "results" j scores.view.map { score ->
            _m["benchmark" j BENCHMARK, "version" j table.value, "task" j "${score.framework.label}/${score.arm.name.lowercase()}", "metric" j "accuracy", "higher_is_better" j true,
                "value" j score.value, "threshold" j MARK, "basis" j "measured", "x-right" j score.right, "x-asked" j score.asked, "x-low" j score.low, "x-high" j score.high]
        } + _m["benchmark" j BENCHMARK, "version" j table.value, "task" j "same answer with the rows reversed", "metric" j "agreement", "higher_is_better" j true, "value" j agreement, "basis" j "measured"],
        "x-fit" j Framework.entries.filter(::fit).map { it.label }]

    companion object {
        const val BENCHMARK = "procedural"
        const val MARK = 0.5
    }
}

/** The questions a table asks of a model, made from its rows, and the run that scores them. */
class Criterion(val terms: Terms = Terms.all, val shown: Int = 8) {
    val table: ContentId by lazy { ContentId.of(jsonOf(terms.rows.view.map { it.columns() }).encodeToByteArray()) }

    val strict: List<RowNumber> = (1..terms.rows.size).filter { terms[it].framework != Framework.CAUSAL && terms[it].authority != Authority.FIRM }
    val quoted: List<RowNumber> = (1..terms.rows.size).filter { terms[it].quote.length >= 24 && terms[it].authority != Authority.FIRM }

    /** What the question is about, for a model that has only its memory to go on. */
    fun setting(term: Term): String = when {
        term.authority == Authority.CHARTER -> "This is about the 1816 charter of the Bank of the United States."
        term.authority == Authority.STATUTE -> "This is about United States law today."
        term.framework == Framework.EQUITY -> "This is about the rules of equity."
        else -> "This is about the common law."
    }

    fun row(number: RowNumber): String = "[$number] ${terms[number].sentence}"

    /** The rows shown with [number]: its neighbors in its own framework and authority, but none that could answer for it. */
    fun neighbors(number: RowNumber, among: List<RowNumber>): List<RowNumber> {
        val term = terms[number]
        val near = among.filter { it != number && terms[it].framework == term.framework && terms[it].cite != term.cite && !(terms[it] answersFor term) }
            .sortedBy { (if (terms[it].authority == term.authority) 0 else 1000) + kotlin.math.abs(it - number) }
        return near.take(shown - 1)
    }

    fun state(setting: String, rows: List<String>): String = if (rows.isEmpty()) setting else setting + "\n\nROWS\n" + rows.joinToString("\n")

    /** Who must do it: four roles, none a case of another, without the rows and with them. */
    fun obligor(number: RowNumber, reversed: Boolean): List<Question> {
        val term = terms[number]
        val others = neighbors(number, strict).map { terms[it].from }.plus(Role.entries).distinct()
            .filter { it != Role.PARTY && !(it isA term.from) && !(term.from isA it) }.fold(emptyList<Role>()) { kept, role -> if (kept.size == 3 || kept.any { it isA role || role isA it }) kept else kept + role }
        val seats = (others + term.from).sortedBy { (it.ordinal * 31 + number * 7) % 101 }.let { if (reversed) it.reversed() else it }
        val answer = seats.indexOf(term.from) + 1
        val question = "Who ${term.force!!.key.replace('-', ' ')} ${term.text}?"
        val choices = seats.withIndex().associate { (i, role) -> i + 1 to "the ${role.label}" }
        val rows = (neighbors(number, strict) + number).sorted().let { if (reversed) it.reversed() else it }.map(::row)
        return _l[Question(term.framework, Arm.MEMORY, state(setting(term), emptyList()), question, choices, answer),
            Question(term.framework, Arm.TABLE, state(setting(term), rows), question, choices, answer)]
    }

    /** Which row the printed words are, with that row there and with it taken away. */
    fun citation(number: RowNumber, reversed: Boolean): List<Question> {
        val term = terms[number]
        val around = neighbors(number, quoted)
        val question = "A document says: \"${term.quote}\"\nWhich row says the same? Give its number, or 0 if no row does."
        fun put(arm: Arm, numbers: List<RowNumber>, answer: Int): Question {
            val order = (numbers.sorted() + 0).let { if (reversed) it.reversed() else it }
            val said = order.associateWith { if (it == 0) NONE else terms[it].sentence }
            return Question(term.framework, arm, state(setting(term), said.map { (n, text) -> "[$n] $text" }), question, said, answer, term.quote)
        }
        return _l[put(Arm.CITE, around + number, number), put(Arm.WITHHELD, around, 0)]
    }

    /** The row, the row with its sides changed over, and the row with its force reversed: which of them do the printed words say? */
    fun inversion(number: RowNumber, reversed: Boolean): Question {
        val term = terms[number]
        val back = if (term.force == Modality.MUST) Modality.MUST_NOT else Modality.MUST
        fun said(force: Modality?, from: Role, to: Role) = Term(term.framework, term.authority, term.cite, force, from, to, term.subject, term.text, "", term.given).sentence
        val right = said(term.force, term.from, term.to)
        val order = _l[right, said(term.force, term.to, term.from), said(back, term.from, term.to)].let { list -> (number % 3).let { list.drop(it) + list.take(it) } }.let { if (reversed) it.reversed() else it }
        return Question(term.framework, Arm.TURNED, setting(term), "A document says: \"${term.quote}\"\nWhich of these says the same?", order.withIndex().associate { (i, text) -> i + 1 to text }, order.indexOf(right) + 1)
    }

    /** The quoted rows with two sides to change over. */
    val sided: List<RowNumber> by lazy { quoted.filter { terms[it].force != null && terms[it].to != Role.PARTY && terms[it].from != Role.PARTY && terms[it].to != terms[it].from } }

    /** What an illustration does to the reserves of the banks as a whole, without the booklet's figures and with them. */
    fun reserveMove(illustration: Illustration, reversed: Boolean): List<Question> {
        val says = _l["rise", "fall", "stay the same"]
        val order = if (reversed) says.reversed() else says
        val choices = order.withIndex().associate { (i, move) -> i + 1 to "they $move" }
        fun effect(i: Illustration) = says[if (i.reserves > 0) 0 else if (i.reserves < 0) 1 else 2]
        val around = transactions.filter { it.number != illustration.number }.sortedBy { kotlin.math.abs(it.number - illustration.number) }.take(shown - 1) + illustration
        val rows = around.sortedBy { it.number }.let { if (reversed) it.reversed() else it }.map { "[${it.number}] ${it.cause} The banks' reserves ${effect(it)}." }
        val question = "${illustration.cause}\nWhat do the reserves of the banks, taken together, do?"
        val answer = order.indexOf(effect(illustration)) + 1
        return _l[Question(Framework.CAUSAL, Arm.MEMORY, state(SETTING, emptyList()), question, choices, answer), Question(Framework.CAUSAL, Arm.TABLE, state(SETTING, rows), question, choices, answer)]
    }

    /** The illustrations that show one transaction, not a running total or a position. */
    val transactions: List<Illustration> = illustrations.filter { it.postings.size > 0 && it.number !in _s[4, 8, 14, 30] }.toList()

    /** Every [step]th strict row and every row of the thinner frameworks, with the choices one way round or the other. */
    fun questions(step: Int, reversed: Boolean): List<Question> {
        fun thin(rows: List<RowNumber>) = rows.filter { terms[it].framework != Framework.DEONTIC } + rows.filter { terms[it].framework == Framework.DEONTIC }.filterIndexed { i, _ -> i % step == 0 }
        return transactions.flatMap { reserveMove(it, reversed) } + thin(strict).flatMap { obligor(it, reversed) } + thin(quoted).flatMap { citation(it, reversed) } + thin(sided).map { inversion(it, reversed) }
    }

    /**
     * Score [model] by what [answerer] settles on. Each question is put twice, the second time with rows and
     * choices reversed, because small models lean toward a place in the list; how often both replies come to the same thing is the
     * [Measurement.agreement].
     */
    suspend fun measure(model: String, answerer: Answerer, step: Int = 3): Measurement {
        val right = HashMap<Pair<Framework, Arm>, IntArray>()
        val forward = questions(step, reversed = false)
        val backward = questions(step, reversed = true)
        var same = 0
        for (i in forward.indices) {
            val both = _l[forward[i], backward[i]].map { question ->
                val hit = answerer.answer(question) == question.answer
                right.getOrPut(question.framework to question.arm) { IntArray(2) }.let { it[0] += if (hit) 1 else 0; it[1]++ }
                hit
            }
            if (both[0] == both[1]) same++
        }
        val scores = right.entries.sortedWith(compareBy({ it.key.first }, { it.key.second })).map { (key, n) -> Score(key.first, key.second, n[0], n[1]) }
        return Measurement(model, table, scores.toSeries(), same.toDouble() / forward.size)
    }

    companion object {
        const val SETTING = "This is about how bank reserves move, as the Federal Reserve Bank of Chicago explains it in Modern Money Mechanics."
        const val NONE = "None of these rows says it."
    }
}
