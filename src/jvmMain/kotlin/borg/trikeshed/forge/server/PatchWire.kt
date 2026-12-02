package borg.trikeshed.forge.server

import borg.trikeshed.parse.reify
import borg.trikeshed.parse.reifyMap
import borg.trikeshed.parse.jsonOf

import borg.trikeshed.cursor.BudgetCoord
import borg.trikeshed.modelmux.BrainClient
import borg.trikeshed.job.ContentId
import borg.trikeshed.modelmux.Frame
import borg.trikeshed.litebike.JvmKanbanServer
import borg.trikeshed.memory.CouchIndexBridge
import borg.trikeshed.narsese.AngularCodec
import borg.trikeshed.narsese.BeliefBagElement
import borg.trikeshed.narsese.BeliefIntake
import borg.trikeshed.narsese.DecisionProvider
import borg.trikeshed.util.oroboros.CouchAttachmentGateway
import borg.trikeshed.util.oroboros.WorktreeCouchGateway
import borg.trikeshed.job.CasStore
import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.file.spi.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.lang.System
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * ProjectScopes — oroboros as a MULTIPROJECT daemon: the store hierarchs first
 * by project, then by project subscopes as the blackboard identifies seams in
 * the data (taxonomy prefixes ARE the seams; principal-concept introspection
 * surfaces the unnamed ones).
 *
 * Mounting is drag-a-directory cheap: classify (a `.git` marks a PROJECT →
 * `projects/<name>/`; anything else is a pile of mining ASSETS →
 * `assets/<name>/`), absorb the worktree into the couch/CAS plane, index the
 * taxonomy routes, and — when the belief bag is live — mint capped organic
 * epistemic signals from the text so the scope resonates immediately.
 * Increment 1: extra scopes get the worktree plane only (no git-object plane,
 * no watchers); the primary project keeps its full choreography.
 */
