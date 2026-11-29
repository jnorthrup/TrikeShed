package borg.trikeshed.lib

/***
 * translate human readable numbers to Number values, converting to lowercase first, using 1024 by default unless specified otherwise;
 * a trailing "b" (bytes) is dropped first, so "10mb" and "10m" read the same
 */
fun String.readableUnitsToNumber(decimal: Boolean = false): Number {
    val value = this.trim().lowercase().removeSuffix("b")
    val multiplier = if (decimal) 1000.0 else 1024.0
    val suffix = when {
        value.endsWith("k") -> multiplier
        value.endsWith("m") -> multiplier * multiplier
        value.endsWith("g") -> multiplier * multiplier * multiplier
        value.endsWith("t") -> multiplier * multiplier * multiplier * multiplier
        value.endsWith("p") -> multiplier * multiplier * multiplier * multiplier * multiplier
        value.endsWith("e") -> multiplier * multiplier * multiplier * multiplier * multiplier * multiplier
        else -> 1.0
    }
    val number = value.removeSuffix("k").removeSuffix("m").removeSuffix("g").removeSuffix("t")
        .removeSuffix("p").removeSuffix("e").trim().toDouble()
    return number * suffix
}

/**
 * human readable bytecounts using 1.xx format
 */
val Long.humanReadableByteCountIEC: String
    get() = unitizer(1024, "KMGTPE", "i")

/**
 * human readable bytecounts using 1.xx format
 */
val Long.humanReadableByteCountSI: String
    get() = unitizer(1000, "kMGTPE", "")

fun Long.unitizer(base: Int, prefixes: String, infix: String): String {
    if (this == Long.MIN_VALUE) return "-" + Long.MAX_VALUE.unitizer(base, prefixes, infix)
    if (this < 0) return "-" + (-this).unitizer(base, prefixes, infix)
    if (this < base) return this.toString() + " B"
    // divide until under the base: a logarithm cannot tell 1024^5 - 1 from 1024^5 and printed it as 0.99 PiB
    var exp = 0
    var scaled = this.toDouble()
    while (scaled >= base) { scaled /= base; exp++ }
    // one decimal, truncated, by integer arithmetic: Double.toString is "1.0" on the JVM and "1" on JS, and string formatting is not common
    val tenths = (scaled * 10).toLong()
    return "${tenths / 10}.${tenths % 10} " + prefixes[exp - 1] + infix + "B"
}
