package borg.trikeshed.graal.subvm

import borg.trikeshed.lib.*
import borg.trikeshed.nlp.*
import borg.trikeshed.parse.jsonOf
import borg.trikeshed.parse.reifyStrict
import borg.trikeshed.pointcut.VmFacet
import borg.trikeshed.vm.Teleported
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Stanza's trees over the tokens of a parse already made. That parse has split the text and named its entities; the held Stanza
 * models tag, lemmatize and draw the basic tree of each of its sentences; CoreNLP's `UniversalEnhancer`, which needs no model,
 * adds the shared subjects and the case-labelled relations the clause readers use. The offsets stay exact to the source, and
 * the two readings can be laid side by side token for token.
 * Stanza runs in a host Python process of the held venv, offline, one line of JSON each way; its owner closes it.
 */
class StanzaRuntime : AutoCloseable {
    private val gate = Mutex()
    @Volatile private var parser: StanzaWorker? = null
    private var enhancer: StanzaEnhancer? = null
    @Volatile private var closed = false
    /** Readings made, by text: every question asked of one inspection is asked of the same one. */
    private val parsed = NlpParseCache(CACHE_BYTES)

    /** Stanza's reading of the text of [base], over the tokens of [base]; shouted text in sentence case, as CoreNLP reads it. */
    suspend fun read(base: NlpDocument): NlpDocument {
        check(!closed) { "Stanza reader is closed" }
        val sentences = base.sentences.view.toList()
        if (sentences.isEmpty()) return base
        val cased = CoreNlpRuntime.sentenceCase(base.text)
        val baseTokens = sentences.map { it.tokens.view.toList() }
        val words = baseTokens.map { ts -> ts.map { cased.substring(it.begin, it.end) } }
        return gate.withLock {
            check(!closed) { "Stanza reader is closed" }
            parsed[base.text]?.let { met -> if (sameTokens(met, base)) return@withLock met }
            withContext(Dispatchers.IO) {
                val worker = parser ?: StanzaWorker.start(python.path, resources.absolutePath).also { parser = it }
                val trees = trees(worker.exchange(jsonOf(_m["sentences" j words])), words)
                val graphs = jsonOf(trees.mapIndexed { k, tree -> tree.mapIndexed { i, w -> listOf(words[k][i], w.head, w.relation, w.tag) } })
                val active = enhancer ?: StanzaEnhancer().also { enhancer = it }
                val dependencies = dependencies(active.enhance(graphs), sentences.size)
                val out = sentences.indices.map { k ->
                    val tokensOut = baseTokens[k].mapIndexed { i, t -> t.copy(lemma = trees[k][i].lemma, tag = trees[k][i].tag) }
                    sentences[k].copy(tokens = tokensOut.toSeries(), dependencies = dependencies[k].toSeries())
                }
                NlpDocument(base.text, out.toSeries(), metadata(worker.ready, base.metadata), base.mentions).also { parsed.put(base.text, it) }
            }
        }
    }

    /** A read in flight ends with the process it waits on; none starts another. */
    override fun close() {
        closed = true
        parser?.close()
        runBlocking { gate.withLock {
            parser?.close(); parser = null
            enhancer?.close(); enhancer = null
        } }
    }

    private fun metadata(ready: Map<String, String>, base: NlpMetadata?): NlpMetadata = NlpMetadata(
        processor = "stanza.Pipeline",
        implementation = StanzaRuntime::class.java.name,
        runtime = buildMap { putAll(ready); base?.let { put("tokens", it.processor) } },
        configuration = _m["processors" j "tokenize,pos,lemma,depparse", "tokenize_pretokenized" j "true"],
    )

    /** Whether [met] was read over the tokens [base] has; the same text may have been split otherwise. */
    private fun sameTokens(met: NlpDocument, base: NlpDocument): Boolean = met.sentences.size == base.sentences.size && (0 until base.sentences.size).all { k ->
        val a = met.sentences[k].tokens; val b = base.sentences[k].tokens
        a.size == b.size && (0 until b.size).all { a[it].begin == b[it].begin && a[it].end == b[it].end && a[it].ner == b[it].ner }
    }

    companion object {
        private const val CACHE_BYTES = 64L * 1024 * 1024

        /** The held models; the venv stands beside them. */
        val resources: File get() = File(java.lang.System.getenv("TRIKESHED_STANZA_RESOURCES")
            ?: "${java.lang.System.getProperty("user.home")}/.local/share/TrikeShed/stanza/resources")
        val python: File get() = File(resources.absoluteFile.parentFile, "venv/bin/python")

        /** Whether the interpreter, the models and the enhancer's jar are all held. */
        fun installed(): Boolean = python.canExecute() && File(resources, "en/depparse/combined_charlm.pt").isFile && CoreNlpRuntime.MODULE in GuestModules.installed()
    }
}

private data class StanzaWord(val head: Int, val relation: String, val lemma: String, val tag: String)

