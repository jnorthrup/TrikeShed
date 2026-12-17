// Executable example for graphfs.md. The input grammar here is a sequence of ground CLIF applications.
import borg.trikeshed.btrfs.*
import borg.trikeshed.cas.HashTrie
import borg.trikeshed.couch.isam.ConfixIsamIsomorphism
import borg.trikeshed.cursor.*
import borg.trikeshed.cursor.ReifiedSplitSeries2
import borg.trikeshed.cursor.query.*
import borg.trikeshed.isam.IsamDataFile
import borg.trikeshed.job.CanonicalCbor
import borg.trikeshed.job.ContentId
import borg.trikeshed.job.PackCasStore
import borg.trikeshed.lib.*
import borg.trikeshed.lib.get
import borg.trikeshed.lib.view
import borg.trikeshed.media.u32le
import borg.trikeshed.parse.confix.*
import borg.trikeshed.pgwire.*
import borg.trikeshed.rdf.QuadStore
import borg.trikeshed.reiser4.*
import borg.trikeshed.userspace.nio.ByteBuffer
import borg.trikeshed.userspace.nio.Volume
import borg.trikeshed.userspace.nio.file.spi.JvmFileOperations
import kotlinx.coroutines.runBlocking
import org.graph4j.GraphBuilder

/** One prefix sum. Argument occurrences stay in DirectChildren, including repetitions. */
fun ConfixIndex.incidence(): Cursor {
    val atoms = facet(ConfixIndexK.Atoms)
    val children = facet(ConfixIndexK.DirectChildren)
    val symbols = facet(ConfixIndexK.Symbols)
    val depth = facet(ConfixIndexK.Depths)
    require(atoms.size == facet(ConfixIndexK.TreeCursor).size)
    val start = IntArray(atoms.size + 1)
    atoms.view.forEachIndexed { i, a ->
        val args = children(a)
        require(depth[a] == 0 && args.size > 0 && args.view.all { symbols[it] >= 0 })
        start[i + 1] = start[i] + args.size - 1
    }
    val meta = s_["atom", "pos", "term", "code"] α { ColumnMeta(it, IOMemento.IoInt).`↺` }
    return start.last() j { i: Int ->
        require(i in 0 until start.last())
        var lo = 0
        var hi = atoms.size
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (start[mid] <= i) lo = mid else hi = mid
        }
        val a = atoms[lo]
        val p = i - start[lo]
        val t = children(a)[p + 1]
        val values: Series<Any?> = 4 j { c: Int -> when (c) {
            0 -> a
            1 -> p
            2 -> t
            else -> symbols[t]
        } }
        ReifiedSplitSeries2(values, meta)
    }
}

const val line = "(transfer alice bob alice)\n"
val original = line.repeat(128).encodeToByteArray()
val revision = (line.repeat(64) + "(transfer aline bob alice)\n" + line.repeat(63)).encodeToByteArray()

