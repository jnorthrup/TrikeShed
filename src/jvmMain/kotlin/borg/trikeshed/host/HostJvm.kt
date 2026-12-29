package borg.trikeshed.host

import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Paths

/** The JVM's side of the config hierarchy: a root is a folder, and its settings are its config.json. */
fun ConfigRoots.loadFromDisk(): Settings = load { locator ->
    File(locator, "config.json").takeIf { it.isFile }?.readText()
}

/**
 * The JVM terminal without raw mode: a line is read by the platform and handed over as keys,
 * so history, backspace and interrupt are exercised only where a tty binding sends them. The
 * end of input is Ctrl-D.
 */
class JvmTerminal : Terminal {
    val caps: Caps = Caps.of(System.getenv())
    private val keys = ArrayDeque<Key>()
    override fun write(text: String) {
        print(text)
        System.out.flush()
    }

    override fun read(): Key? {
        if (keys.isEmpty()) {
            val line = readLine() ?: return Key.EndOfInput
            line.forEach { keys.addLast(Key.Typed(it)) }
            keys.addLast(Key.Enter)
        }
        return keys.removeFirst()
    }
}

/**
 * Serves the session protocol on a Unix socket at [path]: each connection carries request
 * lines and their replies, and one [SessionServer] for the whole run keeps the shell state.
 */
fun serveSession(path: String): Nothing {
    val socket = Paths.get(path)
    Files.deleteIfExists(socket)
    ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
        server.bind(UnixDomainSocketAddress.of(socket))
        val sessions = SessionServer()
        while (true) {
            server.accept().use { connection ->
                val reader = Channels.newReader(connection, Charsets.UTF_8.newDecoder(), -1).buffered()
                val writer = Channels.newWriter(connection, Charsets.UTF_8.newEncoder(), -1).buffered()
                while (true) {
                    val line = reader.readLine() ?: break
                    writer.write(runBlocking { sessions.serve(line) })
                    writer.write("\n")
                    writer.flush()
                }
            }
        }
    }
}

/**
 * `host [args...]`: with arguments, the line they spell; without, the prompt over stdin;
 * `host serve <path>` is the session socket. The session's last code is the process's.
 *
 * The JVM gives no argv[0], so the args are always the shell's line: [MultiCall] serves the
 * native bindings, where the binary is linked under each applet's name.
 */
fun main(args: Array<String>) {
    val init = Init(write = { print(it) }, writeErr = { System.err.print(it) })
    init.host.installMuxCommands { body -> runBlocking { body() } }
    when {
        args.firstOrNull() == "serve" && args.size == 2 -> serveSession(args[1])
        args.isNotEmpty() -> runBlocking { init.step(args.joinToString(" ")) }
        else -> {
            // A human terminal must be able to show the editor: kitty or xterm-256color. A pipe is not one.
            if (System.console() != null) {
                Caps.of(System.getenv()).shortfall?.let {
                    System.err.println(it)
                    kotlin.system.exitProcess(2)
                }
            }
            val editor = LineEditor(JvmTerminal())
            while (init.running) {
                val line = editor.readLine() ?: break
                runBlocking { init.step(line) }
            }
        }
    }
    kotlin.system.exitProcess(init.code)
}
