package borg.trikeshed.host

import borg.trikeshed.job.ContentId
import borg.trikeshed.userspace.containment.CommitSynthesizer
import borg.trikeshed.userspace.containment.EntropyPathScanner
import borg.trikeshed.userspace.containment.Layer4ArtifactPolicy
import borg.trikeshed.userspace.containment.PatchAstLinter

/** What the gate decided about one patch. */
sealed class GateResult {
    /** It crosses: its normalized text, its identity and the paths it touched. */
    data class Admitted(val id: ContentId, val patch: String, val touched: List<String>) : GateResult()

    data class Rejected(val why: String) : GateResult()
}

/**
 * Doc 04 §4 as one gate: a patch is linted, its author trailers are dropped, it is formatted, its
 * touched paths are checked for entropy, and it crosses only as a [ContentId]. It is the ingestion
 * seam the artifact policy describes; the text it admits is all a later instance may see, and the
 * id is its identity, not its provenance.
 */
class ArtifactGate(
    val policy: Layer4ArtifactPolicy = Layer4ArtifactPolicy(
        astEnforcement = true,
        stripAuthorMetadata = true,
        deterministicFormatter = true,
    ),
) {
    fun admit(patch: String): GateResult {
        if (policy.astEnforcement) {
            val lint = PatchAstLinter.lint(patch)
            if (!lint.clean) return GateResult.Rejected(lint.reason ?: "the linter refused it")
        }
        val normalized = CommitSynthesizer.synthesize(patch, policy)
        val touched = touchedPaths(normalized)
        val suspicious = EntropyPathScanner.scanTouchedPaths(touched)
        if (suspicious.isNotEmpty()) {
            return GateResult.Rejected(suspicious.joinToString("high-entropy path: ", "; ") { "${it.path} (${it.entropy})" })
        }
        return GateResult.Admitted(ContentId.of(normalized.encodeToByteArray()), normalized, touched)
    }

    /** The paths a unified patch touches, from its `---`/`+++` lines, `/dev/null` and duplicates left out. */
    fun touchedPaths(patch: String): List<String> {
        val out = mutableListOf<String>()
        for (line in patch.lineSequence()) {
            val path = when {
                line.startsWith("+++ ") -> line.removePrefix("+++ ").substringBefore('\t').removePrefix("b/")
                line.startsWith("--- ") -> line.removePrefix("--- ").substringBefore('\t').removePrefix("a/")
                else -> null
            }
            if (path != null && path != "/dev/null" && path !in out) out += path
        }
        return out
    }
}
