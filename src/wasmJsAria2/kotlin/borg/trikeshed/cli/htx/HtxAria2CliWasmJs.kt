package borg.trikeshed.cli.htx

private fun argCount(): Int = js("process.argv.length - 2")
private fun argAt(i: Int): String = js("process.argv[i + 2]")
private fun newBytes(size: Int): JsAny = js("new Uint8Array(size)")
private fun setByte(bytes: JsAny, index: Int, value: Int): Unit = js("bytes[index] = value")
private fun byteAt(bytes: JsAny, index: Int): Int = js("bytes[index]")
private fun byteCount(bytes: JsAny): Int = js("bytes.length")
private fun writeFd(fd: Int, bytes: JsAny): Unit = js("(fd === 1 ? process.stdout : process.stderr).write(bytes)")
private fun readStdin(): JsAny = js("new Uint8Array(process.getBuiltinModule('fs').readFileSync(0))")
private fun setExitCode(code: Int): Unit = js("process.exitCode = code")

private fun toJs(b: ByteArray): JsAny = newBytes(b.size).also { for (i in b.indices) setByte(it, i, b[i].toInt() and 0xff) }

/** The wasmJs entry point on node: process.argv in, process streams out, fd 0 read whole on demand. */
suspend fun main() {
    val stdio = HtxCliStdio(
        out = { writeFd(1, toJs(it)) },
        err = { writeFd(2, toJs(it)) },
        stdin = { readStdin().let { js -> ByteArray(byteCount(js)) { byteAt(js, it).toByte() } } },
    )
    setExitCode(runHtxCli(List(argCount()) { argAt(it) }, stdio, NodeFileOperations()))
}
