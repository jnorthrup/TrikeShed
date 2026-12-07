package borg.trikeshed.cli.htx

import borg.trikeshed.lib.Join
import borg.trikeshed.lib.Series
import borg.trikeshed.lib.j
import borg.trikeshed.userspace.nio.file.spi.FileOperations

private fun nodeIsFile(p: String): Boolean = js("(() => { try { return process.getBuiltinModule('fs').statSync(p).isFile() } catch (e) { return false } })()")
private fun nodeIsDir(p: String): Boolean = js("(() => { try { return process.getBuiltinModule('fs').statSync(p).isDirectory() } catch (e) { return false } })()")
private fun nodeExists(p: String): Boolean = js("process.getBuiltinModule('fs').existsSync(p)")
private fun nodeRead(p: String): JsAny = js("new Uint8Array(process.getBuiltinModule('fs').readFileSync(p))")
private fun nodeWrite(p: String, b: JsAny): Unit = js("process.getBuiltinModule('fs').writeFileSync(p, b)")
private fun nodeMkdirs(p: String): Unit = js("process.getBuiltinModule('fs').mkdirSync(p, { recursive: true })")
private fun nodeRm(p: String): Unit = js("process.getBuiltinModule('fs').rmSync(p, { recursive: true, force: true })")
private fun nodeCwd(): String = js("process.cwd()")
private fun nodeDirCount(p: String): Int = js("process.getBuiltinModule('fs').readdirSync(p).length")
private fun nodeDirAt(p: String, i: Int): String = js("process.getBuiltinModule('fs').readdirSync(p).sort()[i]")
private fun nodeMtime(p: String): Double = js("process.getBuiltinModule('fs').statSync(p).mtimeMs")
private fun nodeTmp(prefix: String): String = js("process.getBuiltinModule('fs').mkdtempSync(process.getBuiltinModule('path').join(process.getBuiltinModule('os').tmpdir(), prefix))")
private fun nodeNew(size: Int): JsAny = js("new Uint8Array(size)")
private fun nodeSet(b: JsAny, i: Int, v: Int): Unit = js("b[i] = v")
private fun nodeAt(b: JsAny, i: Int): Int = js("b[i]")
private fun nodeLen(b: JsAny): Int = js("b.length")

/** node's fs module for the wasmJs CLI, whose registered filesystem is the browser's in-memory store. */
class NodeFileOperations : FileOperations {
    private fun toJs(b: ByteArray): JsAny = nodeNew(b.size).also { for (i in b.indices) nodeSet(it, i, b[i].toInt() and 0xff) }
    override fun open(path: String, readOnly: Boolean): Int = path.hashCode()
    override fun close(fd: Int): Int = 0
    override fun size(fd: Int): Long = 0L
    override fun readAllBytes(filename: String): ByteArray = nodeRead(filename).let { b -> ByteArray(nodeLen(b)) { nodeAt(b, it).toByte() } }
    override fun readAllLines(filename: String): List<String> = readString(filename).lines()
    override fun readString(filename: String): String = readAllBytes(filename).decodeToString()
    override fun write(filename: String, bytes: ByteArray) = nodeWrite(filename, toJs(bytes))
    override fun write(filename: String, lines: List<String>) = write(filename, lines.joinToString("\n"))
    override fun write(filename: String, string: String) = write(filename, string.encodeToByteArray())
    override fun cwd(): String = nodeCwd()
    override fun exists(filename: String): Boolean = nodeExists(filename)
    override fun lastModified(filename: String): Long = nodeMtime(filename).toLong()
    override fun streamLines(fileName: String, bufsize: Int): Sequence<Join<Long, ByteArray>> {
        var offset = 0L
        return readString(fileName).lineSequence().map { line -> val b = line.encodeToByteArray(); (offset j b).also { offset += b.size + 1 } }
    }
    override fun iterateLines(fileName: String, bufsize: Int): Iterable<Join<Long, Series<Byte>>> =
        streamLines(fileName, bufsize).map { (o, b) -> o j (b.size j { i: Int -> b[i] }) }.asIterable()
    override fun listDir(path: String): List<String> = List(nodeDirCount(path)) { nodeDirAt(path, it) }
    override fun isDir(path: String): Boolean = nodeIsDir(path)
    override fun isFile(path: String): Boolean = nodeIsFile(path)
    override fun mkdirs(path: String) = nodeMkdirs(path)
    override fun deleteRecursively(path: String) = nodeRm(path)
    override fun resolvePath(vararg parts: String): String = parts.filter { it.isNotEmpty() }.joinToString("/").replace(Regex("/+"), "/")
    override fun readZip(path: String): List<Join<String, ByteArray>> = error("zip is not read by the CLI")
    override fun createTempDir(prefix: String): String = nodeTmp(prefix)
}
