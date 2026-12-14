package borg.trikeshed.mlir

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals

/** The dialect trajectory format and its reading of MLIR text. */
class DialectTrajectoryTest {
    @Test
    fun renderAndParseRoundTrip() {
        val t = DialectTrajectory(s_[DialectStep("kir", "func"), DialectStep("son", "call"), DialectStep("arith", "addi")])
        assertEquals("kir.func\nson.call\narith.addi", CharSeries(t.render()).asString())
        assertEquals(t.steps.view.toList(), DialectTrajectory.parse(t.render()).steps.view.toList())
        assertEquals(s_["kir", "son", "arith"].view.toList(), t.dialects.view.toList())
        assertEquals(_m["kir" j 1, "son" j 1, "arith" j 1], t.counts())
    }

    @Test
    fun parseSkipsLinesThatAreNotSteps() {
        val t = DialectTrajectory.parse("// a comment\n\nkir.func\nno dot here\n.leading\n")
        assertEquals(s_[DialectStep("kir", "func")].view.toList(), t.steps.view.toList())
    }

    @Test
    fun mlirOpsInWalkOrder() {
        val mlir = """
            module {
              func.func @f(%a: !kir.type<"kotlin.Int">) -> i32 {
                %0 = arith.constant 1 : i32
                %1 = kir.call "t.len"(%a) {x = #llvm.ptr} : (!kir.type<"kotlin.Int">) -> i32
                scf.if %0 {
                  %2 = arith.addi %0, %1 : i32
                  trikeshed.yield %2 : i32
                }
                // kir.commented is not an op
                return %1 : i32
              }
            }
        """.trimIndent()
        val walk = DialectTrajectory.ofMlir(mlir)
        assertEquals(
            s_["func.func", "arith.constant", "kir.call", "scf.if", "arith.addi", "trikeshed.yield"].view.toList(),
            (walk.steps α { it.toString() }).view.toList(),
        )
        assertEquals(s_["func", "arith", "kir", "scf", "trikeshed"].view.toList(), walk.dialects.view.toList())
    }

    @Test
    fun typesAndAttributesAreNotOperations() {
        // `module` is the builtin op printed bare; !kir.type and #llvm.ptr are a type and an attribute
        val mlir = """module attributes {x = #llvm.ptr} { %0 = "not.an.op"() : () -> !kir.type }"""
        assertEquals(0, DialectTrajectory.ofMlir(mlir).steps.size)
    }
}
