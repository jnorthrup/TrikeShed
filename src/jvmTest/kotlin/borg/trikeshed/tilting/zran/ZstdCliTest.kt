package borg.trikeshed.tilting.zran

import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The frame codec of RFC 8878 against the `zstd` command: every frame the command writes (levels 1 to 22, with and without a checksum or a content size, a dictionary, two frames in a row, a skippable
 * frame between them) decodes here to the bytes it was made from, and every frame written here decodes with the command to the bytes it was made from. The inputs are the sizes at which a frame header,
 * a block or a literals section changes shape, and bytes of every texture: random (raw blocks), one value (RLE), a small alphabet (Huffman), repeated phrases (matches, repeat offsets).
 * The tests return when the command is absent.
 */
class ZstdCliTest {
    private val cli = listOf("/opt/homebrew/bin/zstd", "/usr/bin/zstd", "/usr/local/bin/zstd").firstOrNull { File(it).canExecute() }
    private val dir = File(System.getProperty("java.io.tmpdir"))

    private fun temp(suffix: String, bytes: ByteArray? = null): File = File.createTempFile("zstd-cli", suffix, dir).apply { deleteOnExit(); bytes?.let { writeBytes(it) } }

    private fun zstd(vararg args: String): ByteArray {
        val process = ProcessBuilder(listOf(cli!!) + args).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val out = process.inputStream.readBytes()
        assertEquals(0, process.waitFor(), "zstd ${args.joinToString(" ")}")
        return out
    }

    private fun theirs(input: ByteArray, vararg flags: String): ByteArray {
        val plain = temp(".bin", input)
        return zstd("-q", "-c", *flags, plain.path)
    }

    private fun decodedByTheirs(frame: ByteArray, vararg flags: String): ByteArray {
        val file = temp(".zst", frame)
        return zstd("-q", "-d", "-c", *flags, file.path)
    }

    /** The inputs: sizes at the edges of the format, and textures. */
    private fun inputs(random: Random): List<Pair<String, ByteArray>> {
        val sql = "SELECT p.id, p.body, p.created_at, u.username FROM posts p JOIN users u ON u.id = p.user_id WHERE u.id = ?;"
        fun text(n: Int, seed: Int) = Random(seed).let { r -> ByteArray(n) { sql[(it * 7 + r.nextInt(3)) % sql.length].code.toByte() } }
        val sizes = listOf(0, 1, 2, 3, 15, 16, 17, 31, 32, 33, 127, 128, 129, 255, 256, 257, 1023, 1024, 4095, 4096, 65535, 65536, 65791, 65792, 131071, 131072, 131073, 262144, 262145, 300_000)
        val list = ArrayList<Pair<String, ByteArray>>()
        for (n in sizes) {
            list += "random $n" to random.nextBytes(n)
            list += "zeros $n" to ByteArray(n)
            list += "alphabet $n" to ByteArray(n) { "abcdefgh"[random.nextInt(8)].code.toByte() }
            list += "text $n" to text(n, n)
        }
        for (n in listOf(1, 2, 3, 100, 4096, 131071, 131072, 131073, 300_000)) list += "constant $n" to ByteArray(n) { 0x5A }
        for (alphabet in listOf(24, 32, 40, 48)) list += "alphabet-$alphabet 131072" to ByteArray(131072) { (0x30 + random.nextInt(alphabet)).toByte() }
        list += "skewed 100000" to ByteArray(100_000) { if (random.nextInt(100) < 90) 'e'.code.toByte() else random.nextInt(256).toByte() }
        list += "runs 200000" to ByteArray(200_000).also { var at = 0; while (at < it.size) { val n = 1 + random.nextInt(300); val v = random.nextInt(256).toByte(); for (k in 0 until n) if (at + k < it.size) it[at + k] = v; at += n } }
        list += "long repeats 400000" to ByteArray(400_000).also { val unit = random.nextBytes(20_000); for (i in it.indices) it[i] = unit[i % unit.size] }
        list += "far repeats 300000" to ByteArray(300_000).also { val head = random.nextBytes(100_000); head.copyInto(it, 0); random.nextBytes(100_000).copyInto(it, 100_000); head.copyInto(it, 200_000) }
        return list
    }

