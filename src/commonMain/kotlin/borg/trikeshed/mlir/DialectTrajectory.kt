package borg.trikeshed.mlir

import borg.trikeshed.collections.SeriesBuffer
import borg.trikeshed.lib.*

/**
 * A dialect trajectory: the dialects an MLIR module's operations walk, in order, one step an op.
 *
 * The format is one step a line, `dialect.op` (what [DialectTrajectory.render] writes and
 * [DialectTrajectory.parse] reads), so a trajectory is a text file a lowering run can emit and a
 * reader can diff. [DialectTrajectory.ofMlir] derives one from MLIR text by taking every operation
 * name - `prefix.name` standing where an operation stands (a statement's start after `=` or an
 * indentation, or after `{`) - never a type or attribute (`!kir.type`, `#llvm.ptr` are skipped) -
 * so `kir.func`, `son.call` and `arith.addi` in one module give a trajectory of three steps in
 * walk order.
 *
 * The text is a Series<Char> walked line by line, the steps stay a Series, and render drains into
 * room reserved for the whole.
 */

/** `dialect.op` as MLIR prints it: a lower-case dialect name, a dot, a lower-case op name. */
val DIALECT_OP = Regex("([a-z][a-z0-9_]*)\\.([a-z][a-z0-9_]*)")

data class DialectStep(val dialect: String, val op: String) {
    override fun toString(): String = "$dialect.$op"
}

data class DialectTrajectory(val steps: Series<DialectStep>) {
    /** The dialects in first-seen order. */
    val dialects: Series<String> get() = (steps α { it.dialect }).unique()

    /** How many operations each dialect has. */
    fun counts(): Map<String, Int> = steps.view.groupingBy { it.dialect }.eachCount()

    /** The trajectory as text, one step a line, drained into room reserved for the whole. */
    fun render(): Chars {
        if (steps.size == 0) return emptySeries()
        val room = steps.fold(0) { n, s -> n + s.toString().length + 1 } - 1
        val into = CharArray(room)
        var written = 0
        for (k in 0 until steps.size) {
            if (k > 0) into[written++] = '\n'
            val s = steps[k].toString()
            for (i in 0 until s.length) into[written++] = s[i]
        }
        return into.toSeries()[0 until written]
    }

    companion object {
        /** Reads what [render] wrote; a line that is not `dialect.op` is skipped. */
        fun parse(text: Chars): DialectTrajectory {
            val out = SeriesBuffer<DialectStep>()
            for (line in text.lines().view) dialectStep(text[line.a until line.b])?.let { out.append(it) }
            return DialectTrajectory(out.drain())
        }

        fun parse(text: String): DialectTrajectory = parse(text.toSeries())

        /** The operations of MLIR text, in walk order. */
        fun ofMlir(mlir: String): DialectTrajectory = ofMlir(mlir.toSeries())

        fun ofMlir(mlir: Chars): DialectTrajectory {
            val out = SeriesBuffer<DialectStep>()
            for (span in mlir.lines().view) {
                val line = mlir[span.a until span.b].trim()
                if (line.startsWith("//")) continue
                // where an op stands: the line's start, after "= ", after "{"
                val text = CharSeries(line).asString()
                val starts = (0 until line.size).toSeries().filter { c ->
                    c == 0 || (c >= 2 && line[c - 2] == '=' && line[c - 1] == ' ') || line[c - 1] == '{'
                }
                for (start in starts) {
                    var from = start
                    while (from < line.size && line[from] == ' ') from++
                    val match = DIALECT_OP.matchAt(text, from) ?: continue
                    // `module` is the builtin op printed bare: `module attributes {` is not a dialect op
                    val (dialect, op) = match.destructured
                    if (dialect == "module") continue
                    out.append(DialectStep(dialect, op))
                }
            }
            return DialectTrajectory(out.drain())
        }
    }
}

/** One `dialect.op` line, or null when the line is not one. */
fun dialectStep(line: Chars): DialectStep? {
    val t = line.trim()
    var dot = 0
    while (dot < t.size && t[dot] != '.') dot++
    if (dot <= 0 || dot >= t.size - 1) return null
    return DialectStep(CharSeries(t[0 until dot]).asString(), CharSeries(t[dot + 1 until t.size]).asString())
}
