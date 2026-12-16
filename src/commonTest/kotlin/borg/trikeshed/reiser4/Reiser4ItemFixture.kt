package borg.trikeshed.reiser4

import borg.trikeshed.lib.*

/*
 * Item bodies built by hand from the C (static_stat.h, cde.h, sde.h, kassign.c complete_entry_key), written the way
 * the C packs them and not by the code under test: the names are packed here with pack_string's arithmetic and
 * unpacked there by dropping zero bytes.
 */

fun item(key: Reiser4Key, pluginId: Int, body: ByteArray): Reiser4Item = Reiser4Item(key, 0, pluginId, 0, body.toSeries())

/**
 * A stat-data body: the extension mask [mask] (bit 0 light-weight, bit 1 unix are written as the mask says), mode, nlink and
 * size, the unix stat (times [time], [time] + 1, [time] + 2), then the [extension] bytes as they are.
 */
fun statDataBody(mode: Int, nlink: Long, size: Long, mask: Int = 0x0003, uid: Long = 1000, gid: Long = 1001, time: Long = 1_700_000_000, bytes: Long = 0, extension: ByteArray = ByteArray(0)): ByteArray {
    val unix = mask and 2 != 0
    val b = ByteArray(2 + 14 + (if (unix) 28 else 0) + extension.size)
    b.putLe(0, mask.toLong(), 2)
    b.putLe(2, mode.toLong(), 2)
    b.putLe(4, nlink, 4)
    b.putLe(8, size, 8)
    var at = 16
    if (unix) {
        b.putLe(at, uid, 4)
        b.putLe(at + 4, gid, 4)
        b.putLe(at + 8, time, 4)
        b.putLe(at + 12, time + 1, 4)
        b.putLe(at + 16, time + 2, 4)
        b.putLe(at + 20, bytes, 8)
        at += 28
    }
    extension.copyInto(b, at)
    return b
}

/** The stat-data key of [objectId] under [locality]. */
fun statKey(locality: Long, objectId: Long, large: Boolean = true): Reiser4Key = Reiser4Key.of(locality, Reiser4ItemType.STAT_DATA, objectId, 0, large)

/** kassign.c pack_string: up to 8 - [startIdx] characters of [name] from [from], big-endian, from the [startIdx]-th highest byte. */
fun packString(name: String, from: Int, startIdx: Int): Long {
    var word = 0L
    var n = 0
    while (n < 8 - startIdx && from + n < name.length) {
        word = (word shl 8) or (name[from + n].code.toLong() and 0xff)
        n++
    }
    return word shl ((8 - n - startIdx) * 8)
}

/** kassign.c complete_entry_key: a large key's (ordering, objectid, offset) for [name]; over 23 characters the long-name mark is set and [hash] stands in the offset. "." is the all-zero key. */
fun largeNameWords(name: String, hash: Long = 0x1234): LongArray {
    if (name == ".") return _a[0L, 0L, 0L]
    var ordering = packString(name, 0, 1)
    var objectId = 0L
    var offset = 0L
    if (name.length > 7) {
        objectId = packString(name, 7, 0)
        if (name.length > 15) {
            if (name.length <= 23) offset = packString(name, 15, 0) else {
                ordering = ordering or LONGNAME_MARK
                offset = hash
            }
        }
    }
    return _a[ordering, objectId, offset]
}

/** The same for a small key's (objectid, offset): 7 + 8 characters; over 15 the mark is set in the objectid. */
fun smallNameWords(name: String, hash: Long = 0x1234): LongArray {
    if (name == ".") return _a[0L, 0L]
    var objectId = packString(name, 0, 1)
    var offset = 0L
    if (name.length > 7) {
        if (name.length <= 15) offset = packString(name, 7, 0) else {
            objectId = objectId or LONGNAME_MARK
            offset = hash
        }
    }
    return _a[objectId, offset]
}

fun nameWords(name: String, large: Boolean): LongArray = if (large) largeNameWords(name) else smallNameWords(name)

/** True when [name] does not fit in a key of this width: its bytes follow the entry's obj_key_id. */
fun isLongName(name: String, large: Boolean): Boolean = name.length > (if (large) 23 else 15)

/** The unit key of [name] in directory [dir]: the file-name key the C builds, a key of its own width. */
fun unitKey(dir: Long, name: String, large: Boolean): Reiser4Key {
    val w = nameWords(name, large)
    return if (large) Reiser4Key.of(dir, Reiser4ItemType.FILE_NAME, w[1], w[2], large = true, ordering = w[0])
    else Reiser4Key.of(dir, Reiser4ItemType.FILE_NAME, w[0], w[1], large = false)
}

/** One entry's body: the target key's bytes less its offset element (obj_key_id), then a long name and its NUL. */
fun entryBody(name: String, target: Reiser4Key): ByteArray {
    val id = target.bytes.size - 8
    val body = ByteArray(id) { target.bytes[it] }
    return if (isLongName(name, target.large)) body + name.encodeToByteArray() + 0.toByte() else body
}

/** A compound directory item (id 2) of entries [names] -> targets, its key the first entry's unit key. */
fun compoundDirItem(dir: Long, entries: List<Join<String, Reiser4Key>>, large: Boolean = true): Reiser4Item {
    val idBytes = (if (large) Reiser4Key.LARGE_KEY_BYTES else Reiser4Key.KEY_BYTES) - 8
    val bodies = entries.map { entryBody(it.a, it.b) }
    val table = 2 + entries.size * (idBytes + 2)
    val b = ByteArray(table + bodies.sumOf { it.size })
    b.putLe(0, entries.size.toLong(), 2)
    var at = table
    for ((i, e) in entries.withIndex()) {
        val unit = 2 + i * (idBytes + 2)
        for ((k, word) in nameWords(e.a, large).withIndex()) b.putLe(unit + 8 * k, word, 8)
        b.putLe(unit + idBytes, at.toLong(), 2)
        bodies[i].copyInto(b, at)
        at += bodies[i].size
    }
    return item(unitKey(dir, entries[0].a, large), COMPOUND_DIR_ID, b)
}

/** A simple directory entry item (id 1): the one entry's body under its own unit key. */
fun simpleDirItem(dir: Long, name: String, target: Reiser4Key): Reiser4Item = item(unitKey(dir, name, target.large), SIMPLE_DIR_ENTRY_ID, entryBody(name, target))

/** A name's bytes as the text they spell, one char a byte. */
fun Series<Byte>.text(): String = view.joinToString("") { it.toInt().toChar().toString() }