    @Test
    fun framesTheCommandWritesDecodeHereToTheirInput() {
        if (cli == null) return
        val random = Random(20261203)
        val failures = ArrayList<String>()
        for ((name, input) in inputs(random)) {
            val flagSets = listOf(arrayOf("-1"), arrayOf("-3"), arrayOf("-9"), arrayOf("-19", "--no-check"), arrayOf("--ultra", "-22"), arrayOf("-5", "--no-content-size"), arrayOf("-2", "--content-size"))
            for (flags in flagSets) {
                val frame = theirs(input, *flags)
                val got = try { ZstdDecoder().decompress(frame) } catch (e: Throwable) { failures += "$name ${flags.joinToString(" ")}: ${e::class.simpleName}: ${e.message?.take(80)}"; continue }
                if (!got.contentEquals(input)) failures += "$name ${flags.joinToString(" ")}: decoded ${got.size} bytes of ${input.size}, first difference at ${(0 until minOf(got.size, input.size)).firstOrNull { got[it] != input[it] } ?: minOf(got.size, input.size)}"
            }
        }
        assertTrue(failures.isEmpty(), "${failures.size} frames of the command did not decode here:\n" + failures.take(25).joinToString("\n"))
    }

    @Test
    fun framesWrittenHereDecodeWithTheCommandToTheirInput() {
        if (cli == null) return
        val random = Random(20261204)
        val failures = ArrayList<String>()
        for ((name, input) in inputs(random)) {
            for (checksum in listOf(true, false)) {
                val frame = ZstdEncoder().compress(input, checksum = checksum)
                val got = try { decodedByTheirs(frame) } catch (e: Throwable) { failures += "$name checksum=$checksum: the command refused it: ${e.message?.take(80)}"; continue }
                if (!got.contentEquals(input)) failures += "$name checksum=$checksum: the command read ${got.size} bytes of ${input.size}"
            }
        }
        assertTrue(failures.isEmpty(), "${failures.size} frames written here did not decode with the command:\n" + failures.take(25).joinToString("\n"))
    }

    @Test
    fun framesInARowAndSkippableFramesBetweenThem() {
        if (cli == null) return
        val random = Random(20261205)
        val a = random.nextBytes(70_000).also { for (i in it.indices step 3) it[i] = 'x'.code.toByte() }
        val b = ByteArray(150_000) { (it % 251).toByte() }
        val skippable = byteArrayOf(0x52, 0x2A, 0x4D, 0x18, 5, 0, 0, 0, 1, 2, 3, 4, 5)
        val row = theirs(a) + skippable + theirs(b, "-19") + ZstdEncoder().compress(a) + skippable
        assertContentEquals(a + b + a, ZstdDecoder().decompress(row))
        assertContentEquals(a + b + a, decodedByTheirs(row))
    }

    @Test
    fun aFrameWithAByteChangedIsRefusedOrReadsAsItWas() {
        if (cli == null) return
        val random = Random(20261207)
        val sql = "SELECT p.id, p.body, p.created_at, u.username FROM posts p JOIN users u ON u.id = p.user_id WHERE u.id = ?;"
        val inputs = listOf(
            "text" to ByteArray(900) { sql[(it * 5) % sql.length].code.toByte() },
            "alphabet" to ByteArray(700) { "abcdefgh"[random.nextInt(8)].code.toByte() },
            "random" to random.nextBytes(200),
            "zeros" to ByteArray(5000),
            "phrases" to ByteArray(2500).also { val unit = random.nextBytes(37); for (i in it.indices) it[i] = unit[(i * 7) % unit.size] },
        )
        val silent = ArrayList<String>()
        var changed = 0
        for ((name, input) in inputs) {
            val frame = theirs(input, "-3")
            // the frame header is magic, descriptor, window or none, content size: flip only what follows the first 6 bytes
            for (at in 6 until frame.size) for (mask in intArrayOf(0x01, 0x80, 0xFF)) {
                val bad = frame.copyOf().also { it[at] = (it[at].toInt() xor mask).toByte() }
                val got = try { ZstdDecoder().decompress(bad) } catch (_: IllegalStateException) { changed++; continue }
                if (!got.contentEquals(input)) silent += "$name: byte $at xor 0x${mask.toString(16)} read as ${got.size} wrong bytes with no refusal"
            }
        }
        assertTrue(changed > 0)
        assertTrue(silent.isEmpty(), "${silent.size} damaged frames were read without a refusal (the frames carry a content checksum):\n" + silent.take(15).joinToString("\n"))
    }

