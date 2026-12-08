@file:OptIn(ExperimentalEncodingApi::class)

package borg.trikeshed.modelmetadata

import borg.trikeshed.job.sha256
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The C1–C5 checker over listings built the way CONTRACT H4 builds them: the descriptor's
 * `data` is the facts bytes in base64, `digest` their sha256, `size` their length.
 */
class ModelMetadataCheckTest {

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { it.toInt().and(0xff).toString(16).padStart(2, '0') }

    private fun item(factsJson: String, model: String): String {
        val raw = factsJson.encodeToByteArray()
        return """{"id":"$model","object":"model","describedby":[{"mediaType":"application/json",""" +
            """"digest":"sha256:${hex(sha256(raw))}","size":${raw.size},"data":"${Base64.encode(raw)}"}]}"""
    }

    private fun listing(factsJson: String, model: String = "test-model"): String =
        """{"data":[${item(factsJson, model)}]}"""

    private val facts = """{"${'$'}schema":"https://0xcopy.github.io/models-metadata/schemas/facts.v0.json",""" +
        """"layer":"provider","limit":{"context":8192,"output":1024}}"""

    @Test fun readsThePublishedLimits() {
        val outcome = ModelMetadataCheck.read(listing(facts))
        val read = assertNotNull(outcome.facts)
        assertEquals("test-model", read.model)
        assertEquals("provider", read.layer)
        assertEquals(8192, read.context)
        assertEquals(1024, read.output)
        assertTrue(outcome.warnings.isEmpty(), outcome.warnings.toString())
    }

    @Test fun aTamperedDigestIsIgnoredWithAWarning() {
        val raw = facts.encodeToByteArray()
        val bad = """{"data":[{"id":"test-model","describedby":[{"mediaType":"application/json",""" +
            """"digest":"sha256:${"0".repeat(64)}","size":${raw.size},"data":"${Base64.encode(raw)}"}]}]}"""
        val outcome = ModelMetadataCheck.read(bad)
        assertNull(outcome.facts)
        assertTrue(outcome.warnings.any { "digest mismatch" in it }, outcome.warnings.toString())
    }

    @Test fun badBase64IsIgnoredWithAWarning() {
        val bad = """{"data":[{"id":"test-model","describedby":[{"mediaType":"application/json",""" +
            """"digest":"sha256:${"0".repeat(64)}","size":3,"data":"!!!"}]}]}"""
        val outcome = ModelMetadataCheck.read(bad)
        assertNull(outcome.facts)
        assertTrue(outcome.warnings.any { "bad base64" in it }, outcome.warnings.toString())
    }

    @Test fun wrongTypedLimitsAreIgnoredIndividually() {
        val wrong = """{"layer":"provider","limit":{"context":"8192","output":1.5}}"""
        val outcome = ModelMetadataCheck.read(listing(wrong))
        val read = assertNotNull(outcome.facts)
        assertNull(read.context)
        assertNull(read.output)
        assertEquals(2, outcome.warnings.size, outcome.warnings.toString())
    }

    @Test fun noDescriptorBehavesAsWithoutTheIntegration() {
        val outcome = ModelMetadataCheck.read("""{"data":[{"id":"test-model"}]}""")
        assertNull(outcome.facts)
        assertTrue(outcome.warnings.any { "no application/json" in it }, outcome.warnings.toString())
    }

    @Test fun wantedModelSelectsItsOwnItem() {
        val both = """{"data":[${item(facts.replace("8192", "4096"), "other-model")},${item(facts, "test-model")}]}"""
        val outcome = ModelMetadataCheck.read(both, wantedModel = "test-model")
        assertEquals(8192, assertNotNull(outcome.facts).context)
    }

    @Test fun precedenceIsUserThenFactsThenBundled() {
        val facts = ModelFacts("m", "provider", context = 8192, output = 1024)
        assertEquals(4096, ModelMetadataCheck.effectiveContext(4096, facts, 2048))
        assertEquals(8192, ModelMetadataCheck.effectiveContext(null, facts, 2048))
        assertEquals(2048, ModelMetadataCheck.effectiveContext(null, null, 2048))
        assertEquals(1024, ModelMetadataCheck.effectiveOutput(null, facts, null))
    }
}
