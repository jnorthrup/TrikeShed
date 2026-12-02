package borg.trikeshed.export

import borg.trikeshed.metrics.Counter
import borg.trikeshed.metrics.Gauge
import borg.trikeshed.metrics.Histogram
import borg.trikeshed.metrics.Metric
import borg.trikeshed.metrics.Timer
import borg.trikeshed.parse.jsonOf

interface MetricsExporter {
    fun export(metrics: List<Metric>): String
}

/** A Prometheus metric name: `[a-zA-Z_:][a-zA-Z0-9_:]*`; any other character becomes `_`, and a name that begins with a digit gains a leading `_`. */
internal fun promName(name: String): String =
    name.map { if (it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == ':') it else '_' }.joinToString("")
        .let { if (it.isEmpty() || it[0] in '0'..'9') "_$it" else it }

/** A Prometheus label name: a metric name without the colon. */
internal fun promLabelName(name: String): String = promName(name).replace(':', '_')

/** A label value in the text format: backslash, double quote and line feed are escaped, so a value cannot end its label or begin a series. */
internal fun promLabelValue(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

/** A sample value in the text format: `NaN`, `+Inf` and `-Inf` where Kotlin writes `NaN`, `Infinity` and `-Infinity`. */
internal fun promNumber(value: Double): String = when {
    value.isNaN() -> "NaN"
    value == Double.POSITIVE_INFINITY -> "+Inf"
    value == Double.NEGATIVE_INFINITY -> "-Inf"
    else -> value.toString()
}

class PrometheusExporter : MetricsExporter {
    override fun export(metrics: List<Metric>): String {
        val builder = StringBuilder()

        for (metric in metrics) {
            val name = promName(metric.name)
            val labels = metric.tags.entries.map { "${promLabelName(it.key)}=\"${promLabelValue(it.value)}\"" }
            fun withLabels(vararg extra: String): String = (labels + extra).let { if (it.isEmpty()) "" else it.joinToString(",", "{", "}") }
            val tagsString = withLabels()

            if (metric is Counter) {
                builder.append("# TYPE $name counter\n")
                builder.append("$name$tagsString ${metric.get()}\n")
            } else if (metric is Gauge) {
                builder.append("# TYPE $name gauge\n")
                builder.append("$name$tagsString ${promNumber(metric.get())}\n")
            } else if (metric is Histogram) {
                builder.append("# TYPE $name histogram\n")
                for (entry in metric.getBuckets().entries) {
                    builder.append("${name}_bucket${withLabels("le=\"${entry.key}\"")} ${entry.value}\n")
                }
                builder.append("${name}_bucket${withLabels("le=\"+Inf\"")} ${metric.getCount()}\n")
                builder.append("${name}_sum$tagsString ${promNumber(metric.getSum())}\n")
                builder.append("${name}_count$tagsString ${metric.getCount()}\n")
            } else if (metric is Timer) {
                builder.append("# TYPE $name summary\n")
                builder.append("${name}_count$tagsString ${metric.getCount()}\n")
                builder.append("${name}_sum$tagsString ${promNumber(metric.getTotalTime().inWholeNanoseconds.toDouble() / 1_000_000_000.0)}\n")
            }
        }

        return builder.toString()
    }
}

/** A JSON number; JSON has no `NaN` or `Infinity`, so a value that is neither a number nor finite is `null`. */
internal fun jsonNumber(value: Double): String = if (value.isNaN() || value.isInfinite()) "null" else value.toString()

class JsonExporter : MetricsExporter {
    override fun export(metrics: List<Metric>): String {
        val builder = StringBuilder()
        builder.append("[\n")
        
        var i = 0
        for (metric in metrics) {
            builder.append("  {\n")
            builder.append("    \"name\": ${jsonOf(metric.name)},\n")
            
            val tagsJson = metric.tags.entries.joinToString(", ") { "${jsonOf(it.key)}: ${jsonOf(it.value)}" }
            builder.append("    \"tags\": { $tagsJson },\n")
            
            if (metric is Counter) {
                builder.append("    \"type\": \"counter\",\n    \"value\": ${metric.get()}\n")
            } else if (metric is Gauge) {
                builder.append("    \"type\": \"gauge\",\n    \"value\": ${jsonNumber(metric.get())}\n")
            } else if (metric is Histogram) {
                builder.append("    \"type\": \"histogram\",\n")
                builder.append("    \"count\": ${metric.getCount()},\n")
                builder.append("    \"sum\": ${jsonNumber(metric.getSum())},\n")
                val bucketsJson = metric.getBuckets().entries.joinToString(", ") { "${jsonOf(it.key.toString())}: ${it.value}" }
                builder.append("    \"buckets\": { $bucketsJson }\n")
            } else if (metric is Timer) {
                builder.append("    \"type\": \"timer\",\n")
                builder.append("    \"count\": ${metric.getCount()},\n")
                builder.append("    \"total_time_seconds\": ${jsonNumber(metric.getTotalTime().inWholeNanoseconds.toDouble() / 1_000_000_000.0)}\n")
            }
            
            if (i < metrics.size - 1) {
                builder.append("  },\n")
            } else {
                builder.append("  }\n")
            }
            i++
        }
        
        builder.append("]")
        return builder.toString()
    }
}

class OpenTelemetryExporter : MetricsExporter {
    override fun export(metrics: List<Metric>): String {
        return "{\"resourceMetrics\": [{\"instrumentationLibraryMetrics\": [{\"metrics\": " + JsonExporter().export(metrics) + "}]}]}"
    }
}