private fun wholeNumber(value: Any?): Int = (value as Number).toInt()

/** The worker's reply, checked against what was sent: one list of words per sentence, each word [head, relation, lemma, xpos]. */
private fun trees(reply: String, words: List<List<String>>): List<List<StanzaWord>> {
    val sentences = (reifyStrict(reply) as? Map<*, *>)?.get("sentences") as? List<*> ?: error("Stanza worker replied with ${reply.take(200)}")
    check(sentences.size == words.size) { "Stanza replied with ${sentences.size} sentences for ${words.size}" }
    return sentences.mapIndexed { k, sentence ->
        val rows = sentence as List<*>
        check(rows.size == words[k].size) { "Stanza replied with ${rows.size} words for ${words[k].size} in sentence $k" }
        rows.map { row -> (row as List<*>).let { StanzaWord(wholeNumber(it[0]), it[1].toString(), it[2].toString(), it[3].toString()) } }
    }
}

/** Enhanced rows per sentence: [governor, dependent, relation, governorCopy, dependentCopy]. */
private fun dependencies(json: String, sentences: Int): List<List<NlpDependency>> {
    val rows = reifyStrict(json) as? List<*> ?: error("corenlp enhancer returned ${json.take(200)}")
    check(rows.size == sentences) { "corenlp enhancer returned ${rows.size} sentences for $sentences" }
    return rows.map { sentence ->
        (sentence as List<*>).map { row ->
            (row as List<*>).let { NlpDependency(wholeNumber(it[0]), wholeNumber(it[1]), it[2].toString(), wholeNumber(it[3]), wholeNumber(it[4])) }
        }
    }
}

private inline fun <T> withLoader(loader: ClassLoader, block: () -> T): T {
    val previous = Thread.currentThread().contextClassLoader
    Thread.currentThread().contextClassLoader = loader
    return try { block() } finally { Thread.currentThread().contextClassLoader = previous }
}

/** The Python worker: one JSON line in, one out. Stdout carries only the protocol; stderr is kept as a tail. */
private class StanzaWorker private constructor(private val process: Process) {
    private val stdin = process.outputStream.bufferedWriter(Charsets.UTF_8)
    private val stdout = process.inputStream.bufferedReader(Charsets.UTF_8)
    private val stderr = StringBuilder()

    init {
        Thread {
            process.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(4096)
                while (true) {
                    val n = reader.read(buffer)
                    if (n < 0) break
                    synchronized(stderr) {
                        stderr.append(buffer, 0, n)
                        if (stderr.length > TAIL_CHARS) stderr.delete(0, stderr.length - TAIL_CHARS)
                    }
                }
            }
        }.apply { isDaemon = true; name = "stanza-stderr"; start() }
    }

    val ready: Map<String, String> = (reifyStrict(line()) as? Map<*, *> ?: error("Stanza worker's first line is not an object: ${tail()}"))
        .entries.associate { (k, v) -> k.toString() to v.toString() }

    fun exchange(request: String): String {
        try {
            stdin.write(request)
            stdin.write("\n")
            stdin.flush()
        } catch (failure: IOException) {
            throw IllegalStateException("Stanza worker closed its input: ${tail()}", failure)
        }
        return line()
    }

    fun close() {
        process.destroy()
        process.waitFor()
    }

    private fun line(): String = stdout.readLine()
        ?: throw IllegalStateException("Stanza worker ended with exit ${process.waitFor()}: ${tail()}")

    private fun tail(): String = synchronized(stderr) { stderr.toString() }

    companion object {
        private const val TAIL_CHARS = 4000

        fun start(python: String, resources: String): StanzaWorker {
            val builder = ProcessBuilder(python, "-u", "-c", WORKER)
            builder.environment().apply {
                clear()
                putAll(GuestEnvironment.curated())
                put("STANZA_RESOURCES_DIR", resources)
                put("HF_HUB_OFFLINE", "1")
                put("TRANSFORMERS_OFFLINE", "1")
                put("TOKENIZERS_PARALLELISM", "false")
            }
            val process = builder.start()
            return try { StanzaWorker(process) } catch (failure: Throwable) { process.destroy(); process.waitFor(); throw failure }
        }
    }
}

/** The CoreNLP enhancer in its own isolate; the graph is rebuilt from Stanza's basic tree and enhanced as Java would. */
private class StanzaEnhancer {
    private val loader: ClassLoader = GuestModules.loaderFor(CoreNlpRuntime.MODULE)
        ?: error("CoreNLP module is not installed; run ./gradlew -p utils/subvm installCorenlp")
    private val isolate = InProcessIsolate("stanza-enhancer", VmFacet.JVM, Budget(statements = 0, wallMillis = 0), guestModule = CoreNlpRuntime.MODULE)

    init {
        try { withLoader(loader) { isolate.eval(ENHANCER, "stanza-enhancer.js") } }
        catch (failure: Throwable) { isolate.close(); throw failure }
    }

