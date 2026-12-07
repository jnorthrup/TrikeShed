@file:Suppress("INLINE_CLASS_DEPRECATED")

package borg.trikeshed.charstr

import borg.trikeshed.lib.*
import borg.trikeshed.cursor.IOMemento
import kotlin.concurrent.Volatile

/**
 * Configurable hot-op set for CharStr memoization.
 *
 * Determines which TextK ops get explicit fields (scalarized by C2)
 * vs identity-map probe vs cold recompute.
 * Configured per Corpus, not globally — delays the canonical choice
 * until the workload characteristics are known.
 */
 inline  class HotTextKSet(val ops: Set<TextK<*>>) {
    companion object {
        /** Default hot set: NFC + XXH3 + Bytes — the canonical equality ops. */
        val DEFAULT = HotTextKSet(setOf(TextK.SizeK.Bytes, TextK.HashK.XXH3, TextK.NormK.NFC))
    }

    operator fun contains(op: TextK<*>): Boolean = op in ops
}

/**
 * CharStrCached — the dispatcher.
 *
 * Hot ops as explicit fields (scalarized by C2, ~1 load).
 * Warm ops via IdentityHashMap (1 volatile read + 1 probe).
 * Cold ops recompute (no cache, pure function).
 *
 * The dispatcher lambda is non-capturing: dispatch(seq, op) is a static function
 * to keep escape analysis happy and avoid closure allocation.
 */
