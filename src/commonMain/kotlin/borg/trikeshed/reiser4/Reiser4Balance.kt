package borg.trikeshed.reiser4

import borg.trikeshed.lib.*

/*
 * Balancing, the first round: the split, and the drop of a node a remove emptied. carry.c's make_space tries the left neighbour, then the
 * right, then a fresh node on the right of the full one; only that last step is here. Its carry_shift_data(RIGHT_SIDE) moves into the fresh
 * node everything on the right of the insertion point - whole items, node40.c estimate_shift, and all of them fit, they fitted in the node they
 * left. So the point where a node splits is the insertion point, not a byte midpoint; the bytes decide only where the new item itself goes:
 *
 *   the point is after the last item     the item is the fresh node's first (gointo: coord_is_after_rightmost)
 *   else the left part has room for it   the item stays, the right part is the fresh node
 *   else (still short, the second pass of make_space's loop, gointo again) the item is a node of its own between the two
 *
 * The parent gets a node pointer (NODE_POINTER_ID, a d64 block) to each fresh node, keyed by that node's first key, inserted by the same
 * code one level up and so split by it when full (add_new_znode posts COP_INSERT with COPT_CHILD to the parent level). A root that splits
 * gets a new root over it at height + 1 (tree_mod.c reiser4_add_tree_root), its first pointer keyed by the minimum key (znode_set_ld_key
 * with reiser4_min_key) - the old root's own delimiting key. Fresh blocks are the bitmap's first fit ([allocate]).
 *
 * Every write goes through an image [within] a transaction, so the tree edit is the transaction's dirty set and [commit] writes it.
 *
 * Not here: shifting to the neighbours before splitting, the parent's delimiting key when an insert becomes a node's first item (a lookup
 * below the first pointer's key takes the leftmost child, as before), a pointer's key rising when its child's first item is removed, merging
 * a thin node into its neighbour, and shrinking the tree (reiser4_kill_root).
 */

/** A node pointer item's body: the child's block as a d64 (plugin/item/internal.h). */
fun nodePointerBody(block: Long): Series<Byte> = ByteArray(8).also { it.putU64le(0, block) }.toSeries()

/**
 * This node's header - plugin, magic, mkfs id, flush id, flags, and [level] - over [items] in order: bodies from the header up, the table from
 * the end down, the count and free space from the items, and a node41's checksum made again. What node40 init_node40 and create_item leave of
 * a node: no stale byte in the free space.
 */
fun Reiser4Node.withItems(items: Series<Reiser4Item>, level: Int = this.level): Reiser4Node {
    val ih = ih40Bytes(keyBytes)
    val size = bytes.size
    val used = kind.headerBytes + items.view.sumOf { it.body.size + ih }
    require(used <= size) { "${items.size} items of $used bytes with their headers do not fit a node of $size bytes" }
    val block = ByteArray(size)
    block.putSeries(0, bytes[0 until kind.headerBytes])
    block[26] = level.toByte()
    var at = kind.headerBytes
    items.view.forEachIndexed { pos, item ->
        val header = ih40At(size, pos, keyBytes)
        block.putSeries(header, item.key.bytes)
        block.putU16le(header + keyBytes, at)
        block.putU16le(header + keyBytes + 2, item.flags)
        block.putU16le(header + keyBytes + 4, item.pluginId)
        block.putSeries(at, item.body)
        at += item.body.size
    }
    block.putU16le(2, items.size)
    block.putU16le(4, size - at - items.size * ih)
    block.putU16le(6, at)
    return Reiser4Node.parse(block.setNodeCsum(kind).toSeries(), keyBytes)
}

/**
 * This node, which the item does not fit, with the item inserted, as two nodes or three in key order: the first is this node's block, the
 * rest are fresh ones (the split, above). Each has this node's header fields. Refused: an item that fits (insert it), one no empty node could
 * hold, a key of another width and a key the node already holds.
 */
