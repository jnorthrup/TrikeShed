package borg.trikeshed.agent.keymux

import borg.trikeshed.agent.keymux.asString
import borg.trikeshed.agent.keymux.isFreeTier
import borg.trikeshed.agent.keymux.iterable
import borg.trikeshed.agent.keymux.toKeyPath
import borg.trikeshed.parse.reify
import borg.trikeshed.parse.jsonOf

import borg.trikeshed.htx.*
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.file.spi.FileOperations
import borg.trikeshed.userspace.nio.platform.spi.SystemOperations
import borg.trikeshed.userspace.reactor.MuxKeyEntry
import borg.trikeshed.userspace.reactor.MuxKeyStatus
import borg.trikeshed.userspace.reactor.MuxReactorElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.sync.withLock

/** Lazy iterable — delegates to Series.view, no eager size-N List. */
fun <T> Series<T>.iterable(): Iterable<T> = view

// ═══════════════════════════════════════════
// Type algebra
// ═══════════════════════════════════════════

typealias KeyId = String

data class LeaseMetadata(val leasedTo: String, val leaseExpiresAt: Long)

/** Dotted-path key: "llm.openai.key" → ["llm","openai","key"] */
typealias KeyPath = Series<String>

/** A resolved value: the value + which source produced it */
typealias KeyResult = Join<String?, String>   // value j sourceName

/** A binding: path joined to a lazy source */
typealias KeyBinding = Join<borg.trikeshed.agent.keymux.KeyPath, borg.trikeshed.agent.keymux.KeySource>

/** One consistent key/base_url answer from [borg.trikeshed.agent.keymux.KeyMux.resolveLlm] — never a mix of two different snapshots. */
internal class LlmResolution(val keyId: String?, val authKey: String?, val baseUrl: String)

/** NONE is an explicit endpoint policy: no credential source or default key is consulted. */
enum class LlmAuth { REQUIRED, NONE }

/** The mux itself: ordered bindings + resolver strategy */
typealias KeyMuxCore = Join<Series<borg.trikeshed.agent.keymux.KeyBinding>, borg.trikeshed.agent.keymux.KeyResolver>

fun borg.trikeshed.agent.keymux.KeyPath.asString(): String = view.joinToString(".")
fun String.toKeyPath(): borg.trikeshed.agent.keymux.KeyPath {
    // Provider/model identifiers are opaque: custom:api.loom.example and glm-5.3 are single identities.
    val field = substringAfterLast('.')
    if (startsWith("llm.") && field in setOf("key", "base_url") && lastIndexOf('.') > 4) {
        return s_["llm", substring(4, lastIndexOf('.')), field]
    }
    return split(".").toSeries()
}

// ═══════════════════════════════════════════
// Source algebra — sealed, each wraps platform/reactor effects
// ═══════════════════════════════════════════

sealed class KeySource {
    abstract val name: String
    abstract suspend fun read(path: borg.trikeshed.agent.keymux.KeyPath): String?
    abstract suspend fun write(path: borg.trikeshed.agent.keymux.KeyPath, value: String)
    open suspend fun invalidate() {}
}

// ── ENV source ──

class EnvSource(private val prefix: String = "") : borg.trikeshed.agent.keymux.KeySource() {
    override val name = "env"
    override suspend fun read(path: borg.trikeshed.agent.keymux.KeyPath): String? {
        val key = (if (prefix.isNotEmpty()) "$prefix." else "") + path.asString()
        return SystemOperations.default.getenv(key.uppercase().replace('.', '_'))
    }
    override suspend fun write(path: borg.trikeshed.agent.keymux.KeyPath, value: String) {
        throw UnsupportedOperationException("env source is read-only")
    }
}

/** Resolve one exact environment variable for an explicitly bound key path. */
class EnvVarSource(private val variable: String) : borg.trikeshed.agent.keymux.KeySource() {
    override val name = "env:$variable"
    override suspend fun read(path: borg.trikeshed.agent.keymux.KeyPath): String? = SystemOperations.default.getenv(variable)
    override suspend fun write(path: borg.trikeshed.agent.keymux.KeyPath, value: String) {
        throw UnsupportedOperationException("env source is read-only")
    }
}

// ── PERSIST source ──

