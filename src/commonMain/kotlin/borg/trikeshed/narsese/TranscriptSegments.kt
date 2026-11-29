package borg.trikeshed.narsese

import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import borg.trikeshed.memory.*

/**
 * A hermes session's transcript at `/corpus/hermes/transcripts/<session>/<rowId>.md`, stored as segments:
 * a pass writes only the bytes past what the session already holds, linked to the previous segment by the
 * row named in its description. A session reads as the concatenation of its documents in row order,
 * starting at the last whole snapshot (every pre-segment document is one, and a body that no longer extends
 * the stored bytes is written whole).
 */
object TranscriptSegments {
    const val PREFIX: String = "/corpus/hermes/transcripts/"
    private const val SEGMENT: String = " segment after row "

    private fun rowOf(path: String): Long? = path.substringAfterLast('/').removeSuffix(".md").toLongOrNull()

    /** The session's document paths, ordered by row. */
    private fun rows(store: MemoryStore, safe: String): List<String> {
        val dir = "$PREFIX$safe/"
        val ids = store.couch.ids()
        val out = ArrayList<String>()
        for (i in 0 until ids.size) { val id = ids[i]; if (id.startsWith(dir) && rowOf(id) != null) out.add(id) }
        out.sortBy { rowOf(it) }
        return out
    }

    /** The session as the concatenation of its segments from the last whole snapshot; null when none is stored. */
    fun read(store: MemoryStore, safe: String): ByteArray? {
        val files = rows(store, safe).mapNotNull { store.get(it) }
        if (files.isEmpty()) return null
        val from = files.indexOfLast { !it.description.contains(SEGMENT) }.coerceAtLeast(0)
        var size = 0
        for (i in from until files.size) size += files[i].content.size
        val out = ByteArray(size)
        var at = 0
        for (i in from until files.size) { val c = files[i].content; c.copyInto(out, at); at += c.size }
        return out
    }

    /**
     * Land [body] (the whole transcript through [rowId]) as the bytes it adds to what the session holds.
     * Returns the cid of what was stored, or null when the session already holds all of it.
     */
    fun put(store: MemoryStore, safe: String, session: String, rowId: Long, body: String): ContentId? {
        val path = "$PREFIX$safe/$rowId.md"
        val held = read(store, safe)?.decodeToString()
        if (held == null || held.isEmpty() || !body.startsWith(held))
            return store.put(memoryFile(path, "Hermes transcript $session through row $rowId", body), "hermes-follower", "transcript")
        if (body.length == held.length) return null
        val prior = rows(store, safe).last()
        val note = "Hermes transcript $session through row $rowId,$SEGMENT${rowOf(prior)}"
        return store.put(memoryFile(path, note, body.substring(held.length)), "hermes-follower", "transcript")
    }
}