/** Compare occurrence identities, including multiplicity, with an oracle fixed by the two inputs. */
fun compare(doc: ConfixDoc, pool: QuadStore, edited: Boolean) {
    val index = doc.index
    val roots = doc.roots
    val spans = index.facet(ConfixIndexK.Spans)
    val rows = index.incidence()
    check(rows.size == 384 && spans.size == 640)
    val hashes = index.facet(ConfixIndexK.StructuralHash)
    check(hashes.size == 128 && hashes.view.distinct().size == if (edited) 2 else 1)
    val alice = pool.intern("<alice>")
    val terms = 128 + rows.size
    val graph = GraphBuilder.numVertices(terms + pool.terms).buildDigraph()
    val expected = (0 until 384).filter { it % 3 != 1 && !(edited && it == 192) }
    rows.view.forEachIndexed { i, row ->
        val v = row.values
        val atom = v[0] as Int
        val pos = v[1] as Int
        val term = v[2] as Int
        val code = v[3] as Int
        check(atom == i / 3 * 5 && pos == i % 3 && term == atom + 2 + pos)
        val child = roots.b(i / 3).kids.b(pos + 1)
        val span = spans[term]
        check(child.open == span.a && child.close == span.b)
        check(span.a == i / 3 * line.length + s_[10, 16, 20][pos])
        graph.addEdge(i / 3, 128 + i)
        graph.addEdge(128 + i, terms + code)
        // One reading per store. The fixture has only bare ASCII names.
        val name = pool.lexeme(code).removeSurrounding("<", ">")
        check(doc.src[span.a..span.b].isAscii(name))
        pool.add("<urn:a:$atom>", "<urn:arg>", "<urn:i:$i>")
        pool.add("<urn:i:$i>", "<urn:term>", "<urn:name:$name>")
    }
    val reverse = graph.predecessors(terms + alice).map { slot ->
        val i = slot - 128
        check(graph.predecessors(slot).single() == i / 3)
        i
    }.sorted()
    check(reverse == expected)
    val catalog = Catalog(CursorTable("incidence") { rows }, pool.table())
    val pg = PgSession(PostgrestSurface(catalog), 1, 1)
    fun query(s: String) = (pg.run(s) as PgResult.Rows).rows
    val sql = query("SELECT atom, pos FROM incidence WHERE code = $alice ORDER BY atom, pos")
    check(sql.view.map { row ->
        val v = row.values
        val a = (v[0] as Number).toInt()
        val p = (v[1] as Number).toInt()
        check(a % 5 == 0 && p in 0..2)
        a / 5 * 3 + p
    } == expected)
    val rdf = query("SPARQL SELECT ?a ?i WHERE { ?a <urn:arg> ?i . ?i <urn:term> <urn:name:alice> . }")
    check(rdf.view.map { row ->
        val v = row.values
        val i = v[1].toString().removePrefix("<urn:i:").removeSuffix(">").toInt()
        check(v[0].toString() == "<urn:a:${i / 3 * 5}>")
        i
    }.sorted() == expected)
    println("edited=$edited code=$alice SQL=${sql.size} SPARQL=${rdf.size} Graph4J=${reverse.size}")
}

val files = JvmFileOperations()
fun <R> peg(root: String, op: (BtrfsPegCache) -> R): R =
    PackCasStore(files, root).use { cas ->
        HashTrie(files, root).use { op(BtrfsPegCache(cas, it, BtrfsCompression.NONE)) }
    }

/** Read the existing frame twice here to exercise the public logicIndex path unchanged. */
fun BtrfsPegCache.document(id: ContentId, pool: QuadStore): ConfixDoc {
    val frame = ByteArraySeries(requireNotNull(get(id)))
    val end = 4L + frame.u32le(0)
    require(end <= frame.size)
    return requireNotNull(logicIndex(id, pool)) j frame[4 until end.toInt()]
}

fun projections(root: String, src: Series<Byte>, edited: Boolean) {
    files.mkdirs(root)
    val syntax = LogicSyntax.CLIF
    val pool = QuadStore()
    val index = syntax.index(src, pool)
    compare(index j src, pool, edited)
    val file = files.resolvePath(root, "geometry.bin")
    IsamDataFile.write(ConfixIsamIsomorphism.geometry(index), file, useMonocursorGroupings = false)
    val data = IsamDataFile(file)
    data.open()
    val base = try { ConfixIsamIsomorphism.index(data, src, Syntax.JSON) } finally { data.close() }
    val other = QuadStore().apply { intern("<x>") }
    compare(syntax.facets(base, src, other) j src, other, edited)
    val id = peg(root) { cache ->
        val id = cache.peg(syntax, src.toArray(), index)
        cache.commit()
        println("peg $id rows=${cache.trie.size}")
        id
    }
    val last = QuadStore().apply {
        intern("<x>")
        intern("<y>")
    }
    peg(root) { compare(it.document(id, last), last, edited) }
}

/** The same geometry admits both interpretations. A separate CBOR reference selects the reading. */
fun readings(root: String, first: LogicSyntax) {
    val src = "(p *x ?x)".encodeToByteArray()
    val forms = _m[LogicSyntax.CLIF j "(<p> <*x> <?x>)", LogicSyntax.CGIF j "(exists (?0) (<p> ?0 ?0))"]
    val second = LogicSyntax.entries.single { it != first }
    fun reference(id: ContentId, syntax: LogicSyntax) = CanonicalCbor.encodeMap(
        _m["version" j 1, "syntax" j syntax.name, "geometry" j id.value, "source" j ContentId.of(src).value]
    )
    val id = peg(root) { cache ->
        fun put(s: LogicSyntax) = cache.peg(s, src, s.index(ByteArraySeries(src), QuadStore()))
        val id = put(first)
        check(put(second) == id)
        for (s in LogicSyntax.entries) cache.cas.put(reference(id, s))
        cache.commit()
        id
    }
    peg(root) { cache ->
        val doc = cache.document(id, QuadStore())
        val legacy = doc.index.facet(ConfixIndexK.Sentences)[0]
        println("legacy $first first -> $legacy for $id")
        check(legacy == forms[first])
        val pack = cache.cas as PackCasStore
        for (s in LogicSyntax.entries) {
            val ref = ContentId.of(reference(id, s))
            val fields = CanonicalCbor.decodeMap(requireNotNull(pack.getBounded(ref, 1024)))
            check((fields["version"] as Number).toInt() == 1)
            check(fields["geometry"] == id.value && fields["source"] == ContentId.of(doc.src.toArray()).value)
            val syntax = LogicSyntax.valueOf(fields["syntax"] as String)
            val ix = syntax.facets(doc.index, doc.src, QuadStore())
            check(ix.facet(ConfixIndexK.Sentences)[0] == forms[s])
            println("$syntax $ref")
        }
    }
}

