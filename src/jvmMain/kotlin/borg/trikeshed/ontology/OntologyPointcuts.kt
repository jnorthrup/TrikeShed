package borg.trikeshed.ontology

import borg.trikeshed.agent.modelmux.Airgap
import borg.trikeshed.agent.modelmux.ModelMux
import borg.trikeshed.agent.modelmux.acp.id
import borg.trikeshed.job.CasStore
import borg.trikeshed.job.ContentId
import borg.trikeshed.lib.*
import borg.trikeshed.pointcut.VmFacet
import borg.trikeshed.vm.*
import kotlinx.coroutines.runBlocking
import java.io.File
import java.lang.System

/** What curation and ingest hold of one term: the classes of the tables it stands for are [CorpusOntology.mapping]'s; the rest is what ingest saw. */
data class OntologyNode(val term: String, val options: List<String> = emptyList(), val role: Pair<String, Int>? = null, val context: String = "")

/** The oracle of ontology/mint: it chooses from the closed set of options, or answers null. */
fun interface OntologyOracle {
    suspend fun choose(term: String, options: List<String>, context: String, role: Pair<String, Int>?): List<String>?
}

/** The modelmux as the oracle: available only while the mux holds the model; the reply names options, and only options are kept. */
class ModelMuxOracle(private val mux: ModelMux, private val modelId: String) : OntologyOracle {
    val available: Boolean get() = mux.listModels().view.any { it.id == modelId }

    override suspend fun choose(term: String, options: List<String>, context: String, role: Pair<String, Int>?): List<String>? {
        if (!available) return null
        val asked = "Term: $term\nContext: $context\n" + (role?.let { "Role: argument ${it.second} of ${it.first}\n" } ?: "") +
            "Choose the classes of the term from this closed set and answer a JSON array of them, [] for none: " +
            options.joinToString(", ", "[", "]") { "\"$it\"" }
        val reply = mux.chat(modelId, 1 j { _: Int -> "user" j asked }, temperature = 0.0).getOrNull()?.a ?: return null
        return options.filter { "\"$it\"" in reply }
    }
}

/**
 * The parent's side of utils/sumo-nix/graal.nix: the three pointcuts of the sumo-nix isolate, answered from the ontology that
 * curation holds. ontology/mint answers null where no oracle is available or [Airgap] is active (absence is not refutation);
 * ontology/retain keeps the mapping and answers its content id.
 */
open class OntologyPointcuts(
    val ontology: CorpusOntology,
    private val held: () -> List<OntologyNode>,
    private val oracle: OntologyOracle? = null,
    private val cas: CasStore? = null,
) {
    val retained = LinkedHashMap<String, ContentId>()

    open fun nodes(q: Teleported): Teleported {
        val limit = q.int("limit")
        val all = held().let { if (limit == null) it else it.take(limit) }
        return Teleported.ofHost(all.map { n ->
            mapOf("term" to n.term, "classes" to (ontology.mapping(n.term)["classes"] as List<*>).map { it.toString() },
                "options" to n.options, "context" to n.context,
                "role" to n.role?.let { (relation, position) -> mapOf("relation" to relation, "position" to position) })
        })
    }

    open fun mint(q: Teleported): Teleported = runBlocking {
        if (oracle == null || Airgap.active()) return@runBlocking Teleported.Null
        val options = (q.field("options") as? Teleported.Arr)?.v.orEmpty().mapNotNull { (it as? Teleported.Str)?.v }
        val role = q.field("role")?.let { r -> r.str("relation")?.let { it to (r.int("position") ?: 0) } }
        oracle.choose(q.str("term") ?: "", options, q.str("context") ?: "", role)?.let { Teleported.ofHost(it) } ?: Teleported.Null
    }

    open fun retain(q: Teleported): Teleported {
        val term = q.str("term") ?: error("ontology/retain: no term")
        val bytes = q.canonical().encodeToByteArray()
        val cid = cas?.put(bytes) ?: ContentId.of(bytes)
        retained[term] = cid
        return Teleported.ofHost(mapOf("retained" to term, "classes" to q.field("classes"), "cid" to cid.value))
    }
}

/**
 * The sumo-nix isolate: `nix-truffle --serve` as a child process over [SubVmProtocol], standing over graal.nix with the pinned
 * sumo-nix and its KIF files. A library; whoever owns the daemon decides when it starts.
 *
 * @param lib the install's lib directory of nix-truffle (its jars), @param bin mlir-nix's build/bin
 */
class SumoNixIsolate(
    private val pointcuts: OntologyPointcuts,
    lib: File, bin: File, private val graal: File, private val sumoNix: File, private val kifs: List<File>,
) : AutoCloseable {
    private val java = File(System.getProperty("java.home"), "bin/java").path
    private val host = ProcessIsolateHost("sumo-nix", VmFacet.JVM, JvmProcessPipe(listOf(java, "-Xmx1g",
        "--enable-native-access=ALL-UNNAMED", "--sun-misc-unsafe-memory-access=allow",
        "-cp", lib.listFiles { f -> f.name.endsWith(".jar") }.orEmpty().sortedBy { it.name }.joinToString(File.pathSeparator) { it.path },
        "borg.trikeshed.nixtruffle.MainKt", "--bin", bin.path, "--serve")))

    init {
        host.delegate("ontology/nodes", { pointcuts.nodes(it.firstOrNull() ?: Teleported.Null) })
        host.delegate("ontology/mint", { pointcuts.mint(it.first()) })
        host.delegate("ontology/retain", { pointcuts.retain(it.first()) })
        host.eval("import ${graal.path} { sumoNix = ${sumoNix.path}; kifs = [ ${kifs.joinToString(" ") { it.path }} ]; }", "g")
    }

    val handle: VmHandle get() = host

    /** One pass over what the parent holds: each node by the verdict of class reasoning. */
    fun reconcile(limit: Int? = null): Teleported = host.call("g.reconcile", Teleported.ofHost(limit?.let { mapOf("limit" to it) } ?: emptyMap<String, Any?>()))

    override fun close() = host.close()
}
