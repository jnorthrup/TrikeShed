package borg.trikeshed.cli.htx

import org.khronos.webgl.Int8Array
import org.khronos.webgl.Uint8Array

/** The node entry point: process.argv in, process.stdout/stderr out, fd 0 read whole on demand, process.exitCode set. */
suspend fun main() {
    val process: dynamic = js("process")
    val fs: dynamic = js("require('fs')")
    val args = (process.argv as Array<String>).drop(2)
    fun bytes(b: ByteArray): Uint8Array { val i8 = b.unsafeCast<Int8Array>(); return Uint8Array(i8.buffer, i8.byteOffset, i8.length) }
    val stdio = HtxCliStdio(
        out = { process.stdout.write(bytes(it)) },
        err = { process.stderr.write(bytes(it)) },
        stdin = {
            val buf: dynamic = fs.readFileSync(0)
            Int8Array(buf.buffer, buf.byteOffset, buf.length).unsafeCast<ByteArray>()
        },
    )
    process.exitCode = runHtxCli(args, stdio)
}
