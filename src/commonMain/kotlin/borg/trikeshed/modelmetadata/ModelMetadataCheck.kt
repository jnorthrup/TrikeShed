@file:OptIn(ExperimentalEncodingApi::class)

package borg.trikeshed.modelmetadata

import borg.trikeshed.job.sha256
import borg.trikeshed.parse.reify
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * The facts a host publishes about how it serves one model, read off a `/models` listing
 * item's `describedby` descriptor.
 */
data class ModelFacts(
    val model: String?,
    val layer: String?,
    val context: Int?,
    val output: Int?,
    val zeroCost: Boolean = false,
    val rateLimits: Map<*, *>? = null,
)

/** The outcome of one checker read: the facts when they verified, and every warning raised. */
data class ModelMetadataOutcome(
    val facts: ModelFacts?,
    val warnings: List<String>,
)

/**
 * Client checker for the models-metadata contract, C1–C5
 * (0xCopy/models-metadata `integrations/CONTRACT.md`): take the first
 * `application/json` `describedby` descriptor on the wanted listing item, decode its
 * inline `data`, verify `size` and `sha256:` digest over the exact bytes, then read
 * `limit.context` / `limit.output`, type-checking each. Any failure is a warning and a
 * null facts value — the caller behaves exactly as without the integration (C5).
 *
 * The schemas these bytes claim to follow travel as resources in
 * `modelmetadata/{facts,listing,benchmarks}.v0.json`, copied byte-exact.
 * A descriptor that carries only `urls` is reported, not fetched: this checker is a
 * pure function of the listing text (C2's fetch is the caller's transport decision).
 */
object ModelMetadataCheck {

    fun read(listingJson: String, wantedModel: String? = null): ModelMetadataOutcome {
        val warnings = mutableListOf<String>()
        fun warn(message: String): ModelMetadataOutcome {
            warnings += message
            return ModelMetadataOutcome(null, warnings)
        }

        val root = runCatching { reify(listingJson) }.getOrNull()
            ?: return warn("listing is not JSON")
        val items: List<*> = when (root) {
            is Map<*, *> -> root["data"] as? List<*> ?: emptyList<Any>()
            is List<*> -> root
            else -> emptyList<Any>()
        }
        val item = items.firstOrNull {
            wantedModel == null || (it as? Map<*, *>)?.get("id")?.toString() == wantedModel
        } as? Map<*, *> ?: return warn("model not in listing")

        val descriptors = item["describedby"] as? List<*> ?: emptyList<Any>()
        val descriptor = descriptors.firstOrNull {
            val media = (it as? Map<*, *>)?.get("mediaType")?.toString()?.split(';')?.firstOrNull()?.trim()
            media == "application/json" || media == "application/yaml"
        } as? Map<*, *> ?: return warn("no application/json describedby descriptor; behaving as without the integration")

        val mediaType = descriptor["mediaType"]?.toString()?.split(';')?.firstOrNull()?.trim()
        if (mediaType == "application/yaml") {
            return warn("yaml describedby descriptor needs a YAML reader here; ignored")
        }
        val data = descriptor["data"]?.toString().takeIf { !it.isNullOrBlank() }
            ?: return warn("descriptor is urls-only; fetch it with a short timeout and verify the same way (C2)")
        val raw = runCatching { Base64.decode(data) }.getOrNull()
            ?: return warn("bad base64 in describedby.data")
        val declaredSize = (descriptor["size"] as? Number)?.toLong()
        if (declaredSize != null && declaredSize != raw.size.toLong()) {
            return warn("size mismatch: descriptor says $declaredSize, bytes are ${raw.size}")
        }
        val actualDigest = "sha256:" + sha256(raw).toHex()
        val declaredDigest = descriptor["digest"]?.toString()
        if (declaredDigest != null && !declaredDigest.equals(actualDigest, ignoreCase = true)) {
            return warn("digest mismatch: descriptor says $declaredDigest, bytes hash to $actualDigest")
        }
        val factsRoot = runCatching { reify(raw.decodeToString()) }.getOrNull() as? Map<*, *>
            ?: return warn("facts bytes do not parse as a JSON object")

        val limit = factsRoot["limit"] as? Map<*, *>
        fun nonNegativeInt(key: String): Int? {
            val value = limit?.get(key) ?: return null
            val number = value as? Number
            val asDouble = number?.toDouble()
            if (asDouble == null || asDouble < 0.0 || asDouble % 1.0 != 0.0 || asDouble > Int.MAX_VALUE) {
                warnings += "limit.$key is not a non-negative integer: $value (ignored)"
                return null
            }
            return asDouble.toInt()
        }

        val facts = ModelFacts(
            model = item["id"]?.toString(),
            layer = factsRoot["layer"]?.toString(),
            context = nonNegativeInt("context"),
            output = nonNegativeInt("output"),
            zeroCost = declaredSize != null && declaredDigest != null && zeroCost(factsRoot["pricing"]),
            rateLimits = factsRoot["rate_limits"] as? Map<*, *>,
        )
        return ModelMetadataOutcome(facts, warnings)
    }

    private fun zeroCost(value: Any?): Boolean {
        val pricing = value as? Map<*, *> ?: return false
        // Admit only unconditional text rates; unfamiliar billing dimensions are not free evidence.
        if (pricing.keys.any { it !in setOf("billing", "currency", "tokens") }) return false
        val billing = pricing["billing"]
        if (billing != null && billing != "free" && billing != "metered") return false
        val tokens = pricing["tokens"] ?: return billing == "free"
        if (tokens !is Map<*, *>) return false
        fun zero(n: Any?) = n is Number && n.toDouble() == 0.0
        if (billing != "free" && (!zero(tokens["input"]) || !zero(tokens["output"]))) return false
        return tokens.all { (key, rate) -> when (key) {
            "per" -> rate is Number && rate.toDouble() >= 1
            "input", "output", "reasoning", "cache_read" -> zero(rate)
            "cache_write" -> rate is Map<*, *> && rate.values.all(::zero)
            else -> false
        } }
    }

    /** C4 precedence for the context window: user config, then host facts, then the bundled default. */
    fun effectiveContext(userConfigured: Int?, facts: ModelFacts?, bundledDefault: Int?): Int? =
        userConfigured ?: facts?.context ?: bundledDefault

    /** C4 precedence for the output cap: user config, then host facts, then the bundled default. */
    fun effectiveOutput(userConfigured: Int?, facts: ModelFacts?, bundledDefault: Int?): Int? =
        userConfigured ?: facts?.output ?: bundledDefault

    private fun ByteArray.toHex(): String =
        joinToString("") { byte -> byte.toInt().and(0xff).toString(16).padStart(2, '0') }
}
