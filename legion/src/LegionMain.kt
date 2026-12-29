package borg.trikeshed.legion

import borg.trikeshed.host.Host
import borg.trikeshed.host.Init
import borg.trikeshed.host.LineEditor
import borg.trikeshed.host.ShellSession

/** The shell on the serial line: a line edited, a line run, until `exit` or Ctrl-D. */
fun main() {
    val terminal = SerialTerminal()
    val init = Init(Host(ShellSession(evaluator = false)), { terminal.write(it) }, { terminal.write(it) })
    val editor = LineEditor(terminal)
    while (init.running) init.step(editor.readLine() ?: break)
}