class ProjectScopes(
    private val fileOps: FileOperations,
    private val attachments: CouchAttachmentGateway,
    private val couchIndexBridge: CouchIndexBridge,
    private val casStore: CasStore,
    private val beliefBag: BeliefBagElement?,
    /** Mounted hierarchies become their OWN couch databases (shared CAS). */
    private val projectDbs: ProjectDbRegistry? = null,
    /** Mount ledger (forge home): boot replays it so project dbs survive restarts. */
    private val ledgerFile: File? = null,
    /**
     * Forge-home mirror root (`files/<name>/`). Mounted hierarchies are CLONED
     * here (APFS clonefile: instant, block-shared — the fs dedupes, so clone
     * without fear) and the db reconciles FROM the clone: the original folder
     * can move or vanish and the project survives. Uploads mirror here too, so
     * every project db has a browsable on-disk twin.
     */
    private val filesRoot: File? = null,
) {
    data class Scope(
        val name: String,
        val path: String,
        val kind: String,     // "git" | "assets"
        val prefix: String,
        val paths: Int,
        val minted: Int,
        /** Docs in the project's own database (0 for the pre-db prefix scopes). */
        val docs: Int = 0,
        val decisionProvider: DecisionProvider? = null,
    )

    @Volatile
    private var scopes: List<Scope> = emptyList()
    private val mutex = Mutex()
    // Loaded before mount/remount hooks can offer any document to intake.
    private val ledgerLock = Any()
    private val intakePolicies = ProjectIntakePolicies(ledgerFile, fileOps, casStore, ledgerLock)
    private val unmountRecovery = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Serialize managed-path changes with promotion of their prior content into owned CAS bytes. */
    private val sourceWrites = Any()
    private val closingSources = mutableSetOf<String>()

    private fun retainSource(name: String, ref: borg.trikeshed.util.oroboros.OroborosAttachmentRef) {
        check(ref.contentId.value.matches(Regex("sha256:[0-9a-f]{64}"))) { "invalid source CID: ${ref.path}" }
        val bytes = casStore.get(ref.contentId) ?: filesRoot?.let { root ->
            File(File(root, name), ref.path).takeIf { it.isFile }?.readBytes()
        }
        check(bytes != null && ContentId.of(bytes) == ref.contentId) { "prior source bytes cannot be retained: $name/${ref.path}" }
        check(casStore.put(bytes) == ref.contentId) { "retained source CID changed: $name/${ref.path}" }
    }

    fun list(): List<Scope> = scopes

    /** Capture the actual mounted database, rather than a name that a later mount can reuse. */
    internal fun linkOwner(name: String): ProjectDb? = synchronized(sourceWrites) {
        if (name in closingSources) null else projectDbs?.get(name)
    }

    /** Conditional link publication and admission share the ordinary upload/removal owner. */
    internal fun importLink(expected: ProjectDb, target: String, bytes: ByteArray, notes: ByteArray,
                            provider: DecisionProvider?, admit: ((String, String, DecisionProvider?) -> Unit)?,
                            manualIntake: Boolean = false): ContentId = synchronized(sourceWrites) {
        val name = expected.name
        val rel = target.trim('/')
        require(rel == target && rel.isNotBlank() && rel.split('/').none { it.isBlank() || it == "." || it == ".." }) { "Invalid link path" }
        val notePath = rel + borg.trikeshed.lcnc.ProjectNodes.NOTES_SUFFIX
        val cid = ContentId.of(bytes)
        val proposed = borg.trikeshed.lcnc.ProjectNodes.conventions(notes.decodeToString(throwOnInvalidSequence = true))
        require(proposed["sha256"] == cid.hex && proposed["bytes"] == bytes.size.toString()) { "Link notes differ from the body" }
        val addresses = s_[proposed["url"], proposed["requested"]].view.filterNotNull().map(LinkGrab::work).toSet()
        require(addresses.isNotEmpty()) { "Link source address is unavailable" }
        fun current() {
            check(name !in closingSources && projectDbs?.get(name) === expected) { "Link project was unmounted or replaced" }
            require(!manualIntake || intakeMode(name) == CurationIntake.Mode.Manual) { "Project is not configured for manual intake" }
        }
        fun mirror(path: String, existing: Boolean) {
            filesRoot?.let { root ->
                var at = root.toPath().toAbsolutePath().normalize()
                check(!java.nio.file.Files.isSymbolicLink(at)) { "Link mirror root is a symbolic link" }
                for (part in (name + "/" + path).split('/')) {
                    at = at.resolve(part)
                    check(!java.nio.file.Files.isSymbolicLink(at)) { "Link mirror path is a symbolic link" }
                }
                check(existing || !java.nio.file.Files.exists(at, java.nio.file.LinkOption.NOFOLLOW_LINKS)) { "Link mirror target is already owned" }
            }
        }
        current()
        val head = expected.store.head
        val bodyBefore = head.slot(rel)
        val noteBefore = head.slot(notePath)
        val body = expected.gateway.getAttachmentRef(rel)
        val priorNotes = expected.gateway.getAttachmentRef(notePath)
        require(bodyBefore == null || bodyBefore.deleted || body?.contentId == cid) { "Link body target is already owned" }
        require(body == null || body.length == bytes.size.toLong()) { "Link body length differs" }
        require(noteBefore == null || noteBefore.deleted || priorNotes != null) { "Link notes target is already owned" }
        if (priorNotes != null) {
            require(priorNotes.length <= 262_144) { "Link notes exceed the provenance bound" }
            val retained = requireNotNull(casStore.get(priorNotes.contentId)) { "Link notes are unavailable" }
            require(ContentId.of(retained) == priorNotes.contentId) { "Link notes changed" }
            val parsed = borg.trikeshed.lcnc.ProjectNodes.conventions(retained.decodeToString(throwOnInvalidSequence = true))
            require(parsed["sha256"] == cid.hex && parsed["bytes"]?.let { it == bytes.size.toString() } != false &&
                s_[parsed["url"], parsed["requested"]].view.filterNotNull().any { LinkGrab.work(it) in addresses }) { "Link notes target belongs to another source" }
        } else require(body == null) { "Existing document has no matching link provenance" }
        mirror(rel, body != null); mirror(notePath, priorNotes != null)
        if (priorNotes == null) uploadPut(name, notePath, notes, provider, manualIntake = manualIntake)
        current()
        // Couch subscribers run synchronously and may publish a user body during the notes write.
        require(head.slot(rel) == bodyBefore) { "Link body changed while notes were published" }
        val note = requireNotNull(expected.gateway.getAttachmentRef(notePath))
        require(note.contentId == (priorNotes?.contentId ?: ContentId.of(notes))) { "Link notes changed during publication" }
        mirror(rel, body != null); mirror(notePath, true)
        if (body == null) uploadPut(name, rel, bytes, provider, manualIntake = manualIntake, admit = { _, _, _ -> })
        current()
        require(expected.gateway.getAttachmentRef(rel)?.contentId == cid &&
            expected.gateway.getAttachmentRef(notePath)?.contentId == note.contentId) { "Link source changed during publication" }
        val retained = requireNotNull(casStore.get(cid)) { "Link body is unavailable" }
        require(ContentId.of(retained) == cid) { "Link body changed before admission" }
        if (!manualIntake) (admit ?: onDocument)?.invoke(name, rel, provider)
        current()
        require(expected.gateway.getAttachmentRef(rel)?.contentId == cid &&
            expected.gateway.getAttachmentRef(notePath)?.contentId == note.contentId) { "Link source changed during admission" }
        cid
    }

    private val documentProviders = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, DecisionProvider>()
    fun decisionProvider(project: String, id: String): DecisionProvider? = documentProviders[project to id]
        ?: scopes.firstOrNull { it.name == project }?.decisionProvider

    /** This controls future intake admissions, not direct joins or existing constellation members. */
    fun intakeMode(project: String): CurationIntake.Mode = unmountRecovery[project]?.let { CurationIntake.Mode.Blocked(it) }
        ?: intakePolicies.mode(project)

    fun intakePolicyStatus(project: String): Map<String, Any?> = when (val mode = intakeMode(project)) {
        CurationIntake.Mode.Legacy -> mapOf("mode" to "legacy")
        CurationIntake.Mode.Manual -> _m["mode" j "manual"]
        is CurationIntake.Mode.ReviewRequired -> mapOf("mode" to "review-required", "ontologyCid" to mode.ontologyCid.value)
        is CurationIntake.Mode.Blocked -> mapOf("mode" to "blocked", "reason" to mode.reason)
    } + ("appliesTo" to "future-intake-admissions")

    /** Persist a per-project selection; failure never acknowledges a policy change. */
    fun setIntakePolicy(project: String, mode: CurationIntake.Mode) = synchronized(sourceWrites) {
        require(scopes.any { it.name == project }) { "no project '$project'" }
        check(!unmountRecovery.containsKey(project)) { "Project requires unmount recovery" }
        intakePolicies.set(project, mode)
    }

    /** An explicit document request persists independently of later project selections. */
    fun admitDocument(project: String, id: String, provider: DecisionProvider? = decisionProvider(project, id)) {
        val selectedText = CurationIntake.explicitText(id)
        require(!borg.trikeshed.lcnc.ProjectNodes.twin(id) && !id.endsWith(ProjectMiner.FOOTNOTES_SUFFIX) &&
            (selectedText || id.substringAfterLast('.', "").lowercase() in ProjectMiner.MINEABLE)) { "Document format is not supported for curation: $id" }
        val pdb = requireNotNull(projectDbs?.get(project)) { "no project db '$project'" }
        synchronized(sourceWrites) {
            check(project !in closingSources) { "project is unmounting: $project" }
            val head = pdb.store.head
            val rev = requireNotNull(head.getRev(id)) { "no document '$project/$id'" }
            val seq = requireNotNull(head.sequenceOf(id)) { "Document sequence is unavailable" }
            val ref = requireNotNull(pdb.gateway.getAttachmentRef(id)) { "no document '$project/$id'" }
            check(!head.isDeleted(id) && head.getRev(id) == rev && head.sequenceOf(id) == seq) {
                "Document revision changed during selection"
            }
            val selected = borg.trikeshed.lcnc.ProjectDoc(project, id, ref.contentId.value, rev, seq, ref.length, ref.contentType)
            if (selectedText) {
                requireNotNull(onTextForReview) { "Text review intake is not available" }.invoke(selected)
            } else {
                val intake = requireNotNull(onExplicitDocument) { "Document curation intake is not available" }
                if (provider != null) {
                    manifestFileFor(project)?.appendText("$id\t${ref.contentId.value}\t${ref.length}\t${provider.id}\n")
                    documentProviders[project to id] = provider
                }
                intake.invoke(selected, provider)
            }
        }
    }

    /** The primary repo registers as scope zero (already absorbed by the daemon's own choreography). */
    fun registerPrimary(repoDir: File, paths: Int) {
        val s = Scope(repoDir.name.lowercase(), repoDir.absolutePath, "git", WorktreeCouchGateway.WORKTREE_PREFIX, paths, 0)
        scopes = listOf(s) + scopes.filter { it.name != s.name }
    }

    suspend fun mount(rawPath: String, decisionProvider: DecisionProvider? = null): Scope = mutex.withLock {
        val dir = File(rawPath.removePrefix("file://")).canonicalFile
        require(dir.isDirectory) { "not a directory: $rawPath" }
        // Sanitize, don't refuse: "My PDFs" mounts as "my-pdfs" — boom, not a regex lecture.
        val name = dir.name.lowercase().replace(Regex("[^a-z0-9._-]+"), "-").trim('-', '.')
        require(name.isNotBlank()) { "folder name '${dir.name}' sanitizes to nothing" }
        require(scopes.none { it.name == name }) { "scope '$name' already mounted" }
        projectDbs?.refusalFor(name)?.let { throw IllegalArgumentException(it) }
        val kind = if (File(dir, ".git").exists()) "git" else "assets"

        // Clone the hierarchy into the forge home first (reflink/clonefile — the fs
        // dedupes blocks, the CAS dedupes content: both strategies, no fear). The db
        // reconciles FROM the clone, so the original folder owes us nothing after this.
        val sourceDir = cloneIntoFilesRoot(name, dir) ?: dir

        // The dropped hierarchy becomes its OWN project db: the db name is the
        // namespace, doc ids are the relative paths, blobs share the daemon CAS.
        // (Registry absent = legacy prefix-scope absorb into the shared db.)
        val registry = projectDbs
        val (prefix, scopeGateway) = if (registry != null) {
            val store = projectStore(name)
            val db = borg.trikeshed.couch.Couch(name, store, casStore)
            val gateway = CouchAttachmentGateway(store, casStore)
            val pdb = ProjectDb(name, dir.absolutePath, kind, db, store, gateway,
                borg.trikeshed.couch.CouchWireRouter(db, attachmentPrefix = ""))
            registry.register(pdb)
            "$name/" to gateway
        } else {
            ((if (kind == "git") "projects/" else "assets/") + name + "/") to attachments
        }

        val snap = withContext(Dispatchers.IO) {
            WorktreeCouchGateway(fileOps, scopeGateway, prefix = if (registry != null) "" else prefix)
                .reconcile(sourceDir.absolutePath, agentId = "oroboros", revision = kind, sequence = System.currentTimeMillis())
        }
        couchIndexBridge.indexReconciliation(
            prefix,
            snap.paths.size j { i: Int -> if (registry != null) prefix + snap.paths[i] else snap.paths[i] },
            via = scopeGateway,
            docId = { if (registry != null) it.removePrefix(prefix) else it },
        )
        ledgerAppend(name, kind, sourceDir.absolutePath, decisionProvider)

        val scope = Scope(
            name, sourceDir.absolutePath, kind, prefix, snap.paths.size, 0,
            docs = projectDbs?.get(name)?.docCount ?: 0,
            decisionProvider = decisionProvider,
        )
        scopes = scopes + scope
        manifestFileFor(name)?.takeIf { it.isFile }?.forEachLine { line ->
            val parts = line.split('\t')
            parts.getOrNull(3)?.takeIf { it.isNotBlank() }?.let { documentProviders[name to parts[0]] = DecisionProvider.of(it) }
        }
        onDocument?.let { hook -> for (i in 0 until snap.paths.size) hook(name, snap.paths[i], this.decisionProvider(name, snap.paths[i])) }
        scope
    }

    /**
     * Browser-drop lane: modern Chrome never reveals a dropped folder's host
     * path (no file:// uri-list), so the client WALKS the hierarchy and uploads
     * the bytes. An uploaded project db persists via a per-db manifest
     * (relpath TAB cid TAB length TAB decisionProvider?) beside the ledger — blobs are already CAS
     * citizens, so boot rebuilds the db from the manifest alone.
     */
    suspend fun beginUpload(rawName: String, kind: String = "assets", decisionProvider: DecisionProvider? = null,
                            manualIntake: Boolean = false): Scope = mutex.withLock { synchronized(sourceWrites) {
        val registry = projectDbs ?: throw IllegalStateException("project dbs not wired")
        val name = rawName.lowercase().replace(Regex("[^a-z0-9._-]+"), "-").trim('-', '.')
        require(name.isNotBlank()) { "name '$rawName' sanitizes to nothing" }
        require(scopes.none { it.name == name }) { "scope '$name' already mounted" }
        registry.refusalFor(name)?.let { throw IllegalArgumentException(it) }
        // Chrome hides dot-dirs from the walker, so `.git` can never be the signal here:
        // the CLIENT classifies by build-system markers and tells us. git|project → "git".
        val k = if (kind == "git" || kind == "project") "git" else "assets"
        val store = projectStore(name)
        val db = borg.trikeshed.couch.Couch(name, store, casStore)
        val gateway = CouchAttachmentGateway(store, casStore)
        registry.register(
            ProjectDb(name, "@upload", k, db, store, gateway,
                borg.trikeshed.couch.CouchWireRouter(db, attachmentPrefix = "")),
        )
        manifestFileFor(name)?.parentFile?.mkdirs()
        ledgerAppend(name, k, "@upload", decisionProvider)
        val scope = Scope(name, "@upload", k, "$name/", 0, 0, docs = 0, decisionProvider = decisionProvider)
        scopes = scopes + scope
        if (manualIntake) intakePolicies.set(name, CurationIntake.Mode.Manual)
        scope
    } }

    /** Told of every document an upload lands (never its twins): the intake that reads and curates it. */
    @Volatile var onDocument: ((project: String, id: String, decisionProvider: DecisionProvider?) -> Unit)? = null
    /** User-requested curation is distinct from automatic upload/remount offers. */
    @Volatile var onExplicitDocument: ((selected: borg.trikeshed.lcnc.ProjectDoc, decisionProvider: DecisionProvider?) -> Unit)? = null
    /** Separate from automatic mount/upload intake; selected text requires review. */
    @Volatile var onTextForReview: ((borg.trikeshed.lcnc.ProjectDoc) -> Unit)? = null

    /** One uploaded file into an upload-kind project db; manifest line makes it boot-durable. */
    fun uploadPut(name: String, relPath: String, bytes: ByteArray,
                  decisionProvider: DecisionProvider? = decisionProvider(name, relPath.trim('/')),
                  manualIntake: Boolean = false,
                  admit: ((String, String, DecisionProvider?) -> Unit)? = null): borg.trikeshed.job.ContentId {
        val rel = relPath.trim('/')
        require(rel.isNotBlank() && !rel.split('/').any { it == ".." }) { "bad path '$relPath'" }
        val cid = synchronized(sourceWrites) {
            check(name !in closingSources) { "project is unmounting: $name" }
            require(!manualIntake || intakeMode(name) == CurationIntake.Mode.Manual) { "Project is not configured for manual intake" }
            val pdb = projectDbs?.get(name) ?: throw IllegalArgumentException("no project db '$name'")
            val cid = borg.trikeshed.job.ContentId.of(bytes)
            pdb.gateway.getAttachmentRef(rel)?.takeIf { it.contentId != cid }?.let { prior ->
                retainSource(name, prior)
                casStore.sync() // the old version must be durable before its file changes
            }
            // The upload lands once, under files/<name>/; the CAS names that file in place.
            val landed = filesRoot?.let { fr ->
                runCatching {
                    val f = File(File(fr, name), rel)
                    f.parentFile?.mkdirs()
                    if (!(f.isFile && f.length() == bytes.size.toLong() && borg.trikeshed.job.ContentId.of(f.readBytes()) == cid)) f.writeBytes(bytes)
                    f.absolutePath
                }.getOrNull()
            }
            pdb.gateway.putAttachment(
                borg.trikeshed.util.oroboros.OroborosAttachmentRef(
                    path = rel,
                    contentType = borg.trikeshed.util.io.ContentTypes.forPath(rel),
                    length = bytes.size.toLong(),
                    contentId = cid,
                    agentId = "browser-drop",
                    revision = "upload",
                    sequence = System.currentTimeMillis(),
                ),
                bytes,
                source = landed,
            )
            manifestFileFor(name)?.let { mf ->
                mf.parentFile?.mkdirs()
                mf.appendText("$rel\t${cid.value}\t${bytes.size}" + (decisionProvider?.let { "\t${it.id}" } ?: "") + "\n")
            }
            decisionProvider?.let { documentProviders[name to rel] = it }
            scopes = scopes.map { if (it.name == name) it.copy(paths = it.paths + 1, docs = pdb.docCount) else it }
            // Keep source publication and its synchronous intake admission ordered
            // against removal of the same document.
            if (!manualIntake && !borg.trikeshed.lcnc.ProjectNodes.twin(rel))
                (admit ?: onDocument)?.invoke(name, rel, decisionProvider)
            cid
        }
        return cid
    }

    /** Explicit source-linked collection: atomic source/current-policy checks with manual-only writes. */
    fun importSelectedLink(expected: borg.trikeshed.lcnc.ProjectDoc, target: String, bytes: ByteArray,
                           notes: ByteArray): borg.trikeshed.job.ContentId = synchronized(sourceWrites) {
        check(expected.project !in closingSources) { "Project is unmounting" }
        require(intakeMode(expected.project) == CurationIntake.Mode.Manual) { "Link collection requires a Manual project" }
        val pdb = requireNotNull(projectDbs?.get(expected.project)) { "Mounted project unavailable" }
        val head = pdb.store.head
        require(!head.isDeleted(expected.id) && head.getRev(expected.id) == expected.rev &&
            head.sequenceOf(expected.id) == expected.seq &&
            pdb.gateway.getAttachmentRef(expected.id)?.contentId?.value == expected.cid) { "Selected PDF revision changed" }
        require(target.startsWith("pdf-links/") && target.length <= 256 && !target.split('/').any { it == ".." }) { "Invalid collection target" }
        val cid = borg.trikeshed.job.ContentId.of(bytes)
        require(pdb.gateway.getAttachmentRef(target)?.contentId.let { it == null || it == cid }) { "Collection target collision" }
        val notePath = target + borg.trikeshed.lcnc.ProjectNodes.NOTES_SUFFIX
        val noteCid = borg.trikeshed.job.ContentId.of(notes)
        require(pdb.gateway.getAttachmentRef(notePath)?.contentId.let { it == null || it == noteCid }) { "Collection notes collision" }
        uploadPut(expected.project, notePath, notes, null, manualIntake = true)
        uploadPut(expected.project, target, bytes, null, manualIntake = true)
    }

    /** Told of every document a removal takes out of an upload (never its twins): what was curated from it leaves too. */
    @Volatile var onRemoved: ((project: String, id: String) -> Unit)? = null

    /**
     * Take [path] out of upload-kind db [name]: the document at that id with its twins, or every document under
     * that folder. Each leaves the couch head, the manifest (so boot does not replay it), the landed file and its
     * OCR pages; CAS blobs stay (content-addressed). The removed ids, twins included.
     */
    suspend fun uploadRemove(name: String, path: String): List<String> = mutex.withLock {
        val rel = path.trim('/')
        require(rel.isNotBlank() && !rel.split('/').any { it == ".." }) { "bad path '$path'" }
        val ids = synchronized(sourceWrites) {
            val pdb = projectDbs?.get(name) ?: throw IllegalArgumentException("no project db '$name'")
            require(scopes.firstOrNull { it.name == name }?.path == "@upload") { "'$name' mirrors a directory: remove it at its source" }
            fun taken(id: String) = id == rel || id.startsWith("$rel/") || borg.trikeshed.lcnc.ProjectNodes.twinOf(id) == rel
            val ids = pdb.store.ids().let { s -> (0 until s.a).map { s.b(it) } }.filter { taken(it) && !pdb.store.head.isDeleted(it) }
            for (id in ids) pdb.gateway.getAttachmentRef(id)?.let { retainSource(name, it) }
            casStore.sync()
            for (id in ids) pdb.store.delete(id)
            documentProviders.keys.removeIf { it.first == name && taken(it.second) }
            manifestFileFor(name)?.takeIf { it.isFile }?.let { mf ->
                mf.writeText(mf.readLines().filter { it.isNotBlank() && !taken(it.substringBefore('\t')) }.joinToString("") { it + "\n" })
            }
            filesRoot?.let { fr ->
                val dir = File(fr, name)
                for (id in ids) File(dir, id).delete()
                File(dir, rel).takeIf { it.isDirectory }?.deleteRecursively()
            }
            for (id in ids) ProjectMiner.ocrDir(name, id).takeIf { it.isDirectory }?.deleteRecursively()
            scopes = scopes.map { if (it.name == name) it.copy(paths = maxOf(0, it.paths - ids.size), docs = pdb.docCount) else it }
            // A later replacement cannot overtake removal from derived state.
            for (id in ids) if (!borg.trikeshed.lcnc.ProjectNodes.twin(id)) onRemoved?.invoke(name, id)
            ids
        }
        System.err.println("[OROBOROS] project db $name: removed ${ids.size} docs under $rel")
        ids
    }

    /** Commit chains of the project dbs, by name: a project db's heads survive a restart like the core db's. */
    private val commits = java.util.concurrent.ConcurrentHashMap<String, borg.trikeshed.couch.persistence.CouchCommitStore>()

    private fun projectCouchDir(name: String): File? = ledgerFile?.let { File(it.parentFile, "project-couch/$name") }

    /**
     * A project db's couch store: durable commit-chained heads beside the ledger when the CAS and the
     * filesystem are durable, so documents written into it (design docs, notes) persist; else the
     * volatile projection its manifest rebuilds.
     */
    private fun projectStore(name: String): borg.trikeshed.couch.CouchStore {
        val dir = projectCouchDir(name)
        if (dir == null || casStore.durability != borg.trikeshed.userspace.nio.file.spi.StorageDurability.DURABLE ||
            fileOps.durability != borg.trikeshed.userspace.nio.file.spi.StorageDurability.DURABLE)
            return borg.trikeshed.couch.CouchStoreFactory.casBacked(casStore)
        val chain = borg.trikeshed.couch.persistence.CouchCommitStore(casStore,
            borg.trikeshed.userspace.nio.file.spi.StorageDurability.DURABLE, fileOps, dir.absolutePath)
        commits.put(name, chain)?.close()
        return borg.trikeshed.couch.CouchStoreFactory.durableCasBacked(casStore, chain)
    }

    private fun manifestFileFor(name: String): File? =
        ledgerFile?.let { File(it.parentFile, "project-manifests/$name.tsv") }

    /**
     * Reflink-first clone into `filesRoot/<name>`: APFS clonefile (`cp -c`),
     * btrfs/xfs reflink (`--reflink=auto`), plain copy last. The fs dedupes
     * blocks and the CAS dedupes content — both strategies, cloning is free.
     * Null (no filesRoot / all attempts failed) = mount from the original dir.
     */
    private fun cloneIntoFilesRoot(name: String, src: File): File? {
        val root = filesRoot ?: return null
        val dest = File(root, name)
        if (dest.isDirectory) return dest
        root.mkdirs()
        val attempts = listOf(
            listOf("cp", "-c", "-R", src.absolutePath, dest.absolutePath),
            listOf("cp", "-R", "--reflink=auto", src.absolutePath, dest.absolutePath),
            listOf("cp", "-R", src.absolutePath, dest.absolutePath),
        )
        for (cmd in attempts) {
            val ok = runCatching {
                val p = borg.trikeshed.graal.subvm.GuestEnvironment.curate(ProcessBuilder(cmd).redirectErrorStream(true)).start()
                val future = java.util.concurrent.CompletableFuture.supplyAsync { p.inputStream.readBytes() }
                val finished = p.waitFor(5, java.util.concurrent.TimeUnit.MINUTES)
                if (!finished) {
                    p.destroyForcibly()
                    p.waitFor()
                    return@runCatching false
                }
                future.get(1, java.util.concurrent.TimeUnit.MINUTES)
                p.exitValue() == 0
            }.getOrDefault(false)
            if (ok && dest.isDirectory) return dest
            dest.deleteRecursively()
        }
        return null
    }

    /**
     * Rebuild an upload-kind db from its manifest: blobs come straight out of CAS.
     * PER-LINE tolerant: a torn tail (kill -9 mid-append) or any malformed line is
     * SKIPPED, never allowed to abort the replay — one bad line once zeroed a
     * whole db's remount (whisper.cpp, 2026-08-25).
     */
    private suspend fun remountUpload(name: String, kind: String = "assets", decisionProvider: DecisionProvider? = null): Boolean {
        val mf = manifestFileFor(name) ?: return false
        if (!mf.exists()) return false
        beginUploadInternal(name, kind, decisionProvider) ?: return false
        val pdb = projectDbs?.get(name) ?: return false
        // The commit chain is authoritative, including tombstones. Freeze its identities before
        // replay so an empty/volatile store can still advance through successive manifest versions.
        val restored = pdb.store.ids().view.toSet()
        var docs = 0
        var skipped = 0
        for (line in mf.readLines()) {
            runCatching {
                val parts = line.split('\t')
                if (parts.size < 2) return@runCatching
                parts.getOrNull(3)?.takeIf { it.isNotBlank() }?.let { documentProviders[name to parts[0]] = DecisionProvider.of(it) }
                if (parts[0] in restored) return@runCatching
                // Repeated manifest lines at the same content need no second revision.
                if (pdb.store.get(parts[0])?.fields?.any { it.name == "contentId" && it.value == parts[1] } == true) { docs++; return@runCatching }
                val cid = borg.trikeshed.job.ContentId(parts[1])
                val landed = filesRoot?.let { File(File(it, name), parts[0]) }?.takeIf { it.isFile }
                val bytes = casStore.get(cid)
                    ?: landed?.readBytes()?.takeIf { borg.trikeshed.job.ContentId.of(it) == cid }
                    ?: return@runCatching
                pdb.gateway.putAttachment(
                    borg.trikeshed.util.oroboros.OroborosAttachmentRef(
                        path = parts[0],
                        contentType = borg.trikeshed.util.io.ContentTypes.forPath(parts[0]),
                        length = bytes.size.toLong(),
                        contentId = cid,
                        agentId = "manifest-replay",
                        revision = "upload",
                        sequence = docs.toLong() + 1,
                    ),
                    bytes,
                    source = landed?.absolutePath,
                )
                docs++
            }.onFailure { skipped++ }
        }
        if (skipped > 0) System.err.println("[OROBOROS] project db $name manifest replay: $docs docs, $skipped malformed/missing lines skipped")
        val live = pdb.store.ids().filter { pdb.gateway.getAttachmentRef(it) != null }
        scopes = scopes.map { if (it.name == name) it.copy(paths = live.size, docs = pdb.docCount) else it }
        // A remounted document is offered again: the intake passes what it already curated and reads the rest.
        onDocument?.let { hook -> for (rel in live.view) {
            if (!borg.trikeshed.lcnc.ProjectNodes.twin(rel)) hook(name, rel, this.decisionProvider(name, rel))
        } }
        return true
    }

    /** beginUpload minus the ledger write (replay path). Null when already mounted/refused. */
    private fun beginUploadInternal(name: String, kind: String = "assets", decisionProvider: DecisionProvider? = null): Scope? {
        val registry = projectDbs ?: return null
        if (scopes.any { it.name == name } || registry.refusalFor(name) != null) return null
        val store = projectStore(name)
        val db = borg.trikeshed.couch.Couch(name, store, casStore)
        val gateway = CouchAttachmentGateway(store, casStore)
        registry.register(
            ProjectDb(name, "@upload", kind, db, store, gateway,
                borg.trikeshed.couch.CouchWireRouter(db, attachmentPrefix = "")),
        )
        val scope = Scope(name, "@upload", kind, "$name/", 0, 0, decisionProvider = decisionProvider)
        scopes = scopes + scope
        return scope
    }

    /** Unmount: registry + ledger + manifest + files clone all released. Docs' CAS blobs stay (content-addressed). */
    suspend fun unmount(name: String): Boolean = mutex.withLock {
        check(!unmountRecovery.containsKey(name)) { "Project requires unmount recovery: ${unmountRecovery[name]}" }
        val had = synchronized(sourceWrites) {
            if (scopes.none { it.name == name }) false
            else {
                projectDbs?.get(name)?.let { pdb ->
                    val ids = pdb.store.ids()
                    for (i in 0 until ids.a) {
                        val id = ids.b(i)
                        if (!pdb.store.head.isDeleted(id)) pdb.gateway.getAttachmentRef(id)?.let { retainSource(name, it) }
                    }
                    casStore.sync()
                }
                closingSources.add(name)
                true
            }
        }
        if (!had) return false
        var removedLedgerRow: String? = null
        try {
            // Publish the durable unmount first. If its outcome is uncertain the guard
            // blocks intake and the still-mounted DB remains available for recovery.
            synchronized(sourceWrites) {
                ledgerFile?.let { f -> synchronized(ledgerLock) {
                    try {
                        if (f.exists()) {
                            val rows = f.readLines()
                            val removed = rows.filter { it.substringBefore('\t') == name }
                            check(removed.size <= 1) { "Duplicate project ledger rows" }
                            removedLedgerRow = removed.singleOrNull()
                            val remaining = rows.filter { it.substringBefore('\t') != name }
                            val body = if (remaining.isEmpty()) "" else remaining.joinToString(separator = "\n", postfix = "\n")
                            fileOps.writeAtomically(f.absolutePath, body.encodeToByteArray())
                        }
                    } finally {
                        intakePolicies.retire(name)
                    }
                }
                }
            }
            // Registry reader draining can suspend; no JVM monitor is held across it.
            try {
                projectDbs?.remove(name)
            } catch (failure: Throwable) {
                // The registry removes its DB before draining its reader, so it may
                // already be absent. Preserve all data and refuse blind cleanup/retry.
                unmountRecovery[name] = "Registry removal failed; operator recovery is required"
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    val restoration = runCatching {
                        // Do not restore the row unless a durable recovery marker can
                        // keep it blocked on the next boot, including legacy projects.
                        intakePolicies.markRecovery(name)
                        val row = requireNotNull(removedLedgerRow) { "No prior ledger row was available" }
                        val file = requireNotNull(ledgerFile)
                        synchronized(ledgerLock) {
                            val rows = if (file.exists()) file.readLines() else emptyList()
                            val same = rows.filter { it.substringBefore('\t') == name }
                            require(same.isEmpty() || same == listOf(row)) { "Project ledger changed during recovery" }
                            if (same.isEmpty()) fileOps.writeAtomically(file.absolutePath,
                                (rows + row).joinToString(separator = "\n", postfix = "\n").encodeToByteArray())
                        }
                    }
                    restoration.exceptionOrNull()?.let { failure.addSuppressed(it) }
                    unmountRecovery[name] = if (restoration.isSuccess)
                        "Registry removal failed; ledger restored, operator recovery required"
                    else "Registry removal failed; ledger restoration failed, operator recovery required"
                }
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                throw IllegalStateException(unmountRecovery.getValue(name), failure)
            }
            synchronized(sourceWrites) {
                scopes = scopes.filter { it.name != name }
                documentProviders.keys.removeIf { it.first == name }
                manifestFileFor(name)?.delete()
                commits.remove(name)?.close()
                projectCouchDir(name)?.deleteRecursively()
                filesRoot?.let { File(it, name).deleteRecursively() }
            }
            System.err.println("[OROBOROS] project db unmounted: $name")
            true
        } finally { synchronized(sourceWrites) { closingSources.remove(name) } }
    }

    /** Stop mounted readers before closing their durable commit owners; saved projects remain on disk. */
    suspend fun drain() {
        projectDbs?.drain()
        for ((name, store) in commits.entries.toList()) if (commits.remove(name, store)) store.close()
    }

    /** Append to the mount ledger (name TAB kind TAB path TAB decisionProvider?), deduped by name. */
    private fun ledgerAppend(name: String, kind: String, path: String, decisionProvider: DecisionProvider? = null) {
        val f = ledgerFile ?: return
        synchronized(ledgerLock) {
            f.parentFile?.mkdirs()
            val existing = if (f.exists()) f.readLines() else emptyList()
            if (existing.none { it.substringBefore('\t') == name }) {
                val row = "$name\t$kind\t$path" + (decisionProvider?.let { "\t${it.id}" } ?: "")
                fileOps.writeAtomically(f.absolutePath, (existing + row).joinToString(separator = "\n", postfix = "\n").encodeToByteArray())
            }
        }
    }

    /** Boot replay: dir-backed dbs re-reconcile their source; upload-kind dbs rebuild from their CAS manifest. */
    suspend fun remountLedger(): Int {
        val f = ledgerFile ?: return 0
        if (!f.exists()) return 0
        var ok = 0
        for (line in f.readLines()) {
            val parts = line.split('\t')
            if (parts.size < 3) continue
            val (name, kind, path) = parts
            val decisionProvider = parts.getOrNull(3)?.takeIf { it.isNotBlank() }?.let { DecisionProvider.of(it) }
            if (scopes.any { it.name == name }) continue
            // uploads are path-@upload (older ledgers: kind "upload"): rebuild from manifest+CAS
            if (path == "@upload" || kind == "upload") {
                if (runCatching { remountUpload(name, if (kind == "upload") "assets" else kind, decisionProvider) }.getOrDefault(false)) ok++
                continue
            }
            if (!File(path).isDirectory) continue
            runCatching { mount(path, decisionProvider) }.onSuccess { ok++ }
                .onFailure { System.err.println("[OROBOROS] project db remount failed for $name: ${it.message}") }
        }
        return ok
    }
}