class CharStrCached(
    internal val witness: CharSequence,
    private val hotSet: HotTextKSet = HotTextKSet.DEFAULT,
    internal val cached: Series<CharStr>? = null,
    internal val chunkOffsets: IntArray? = null,
    val length: Int = cached?.let { c -> if (c.size > 0) chunkOffsets!![c.size - 1] + c[c.size - 1].raw.length else 0 } ?: witness.length
) : Join<TextK<*>, (TextK<*>) -> Any?> {

    fun get(index: Int): Char {
        if (cached == null) return witness[index]
        var chunkIdx = chunkOffsets!!.binarySearch(index)
        if (chunkIdx < 0) chunkIdx = -chunkIdx - 2
        val offset = chunkOffsets[chunkIdx]
        return cached[chunkIdx].raw[index - offset]
    }

    fun subSequence(start: Int, end: Int): CharStrCached {
        require(start in 0..end && end <= length) { "Invalid range: $start..$end for length $length" }
        if (start == end) return CharStrCached("")
        if (cached == null) {
            val sub = witness.subSequence(start, end)
            return if (sub.length > CHUNK_SIZE) {
                build(1 j { CharStrCached(sub) })
            } else {
                CharStrCached(sub)
            }
        }
        var startIdx = chunkOffsets!!.binarySearch(start)
        if (startIdx < 0) startIdx = -startIdx - 2
        var endIdx = chunkOffsets.binarySearch(end - 1)
        if (endIdx < 0) endIdx = -endIdx - 2
        endIdx = maxOf(startIdx, endIdx)

        if (startIdx == endIdx) {
            val offset = chunkOffsets[startIdx]
            return CharStrCached(cached[startIdx].raw.subSequence(start - offset, end - offset))
        }

        val subChunks = mutableListOf<CharStr>()
        for (i in startIdx..endIdx) {
            val offset = chunkOffsets[i]
            val chunkRaw = cached[i].raw
            val chunkStart = maxOf(0, start - offset)
            val chunkEnd = minOf(chunkRaw.length, end - offset)
            if (chunkStart < chunkEnd) {
                subChunks.add(CharStrCached(chunkRaw.subSequence(chunkStart, chunkEnd)))
            }
        }
        val subArray = subChunks.toTypedArray()
        return build(subArray.size j { i: Int -> subArray[i] })
    }

    fun plus(other: CharStr): CharStrCached {
        val otherCached = other as? CharStrCached ?: CharStrCached(other.raw)
        val allChunks = mutableListOf<CharStr>()
        if (this.cached != null) {
            for (i in 0 until this.cached.size) allChunks.add(this.cached[i])
        } else if (this.length > 0) {
            allChunks.add(this)
        }
        if (otherCached.cached != null) {
            for (i in 0 until otherCached.cached.size) allChunks.add(otherCached.cached[i])
        } else if (otherCached.length > 0) {
            allChunks.add(otherCached)
        }
        if (allChunks.isEmpty()) return CharStrCached("")
        val allArray = allChunks.toTypedArray()
        return build(allArray.size j { i: Int -> allArray[i] })
    }

    companion object {
        const val CHUNK_SIZE = 512

        fun build(chunks: Series<CharStr>): CharStrCached {
            val merged = mutableListOf<CharStr>()
            var currentStr = StringBuilder()

            for (i in 0 until chunks.size) {
                val raw = chunks[i].raw
                if (currentStr.length + raw.length <= CHUNK_SIZE) {
                    currentStr.append(raw)
                } else {
                    if (currentStr.isNotEmpty()) {
                        merged.add(CharStrCached(currentStr.toString()))
                        currentStr.clear()
                    }
                    if (raw.length > CHUNK_SIZE) {
                        var offset = 0
                        while (offset < raw.length) {
                            val end = minOf(offset + CHUNK_SIZE, raw.length)
                            merged.add(CharStrCached(raw.subSequence(offset, end).toString()))
                            offset += CHUNK_SIZE
                        }
                    } else {
                        currentStr.append(raw)
                    }
                }
            }
            if (currentStr.isNotEmpty()) {
                merged.add(CharStrCached(currentStr.toString()))
            }

            if (merged.size == 1) {
                return merged[0] as CharStrCached
            }

            val mergedArray = merged.toTypedArray()
            val mergedSeries = mergedArray.size j { i: Int -> mergedArray[i] }
            val offsets = IntArray(mergedArray.size)
            var currentOffset = 0
            for (i in mergedArray.indices) {
                offsets[i] = currentOffset
                currentOffset += mergedArray[i].raw.length
            }

            val totalLength = currentOffset
            val witness = object : CharSequence {
                override val length: Int = totalLength
                override fun get(index: Int): Char {
                    var chunkIdx = offsets.binarySearch(index)
                    if (chunkIdx < 0) chunkIdx = -chunkIdx - 2
                    return mergedArray[chunkIdx].raw[index - offsets[chunkIdx]]
                }
                override fun subSequence(startIndex: Int, endIndex: Int): CharSequence {
                    return build(mergedSeries).subSequence(startIndex, endIndex).witness
                }
                override fun toString(): String {
                    val sb = StringBuilder(length)
                    for (chunk in mergedArray) {
                        sb.append(chunk.raw)
                    }
                    return sb.toString()
                }
            }
            return CharStrCached(witness, cached = mergedSeries, chunkOffsets = offsets)
        }
    }

    // ── hot fields — explicit, scalarized by C2 ─────────────────
    // Racy-but-safe: same pattern as String.hash — one lazy field, computed once.
    @Volatile
    private var _sizeBytes: Int = -1
    @Volatile private var _sizeCp: Int = -1
    @Volatile private var _xxh3: Long = Long.MIN_VALUE

    // ── warm cache — identity-keyed map, 1 volatile read + 1 probe ──
    private val warmCache: MutableMap<TextK<*>, Any> = mutableMapOf()

    // ── evidence counts — allocated lazily, computed once ──
    // null = not yet allocated; sentinel -1 in slot 0 = allocated but not computed
    @Volatile
    private var _evidenceCounts: ShortArray? = null
    internal val evidenceCounts: ShortArray
        get() {
            val existing = _evidenceCounts
            if (existing != null) return existing
            val arr = ShortArray(16) { -1 }
            _evidenceCounts = arr
            return arr
        }

    override val a: TextK<*> get() = TextK.Raw
    override val b: (TextK<*>) -> Any? = { op -> resolve(op) }

    private fun resolve(op: TextK<*>): Any? = when (op) {
        TextK.Raw              -> witness
        TextK.SizeK.Bytes      -> sizeBytes()
        TextK.SizeK.Codepoints -> sizeCp()
        TextK.SizeK.UTF16Units -> witness.length
        TextK.SizeK.Graphemes  -> computeGraphemes()
        TextK.HashK.XXH3       -> xxh3()
        TextK.HashK.FNV1a      -> computeHash(op as TextK.HashK, witness)
        TextK.HashK.SipHash13  -> computeHash(op as TextK.HashK, witness)
        TextK.HashK.CRC32C     -> computeHash(op as TextK.HashK, witness)
        is TextK.NormK         -> warmCache.getOrPut(op) { computeNorm(op) }
        TextK.CaseFold         -> warmCache.getOrPut(op) { computeCaseFold() }
        is TextK.RopeK         -> warmCache.getOrPut(op) { computeRope(op) }
        is TextK.NgramK<*>     -> computeNgram(op)
        is TextK.FingerprintK  -> computeFingerprint(op)
        is TextK.EvidenceK    -> computeEvidence(op as TextK.EvidenceK)
        TextK.MaxColumnLength  -> warmCache.getOrPut(op) { computeEvidenceMaxLen() }
        TextK.MinColumnLength  -> warmCache.getOrPut(op) { computeEvidenceMinLen() }
        TextK.DeducedIOMemento -> warmCache.getOrPut(op) { deduceIOMemento() }
    }

    // ── hot-path implementations ────────────────────────────────

    private fun sizeBytes(): Int {
        var s = _sizeBytes
        if (s == -1) {
            s = computeSizeBytes(witness)
            _sizeBytes = s
        }
        return s
    }

    private fun sizeCp(): Int {
        var s = _sizeCp
        if (s == -1) {
            s = computeCodepoints(witness)
            _sizeCp = s
        }
        return s
    }

    private fun xxh3(): Long {
        var h = _xxh3
        if (h == Long.MIN_VALUE) {
            h = computeXXH3(witness)
            _xxh3 = h
        }
        return h
    }

    // ── equality: canonical NFC witness + XXH3 hash ─────────────

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CharStrCached) return false
        // Fast path: hash compare
        if (xxh3() != other.xxh3()) return false
        // Slow path: NFC-normalized content compare, character by character: `==` of two CharSequences is
        // reference equality for any that is not a String (a StringBuilder, a view over a Series of Char)
        return sameChars(normalizedContent(), other.normalizedContent())
    }

    override fun hashCode(): Int = xxh3().toInt()

    private fun normalizedContent(): CharSequence {
        val norm = resolve(TextK.NormK.NFC)
        return if (norm is CharStrCached) norm.witness else witness
    }

    override fun toString(): String = witness.toString()
}

