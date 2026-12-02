package borg.trikeshed.userspace.nio.file.spi

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [FileOperations.append] against a model: the bytes a file holds are the bytes appended to it, in order, whatever their lengths (an empty
 * append among them), and an append adds to the file it finds, not to a replacement of it.
 */
class FileAppendTest {
    private fun bytes(random: Random, longest: Int): ByteArray = ByteArray(random.nextInt(0, longest + 1)) { random.nextInt(256).toByte() }

    @Test
    fun aFileHoldsEveryAppendToItInOrder() {
        val files = JvmFileOperations()
        val root = Files.createTempDirectory("file-append-")
        try {
            val random = Random(20261202)
            val names = listOf("log", "a/log", "a/b/log")
            repeat(60) { program ->
                val model = HashMap<String, ByteArrayOutputStream>()
                val directory = root.resolve("p$program")
                repeat(random.nextInt(1, 13)) { step ->
                    val name = names[random.nextInt(names.size)]
                    val frame = bytes(random, 300)
                    files.append(directory.resolve(name).toString(), frame)
                    model.getOrPut(name) { ByteArrayOutputStream() }.write(frame)
                    for ((named, expected) in model) assertContentEquals(expected.toByteArray(), Files.readAllBytes(directory.resolve(named)), "program $program step $step: $named")
                }
                for (name in names - model.keys) assertFalse(Files.exists(directory.resolve(name)), "program $program: $name was never appended to")
            }
        } finally { files.deleteRecursively(root.toString()) }
    }

    @Test
    fun anAppendAddsToTheFileAReaderHolds() {
        val files = JvmFileOperations()
        val root = Files.createTempDirectory("file-append-reader-")
        try {
            val target = root.resolve("log")
            files.append(target.toString(), "first".encodeToByteArray())
            Files.newInputStream(target).use { retained ->
                assertEquals("first", retained.readAllBytes().decodeToString())
                files.append(target.toString(), "second".encodeToByteArray())
                assertEquals("second", retained.readAllBytes().decodeToString(), "a reader of the file sees what is appended to it")
                assertEquals("firstsecond", files.readString(target.toString()))
            }
        } finally { files.deleteRecursively(root.toString()) }
    }

    @Test
    fun anAppendCreatesTheFileAndItsMissingParentsEvenWithNothingToAdd() {
        val files = JvmFileOperations()
        val root = Files.createTempDirectory("file-append-create-")
        try {
            val deep = root.resolve("x/y/z/log")
            files.append(deep.toString(), "begun".encodeToByteArray())
            assertEquals("begun", Files.readString(deep))
            val empty = root.resolve("u/v/empty")
            files.append(empty.toString(), ByteArray(0))
            assertTrue(Files.isRegularFile(empty))
            assertEquals(0L, Files.size(empty))
        } finally { files.deleteRecursively(root.toString()) }
    }

    @Test
    fun anAdapterThatCannotAppendGetsTheSameBytesFromOneAtomicReplaceAnAppend() {
        val memory = InMemoryFileOperations()
        var replaces = 0
        val adapter = object : FileOperations by memory {
            override fun writeAtomically(filename: String, bytes: ByteArray) { replaces++; memory.writeAtomically(filename, bytes) }
            override fun append(filename: String, bytes: ByteArray) { super<FileOperations>.append(filename, bytes) }
        }
        val random = Random(20261203)
        val model = ByteArrayOutputStream()
        repeat(40) { step ->
            val frame = bytes(random, 50)
            adapter.append("/mem/dir/log", frame)
            model.write(frame)
            assertContentEquals(model.toByteArray(), memory.readAllBytes("/mem/dir/log"), "step $step")
            assertEquals(step + 1, replaces, "one atomic replace for each append, at step $step")
        }
    }
}