    fun enhance(json: String): String {
        val wire = withLoader(loader) { isolate.call("enhance", Teleported.Str(json)) }
        return (wire as? Teleported.Str)?.v ?: error("corenlp enhancer returned $wire")
    }

    fun close() = isolate.close()
}

private const val WORKER = """
import hashlib, io, json, sys
protocol = sys.stdout
sys.stdout = sys.stderr
import stanza
import torch

def digest(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            h.update(block)
    return h.hexdigest()

nlp = stanza.Pipeline('en', processors='tokenize,pos,lemma,depparse', tokenize_pretokenized=True, use_gpu=False, verbose=False, download_method=None)
pos = nlp.processors['pos'].config
lemma = nlp.processors['lemma'].config
depparse = nlp.processors['depparse'].config
models = {
    'pos': pos['model_path'],
    'lemma': lemma['model_path'],
    'depparse': depparse['model_path'],
    'pretrain': pos['pretrain_path'],
    'forward_charlm': pos['forward_charlm_path'],
    'backward_charlm': pos['backward_charlm_path'],
}
ready = {'stanza': stanza.__version__, 'torch': torch.__version__}
for name, path in models.items():
    ready['sha256.' + name] = digest(path)
protocol.write(json.dumps(ready, sort_keys=True) + '\n')
protocol.flush()

requests = io.TextIOWrapper(sys.stdin.buffer, encoding='utf-8')
for line in requests:
    sentences = json.loads(line)['sentences']
    doc = nlp([list(s) for s in sentences])
    reply = {'sentences': [[[w.head, w.deprel, w.lemma, w.xpos] for w in s.words] for s in doc.sentences]}
    protocol.write(json.dumps(reply) + '\n')
    protocol.flush()
"""

private const val ENHANCER = """
var Annotation = Java.type('edu.stanford.nlp.pipeline.Annotation');
var ArrayCoreMap = Java.type('edu.stanford.nlp.util.ArrayCoreMap');
var ArrayList = Java.type('java.util.ArrayList');
var IndexedWord = Java.type('edu.stanford.nlp.ling.IndexedWord');
var CoreLabel = Java.type('edu.stanford.nlp.ling.CoreLabel');
var SemanticGraph = Java.type('edu.stanford.nlp.semgraph.SemanticGraph');
var GrammaticalRelation = Java.type('edu.stanford.nlp.trees.GrammaticalRelation');
var Language = Java.type('edu.stanford.nlp.international.Language');
var Enhancer = Java.type('edu.stanford.nlp.trees.ud.ProcessUniversalEnhancerRequest');
var Sentences = Java.type('edu.stanford.nlp.ling.CoreAnnotations${'$'}SentencesAnnotation').class;
var Basic = Java.type('edu.stanford.nlp.semgraph.SemanticGraphCoreAnnotations${'$'}BasicDependenciesAnnotation').class;
var Enhanced = Java.type('edu.stanford.nlp.semgraph.SemanticGraphCoreAnnotations${'$'}EnhancedDependenciesAnnotation').class;
function enhance(json) {
  var input = JSON.parse(json);
  var annotation = new Annotation('');
  var sentences = new ArrayList();
  for (var k = 0; k < input.length; k++) {
    var words = input[k], graph = new SemanticGraph(), vertices = [];
    for (var i = 0; i < words.length; i++) {
      var label = new CoreLabel();
      label.setValue(words[i][0]);
      label.setWord(words[i][0]);
      label.setTag(words[i][3]);
      label.setIndex(i + 1);
      label.setSentIndex(0);
      vertices.push(new IndexedWord(label));
      graph.addVertex(vertices[i]);
    }
    for (var i = 0; i < words.length; i++) {
      if (words[i][1] == 0) graph.addRoot(vertices[i]);
      else graph.addEdge(vertices[words[i][1] - 1], vertices[i], GrammaticalRelation.valueOf(Language.UniversalEnglish, words[i][2]), 1.0, false);
    }
    var sentence = new ArrayCoreMap();
    sentence.set(Basic, graph);
    sentences.add(sentence);
  }
  annotation.set(Sentences, sentences);
  Enhancer.enhanceEnglishDependencies(annotation);
  var out = [];
  for (var k = 0; k < input.length; k++) {
    var g = sentences.get(k).get(Enhanced), rows = [];
    for (var ri = g.getRoots().iterator(); ri.hasNext();) {
      var root = ri.next();
      rows.push([0, root.index(), 'root', 0, root.copyCount()]);
    }
    var es = g.edgeListSorted();
    for (var j = 0; j < es.size(); j++) {
      var e = es.get(j);
      rows.push([e.getGovernor().index(), e.getDependent().index(), e.getRelation().toString(), e.getGovernor().copyCount(), e.getDependent().copyCount()]);
    }
    out.push(rows);
  }
  return JSON.stringify(out);
}
"""