class PersistSource(
    val root: String,
    val explicitFileOps: FileOperations? = null,
    private val codec: (ByteArray) -> Map<String, String> = { bytes ->
        val text = bytes.decodeToString()
        (reify(text) as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value.toString() } ?: emptyMap()
    },
    private val encode: (Map<String, String>) -> ByteArray = { m ->
        jsonOf(m).encodeToByteArray()
    }
) : borg.trikeshed.agent.keymux.KeySource() {
    override val name = "persist"

    private var cache: Map<String, String>? = null

    private suspend fun getFileOps(): FileOperations {
        return explicitFileOps
            ?: currentCoroutineContext()[FileOperations.Key]
            ?: error("No FileOperations found in coroutine context for PersistSource")
    }

    private suspend fun load(ops: FileOperations): Map<String, String> {
        val cached = cache
        if (cached != null) return cached
        val file = ops.resolvePath(root, "keymux.conf")
        val loaded = if (ops.exists(file)) {
            codec(ops.readAllBytes(file))
        } else {
            emptyMap()
        }
        cache = loaded
        return loaded
    }

    private suspend fun flush(ops: FileOperations, m: Map<String, String>) {
        cache = null
        ops.mkdirs(root)
        val file = ops.resolvePath(root, "keymux.conf")
        ops.write(file, encode(m))
    }

    override suspend fun read(path: borg.trikeshed.agent.keymux.KeyPath): String? {
        val ops = getFileOps()
        return load(ops)[path.asString()]
    }

    override suspend fun write(path: borg.trikeshed.agent.keymux.KeyPath, value: String) {
        val ops = getFileOps()
        flush(ops, load(ops) + (path.asString() to value))
    }

    override suspend fun invalidate() {
        cache = null
    }

    /**
     * Read the whole persisted map WITH THIS SOURCE'S CODEC. KeyMux.rotate() must not
     * use the legacy k=v line reader — write() persists JSON, so a line-codec read
     * sees zero candidates and rotation silently no-ops (found by the K7 gate).
     */
    internal suspend fun readAll(ops: FileOperations): Map<String, String> = load(ops)
}

private fun defaultCodecRead(bytes: ByteArray): Map<String, String> {
    val text = bytes.decodeToString()
    return text.lineSequence()
        .filter { it.contains('=') && !it.startsWith('#') }
        .associate { val (k, v) = it.split('=', limit = 2); k.trim() to v.trim() }
}

private fun defaultCodecWrite(m: Map<String, String>): ByteArray {
    val text = m.entries.joinToString("\n") { "${it.key}=${it.value}" }
    return text.encodeToByteArray()
}

// ── API source ──

class ApiSource(
    private val baseUrl: String,
    private val headers: Series<Twin<String>> = 0 j { throw IndexOutOfBoundsException() },
    private val explicitHtx: HtxElement? = null
) : borg.trikeshed.agent.keymux.KeySource() {
    override val name = "api"

    private suspend fun getHtx(): HtxElement {
        return explicitHtx
            ?: currentCoroutineContext()[HtxKey]
            ?: error("No HtxKey found in coroutine context for ApiSource")
    }

    override suspend fun read(path: borg.trikeshed.agent.keymux.KeyPath): String? {
        val htx = getHtx()
        val url = "$baseUrl/${path.asString()}"
        val htxHeaders = htxHeaders(*headers.toArray())
        val req = parseHtxRequest(url = url, method = HtxMethod.GET).copy(headers = htxHeaders)
        val resp = htx.request(req)
        if (resp.status != 200) return null
        return resp.body.toArray().decodeToString().trim().ifEmpty { null }
    }

    override suspend fun write(path: borg.trikeshed.agent.keymux.KeyPath, value: String) {
        val htx = getHtx()
        val url = "$baseUrl/${path.asString()}"
        val htxHeaders = htxHeaders(*headers.toArray())
        val req = parseHtxRequest(
            url = url,
            method = HtxMethod.PUT,
            body = ByteSeries(value.encodeToByteArray())
        ).copy(headers = htxHeaders)
        htx.request(req)
    }
}

// ── REACTOR source ──

