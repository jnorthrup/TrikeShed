package borg.trikeshed.parse.confix

import borg.trikeshed.confix.ConfixOracleService
import borg.trikeshed.cursor.TypeToken
import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The typedef oracle reads `typedef X as Y;` and `typealias Y = X` lines of a source text; the chain a type resolves through is the one those lines state. */
class TypeDefOracleTest {
    private fun entries(text: String): List<TypeDefEntry> {
        val row = TypeDefOracle().apply { parseTypeDefs(text, "m") }.build()
        return List(row.entries.size) { row.entries[it] }
    }

    @Test
    fun aTypedefNamesWhatItReferredTo() {
        val e = entries("typedef Join<T, T> as Twin<T>;")
        assertEquals(1, e.size)
        assertEquals("Twin", e[0].name)
        assertEquals("Join<T, T>", e[0].referredToType)
    }

    @Test
    fun aTypealiasNamesWhatItReferredToWithoutTheEqualsSign() {
        val e = entries("typealias Cursor = Series<RowVec>")
        assertEquals(1, e.size)
        assertEquals("Cursor", e[0].name)
        assertEquals("Series<RowVec>", e[0].referredToType)
    }

    @Test
    fun aTypealiasWithTypeParametersKeepsThem() {
        val e = entries("typealias Pair2<A, B> = Join<A, B>")
        assertEquals(1, e.size)
        assertEquals("Pair2", e[0].name)
        assertEquals("Join<A, B>", e[0].referredToType)
        assertEquals(listOf("A", "B"), List(e[0].params.size) { e[0].params[it].name })
    }

    @Test
    fun aLineWithoutTheEqualsSignIsNotATypealias() {
        assertEquals(0, entries("typealias Cursor Series<RowVec>").size)
        assertEquals(0, entries("typealias Cursor").size)
        assertEquals(0, entries("typealias = Series<RowVec>").size)
    }

    @Test
    fun severalDeclarationsOfBothKindsAreAllRead() {
        val e = entries("typedef Join<T, T> as Twin<T>;\ntypealias Pair2 = Twin<Int>\nnot a declaration\ntypealias Cursor = Series<RowVec>\n")
        assertEquals(listOf("Twin", "Pair2", "Cursor"), e.map { it.name })
        assertEquals(listOf("Join<T, T>", "Twin<Int>", "Series<RowVec>"), e.map { it.referredToType })
    }

    @Test
    fun theChainOfATypealiasGoesThroughWhatItNames() {
        val service = ConfixOracleService()
        assertEquals(2, service.addSource("typedef Join<T, T> as Twin<T>;\ntypealias Pair2 = Twin<Int>\n", "m"))
        val chain = service.getTypedefChain("m", "Pair2")
        assertTrue(chain.size >= 3, "Pair2, then Twin, then Join: ${chain.toList()}")
        val row = TypeDefOracle().apply { parseTypeDefs("typedef Join<T, T> as Twin<T>;\ntypealias Pair2 = Twin<Int>\n", "m") }.build()
        assertEquals(listOf("Pair2", "Twin", "Join"), chain.take(3).map { row.tdNames(TypeToken(it)) })
        assertNotNull(row.byName("Join"))
    }
}
