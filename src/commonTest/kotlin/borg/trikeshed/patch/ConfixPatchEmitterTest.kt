package borg.trikeshed.patch

import borg.trikeshed.crdt.PijulCrdt
import borg.trikeshed.pijul.Dependency
import kotlin.test.Test
import kotlin.test.assertEquals

/** The emitter names each patch by its change: a different change is a different id, the same change the same id, and each patch depends on the one before it. */
class ConfixPatchEmitterTest {
    private fun emitted(build: ConfixPatchEmitter.() -> Unit) = ConfixPatchEmitter().apply(build).getPatches()

    @Test
    fun differentChangesHaveDifferentIds() {
        val patches = emitted {
            emitInsert(0, "alpha\n"); emitInsert(0, "beta\n"); emitInsert(6, "alpha\n")
            emitDelete(0, 3); emitDelete(0, 4); emitDelete(1, 3)
        }
        assertEquals(6, patches.map { it.id }.toSet().size, "six different changes, six ids")
    }

    @Test
    fun theSameChangeHasTheSameIdWhoeverEmitsIt() {
        val a = emitted { emitInsert(3, "x\n"); emitDelete(1, 2) }
        val b = emitted { emitInsert(3, "x\n"); emitDelete(1, 2) }
        assertEquals(a.map { it.id }, b.map { it.id })
    }

    @Test
    fun eachPatchDependsOnThePreviousOne() {
        val patches = emitted { emitInsert(0, "a\n"); emitInsert(2, "b\n"); emitDelete(0, 2) }
        assertEquals(emptyList(), patches[0].dependencies)
        assertEquals(listOf(Dependency(patches[0].id)), patches[1].dependencies)
        assertEquals(listOf(Dependency(patches[1].id)), patches[2].dependencies)
    }

    @Test
    fun twoEmittedInsertsAtOnePositionBothLand() {
        val crdt = PijulCrdt()
        emitted { emitInsert(0, "one\n"); emitInsert(0, "two\n") }.forEach { crdt.apply(it) }
        val text = crdt.render()
        assertEquals(true, "one\n" in text && "two\n" in text, "both inserts are in the render, got ${text.replace("\n", "/")}")
    }
}
