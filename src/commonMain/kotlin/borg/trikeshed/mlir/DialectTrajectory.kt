package borg.trikeshed.mlir

/**
 * A dialect trajectory: the dialects an MLIR module's operations walk, in order, one step an op.
 *
 * The format is one step a line, `dialect.op` (what [render] writes and [parse] reads), so a
 * trajectory is a text file a lowering run can emit and a reader can diff. [ofMlir] derives one
 * from MLIR text by taking every operation name - `prefix.name` standing where an operation
 * stands (a statement's start after `=` or an indentation, or after `{`/`^bbN`), never a type or
 * attribute (`!kir.type`, `#llvm.ptr` are skipped) - so `kir.func`, `son.call` and `arith.addi`
 * in one module give a trajectory of five steps in walk order.
 */
data class DialectStep(val dialect: String, val op: String) {
    override fun toString(): String = "$dialect.$op"
}

data class DialectTrajectory(val steps: List<DialectStep>) {
    /** The dialects in first-seen order. */
    val dialects: List<String> get() = steps.map { it.dialect }.distinct()

    /** How many operations each dialect has. */
    fun counts(): Map<String, Int> = steps.groupingBy { it.dialect }.eachCount()

    fun render(): String = steps.joinToString("\n")

    companion object {
        /** Reads what [render] wrote; a line that is not `dialect.op` is skipped. */
        fun parse(text: String): DialectTrajectory = DialectTrajectory(
            text.lineSequence().mapNotNull { line ->
                val t = line.trim()
                val dot = t.indexOf('.')
                if (dot <= 0 || dot == t.length - 1) null
                else DialectStep(t.substring(0, dot), t.substring(dot + 1))
            }.toList(),
        )

        /** The operations of MLIR text, in walk order. */
        fun ofMlir(mlir: String): DialectTrajectory {
            val out = ArrayList<DialectStep>()
            for (line in mlir.lineSequence()) {
                val s = line.trim()
                if (s.startsWith("//")) continue
                // where an op stands: the line's start, or after "= ", "{", or a block label "^bbN:"
                var from = 0
                val starts = ArrayList<Int>()
                starts += 0
                for ((k, c) in s.withIndex()) {
                    if (c == '=' && s.getOrNull(k + 1) == ' ') starts += k + 2
                    if (c == '{') starts += k + 1
                }
                for (start in starts) {
                    from = start
                    while (from < s.length && s[from] == ' ') from++
                    val match = DIALECT_OP.matchAt(s, from) ?: continue
                    // `module` is the builtin op printed bare: `module attributes {` is not a dialect op
                    if (match.groupValues[1] == "module") continue
                    out += DialectStep(match.groupValues[1], match.groupValues[2])
                }
            }
            return DialectTrajectory(out)
        }

        private val DIALECT_OP = Regex("([a-z][a-z0-9_]*)\\.([a-z][a-z0-9_]*)")
    }
}
