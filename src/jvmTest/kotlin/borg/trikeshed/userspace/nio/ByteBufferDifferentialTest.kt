package borg.trikeshed.userspace.nio

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue
import java.nio.ByteBuffer as Jdk
import java.nio.ByteOrder as JdkOrder

/**
 * The common [ByteBuffer] against `java.nio.ByteBuffer`, over random programs run on both in lockstep. What is compared is the discipline every
 * NIO buffer keeps and 76 files rely on: `0 <= mark <= position <= limit <= capacity`; a relative access is bounded by the limit, an absolute one
 * by the limit too; an access that fails changes nothing; a bulk transfer is all or nothing; a slice, a duplicate and a read-only view share their
 * bytes with the buffer they came from; a read-only view refuses every write; values read through either byte order are the same.
 * Whether an access throws is compared, not what it throws (the class throws IllegalArgumentException where the JDK has a taxonomy; no caller catches either).
 *
 * Not compared: `put(buffer)` of a buffer into itself (the JDK refuses it; here it copies onto itself and advances twice), and, because the class
 * means something else by it and a caller depends on that: `wrap(array, offset, length)` is a window over
 * array[offset until offset + length] at position 0 (the JDK's is the whole array positioned at offset); `slice(a, b)` is (begin, end), the JDK's
 * (index, length); `alignmentOffset`; `compareTo` (unsigned here, signed there); `hashCode`'s value; the byte order a derived buffer starts with
 * (here the parent's, there big-endian: both are set explicitly below).
 */
class ByteBufferDifferentialTest {
    private class Twin(val ours: ByteBuffer, val jdk: Jdk)

    private class Op(val name: String, val derives: Boolean = false, val ours: (ByteBuffer) -> Any?, val jdk: (Jdk) -> Any?)

    private fun norm(v: Any?): Any? = when (v) {
        is Float -> if (v.isNaN()) "NaN" else v.toRawBits()
        is Double -> if (v.isNaN()) "NaN" else v.toRawBits()
        is ByteArray -> v.toList()
        is ByteBuffer, is Jdk -> Unit
        else -> v
    }

    private fun outcome(f: () -> Any?): Any? = try { norm(f()) } catch (e: Throwable) { Threw }

    private object Threw { override fun toString() = "threw" }