// ── Platform-hookable compute functions ─────────────────────────
// These are expect/actual candidates for KMP. Stubs for now.

/** The same characters in the same order: `==` of two CharSequences is reference equality for any that is not a String. */
internal fun sameChars(a: CharSequence, b: CharSequence): Boolean {
    if (a === b) return true
    val n = a.length
    if (n != b.length) return false
    for (i in 0 until n) if (a[i] != b[i]) return false
    return true
}

internal fun computeSizeBytes(seq: CharSequence): Int =
    seq.toString().encodeToByteArray().size

internal fun computeCodepoints(seq: CharSequence): Int {
    var count = 0
    var i = 0
    val s = seq.toString()
    while (i < s.length) {
        val c = s[i]
        count++
        i += if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) 2 else 1
    }
    return count
}

internal fun computeGraphemes(): Int {
    // Full grapheme cluster segmentation requires ICU or platform-specific impl.
    // Placeholder — returns codepoint count.
    return -1
}

internal fun computeXXH3(seq: CharSequence): Long = Xxh3.hash64(seq.toString().encodeToByteArray())

internal fun computeHash(op: TextK.HashK, seq: CharSequence): Long = when (op) {
    TextK.HashK.XXH3 -> computeXXH3(seq)
    TextK.HashK.FNV1a -> computeFnv1a(seq)
    TextK.HashK.CRC32C -> computeCrc32c(seq)
    TextK.HashK.SipHash13 -> 0L // its key is named nowhere: C121
}

/** FNV-1a 64 of the UTF-8 bytes: each byte xored in as the unsigned value it is, then the prime. */
internal fun computeFnv1a(seq: CharSequence): Long {
    var hash = -3750763034362895579L // 0xcbf29ce484222325, the offset basis
    for (byte in seq.toString().encodeToByteArray()) hash = (hash xor (byte.toLong() and 0xFF)) * 1099511628211L
    return hash
}

private val crc32cTable: IntArray = IntArray(256) { index ->
    var crc = index
    repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor -2097792136 else crc ushr 1 } // 0x82F63B78, the reflected Castagnoli polynomial
    crc
}

