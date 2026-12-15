package borg.trikeshed.mlir

import borg.trikeshed.lib.toSeries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MlirCoreTest {
    @Test
    fun anOpIsQualifiedByItsDialect() {
        assertEquals("arith.addf", ArithOps.addf.qualifiedName)
        assertEquals("func.return", FuncOps.ret.qualifiedName)
        assertEquals("kif.theory", KifOps.theory.qualifiedName)
        assertEquals("cf.cond_br", CfOps.condBr.qualifiedName)
    }

    @Test
    fun anOpPrintsItsSignature() {
        val op = MlirOp(MlirDialect.ARITH, "addi", listOf("i32", "i32").toSeries(), listOf("i32").toSeries())
        assertEquals("\"arith.addi\"(i32, i32) -> (i32)", op.toString())
        assertEquals("\"arith.cmpi\"() -> ()", ArithOps.cmpi.toString())
    }

    @Test
    fun everyDialectNamespaceIsDistinct() {
        val namespaces = MlirDialect.entries.map { it.namespace }
        assertEquals(namespaces.size, namespaces.toSet().size)
    }

    @Test
    fun theCatalogFilesEachOpUnderItsOwnDialect() {
        val catalog = listOf(
            FuncOps.func, FuncOps.call, ArithOps.addi, MathOps.sqrt, ScfOps.forLoop, CfOps.br,
            MemrefOps.load, TensorOps.empty, LinalgOps.matmul, AffineOps.forLoop, KifOps.fact,
        )
        assertTrue(catalog.all { it.qualifiedName.startsWith(it.dialect.namespace + ".") })
        assertEquals("scf", ScfOps.forLoop.dialect.namespace)
        assertEquals("kif", KifOps.fact.dialect.namespace)
    }
}
