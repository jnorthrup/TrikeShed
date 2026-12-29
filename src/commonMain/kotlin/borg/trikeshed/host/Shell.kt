package borg.trikeshed.host

/**
 * The shell line as values: a word still names its expansions, an operator is a value, and a
 * redirection is a field of the command it belongs to. Nothing here is POSIX - no descriptor, no
 * process, no path namespace - so a line can be read and checked before any host binding exists.
 */

/** The operators a line produces, in source order. */
enum class ShellOp {
    /** `|`: the output of the command before is the input of the one after. */
    Pipe,
    /** `&&`: the command after runs when the one before succeeded. */
    And,
    /** `||`: the command after runs when the one before failed. */
    Or,
    /** `;`: the command after runs whatever the one before did. */
    Sequence,
    RedirectOut,
    RedirectAppend,
    RedirectErr,
    RedirectErrAppend,
    /** `2>&1`: the error stream is the output stream; it names a descriptor, not a file. */
    RedirectErrToOut,
    RedirectIn,
    /** `<<`: the target is the delimiter; the body is read by the session, not by the line parser. */
    Heredoc,
}

/** One piece of a word that still expands when the line is evaluated. */
sealed class ShellPart {
    /** Text as it stands. Where it is a [pattern] it was not quoted, and its `* ? [ ] { } ,` mean what they do. */
    data class Literal(val text: String, val pattern: Boolean = false) : ShellPart()

    /**
     * `$name` or `${...}`; [name] is the text between the braces, which the evaluator reads. Outside quotes it
     * [splits]: the blanks of its value end words.
     */
    data class Variable(val name: String, val braced: Boolean, val splits: Boolean = false) : ShellPart()

    /** `$(...)`; [body] is the command text, parsed when it is evaluated. It [splits] as a variable does. */
    data class Substitution(val body: String, val splits: Boolean = false) : ShellPart()
}

/**
 * A word after quote removal. [text] keeps every expansion as it was written (`$x`, `${...}`,
 * `$(...)`), so it is the word's spelling, not its value; [parts] is the same text split into what
 * is literal and what expands. [assigns] is NAME where the word is written `NAME=...`, that much unquoted.
 */
data class ShellWord(val text: String, val parts: List<ShellPart> = emptyList(), val assigns: String? = null) {
    val isLiteral: Boolean get() = parts.isEmpty()
}

/** One redirection. [target] is null only for `2>&1`, which names a descriptor. */
data class ShellRedirect(val op: ShellOp, val target: ShellWord?)

/** One command: its words and redirections in the order written. */
data class ShellCommand(val words: List<ShellWord>, val redirects: List<ShellRedirect>) {
    val argv: List<String> get() = words.map { it.text }
}

/**
 * A parsed line: [commands] joined by [joins] in source order, one join fewer than commands.
 * Precedence (a pipe binds tighter than `&&`) is the evaluator's to rebuild; the line keeps the order.
 */
data class ShellLine(val commands: List<ShellCommand>, val joins: List<ShellOp>) {
    init {
        require(commands.isEmpty() || joins.size == commands.size - 1) {
            "a line of ${commands.size} commands has ${commands.size - 1} joins, not ${joins.size}"
        }
    }
}

/** The refusals the tier-0 grammar gives, by name. A caller matches a kind, never a message. */
enum class ShellRefusalKind(val why: String) {
    EmptyCommand("an empty command"),
    BackgroundJob("background jobs are outside the session subset"),
    Subshell("a subshell is a tier-2 construct"),
    Arithmetic("arithmetic expansion is tier 2"),
    Backtick("backtick substitution; write $(...)"),
    UnclosedSingleQuote("an unclosed ' quote"),
    UnclosedDoubleQuote("an unclosed \" quote"),
    UnclosedQuoteInSubstitution("an unclosed quote in $("),
    UnclosedParameter("an unclosed \${"),
    UnclosedSubstitution("an unclosed $("),
    TrailingBackslash("a trailing backslash"),
    MissingRedirectTarget("a redirection with no target"),
    ForeignDescriptor("only descriptors 1 and 2 are in the subset"),
    HereString("here-strings are tier 2"),
    HeredocStrip("<<- is not in the subset"),
    CaseTerminator("a case terminator is not a line"),
    AmpersandRedirect("&> is outside the subset"),
    PipeAnd("|& is outside the subset"),
    OperatorInCommand("an operator inside a command"),
}

/** Why a line is outside the subset, and the 0-based offset of the character that decided it. */
data class ShellRefusal(val kind: ShellRefusalKind, val at: Int) {
    val why: String get() = kind.why
}

/** A line either parses or is refused; a refusal is a result, not an exception. */
sealed class ShellParse {
    data class Parsed(val line: ShellLine) : ShellParse()
    data class Refused(val refusal: ShellRefusal) : ShellParse()
}