    @Test
    fun aDamagedTailIsRefusedWhereTheCommandRefusesIt() {
        if (cli == null) return
        val random = Random(20261208)
        val sql = "SELECT p.id, p.body, p.created_at, u.username FROM posts p JOIN users u ON u.id = p.user_id WHERE u.id = ?;"
        val inputs = listOf(
            ByteArray(900) { sql[(it * 5) % sql.length].code.toByte() },
            ByteArray(700) { "abcdefgh"[random.nextInt(8)].code.toByte() },
            ByteArray(2500).also { val unit = random.nextBytes(37); for (i in it.indices) it[i] = unit[(i * 7) % unit.size] },
        )
        // No checksum: nothing but the checks of the format itself can refuse a flipped bit. Every bit of three small frames is flipped; the files are written once, the command tests them all in one
        // process (`zstd -t -q` names each file it refuses on stderr), and this decoder is asked about each. Wherever the command refuses, this decoder must; wherever the command reads a damaged frame
        // (a sample of them, through `-d -c`), this decoder must read the same bytes. Being stricter than the command is allowed, and counted.
        val folder = java.nio.file.Files.createTempDirectory(dir.toPath(), "zstd-flip").toFile().apply { deleteOnExit() }
        class Flip(val file: File, val ours: ByteArray?, val label: String)
        val flips = ArrayList<Flip>()
        for ((n, input) in inputs.withIndex()) {
            val frame = theirs(input, "-3", "--no-check")
            for (at in 4 until frame.size) for (bit in 0 until 8) {
                val bad = frame.copyOf().also { it[at] = (it[at].toInt() xor (1 shl bit)).toByte() }
                val file = File(folder, "f${flips.size}.zst").apply { writeBytes(bad); deleteOnExit() }
                flips += Flip(file, try { ZstdDecoder().decompress(bad) } catch (_: IllegalStateException) { null }, "input $n, byte $at of ${frame.size}, bit $bit")
            }
        }
        val list = File(folder, "list.txt").apply { writeText(flips.joinToString("\n") { it.file.path }); deleteOnExit() }
        val process = ProcessBuilder(cli!!, "-t", "-q", "--filelist=${list.path}").redirectErrorStream(true).start()
        val report = process.inputStream.bufferedReader().readText()
        process.waitFor()
        val refusedByTheCommand = report.lineSequence().mapNotNull { line -> flips.firstOrNull { line.startsWith(it.file.path + " ") || line.startsWith(it.file.name + " ") } }.toSet()
        val wrong = ArrayList<String>()
        for (flip in refusedByTheCommand) if (flip.ours != null) wrong += "${flip.label}: the command refuses it and ${flip.ours.size} bytes were read"
        var sampled = 0
        for ((i, flip) in flips.withIndex()) if (flip.ours != null && flip !in refusedByTheCommand && i % 50 == 0) {
            sampled++
            val read = ProcessBuilder(cli, "-q", "-d", "-c", flip.file.path).redirectError(ProcessBuilder.Redirect.DISCARD).start().let { p -> p.inputStream.readBytes().also { p.waitFor() } }
            if (!read.contentEquals(flip.ours)) wrong += "${flip.label}: both read it, and differently"
        }
        val strictOnly = flips.count { it.ours == null && it !in refusedByTheCommand }
        println("ZstdCliTest flips=${flips.size} refusedByTheCommand=${refusedByTheCommand.size} readHereOnly=${wrong.size} refusedHereOnly=$strictOnly sampledReads=$sampled")
        assertTrue(refusedByTheCommand.size > 100 && sampled > 20, "the flips exercise both outcomes: ${refusedByTheCommand.size} refused by the command, $sampled reads compared")
        assertTrue(wrong.isEmpty(), "${wrong.size} damaged frames:\n" + wrong.take(15).joinToString("\n"))
    }

    @Test
    fun aDictionaryFrameOfTheCommandDecodesAndOneOfOursDecodesWithTheCommand() {
        if (cli == null) return
        val random = Random(20261206)
        val samples = List(300) { i -> val record = "{\"id\":$i,\"name\":\"user-${i % 17}\",\"tags\":[\"alpha\",\"beta\",\"gamma\"],\"note\":\"hello world\"}"; ByteArray(300 + random.nextInt(400)) { j -> record[j % record.length].code.toByte() } }
        val sampleFiles = samples.map { temp(".json", it).path }
        val dictionary = temp(".dict")
        zstd("-q", "--train", "--maxdict=16384", "-o", dictionary.path, *sampleFiles.toTypedArray())
        val bytes = dictionary.readBytes()
        val document = "{\"id\":4242,\"name\":\"user-3\",\"tags\":[\"alpha\",\"beta\",\"gamma\"],\"note\":\"hello world\"}".repeat(3).encodeToByteArray()
        val frame = theirs(document, "-D", dictionary.path, "-3")
        assertContentEquals(document, ZstdDecoder(ZstdDictionary(bytes)).decompress(frame), "a frame of the command, with its dictionary")
        val ours = ZstdEncoder(dictionary = ZstdDictionary(bytes)).compress(document)
        assertContentEquals(document, decodedByTheirs(ours, "-D", dictionary.path), "a frame of ours, decoded by the command with the dictionary")
        assertContentEquals(document, ZstdDecoder(ZstdDictionary(bytes)).decompress(ours), "and by ours")
    }
}
