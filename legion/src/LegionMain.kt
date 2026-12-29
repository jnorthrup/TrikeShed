package borg.trikeshed.legion

import borg.trikeshed.host.Init

/** One session of the lowered shell: its lines as values, its streams through putchar. */
fun main() {
    val init = Init(write = { print(it) }, writeErr = { print(it) })
    val lines = listOf(
        "echo hello from legion",
        "printf '%s=%d\\n' answer 42",
        "test 3 -lt 5",
        "pwd",
        "cd /tmp",
        "pwd",
        "cd ..",
        "pwd",
        "echo one two three > /f",
        "cat /f",
        "wc -c /f",
        "grep two /f",
        "sed 's/two/2/' /f",
        "tr a-z A-Z < /f",
        "exit",
    )
    for (line in lines) init.step(line)
    println("last code " + init.code)
}