fun Reiser4Node.split(key: Reiser4Key, pluginId: Int, body: Series<Byte>, flags: Int = 0): Series<Reiser4Node> {
    val ih = ih40Bytes(keyBytes)
    val capacity = bytes.size - kind.headerBytes
    require(key.bytes.size == keyBytes) { "the node's keys are $keyBytes bytes, the new item's ${key.bytes.size}" }
    require(body.size > 0) { "an item has at least one byte" }
    require(pluginId in 0..0xffff && flags in 0..0xffff) { "item plugin id $pluginId and flags $flags are d16" }
    require(freeSpace < body.size + ih) { "an item of ${body.size + ih} bytes fits the free space $freeSpace: insert it, there is nothing to split" }
    require(body.size + ih <= capacity) { "an item of ${body.size + ih} bytes does not fit even an empty node of $capacity bytes" }
    val pos = bisect(key, past = false)
    require(pos == itemCount || keyAt(pos).compareTo(key) != 0) { "the key $key is already in the node, at item $pos" }
    val all = items
    val fresh = Reiser4Item(key, flags, pluginId, 0, body)
    val left = all[0 until pos]
    val right = all[pos until itemCount]
    val kept = (pos + 1) j { i: Int -> if (i < pos) all[i] else fresh }
    return when {
        pos == itemCount -> s_[withItems(left), withItems(s_[fresh])]
        left.view.sumOf { it.body.size + ih } + body.size + ih <= capacity -> s_[withItems(kept), withItems(right)]
        else -> s_[withItems(left), withItems(s_[fresh]), withItems(right)]
    }
}

/**
 * An item inserted into the tree at the leaf level, on the image [within] [tx]: a node with room takes it, a full one splits ([split]) and the
 * parent takes the pointers to the fresh nodes, a full root grows the tree. Returns [tx], which now holds every block the edit changed.
 */
suspend fun Reiser4Image.insert(tx: Reiser4Transaction, key: Reiser4Key, pluginId: Int, body: Series<Byte>, flags: Int = 0): Reiser4Transaction {
    insertAt(tx, LEAF_LEVEL, key, pluginId, body, flags)
    return tx
}

/** [insert] at [level]: an item of the leaf level, or a node pointer one level above the nodes it points at. */
suspend fun Reiser4Image.insertAt(tx: Reiser4Transaction, level: Int, key: Reiser4Key, pluginId: Int, body: Series<Byte>, flags: Int = 0) {
    val view = within(tx)
    val step = view.lookup(key).path.first { it.level == level }
    val node = view.node(step.block, level)
    if (node.freeSpace >= body.size + ih40Bytes(keyBytes)) {
        view.writeNode(step.block, node.insert(key, pluginId, body, flags))
        return
    }
    val nodes = node.split(key, pluginId, body, flags)
    view.writeNode(step.block, nodes[0])
    val places = mutableListOf<Long>()
    for (k in 1 until nodes.size) {
        val place = view.allocate()
        view.writeNode(place, nodes[k])
        places.add(place)
    }
    if (step.block == view.format.rootBlock) {
        val root = view.allocate()
        val min = Reiser4Key(ByteArray(keyBytes).toSeries())
        val pointers = nodes.size j { k: Int ->
            Reiser4Item(if (k == 0) min else nodes[k].keyAt(0), 0, NODE_POINTER_ID, 0, nodePointerBody(if (k == 0) step.block else places[k - 1]))
        }
        view.writeNode(root, node.withItems(pointers, level + 1))
        view.editFormat {
            putU64le(16, root)
            putU16le(68, level + 1)
        }
    } else {
        places.forEachIndexed { k, place -> insertAt(tx, level + 1, nodes[k + 1].keyAt(0), NODE_POINTER_ID, nodePointerBody(place)) }
    }
}

/**
 * The item at [key] removed, on the image [within] [tx]. A leaf the remove empties is dropped when its parent holds another pointer: the
 * parent's pointer to it is removed and its block is free again - the parent keeps a pointer, so it never empties and nothing cascades. A leaf
 * that is the root, or its parent's only child, stays as an empty node, and the tree still walks (the C would remove the pointer and
 * shrink the tree, reiser4_kill_root; that is the shrink this round does not do).
 */
suspend fun Reiser4Image.remove(tx: Reiser4Transaction, key: Reiser4Key): Reiser4Transaction {
    val view = within(tx)
    val walk = view.lookup(key)
    require(walk.found) { "the key $key is not in the tree" }
    val leaf = walk.leaf.remove(walk.position)
    val own = walk.path.last()
    val above = if (walk.path.size > 1) walk.path[walk.path.size - 2] else null
    if (leaf.itemCount == 0 && above != null) {
        val parent = view.node(above.block, above.level)
        if (parent.items.view.count { it.pluginId == NODE_POINTER_ID } >= 2) {
            view.writeNode(above.block, parent.remove(above.item))
            view.deallocate(own.block)
            return tx
        }
    }
    view.writeNode(own.block, leaf)
    return tx
}
