package borg.trikeshed.host

/**
 * One executable, many names: `argv[0]` decides what runs, the way busybox serves coreutils.
 * A name the registry knows runs that command; any other name falls back to the shell, which is
 * what the binary itself does with a line.
 */
class MultiCall(val registry: CommandRegistry) {
    /** The command [argv0] names, or null for a name the registry does not know. */
    fun find(argv0: String): Command? = registry.find(argv0.substringAfterLast('/'))

    /** [argv0] and [args] as one line: the name first, so the host dispatches it as a typed line. */
    fun line(argv0: String, args: List<String>): String =
        (listOf(argv0.substringAfterLast('/')) + args).joinToString(" ")
}