    private fun nextOp(random: Random, t: Twin, pool: List<Twin>): Op {
        val cap = t.jdk.capacity()
        fun index() = random.nextInt(-2, cap + 3)
        fun length() = random.nextInt(0, cap + 3)
        fun bytes(n: Int) = ByteArray(n) { random.nextInt(256).toByte() }
        val other = pool[random.nextInt(pool.size)]
        return when (random.nextInt(58)) {
            0, 1 -> index().let { p -> Op("position($p)", ours = { it.position(p) }, jdk = { it.position(p) }) }
            2, 3 -> index().let { l -> Op("limit($l)", ours = { it.limit(l) }, jdk = { it.limit(l) }) }
            4 -> Op("mark()", ours = { it.mark() }, jdk = { it.mark() })
            5 -> Op("reset()", ours = { it.reset() }, jdk = { it.reset() })
            6 -> Op("clear()", ours = { it.clear() }, jdk = { it.clear() })
            7 -> Op("flip()", ours = { it.flip() }, jdk = { it.flip() })
            8 -> Op("rewind()", ours = { it.rewind() }, jdk = { it.rewind() })
            9 -> Op("compact()", ours = { it.compact() }, jdk = { it.compact() })
            10, 11, 12 -> Op("get()", ours = { it.get() }, jdk = { it.get() })
            13, 14 -> index().let { i -> Op("get(i)", ours = { it.get(i) }, jdk = { it.get(i) }) }
            15, 16, 17 -> bytes(1)[0].let { b -> Op("put(b)", ours = { it.put(b) }, jdk = { it.put(b) }) }
            18, 19 -> index().let { i -> bytes(1)[0].let { b -> Op("put(i, b)", ours = { it.put(i, b) }, jdk = { it.put(i, b) }) } }
            20 -> length().let { n -> Op("get(dst)", ours = { ByteArray(n).also { d -> it.get(d) } }, jdk = { ByteArray(n).also { d -> it.get(d) } }) }
            21 -> length().let { n -> Op("get(dst, off, len)", ours = { ByteArray(n + 2).also { d -> it.get(d, 1, n) } }, jdk = { ByteArray(n + 2).also { d -> it.get(d, 1, n) } }) }
            22 -> index().let { i -> length().let { n -> Op("get(i, dst, off, len)", ours = { ByteArray(n + 2).also { d -> it.get(i, d, 1, n) } }, jdk = { ByteArray(n + 2).also { d -> it.get(i, d, 1, n) } }) } }
            23 -> bytes(random.nextInt(0, cap + 3)).let { s -> Op("put(src)", ours = { it.put(s) }, jdk = { it.put(s) }) }
            24 -> bytes(random.nextInt(2, cap + 5)).let { s -> random.nextInt(0, s.size - 1).let { o -> Op("put(src, off, len)", ours = { it.put(s, o, s.size - 1 - o) }, jdk = { it.put(s, o, s.size - 1 - o) }) } }
            25 -> index().let { i -> bytes(random.nextInt(2, cap + 5)).let { s -> Op("put(i, src, off, len)", ours = { it.put(i, s, 1, s.size - 2) }, jdk = { it.put(i, s, 1, s.size - 2) }) } }
            26, 27 -> pool.filter { it !== t }.let { others -> if (others.isEmpty()) Op("remaining()", ours = { it.remaining() }, jdk = { it.remaining() })
                else others[random.nextInt(others.size)].let { src -> Op("put(buffer)", ours = { it.put(src.ours) }, jdk = { it.put(src.jdk) }) } }
            28 -> index().let { i -> index().let { o -> length().let { n -> Op("put(i, buffer, off, len)", ours = { it.put(i, other.ours, o, n) }, jdk = { it.put(i, other.jdk, o, n) }) } } }
            29 -> Op("getShort()", ours = { it.getShort() }, jdk = { it.getShort() })
            30 -> Op("getChar()", ours = { it.getChar() }, jdk = { it.getChar() })
            31, 32 -> Op("getInt()", ours = { it.getInt() }, jdk = { it.getInt() })
            33 -> Op("getLong()", ours = { it.getLong() }, jdk = { it.getLong() })
            34 -> Op("getFloat()", ours = { it.getFloat() }, jdk = { it.getFloat() })
            35 -> Op("getDouble()", ours = { it.getDouble() }, jdk = { it.getDouble() })
            36 -> index().let { i -> Op("getShort(i)", ours = { it.getShort(i) }, jdk = { it.getShort(i) }) }
            37, 38 -> index().let { i -> Op("getInt(i)", ours = { it.getInt(i) }, jdk = { it.getInt(i) }) }
            39 -> index().let { i -> Op("getLong(i)", ours = { it.getLong(i) }, jdk = { it.getLong(i) }) }
            40 -> index().let { i -> Op("getDouble(i)", ours = { it.getDouble(i) }, jdk = { it.getDouble(i) }) }
            41 -> random.nextInt().toShort().let { v -> Op("putShort(v)", ours = { it.putShort(v) }, jdk = { it.putShort(v) }) }
            42, 43 -> random.nextInt().let { v -> Op("putInt(v)", ours = { it.putInt(v) }, jdk = { it.putInt(v) }) }
            44 -> random.nextLong().let { v -> Op("putLong(v)", ours = { it.putLong(v) }, jdk = { it.putLong(v) }) }
            45 -> random.nextInt().let { v -> Op("putChar(v)", ours = { it.putChar(v.toChar()) }, jdk = { it.putChar(v.toChar()) }) }
            46 -> random.nextInt().let { v -> Op("putFloat(v)", ours = { it.putFloat(Float.fromBits(v)) }, jdk = { it.putFloat(Float.fromBits(v)) }) }
            47 -> random.nextLong().let { v -> Op("putDouble(v)", ours = { it.putDouble(Double.fromBits(v)) }, jdk = { it.putDouble(Double.fromBits(v)) }) }
            48 -> index().let { i -> random.nextInt().let { v -> Op("putInt(i, v)", ours = { it.putInt(i, v) }, jdk = { it.putInt(i, v) }) } }
            49 -> index().let { i -> random.nextLong().let { v -> Op("putLong(i, v)", ours = { it.putLong(i, v) }, jdk = { it.putLong(i, v) }) } }
            50 -> index().let { i -> random.nextInt().toShort().let { v -> Op("putShort(i, v)", ours = { it.putShort(i, v) }, jdk = { it.putShort(i, v) }) } }
            51 -> random.nextBoolean().let { big -> Op("order($big)", ours = { it.order(if (big) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN) }, jdk = { it.order(if (big) JdkOrder.BIG_ENDIAN else JdkOrder.LITTLE_ENDIAN) }) }
            52 -> Op("duplicate()", derives = true, ours = { it.duplicate().order(ByteOrder.BIG_ENDIAN) }, jdk = { it.duplicate().order(JdkOrder.BIG_ENDIAN) })
            53 -> Op("slice()", derives = true, ours = { it.slice().order(ByteOrder.BIG_ENDIAN) }, jdk = { it.slice().order(JdkOrder.BIG_ENDIAN) })
            54 -> Op("asReadOnlyBuffer()", derives = true, ours = { it.asReadOnlyBuffer().order(ByteOrder.BIG_ENDIAN) }, jdk = { it.asReadOnlyBuffer().order(JdkOrder.BIG_ENDIAN) })
            55 -> Op("equals(buffer)", ours = { it == other.ours }, jdk = { it == other.jdk })
            56 -> Op("mismatch(buffer)", ours = { it.mismatch(other.ours) }, jdk = { it.mismatch(other.jdk) })
            else -> Op("remaining()", ours = { it.remaining() to it.hasRemaining() }, jdk = { it.remaining() to it.hasRemaining() })
        }
    }