class ReactorSource(
    private val explicitReactor: MuxReactorElement? = null
) : borg.trikeshed.agent.keymux.KeySource() {
    override val name = "reactor"

    private suspend fun getReactor(): MuxReactorElement {
        return explicitReactor
            ?: currentCoroutineContext()[MuxReactorElement.Key]
            ?: error("No MuxReactorElement found in coroutine context for ReactorSource")
    }

    override suspend fun read(path: borg.trikeshed.agent.keymux.KeyPath): String? {
        val r = getReactor()
        val keyStr = path.asString()
        if (!keyStr.startsWith("llm.") || !keyStr.endsWith(".key")) return null
        val identifier = keyStr.removePrefix("llm.").removeSuffix(".key")
        val keys = r.flowState.value.keys
        if (identifier == "default") {
            return keys.firstOrNull { it.status == MuxKeyStatus.ACTIVE }?.keyId
        }
        val match = keys.firstOrNull { it.status == MuxKeyStatus.ACTIVE && (it.lastModel == identifier || it.provider == identifier) }
            ?: keys.firstOrNull { it.status == MuxKeyStatus.ACTIVE }
        return match?.keyId
    }

    override suspend fun write(path: borg.trikeshed.agent.keymux.KeyPath, value: String) {
        throw UnsupportedOperationException("reactor source is read-only")
    }
}

// ── FIXED source ──

class FixedKeySource(
    private val fixedValue: String,
    override val name: String = "fixed",
) : borg.trikeshed.agent.keymux.KeySource() {
    override suspend fun read(path: borg.trikeshed.agent.keymux.KeyPath): String? = fixedValue
    override suspend fun write(path: borg.trikeshed.agent.keymux.KeyPath, value: String) {
        throw UnsupportedOperationException("fixed source is read-only")
    }
}

// ── PIN OVERLAY source — atomically-swappable pin layer, one binding, one identity ──

/**
 * A pin's provider/base_url plus WHERE to resolve its secret — never the
 * secret itself. [keyDelegate] must not be the [borg.trikeshed.agent.keymux.KeyMux] this overlay is
 * bound into (would recurse through [borg.trikeshed.agent.keymux.PinOverlaySource.read]).
 */
data class PinBinding(
    val provider: String,
    val baseUrl: String,
    val keyDelegate: borg.trikeshed.agent.keymux.KeyMux,
    val keyId: String,
)

private class PinSnapshotSource(
    private val pin: borg.trikeshed.agent.keymux.PinBinding?,
    override val name: String,
) : borg.trikeshed.agent.keymux.KeySource() {
    override suspend fun read(path: borg.trikeshed.agent.keymux.KeyPath): String? {
        val binding = pin ?: return null
        return when (path.asString()) {
            "llm.${binding.provider}.key" -> binding.keyDelegate.get(binding.keyId)
            "llm.${binding.provider}.base_url" -> binding.baseUrl
            else -> null
        }
    }

    override suspend fun write(path: borg.trikeshed.agent.keymux.KeyPath, value: String) =
        throw UnsupportedOperationException("session binding is read-only")
}

/**
 * Holds one atomically-replaceable [borg.trikeshed.agent.keymux.PinBinding] (e.g. the Hermes default
 * provider) so it can be refreshed without ever constructing a new [borg.trikeshed.agent.keymux.KeyMux]
 * — [borg.trikeshed.agent.keymux.KeyMux.withBinding] returns a new instance, which breaks the
 * `mux.keyMux === element.keyMux()` identity [MuxReactorElement.modelMux]
 * requires. The secret is resolved lazily in [read], from [keyDelegate]; no
 * caller ever holds the raw value. [setPin] replaces the whole binding, so
 * switching the pinned provider cannot leave a stale entry behind.
 */
class PinOverlaySource(override val name: String = "hermes-pin") : borg.trikeshed.agent.keymux.KeySource() {
    private val lock = kotlinx.coroutines.sync.Mutex()
    private var binding: borg.trikeshed.agent.keymux.PinBinding? = null

    suspend fun setPin(binding: borg.trikeshed.agent.keymux.PinBinding) {
        lock.withLock { this.binding = binding }
    }

    suspend fun clearPin() {
        lock.withLock { binding = null }
    }

    /** One atomic read of the current binding — the caller must reuse it for every field it needs. */
    suspend fun snapshotPin(): borg.trikeshed.agent.keymux.PinBinding? = lock.withLock { binding }

    override suspend fun read(path: borg.trikeshed.agent.keymux.KeyPath): String? {
        val b = lock.withLock { binding } ?: return null
        return when (path.asString()) {
            "llm.${b.provider}.key" -> b.keyDelegate.get(b.keyId)
            "llm.${b.provider}.base_url" -> b.baseUrl
            else -> null
        }
    }