/**
 * PatchWire — the mux/projects wire: full KeyMux/ModelMux access plus project
 * scope mounting, mounted on the kanban listener like the other wires.
 *
 *   GET  /api/mux/models     the discovered provider roster (name/base/model)
 *   GET  /api/mux/keys      FULL roster with key-PRESENCE flags — values never cross
 *   GET  /api/mux/standings  quota-legion standings (reactor roster × ledger, usable-first)
 *   POST /api/mux/chat      {prompt, system?, maxTokens?, temperature?} → provider-neutral
 *                           failover chat THROUGH BrainClient→ModelMux (never around it)
 *   GET  /api/projects      mounted scopes
 *   POST /api/projects      {path} → classify (git|assets) + absorb + index + resonate
 */
class PatchWire(
    private val brain: BrainClient,
    private val scopes: ProjectScopes,
    /** Panel constructions are STORE DOCUMENTS (panels/<name>, CAS-addressed, replicated) — not browser state. */
    private val attachments: CouchAttachmentGateway? = null,
    /** The one writer of LCNC onto the blackboard: a saved panel is published as `lcnc/program/<name>`, cables typed. */
    private val publisher: borg.trikeshed.lcnc.LcncPublisher? = null,
    /** Carries HtxKey (+ mux reactor) so provider calls ride the daemon's reactor. */
    private val muxContext: CoroutineContext = EmptyCoroutineContext,
    /**
     * Mounts run HERE, detached from the request: a multi-GB absorb outlives any
     * HTTP timeout, and a client disconnect can never half-cancel a mount again.
     * Null = legacy inline mount (tests).
     */
    private val mountScope: kotlinx.coroutines.CoroutineScope? = null,
    /** Tika/OCR mining over project dbs; extracts land as `.extract.md` citizens + belief mints. */
    private val miner: ProjectMiner? = null,
    private val catalogProvider: (suspend () -> borg.trikeshed.agent.modelmux.ModelMux)? = null,
    private val sessionSnapshot: File? = null,
    /** The stored set of prompts (Forge genesis, Cut P): read, save, history — each version a CAS citizen. */
    private val prompts: borg.trikeshed.lcnc.PromptStore? = null,
    /** The mounted projects as a document set (Forge genesis, Cut D): the same seam the project legos read. */
    private val corpus: borg.trikeshed.lcnc.ProjectCorpus? = null,
    /** Workspace snapshots (Forge genesis, Cut C): the whole workspace named as one cid, with a lineage. */
    private val snapshots: WorkspaceSnapshotService? = null,
    /**
     * The program ledger (AutoTools notion, Cut 0): `<forgeHome>/programs/ledger.jsonl`.
     * The couch id→rev index behind `panels/<name>` is rebuilt per boot; this is
     * what a restart re-reads to put the published head back where it was.
     */
    private val programs: borg.trikeshed.lcnc.ProgramLedger? = null,
    private val blackboard: borg.trikeshed.graal.ConfixBlackboard? = null,
    private val repository: String? = null,
    private val pointcuts: borg.trikeshed.pointcut.PointcutBlackboardAdapter? = null,
) {
    private suspend fun modelCatalog() = hostedCatalog(catalogProvider?.invoke() ?: brain.modelMux())
    private val breadcrumbContexts = muxContext[borg.trikeshed.agent.modelmux.BreadcrumbElement] ?: borg.trikeshed.agent.modelmux.BreadcrumbElement(
        store = sessionSnapshot?.let { snapshot ->
            borg.trikeshed.agent.modelmux.BreadcrumbFileStore(JvmFileOperations(),
                File(snapshot.absoluteFile.parentFile, "breadcrumbs").path)
        },
    )
    private val muxSessions = MuxSessionService(brain, attachments, mountScope, muxContext + breadcrumbContexts, ::modelCatalog, sessionSnapshot)
    private val breadcrumbReel = if (mountScope != null && blackboard != null && repository != null)
        BreadcrumbReelService(mountScope, muxContext + breadcrumbContexts, blackboard, repository, ::modelCatalog,
            pointcuts = pointcuts ?: borg.trikeshed.pointcut.PointcutBlackboardAdapter(blackboard),
            archive = sessionSnapshot?.let { snapshot ->
                borg.trikeshed.agent.modelmux.BreadcrumbReelStore(
                    borg.trikeshed.agent.modelmux.BreadcrumbFileStore(JvmFileOperations(),
                        File(snapshot.absoluteFile.parentFile, "reels").path),
                    breadcrumbContexts.cas,
                )
            })
    else null

    suspend fun route(
        method: String,
        path: String,
        text: String,
        respond: (suspend (ByteArray) -> Unit)?,
    ): JvmKanbanServer.HttpResponse? {
        val p = path.substringBefore('?')
        breadcrumbReel?.route(method, path, text)?.let { return it }
        if (p == "/v1/models" || p == "/v1/chat/completions" || p.startsWith("/v1/breadcrumbs")) {
            val httpMethod = borg.trikeshed.htx.HtxMethod.entries.firstOrNull { it.name == method }
                ?: return json(mapOf("error" to "method_not_allowed"), 405)
            val body = if (text.startsWith("$method ")) text.substringAfter("\r\n\r\n", text.substringAfter("\n\n", "")) else text
            val response = withContext(muxContext.minusKey(kotlinx.coroutines.Job) + kotlinx.coroutines.currentCoroutineContext()) {
                val mux = modelCatalog()
                borg.trikeshed.agent.modelmux.BreadcrumbModelHost(mux, breadcrumbContexts).handle(borg.trikeshed.htx.parseHtxRequest(
                    "http://localhost$path", method = httpMethod,
                    body = borg.trikeshed.lib.ByteSeries(body.encodeToByteArray()),
                ))
            }
            if (response != null) return JvmKanbanServer.HttpResponse(
                response.status, response.body.toArray().decodeToString(), "application/json; charset=utf-8",
            )
        }
        muxSessions.route(method, path, text)?.let { return it }
        return when {
            method == "GET" && p == "/api/mux/models" -> json(
                mapOf(
                    "models" to brain.endpointSummaries().map {
                        mapOf("name" to it.name, "base" to it.base, "model" to it.model)
                    },
                    "lastAnswered" to brain.lastModel(),
                ),
            )

            method == "GET" && p == "/api/mux/keys" -> json(mapOf("roster" to brain.rosterStatus()))

            // The legion made visible: reactor roster × quota ledger, usable-first.
            // Rides muxContext because the roster is the REACTOR's — no context, no keys.
            method == "GET" && p == "/api/mux/standings" -> {
                val now = kotlinx.datetime.Clock.System.now().toEpochMilliseconds()
                val standings = runCatching { withContext(muxContext) { brain.quotaStandings(now) } }
                    .getOrDefault(emptyList())
                json(mapOf(
                    "atMs" to now,
                    "standings" to standings.map { s ->
                        mapOf(
                            "keyId" to s.keyId, "provider" to s.provider,
                            "limit" to s.limit, "spent" to s.spent, "remaining" to s.remaining,
                            "exhausted" to s.exhausted, "usable" to s.isUsable,
                            "utilization" to s.utilization, "accessCount" to s.accessCount,
                            "windowStartMs" to s.windowStartMs, "windowMs" to s.windowMs,
                        )
                    },
                ))
            }

            // ── keymux endpoint registry: user-declared provider endpoints
            // beside the built-in roster. NAMES AND ADDRESSES ONLY — key
            // values never cross the wire (env var NAMES point at them).
            // Stored in the forge home (keymux/endpoints attachment);
            // consumption by routing stays the model code's own decision.
            method == "GET" && p == "/api/mux/endpoints" -> {
                val att = attachments ?: return json(mapOf("error" to "store not wired"), 503)
                json(mapOf("builtin" to brain.rosterStatus(), "user" to loadEndpointRegistry(att)))
            }
            method == "POST" && p == "/api/mux/endpoints" -> {
                val att = attachments ?: return json(mapOf("error" to "store not wired"), 503)
                val req = parse(text)
                val name = req["name"]?.toString()?.lowercase()?.trim().orEmpty()
                if (!name.matches(Regex("^[a-z0-9][a-z0-9._-]*$"))) return json(mapOf("error" to "bad name"), 400)
                val auth = req["auth"]?.toString() ?: "required"
                if (auth !in setOf("none", "required")) return json(mapOf("error" to "auth must be none or required"), 400)
                val base = req["base"]?.toString()?.trim()?.trimEnd('/').orEmpty()
                val endpointModel = req["model"]?.toString()?.trim().orEmpty()
                val envVar = req["envVar"]?.toString()?.trim().orEmpty()
                if ((!base.startsWith("http://") && !base.startsWith("https://")) || endpointModel.isBlank())
                    return json(mapOf("error" to "base URL and model are required"), 400)
                if (auth == "required" && !envVar.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")))
                    return json(mapOf("error" to "authenticated endpoints require an envVar"), 400)
                val entry = mapOf(
                    "name" to name,
                    "base" to base,
                    "model" to endpointModel,
                    "envVar" to envVar,
                    "auth" to auth,
                    "flags" to ((req["flags"] as? Map<*, *>)?.entries?.associate { it.key.toString() to (it.value == true) } ?: emptyMap()),
                )
                val next = loadEndpointRegistry(att).filter { it["name"] != name } + listOf(entry)
                saveEndpointRegistry(att, next)
                val hosted = auth == "none" && (entry["flags"] as? Map<*, *>)?.get("enabled") != false
                json(mapOf("verdict" to "ok", "count" to next.size, "hosted" to hosted))
            }
            method == "DELETE" && p.startsWith("/api/mux/endpoints/") -> {
                val att = attachments ?: return json(mapOf("error" to "store not wired"), 503)
                val name = p.removePrefix("/api/mux/endpoints/").trimEnd('/')
                val cur = loadEndpointRegistry(att)
                val next = cur.filter { it["name"] != name }
                if (next.size == cur.size) return json(mapOf("error" to "no such endpoint", "name" to name), 404)
                saveEndpointRegistry(att, next)
                json(mapOf("verdict" to "removed", "name" to name))
            }

            method == "POST" && p == "/api/mux/chat" -> {
                if (!brain.hasEndpoints()) return json(mapOf("verdict" to "no-providers", "detail" to "no provider keys in env"), 503)
                val req = parse(text)
                val prompt = req["prompt"]?.toString() ?: return json(mapOf("error" to "prompt required"), 400)
                val system = req["system"]?.toString()
                val options = try {
                    borg.trikeshed.modelmux.BrainChatOptions.parse(req)
                } catch (invalid: IllegalArgumentException) {
                    return json(mapOf("error" to "invalid_chat_options", "detail" to invalid.message), 400)
                }
                // Plan step 5: the caller may carry a conversation identity.
                // With one, the wire sends cid + delta — the prompt rides the
                // rolling frame chain instead of a stateless rebuilt
                // [system, user] pair; receipts stamp the cid so affinity and
                // the commander view can reconcile them.
                val contextId = req["contextId"]?.toString()?.takeIf { it.isNotBlank() }
                val messages = if (contextId != null) {
                    val parent = runCatching { ContentId(contextId) }.getOrNull()
                        ?: return json(mapOf("error" to "bad_contextId", "detail" to "contextId must be a sha256:<hex> ContentId"), 400)
                    val delta = system?.let { "$it\n\n" }.orEmpty() + prompt
                    listOf("system" to parent.value, "user" to delta)
                } else {
                    buildList {
                        if (system != null) add("system" to system)
                        add("user" to prompt)
                    }
                }
                val result = runCatching {
                    withContext(muxContext.minusKey(kotlinx.coroutines.Job) + kotlinx.coroutines.currentCoroutineContext()) {
                        brain.chat(options, messages, contextId)
                    }
                }
                result.fold(
                    onSuccess = {
                        val resp = mutableMapOf<String, Any?>(
                            "verdict" to "ok",
                            "model" to it.second,
                            "content" to it.first,
                        )
                        if (contextId != null) {
                            // the child cid the NEXT call appends to:
                            // cid_child = H(cid_parent ++ answer)
                            val child = Frame.append(
                                Frame(cid = ContentId(contextId), parent = null, turn = ByteArray(0)),
                                it.first.encodeToByteArray(),
                            )
                            resp["contextId"] = child.cid.value
                        }
                        json(resp)
                    },
                    onFailure = {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        if (it is IllegalArgumentException) {
                            json(mapOf("error" to "invalid_chat_options", "detail" to it.message), 400)
                        } else {
                            json(mapOf("verdict" to "mux-error", "detail" to (it.message ?: it.toString())), 502)
                        }
                    },
                )
            }

            // (The /api/panels family — save/load/list/presets for the
            // revived concentric editor at /panels — is defined below. Stored
            // programs are also offered via presets + ModuleContext.
            // programLoader; execution is /api/lcnc/run either way. Mating
            // stays as pure vocabulary logic below — it never needed the
            // page, revived or not.)
            method == "GET" && p == "/api/lcnc/mating-options" -> {
                val query = borg.trikeshed.relaxfactory.CouchHttpSurface.parseQuery(path.substringAfter('?', ""))
                val sourceType = query["sourceType"]
                    ?: return json(mapOf("error" to "sourceType_required"), 400)
                val sourcePort = query["sourcePort"]
                    ?: return json(mapOf("error" to "sourcePort_required"), 400)
                val source = borg.trikeshed.lcnc.LcncNode("source", sourceType)
                val program = borg.trikeshed.lcnc.LcncProgram("options", listOf(source).toSeries(), emptySeriesOf())
                // The mate-menu list: kind-compatible, EVIDENCE-ordered (wire
                // bigrams counted over the offered corpus), q = the popup's
                // text-entry filter lane.
                val corpus = borg.trikeshed.lcnc.LcncPresets.all().map { (n, doc) ->
                    borg.trikeshed.lcnc.LcncProgramConfix.fromJson(n, doc)
                }
                // The surface resolves a RING port's kind (it lives in the node's
                // scope.out child, not in the `scope` contract) and passes it here as
                // `kind`; "*" means the ring declared none and accepts everything.
                // Without it this route was node-blind and answered "no compatible
                // mate" for cables the canvas would happily let you drop.
                val kindParam = query["kind"]?.takeIf { it.isNotBlank() }
                val override = when (kindParam) {
                    null -> null
                    "*" -> borg.trikeshed.lcnc.LcncTypeCheck.PortKind(null, generic = true)
                    else -> borg.trikeshed.lcnc.LcncTypeCheck.PortKind(kindParam, generic = false)
                }
                json(mapOf(
                    "generic" to (override?.generic ?: false),
                    "options" to borg.trikeshed.lcnc.LcncMating
                        .rankedCandidates(program, "source", sourcePort, corpus, query["q"] ?: "", override).map {
                            mapOf("type" to it.type, "inputPort" to it.inputPort, "title" to it.title)
                        },
                ))
            }
            method == "GET" && p == "/api/lcnc/fills" -> {
                val query = borg.trikeshed.relaxfactory.CouchHttpSurface.parseQuery(path.substringAfter('?', ""))
                val type = query["type"] ?: return json(mapOf("error" to "type_required"), 400)
                val corpus = borg.trikeshed.lcnc.LcncPresets.all().map { (n, doc) ->
                    borg.trikeshed.lcnc.LcncProgramConfix.fromJson(n, doc)
                }
                val fills = borg.trikeshed.lcnc.LcncMating.paramFills(type, corpus)
                json(mapOf("type" to type, "fills" to fills.map {
                    mapOf("param" to it.param, "value" to it.value, "count" to it.count)
                }))
            }
            method == "GET" && p == "/api/lcnc/autowire" -> {
                val query = borg.trikeshed.relaxfactory.CouchHttpSurface.parseQuery(path.substringAfter('?', ""))
                val fromType = query["from"] ?: return json(mapOf("error" to "from_required"), 400)
                val toType = query["to"] ?: return json(mapOf("error" to "to_required"), 400)
                val nodes = listOf(
                    borg.trikeshed.lcnc.LcncNode("from", fromType),
                    borg.trikeshed.lcnc.LcncNode("to", toType),
                ).toSeries()
                val program = borg.trikeshed.lcnc.LcncProgram("autowire", nodes, emptySeriesOf())
                val result = borg.trikeshed.lcnc.LcncMating.autoWire(program, "from", "to")
                json(mapOf(
                    "from" to fromType, "to" to toType,
                    "proposed" to result.wire?.let { mapOf(
                        "fromNode" to it.fromNode, "fromPort" to it.fromPort,
                        "toNode" to it.toNode, "toPort" to it.toPort,
                    ) },
                    "candidates" to result.candidates.map { mapOf(
                        "fromPort" to it.fromPort, "toPort" to it.toPort, "kind" to it.kind,
                    ) },
                    "ambiguous" to (result.candidates.size > 1),
                ))
            }
            method == "POST" && p == "/api/lcnc/treeshake" -> {
                val req = parse(text)
                val programData = req["program"] ?: return json(mapOf("error" to "program_required"), 400)
                val program = runCatching {
                    borg.trikeshed.lcnc.LcncProgramConfix.fromJson("treeshake", jsonOf(programData))
                }.getOrElse { return json(mapOf("error" to "bad_program", "detail" to (it.message ?: "")), 400) }
                val result = try {
                    val options = borg.trikeshed.lcnc.LcncTreeShakeOptions.fromMap(req["options"] as? Map<*, *>)
                    borg.trikeshed.lcnc.LcncMating.treeshake(program, options)
                } catch (e: IllegalArgumentException) {
                    return json(mapOf("error" to "bad_selection", "detail" to e.message), 400)
                }
                json(result.toMap())
            }
            method == "GET" && p == "/api/projects" -> json(
                mapOf(
                    "scopes" to scopes.list().map {
                        mapOf("name" to it.name, "path" to it.path, "kind" to it.kind, "prefix" to it.prefix,
                            "paths" to it.paths, "minted" to it.minted, "docs" to it.docs, "decisionProvider" to it.decisionProvider?.id,
                            "intakePolicy" to scopes.intakePolicyStatus(it.name))
                    },
                ),
            )

            // ── stored prompts: the citizen set behind prompt.get ──────────
            // GET lists heads; GET /{name} serves the head's canonical bytes (the
            // same bytes /api/lcnc/content?cid= verifies), ?history=1 its ledger;
            // POST saves a version — text/plain body, or JSON {text, role?, tags?,
            // baseCid?}; a baseCid that is no longer the head is refused (409).
            // ── workspace snapshots (Forge genesis, Cut C) ──────────────────
            // POST takes one {note?} (201: cid, previousCid, atMs, counts); GET lists the
            // lineage newest first; GET /{cid} serves the canonical bytes, cid-verified.
            method == "POST" && p == "/api/snapshots" -> {
                val svc = snapshots ?: return json(mapOf("error" to "snapshots not wired"), 503)
                val note = parse(text)["note"]?.toString().orEmpty()
                val taken = svc.take(note, actor = "snapshots-route")
                json(mapOf("verdict" to "ok", "cid" to taken.cid, "previousCid" to taken.previousCid, "atMs" to taken.atMs, "counts" to taken.counts), 201)
            }
            method == "GET" && p == "/api/snapshots" -> {
                val svc = snapshots ?: return json(mapOf("error" to "snapshots not wired"), 503)
                json(mapOf("snapshots" to svc.list(), "head" to svc.head?.cid))
            }
            method == "GET" && p.startsWith("/api/snapshots/") -> {
                val svc = snapshots ?: return json(mapOf("error" to "snapshots not wired"), 503)
                val cid = p.removePrefix("/api/snapshots/").trimEnd('/')
                val bytes = svc.open(cid) ?: return json(mapOf("error" to "no such snapshot", "cid" to cid), 404)
                JvmKanbanServer.HttpResponse(200, bytes.decodeToString())
            }

            method == "GET" && p == "/api/prompts" -> {
                val store = prompts ?: return json(mapOf("error" to "prompt store not wired"), 503)
                json(mapOf("prompts" to store.list().map { it.toMap() }))
            }
            method == "GET" && p.startsWith("/api/prompts/") -> {
                val store = prompts ?: return json(mapOf("error" to "prompt store not wired"), 503)
                val name = p.removePrefix("/api/prompts/").trimEnd('/')
                if (!borg.trikeshed.lcnc.PromptDocument.isValidName(name)) return json(mapOf("error" to "bad name"), 400)
                if (path.substringAfter('?', "").split('&').contains("history=1")) {
                    return json(mapOf("name" to name, "versions" to store.history(name).map { it.toMap() }))
                }
                val doc = store.get(name) ?: return json(mapOf("error" to "no such prompt", "name" to name), 404)
                JvmKanbanServer.HttpResponse(200, doc.canonicalJson())
            }
            method == "POST" && p.startsWith("/api/prompts/") -> {
                val store = prompts ?: return json(mapOf("error" to "prompt store not wired"), 503)
                val name = p.removePrefix("/api/prompts/").trimEnd('/')
                if (!borg.trikeshed.lcnc.PromptDocument.isValidName(name)) return json(mapOf("error" to "bad name"), 400)
                val body = rawBody(text)
                val headers = text.substringBefore("\r\n\r\n").substringBefore("\n\n")
                val isJson = headers.lines().any { it.lowercase().startsWith("content-type:") && it.lowercase().contains("application/json") }
                var promptText = body
                var role = borg.trikeshed.lcnc.PromptDocument.ROLE_USER
                var tags = emptyList<String>()
                var baseCid: String? = null
                if (isJson) {
                    val m = runCatching { reifyMap(body) }.getOrElse { return json(mapOf("error" to "bad json"), 400) }
                    promptText = m["text"]?.toString() ?: return json(mapOf("error" to "text required"), 400)
                    role = m["role"]?.toString()?.takeIf { it.isNotBlank() } ?: role
                    tags = (m["tags"] as? List<*>)?.map { it.toString() } ?: tags
                    baseCid = m["baseCid"]?.toString()?.takeIf { it.isNotBlank() }
                }
                if (promptText.length > borg.trikeshed.lcnc.PromptDocument.MAX_CHARS)
                    return json(mapOf("error" to "prompt over ${borg.trikeshed.lcnc.PromptDocument.MAX_CHARS} chars"), 413)
                if (role !in borg.trikeshed.lcnc.PromptDocument.ROLES) return json(mapOf("error" to "bad role"), 400)
                val saved = try {
                    store.save(borg.trikeshed.lcnc.PromptDocument(name, promptText, role, tags), actor = "prompts-route", baseCid = baseCid)
                } catch (e: borg.trikeshed.lcnc.PromptStore.StaleBase) {
                    return json(mapOf("verdict" to "refused", "error" to "stale_base", "name" to name, "baseCid" to e.baseCid, "currentCid" to e.currentCid), 409)
                }
                json(mapOf(
                    "verdict" to "ok", "name" to name, "cid" to saved.cid, "previousCid" to saved.previousCid,
                    "variables" to saved.document.variables, "changed" to saved.changed,
                ))
            }

            // ── panel constructions: LCNC graphs as replicated store documents ──
            // (revived: the concentric editor at /panels saves/loads HERE, not
            // localStorage — panels/<name> attachments, CAS-addressed.)
            method == "GET" && p == "/api/panels" -> {
                val att = attachments ?: return json(mapOf("error" to "store not wired"), 503)
                json(mapOf("panels" to att.listAttachments("panels/").map {
                    mapOf("name" to it.path.removePrefix("panels/"), "cid" to it.contentId.value, "bytes" to it.length)
                }))
            }
            // Offered, never installed: the gallery's preset lane. Before the
            // generic name branch — "presets" is a reserved word, not a panel.
            // The document is what runs; the description is what makes it adoptable.
            // Both are server-authored, so the gallery renders plain language rather
            // than inventing its own (or showing a file name and a node count).
            method == "GET" && p == "/api/panels/presets" -> json(mapOf(
                "presets" to borg.trikeshed.lcnc.LcncPresets.all().map { (name, doc) ->
                    val info = borg.trikeshed.lcnc.LcncPresets.info(name)
                    linkedMapOf(
                        "name" to name,
                        "title" to (info?.title ?: name),
                        "does" to info?.does.orEmpty(),
                        "needs" to info?.needs.orEmpty(),
                        "see" to info?.see.orEmpty(),
                        "tweakFirst" to info?.tweakFirst.orEmpty(),
                        "document" to reify(doc),
                    )
                },
            ))
            method == "GET" && p.startsWith("/api/panels/") -> {
                val att = attachments ?: return json(mapOf("error" to "store not wired"), 503)
                val name = p.removePrefix("/api/panels/").trimEnd('/')
                if (!name.matches(Regex("^[a-z0-9][a-z0-9._-]*$"))) return json(mapOf("error" to "bad name"), 400)
                // `?history=1`: the versions the ledger recorded, oldest first, the way a
                // prompt's lineage reads — the durable plane made legible (AutoTools Cut 0).
                if (path.substringAfter('?', "").split('&').contains("history=1")) {
                    val store = programs ?: return json(mapOf("error" to "program ledger not wired"), 503)
                    return json(mapOf("name" to name, "versions" to store.history(name).map { it.toMap() }))
                }
                // `?entry=1`: the BOARD ENTRY itself — document, every cable with the
                // exact type it carries, violations — so the canvas can SHOW what the
                // daemon obeys. Seen is believed.
                if (path.substringAfter('?', "").split('&').contains("entry=1")) {
                    val entry = publisher?.boardEntry(name) ?: return json(mapOf("error" to "not on the board", "name" to name), 404)
                    return JvmKanbanServer.HttpResponse(200, jsonOf(entry))
                }
                // The attachment, else the BOARD's document — a program that exists
                // only as a blackboard entry opens in the canvas like any other.
                val doc = att.getAttachment("panels/" + name)?.second?.decodeToString()
                    ?: publisher?.boardDocumentJson(name)
                    ?: return json(mapOf("error" to "no such panel"), 404)
                JvmKanbanServer.HttpResponse(200, doc)
            }
            method == "POST" && p.startsWith("/api/panels/") -> {
                val att = attachments ?: return json(mapOf("error" to "store not wired"), 503)
                val name = p.removePrefix("/api/panels/").trimEnd('/')
                if (!name.matches(Regex("^[a-z0-9][a-z0-9._-]*$"))) return json(mapOf("error" to "bad name"), 400)
                // A preset owns its name (LcncPublisher's precedence); saving under it
                // would be shadowed after the next boot and obeyed until then.
                if (publisher?.isPreset(name) == true) return json(mapOf("error" to "name_is_a_preset", "name" to name), 409)
                val programJson = rawBody(text)
                val program = runCatching { borg.trikeshed.lcnc.LcncProgramConfix.fromJson(name, programJson) }
                    .getOrElse { return json(mapOf("error" to (it.message ?: "bad program")), 400) }
                val bytes = borg.trikeshed.lcnc.LcncProgramConfix.toJson(program).encodeToByteArray()
                val cid = borg.trikeshed.job.ContentId.of(bytes)
                // Stale-base refusal (Forge genesis, Cut C): the editor names the version it loaded;
                // when the board has moved on nothing is written and the refusal is a receipt. No
                // baseCid keeps the legacy last-writer-wins (curl unchanged).
                val baseCid = borg.trikeshed.relaxfactory.CouchHttpSurface.parseQuery(path.substringAfter('?', ""))["baseCid"]?.takeIf { it.isNotBlank() }
                val currentCid = publisher?.boardProgramCid(name)
                if (baseCid != null && currentCid != null && currentCid != baseCid) {
                    publisher.publishOutcome(name, mapOf("verdict" to "refused", "reason" to "stale_base", "baseCid" to baseCid, "currentCid" to currentCid, "atMs" to System.currentTimeMillis(), "actor" to "panels-editor"))
                    return json(mapOf("verdict" to "refused", "error" to "stale_base", "name" to name, "baseCid" to baseCid, "currentCid" to currentCid), 409)
                }
                att.putAttachment(
                    borg.trikeshed.util.oroboros.OroborosAttachmentRef(
                        path = "panels/$name", contentType = "application/json", length = bytes.size.toLong(),
                        contentId = cid, agentId = "panels-editor", revision = cid.hex.take(12),
                        sequence = System.currentTimeMillis(),
                    ), bytes,
                )
                // THE DURABLE PLANE (AutoTools notion, Cut 0), before the volatile ones:
                // `CouchStoreFactory.casBacked` rebuilds its head projection per boot, so the
                // attachment above dies with the daemon. This one line names the head; the bytes
                // are already CAS citizens (CouchAttachmentGateway.putAttachment put them there).
                // `currentCid` is the value the reply reports as `previousCid`, so the ledger's
                // chain and the editor's chain are the same number by construction. Written
                // first because a publish that throws after it is repaired by the next thaw,
                // where a board entry with no ledger line is exactly the bug being closed.
                programs?.record(name, cid.value, previousCid = currentCid, actor = "panels-editor")
                // ON THE BLACKBOARD, by the one writer: the program with every cable
                // typed against the late-bound vocabulary and its violations beside
                // it, then the vocabulary itself (a panel with formal ports is a new
                // composite) — both as deltas on /blackboard/facts.
                val entry = publisher?.let { pub ->
                    val e = pub.publishProgram(name, program)
                    // A panel with formal ports is a new composite: the vocabulary and
                    // every other program's validity may have moved — refresh the board.
                    pub.publishAll()
                    e
                }
                publisher?.publishOutcome(name, mapOf("verdict" to "ok", "cid" to cid.value, "previousCid" to currentCid, "baseCid" to baseCid, "atMs" to System.currentTimeMillis(), "actor" to "panels-editor"))
                json(mapOf("verdict" to "ok", "cid" to cid.value, "previousCid" to currentCid, "violations" to (entry?.get("violations") ?: emptyList<Any?>())))
            }

            method == "POST" && p.startsWith("/api/projects/") &&
                p.removePrefix("/api/projects/").substringAfter('/', "").startsWith("docs/") && p.endsWith("/retain-source") -> {
                val c = corpus as? JvmProjectCorpus ?: return json(mapOf("error" to "primary corpus not wired"), 503)
                try {
                    val rest = p.removePrefix("/api/projects/")
                    fun segment(value: String) = java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
                    val name = segment(rest.substringBefore('/'))
                    val id = segment(rest.substringAfter('/').removePrefix("docs/").removeSuffix("/retain-source"))
                    val body = borg.trikeshed.parse.reifyStrict(rawBody(text)) as? Map<*, *>
                        ?: return json(mapOf("error" to "source revision required"), 400)
                    require(body["cid"] is String && body["rev"] is String && body["seq"] is Number) { "Complete source revision required" }
                    val revision = borg.trikeshed.narsese.DocumentRevision.fromMap(body + mapOf("project" to name, "id" to id))
                        ?: return json(mapOf("error" to "source revision required"), 400)
                    val selected = borg.trikeshed.lcnc.ProjectDoc(name, id, revision.cid, revision.rev, revision.seq, 0, "text/plain")
                    json(c.retainPrimaryTextReceipt(selected))
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (failure: UnsupportedOperationException) { json(mapOf("error" to failure.message), 503) }
                catch (failure: Exception) { json(mapOf("error" to (failure.message ?: "source retention failed")), 409) }
            }

            // The document surface's reads: a project's document listing (prefix, glob, limit as query
            // params) and one document's text with its identity, plus the miner's .extract.md twin.
            method == "GET" && p.startsWith("/api/projects/") && (p.removePrefix("/api/projects/").substringAfter('/', "") == "docs" || p.removePrefix("/api/projects/").substringAfter('/', "").startsWith("docs/")) -> {
                val c = corpus ?: return json(mapOf("error" to "project corpus not wired"), 503)
                val rest = p.removePrefix("/api/projects/")
                // URI path segments use percent encoding; a literal '+' is not a form-encoded space.
                val name = runCatching { java.net.URLDecoder.decode(rest.substringBefore('/').replace("+", "%2B"), "UTF-8") }
                    .getOrNull() ?: return json(mapOf("error" to "invalid_project"), 400)
                val tail = rest.substringAfter('/', "").removePrefix("docs").removePrefix("/")
                val query = path.substringAfter('?', "").split('&').filter { it.contains('=') }
                    .associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                if (tail.isEmpty()) {
                    val limit = query["limit"]?.toIntOrNull()?.coerceIn(1, 4096) ?: 256
                    val docs = c.docs(name, query["prefix"].orEmpty(), query["glob"].orEmpty(), limit)
                    json(mapOf("project" to name, "docs" to docs.map { it.toMap() }, "count" to docs.size))
                } else {
                    val id = java.net.URLDecoder.decode(tail, "UTF-8")
                    val twin = c.read(name, id + borg.trikeshed.lcnc.ProjectNodes.EXTRACT_SUFFIX, 262_144)
                    // A binary document (a PDF, a scan) reads as its miner's extract twin.
                    val text = c.read(name, id, 262_144) ?: twin
                    if (text == null) {
                        val listed = c.document(name, id)
                        if (listed == null) {
                            val metadata = c.docs(name, id, "", 8).firstOrNull { it.id == id }
                            if (metadata?.contentStatus == "unchecked-metadata")
                                json(mapOf("error" to "source_unavailable_or_changed", "project" to name, "id" to id,
                                    "contentStatus" to metadata.contentStatus), 503)
                            else json(mapOf("error" to "absent", "project" to name, "id" to id), 404)
                        }
                        else json(mapOf("error" to "not_text", "project" to name, "id" to id, "contentType" to listed.contentType, "length" to listed.length, "cid" to listed.cid), 415)
                    } else {
                        val notes = c.read(name, id + borg.trikeshed.lcnc.ProjectNodes.NOTES_SUFFIX, 262_144)
                        val listed = c.document(name, id)
                        fun revision(t: borg.trikeshed.lcnc.ProjectText): Map<String, Any?> =
                            linkedMapOf("project" to t.project, "id" to t.id, "cid" to t.cid, "rev" to t.rev, "seq" to t.seq)
                        json(linkedMapOf<String, Any?>("project" to name, "id" to id, "cid" to text.cid, "rev" to text.rev, "seq" to text.seq,
                            "contentType" to (listed?.contentType ?: "text/plain"), "length" to (listed?.length ?: text.text.length.toLong()), "text" to text.text,
                            "sourceRevision" to listed?.toMap(), "displayTextRevision" to revision(text), "extractionRevision" to twin?.let(::revision),
                            "canRetainSource" to (listed != null && listed.cid == text.cid && listed.rev == text.rev && listed.seq == text.seq &&
                                (c as? JvmProjectCorpus)?.canRetainPrimaryText(listed) == true))
                            .also { m -> twin?.let { m["extract"] = it.text }; notes?.let { m["notes"] = it.text } })
                    }
                }
            }

            // Curation notes beside a document: `PUT /api/projects/<name>/notes/<id>` with the notes as the body.
            method == "PUT" && p.startsWith("/api/projects/") && p.removePrefix("/api/projects/").substringAfter('/', "").startsWith("notes/") -> {
                val m = miner ?: return json(mapOf("error" to "miner not wired"), 503)
                val rest = p.removePrefix("/api/projects/")
                val name = rest.substringBefore('/')
                val id = java.net.URLDecoder.decode(rest.substringAfter("notes/"), "UTF-8")
                val notes = rawBody(text)
                val bytes = notes.encodeToByteArray()
                runCatching { m.putTwin(name, id + borg.trikeshed.lcnc.ProjectNodes.NOTES_SUFFIX, bytes, "curator", "notes") }.fold(
                    onSuccess = { json(mapOf("verdict" to "ok", "project" to name, "id" to id, "cid" to ContentId.of(bytes).value,
                        "conventions" to borg.trikeshed.lcnc.ProjectNodes.conventions(notes))) },
                    onFailure = { json(mapOf("verdict" to "refused", "detail" to (it.message ?: "")), 400) },
                )
            }

            // One document at a time: what it is (`GET …/recognize/<id>`), and reading it in, by hand (`POST …/ingest/<id>`).
            method == "GET" && p.startsWith("/api/projects/") && p.removePrefix("/api/projects/").substringAfter('/', "").startsWith("recognize/") -> {
                val m = miner ?: return json(mapOf("error" to "miner not wired"), 503)
                val rest = p.removePrefix("/api/projects/")
                val id = java.net.URLDecoder.decode(rest.substringAfter("recognize/"), "UTF-8")
                runCatching { m.recognize(rest.substringBefore('/'), id) }.fold({ json(it) }, { json(mapOf("error" to (it.message ?: "")), 400) })
            }
            method == "POST" && p.startsWith("/api/projects/") && p.removePrefix("/api/projects/").substringAfter('/', "").startsWith("ingest/") -> {
                val rest = p.removePrefix("/api/projects/")
                val name = rest.substringBefore('/'); val id = java.net.URLDecoder.decode(rest.substringAfter("ingest/"), "UTF-8")
                // `"decisionProvider":"none"` curates and joins the document with no judgments: the books are scored later, by name.
                val named = runCatching { parse(text)["decisionProvider"]?.toString() }.getOrElse { return json(mapOf("error" to it.message), 400) }
                val unscored = named == "none"
                val provider = if (unscored) null else runCatching { named?.let { DecisionProvider.of(it) }
                    ?: scopes.decisionProvider(name, id) }.getOrElse { return json(mapOf("error" to it.message), 400) }
                if (provider != null || unscored || CurationIntake.explicitText(id)) return runCatching { scopes.admitDocument(name, id, provider) }.fold(
                    { json(mapOf("verdict" to "queued", "project" to name, "id" to id,
                        "decisionProvider" to if (CurationIntake.explicitText(id)) null else provider?.id), 202) },
                    { json(mapOf("error" to it.message), 400) },
                )
                val m = miner ?: return json(mapOf("error" to "miner not wired"), 503)
                val bg = mountScope
                if (bg == null) runCatching { m.ingest(name, id) }.fold({ json(it) }, { json(mapOf("error" to (it.message ?: "")), 400) })
                else {
                    System.err.println("[OROBOROS] ingest begun: $name/$id")
                    bg.launch { runCatching { m.ingest(name, id) }.onSuccess { System.err.println("[OROBOROS] ingested $name/$id: $it") }
                        .onFailure { System.err.println("[OROBOROS] ingest FAILED $name/$id: ${it.message}") } }
                    json(mapOf("verdict" to "ingesting", "project" to name, "id" to id), 202)
                }
            }

            method == "POST" && p.startsWith("/api/projects/") && p.endsWith("/mine") -> {
                val name = p.removePrefix("/api/projects/").removeSuffix("/mine")
                val m = miner ?: return json(mapOf("error" to "miner not wired"), 503)
                val bg = mountScope
                if (bg == null) {
                    runCatching { m.mine(name) }.fold(
                        onSuccess = { json(mapOf("verdict" to "mined", "extracted" to it.extracted, "minted" to it.minted, "skipped" to it.skipped, "failed" to it.failed)) },
                        onFailure = { json(mapOf("verdict" to "refused", "detail" to (it.message ?: "")), 400) },
                    )
                } else {
                    System.err.println("[OROBOROS] mining begun (detached): $name")
                    bg.launch { runCatching { m.mine(name) }.onFailure { System.err.println("[OROBOROS] mine FAILED for $name: ${it.message}") } }
                    json(mapOf("verdict" to "mining", "name" to name), 202)
                }
            }

            method == "GET" && p.startsWith("/api/projects/") && p.endsWith("/mine") -> {
                val name = p.removePrefix("/api/projects/").removeSuffix("/mine")
                val prog = miner?.progress(name) ?: return json(mapOf("error" to "no mining run for '$name'"), 404)
                json(mapOf("total" to prog.total, "extracted" to prog.extracted, "minted" to prog.minted,
                    "skipped" to prog.skipped, "failed" to prog.failed, "done" to prog.done, "note" to prog.note))
            }

            method == "DELETE" && p.startsWith("/api/projects/") -> {
                val name = p.removePrefix("/api/projects/")
                if (scopes.unmount(name)) json(mapOf("verdict" to "unmounted", "name" to name))
                else json(mapOf("error" to "no such scope", "name" to name), 404)
            }

            method == "POST" && p == "/api/projects" -> {
                val req = parse(text)
                val mountPath = req["path"]?.toString() ?: return json(mapOf("error" to "path required"), 400)
                val provider = runCatching { req["decisionProvider"]?.let { DecisionProvider.of(it.toString()) } }
                    .getOrElse { return json(mapOf("error" to it.message), 400) }
                val dir = java.io.File(mountPath.removePrefix("file://"))
                if (!dir.isDirectory) return json(mapOf("verdict" to "refused", "detail" to "not a directory: $mountPath"), 400)
                val bg = mountScope
                if (bg == null) {
                    // inline (test) path
                    runCatching { scopes.mount(mountPath, provider) }.fold(
                        onSuccess = {
                            json(mapOf("verdict" to "ok", "name" to it.name, "kind" to it.kind,
                                "prefix" to it.prefix, "paths" to it.paths, "minted" to it.minted, "docs" to it.docs,
                                "decisionProvider" to it.decisionProvider?.id))
                        },
                        onFailure = { json(mapOf("verdict" to "refused", "detail" to (it.message ?: "")), 400) },
                    )
                } else {
                    // detached: 202 now, poll GET /api/projects (or the graal map's dbs) for landing
                    System.err.println("[OROBOROS] project db mount begun (detached): $mountPath")
                    bg.launch {
                        runCatching { scopes.mount(mountPath, provider) }.fold(
                            onSuccess = { System.err.println("[OROBOROS] project db mounted: ${it.kind} ${it.name} (${it.paths} paths, ${it.docs} docs)") },
                            onFailure = { System.err.println("[OROBOROS] project db mount REFUSED for $mountPath: ${it.message}") },
                        )
                    }
                    json(mapOf("verdict" to "mounting", "path" to mountPath, "decisionProvider" to provider?.id), 202)
                }
            }

            else -> null
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun loadEndpointRegistry(att: CouchAttachmentGateway): List<Map<String, Any?>> =
        att.getAttachment("keymux/endpoints")?.let { (_, bytes) ->
            runCatching {
                (reify(bytes) as? List<*>)?.mapNotNull { it as? Map<String, Any?> }
            }.getOrNull()
        } ?: emptyList()

    /** Dynamic registry hosts are credential-free; authenticated destinations come from the operator catalog. */
    private fun hostedCatalog(base: borg.trikeshed.agent.modelmux.ModelMux): borg.trikeshed.agent.modelmux.ModelMux {
        val entries = attachments?.let(::loadEndpointRegistry).orEmpty().filter {
            it["auth"] == "none" && (it["flags"] as? Map<*, *>)?.get("enabled") != false
        }
        if (entries.isEmpty()) return base
        return base.withModels(borg.trikeshed.agent.keymux.KeyMux {}) {
            for (entry in entries) {
                val name = entry["name"] as? String ?: continue
                val id = entry["model"] as? String ?: continue
                val url = entry["base"] as? String ?: continue
                if (name.isBlank() || id.isBlank() || url.isBlank()) continue
                borg.trikeshed.userspace.nio.channels.spi.EgressAllowlist.allowUrl(url)
                model("host/$name/$id", setOf("chat", "tools"), baseUrl = url,
                    provider = "host:$name", wireModel = id, auth = borg.trikeshed.agent.keymux.LlmAuth.NONE)
            }
        }
    }

    private fun saveEndpointRegistry(att: CouchAttachmentGateway, entries: List<Map<String, Any?>>) {
        val bytes = jsonOf(entries).encodeToByteArray()
        val cid = ContentId.of(bytes)
        att.putAttachment(
            borg.trikeshed.util.oroboros.OroborosAttachmentRef(
                path = "keymux/endpoints", contentType = "application/json", length = bytes.size.toLong(),
                contentId = cid, agentId = "keymux-dlg", revision = cid.hex.take(12),
                sequence = System.currentTimeMillis(),
            ),
            bytes,
        )
    }

    private fun json(value: Any?, status: Int = 200): JvmKanbanServer.HttpResponse =
        JvmKanbanServer.HttpResponse(status, jsonOf(value))

    private fun rawBody(text: String): String = when {
        "\r\n\r\n" in text -> text.substringAfter("\r\n\r\n")
        "\n\n" in text -> text.substringAfter("\n\n")
        else -> text
    }

    @Suppress("UNCHECKED_CAST")
    private fun parse(text: String): Map<String, Any?> {
        val body = rawBody(text)
        if (body.isBlank()) return emptyMap()
        return runCatching { reify(body) as? Map<String, Any?> }.getOrNull() ?: emptyMap()
    }
}
