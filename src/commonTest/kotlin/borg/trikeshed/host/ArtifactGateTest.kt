package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArtifactGateTest {
    private val clean = """
        --- a/src/A.kt
        +++ b/src/A.kt
        @@ -1,2 +1,3 @@
         val old = 1
        +val added = 2
    """.trimIndent() + "\n"

    @Test
    fun aCleanPatchCrossesAsAContentId() {
        val gate = ArtifactGate()
        val first = gate.admit(clean) as GateResult.Admitted
        assertEquals(listOf("src/A.kt"), first.touched)
        assertEquals(first, gate.admit(clean)) // the same patch, the same identity
        assertTrue(first.id.value.startsWith("sha256:"))
    }

    @Test
    fun theLinterCanRefuse() {
        val stego = "--- a/A.kt\n+++ b/A.kt\n@@ -1 +1 @@\n+val x =         \t1\n"
        val r = ArtifactGate().admit(stego)
        assertTrue(r is GateResult.Rejected, "$r")
    }

    @Test
    fun authorTrailersAreDropped() {
        val patch = clean + "Author: mallory\nCo-authored-by: mallory\nSigned-off-by: mallory\n"
        val r = ArtifactGate().admit(patch) as GateResult.Admitted
        assertTrue(!r.patch.contains("mallory"), r.patch)
    }

    @Test
    fun aHighEntropyPathIsRejected() {
        val patch = "--- /dev/null\n+++ b/qZ8vK2xW9pL4mN7rT1yU\n@@ -0,0 +1 @@\n+val a = 1\n"
        val r = ArtifactGate().admit(patch)
        assertTrue(r is GateResult.Rejected, "$r")
        assertTrue((r as GateResult.Rejected).why.contains("qZ8vK2xW9pL4mN7rT1yU"))
    }

    @Test
    fun theAdmittedTextIsFormatted() {
        val patch = "--- a/A.kt\n+++ b/A.kt\n@@ -1 +1 @@\n-\told   \n+val x = 1\r\n"
        val r = ArtifactGate().admit(patch) as GateResult.Admitted
        assertTrue(!r.patch.contains('\t'), r.patch)
        assertTrue(!r.patch.contains('\r'), r.patch)
    }

    @Test
    fun anOpenPolicyKeepsTheText() {
        val patch = clean + "Author: mallory\n"
        val r = ArtifactGate(borg.trikeshed.userspace.containment.Layer4ArtifactPolicy())
            .admit(patch) as GateResult.Admitted
        assertTrue(r.patch.contains("mallory"))
    }
}
