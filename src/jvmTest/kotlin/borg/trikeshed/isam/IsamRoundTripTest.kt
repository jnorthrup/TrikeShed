package borg.trikeshed.isam

import borg.trikeshed.cursor.ColumnMeta
import borg.trikeshed.cursor.Cursor
import borg.trikeshed.cursor.RowVec
import borg.trikeshed.cursor.`ColumnMeta↻`
import borg.trikeshed.isam.meta.IOMemento
import borg.trikeshed.lib.*
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The ISAM file writer and reader against an in-memory model, over random schemas and random batches. [IsamDataFile.write] opens a table, each
 * [IsamDataFile.append] after it adds rows, and a reader opened afterwards, in either read mode, must return every row of every batch cell for cell,
 * by row index and in any order, whole or through a projection of named columns. With leaves (zstd frames of whole rows, `leafBytes` > 0) each
 * leaf except the last holds exactly `max(1, leafBytes / rowBytes)` rows and its fence is the minimum and maximum of each fixed-width column over
 * those rows, which is what a reader that skips leaves relies on; an append resumes the last, partial leaf. The three tests: the round trip;
 * an append that fails on one row (the row's string is a byte too wide) leaves a table that reads as a prefix of what was written, with every group
 * of one length, and that takes the next append; an append of another schema changes no byte of any file; and a table whose group files disagree
 * on their row count (a crash between two group writes, here a group file cut by one row) is refused when it is opened and when it is appended to, not read or extended misaligned.
 *
 * Not modelled, since the layout does not allow it: a string that ends in NUL (the writer pads with NUL and the reader strips it), the padded
 * `IoCharSeries` and `IoByteArray` cells (read back at their column width), and concurrent writers.
 */
class IsamRoundTripTest {
    private class Col(val name: String, val type: IOMemento, val bytes: Int, val varChar: Boolean)

    private val fixed = listOf(
        IOMemento.IoBoolean, IOMemento.IoByte, IOMemento.IoUByte, IOMemento.IoShort, IOMemento.IoUShort, IOMemento.IoInt, IOMemento.IoUInt,
        IOMemento.IoLong, IOMemento.IoULong, IOMemento.IoFloat, IOMemento.IoDouble, IOMemento.IoLocalDate, IOMemento.IoInstant,
    )

    private fun schema(r: Random): List<Col> = List(r.nextInt(1, 7)) { i ->
        if (r.nextInt(5) == 0) Col("c$i", IOMemento.IoString, r.nextInt(1, 13), true)
        else fixed[r.nextInt(fixed.size)].let { Col("c$i", it, it.networkSize!!, false) }
    }

    private val alphabet = listOf("a", "b", "z", " ", "é", "日", "0", "\u0001")

    private fun cell(c: Col, r: Random): Any = when (c.type) {
        IOMemento.IoBoolean -> r.nextBoolean()
        IOMemento.IoByte -> if (r.nextInt(6) == 0) listOf(Byte.MIN_VALUE, Byte.MAX_VALUE, 0.toByte())[r.nextInt(3)] else r.nextInt(-128, 128).toByte()
        IOMemento.IoUByte -> if (r.nextInt(6) == 0) listOf(UByte.MIN_VALUE, UByte.MAX_VALUE)[r.nextInt(2)] else r.nextInt(0, 256).toUByte()
        IOMemento.IoShort -> if (r.nextInt(6) == 0) listOf(Short.MIN_VALUE, Short.MAX_VALUE, 0.toShort())[r.nextInt(3)] else r.nextInt(-32768, 32768).toShort()
        IOMemento.IoUShort -> if (r.nextInt(6) == 0) listOf(UShort.MIN_VALUE, UShort.MAX_VALUE)[r.nextInt(2)] else r.nextInt(0, 65536).toUShort()
        IOMemento.IoInt -> if (r.nextInt(6) == 0) listOf(Int.MIN_VALUE, Int.MAX_VALUE, 0, -1)[r.nextInt(4)] else r.nextInt()
        IOMemento.IoUInt -> if (r.nextInt(6) == 0) listOf(UInt.MIN_VALUE, UInt.MAX_VALUE)[r.nextInt(2)] else r.nextInt().toUInt()
        IOMemento.IoLong -> if (r.nextInt(6) == 0) listOf(Long.MIN_VALUE, Long.MAX_VALUE, 0L, -1L)[r.nextInt(4)] else r.nextLong()
        IOMemento.IoULong -> if (r.nextInt(6) == 0) listOf(ULong.MIN_VALUE, ULong.MAX_VALUE)[r.nextInt(2)] else r.nextLong().toULong()
        IOMemento.IoFloat -> if (r.nextInt(6) == 0) listOf(0f, -0f, Float.MAX_VALUE, -Float.MAX_VALUE, Float.MIN_VALUE, Float.POSITIVE_INFINITY)[r.nextInt(6)]
            else generateSequence { Float.fromBits(r.nextInt()) }.first { !it.isNaN() }
        IOMemento.IoDouble -> if (r.nextInt(6) == 0) listOf(0.0, -0.0, Double.MAX_VALUE, -Double.MAX_VALUE, Double.MIN_VALUE, Double.NEGATIVE_INFINITY)[r.nextInt(6)]
            else generateSequence { Double.fromBits(r.nextLong()) }.first { !it.isNaN() }
        IOMemento.IoLocalDate -> LocalDate.fromEpochDays(r.nextInt(-200_000, 200_000))
        IOMemento.IoInstant -> Instant.fromEpochSeconds(r.nextLong(-30_000_000_000L, 30_000_000_000L), r.nextInt(0, 1_000_000_000))
        IOMemento.IoString -> {
            val out = StringBuilder()
            val target = r.nextInt(0, c.bytes + 1)
            while (true) {
                val next = alphabet[r.nextInt(alphabet.size)]
                if ((out.toString() + next).encodeToByteArray().size > target) break
                out.append(next)
            }
            out.toString()
        }
        else -> error("not generated: ${c.type}")
    }

    private fun rowOf(cols: List<Col>, r: Random): List<Any?> = cols.map { cell(it, r) }

    private fun meta(c: Col): `ColumnMeta↻` = { ColumnMeta(c.name, c.type) }

    private fun rowVec(cols: List<Col>, row: List<Any?>): RowVec = cols.size j { i: Int -> row[i] j meta(cols[i]) }

    private fun cursor(cols: List<Col>, rows: List<List<Any?>>): Cursor = rows.size j { r: Int -> rowVec(cols, rows[r]) }

    private fun varChars(cols: List<Col>): Map<String, Int> = cols.filter { it.varChar }.associate { it.name to it.bytes }

    private fun same(a: Any?, b: Any?): Boolean = when {
        a is Float && b is Float -> a.toRawBits() == b.toRawBits()
        a is Double && b is Double -> a.toRawBits() == b.toRawBits()
        else -> a == b
    }

    @Suppress("UNCHECKED_CAST")
    private fun order(a: Any?, b: Any?): Int = (a as Comparable<Any>).compareTo(b as Any)

    private fun open(path: String, mode: IsamReadMode): IsamDataFile = IsamDataFile(path, operations = UringIsamOperations(mode)).also { it.open() }

    /** Every problem a reader of [path] has with [model], as text; empty when it reads exactly the model. */
    private fun problems(path: String, cols: List<Col>, model: List<List<Any?>>, leafBytes: Int, mono: Boolean, r: Random): List<String> {
        val out = ArrayList<String>()
        val mode = IsamReadMode.entries[r.nextInt(IsamReadMode.entries.size)]
        val isam = open(path, mode)
        try {
            if (isam.a != model.size) { out += "$mode: ${isam.a} rows, the model has ${model.size}"; return out }
            for (outside in listOf(model.size, -1)) if (runCatching { isam.b(outside) }.isSuccess) out += "$mode: row $outside, outside a table of ${model.size} rows, was read"
            val at = (0 until model.size).shuffled(r)
            for (i in at) {
                val row = isam.b(i)
                if (row.size != cols.size) { out += "$mode: row $i has ${row.size} cells of ${cols.size}"; continue }
                for (c in cols.indices) if (!same(row[c].a, model[i][c]))
                    out += "$mode: row $i column ${cols[c].name} (${cols[c].type}) read ${row[c].a}, the model has ${model[i][c]}"
            }
            val pick = cols.indices.shuffled(r).take(r.nextInt(1, cols.size + 1))
            val projected = isam.get(*pick.map { cols[it].name }.toTypedArray())
            if (projected.size != model.size) out += "$mode: a projection has ${projected.size} rows, the model has ${model.size}"
            else for (i in at.take(10)) for ((k, c) in pick.withIndex()) if (!same(projected[i][k].a, model[i][c]))
                out += "$mode: projection row $i ${cols[c].name} read ${projected[i][k].a}, the model has ${model[i][c]}"
            if (leafBytes > 0) for ((c, col) in cols.withIndex()) {
                val fence = isam.fence(col.name)
                if (col.varChar) { if (fence.size != 0) out += "$mode: the string column ${col.name} has a fence of ${fence.size} leaves"; continue }
                val members = if (mono) cols.filter { it.type == col.type } else cols
                val rowBytes = members.sumOf { it.bytes }
                val perLeaf = maxOf(1, leafBytes / rowBytes)
                val leaves = (model.size + perLeaf - 1) / perLeaf
                if (fence.size != leaves) { out += "$mode: ${col.name} has ${fence.size} leaves, $leaves expected ($perLeaf rows each of ${model.size})"; continue }
                for (k in 0 until fence.size) {
                    val range = fence[k].a
                    val lo = k * perLeaf
                    val hi = minOf(model.size, lo + perLeaf)
                    if (range.first != lo || range.last != hi - 1) { out += "$mode: ${col.name} leaf $k covers $range, expected $lo..${hi - 1}"; continue }
                    val values = (lo until hi).map { model[it][c] }
                    val min = values.reduce { x, y -> if (order(y, x) < 0) y else x }
                    val max = values.reduce { x, y -> if (order(y, x) > 0) y else x }
                    val got = fence[k].b
                    if (!same(got.a, min) || !same(got.b, max)) out += "$mode: ${col.name} leaf $k fence (${got.a}, ${got.b}), the model has ($min, $max)"
                }
            }
        } finally { isam.close() }
        return out
    }

    private fun withDirectory(block: (String) -> Unit) {
        val dir = java.nio.file.Files.createTempDirectory("isam-model-").toFile()
        try { block(dir.absolutePath) } finally { dir.deleteRecursively() }
    }

    private fun report(failures: List<String>, of: Int) {
        assertTrue(failures.isEmpty(), "${failures.size} of $of programs failed; the first:\n" + failures.take(6).joinToString("\n"))
    }

    @Test
    fun everyRowOfEveryBatchComesBackWhicheverWayItIsRead() {
        val failures = ArrayList<String>()
        for (seed in 0 until 150) withDirectory { dir ->
            val r = Random(seed)
            val cols = schema(r)
            val mono = r.nextBoolean()
            val leafBytes = listOf(0, 0, 40, 130)[r.nextInt(4)]
            val ops = UringIsamOperations(IsamReadMode.entries[r.nextInt(2)], leafBytes)
            val path = "$dir/t.bin"
            val model = ArrayList<List<Any?>>()
            val label = "seed $seed ${cols.joinToString(",") { it.type.name.removePrefix("Io") + (if (it.varChar) "(${it.bytes})" else "") }} mono=$mono leafBytes=$leafBytes"
            try {
                for (batch in 0 until r.nextInt(1, 5)) {
                    val rows = List(r.nextInt(1, 30)) { rowOf(cols, r) }
                    if (batch == 0) IsamDataFile.write(cursor(cols, rows), path, varChars(cols), ops, mono)
                    else IsamDataFile.append(rows.map { rowVec(cols, it) }, path, varChars(cols), null, ops, mono)
                    model.addAll(rows)
                    problems(path, cols, model, leafBytes, mono, r).firstOrNull()?.let { failures += "$label, after batch $batch: $it"; return@withDirectory }
                }
            } catch (t: Throwable) { failures += "$label: threw $t" }
        }
        report(failures, 150)
    }

    @Test
    fun aFailedAppendLeavesATableThatReadsAsAPrefixAndTakesTheNextAppend() {
        val failures = ArrayList<String>()
        for (seed in 0 until 100) withDirectory { dir ->
            val r = Random(1000 + seed)
            val cols = schema(r).let { if (it.any { c -> c.varChar }) it else it + Col("s", IOMemento.IoString, 4, true) }
            val mono = r.nextBoolean()
            val leafBytes = listOf(0, 40, 130)[r.nextInt(3)]
            val ops = UringIsamOperations(IsamReadMode.CHANNEL, leafBytes)
            val path = "$dir/t.bin"
            val label = "seed $seed ${cols.joinToString(",") { it.type.name.removePrefix("Io") + (if (it.varChar) "(${it.bytes})" else "") }} mono=$mono leafBytes=$leafBytes"
            try {
                val first = List(r.nextInt(1, 20)) { rowOf(cols, r) }
                IsamDataFile.write(cursor(cols, first), path, varChars(cols), ops, mono)
                val model = ArrayList<List<Any?>>(first)
                val wide = cols.first { it.varChar }
                val batch = List(r.nextInt(2, 12)) { rowOf(cols, r) }.toMutableList()
                val bad = r.nextInt(batch.size)
                batch[bad] = batch[bad].toMutableList().also { row -> row[cols.indexOf(wide)] = "x".repeat(wide.bytes + 1) }
                val threw = try { IsamDataFile.append(batch.map { rowVec(cols, it) }, path, varChars(cols), null, ops, mono); false } catch (t: Throwable) { true }
                if (!threw) { failures += "$label: a string one byte over its width was accepted"; return@withDirectory }
                val kept = IsamDataFile(path, operations = UringIsamOperations(IsamReadMode.CHANNEL)).let { isam ->
                    isam.open()
                    try { isam.a } finally { isam.close() }
                }
                val prefix = kept - model.size
                if (prefix !in setOf(0, bad)) { failures += "$label: after the failed append (row $bad of ${batch.size} was bad) the table holds $prefix of its rows, not 0 or $bad"; return@withDirectory }
                model.addAll(batch.take(prefix))
                problems(path, cols, model, leafBytes, mono, r).firstOrNull()?.let { failures += "$label, after the failed append kept $prefix rows: $it"; return@withDirectory }
                val more = List(r.nextInt(1, 10)) { rowOf(cols, r) }
                IsamDataFile.append(more.map { rowVec(cols, it) }, path, varChars(cols), null, ops, mono)
                model.addAll(more)
                problems(path, cols, model, leafBytes, mono, r).firstOrNull()?.let { failures += "$label, after the next append: $it" }
            } catch (t: Throwable) { failures += "$label: threw $t" }
        }
        report(failures, 100)
    }

    @Test
    fun aTableWhoseGroupFilesDisagreeOnTheirRowCountIsRefusedByAReaderAndByAnAppend() {
        val failures = ArrayList<String>()
        var tried = 0
        for (seed in 0 until 80) withDirectory { dir ->
            val r = Random(9000 + seed)
            // two types, so the grouping by type makes two group files besides the primary one
            val cols = listOf(Col("a", IOMemento.IoInt, 4, false), Col("b", IOMemento.IoLong, 8, false), Col("c", IOMemento.IoInt, 4, false))
            val path = "$dir/t.bin"
            val label = "seed $seed"
            try {
                val rows = List(r.nextInt(2, 20)) { rowOf(cols, r) }
                IsamDataFile.write(cursor(cols, rows), path, emptyMap(), UringIsamOperations(IsamReadMode.CHANNEL, 0), true)
                val groupFiles = File(dir).listFiles()!!.filter { it.name.endsWith(".bin") }.sortedBy { it.name }
                val victim = groupFiles[r.nextInt(groupFiles.size)]
                // a group's row is 8 bytes in both groups (a and c are the ints of one, b the long of the other), so one row is cut whole
                java.io.RandomAccessFile(victim, "rw").use { it.setLength(it.length() - 8L) }
                tried++
                val isam = IsamDataFile(path, operations = UringIsamOperations(IsamReadMode.CHANNEL))
                val opened = try { isam.open(); true } catch (t: Throwable) { false }
                if (opened) { failures += "$label: a table of ${rows.size} rows whose ${victim.name} holds ${rows.size - 1} was opened, reading ${isam.a} rows"; isam.close() }
                // an append is refused too, and changes no byte: rows put at the end of groups of different length would be misaligned for good
                val before = File(dir).listFiles()!!.sortedBy { it.name }.associate { it.name to it.readBytes().toList() }
                val appended = try { IsamDataFile.append(listOf(rowVec(cols, rowOf(cols, r))), path, emptyMap(), null, UringIsamOperations(IsamReadMode.CHANNEL, 0), true); true } catch (t: Throwable) { false }
                val after = File(dir).listFiles()!!.sortedBy { it.name }.associate { it.name to it.readBytes().toList() }
                if (appended) failures += "$label: an append to a table whose ${victim.name} is one row short was accepted"
                else if (after != before) failures += "$label: a refused append changed ${after.filter { before[it.key] != it.value }.keys}"
            } catch (t: Throwable) { failures += "$label: threw $t" }
        }
        assertTrue(tried > 0)
        report(failures, 80)
    }

    @Test
    fun anAppendOfAnotherSchemaIsRefusedAndChangesNoByte() {
        val failures = ArrayList<String>()
        for (seed in 0 until 60) withDirectory { dir ->
            val r = Random(5000 + seed)
            val cols = schema(r)
            val mono = r.nextBoolean()
            val leafBytes = listOf(0, 40)[r.nextInt(2)]
            val ops = UringIsamOperations(IsamReadMode.CHANNEL, leafBytes)
            val path = "$dir/t.bin"
            val label = "seed $seed ${cols.joinToString(",") { it.type.name.removePrefix("Io") }} mono=$mono leafBytes=$leafBytes"
            try {
                IsamDataFile.write(cursor(cols, List(r.nextInt(1, 15)) { rowOf(cols, r) }), path, varChars(cols), ops, mono)
                fun snapshot() = File(dir).listFiles()!!.sortedBy { it.name }.associate { it.name to it.readBytes().toList() }
                val before = snapshot()
                val other = when (r.nextInt(3)) {
                    0 -> cols.mapIndexed { i, c -> if (i == 0) Col(c.name, if (c.type == IOMemento.IoInt) IOMemento.IoLong else IOMemento.IoInt, if (c.type == IOMemento.IoInt) 8 else 4, false) else c }
                    1 -> cols + Col("extra", IOMemento.IoInt, 4, false)
                    else -> cols.mapIndexed { i, c -> if (i == 0) Col("renamed", c.type, c.bytes, c.varChar) else c }
                }
                val threw = try { IsamDataFile.append(listOf(rowVec(other, rowOf(other, r))), path, varChars(other), null, ops, mono); false } catch (t: Throwable) { true }
                if (!threw) failures += "$label: an append of another schema was accepted"
                else if (snapshot() != before) failures += "$label: a refused append changed the files ${snapshot().filter { before[it.key] != it.value }.keys}"
            } catch (t: Throwable) { failures += "$label: threw $t" }
        }
        report(failures, 60)
    }
}
