package borg.trikeshed.cli.htx

import borg.trikeshed.userspace.nio.file.spi.WasiFileOperations
import borg.trikeshed.userspace.nio.platform.spi.WasiSystemOperations
import borg.trikeshed.userspace.wasi.Wasi
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/**
 * The WASI preview 1 entry point (wasmtime, node --experimental-wasi): arguments, environment and preopened files
 * come from WASI; preview 1 has no outbound socket call, so every RPC exchange reports that instead of a reply.
 */
fun main() {
    // wasmtime passes the program name first; Kotlin's node launcher passes node's whole argv (node, the .mjs, then the words).
    val words = Wasi.arguments.map { it.decodeToString() }.drop(1)
    val args = if (words.firstOrNull()?.let { it.endsWith(".mjs") || it.endsWith(".js") } == true) words.drop(1) else words
    val stdio = HtxCliStdio(out = { Wasi.write(1, it) }, err = { Wasi.write(2, it) }, stdin = { null })
    val host = HtxCliHost(
        transport = { request -> throw UnsupportedOperationException("WASI preview 1 has no outbound sockets; ${request.target.host}:${request.target.port} is unreachable from this target") },
        files = WasiFileOperations(),
        system = WasiSystemOperations(),
        stdio = stdio,
    )
    suspend { runHtxCli(args, host) }.startCoroutine(Continuation(EmptyCoroutineContext) { result ->
        val code = result.getOrElse { Wasi.write(2, "Error: ${it.message}\n".encodeToByteArray()); 1 }
        if (code != 0) Wasi.exit(code)
    })
}
