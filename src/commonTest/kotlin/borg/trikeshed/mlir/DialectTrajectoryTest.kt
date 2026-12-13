package borg.trikeshed.mlir

import kotlin.test.Test
import kotlin.test.assertEquals

/** The dialect trajectory format and its reading of MLIR text. */
class DialectTrajectoryTest {
    @Test
    fun renderAndParseRoundTrip() {
        val t = DialectTrajectory(listOf(DialectStep("kir", "func"), DialectStep("son", "call"), DialectStep("arith", "addi")))
        assertEquals("kir.func\nson.call\narith.addi", t.render())
        assertEquals(t, DialectTrajectory.parse(t.render()))
        assertEquals(listOf("kir", "son", "arith"), t.dialects)
        assertEquals(mapOf("kir" to 1, "son" to 1, "arith" to 1), t.counts())
    }

    @Test
    fun parseSkipsLinesThatAreNotSteps() {
        val t = DialectTrajectory.parse("// a comment\n\nkir.func\nno dot here\n.leading\n")
        assertEquals(listOf(DialectStep("kir", "func")), t.steps)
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
        assertEquals(
            listOf("func.func", "arith.constant", "kir.call", "scf.if", "arith.addi", "trikeshed.yield"),
            DialectTrajectory.ofMlir(mlir).steps.map { it.toString() },
        )
        assertEquals(listOf("func", "arith", "kir", "scf", "trikeshed"), DialectTrajectory.ofMlir(mlir).dialects)
    }

    @Test
    fun typesAndAttributesAreNotOperations() {
        // `module` is the builtin op printed bare; !kir.type and #llvm.ptr are a type and an attribute
        val mlir = """module attributes {x = #llvm.ptr} { %0 = "not.an.op"() : () -> !kir.type }"""
        assertEquals(emptyList(), DialectTrajectory.ofMlir(mlir).steps)
    }
}
