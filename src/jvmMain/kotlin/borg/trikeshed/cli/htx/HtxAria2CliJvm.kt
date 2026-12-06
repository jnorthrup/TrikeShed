package borg.trikeshed.cli.htx

import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess

/** The JVM entry point: System streams in, the shared CLI's exit code out. */
fun main(args: Array<String>) {
    val stdio = HtxCliStdio(
        out = { System.out.write(it); System.out.flush() },
        err = { System.err.write(it); System.err.flush() },
        stdin = { System.`in`.readBytes() },
    )
    exitProcess(runBlocking { runHtxCli(args.toList(), stdio) })
}
