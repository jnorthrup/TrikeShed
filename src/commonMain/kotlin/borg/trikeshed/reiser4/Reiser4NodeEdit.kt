package borg.trikeshed.reiser4

import borg.trikeshed.lib.*

/*
 * The node edit primitives, in memory, over one block's bytes as the C does them - node40.c create_item_node40 for an
 * insert, compact (CMODE_WHOLE, one item) for a remove; node41 shares both with a 32-byte header (node41.c). The
 * item table is at the end of the node with item 0 last; item bodies run up from the header, so an insert takes its
 * body's bytes from the front of the free space and its table slot from the back of it:
 *
 *   insert (length = the body, ih = item_header40's size):
 *     bodies from the new item's offset up to free_space_start move up by length    memmove(offset + length, offset, fss - offset)
 *     headers of the items from the new position on move one slot down              memmove(ih - 1, ih, ih_size * (nr - pos))
 *     their offsets grow by length
 *     free_space -= length + ih_size;  free_space_start += length;  nr_items += 1
 *   remove (freed = the item's length, from its offset to the next item's or free_space_start):
 *     bodies behind it move down by freed                                            memmove(start, end, fss - end)
 *     headers of the items behind move one slot up; their offsets shrink by freed
 *     free_space += freed + ih_size;  free_space_start -= freed;  nr_items -= 1
 *
 * An edit is pure: it works on a copy of the block (a parsed node is a view of its bytes) and answers the edited
 * node, parsed again - so the table it left is checked the way a node read from disk is. For a node41 the checksum is
 * recomputed on the copy (csum_node41 with check = 0, which the kernel calls as a node is written out, wander.c:775).
 * The C touches nothing else: magic, mkfs_id, flush_id (set by no kernel code), flags and level are as they were, and
 * the bytes a move leaves behind in the free space are not cleared.
 *
 * Not here: the tree. An insert that fills the node (carry's split) and a last item removed (the node leaves the tree) are
 * Reiser4Balance.kt's; a first item (the parent's delimiting key, prepare_for_update) is carry's, and still not done.
 */

/** csum_node41 with check = 0: the checksum field of a node41 block set to the computed one; a node40 block is as it is. */
fun ByteArray.setNodeCsum(kind: Reiser4NodeKind): ByteArray {
    if (kind == Reiser4NodeKind.NODE41) putU32le(Reiser4NodeKind.NODE40.headerBytes, toSeries().node41Csum())
    return this
}

/**
 * This node with an item of [key], [pluginId] and [body] inserted at the key's order. Refused: a key of another width,
 * a key the node already holds (the C answers -EEXIST, IBK_ALREADY_EXISTS), an empty body (check_node40: offsets
 * strictly increase), and an item that does not fit - free space below the body and its table slot.
 */
fun Reiser4Node.insert(key: Reiser4Key, pluginId: Int, body: Series<Byte>, flags: Int = 0): Reiser4Node {
    val ih = ih40Bytes(keyBytes)
    val size = bytes.size
    require(key.bytes.size == keyBytes) { "the node's keys are $keyBytes bytes, the new item's ${key.bytes.size}" }
    require(body.size > 0) { "an item has at least one byte" }
    require(pluginId in 0..0xffff && flags in 0..0xffff) { "item plugin id $pluginId and flags $flags are d16" }
    require(freeSpace >= body.size + ih) {
        "an item of ${body.size + ih} bytes (${body.size} body + $ih table) does not fit: free space $freeSpace of a node of $size bytes"
    }
    val pos = bisect(key, past = false)
    require(pos == itemCount || keyAt(pos).compareTo(key) != 0) { "the key $key is already in the node, at item $pos" }
    val n = itemCount
    val block = bytes.toArray()
    val start = if (pos < n) offsetOf(pos) else freeSpaceStart
    block.copyInto(block, start + body.size, start, freeSpaceStart)
    val low = size - n * ih
    block.copyInto(block, low - ih, low, low + (n - pos) * ih)
    for (i in pos + 1..n) block.putU16le(ih40At(size, i, keyBytes) + keyBytes, offsetOf(i - 1) + body.size)
    val at = ih40At(size, pos, keyBytes)
    block.putSeries(at, key.bytes)
    block.putU16le(at + keyBytes, start)
    block.putU16le(at + keyBytes + 2, flags)
    block.putU16le(at + keyBytes + 4, pluginId)
    block.putSeries(start, body)
    block.putU16le(2, n + 1)
    block.putU16le(4, freeSpace - body.size - ih)
    block.putU16le(6, freeSpaceStart + body.size)
    return Reiser4Node.parse(block.setNodeCsum(kind).toSeries(), keyBytes)
}

/** This node without item [pos]: the items behind it keep their order and bytes and close the gap; refused outside the table. */
fun Reiser4Node.remove(pos: Int): Reiser4Node {
    val n = itemCount
    require(pos in 0 until n) { "item $pos is outside the node's $n items" }
    val ih = ih40Bytes(keyBytes)
    val size = bytes.size
    val from = offsetOf(pos)
    val to = if (pos == n - 1) freeSpaceStart else offsetOf(pos + 1)
    val freed = to - from
    val block = bytes.toArray()
    block.copyInto(block, from, to, freeSpaceStart)
    val low = size - n * ih
    block.copyInto(block, low + ih, low, low + (n - 1 - pos) * ih)
    for (i in pos until n - 1) block.putU16le(ih40At(size, i, keyBytes) + keyBytes, offsetOf(i + 1) - freed)
    block.putU16le(2, n - 1)
    block.putU16le(4, freeSpace + freed + ih)
    block.putU16le(6, freeSpaceStart - freed)
    return Reiser4Node.parse(block.setNodeCsum(kind).toSeries(), keyBytes)
}