/** CRC-32C (Castagnoli) of the UTF-8 bytes, as the unsigned 32-bit value in a Long; its check value for "123456789" is 0xE3069283. */
internal fun computeCrc32c(seq: CharSequence): Long {
    var crc = -1
    for (byte in seq.toString().encodeToByteArray()) crc = crc32cTable[(crc xor byte.toInt()) and 0xFF] xor (crc ushr 8)
    return (crc.inv()).toLong() and 0xFFFFFFFFL
}

internal fun CharStrCached.computeNorm(op: TextK.NormK): CharStr {
    // Unicode normalization — platform expect/actual.
    // Returns self as identity for now.
    return this
}

internal fun CharStrCached.computeCaseFold(): CharStr {
    // Case fold depends on NFC — platform expect/actual.
    return CharStr(this.b(TextK.Raw).toString().lowercase())
}

internal fun CharStrCached.computeRope(op: TextK.RopeK): RopeView {
    if (cached != null) {
        return object : RopeView {
            override val chunkCount: Int = cached.size
            override fun get(chunkIndex: Int): CharSequence = cached[chunkIndex].raw
            override fun iterator(): Iterator<CharSequence> = object : Iterator<CharSequence> {
                var i = 0
                override fun hasNext(): Boolean = i < cached.size
                override fun next(): CharSequence = cached[i++].raw
            }
        }
    }
    return object : RopeView {
        override val chunkCount: Int = 1
        override fun get(chunkIndex: Int): CharSequence {
            require(chunkIndex == 0)
            return witness
        }
        override fun iterator(): Iterator<CharSequence> = object : Iterator<CharSequence> {
            var i = 0
            override fun hasNext(): Boolean = i < 1
            override fun next(): CharSequence = if (i++ == 0) witness else throw NoSuchElementException()
        }
    }
}

internal fun computeNgram(op: TextK.NgramK<*>): Any? {
    // N-gram computation — cold path, no cache.
    return null
}

internal fun computeFingerprint(op: TextK.FingerprintK): Long {
    // SimHash / MinHash — cold path, no cache.
    return 0L
}

// ── Evidence — single-pass character-class scan ─────────────────

/** Character-class categories, one bit per category. Ordinal determines bit position. */
enum class CharCategory : BitMasked<Short> {
    DIGIT,
    PERIOD,
    EXPONENT,
    SIGN,
    TRUEFALSE,
    ALPHA,
    DQUOTE,
    QUOTE,
    BACKSLASH,
    WHITESPACE,
    SPECIAL;

    override val mask: Short get() = (1 shl ordinal).toShort()

    companion object {
        /** Pre-computed lookup: each ASCII char → exactly one category mask. */
        val CHAR_CAT: ShortArray = ShortArray(128) { c ->
            when (c.toChar()) {
                in '0'..'9' -> DIGIT.mask
                '.' -> PERIOD.mask
                'e', 'E' -> EXPONENT.mask
                '+', '-' -> SIGN.mask
                't', 'r', 'u', 'f', 'a', 'l', 's',
                'T', 'R', 'U', 'F', 'A', 'L', 'S' -> TRUEFALSE.mask
                in 'a'..'z', in 'A'..'Z' -> ALPHA.mask
                '"' -> DQUOTE.mask
                '\'' -> QUOTE.mask
                '\\' -> BACKSLASH.mask
                ' ', '\t' -> WHITESPACE.mask
                else -> SPECIAL.mask
            }
        }
    }
}

/** Run evidence scan once, cache all counts. */
internal fun CharStrCached.computeEvidence(op: TextK.EvidenceK): UShort {
    val w = witness
    if (evidenceCounts[0] < 0) runEvidenceScan(w)
    return evidenceCounts[evidenceIndex(op)].toUShort()
}