    /** The first field in which the pool's buffers differ, or null. */
    private fun differ(pool: List<Twin>, oursArray: ByteArray, jdkArray: ByteArray): String? {
        for ((n, t) in pool.withIndex()) {
            val fields = listOf(
                "position" to (t.ours.position() to t.jdk.position()),
                "limit" to (t.ours.limit() to t.jdk.limit()),
                "capacity" to (t.ours.capacity() to t.jdk.capacity()),
                "readOnly" to (t.ours.isReadOnly() to t.jdk.isReadOnly()),
                "bigEndian" to ((t.ours.order() == ByteOrder.BIG_ENDIAN) to (t.jdk.order() == JdkOrder.BIG_ENDIAN)),
                "mark" to (outcome { t.ours.duplicate().reset().position() } to outcome { t.jdk.duplicate().reset().position() }),
            )
            for ((name, pair) in fields) if (pair.first != pair.second) return "buffer $n $name: ours ${pair.first}, jdk ${pair.second}"
        }
        if (!oursArray.contentEquals(jdkArray)) {
            val at = oursArray.indices.first { oursArray[it] != jdkArray[it] }
            return "bytes differ at $at: ours ${oursArray[at]}, jdk ${jdkArray[at]}"
        }
        return null
    }

    @Test
    fun theCommonByteBufferKeepsTheDisciplineOfTheJdkOverRandomPrograms() {
        val kinds = LinkedHashMap<String, MutableList<String>>()
        for (seed in 0 until 400) {
            val random = Random(seed)
            val cap = listOf(0, 1, 3, 8, 17, 40)[seed % 6]
            val initial = ByteArray(cap) { random.nextInt(256).toByte() }
            val oursArray = initial.copyOf()
            val jdkArray = initial.copyOf()
            val pool = mutableListOf(Twin(ByteBuffer.wrap(oursArray), Jdk.wrap(jdkArray)))
            for (step in 0 until 90) {
                val t = pool[random.nextInt(pool.size)]
                val op = nextOp(random, t, pool)
                var oursResult: Any? = null
                var jdkResult: Any? = null
                val o = try { oursResult = op.ours(t.ours); norm(oursResult) } catch (e: Throwable) { Threw }
                val j = try { jdkResult = op.jdk(t.jdk); norm(jdkResult) } catch (e: Throwable) { Threw }
                val where = "seed $seed step $step on buffer ${pool.indexOf(t)}"
                val problem = when {
                    o != j -> "answers differ: ours $o, jdk $j"
                    else -> differ(pool, oursArray, jdkArray)?.let { "after it, $it" }
                }
                if (problem != null) {
                    kinds.getOrPut(op.name.substringBefore('(') + "(" + op.name.substringAfter('(').let { if (it.length > 12) "..." else it }) { ArrayList() }.add("$where: $problem")
                    break
                }
                if (op.derives && o !== Threw && pool.size < 6) pool += Twin(oursResult as ByteBuffer, jdkResult as Jdk)
            }
        }
        assertTrue(kinds.isEmpty(), "${kinds.values.sumOf { it.size }} of 400 programs diverged first at " + kinds.size + " kinds of step:\n" +
            kinds.entries.joinToString("\n") { (k, v) -> "  $k: ${v.size} programs, e.g. ${v.first()}" })
    }
}
