@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package borg.trikeshed.host

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.platform.spi.SystemOperations
import kotlinx.cinterop.*
import kotlinx.coroutines.runBlocking
import platform.posix.*
import kotlin.experimental.ExperimentalNativeApi
import kotlin.system.exitProcess

/** [text] whole on a C stream, flushed, so out and err appear in the order they were written. */
fun CPointer<FILE>?.put(text: String) {
    val bytes = text.encodeToByteArray()
    if (bytes.isNotEmpty()) bytes.usePinned { fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), this) }
    fflush(this)
}

/**
 * The native terminal without raw mode, as the JVM's: a line is read by the platform and handed over as keys, so
 * history, backspace and interrupt are exercised only where a tty binding sends them. The end of input is Ctrl-D.
 */
class NativeTerminal : Terminal {
    val keys = ArrayDeque<Key>()

    override fun write(text: String) = stdout.put(text)

    override fun read(): Key? {
        if (keys.isEmpty()) {
            val line = readlnOrNull() ?: return Key.EndOfInput
            line.forEach { keys.addLast(Key.Typed(it)) }
            keys.addLast(Key.Enter)
        }
        return keys.removeFirst()
    }
}

/**
 * The lines of one run, and the session's last code. A name the binary was started under that is a registered command
 * runs that command with [args] ([MultiCall]); otherwise [args] spell one line; with none, lines are read from standard
 * input until `exit` or the end of input.
 *
 * This binding has no evaluator: a command that is not a builtin is not found, 127, and a line that only one runs, 126.
 *
 * [caps] is the terminal of a person at the prompt, held to kitty or xterm-256color before the first prompt as the JVM
 * holds it; null where there is no such terminal: a pipe, or the console of the machine this process is the init of.
 */
fun hostLines(args: Array<String>, caps: Caps? = null): Int {
    val init = Init(Host(ShellSession(evaluator = false)), { stdout.put(it) }, { stderr.put(it) })
    init.host.installMuxCommands { body -> runBlocking { body() } }
    val argv0 = Platform.programName
    when {
        argv0 != null && init.multiCall.find(argv0) != null -> runBlocking { init.main(argv0, args.toList()) }
        args.isNotEmpty() -> runBlocking { init.step(args.joinToString(" ")) }
        else -> {
            caps?.shortfall?.let {
                stderr.put("$it\n")
                return 2
            }
            val editor = LineEditor(NativeTerminal())
            while (init.running) {
                val line = editor.readLine() ?: break
                runBlocking { init.step(line) }
            }
        }
    }
    return init.code
}

/**
 * `host [args...]` with no JVM: `entryPoint = "borg.trikeshed.host.hostMain"`. The session's last code is the process's.
 * The session socket (`host serve <path>`) stays the JVM binding's.
 */
fun hostMain(args: Array<String>) {
    val caps = if (isatty(STDIN_FILENO) == 0) null else Caps.of(
        buildMap { for (name in s_["TERM", "COLORTERM", "KITTY_WINDOW_ID"].view) SystemOperations.default.getenv(name)?.let { put(name, it) } },
    )
    exitProcess(hostLines(args, caps))
}
