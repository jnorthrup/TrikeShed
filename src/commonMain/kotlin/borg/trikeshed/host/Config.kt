package borg.trikeshed.host

/**
 * One configuration root: a place settings come from. [locator] is opaque text - a store path, a
 * checkout, a profile - until a host binding resolves it; [trusted] is the user's answer about the
 * folder, as a0lite's `trust.json` holds it; [values] is what the root's `config.json` says.
 */
data class ConfigRoot(
    val locator: String,
    val trusted: Boolean = true,
    val values: Map<String, String> = emptyMap(),
)

/**
 * The roots of one host, closest first. Only trusted roots are read; a root that is closer wins
 * for the keys it holds, and a farther root still supplies the rest.
 */
class ConfigRoots(val roots: List<ConfigRoot>) {
    fun settings(): Settings = Settings(roots)

    /** The root settings are saved to: the closest trusted one. */
    fun closest(): ConfigRoot? = roots.firstOrNull { it.trusted }
}

/**
 * Settings merged from several roots, closest first. Values are text; a binding that knows a
 * format parses them. The merge is per key, so a closer root that sets one key leaves the others.
 */
class Settings(roots: List<ConfigRoot>) {
    private val layers: List<Map<String, String>> = roots.filter { it.trusted }.map { it.values }

    val merged: Map<String, String> by lazy {
        val out = mutableMapOf<String, String>()
        for (layer in layers.asReversed()) out.putAll(layer)
        return@lazy out
    }

    fun get(key: String): String? = merged[key]
}
