package borg.trikeshed.ts

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * borg.trikeshed.ts.KernelsTs is written in TypeScript (src/tsMain) and built by -PmlnixTs through tsgo, kir, Son and the kir
 * JVM backend. Kotlin calls it here, and each result is checked against Node running the same source on the same inputs:
 * a double by its IEEE-754 bits (every NaN alike), a boolean as itself. Inputs reach Node as bits, so -0, NaN and the
 * infinities arrive exactly.
 */
class KernelsTsTest {
    val special = doubleArrayOf(0.0, -0.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.MIN_VALUE, Double.MAX_VALUE)

    fun bits(x: Double): String = "%016x".format(java.lang.Double.doubleToLongBits(x))

    /** The cases: a kernel's name and its arguments, the edges and a seeded spread. */
    fun cases(): Array<Pair<String, DoubleArray>> {
        val rnd = java.util.Random(7)
        val out = ArrayList<Pair<String, DoubleArray>>()
        for (n in 0..100) { out += "fib" to doubleArrayOf(n.toDouble()); out += "collatzSteps" to doubleArrayOf(n.toDouble()); out += "isPrime" to doubleArrayOf(n.toDouble()) }
        for (x in doubleArrayOf(1476.0, 1477.0, -3.0, 2.5, 1e-300, 27.0, 97.0, 7919.0, 7917.0, 1e9 + 7, 2147483647.0, 0.5, -7.0)) {
            out += "fib" to doubleArrayOf(x); out += "collatzSteps" to doubleArrayOf(x); out += "isPrime" to doubleArrayOf(x) }
        // fib and isPrime loop up to their argument (or its root): only the specials that end
        for (s in special) { if (s < 1e300) { out += "fib" to doubleArrayOf(s); out += "isPrime" to doubleArrayOf(s) }
            for (t in special) { out += "clamp" to doubleArrayOf(s, t, 1.0); out += "gcd" to doubleArrayOf(s, t); out += "ipow" to doubleArrayOf(s, 3.0) } }
        repeat(300) {
            val a = (rnd.nextInt(2_000_001) - 1_000_000).toDouble(); val b = (rnd.nextInt(2_001) - 1_000).toDouble()
            out += "gcd" to doubleArrayOf(a, b)
            out += "clamp" to doubleArrayOf(rnd.nextGaussian() * 100, rnd.nextGaussian() * 50, rnd.nextGaussian() * 50)
            out += "ipow" to doubleArrayOf(rnd.nextGaussian() * 3, rnd.nextInt(40).toDouble())
        }
        return out.toTypedArray()
    }

    /** A kernel called from Kotlin, its result as the comparison prints it. */
    fun kotlinSide(name: String, a: DoubleArray): String = when (name) {
        "fib" -> bits(KernelsTs.fib(a[0]))
        "clamp" -> bits(KernelsTs.clamp(a[0], a[1], a[2]))
        "gcd" -> bits(KernelsTs.gcd(a[0], a[1]))
        "collatzSteps" -> bits(KernelsTs.collatzSteps(a[0]))
        "isPrime" -> KernelsTs.isPrime(a[0]).toString()
        "ipow" -> bits(KernelsTs.ipow(a[0], a[1]))
        else -> error(name)
    }

    @Test fun kernelsAgreeWithNode() {
        val node = System.getProperty("trikeshed.ts.node") ?: error("-PmlnixTs passes trikeshed.ts.node")
        val source = System.getProperty("trikeshed.ts.source") ?: error("-PmlnixTs passes trikeshed.ts.source")
        val cs = cases()
        val script = """
            import { pathToFileURL } from "node:url";
            import { readFileSync } from "node:fs";
            const m = await import(pathToFileURL(process.argv[1]).href);
            const d = (h) => { const b = Buffer.from(h, "hex"); return b.readDoubleBE(0); };
            const bits = (x) => { if (Number.isNaN(x)) return "7ff8000000000000"; const b = Buffer.alloc(8); b.writeDoubleBE(x); return b.toString("hex"); };
            for (const line of readFileSync(0, "utf8").split("\n")) { if (!line) continue;
              const [f, ...a] = line.split(" "); const r = m[f](...a.map(d));
              console.log(typeof r === "boolean" ? String(r) : bits(r)); }
        """.trimIndent()
        val p = ProcessBuilder(node, "--experimental-strip-types", "--no-warnings", "--input-type=module", "-e", script, source).start()
        p.outputStream.bufferedWriter().use { w -> for ((f, a) in cs) w.write(f + a.joinToString(" ", " ") { "%016x".format(java.lang.Double.doubleToRawLongBits(it)) } + "\n") }
        val got = p.inputStream.bufferedReader().readLines()
        val err = p.errorStream.bufferedReader().readText()
        assertEquals(0, p.waitFor(), err)
        assertEquals(cs.size, got.size, err)
        var wrong = 0
        val shown = StringBuilder()
        for ((i, c) in cs.withIndex()) { val k = kotlinSide(c.first, c.second)
            if (k != got[i]) { wrong++; if (wrong <= 5) shown.append("${c.first}${c.second.contentToString()}: Kotlin $k, Node ${got[i]}\n") } }
        println("KernelsTs vs Node: ${cs.size - wrong} same, $wrong wrong")
        assertEquals(0, wrong, shown.toString())
    }
}