    override suspend fun write(path: borg.trikeshed.agent.keymux.KeyPath, value: String) {
        throw UnsupportedOperationException("pin overlay source is read-only")
    }

    /** Refreshes the delegate's cache only — the pin binding itself survives a watcher tick with no config change. */
    override suspend fun invalidate() {
        lock.withLock { binding }?.keyDelegate?.invalidate()
    }
}

// ── CACHED source — TTL-based cache wrapping any other source ──

/**
 * Wraps any [borg.trikeshed.agent.keymux.KeySource] with TTL-based in-memory caching.
 * Model listings and provider keys change infrequently — caching for [ttlMs]
 * (default 24 hours) avoids re-resolving env/persist/API on every chat call.
 *
 * Thread-safe via [Mutex] (every method here is already `suspend`), not JVM
 * `synchronized`/`ConcurrentHashMap` — this stays a legal commonMain
 * `KeySource`, compiling for JVM, JS, and Wasm from one source.
 */
class CachedKeySource(
    private val delegate: borg.trikeshed.agent.keymux.KeySource,
    override val name: String = "cached:${delegate.name}",
    private val ttlMs: Long = 24 * 60 * 60 * 1000L, // 24 hours
) : borg.trikeshed.agent.keymux.KeySource() {
    private data class Entry(val value: String?, val resolvedAt: Long)

    private val lock = kotlinx.coroutines.sync.Mutex()
    private val cache = mutableMapOf<String, Entry>()

    private fun nowMs(): Long = kotlinx.datetime.Clock.System.now().toEpochMilliseconds()

    override suspend fun read(path: borg.trikeshed.agent.keymux.KeyPath): String? {
        val key = path.asString()
        val now = nowMs()
        lock.withLock { cache[key] }?.let { entry ->
            if (now - entry.resolvedAt < ttlMs) return entry.value
        }
        val value = delegate.read(path)
        lock.withLock { cache[key] = Entry(value, now) }
        return value
    }

    override suspend fun write(path: borg.trikeshed.agent.keymux.KeyPath, value: String) {
        delegate.write(path, value)
        lock.withLock { cache.remove(path.asString()) }
    }

    override suspend fun invalidate() {
        lock.withLock { cache.clear() }
        delegate.invalidate()
    }

    /** Evict entries older than [ageMs]. Useful for selective refresh. */
    suspend fun evictStale(ageMs: Long = ttlMs) {
        val now = nowMs()
        lock.withLock { cache.entries.retainAll { now - it.value.resolvedAt < ageMs } }
    }
}

// ── TEST source ──

class TestKeySource(
    override val name: String = "test",
    var value: String? = "sk-test"
) : borg.trikeshed.agent.keymux.KeySource() {
    override suspend fun read(path: borg.trikeshed.agent.keymux.KeyPath): String? = value
    override suspend fun write(path: borg.trikeshed.agent.keymux.KeyPath, value: String) {
        this.value = value
    }
}

// ═══════════════════════════════════════════
// Utilities
// ═══════════════════════════════════════════

/**
 * Determines whether a [path] matches a [pattern] containing variables.
 *
 * Paths are matched segment by segment, separated by `/`. A pattern segment starting
 * with `:` acts as a variable and matches any corresponding segment in the path.
 * Exact equality is required for all other segments. The paths must have the same number of segments.
 *
 * **Examples:**
 * - `pathMatch("api/users", "api/users")` returns `true`
 * - `pathMatch("api/users", "api/users/")` returns `false` (length mismatch due to trailing slash)
 * - `pathMatch("api/users", "API/users")` returns `false` (case-sensitive)
 * - `pathMatch("users/:id/profile", "users/123/profile")` returns `true`
 * - `pathMatch("users/:id/profile", "users/123/settings")` returns `false`
 * - `pathMatch("api//users", "api/users")` returns `false` (malformed consecutive slashes not normalized)
 */
fun pathMatch(pattern: String, path: String): Boolean {
    val patternParts = pattern.split("/")
    val pathParts = path.split("/")
    if (patternParts.size != pathParts.size) return false
    for (i in patternParts.indices) {
        if (patternParts[i].startsWith(":")) continue
        if (patternParts[i] != pathParts[i]) return false
    }
    return true
}

// ═══════════════════════════════════════════
// Free-tier Projection
// ═══════════════════════════════════════════

