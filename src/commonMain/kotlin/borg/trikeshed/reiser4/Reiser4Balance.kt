package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u64le

/*
 * Balancing: the split, and the two ways a remove shrinks the tree. carry.c's make_space tries the left neighbour, then the
 * right, then a fresh node on the right of the full one; only that last step is here. Its carry_shift_data(RIGHT_SIDE) moves into the fresh
 * node everything on the right of the insertion point - whole items, node40.c estimate_shift, and all of them fit, they fitted in the node
 * they left. So the point where a node splits is the insertion point, not a byte midpoint; the bytes decide only where the new item itself goes:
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
 * A remove has no lower bound in the C: cut_node40 and kill_node40 post prepare_removal_node40 - COP_DELETE on the parent - only when
 * node_is_empty (no item), and otherwise only the first key's change (COP_UPDATE). So a node leaves the tree when it holds nothing
 * ([carryDelete]); a thin one stays until flush, where squeeze_right_non_twig calls shift_everything_left to move all of a right node into its
 * left neighbour and, when it all fits, removes the right node by the same COP_DELETE ([shiftEverythingLeft]). The C moves as many whole items
 * as fit (a borrow when not all do); here the move is all or nothing, and it is done at the remove instead of at flush, so no node holds its
 * thin leftovers once the left neighbour could hold them.
 *
 * Every write goes through an image [within] a transaction, so the tree edit is the transaction's dirty set and [commit] writes it. A block the
 * tree lets go is free in the transaction's bitmap at once, and the next [allocate] can take it (the C holds a block it freed in the delete set,
 * apply_dset, until the commit; the write-ahead log makes the early reuse safe here).
 *
 * Not here: shifting to the neighbours before splitting, borrowing, the parent's delimiting key when an insert becomes a node's first item
 * (a lookup below the first pointer's key takes the leftmost child, as before), a pointer's key rising when its child's first item is removed,
 * a merge across a parent (the left neighbour is the previous pointer of the same parent), and the thin parents a drop leaves.
 */

/** forward.h TWIG_LEVEL, which is reiser4.h REISER4_MIN_TREE_HEIGHT: a root at or below it is never killed and keeps its last pointer (carry_delete). */
const val TWIG_LEVEL = 2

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
 * The node at the end of [path] holds no item and leaves the tree (carry_delete, tree_mod.c reiser4_kill_tree_root). A parent that would hold
 * nothing after it leaves with it, and so on up, so the pointer is removed from the first ancestor that keeps another item; every block that
 * left is free again. A root that is above [TWIG_LEVEL] and holds one pointer after that is killed: its child is the root, the height one less,
 * and the old root's block is free too. Answers false, and writes nothing, when the node stays: it is the root, or the last node pointer of the
 * ancestor it would leave (carry_delete keeps the last pointer of a root at the twig level; a twig with extents beside it keeps it too, for
 * the walk, which needs a pointer at every level).
 */
suspend fun Reiser4Image.carryDelete(path: List<Reiser4Step>): Boolean {
    var top = path.size - 1
    while (top >= 2 && node(path[top - 1].block, path[top - 1].level).itemCount == 1) top--
    if (top == 0) return false
    val above = path[top - 1]
    val parent = node(above.block, above.level)
    if (parent.items.view.count { it.pluginId == NODE_POINTER_ID } == 1) return false
    val rest = parent.remove(above.item)
    for (k in top until path.size) deallocate(path[k].block)
    if (top == 1 && above.level > TWIG_LEVEL && rest.itemCount == 1) {
        editFormat {
            putU64le(16, rest.items[0].body.u64le(0))
            putU16le(68, above.level - 1)
        }
        deallocate(above.block)
    } else {
        writeNode(above.block, rest)
    }
    return true
}

/**
 * [right], the node at the end of [path] after a remove left it items, moved whole into its left neighbour - the previous pointer of the same
 * parent - when all of them fit its free space (flush.c shift_everything_left): the neighbour holds them after its own, the parent's pointer to
 * [right] is removed and its block is free again. The neighbour's key range grows, and its own pointer's key stays. Answers false, and writes
 * nothing, when there is no such neighbour or the items do not fit.
 */
suspend fun Reiser4Image.shiftEverythingLeft(path: List<Reiser4Step>, right: Reiser4Node): Boolean {
    if (path.size < 2) return false
    val above = path[path.size - 2]
    val parent = node(above.block, above.level)
    val at = above.item - 1
    if (at < 0 || parent.pluginIdAt(at) != NODE_POINTER_ID) return false
    val place = parent.items[at].body.u64le(0)
    val left = node(place, right.level)
    val moved = right.items
    if (moved.view.sumOf { it.body.size + ih40Bytes(keyBytes) } > left.freeSpace) return false
    writeNode(place, left.withItems(left.items + moved))
    writeNode(above.block, parent.remove(above.item))
    deallocate(path.last().block)
    return true
}

/**
 * The item at [key] removed, on the image [within] [tx]. A leaf the remove empties leaves the tree ([carryDelete]); one it leaves items is
 * moved into its left neighbour when they all fit ([shiftEverythingLeft]); otherwise it is written as it is.
 */
suspend fun Reiser4Image.remove(tx: Reiser4Transaction, key: Reiser4Key): Reiser4Transaction {
    val view = within(tx)
    val walk = view.lookup(key)
    require(walk.found) { "the key $key is not in the tree" }
    val leaf = walk.leaf.remove(walk.position)
    val done = if (leaf.itemCount == 0) view.carryDelete(walk.path) else view.shiftEverythingLeft(walk.path, leaf)
    if (!done) view.writeNode(walk.path.last().block, leaf)
    return tx
}
