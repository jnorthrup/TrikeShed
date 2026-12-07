package borg.trikeshed.export

import borg.trikeshed.metrics.DefaultCounter
import borg.trikeshed.metrics.DefaultGauge
import borg.trikeshed.metrics.DefaultHistogram
import borg.trikeshed.parse.reifyStrict
import kotlin.test.*

/** The metrics exporters write JSON and Prometheus text that parse, whatever a metric is called and whatever its tags say. */
class ExportAdaptersTest {
    private val hostile = mapOf("path" to "/a\"b\\c", "note" to "line one\nhttp_requests_total{x=\"y\"} 99", "q\"k" to "v")

    private fun metrics() = listOf(
        DefaultCounter("http.requests-total", hostile).also { it.inc(3) },
        DefaultGauge("temp \"c\"", emptyMap()).also { it.set(Double.NaN) },
        DefaultGauge("load", emptyMap()).also { it.set(Double.POSITIVE_INFINITY) },
        DefaultHistogram("latency", hostile, listOf(0.5, 1.0)).also { it.observe(0.25); it.observe(0.75) },
    )

    @Test fun theJsonIsJsonWhateverTheNamesAndTagsHold() {
        val text = JsonExporter().export(metrics())
        val parsed = reifyStrict(text) as List<*>
        assertEquals(4, parsed.size)
        val counter = parsed[0] as Map<*, *>
        assertEquals("http.requests-total", counter["name"])
        assertEquals(hostile, (counter["tags"] as Map<*, *>).entries.associate { it.key.toString() to it.value.toString() })
        assertEquals(3.0, counter["value"])
        assertEquals("temp \"c\"", (parsed[1] as Map<*, *>)["name"])
        assertNull((parsed[1] as Map<*, *>)["value"], "NaN is not a JSON number")
        assertNull((parsed[2] as Map<*, *>)["value"], "Infinity is not a JSON number")
        assertEquals(1.0, (parsed[3] as Map<*, *>)["sum"] as Double, 1e-9)
        assertEquals(1.0, ((parsed[3] as Map<*, *>)["buckets"] as Map<*, *>)["0.5"])
        val wrapped = reifyStrict(OpenTelemetryExporter().export(metrics())) as Map<*, *>
        assertEquals(1, (wrapped["resourceMetrics"] as List<*>).size)
    }

    /** A line of the text exposition format: a comment, or `name{label="value",...} number`. */
    private val sample = Regex("""[a-zA-Z_:][a-zA-Z0-9_:]*(\{([a-zA-Z_][a-zA-Z0-9_]*="([^"\\\n]|\\.)*"(,|(?=\})))*\})? (-?[0-9.eE+-]+|NaN|\+Inf|-Inf)""")

    @Test fun thePrometheusTextHasOnlyTheSeriesItWasGiven() {
        val text = PrometheusExporter().export(metrics())
        val lines = text.trimEnd('\n').split('\n')
        val wrong = lines.filter { !it.startsWith("# TYPE ") && !sample.matches(it) }
        assertEquals(emptyList(), wrong, text)
        assertEquals(1, lines.count { it.startsWith("http_requests_total{") && !it.contains("_bucket") }, "a tag value that holds a line of text did not begin a series of its own")
        assertTrue("""path="/a\"b\\c"""" in text && """note="line one\nhttp_requests_total{x=\"y\"} 99"""" in text, text)
        assertTrue("load +Inf" in text && "temp__c_ NaN" in text, text)
        assertTrue("""latency_bucket{path="/a\"b\\c",note="line one\nhttp_requests_total{x=\"y\"} 99",q_k="v",le="0.5"} 1""" in text, text)
    }
}