val MuxKeyEntry.isFreeTier: Boolean
    get() = provider.contains("free", ignoreCase = true) || label.contains("free", ignoreCase = true)

class FreeTierKeyProjection(private val base: Series<MuxKeyEntry>) : Sequence<MuxKeyEntry> {
    private var cursor: Int = 0

    fun nextFreeKey(excluding: Series<String> = emptySeries()): MuxKeyEntry? {
        while (cursor < base.size) {
            val key = base[cursor]
            cursor++
            if (key.isFreeTier && key.status == MuxKeyStatus.ACTIVE) {
                var isExcluded = false
                for (ex in excluding.iterable()) {
                    if (ex == key.keyId) {
                        isExcluded = true
                        break
                    }
                }
                if (!isExcluded) return key
            }
        }
        return null
    }

    override fun iterator(): Iterator<MuxKeyEntry> = object : Iterator<MuxKeyEntry> {
        private var nextElement: MuxKeyEntry? = null

        private fun advance() {
            if (nextElement == null) {
                nextElement = nextFreeKey()
            }
        }

        override fun hasNext(): Boolean {
            advance()
            return nextElement != null
        }

        override fun next(): MuxKeyEntry {
            if (!hasNext()) throw NoSuchElementException()
            val result = nextElement!!
            nextElement = null
            return result
        }
    }
}

fun Series<MuxKeyEntry>.freeTierProjection(): borg.trikeshed.agent.keymux.FreeTierKeyProjection =
    borg.trikeshed.agent.keymux.FreeTierKeyProjection(this)

// ═══════════════════════════════════════════
// Resolver — first-wins precedence across sources
// ═══════════════════════════════════════════

interface KeyResolver {
    suspend fun resolve(bindings: Series<borg.trikeshed.agent.keymux.KeyBinding>, path: borg.trikeshed.agent.keymux.KeyPath): borg.trikeshed.agent.keymux.KeyResult
}

object FirstWinsResolver : borg.trikeshed.agent.keymux.KeyResolver {
    override suspend fun resolve(bindings: Series<borg.trikeshed.agent.keymux.KeyBinding>, path: borg.trikeshed.agent.keymux.KeyPath): borg.trikeshed.agent.keymux.KeyResult =
        (0 until bindings.size).firstNotNullOfOrNull { i ->
            val (p, src) = bindings[i]
            if (pathMatch(p, path)) src.read(path)?.let { it j src.name } else null
        } ?: (null j "none")

    /**
     * Determines whether a [query] path matches a [binding] path containing wildcards.
     *
     * Paths are matched segment by segment. A binding segment of `*` acts as a single-segment wildcard.
     * Exact equality is required for all other segments. The paths must have the same number of segments.
     *
     * **Examples:**
     * - `pathMatch("api.*".toKeyPath(), "api.users".toKeyPath())` returns `true`
     * - `pathMatch("api.users.*".toKeyPath(), "api.users".toKeyPath())` returns `false` (length mismatch)
     * - `pathMatch("api.users".toKeyPath(), "API.users".toKeyPath())` returns `false` (case-sensitive)
     * - `pathMatch("users.*.profile".toKeyPath(), "users.123.profile".toKeyPath())` returns `true`
     */
    private fun pathMatch(binding: borg.trikeshed.agent.keymux.KeyPath, query: borg.trikeshed.agent.keymux.KeyPath): Boolean {
        // A bare "*" binding is the global fallback — env()/persist()/api()/reactor()/
        // harness() all bind it. Before this arm, ["*"] only matched single-segment
        // queries, so `KeyMux { env() }` never answered "llm.<provider>.key" and the
        // daemon's env lane was dead for every modelmux path.
        if (binding.size == 1 && binding[0] == "*") return true
        if (binding.size != query.size) return false
        return (0 until binding.size).all { i ->
            binding[i] == "*" || binding[i] == query[i]
        }
    }
}

// ═══════════════════════════════════════════
// KeyMux — the KMP surface
// ═══════════════════════════════════════════

