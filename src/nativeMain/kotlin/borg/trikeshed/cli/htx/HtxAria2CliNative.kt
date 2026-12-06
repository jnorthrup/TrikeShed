package borg.trikeshed.cli.htx

import kotlinx.cinterop.*
import kotlinx.coroutines.runBlocking
import platform.posix.*
import kotlin.system.exitProcess

@OptIn(ExperimentalForeignApi::class)
private fun put(bytes: ByteArray, stream: CPointer<FILE>?) {
    if (bytes.isNotEmpty()) bytes.usePinned { fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), stream) }
    fflush(stream)
}

@OptIn(ExperimentalForeignApi::class)
private fun drainStdin(): ByteArray {
    val out = ArrayList<Byte>()
    val buffer = ByteArray(65536)
    while (true) {
        val n = buffer.usePinned { fread(it.addressOf(0), 1.convert(), buffer.size.convert(), stdin) }.toInt()
        if (n <= 0) break
        for (i in 0 until n) out += buffer[i]
    }
    return out.toByteArray()
}

/** The native entry point (linuxX64, macos, mingwX64): stdio through libc, the shared CLI's exit code out. */
@OptIn(ExperimentalForeignApi::class)
fun main(args: Array<String>) {
    borg.trikeshed.platform.NativeMainArguments.args = args.toList()
    val stdio = HtxCliStdio(out = { put(it, stdout) }, err = { put(it, stderr) }, stdin = ::drainStdin)
    exitProcess(runBlocking { runHtxCli(args.toList(), stdio) })
}
