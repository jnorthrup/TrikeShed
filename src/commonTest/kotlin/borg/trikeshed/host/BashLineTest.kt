package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BashLineTest {
    private fun parsed(line: String): ShellLine = when (val p = BashLine.parse(line)) {
        is ShellParse.Parsed -> p.line
        is ShellParse.Refused -> error("refused: ${p.refusal}")
    }

    private fun refused(line: String): ShellRefusal = when (val p = BashLine.parse(line)) {
        is ShellParse.Refused -> p.refusal
        is ShellParse.Parsed -> error("parsed: $p")
    }

    private fun argv(line: String): List<List<String>> = parsed(line).commands.map { it.argv }

    @Test
    fun wordsAndQuotes() {
        assertEquals(listOf(listOf("echo", "hi")), argv("echo hi"))
        assertEquals(listOf(listOf("echo", "a b")), argv("echo \"a b\""))
        assertEquals(listOf(listOf("echo", "a b", "c")), argv("echo 'a b' c"))
        assertEquals(listOf(listOf("echo", "it's")), argv("echo it\\'s"))
        assertEquals(listOf(listOf("x=1", "echo", "\$x")), argv("x=1 echo \$x"))
        assertEquals(listOf(listOf("echo", "hi")), argv("echo hi # a comment"))
    }

    @Test
    fun expansionsAreNamed() {
        val w = parsed("echo \"pre-\${HOME}-\$x-\$(date)\"").commands[0].words[1]
        assertEquals("pre-\${HOME}-\$x-\$(date)", w.text)
        assertEquals(
            listOf(
                ShellPart.Literal("pre-"),
                ShellPart.Variable("HOME", true),
                ShellPart.Literal("-"),
                ShellPart.Variable("x", false),
                ShellPart.Literal("-"),
                ShellPart.Substitution("date"),
            ),
            w.parts,
        )
    }

    @Test
    fun joinsKeepSourceOrder() {
        val l = parsed("a | b && c || d ; e")
        assertEquals(listOf("a", "b", "c", "d", "e"), l.commands.map { it.argv[0] })
        assertEquals(listOf(ShellOp.Pipe, ShellOp.And, ShellOp.Or, ShellOp.Sequence), l.joins)
        assertEquals(1, parsed("echo hi;").commands.size)
        assertEquals(0, parsed("   ").commands.size)
    }

    @Test
    fun redirects() {
        val c = parsed("ls > out 2>&1 < in").commands[0]
        assertEquals(listOf("ls"), c.argv)
        assertEquals(
            listOf(ShellOp.RedirectOut, ShellOp.RedirectErrToOut, ShellOp.RedirectIn),
            c.redirects.map { it.op },
        )
        assertEquals("out", c.redirects[0].target?.text)
        assertEquals(null, c.redirects[1].target)
        assertEquals("in", c.redirects[2].target?.text)
    }

    @Test
    fun heredocIsARedirectWithItsDelimiter() {
        val r = parsed("cat <<EOF").commands[0].redirects.single()
        assertEquals(ShellOp.Heredoc, r.op)
        assertEquals("EOF", r.target?.text)
    }

    @Test
    fun refusalsAreMatchedByKindAndSayWhere() {
        assertEquals(ShellRefusal(ShellRefusalKind.BackgroundJob, 8), refused("sleep 1 &"))
        assertEquals(ShellRefusalKind.Arithmetic, refused("echo $((1+2))").kind)
        assertEquals(5, refused("echo $((1+2))").at)
        assertEquals(ShellRefusalKind.Backtick, refused("echo `date`").kind)
        assertEquals(ShellRefusalKind.UnclosedSingleQuote, refused("echo 'a").kind)
        assertEquals(ShellRefusalKind.EmptyCommand, refused("cat |").kind)
        assertEquals(ShellRefusalKind.Subshell, refused("(echo hi)").kind)
        // the kind is the identity, the offset the evidence: same kind, different place
        assertEquals(refused("a 'x").kind, refused("bb 'y").kind)
        assertTrue(refused("a 'x").at != refused("bb 'y").at)
    }
}