class KeyMux constructor(
    private val core: borg.trikeshed.agent.keymux.KeyMuxCore
) {
    private val bindings: Series<borg.trikeshed.agent.keymux.KeyBinding> get() = core.a
    private val resolver: borg.trikeshed.agent.keymux.KeyResolver get() = core.b

    // Single-writer invariant: mutable map stays as private backing, modified by reactor/test
    private val leaseBacking = mutableMapOf<borg.trikeshed.agent.keymux.KeyId, borg.trikeshed.agent.keymux.LeaseMetadata>()
    
    // Visit counter to verify laziness in tests
    internal var leaseVisits = 0

    // Test-only setter since reactor mutation is not fully mocked here
    internal fun setLeaseForTest(keyId: borg.trikeshed.agent.keymux.KeyId, metadata: borg.trikeshed.agent.keymux.LeaseMetadata) {
        leaseBacking[keyId] = metadata
    }

    /** Lease-view API returning Series2<KeyId, LeaseMetadata> — lazy, no copying, Join not Pair. */
    val activeLeases: Series2<borg.trikeshed.agent.keymux.KeyId, borg.trikeshed.agent.keymux.LeaseMetadata> get() = leaseBacking.size j { i ->
        leaseVisits++
        val entry = leaseBacking.entries.elementAt(i)
        entry.key j entry.value
    }

    /** Each binding's path and the name of its source, in precedence order: where this mux looks, never what it finds. */
    val sources: Series2<String, String> get() = bindings α { (path, source) -> path.asString() j source.name }

    companion object {
        operator fun invoke(block: borg.trikeshed.agent.keymux.KeyMuxBuilder.() -> Unit): KeyMux =
            borg.trikeshed.agent.keymux.KeyMuxBuilder().apply(block).build()
    }

    suspend fun get(key: String): String? {
        if (!key.startsWith("llm.") && ':' in key) {
            for ((_, source) in bindings.view) if (source is borg.trikeshed.agent.keymux.HermesCredentialSource) {
                source.credential(key)?.let { return it }
            }
        }
        return resolver.resolve(bindings, key.toKeyPath()).a
    }

    suspend fun getWithSource(key: String): borg.trikeshed.agent.keymux.KeyResult = resolver.resolve(bindings, key.toKeyPath())

    /**
     * One chat call's key + base_url, resolved from a SINGLE immutable pin
     * snapshot — [borg.trikeshed.agent.keymux.PinOverlaySource.read] answers key and base_url as two
     * independent calls, and a [borg.trikeshed.agent.keymux.PinOverlaySource.setPin] racing between them
     * can pair an old secret with a new destination. [resolveLlm] takes the
     * overlay's binding once via [borg.trikeshed.agent.keymux.PinOverlaySource.snapshotPin] and reuses it
     * for both fields; everything else falls through the ordinary
     * first-wins precedence [get] uses. REQUIRED returns null when no key resolves;
     * NONE uses only the explicit destination and never touches credential sources.
     */
    internal suspend fun resolveLlm(
        modelId: String,
        providerTag: String?,
        fallbackBaseUrl: String,
        auth: borg.trikeshed.agent.keymux.LlmAuth = borg.trikeshed.agent.keymux.LlmAuth.REQUIRED,
        providerOnly: Boolean = false,
    ): borg.trikeshed.agent.keymux.LlmResolution? {
        if (providerOnly && auth != borg.trikeshed.agent.keymux.LlmAuth.REQUIRED) return null
        if (auth == borg.trikeshed.agent.keymux.LlmAuth.NONE) return borg.trikeshed.agent.keymux.LlmResolution(
            null,
            null,
            fallbackBaseUrl
        )
        val pins = mutableMapOf<borg.trikeshed.agent.keymux.PinOverlaySource, borg.trikeshed.agent.keymux.PinBinding?>()
        val pools = mutableMapOf<borg.trikeshed.agent.keymux.HermesCredentialSource, borg.trikeshed.agent.keymux.HermesCredentialSnapshot>()
        val snapshot = bindings.view.map { binding ->
            val source = binding.b
            when (source) {
                is borg.trikeshed.agent.keymux.PinOverlaySource -> {
                    if (!pins.containsKey(source)) pins[source] = source.snapshotPin()
                    binding.a j borg.trikeshed.agent.keymux.PinSnapshotSource(
                        pins[source],
                        source.name
                    )
                }
                is borg.trikeshed.agent.keymux.HermesCredentialSource -> {
                    val pool = pools[source] ?: source.snapshot().also { pools[source] = it }
                    binding.a j pool
                }
                else -> binding
            }
        }.toSeries()
        suspend fun read(path: String): String? = resolver.resolve(snapshot, path.toKeyPath()).a
        val prefixes = if (providerOnly) listOf("llm." + requireNotNull(providerTag) { "Provider identity required" })
            else listOfNotNull(providerTag?.let { "llm.$it" }, "llm.$modelId", "llm.default")
        val key = prefixes.firstNotNullOfOrNull { prefix ->
            val resolved = resolver.resolve(snapshot, "$prefix.key".toKeyPath())
            resolved.a?.let { secret ->
                val pool = pools.values.firstOrNull { it.name == resolved.b }?.credentials?.get(prefix.removePrefix("llm."))
                val pin = pins.entries.firstOrNull {
                    it.key.name == resolved.b && it.value?.provider == prefix.removePrefix("llm.")
                }?.value
                (pool?.keyId ?: pin?.keyId ?: "$prefix.key") j (secret j (pool?.baseUrl ?: pin?.baseUrl))
            }
        }
            ?: return null
        val base = key.b.b ?: prefixes.firstNotNullOfOrNull { read("$it.base_url") } ?: fallbackBaseUrl
        return borg.trikeshed.agent.keymux.LlmResolution(
            keyId = key.a,
            authKey = key.b.a,
            baseUrl = base
        )
    }

    /** Prepend one binding without copying or mutating the inherited source chain. */
    fun withBinding(path: String, source: borg.trikeshed.agent.keymux.KeySource): KeyMux {
        val binding = path.toKeyPath() j source
        val inherited = bindings
        val expanded: Series<borg.trikeshed.agent.keymux.KeyBinding> = (inherited.size + 1) j { i: Int ->
            if (i == 0) binding else inherited[i - 1]
        }
        return KeyMux(expanded j resolver)
    }

    suspend fun set(key: String, value: String) {
        val path = key.toKeyPath()
        for ((p, src) in bindings.view) {
            if (pathMatch(p, path)) {
                try { src.write(path, value); return } catch (_: UnsupportedOperationException) { /* skip read-only */ }
            }
        }
        error("no writable source for key: $key")
    }

    /**
     * Rotate to the next credential for [key] in persistent storage.
     *
     * Jules API calls consume quota; when a 429 fires the next key is used.
     * Rotation cycles through the `persist` source (keymux.conf): each entry
     * after the current one becomes the new value.  If no persist source holds
     * the key, this is a no-op and the current binding is retained.
     *
     * @return the new value after rotation, or null if no next value existed
     */
    suspend fun rotate(
        key: String,
        resetAtMs: Long = kotlinx.datetime.Clock.System.now().toEpochMilliseconds() + 60_000L,
    ): String? {
        for ((_, source) in bindings.view) {
            if (source is borg.trikeshed.agent.keymux.HermesCredentialSource && source.exhaust(key, resetAtMs)) return null
        }
        val path = key.toKeyPath()
        val keyStr = key
        // Find all PersistSource instances that have this key
        val candidates = mutableListOf<Pair<borg.trikeshed.agent.keymux.PersistSource, String>>()
        for ((p, src) in bindings.view) {
            if (src is borg.trikeshed.agent.keymux.PersistSource && pathMatch(p, path)) {
                val ops = src.explicitFileOps
                    ?: currentCoroutineContext()[FileOperations.Key]
                    ?: continue
                val file = ops.resolvePath(src.root, "keymux.conf")
                if (!ops.exists(file)) continue
                val map = src.readAll(ops) // the source's own codec — not the legacy line reader
                map[keyStr]?.let { candidates.add(src to it) }
            }
        }
        if (candidates.isEmpty()) {
            println("[KEYMUX] rotate($keyStr): no persist source has this key; retaining current value")
            return null
        }
        // Rotate: the second candidate becomes the new value for all
        val nextValue = candidates.getOrNull(1)?.second ?: candidates[0].second
        for ((src, _) in candidates) {
            src.invalidate()
        }
        for ((p, src) in bindings.view) {
            if (src is borg.trikeshed.agent.keymux.PersistSource && pathMatch(p, path)) {
                try {
                    src.write(path, nextValue)
                    src.invalidate()
                    return nextValue
                } catch (_: UnsupportedOperationException) { /* skip */ }
            }
        }
        return null
    }

    suspend fun list(prefix: String): Series<Join<String, String>> =
        listRaw(prefix).let { s -> s.size j { i -> s[i].a j (s[i].b ?: "") } }

    fun watch(prefix: String = ""): Flow<Join<String, String>> = emptyFlow()

    suspend fun invalidate() {
        for ((_, src) in bindings.view) {
            src.invalidate()
        }
    }

    /**
     * Determines whether a [query] path matches a [binding] path prefix containing wildcards.
     *
     * Matches segment by segment. A binding segment of `*` acts as a single-segment wildcard.
     * The [query] path must have at least as many segments as the [binding] path. Any trailing
     * segments in the [query] beyond the length of the [binding] are ignored.
     *
     * **Examples:**
     * - `pathMatch("api.*".toKeyPath(), "api.users".toKeyPath())` returns `true`
     * - `pathMatch("api.users".toKeyPath(), "api.users.list".toKeyPath())` returns `true`
     * - `pathMatch("api.users.*".toKeyPath(), "api.users".toKeyPath())` returns `false` (binding is longer)
     * - `pathMatch("api".toKeyPath(), "api".toKeyPath())` returns `true`
     */
    private fun pathMatch(binding: borg.trikeshed.agent.keymux.KeyPath, query: borg.trikeshed.agent.keymux.KeyPath): Boolean {
        if (binding.size > query.size) return false
        return binding.view.withIndex().all { (i, seg) -> seg == "*" || seg == query[i] }
    }

    private suspend fun listRaw(prefix: String): Series<Join<String, String?>> {
        val results = mutableListOf<Join<String, String?>>()
        for ((_, src) in bindings.view) {
            if (src is borg.trikeshed.agent.keymux.PersistSource) {
                val fileOps = src.explicitFileOps
                    ?: currentCoroutineContext()[FileOperations.Key]
                    ?: continue
                val file = fileOps.resolvePath(src.root, "keymux.conf")
                if (!fileOps.exists(file)) continue
                val map = src.readAll(fileOps) // source's own codec (JSON), matching write()
                // Segments, not a raw substring: a bare trailing "." (e.g. "llm.") or an
                // empty prefix must not become a literal "" segment requiring an empty
                // key segment to match — drop empty segments so "llm." == "llm" and "" == match-all.
                val prefixPath = prefix.split(".").filter { it.isNotEmpty() }.toSeries()
                map.filter { pathMatch(prefixPath, it.key.toKeyPath()) }.forEach { (k, v) ->
                    results.add(k j v)
                }
            }
        }
        return results.toSeries()
    }
}