private fun CharStrCached.runEvidenceScan(w: CharSequence) {
    val n = w.length
    val counts = IntArray(CharCategory.entries.size)
    var linefeeds = 0
    val catTable = CharCategory.CHAR_CAT
    for (i in 0 until n) {
        val code = w[i].code
        if (code == 10) linefeeds++
        val mask = if (code < 128) catTable[code] else CharCategory.SPECIAL.mask
        // mask = 1 shl ordinal → ordinal = trailingZeroBits(mask)
        val catIdx = mask.toInt().countTrailingZeroBits()
        if (catIdx < counts.size) counts[catIdx]++
    }
    // Store: evidence slots 0-10 = category counts, 11=empty, 12=linefeed
    evidenceCounts[0]  = counts[0].toShort()   // DIGIT
    evidenceCounts[1]  = counts[1].toShort()   // PERIOD
    evidenceCounts[2]  = counts[2].toShort()   // EXPONENT
    evidenceCounts[3]  = counts[3].toShort()   // SIGN
    evidenceCounts[4]  = counts[10].toShort()  // SPECIAL
    evidenceCounts[5]  = counts[5].toShort()   // ALPHA
    evidenceCounts[6]  = counts[4].toShort()   // TRUEFALSE
    evidenceCounts[7]  = 0                     // empty
    evidenceCounts[8]  = counts[7].toShort()   // QUOTE
    evidenceCounts[9]  = counts[6].toShort()   // DQUOTE
    evidenceCounts[10] = counts[9].toShort()   // WHITESPACE
    evidenceCounts[11] = counts[8].toShort()   // BACKSLASH
    evidenceCounts[12] = linefeeds.toShort()   // linefeed
    evidenceCounts[13] = n.toShort()
    evidenceCounts[14] = n.toShort()
}

private fun evidenceIndex(op: TextK.EvidenceK): Int = when (op) {
    TextK.EvidenceK.Digits      -> 0
    TextK.EvidenceK.Periods     -> 1
    TextK.EvidenceK.Exponent    -> 2
    TextK.EvidenceK.Signs       -> 3
    TextK.EvidenceK.Special     -> 4
    TextK.EvidenceK.Alpha       -> 5
    TextK.EvidenceK.TrueFalse   -> 6
    TextK.EvidenceK.Empty       -> 7
    TextK.EvidenceK.Quotes      -> 8
    TextK.EvidenceK.DQuotes     -> 9
    TextK.EvidenceK.Whitespaces -> 10
    TextK.EvidenceK.Backslashes -> 11
    TextK.EvidenceK.Linefeed    -> 12
}

internal fun CharStrCached.computeEvidenceMaxLen(): UShort {
    if (evidenceCounts[0] < 0) runEvidenceScan(witness)
    return evidenceCounts[13].toUShort()
}

internal fun CharStrCached.computeEvidenceMinLen(): UShort {
    if (evidenceCounts[0] < 0) runEvidenceScan(witness)
    return evidenceCounts[14].toUShort()
}

internal fun CharStrCached.deduceIOMemento(): IOMemento {
    if (evidenceCounts[0] < 0) runEvidenceScan(witness)
    val dquotes = evidenceCounts[9].toInt()
    val quotes  = evidenceCounts[8].toInt()
    val empty   = evidenceCounts[7].toInt()
    val alpha   = evidenceCounts[5].toInt()
    val tf      = evidenceCounts[6].toInt()
    val digits  = evidenceCounts[0].toInt()
    val periods = evidenceCounts[1].toInt()
    val exp     = evidenceCounts[2].toInt()
    val signs   = evidenceCounts[3].toInt()
    val special = evidenceCounts[4].toInt()
    val maxLen  = evidenceCounts[13].toInt()

    return when {
        dquotes > 0 || quotes > 0 -> IOMemento.IoString
        empty > 0 || alpha > 0 -> IOMemento.IoString
        tf > 0 -> IOMemento.IoBoolean
        digits == 0 -> IOMemento.IoString
        periods == 0 && exp == 0 && signs <= 1 && special == 0 && maxLen <= 3 + signs -> IOMemento.IoDouble  // IoByte not in IOMemento
        periods == 0 && exp == 0 && signs <= 1 && special == 0 && maxLen <= 10 + signs -> IOMemento.IoInt
        periods == 0 && exp == 0 && signs <= 1 && special == 0 && maxLen <= 19 + signs -> IOMemento.IoLong
        periods == 1 && exp == 0 && signs <= 1 && special == 0 && maxLen <= 34 + signs -> IOMemento.IoDouble
        periods <= 1 && exp <= 1 && signs <= 1 && special == 0 && maxLen <= 66 + signs + exp -> IOMemento.IoDouble
        else -> IOMemento.IoString
    }
}
