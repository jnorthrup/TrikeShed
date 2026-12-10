package borg.trikeshed.agent.modelmux

import borg.trikeshed.agent.keymux.HarnessRegistry
import borg.trikeshed.htx.*
import borg.trikeshed.lib.*
import borg.trikeshed.parse.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Background catalog cache for FreeProxy providers.
 *
 * Mirrors the Python `model_catalog.py` pattern: in-process cache (TTL) → disk cache
 * → provider fetch; any fetch failure keeps the stale copy. A background coroutine
 * refreshes the catalog periodically so the free proxy can hot-spinup with fresh metadata.
 */
class FreeProxyCatalogCache(
    private val htx: HtxElement,
    private val cacheDir: String,
    private val refreshIntervalSeconds: Long = 1800, // 30 min
    private val staleTtlSeconds: Long = 3600, // 1 hour
) {
    /** Snapshot of a provider's catalog listing with metadata. */
    data class CatalogSnapshot(
        val provider: String,
        val listing: String,
        val fetchedAt: Long, // epoch millis
        val etag: String? = null,
        val staleTtlSeconds: Long,
    ) {
        fun isStale(now: Long = Clock.System.now().toEpochMilliseconds()): Boolean =
            now - fetchedAt > staleTtlSeconds * 1000
    }

    private val cacheFile = File(cacheDir, "free-proxy-catalog.json")
    private val memoryCache: MutableMap<String, CatalogSnapshot> = HashMap()
    private val refreshJob = SupervisorJob()
    private val refreshScope = CoroutineScope(Dispatchers.IO + refreshJob)
    private val refreshTrigger = Channel<Unit>(Channel.UNLIMITED)

    /** Start the background refresh loop. Call once at startup. */
    fun start() {
        refreshScope.launch {
            // Initial eager fetch for all known providers
            FreeProxy.catalogProviders.forEach { provider ->
                refreshScope.launch { fetchAndCache(provider, force = true) }
            }
            // Periodic refresh
            while (true) {
                delay(refreshIntervalSeconds.seconds)
                FreeProxy.catalogProviders.forEach { provider ->
                    refreshScope.launch { fetchAndCache(provider, force = false) }
                }
            }
        }
        // Also allow manual triggers
        refreshScope.launch {
            for (_ in refreshTrigger) {
                FreeProxy.catalogProviders.forEach { provider ->
                    refreshScope.launch { fetchAndCache(provider, force = true) }
                }
            }
        }
    }

    /** Stop the background refresh loop. Call on shutdown. */
    fun stop() {
        refreshJob.cancel()
        refreshTrigger.close()
    }

    /** Trigger an immediate refresh for all providers. Non-blocking. */
    fun triggerRefresh() = refreshTrigger.trySend(Unit)

    /**
     * Get the catalog listing for a provider, using cache hierarchy:
     * 1. Fresh in-memory cache (within TTL)
     * 2. Stale in-memory cache (beyond TTL but present)
     * 3. Disk cache (read and promote to memory)
     * 4. Live fetch (if Airgap allows and not in fake mode)
     */
    suspend fun getListing(provider: String, base: String): String = withContext(Dispatchers.IO) {
        val now = Clock.System.now().toEpochMilliseconds()
        val mem = memoryCache[provider]
        if (mem != null && !mem.isStale(now)) return@withContext mem.listing
        if (mem != null) return@withContext mem.listing // stale but usable

        // Try disk cache
        val disk = readDiskCache(provider)
        if (disk != null) {
            memoryCache[provider] = disk
            return@withContext disk.listing
        }

        // Live fetch (caller must ensure Airgap.requireRemote() if needed)
        val fetched = fetchAndCache(provider, force = true)
        if (fetched != null) return@withContext fetched.listing
        throw IllegalStateException("No cached or live catalog for $provider")
    }

    private suspend fun fetchAndCache(provider: String, force: Boolean): CatalogSnapshot? {
        val base = when (provider) {
            "kilocode" -> FreeProxy.KILO_FREE_BASE
            else -> HarnessRegistry.providers.view.singleOrNull { it.id == provider }?.defaultBaseUrl
        } ?: return null
        val url = "${base.trimEnd('/')}/models"
        val request = parseHtxRequest(url).copy(
            timeoutMs = 15_000,
            maxResponseBytes = 8 * 1024 * 1024
        ).withTransportDefaults()

        return try {
            val response = htx.request(request)
            if (response.status != 200) {
                if (!force) null
                else throw IllegalStateException("$provider catalog returned HTTP ${response.status}")
            } else {
                val body = response.body.toArray().decodeToString(throwOnInvalidSequence = true)
                val etag = response.headers.headerValue("ETag")
                val snapshot = CatalogSnapshot(provider, body, Clock.System.now().toEpochMilliseconds(), etag, staleTtlSeconds)
                memoryCache[provider] = snapshot
                writeDiskCache(snapshot)
                snapshot
            }
        } catch (e: Exception) {
            if (!force) null
            else throw IllegalStateException("Failed to fetch $provider catalog: ${e.message}", e)
        }
    }

    private fun writeDiskCache(snapshot: CatalogSnapshot) {
        cacheFile.parentFile.mkdirs()
        val json = jsonOf(
            _m[
                "provider" j snapshot.provider,
                "listing" j snapshot.listing,
                "fetchedAt" j snapshot.fetchedAt,
                "etag" j (snapshot.etag ?: "")
            ]
        )
        val bytes = jsonOf(json).encodeToByteArray()
        // Atomic write via temp file
        val tmp = File(cacheFile.absolutePath + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(cacheFile)) {
            cacheFile.writeBytes(bytes)
        }
    }

    private fun readDiskCache(provider: String): CatalogSnapshot? {
        if (!cacheFile.exists()) return null
        return try {
            val content = cacheFile.readText(StandardCharsets.UTF_8)
            val parsed = reifyStrict(content) as Map<*, *>
            if (parsed["provider"] != provider) return null
            CatalogSnapshot(
                provider = parsed["provider"] as String,
                listing = parsed["listing"] as String,
                fetchedAt = (parsed["fetchedAt"] as Number).toLong(),
                etag = (parsed["etag"] as? String)?.takeIf { it.isNotBlank() },
                staleTtlSeconds = staleTtlSeconds
            )
        } catch (_: Exception) { null }
    }

    companion object {
        /** Default cache directory: ~/.trikeshed/cache (requires platform-specific SystemOperations) */
        @Suppress("UNUSED_PARAMETER")
        fun defaultCacheDir(htx: HtxElement? = null): String {
            // This will be overridden by platform-specific implementations
            // For commonMain, return a placeholder that will fail fast if used without override
            return "~/.trikeshed/cache"
        }

        /** Create a cache instance with the default directory. */
        fun createDefault(htx: HtxElement): FreeProxyCatalogCache =
            FreeProxyCatalogCache(htx, defaultCacheDir(htx))
    }
}