class Writes(val volume: Volume) : Volume by volume {
    var bytes = 0
    var syncs = 0
    override suspend fun write(lba: Long, data: ByteBuffer) {
        bytes += data.remaining()
        volume.write(lba, data)
    }
    override suspend fun sync() {
        syncs++
        volume.sync()
    }
}

val stat = statKey(42, 100)
fun body(offset: Int) = Reiser4Key.of(42, Reiser4ItemType.BODY, 100, offset.toLong(), true)
suspend fun Reiser4Image.append(from: Int, end: Int, pack: Int): Reiser4Transaction {
    val tx = transaction()
    if (from > 0) remove(tx, stat)
    val sd = statDataBody(0x81A4, 1, end.toLong() * line.length)
    insert(tx, stat, STATIC_STAT_DATA_ID, sd.toSeries())
    for (i in from until end step pack) {
        val at = i * line.length
        val past = minOf(end, i + pack) * line.length
        insert(tx, body(at), FORMATTING_ID, original.toSeries()[at until past])
    }
    return tx
}

suspend fun measure(batch: Int, pack: Int, root: String? = null) {
    val v = Writes(realVolume())
    var im = Reiser4Image.open(v)
    for (i in 0 until 128 step batch) {
        im.commit(im.append(i, i + batch, pack))
        im = Reiser4Image.open(v, replay = true)
        val bytes = MountedReiser4(im).read(100, 0, original.size)
        check(bytes.toArray().contentEquals(original.copyOfRange(0, (i + batch) * line.length)))
        if (root != null && i + batch == 128) projections(files.resolvePath(root, "before"), bytes, false)
    }
    val before = v.bytes
    val syncs = v.syncs
    val first = (64 / pack) * pack
    val at = first * line.length
    val past = minOf(128, first + pack) * line.length
    val tx = im.remove(im.transaction(), body(at))
    im.insert(tx, body(at), FORMATTING_ID, revision.toSeries()[at until past])
    im.commit(tx)
    val bytes = MountedReiser4(Reiser4Image.open(v, replay = true)).read(100, 0, revision.size)
    check(bytes.toArray().contentEquals(revision))
    if (root != null) projections(files.resolvePath(root, "after"), bytes, true)
    println("batch=$batch pack=$pack written=$before syncs=$syncs edit=${v.bytes - before}")
}

suspend fun replay(stage: Int) {
    val volume = realVolume()
    val im = Reiser4Image.open(volume)
    val commit = im.layout(im.append(0, 128, 128))
    im.writeRecords(commit)
    if (stage >= 2) im.writeHeader(commit)
    if (stage >= 3) im.writeBack(commit)
    if (stage >= 4) im.writeSuper(commit)
    if (stage >= 5) im.writeFooter(commit)
    repeat(2) {
        val recovered = Reiser4Image.open(volume, replay = true)
        val file = MountedReiser4(recovered)
        if (stage == 1) check(file.stat(100) == null && !recovered.lookup(body(0)).found)
        else check(file.read(100, 0, original.size).toArray().contentEquals(original))
        check(recovered.journal().empty)
    }
    println("replay stage=$stage twice")
}

fun main(args: Array<String>) = runBlocking {
    val root = files.resolvePath(args.single(), "graphfs")
    require(!files.exists(root))
    files.mkdirs(root)
    for (s in LogicSyntax.entries) readings(files.resolvePath(root, s.name), s)
    measure(128, 128, root)
    for (pack in s_[22, 21, 16, 1].view) measure(128, pack)
    measure(16, 16)
    measure(16, 1)
    measure(1, 1)
    for (stage in 1..5) replay(stage)
}