class KeyMuxBuilder {
    private val sources = mutableListOf<Join<borg.trikeshed.agent.keymux.KeyPath, borg.trikeshed.agent.keymux.KeySource>>()

    fun env(prefix: String = ""): KeyMuxBuilder = apply {
        sources.add("*".toKeyPath() j borg.trikeshed.agent.keymux.EnvSource(prefix))
    }

    fun persist(root: String): KeyMuxBuilder = apply {
        sources.add("*".toKeyPath() j borg.trikeshed.agent.keymux.PersistSource(root))
    }

    fun api(baseUrl: String, vararg hdrs: Pair<String, String>): KeyMuxBuilder = apply {
        val h = hdrs.size j { i: Int -> hdrs[i].first j hdrs[i].second }
        sources.add("*".toKeyPath() j borg.trikeshed.agent.keymux.ApiSource(baseUrl, h))
    }

    fun reactor(): KeyMuxBuilder = apply {
        sources.add("*".toKeyPath() j borg.trikeshed.agent.keymux.ReactorSource())
    }

    fun bind(prefix: String, source: borg.trikeshed.agent.keymux.KeySource): KeyMuxBuilder = apply {
        sources.add(prefix.toKeyPath() j source)
    }

    /** Wrap the next-added source with [borg.trikeshed.agent.keymux.CachedKeySource] for24-hour TTL caching. */
    fun cached(prefix: String, source: borg.trikeshed.agent.keymux.KeySource, ttlMs: Long = 24 * 60 * 60 * 1000L): KeyMuxBuilder = apply {
        sources.add(prefix.toKeyPath() j borg.trikeshed.agent.keymux.CachedKeySource(
            source,
            ttlMs = ttlMs
        )
        )
    }

    fun build(): borg.trikeshed.agent.keymux.KeyMux {
        val bindings: Series<borg.trikeshed.agent.keymux.KeyBinding> = sources.toSeries()
        return borg.trikeshed.agent.keymux.KeyMux(bindings j borg.trikeshed.agent.keymux.FirstWinsResolver)
    }
}
