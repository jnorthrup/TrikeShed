package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ShellIrTest {
    private fun parsed(line: String): ShellLine = when (val p = BashLine.parse(line)) {
        is ShellParse.Parsed -> p.line
        is ShellParse.Refused -> error("refused: ${p.refusal}")
    }

    @Test
    fun aLineIsWrittenAsTheDialectText() {
        assertEquals(
            """
            %0 = shell.lit "echo" : !shell.word
            %1 = shell.lit "hi" : !shell.word
            %2 = shell.run %0, %1 : !shell.plan
            %3 = shell.lit "cat" : !shell.word
            %4 = shell.run %3 : !shell.plan
            %5 = shell.pipe %2, %4 : !shell.plan
            %6 = shell.lit "x" : !shell.word
            %7 = shell.run %6 : !shell.plan
            %8 = shell.and %5, %7 : !shell.plan
            shell.print %8

            """.trimIndent(),
            ShellModule.of(parsed("echo hi | cat && x")).render(),
        )
    }

    @Test
    fun anExpansionIsAWordPiece() {
        assertEquals(
            """
            %0 = shell.lit "echo" : !shell.word
            %1 = shell.var "x" : !shell.word
            %2 = shell.run %0, %1 : !shell.plan
            shell.print %2

            """.trimIndent(),
            ShellModule.of(parsed("echo \$x")).render(),
        )
    }

    @Test
    fun aMixedWordIsAConcat() {
        assertEquals(
            """
            %0 = shell.lit "echo" : !shell.word
            %1 = shell.lit "pre-" : !shell.word
            %2 = shell.var "x" : !shell.word
            %3 = shell.concat %1, %2 : !shell.word
            %4 = shell.run %0, %3 : !shell.plan
            shell.print %4

            """.trimIndent(),
            ShellModule.of(parsed("echo pre-\$x")).render(),
        )
    }

    @Test
    fun redirectsWrapThePlanInOrder() {
        assertEquals(
            """
            %0 = shell.lit "echo" : !shell.word
            %1 = shell.lit "hi" : !shell.word
            %2 = shell.run %0, %1 : !shell.plan
            %3 = shell.lit "f" : !shell.word
            %4 = shell.redirect %2 1 "out" %3 : !shell.plan
            shell.print %4

            """.trimIndent(),
            ShellModule.of(parsed("echo hi > f")).render(),
        )
    }

    @Test
    fun anEmptyLineIsNoopAndPrint() {
        assertEquals("%0 = shell.noop : !shell.plan\nshell.print %0\n", ShellModule.of(parsed("   ")).render())
    }
}
