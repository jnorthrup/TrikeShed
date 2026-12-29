package borg.trikeshed.host

/** What one line of the host did: a command's result, or the shell's. */
sealed class HostOutcome {
    data class Command(val result: CommandResult) : HostOutcome()
    data class Shell(val result: ShellOutcome) : HostOutcome()
}

/**
 * One host: one process, one session, one command set - a0lite's kernel as values. A line whose
 * first word is a registered command runs it, written `name`, `/name` or `--name`; anything else
 * is the shell's. A command therefore shadows a shell builtin of the same name, and its code is the
 * session's, so `$?` reads it.
 */
class Host(
    val session: ShellSession = ShellSession(),
    val commands: CommandRegistry = CommandRegistry(),
) {
    suspend fun line(text: String): HostOutcome = command(text) ?: HostOutcome.Shell(session.line(text))

    /** The line run, what the shell writes given to [out] and [err] as it comes; a command's is in its result. */
    suspend fun line(text: String, out: ShellOutput, err: ShellOutput): HostOutcome =
        command(text) ?: HostOutcome.Shell(session.line(text, out, err))

    private fun command(text: String): HostOutcome? {
        val t = text.trim()
        val head = t.takeWhile { !it.isWhitespace() }.removePrefix("/").removePrefix("--")
        return if (commands.find(head) == null) null else HostOutcome.Command(commands.run(t).also { session.code = it.code })
    }
}
