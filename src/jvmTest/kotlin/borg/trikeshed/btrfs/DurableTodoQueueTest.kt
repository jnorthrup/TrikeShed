package borg.trikeshed.btrfs

import borg.trikeshed.lib.*
import borg.trikeshed.parse.reifyStrict
import borg.trikeshed.userspace.nio.file.spi.JvmFileOperations
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** The durable queue writes one JSON object per line and reads back what it wrote, whatever text the item holds. */
class DurableTodoQueueTest {
    private val files = JvmFileOperations()

    private fun directory(): String = Files.createTempDirectory("todo-queue-").toString()

    private fun item(id: String, description: String) = TodoQueueItem(id, "common", description, "src/A.kt:1", "pending")

    private fun fields(items: List<TodoQueueItem>) = items.map { listOf(it.id, it.target, it.description, it.source, it.status) }

    private val texts = _l[
        "plain", "", "a \"quoted\" word", "back\\slash", "line\nbreak", "tab\there", "carriage\rreturn", "crlf\r\nbreak",
        "\u0001\u001f", "nul\u0000byte", "del\u007f", "é日本😀", "\u2028 line separator", "\"}, {\"id\":\"injected",
    ]

    @Test
    fun everyKindOfTextComesBackAsWritten() {
        val dir = directory()
        val queue = DurableTodoQueue(dir, files)
        val items = texts.mapIndexed { n, text -> item("id-$n", text) }
        for (it in items) assertEquals(true, queue.enqueue(it))
        val reopened = DurableTodoQueue(dir, files)
        assertEquals(fields(items), fields(reopened.listAll()))
        assertEquals(items.size, reopened.pendingSize())
    }

    @Test
    fun anIdWithControlCharactersIsFoundAgain() {
        val dir = directory()
        val queue = DurableTodoQueue(dir, files)
        val odd = item("a\tb\rc", "d")
        assertEquals(true, queue.enqueue(odd))
        assertEquals(false, queue.enqueue(odd), "the same id is not enqueued twice")
        assertEquals(true, queue.markDispatched("a\tb\rc"))
        assertEquals(1, queue.size())
        assertEquals("dispatched", queue.listAll().single().status)
    }

    @Test
    fun everyLineOfTheFileIsOneJsonObject() {
        val dir = directory()
        val queue = DurableTodoQueue(dir, files)
        texts.forEachIndexed { n, text -> queue.enqueue(item("id-$n", text)) }
        val lines = files.readString(files.resolvePath(dir, "queue.jsonl")).split('\n').filter { it.isNotEmpty() }
        assertEquals(texts.size, lines.size)
        for (line in lines) assertEquals(true, reifyStrict(line) is Map<*, *>, line)
    }
}
