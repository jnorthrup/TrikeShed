package borg.trikeshed.pijul

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [GitPijulGateway.hunksOf] reads the diffs `git diff` writes. A line of a hunk's body is content whatever it says: a deleted
 * line `-- a comment` is written `--- a comment`, an inserted line `++ n` is written `+++ n`, and neither is a file header. The
 * `@@ -a,b +c,d @@` counts say how many lines of each side the body holds. The diff below is the unedited output of `git diff`
 * (git 2.x) over three files: one deletes the line `++ keep` and inserts `++ added`, one changes `two` to `TWO`, one deletes the SQL comment `-- a comment line`.
 */
class GitPijulGatewayHunksTest {
    private fun diff(vararg lines: String) = lines.joinToString("\n") + "\n"

    private val real = diff(
        "diff --git a/src/inc.txt b/src/inc.txt",
        "index d648ebc..4370b93 100644",
        "--- a/src/inc.txt",
        "+++ b/src/inc.txt",
        "@@ -1,3 +1,3 @@",
        " i = 1",
        "-++ keep",
        " j = 2",
        "+++ added",
        "diff --git a/src/other.kt b/src/other.kt",
        "index 4cb29ea..ddc897f 100644",
        "--- a/src/other.kt",
        "+++ b/src/other.kt",
        "@@ -1,3 +1,3 @@",
        " one",
        "-two",
        "+TWO",
        " three",
        "diff --git a/src/q.sql b/src/q.sql",
        "index bbfdc5e..707b1d1 100644",
        "--- a/src/q.sql",
        "+++ b/src/q.sql",
        "@@ -1,3 +1,2 @@",
        " select 1;",
        "--- a comment line",
        " select 2;",
    )

    private fun shape(h: GitPijulGateway.Hunk) = listOf(h.path, h.deleteStart, h.deleteCount, h.insertAt, h.inserted, h.deleted)

    @Test
    fun linesThatLookLikeFileHeadersInsideAHunkAreContent() {
        val hunks = GitPijulGateway.hunksOf(real)
        assertEquals(
            listOf(
                listOf("src/inc.txt", 2, 1, 3, emptyList<String>(), listOf("++ keep")),
                listOf("src/inc.txt", 0, 0, 4, listOf("++ added"), emptyList<String>()),
                listOf("src/other.kt", 2, 1, 3, listOf("TWO"), listOf("two")),
                listOf("src/q.sql", 2, 1, 3, emptyList<String>(), listOf("-- a comment line")),
            ),
            hunks.map(::shape),
        )
    }

    @Test
    fun aNewFileAndADeletedFileTakeTheirPathFromTheSideThatHasOne() {
        val text = diff(
            "diff --git a/new.kt b/new.kt",
            "new file mode 100644",
            "--- /dev/null",
            "+++ b/new.kt",
            "@@ -0,0 +1,2 @@",
            "+first",
            "+second",
            "diff --git a/gone.kt b/gone.kt",
            "deleted file mode 100644",
            "--- a/gone.kt",
            "+++ /dev/null",
            "@@ -1,2 +0,0 @@",
            "-x",
            "-y",
        )
        val hunks = GitPijulGateway.hunksOf(text)
        // a new file's `@@ -0,0` gives insertAt 0 and rebase reads `insertAt <= 1` as the start of the file: 0 and 1 are one place
        assertEquals(listOf(listOf("new.kt", 0, 0, listOf("first", "second"), emptyList<String>()), listOf("gone.kt", 1, 2, emptyList<String>(), listOf("x", "y"))),
            hunks.map { listOf(it.path, it.deleteStart, it.deleteCount, it.inserted, it.deleted) })
        assertEquals(true, hunks[0].insertAt <= 1)
    }

    @Test
    fun aDiffWithCountsOmittedAndANoNewlineMarkerReadsAsGitWritesIt() {
        val text = diff(
            "diff --git a/one.txt b/one.txt",
            "--- a/one.txt",
            "+++ b/one.txt",
            "@@ -1 +1 @@",
            "-old",
            "\\ No newline at end of file",
            "+new",
            "\\ No newline at end of file",
            "@@ -9,2 +9,3 @@ fun context()",
            " keep",
            "+added",
            " keep2",
        )
        assertEquals(
            listOf(
                listOf("one.txt", 1, 1, 2, listOf("new"), listOf("old")),
                listOf("one.txt", 0, 0, 10, listOf("added"), emptyList<String>()),
            ),
            GitPijulGateway.hunksOf(text).map(::shape),
        )
    }
}
