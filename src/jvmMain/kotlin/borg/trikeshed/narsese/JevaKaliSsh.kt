package borg.trikeshed.narsese

import borg.trikeshed.parse.reify
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * `llama-embedding` on the Kali host over ssh, one process per batch: prompts go in on stdin, JSON comes back on stdout.
 * The prompt file lives in the guest's /dev/shm (RAM), never on the guest disk. A non-zero exit, a timeout or a
 * reply that is not `{"data":[{"embedding":[...]}...]}` of the asked length throws; the caller owns the fallback.
 */
class JevaKaliSsh(
    val host: String,
    val gguf: String,
    val llama: String = "~/jeva-gguf/llama.cpp/build/bin/llama-embedding",
    val connectTimeoutSeconds: Int = 5,
    val callTimeoutMs: Long = 120_000,
    /** An ssh ControlPath (e.g. `/tmp/kali-%C`) keeps one connection open between batches; null opens one per batch. */
    val controlPath: String? = null,
) {
    /** One batch's rows, for [JevaPort.gguf] when Kali has no llama-server up. */
    fun embed(texts: List<String>): List<FloatArray> {
        val seconds = callTimeoutMs / 1000
        val remote = "f=\$(mktemp /dev/shm/jeva-kali.XXXXXX) && trap 'rm -f \"\$f\" \"\$f.err\"' EXIT && cat >\"\$f\" && " +
            "timeout $seconds $llama -m $gguf --pooling last --embd-normalize -1 -ngl 99 -np ${JevaKali.BATCH} -c 16384 -b 4096 -ub 1024 " +
            "-f \"\$f\" --embd-separator '${JevaKali.SEPARATOR}' --embd-output-format json 2>\"\$f.err\" || " +
            "{ s=\$?; tail -c 400 \"\$f.err\" >&2; exit \$s; }"
        val command = mutableListOf("ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=$connectTimeoutSeconds")
        if (controlPath != null) command += listOf("-o", "ControlMaster=auto", "-o", "ControlPath=$controlPath", "-o", "ControlPersist=120")
        command += listOf(host, remote)
        val input = File.createTempFile("jeva-kali", ".in")
        val output = File.createTempFile("jeva-kali", ".out")
        val error = File.createTempFile("jeva-kali", ".err")
        try {
            input.writeText(texts.joinToString(JevaKali.SEPARATOR))
            val process = ProcessBuilder(command).redirectInput(input).redirectOutput(output).redirectError(error).start()
            // The remote timeout stops llama-embedding; this one stops a hung ssh.
            if (!process.waitFor(callTimeoutMs + connectTimeoutSeconds * 1000L + 5_000, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                error("ssh $host exceeded ${callTimeoutMs}ms")
            }
            check(process.exitValue() == 0) { "ssh $host exit ${process.exitValue()}: ${error.readText().trim().takeLast(400)}" }
            val data = ((reify(output.readText()) as? Map<*, *>)?.get("data") as? List<*>) ?: error("Kali reply has no data")
            val rows = data.map { it as? Map<*, *> ?: error("Kali reply row is not an object") }
                .sortedBy { (it["index"] as? Number)?.toInt() ?: 0 }
            check(rows.size == texts.size) { "Kali returned ${rows.size} rows for ${texts.size} prompts" }
            return rows.map { row ->
                val values = row["embedding"] as? List<*> ?: error("Kali row has no embedding")
                FloatArray(values.size) { (values[it] as? Number ?: error("Kali embedding is not numeric")).toFloat() }
            }
        } finally {
            input.delete(); output.delete(); error.delete()
        }
    }
}
