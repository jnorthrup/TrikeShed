package borg.trikeshed.host

/** What a command did: an exit code and what it wrote. */
data class CommandResult(val code: Int = 0, val out: String = "", val err: String = "")

/**
 * One command, reachable as `/name`, `name` or `--name` (a0lite's one command set for people and
 * computers). [options] only tells: a command reads its own arguments.
 */
class Command(
    val name: String,
    val description: String = "",
    val aliases: List<String> = emptyList(),
    val options: Map<String, String> = emptyMap(),
    val run: (String) -> CommandResult,
)

/**
 * Every command of the host, by name. A later registration under the same name replaces the
 * earlier one; [names] is an [Extensible] point, so an extension can change what is listed.
 */
class CommandRegistry {
    private val byName = mutableMapOf<String, Command>()

    val names: Extensible<Unit, List<String>> = Extensible("host.commands.names") {
        byName.values.map { it.name }.distinct().sorted()
    }

    fun register(command: Command) {
        byName[command.name] = command
        for (alias in command.aliases) byName[alias] = command
    }

    fun find(name: String): Command? = byName[name]

    fun commands(): List<Command> = byName.values.distinctBy { it.name }.sortedBy { it.name }

    /** Runs one line: a name, `/name` or `--name`, then its arguments as one string. */
    fun run(line: String): CommandResult {
        val text = line.trim()
        val head = text.takeWhile { !it.isWhitespace() }
        val args = text.drop(head.length).trimStart()
        val name = when {
            head.startsWith("--") -> head.substring(2)
            head.startsWith("/") -> head.substring(1)
            else -> head
        }
        val command = find(name) ?: return CommandResult(127, err = "unknown command: $name\n")
        return command.run(args)
    }
}
