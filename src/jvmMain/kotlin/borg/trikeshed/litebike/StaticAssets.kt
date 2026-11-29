package borg.trikeshed.litebike

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream

/**
 * The classpath resources the daemon serves as pages, styles and scripts, read once per version of the file they live in.
 *
 * Every request used to read its resource out of the jar (inflating it) and copy it twice more on the way to the socket: one request for the
 * 1.0 MB page bundle cost 8.4 to 9.0 ms of the daemon's CPU and one for the 2.1 MB graph bundle 14.1 to 16.2 ms, against 0.3 to 0.9 ms for a
 * small route, and a visit to the board's pages was 3 MB on the wire whether or not the browser held them. An asset is now read, hashed and (when
 * text) compressed once; the entity tag is the hash of its bytes, so a browser that holds the file is answered 304 with no body.
 *
 * What is remembered is valid only for the file it was read from: the stamp is the modification time and length of the file or of the jar the
 * resource sits in (one `stat`), so a rebuilt jar or an edited resource directory is read again. A resource whose URL is of another kind (no file
 * behind it) is read on every request, as before. The cache holds at most [budgetBytes]; an asset that does not fit is served without being kept.
 */
internal class StaticAssets(
    private val loader: ClassLoader = StaticAssets::class.java.classLoader,
    private val budgetBytes: Long = 96L shl 20,
) {
    /** One version of a resource: [etag] names [bytes]; [gzipEtag] names [gzip], the same bytes compressed (null when that would not pay). */
    class Asset(val bytes: ByteArray, val etag: String, val gzip: ByteArray?, val gzipEtag: String?) {
        /** The bytes as text, for the routes whose reply carries a String. */
        val text: String by lazy(LazyThreadSafetyMode.PUBLICATION) { String(bytes, Charsets.UTF_8) }
    }

    private class Entry(val stamp: String, val asset: Asset) { val size: Long get() = asset.bytes.size.toLong() + (asset.gzip?.size ?: 0) }

    private val entries = ConcurrentHashMap<String, Entry>()
    private val held = AtomicLong(0)

    /** Bytes the cache holds now, for the tests and `/api/cap`-style probes. */
    val heldBytes: Long get() = held.get()

    /** The resource named [resource] (`web/kanban.html`), or null when the classpath has none. [compressible] asks for a gzip form of it. */
    fun get(resource: String, compressible: Boolean): Asset? {
        val url = loader.getResource(resource) ?: return null
        val stamp = stampOf(url)
        if (stamp != null) entries[resource]?.takeIf { it.stamp == stamp }?.let { return it.asset }
        val bytes = url.openStream().use { it.readBytes() }
        val asset = build(bytes, compressible)
        if (stamp != null) remember(resource, Entry(stamp, asset))
        return asset
    }

    private fun remember(resource: String, entry: Entry) {
        val old = entries[resource]
        val delta = entry.size - (old?.size ?: 0)
        if (held.get() + delta > budgetBytes) { if (old != null) { entries.remove(resource, old); held.addAndGet(-old.size) }; return }
        entries[resource] = entry
        held.addAndGet(delta)
    }

    private fun build(bytes: ByteArray, compressible: Boolean): Asset {
        val tag = MessageDigest.getInstance("SHA-256").digest(bytes).take(16).joinToString("") { "%02x".format(it) }
        val gzip = if (compressible && bytes.size >= GZIP_MIN) gzipOf(bytes).takeIf { it.size <= bytes.size / 10 * 9 } else null
        return Asset(bytes, "\"$tag\"", gzip, if (gzip != null) "\"$tag-gzip\"" else null)
    }

    private fun gzipOf(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bytes.size / 3 + 64)
        object : GZIPOutputStream(out) { init { def.setLevel(Deflater.BEST_COMPRESSION) } }.use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun stampOf(url: URL): String? = try {
        val file = when (url.protocol) {
            "file" -> File(url.toURI())
            "jar" -> url.path.substringBefore("!/").takeIf { it.startsWith("file:") }?.let { File(URI(it)) }
            else -> null
        }
        file?.takeIf { it.exists() }?.let { "${it.lastModified()}:${it.length()}" }
    } catch (_: Exception) { null }

    companion object {
        /** A resource under this size is not worth a second form. */
        const val GZIP_MIN = 1024

        /** The value of header [name] in the head of a request, or null. */
        fun header(request: String, name: String): String? {
            for (line in request.lineSequence().drop(1)) {
                if (line.isEmpty() || line == "\r") break
                val colon = line.indexOf(':')
                if (colon > 0 && line.regionMatches(0, name, 0, name.length, ignoreCase = true) && colon == name.length) return line.substring(colon + 1).trim()
            }
            return null
        }

        /** True when the request's `Accept-Encoding` takes gzip: named with a quality above zero, or `*` with one and gzip not refused by name. */
        fun acceptsGzip(request: String): Boolean {
            val value = header(request, "Accept-Encoding") ?: return false
            var star = false
            for (token in value.split(',')) {
                val parts = token.split(';').map { it.trim() }
                val quality = parts.drop(1).firstOrNull { it.startsWith("q=", ignoreCase = true) }?.substring(2)?.toDoubleOrNull() ?: 1.0
                when (parts[0].lowercase()) {
                    "gzip", "x-gzip" -> return quality > 0
                    "*" -> star = quality > 0
                }
            }
            return star
        }

        /** True when the request's `If-None-Match` names [etag] (weak comparison, RFC 9110 section 13.1.2) or is `*`. */
        fun matches(request: String, vararg etags: String?): Boolean {
            val value = header(request, "If-None-Match") ?: return false
            if (value == "*") return true
            val offered = value.split(',').map { it.trim().removePrefix("W/") }
            return etags.any { it != null && it in offered }
        }
    }
}
