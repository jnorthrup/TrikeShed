package borg.trikeshed.reiser4

import borg.trikeshed.lib.Series
import borg.trikeshed.lib.asString
import borg.trikeshed.lib.get
import borg.trikeshed.lib.size
import borg.trikeshed.lib.toSeries
import borg.trikeshed.media.u64le

/*
 * A directory item's body (plugin/item/sde.h): entries one after another, each
 * `[locality u64][ordering u64?][objectid u64][name NUL]` - kassign.h's obj_key_id, byte-aligned,
 * then the name - with the ordering word only when keys are large. A tail with no terminating
 * NUL is not an entry and ends the walk.
 */

/** One directory entry: the object it binds and its name. */
data class Reiser4DirEntry(val locality: Long, val objectId: Long, val name: String)

/** The entries of a directory item body, in order. */
fun dirEntries(body: Series<Byte>, largeKeys: Boolean): Series<Reiser4DirEntry> {
    val idBytes = if (largeKeys) 24 else 16
    val out = mutableListOf<Reiser4DirEntry>()
    var at = 0
    while (at + idBytes < body.size) {
        val locality = body.u64le(at)
        val objectId = body.u64le(at + idBytes - 8)
        var end = at + idBytes
        while (end < body.size && body[end] != 0.toByte()) end++
        if (end >= body.size) break
        out += Reiser4DirEntry(locality, objectId, body[(at + idBytes) until end].asString())
        at = end + 1
    }
    return out.toSeries()
}
