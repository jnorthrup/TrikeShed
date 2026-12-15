package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals

class NixStdTest {
    private fun lowered(line: String): String = when (val p = BashLine.parse(line)) {
        is ShellParse.Parsed -> NixStd.line(p.line).render()
        is ShellParse.Refused -> error("refused: ${p.refusal}")
    }

    @Test
    fun aCommandIsARunRecord() {
        assertEquals("shell.run { argv = [ \"echo\" \"hi\" ]; }", lowered("echo hi"))
        assertEquals("shell.run { argv = [ \"echo\" \"a b\" x ]; }", lowered("echo \"a b\" \$x"))
    }

    @Test
    fun redirectsAreFields() {
        assertEquals(
            "shell.run { argv = [ \"ls\" ]; redirects = [ { fd = 1; to = \"out\"; } { fd = 2; to = 1; } { fd = 0; from = \"in\"; } ]; }",
            lowered("ls > out 2>&1 < in"),
        )
        assertEquals(
            "shell.run { argv = [ \"cat\" ]; redirects = [ { fd = 0; heredoc = \"EOF\"; } ]; }",
            lowered("cat <<EOF"),
        )
    }

    @Test
    fun aMixedWordIsOneInterpolatedString() {
        assertEquals(
            "shell.run { argv = [ \"echo\" \"pre-\${toString HOME}-\${toString x}-\${toString (shell.eval \"date\")}\" ]; }",
            lowered("echo pre-\${HOME}-\$x-\$(date)"),
        )
        assertEquals("shell.run { argv = [ \"echo\" (shell.var \"?\") (shell.var \"x:-y\") ]; }", lowered("echo \$? \${x:-y}"))
    }

    @Test
    fun precedenceIsBashs() {
        assertEquals(
            "shell.seq (shell.or (shell.and (shell.pipe (shell.run { argv = [ \"a\" ]; }) (shell.run { argv = [ \"b\" ]; })) (shell.run { argv = [ \"c\" ]; })) (shell.run { argv = [ \"d\" ]; })) (shell.run { argv = [ \"e\" ]; })",
            lowered("a | b && c || d ; e"),
        )
        assertEquals(
            "shell.and (shell.run { argv = [ \"a\" ]; }) (shell.pipe (shell.run { argv = [ \"b\" ]; }) (shell.run { argv = [ \"c\" ]; }))",
            lowered("a && b | c"),
        )
    }

    @Test
    fun textIsEscaped() {
        assertEquals("\"a b\"", NixExpr.Text("a b").render())
        assertEquals("\"\\\${x}\"", NixExpr.Text("\${x}").render())
        assertEquals("\"a\\\\b\\\"c\"", NixExpr.Text("a\\b\"c").render())
        assertEquals("shell.run", NixExpr.Name("shell.run").render())
        assertEquals("[ 1 true ]", NixExpr.ListOf(listOf(NixExpr.Num(1), NixExpr.Bool(true))).render())
    }
}
