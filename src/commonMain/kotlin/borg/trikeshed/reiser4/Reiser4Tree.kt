package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u64le

/*
 * The tree walk and the key lookup. From format40's root block, down to level 1 (the leaf): at each internal
 * level the node's items are node pointers (NODE_POINTER_ID, plugin/item/internal.h) whose body is one d64
 * child block and whose key is the child's first (left delimiting) key. A twig node (level 2) can also hold
 * extent items, which point at unformatted data, not at nodes; the descent passes over them.
 */

/** forward.h item_id: the item plugin ids this walk reads. */
const val NODE_POINTER_ID = 3

const val LEAF_LEVEL = 1

/** One node on the path: its [block], its [level], and the [item] chosen in it (at the leaf: the found or insertion index). */
class Reiser4Step(val block: Long, val level: Int, val item: Int) {
    override fun toString(): String = "block $block level $level item $item"
}

/**
 * The answer: the [path] from the root to the [leaf], the [position] in the leaf (the item's index when found,
 * the index it would be inserted at when not), and the [item] when found.
 */
class Reiser4Lookup(val path: List<Reiser4Step>, val leaf: Reiser4Node, val position: Int, val item: Reiser4Item?) {
    val found: Boolean get() = item != null

    /** The first and last key the leaf holds; null for an empty leaf. */
    val range: Join<Reiser4Key, Reiser4Key>? get() = if (leaf.itemCount == 0) null else leaf.keyAt(0) j leaf.keyAt(leaf.itemCount - 1)
}

/** The first index whose key is not less than [target]; with [past], the first whose key is greater. */
private fun Reiser4Node.bisect(target: Reiser4Key, past: Boolean): Int {
    var lo = 0
    var hi = itemCount
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        val c = keyAt(mid).compareTo(target)
        if (c < 0 || (past && c == 0)) lo = mid + 1 else hi = mid
    }
    return lo
}

/** The node pointer to follow for [target] (the last one whose key is not greater), or the leftmost when none is. */
private fun Reiser4Node.child(target: Reiser4Key?): Int {
    val pointers = (0 until itemCount).filter { pluginIdAt(it) == NODE_POINTER_ID }
    require(pointers.isNotEmpty()) { "a level $level node holds no node pointer" }
    if (target == null) return pointers.first()
    val at = bisect(target, past = true) - 1
    return pointers.lastOrNull { it <= at } ?: pointers.first()
}

private suspend fun Reiser4Image.descend(target: Reiser4Key?): Reiser4Lookup {
    require(target == null || target.bytes.size == keyBytes) { "the image's keys are $keyBytes bytes, the target's ${target?.bytes?.size}" }
    val path = ArrayList<Reiser4Step>()
    var block = format.rootBlock
    var node = root()
    while (node.level > LEAF_LEVEL) {
        val pos = node.child(target)
        val body = node.items[pos].body
        require(body.size == 8) { "the node pointer at block $block item $pos is ${body.size} bytes, not 8" }
        path.add(Reiser4Step(block, node.level, pos))
        block = body.u64le(0)
        node = node(block, node.level - 1)
    }
    val position = if (target == null) 0 else node.bisect(target, past = false)
    val item = if (target != null && position < node.itemCount && node.keyAt(position).compareTo(target) == 0) node.items[position] else null
    path.add(Reiser4Step(block, node.level, position))
    return Reiser4Lookup(path, node, position, item)
}

/** The walk down the leftmost children from the root to the first leaf. */
suspend fun Reiser4Image.leftmostLeaf(): Reiser4Lookup = descend(null)

/** [key]'s leaf by bisecting each node's keys, and the item when the leaf holds that exact key. */
suspend fun Reiser4Image.lookup(key: Reiser4Key): Reiser4Lookup = descend(key)
