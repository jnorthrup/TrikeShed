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

    /**
     * The roots' settings, each trusted root's `config.json` read through [read] - a binding's
     * file access - and flattened by [JsonSettings]. An untrusted root is never read; a root
     * with no file contributes nothing; malformed JSON is an [IllegalArgumentException].
     */
    fun load(read: (String) -> String?): Settings = Settings(
        roots.map { root ->
            root.copy(
                values = if (root.trusted) read(root.locator)?.let(JsonSettings::parse) ?: emptyMap() else emptyMap(),
            )
        },
    )

    /** The root settings are saved to: the closest trusted one. */
    fun closest(): ConfigRoot? = roots.firstOrNull { it.trusted }
}

/**
 * The roots that apply to [cwd], closest first, as a0lite orders them: for the folder and every
 * parent up to `/`, the user's own root ([home]`.a0lite/config/<folder>/.a0lite`), then the
 * folder's own `.a0lite` when [trusted] says the user trusts it; the installation's config is
 * last. Every user root is trusted; a folder root is trusted because it was listed.
 */
fun configRoots(
    cwd: String,
    home: String,
    trusted: (String) -> Boolean = { false },
    installation: String = "$home/.a0lite/app",
): ConfigRoots {
    val roots = mutableListOf<ConfigRoot>()
    var dir = normalize("/", cwd)
    while (true) {
        roots += ConfigRoot(home + "/.a0lite/config" + (if (dir == "/") "" else dir) + "/.a0lite")
        if (trusted(dir)) roots += ConfigRoot("$dir/.a0lite")
        if (dir == "/") break
        dir = dir.substringBeforeLast('/').ifEmpty { "/" }
    }
    roots += ConfigRoot(installation)
    return ConfigRoots(roots)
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
