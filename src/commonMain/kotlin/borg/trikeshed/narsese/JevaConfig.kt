package borg.trikeshed.narsese

import borg.trikeshed.parse.jsonOf
import borg.trikeshed.parse.reifyMap
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.spi.ProcessOperations
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

enum class JevaRuntime { KOTLIN, PYTHON }

/** The operator's Kali switch: the sha256 of the GGUF the llama-server on Kali serves. Its address and bearer key come from keymux. */
data class KaliSwitch(val sha256: String) {
    companion object { const val URL = "KALI_LLAMA_URL"; const val KEY = "KALI_LLAMA_KEY"; const val PROVIDER = "kali-gguf" }
}

/** Local-only inference; no constructor or status check downloads checkpoints.
 * Kotlin model directories contain config.yaml, tokenizer/tokenizer.json, backbone_full
 * safetensors (indexed shards or model.safetensors)/config and flattened head.safetensors. Python is explicit compatibility mode.
 */
data class JevaConfig(
    val python: String = "python3",
    val model: String = Jeva.MODEL,
    val source: String? = null,
    val device: String = "cpu",
    val revision: String? = null,
    val maxStateLength: Int = 9_000,
    val maxOptionLength: Int = 8_192,
    val timeoutMs: Long = 600_000,
    val env: Map<String, String> = emptyMap(),
    val runtime: JevaRuntime = JevaRuntime.KOTLIN,
    /** Explicit local worker executable; its process owns native inference and its deadline. */
    val worker: String? = null,
    val mlxMaxTokens: Int? = null,
    val mlxCheckpointLimitBytes: Long? = null,
    /** Optional sampled physical-footprint limit for the isolated macOS worker. */
    val mlxMaxFootprintBytes: Long? = null,
    /** Optional parent-side sampled OS memory and worker lifetime limits. */
    val hostLimit: JevaHostLimit? = null,
    /** Why this host has no model to load: its schema's refusal, reported as the lane's unavailability. */
    val refusal: String? = null,
) {
    init {
        require(python.isNotBlank() && model.isNotBlank() && device.isNotBlank())
        require(maxStateLength > 0 && maxOptionLength > 0 && timeoutMs > 0)
        require(worker == null || (worker.isNotBlank() && runtime == JevaRuntime.KOTLIN))
        require(mlxMaxTokens == null || mlxMaxTokens > 0)
        require(mlxCheckpointLimitBytes == null || mlxCheckpointLimitBytes >= 0)
        require(mlxMaxFootprintBytes == null || mlxMaxFootprintBytes in 1..9_007_199_254_740_991L)
        require(hostLimit == null || worker != null) { "Host memory limits require an isolated worker" }
    }

    fun fields(): Map<String, Any?> = mapOf(
        "python" to python, "model" to model, "source" to source, "device" to device,
        "revision" to revision, "max_state_length" to maxStateLength,
        "max_option_length" to maxOptionLength, "local_files_only" to true,
        "timeout_ms" to timeoutMs,
        "truncation" to "error",
        "env" to env,
        "runtime" to runtime.name.lowercase(),
    ) + (worker?.let { mapOf("worker" to it) } ?: emptyMap()) +
        (mlxMaxTokens?.let { mapOf("mlx_max_tokens" to it) } ?: emptyMap()) +
        (mlxCheckpointLimitBytes?.let { mapOf("mlx_checkpoint_limit_bytes" to it) } ?: emptyMap()) +
        (mlxMaxFootprintBytes?.let { mapOf("mlx_max_footprint_bytes" to it) } ?: emptyMap()) +
        (hostLimit?.let { _m["host_limit" j _m[
            "min_free_bytes" j it.minFreeBytes, "max_swap_bytes" j it.maxSwapBytes,
            "max_free_drop_bytes" j it.maxFreeDropBytes, "max_swap_increase_bytes" j it.maxSwapIncreaseBytes,
            "sample_ms" j it.sampleMs, "lifetime_ms" j it.lifetimeMs]] } ?: emptyMap())

    /** Diagnostic only; identifiers are never downloaded or silently resolved as remote models. */
    fun layoutError(detail: String): String =
        "Jeva local model='${model.take(4096)}', runtime=${runtime.name.lowercase()}, device='$device': ${detail.take(2048)}. " +
        "Kotlin CPU requires config.yaml, tokenizer/tokenizer.json, backbone_full/config.json, " +
        "backbone_full/model.safetensors.index.json plus shards OR backbone_full/model.safetensors, and head.safetensors. " +
        "A repository ID alone does not install these files. Packed MLX/Q4 uses a separately selected device=mlx " +
        "with an available native EncoderOperations provider and backbone_mlx/head.pt; no Python switch or download is automatic."

    val identity: String get() = jsonOf(fields())

    companion object {
        fun value(property: (String) -> String?, environment: (String) -> String?, name: String): String? =
            property("trikeshed.jeva.$name")?.takeIf { it.isNotBlank() }
                ?: environment("TRIKESHED_JEVA_${name.uppercase()}")?.takeIf { it.isNotBlank() }

        /**
         * [configured], with this host's model schema standing where no model is configured:
         * `mlnix eval --json utils/mlnix/model.nix -A jeva` answers the TRIKESHED_JEVA_* settings of the hardware, or its refusal.
         */
        suspend fun host(property: (String) -> String?, environment: (String) -> String?, processes: ProcessOperations): JevaConfig {
            if (value(property, environment, "model") != null) return configured(property, environment)
            val definition = value(property, environment, "schema") ?: Jeva.SCHEMA
            val settings = try {
                // The child sees no host variable but these, which the schema's cache reads.
                val forwarded = s_["HOME", "HF_HOME", "HF_HUB_CACHE", "TRIKESHED_SUBVM_HOME"]
                    .filter { !environment(it).isNullOrBlank() }.view.associateWith { environment(it)!! }
                val evaluated = withTimeoutOrNull(30_000) {
                    processes.exec(value(property, environment, "mlnix") ?: Jeva.MLNIX,
                        _l["eval", "--json", definition, "-A", "jeva"], env = forwarded)
                } ?: error("mlnix exceeded 30 s")
                check(evaluated.exitCode == 0) { evaluated.stderr.decodeToString().lineSequence().firstOrNull().orEmpty() }
                reifyMap(evaluated.stdout.decodeToString()).mapValues { (name, text) -> Jeva.text(text, name) }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                _m["refusal" j (failure.message ?: failure.toString())]
            }
            settings["refusal"]?.let { return configured(property, environment).copy(refusal = "Jeva model schema $definition: $it") }
            return configured(property) { name -> environment(name)?.takeIf { it.isNotBlank() } ?: settings[name] }
        }

        /**
         * The Kali switch, off unless `TRIKESHED_JEVA_KALI` (or `trikeshed.jeva.kali`) is set: the GGUF's sha256.
         * A malformed value refuses; it never turns the switch off.
         */
        fun kali(property: (String) -> String?, environment: (String) -> String?): KaliSwitch? {
            val sha256 = value(property, environment, "kali") ?: return null
            require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' }) { "Invalid Jeva kali gguf sha256" }
            return KaliSwitch(sha256)
        }

        /**
         * The Kali lane's own limit, for an ask and for one batch of it: eight long prompts queue behind the other asks on the server's slots,
         * so it outlasts the worker's [JevaConfig.timeoutMs]. It stays out of [JevaConfig.fields] on purpose: those name the namespace of the decisions.
         */
        fun kaliTimeoutMs(property: (String) -> String?, environment: (String) -> String?, default: Long): Long =
            value(property, environment, "kali_timeout_ms")?.let { requireNotNull(it.toLongOrNull()?.takeIf { n -> n > 0 }) { "Invalid Jeva kali_timeout_ms" } } ?: default

        fun configured(property: (String) -> String?, environment: (String) -> String?): JevaConfig {
            fun value(name: String) = value(property, environment, name)
            val hostNames = _a["host_min_free_bytes", "host_max_swap_bytes", "host_max_free_drop_bytes",
                "host_max_swap_increase_bytes", "host_sample_ms", "host_lifetime_ms"]
            val hostValues = hostNames.map { name ->
                property("trikeshed.jeva.$name") ?: environment("TRIKESHED_JEVA_${name.uppercase()}")
            }
            val hostLimit = if (hostValues.all { it == null }) null else {
                val numbers = hostValues.mapIndexed { index, text ->
                    requireNotNull(text?.toLongOrNull()) { "Invalid or missing Jeva ${hostNames[index]}" }
                }
                JevaHostLimit(numbers[0], numbers[1], numbers[2], numbers[3], numbers[4], numbers[5])
            }
            return JevaConfig(python = value("python") ?: "python3", model = value("model") ?: Jeva.MODEL,
                source = value("source"), device = value("device") ?: "cpu", revision = value("revision"),
                env = listOf("GRAAL_PYTHON_VM_ARGS", "PYTORCH_MPS_HIGH_WATERMARK_RATIO", "PYTORCH_MPS_LOW_WATERMARK_RATIO")
                    .mapNotNull { name -> environment(name)?.takeIf { it.isNotBlank() }?.let { name to it } }.toMap(),
                runtime = value("runtime")?.let { JevaRuntime.valueOf(it.uppercase()) } ?: JevaRuntime.KOTLIN,
                worker = value("worker"),
                mlxMaxTokens = environment("TRIKESHED_MLX_MAX_TOKENS")?.let { requireNotNull(it.toIntOrNull()) { "Invalid MLX max tokens" } },
                mlxCheckpointLimitBytes = environment("TRIKESHED_MLX_CHECKPOINT_LIMIT_BYTES")?.let { requireNotNull(it.toLongOrNull()) { "Invalid MLX checkpoint limit" } },
                mlxMaxFootprintBytes = environment("TRIKESHED_MLX_MAX_FOOTPRINT_BYTES")?.let { requireNotNull(it.toLongOrNull()) { "Invalid MLX physical footprint limit" } },
                hostLimit = hostLimit,
                timeoutMs = value("timeout_ms")?.let { requireNotNull(it.toLongOrNull()) { "Invalid Jeva timeout_ms" } } ?: 600_000)
        }
    }
}
