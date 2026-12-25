package borg.trikeshed.collections.bits

import kotlin.enums.enumEntries

/**
 * An enum whose constants name their parents: 0xCopy/Boost.HierarchicalEnum, on the DAG its road map asks for. A constant can
 * name only constants declared before it, so the relation has no cycle.
 */
interface HierarchicalEnum<E> where E : Enum<E>, E : HierarchicalEnum<E> {
    val parents: Array<out E>
}

/** The closure of the reified [E]: a node is an ordinal, its id is its place in preorder, and "is a case of" is one bit test. */
inline fun <reified E> closureOf(): ClosureIndex where E : Enum<E>, E : HierarchicalEnum<E> {
    val entries = enumEntries<E>()
    return ClosureIndex.build(entries.size) { node -> entries[node].parents.let { p -> IntArray(p.size) { p[it].ordinal } } }
}
