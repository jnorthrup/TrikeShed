package borg.trikeshed.legion

import borg.trikeshed.host.Init
import borg.trikeshed.host.LineEditor

/** One session of the lowered shell: lines through the editor over a scripted terminal, then Init.run over a Sequence. */
fun main() {
    val init = Init(write = { print(it) }, writeErr = { print(it) })
    val script = ScriptTerminal((
        "echo hello from legion\n" +
        "printf '%s=%d\\n' answer 42\n" +
        "test 3 -lt 5\n" +
        "pwd\ncd /tmp\npwd\ncd ..\npwd\n" +
        "echo one two three > /f\n" +
        "cat /f\n" +
        "wc -c /f\n" +
        "grep two /f\n" +
        "sed 's/two/2/' /f\n" +
        "tr a-z A-Z < /f\n").encodeToByteArray())
    val editor = LineEditor(script)
    var line = editor.readLine()
    while (line != null) { init.step(line); line = editor.readLine() }
    val code = init.run(ScriptLines("echo from a sequence\nexit\n"))
    println("last code $code")
}
