package borg.trikeshed.reiser4

import borg.trikeshed.lib.*
import borg.trikeshed.media.u64le
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList

/*
 * The range scan: the items of the tree in key order, across leaves. The disk has no sibling links; the next leaf is
 * found through its parent, whose item order is the key order: a node pointer is replaced by the items of its child, an
 * item that is not a node pointer (an extent item in a twig, which sits between the pointers by its own key) is answered
 * in place. The walk below is that recursion; the path of parents is the call stack.
 */

/** The items of [at] in key order from the first one not below [from] (the first of all when null); a pointer's child is walked in its place. */
suspend fun Reiser4Image.walk(at: Reiser4Node, from: Reiser4Key?, out: FlowCollector<Reiser4Item>) {
    val first = when {
        from == null -> 0
        at.level == LEAF_LEVEL -> at.bisect(from, past = false)
        else -> maxOf(at.bisect(from, past = true) - 1, 0) // the last item not above [from]: its child can hold keys from [from] on
    }
    var bound = from
    for (pos in first until at.itemCount) {
        val item = at.items[pos]
        if (at.level > LEAF_LEVEL && item.pluginId == NODE_POINTER_ID) {
            require(item.body.size == 8) { "the node pointer at item $pos of a level ${at.level} node is ${item.body.size} bytes, not 8" }
            walk(node(item.body.u64le(0), at.level - 1), bound, out)
        } else if (bound == null || item.key >= bound) out.emit(item)
        bound = null // only the first item can lie below [from]
    }
}

/** Every item from [from] on in key order, read as the collector asks. */
fun Reiser4Image.items(from: Reiser4Key?): Flow<Reiser4Item> = flow {
    require(from == null || from.bytes.size == keyBytes) { "the image's keys are $keyBytes bytes, the target's ${from?.bytes?.size}" }
    walk(root(), from, this)
}

/** At most [count] items in key order from [from] (the first of all when null), each a key and its bytes. */
suspend fun Reiser4Image.scan(from: Reiser4Key?, count: Int): Series<Reiser4Item> {
    require(count >= 0) { "a scan of $count items" }
    return if (count == 0) emptySeriesOf() else items(from).take(count).toList().toSeries()
}
