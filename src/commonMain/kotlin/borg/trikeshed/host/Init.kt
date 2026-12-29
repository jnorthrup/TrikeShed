package borg.trikeshed.host

/**
 * The init-sized host: one process, one loop. It reads a line, dispatches it through [host],
 * writes the reply, and stops on `exit`, when the session ends, or when [stop] is called. It
 * holds no signals and no process table - those are the binding's.
 *
 * What the session cannot decide is not run here: the lowered Nix expression waits in [pending]
 * for a binding that has mlnix, which answers with [answer].
 */
class Init(
    val host: Host = Host(),
    private val write: (String) -> Unit = {},
    private val writeErr: (String) -> Unit = {},
) {
    var running: Boolean = true
        private set
    var code: Int = 0
        private set

    /** The binary under its many names: argv[0] and its arguments as one line. */
    val multiCall: MultiCall = MultiCall(host.commands)

    /** The Nix expression the last line left for the evaluator, or null. */
    var pending: NixExpr? = null
        private set

    /** argv[0] and its arguments as one line, through the loop. */
    fun main(argv0: String, args: List<String>): Int = step(multiCall.line(argv0, args))

    /** One line through the host; returns its exit code. */
    fun step(line: String): Int {
        if (!running) return code
        pending = null
        code = when (val outcome = host.line(line)) {
            is HostOutcome.Command -> {
                if (outcome.result.out.isNotEmpty()) write(outcome.result.out)
                if (outcome.result.err.isNotEmpty()) writeErr(outcome.result.err)
                outcome.result.code
            }
            is HostOutcome.Shell -> when (val r = outcome.result) {
                is ShellOutcome.Done -> {
                    if (r.out.isNotEmpty()) write(r.out)
                    if (r.err.isNotEmpty()) writeErr(r.err)
                    r.code
                }
                is ShellOutcome.Eval -> if (host.session.evaluator) {
                    pending = r.expr
                    code
                } else {
                    writeErr("no evaluator for this line\n")
                    126.also { host.session.code = it }
                }
                is ShellOutcome.Refused -> {
                    writeErr("${r.refusal.why} (at ${r.refusal.at})\n")
                    2.also { host.session.code = it }
                }
            }
        }
        if (host.session.exited) running = false
        return code
    }

    /** Every line, until the session ends; returns the last code. */
    fun run(lines: Sequence<String>): Int {
        for (line in lines) {
            if (!running) break
            step(line)
        }
        return code
    }

    /** What a binding reports for [pending]: its code, which is the session's from here on, and its streams. */
    fun answer(code: Int, out: String = "", err: String = "") {
        this.code = code
        host.session.code = code
        pending = null
        if (out.isNotEmpty()) write(out)
        if (err.isNotEmpty()) writeErr(err)
    }

    fun stop() {
        running = false
    }
}
