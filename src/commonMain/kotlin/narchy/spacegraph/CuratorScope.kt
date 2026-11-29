package narchy.spacegraph

import borg.trikeshed.collections.DoubleColumn
import borg.trikeshed.collections.IntColumn
import borg.trikeshed.collections.SegmentIndex
import borg.trikeshed.landscape.LandscapeMomentum
import borg.trikeshed.landscape.LandscapeNavigation
import borg.trikeshed.lib.*
import narchy.spacegraph.graphics.spi.*
import kotlin.math.*

/**
 * The curator scope as a law library in perspective. Each project is a shelf unit with its ladder, the
 * units stepping back in depth; each book stands on its shelf as a book, and stays one at any zoom until the operator
 * opens it. Opened, it is a circle packed with its sections (each a circle of its statements) and the documents it
 * cites, those filed in its `<book>.<x>/` folder, so a document's references stand inside it rather than beside it;
 * the shared SUMO concept pool is its own unit, opened a circle of class circles holding concept stars sized by how
 * much of the text rests on them. A section opens its book toward the camera to be read: the sections fan out as
 * pages carrying what curation read, and the book closes back onto its shelf.
 * The wood of the shelves never hides a book: the books stand flush with the front of their bay and the wood is painted
 * before everything else (see [Bay]).
 *
 * Relations are told by where the circles stand before they are drawn. [layout] takes the top circles off their
 * shelves and places them by the relations between them ([Layout], [DistanceMapping]); the relations that count are
 * the kinds switched on in the tally row (cites, conflicts, shared, reads). A relation is drawn as a straight line
 * between two circles. The lines drawn are the layout's own links between the top circles, under them, and the
 * relations of the circle in hand, over them: each from the circle in hand to the circle that carries its other end.
 * A closed book carries everything in it and an opened one hands the end to the circle drawn for it, so opening a
 * circle refines the lines that reach it and closing it gathers them; a part of the circle in hand, taken in hand,
 * refines the near end.
 *
 * Inside an opened circle, level of detail is one rule: a circle splits into its children once they are as large on
 * screen as the median book's sections are at the snap zoom [snapPercent]; circles under a pixel are carried by their
 * container.
 *
 * Platform adapters feed [drain] with `/api/lcnc/trail` values, [shelve] with each project's documents
 * and [read] with `/api/curation/section` values for [wanted]; they route input to [pan]/[wheel]/[pick]/
 * [select]/[turn]/[back] and draw [frame]'s plan. The camera follows a run only while it is producing and the
 * operator has not touched the camera since that production began; a finished run never pulls it.
 */
class CuratorScope(var viewport: Viewport = Viewport(1, 1)) {
    /** True while the operator has pinned the camera; follow resumes only on [follow]. */
    var pinned = false
    /** The run being followed; -1 follows whichever run moved last. */
    var followRun = -1
    var selected = -1
    var hovered = -1
    /** Snap depth on the [zoomPercent] scale: inside an opened circle, a circle splits once its children are as large on screen as the median book's sections are at this zoom. */
    var snapPercent = 50.0
    /** The current zoom on the detail scale (log of [LandscapeNavigation.minZoom]..[LandscapeNavigation.detailZoom], 0..100). */
    val zoomPercent: Double get() = percentOf(zoom)
    val snap: Double get() = zoomOf(snapPercent)

    // ── node table (ordinals match the daemon's ring) ──
    private val keys = ArrayList<String>()
    private val types = ArrayList<String>()
    private val parents = IntColumn()
    private val born = DoubleColumn(); private val lastBegin = DoubleColumn(); private val lastEnd = DoubleColumn()
    private val activeSince = DoubleColumn(); private val spent = DoubleColumn(); private val runs = IntColumn()
    private val lastKind = IntColumn(); private val lastNote = ArrayList<String?>()
    /** [FORCES] ordinal of the current note; parsed at intake, never in the frame loop. */
    private val forces = IntColumn()
    private var laidOut = 0
    private var fitted = false
    private var runNames: List<String> = emptyList()

    // ── recent events (local time) ──
    private val cap = 1 shl 16
    private val evT = DoubleArray(cap); private val evKind = IntArray(cap); private val evRun = IntArray(cap)
    private val evNode = IntArray(cap); private val evNote = arrayOfNulls<String>(cap)
    private var evHead = 0L
    /** Newest-first slots of the bounded ring. Sequence numbers stay Long; slot arithmetic is Int. */
    private fun history(): Series<Int> {
        val head = evHead.toInt()
        return min(evHead, cap.toLong()).toInt() j { (head - 1 - it) and (cap - 1) }
    }

    // ── relations: statement → concept by role or force, section → section by citation or conflict, statement → the statement another book stated first ──
    private val linkFrom = IntColumn(); private val linkTo = IntColumn(); private val linkLabel = ArrayList<String>()
    /** Per relation: its kind ([CITES], [CONFLICT], [SHARED], [READS]); parsed at intake, never in the frame loop. */
    private val linkKind = IntColumn()
    /** Relations by kind, counted as they arrive. */
    private val related = IntArray(4)
    /** Per node, how many relations touch it: a concept's degree is how much of the text rests on it. */
    private val degree = IntColumn()
    /** Sections on either side of a conflict. */
    private val conflicted = HashSet<Int>()
    /** Between two top circles (book or pool, low ordinal first): counts by [CITES], [CONFLICT], [SHARED], [READS]. */
    private val bundles = HashMap<Long, IntArray>()
    /** Statement text → the statement that first stated it; a second book stating it shares it. */
    private val statedIn = HashMap<String, Int>()

    var cursor = 0L; private set
    /** The ring epoch [cursor] and node ordinals belong to; 0 until the first drain. */
    var epoch = 0L; private set
    var dropped = 0L; private set
    var lastDrained = 0; private set
    private var lastRun = -1
    /** Local time of the latest event, and of the first event of the production burst it belongs to. */
    private var lastEventAt = -1e18
    private var burstFrom = -1e18

    // ── camera: (cx, cy) on the z = 0 plane, [zoom] its pixels per world unit ──
    private var cx = 0.0; private var cy = 0.0; private var cz = 0.0; private var zoom = 1.0
    private var touched = -1e18
    private var now = 0.0

    val nodes: Int get() = keys.size

    /** Folds one `/api/lcnc/trail` drain in, stamping server times onto the local clock [localNow]. */
    fun drain(value: Map<*, *>, localNow: Double) {
        now = localNow
        if (value["reset"] == true) clear((value["epoch"] as? Number)?.toLong() != epoch)
        epoch = (value["epoch"] as? Number)?.toLong() ?: epoch
        val offset = localNow - num(value["now"])
        val from = num(value["nodesFrom"]).toInt()
        val nk = value["nodeKeys"] as? List<*> ?: emptyList<Any>()
        val nt = value["nodeTypes"] as? List<*> ?: emptyList<Any>()
        val np = value["nodeParents"] as? List<*> ?: emptyList<Any>()
        for (i in nk.indices) if (from + i == keys.size) {
            keys.add(nk[i].toString()); types.add(nt[i].toString()); parents.add(num(np[i]).toInt())
            keyIndex[keys[keys.size - 1]] = keys.size - 1
            born.add(localNow); lastBegin.add(-1e18); lastEnd.add(-1e18); activeSince.add(-1.0); spent.add(0.0)
            runs.add(0); lastKind.add(-1); lastNote.add(null); forces.add(-1); degree.add(0)
            val at = keys.size - 1
            if (types[at] != "book.statement" && types[at] != "program") names.put(nameKey(name(at), at), at.toLong())
        }
        (value["runs"] as? List<*>)?.let { r ->
            val names = r.map { it.toString() }
            if (names != runNames) panelValue = null
            runNames = names
        }
        val t = value["t"] as? List<*> ?: emptyList<Any>()
        val kind = value["kind"] as? List<*> ?: emptyList<Any>()
        val run = value["run"] as? List<*> ?: emptyList<Any>()
        val node = value["node"] as? List<*> ?: emptyList<Any>()
        val note = value["note"] as? List<*> ?: emptyList<Any>()
        val links = linkFrom.n
        for (i in t.indices) {
            val at = num(t[i]) + offset; val k = num(kind[i]).toInt(); val r = num(run[i]).toInt(); val n = num(node[i]).toInt()
            val s = evHead.toInt() and (cap - 1)
            evT[s] = at; evKind[s] = k; evRun[s] = r; evNode[s] = n; evNote[s] = note[i]?.toString(); evHead++
            lastRun = r
            if (at - lastEventAt > LIVE_MS) burstFrom = at
            if (at > lastEventAt) lastEventAt = at
            if (n !in 0 until keys.size) continue
            if (k == LINK) {
                val note0 = note[i]?.toString() ?: continue
                val to = note0.substringBefore('|').toIntOrNull()?.takeIf { it in 0 until keys.size } ?: continue
                val label = note0.substringAfter('|')
                degree[n] = degree[n] + 1; degree[to] = degree[to] + 1
                if (lastBegin[to] < at) lastBegin[to] = at
                if (label.startsWith("conflict")) { conflicted.add(n); conflicted.add(to) }
                relate(n, to, label, when { label.startsWith("conflict") -> CONFLICT; label == "cites" -> CITES; else -> READS })
                continue
            }
            lastKind[n] = k
            note[i]?.let { text ->
                if (lastNote[n] == null && types[n] == "book.statement") {
                    val first = statedIn.getOrPut(text.toString()) { n }
                    if (top(first) != top(n)) relate(n, first, BUNDLE_NAMES[SHARED], SHARED)
                }
                lastNote[n] = text.toString()
                forces[n] = FORCES.indexOf(text.toString().split(" · ").getOrNull(1))
            }
            when (k) {
                BEGIN -> { lastBegin[n] = at; activeSince[n] = at }
                END -> { lastEnd[n] = at; if (activeSince[n] >= 0) spent[n] = spent[n] + (at - activeSince[n]); activeSince[n] = -1.0; runs[n] = runs[n] + 1 }
                FAIL -> { lastEnd[n] = at; activeSince[n] = -1.0 }
                else -> lastBegin[n] = at
            }
            // A reading lights the circles holding it, so a deep production shows up at every level of detail.
            var p = holder(n); var guard = 0
            while (p >= 0 && guard++ < 64) { if (lastBegin[p] < at) lastBegin[p] = at; p = holder(p) }
        }
        cursor = (value["head"] as? Number)?.toLong() ?: cursor
        dropped += (value["dropped"] as? Number)?.toLong() ?: 0L
        lastDrained = t.size
        if (t.isNotEmpty() || nk.isNotEmpty()) { panelValue = null; count() }
        if (keys.size != laidOut) layOut() else if (linkFrom.n != links && layout != Layout.SHELF) arrange()
    }

    /** Records a relation of [kind] from [n] to [to], and counts it between their books (or the pool) when those differ. */
    private fun relate(n: Int, to: Int, label: String, kind: Int) {
        linkFrom.add(n); linkTo.add(to); linkLabel.add(label); linkKind.add(kind); related[kind]++
        val a = top(n); val b = top(to)
        if (a != b) bundle(a, b)[kind]++
    }

    /** Statements by force (must, must-not, may, presumed), then statements, concepts, sections: counted per drain, not per frame. */
    private val tally = IntArray(7)
    /** Categories masked out of the scope, one bit per tally ([FORCES] ordinals, [CONCEPTS], [SECTIONS], [KINDS] + a relation's kind). */
    var hidden = 0
    private val toggles = ArrayList<Join<Int, Rect>>()

    /** Flips the category whose tally is under ([sx], [sy]), or closes the book being read at its close box; false when neither is there. */
    fun toggle(sx: Double, sy: Double): Boolean {
        closer?.let { if (it.contains(Vec3(sx, sy))) { selected = -1; close(); return true } }
        for (t in toggles) if (t.b.contains(Vec3(sx, sy))) {
            hidden = hidden xor (1 shl t.a)
            // The kinds switched on are the edges of the layout.
            if (t.a >= KINDS) arrange()
            return true
        }
        return false
    }
    private var closer: Rect? = null

    /** Whether node [i]'s category is shown. */
    fun visible(i: Int): Boolean = hidden == 0 || when (types[i]) {
        "book.statement" -> forces[i].let { it < 0 || hidden and (1 shl it) == 0 }
        "concept" -> hidden and (1 shl CONCEPTS) == 0
        "book.section" -> hidden and (1 shl SECTIONS) == 0
        else -> true
    }
    private fun count() {
        tally.fill(0)
        for (i in keys.indices) when (types[i]) {
            "book.statement" -> { tally[4]++; forces[i].let { if (it >= 0) tally[it]++ } }
            "concept" -> tally[5]++
            "book.section" -> tally[6]++
        }
    }

    /** Forgets every node and event: the daemon's ring restarted ([renewed]: a new epoch), so ordinals mean new
     *  nodes. Only a new epoch re-frames the library; a replay under the same epoch keeps the camera. */
    private fun clear(renewed: Boolean) {
        panelValue = null
        trailHead = -1L
        keys.clear(); keyIndex.clear(); types.clear(); lastNote.clear(); linkLabel.clear(); conflicted.clear(); bundles.clear(); statedIn.clear()
        names = SegmentIndex(); aimed = IntArray(0); up = IntArray(0)
        // The library stands empty until the next layout: no circle of the old ring is drawn, carried over or picked.
        units.clear(); tops = IntArray(0); disc = IntArray(0); topOf = IntArray(0); mapping = null; opened.clear()
        related.fill(0); lineN.clear(); lineAt = IntArray(0); linesAt = 0
        readings.clear(); asked.clear(); pageLines.clear()
        for (c in listOf(born, lastBegin, lastEnd, activeSince, spent)) c.reset()
        for (c in listOf(parents, runs, lastKind, forces, degree, linkFrom, linkTo, linkKind, lineTo)) c.reset()

        evHead = 0; cursor = 0; laidOut = 0; if (renewed) fitted = false; lastRun = -1; lastEventAt = -1e18; burstFrom = -1e18; selected = -1; hovered = -1; runNames = emptyList()
        open = -1; closing = -1; page = 0
    }

    /** The top circle a node sits in: its book, or the concept pool; the node itself when it has no parent. */
    private fun top(i: Int): Int {
        var n = i; var guard = 0
        while (guard++ < 64 && parents[n] >= 0 && types[parents[n]] != "program") n = parents[n]
        return if (parents[n] >= 0 && isPool(parents[n])) parents[n] else n
    }

    // ── the finding aids: a name index, the ordered contents, a triple-pattern query, and goto ──
    /** Every named node (book, section, class, concept) keyed by [nameKey]: name order, then ring order. */
    private var names = SegmentIndex()
    /** The circles [aim] eases the camera onto: the one [goto] named, or every top circle after a change of [layout]. Empty: the book being read, else the production. */
    private var aimed = IntArray(0)

    private fun name(i: Int): String = if (isBook(i)) bookName(i).substringAfterLast('/') else keys[i].substringAfterLast('/')

    /** The circle holding [i]: its ring parent, or for a book filed in another book's folder, that book. */
    private fun holder(i: Int) = if (i < up.size) up[i] else parents[i]

    /** Up to [limit] named nodes whose name starts with [prefix] (case folded), in name order. */
    fun find(prefix: String, limit: Int = 60): List<Map<String, Any?>> {
        val q = prefix.trim().lowercase(); if (q.isEmpty()) return emptyList()
        val lo = nameKey(q, 0) and ORDINAL.inv(); val hi = lo or ((1L shl ((NAME_CHARS - min(q.length, NAME_CHARS)) * 6 + ORDINAL_BITS)) - 1)
        val out = ArrayList<Map<String, Any?>>()
        for (at in names.range(lo, hi, limit * 8)) {
            val i = at.toInt(); if (i !in keys.indices || !name(i).lowercase().startsWith(q)) continue
            out.add(entry(i)); if (out.size == limit) break
        }
        return out
    }

    /** A node as a row of the finding aids: ordinal, name, kind, where it stands, and how much rests on it. */
    private fun entry(i: Int): Map<String, Any?> = mapOf("node" to i, "name" to name(i), "type" to types[i],
        "in" to holder(i).takeIf { it >= 0 && types[it] != "program" }?.let(::name), "count" to if (types[i] == "concept") degree[i] else kidCount(i),
        "note" to lastNote[i])

    /**
     * The ordered contents under [i] (-1: the library): books by shelf then the concept pool; a book's
     * sections in reading order; a class's concepts; a section's statements. Each row is an [entry].
     */
    fun contents(i: Int = -1): List<Map<String, Any?>> {
        if (i < 0) return units.flatMap { u -> u.discs.map(::entry) }
        if (i !in keys.indices || laidOut == 0 || i + 1 >= kidStart.size) return emptyList()
        return (kidStart[i] until kidStart[i + 1]).map { entry(kidList[it]) }
    }

    /**
     * Statements matching every pattern of [query], in reading order. Patterns are `?s <p> <o>` joined by
     * ` . `: `<p>` is `subject`, a force (`must`, `must-not`, `may`, `presumed`), `force:action` (action
     * contains), or `?p` for any; `<o>` is a concept name prefix, the name prefix of the SUMO class the concept
     * is filed under (its parent, `concepts/<class>`), or `?o` for any. Each pattern marks a bitset over
     * statements; the answer is their intersection, read in ordinal order.
     */
    fun query(query: String, limit: Int = 200): List<Map<String, Any?>> {
        val patterns = query.split(" . ").map { it.trim() }.filter { it.isNotEmpty() }.map { it.split(Regex("\\s+")) }.filter { it.size == 3 }
        if (patterns.isEmpty()) return emptyList()
        var hit: BooleanArray? = null
        for ((_, p, o) in patterns) {
            val mark = BooleanArray(keys.size)
            val force = p.substringBefore(':'); val action = p.substringAfter(':', "")
            val prefix = o.lowercase()
            for (l in 0 until linkFrom.n) {
                val s = linkFrom[l]; val c = linkTo[l]
                if (types[s] != "book.statement" || types[c] != "concept") continue
                val label = linkLabel[l]
                val pOk = when {
                    p.startsWith("?") -> true
                    p == "subject" -> label == "subject"
                    else -> label.substringBefore(' ') == force && (action.isEmpty() || label.substringAfter(' ').contains(action))
                }
                if (pOk && (o.startsWith("?") || name(c).lowercase().startsWith(prefix)
                        || parents[c] >= 0 && name(parents[c]).lowercase().startsWith(prefix))) mark[s] = true
            }
            hit = hit?.also { h -> for (k in h.indices) h[k] = h[k] && mark[k] } ?: mark
        }
        val out = ArrayList<Map<String, Any?>>()
        hit!!.forEachIndexed { k, on -> if (on && out.size < limit) out.add(entry(k)) }
        return out
    }

    /** Takes the camera to [i]: a statement or section opens its book to be read at that page; anything else is framed, the books (or the pool) around it opened. */
    fun goto(i: Int) {
        if (i !in keys.indices) return
        pinned = true; touched = now
        when (types[i]) {
            "book.statement" -> { select(parents[i]); selected = i }
            "book.section" -> select(i)
            else -> {
                close()
                for (n in chain(i)) if (isBook(n) || isPool(n)) opened.add(n)
                selected = i; aimed = _a[i]; aim = true
            }
        }
    }

    /** The node whose ring key is [key] (`book.curate/<book>/<section>`, `concepts/<class>/<lemma>`), or -1. */
    fun nodeOf(key: String): Int = keyIndex[key] ?: -1

    /** Ring key → node, filled as nodes arrive. */
    private val keyIndex = HashMap<String, Int>()
    private fun bundle(a: Int, b: Int): IntArray = bundles.getOrPut(min(a, b).toLong() shl 32 or max(a, b).toLong()) { IntArray(4) }
    private fun isBook(i: Int) = types[i] == "scope" && parents[i] >= 0 && keys[parents[i]] == "book.curate"
    private fun isPool(i: Int) = types[i] == "program" && keys[i] == "concepts"

    // ── shelving: project → its documents (the books on its unit) ──
    private val shelfOf = HashMap<String, String>()

    /** Shelves [docs] (book names; design documents are not books) on [project]'s unit; a change re-lays
     *  the library, and re-frames it while the operator has not yet taken the camera. */
    fun shelve(project: String, docs: List<String>) {
        var moved = false
        for (d in docs) if (!d.startsWith("_design/") && shelfOf.put(d, project) != project) moved = true
        if (moved) { laidOut = -1; if (touched < 0) fitted = false }
    }

    /** The deontic force a statement carries, read from its note: must / must-not / may / presumed. */
    private fun force(i: Int): String? = FORCES.getOrNull(forces[i])
    private fun forceColor(f: String?) = when (f) {
        "must" -> Rgba(236, 110, 80); "must-not" -> Rgba(230, 70, 120); "may" -> Rgba(110, 200, 140)
        "presumed" -> Rgba(150, 160, 180); else -> Rgba(206, 214, 226)
    }

    // ── layout: circles packed bottom-up, then the top circles placed: stood on their units' shelves, or by the relations between them ──
    /** Where the top circles stand; a change moves them to their new places, and the camera to frame them. */
    var layout = Layout.SHELF
        set(value) {
            if (field == value) return
            field = value
            close(); arrange(); aimed = tops; aim = true
        }
    /** Per node: its container circle ([TOP] for a book or the pool, [UNPLACED] outside the library). */
    private var disc = IntArray(0)
    /** Per node: the top circle around it (itself for a top circle); -1 outside the library. */
    private var topOf = IntArray(0)
    /** Per node: the circle holding it ([holder]): its ring parent, or the book whose folder (`<book>.<x>/`) files it. */
    private var up = IntArray(0)
    /** Per node: its center, relative to its container's (absolute for a top circle), and its radius. */
    private var ox = DoubleArray(0); private var oy = DoubleArray(0); private var oz = DoubleArray(0); private var rad = DoubleArray(0)
    private var kidStart = IntArray(1); private var kidList = IntArray(0)
    /** One shelving bay per project, and one for the concept pool. */
    private val units = ArrayList<Bay>()
    /** The top circles in shelf order, and the place the layout gives each ([arrange]); [ox], [oy] and [oz] step there ([place]). */
    private var tops = IntArray(0)
    private var tx = DoubleArray(0); private var ty = DoubleArray(0); private var tz = DoubleArray(0)
    /** Off the shelf: the top circles (each its index in [tops]) placed by the relations between them, and per edge its relations by kind. */
    private var mapping: DistanceMapping? = null
    private var edges: Series<IntArray> = emptySeriesOf()
    /** True while top circles are on their way to their places; the force layout's temperature. */
    private var moving = false
    private var temp = 0.0
    /** The median book's radius and its sections' mean radius: the reference the snap depth speaks of. */
    private var refR = 100.0
    private var refKid = 10.0
    /** Per node: the mean radius of the circles packed in it. */
    private var meanKid = DoubleArray(0)
    private var maxConcept = 1

    private fun kidCount(i: Int) = kidStart[i + 1] - kidStart[i]

    private fun layOut() {
        panelValue = null
        val n = keys.size
        // A book filed in another book's folder (`<book>.<x>/…`) is a document that book cites: it stands inside it.
        val bookAt = HashMap<String, Int>()
        for (i in 0 until n) if (isBook(i)) bookAt[bookName(i)] = i
        up = IntArray(n) { parents[it] }
        for ((name, i) in bookAt) bookAt[name.substringBeforeLast('/', "").substringBeforeLast('.')]?.let { up[i] = it }
        kidStart = IntArray(n + 1)
        for (i in 0 until n) { val p = up[i]; if (p >= 0) kidStart[p + 1]++ }
        for (i in 0 until n) kidStart[i + 1] += kidStart[i]
        kidList = IntArray(kidStart[n]); val fill = kidStart.copyOf()
        for (i in 0 until n) { val p = up[i]; if (p >= 0) kidList[fill[p]++] = i }
        // Where the top circles stood: they go to their new places from there.
        val was = disc; val wx = ox; val wy = oy; val wz = oz
        disc = IntArray(n) { UNPLACED }; meanKid = DoubleArray(n); ox = DoubleArray(n); oy = DoubleArray(n); oz = DoubleArray(n); rad = DoubleArray(n)
        /** Packs [members] (radii already in [rad]) inside [container], centers relative to it. */
        fun pack(container: Int, members: IntArray) {
            val r = DoubleArray(members.size) { rad[members[it]] + PAD }
            val x = DoubleArray(members.size); val y = DoubleArray(members.size)
            val rim = CirclePacking.pack(r, x, y)
            for ((j, m) in members.withIndex()) { ox[m] = x[j]; oy[m] = y[j]; disc[m] = container }
            rad[container] = max(STAR * 1.5, rim + PAD)
            meanKid[container] = if (members.isEmpty()) 0.0 else members.sumOf { rad[it] } / members.size
        }
        fun kids(i: Int) = IntArray(kidCount(i)) { kidList[kidStart[i] + it] }
        val roots = ArrayList<Int>()
        maxConcept = 1
        // Deepest first: a cited document is packed before the book that cites it, and packs into it beside its sections.
        for (i in (0 until n).filter(::isBook).sortedByDescending { b -> bookName(b).count { it == '/' } }) {
            val sections = kids(i).filter { types[it] == "book.section" }.toIntArray()
            for (s in sections) {
                val st = kids(s)
                for (k in st) rad[k] = STAR * sqrt(1.0 + degree[k])
                pack(s, st)
            }
            pack(i, sections + kids(i).filter(::isBook).toIntArray())
            if (up[i] == parents[i]) roots.add(i)
        }
        for (i in 0 until n) if (isPool(i)) {
            val classes = kids(i).filter { types[it] == "scope" }.toIntArray()
            for (c in classes) {
                val atoms = kids(c)
                for (a in atoms) { rad[a] = STAR * sqrt(1.0 + degree[a]); maxConcept = max(maxConcept, degree[a]) }
                pack(c, atoms)
            }
            pack(i, classes); roots.add(i)
        }
        for (t in roots) disc[t] = TOP
        topOf = IntArray(n) { var t = it; while (disc[t] >= 0) t = disc[t]; if (disc[t] == TOP) t else -1 }
        roots.filter(::isBook).sortedBy { rad[it] }.let { m -> if (m.isNotEmpty()) { refR = rad[m[m.size / 2]]; refKid = meanKid[m[m.size / 2]] } }
        // Units: one per project (books not yet shelved share one), the concept pool last.
        val byUnit = LinkedHashMap<String, MutableList<Int>>()
        for (t in roots.filter(::isBook).sortedBy { shelfOf[bookName(it)] ?: "\uFFFF" })
            byUnit.getOrPut(shelfOf[bookName(t)] ?: "unshelved") { ArrayList() }.add(t)
        roots.filter(::isPool).forEach { byUnit.getOrPut("concepts") { ArrayList() }.add(it) }
        units.clear()
        for ((name, discs) in byUnit) units.add(Bay(name, discs.toIntArray()))
        tops = IntArray(roots.size).also { var s = 0; for (u in units) for (b in u.discs) it[s++] = b }
        val stood = BooleanArray(tops.size) { val t = tops[it]; t < was.size && was[t] == TOP }
        for ((s, t) in tops.withIndex()) if (stood[s]) { ox[t] = wx[t]; oy[t] = wy[t]; oz[t] = wz[t] }
        arrange()
        // A circle that stood nowhere yet appears at its place; the force layout takes it in from the origin.
        if (layout != Layout.FORCE) for ((s, t) in tops.withIndex()) if (!stood[s]) { ox[t] = tx[s]; oy[t] = ty[s]; oz[t] = tz[s] }
        laidOut = keys.size
        if (!fitted && tops.isNotEmpty()) { fitted = true; place(1.0); fitAll() }
    }

    /**
     * The place of every top circle: on its bay's shelf, or off the shelves in the plane z = 0 where the relations
     * switched on put it ([DistanceMapping]). Two top circles share an edge when a relation of a kind switched on
     * runs between them, as heavy as the logs of its kinds' counts.
     */
    private fun arrange() {
        if (tx.size != tops.size) { tx = DoubleArray(tops.size); ty = DoubleArray(tops.size); tz = DoubleArray(tops.size) }
        val maxR = tops.maxOfOrNull { rad[it] } ?: 100.0
        var left = 0.0; var s = 0
        for ((k, u) in units.withIndex()) {
            for (p in u.stand({ rad[u.discs[it]] }, left, -k * maxR * 2.2)) { tx[s] = p.x; ty[s] = p.y; tz[s] = p.z; s++ }
            left = u.x1 + maxR * .6
        }
        mapping = null; edges = emptySeriesOf(); moving = true
        if (layout == Layout.SHELF) return
        val slot = IntArray(disc.size) { -1 }
        for ((j, t) in tops.withIndex()) slot[t] = j
        val pairs = HashMap<Long, IntArray>()
        for ((pair, n) in bundles) {
            val a = topOf[(pair ushr 32).toInt()]; val b = topOf[(pair and 0xffffffffL).toInt()]
            if (a < 0 || b < 0 || a == b) continue
            val sum = pairs.getOrPut(min(slot[a], slot[b]).toLong() shl 32 or max(slot[a], slot[b]).toLong()) { IntArray(4) }
            for (k in 0 until 4) if (hidden and (1 shl (KINDS + k)) == 0) sum[k] += n[k]
        }
        // In pair order, so the same relations give the same places.
        val on = pairs.keys.filter { pair -> pairs[pair]!!.any { it > 0 } }.sorted()
        edges = on.map { pairs[it]!! }.toSeries()
        val m = DistanceMapping(DoubleArray(tops.size) { rad[tops[it]] }, IntArray(on.size) { (on[it] ushr 32).toInt() },
            IntArray(on.size) { (on[it] and 0xffffffffL).toInt() }, DoubleArray(on.size) { e -> edges[e].sumOf { ln(1.0 + it) } }, refR * CLEAR)
        val aspect = viewport.width / max(1.0, viewport.height - HUD)
        when (layout) {
            Layout.TREE -> m.tree(aspect)
            Layout.RADIAL -> m.radial(aspect)
            else -> { for ((j, t) in tops.withIndex()) { m.x[j] = ox[t]; m.y[j] = oy[t] }; temp = max(temp, WARM) }
        }
        for (j in tops.indices) { tx[j] = m.x[j]; ty[j] = m.y[j]; tz[j] = 0.0 }
        mapping = m
    }

    /** Each top circle a step ([q] = 1: all the way) to its place. The force layout moves them in its own way: a step of its model while it is warm. */
    private fun place(q: Double) {
        val m = mapping
        if (layout == Layout.FORCE && m != null) {
            if (temp >= COLD) { m.step(temp); temp *= COOLING }
            for ((s, t) in tops.withIndex()) { ox[t] = m.x[s]; oy[t] = m.y[s]; oz[t] += (tz[s] - oz[t]) * q }
            moving = temp >= SETTLED
            return
        }
        var far = false
        for ((s, t) in tops.withIndex()) {
            ox[t] += (tx[s] - ox[t]) * q; oy[t] += (ty[s] - oy[t]) * q; oz[t] += (tz[s] - oz[t]) * q
            if (abs(tx[s] - ox[t]) + abs(ty[s] - oy[t]) + abs(tz[s] - oz[t]) > refR * 1e-3) far = true
        }
        moving = far
    }

    private fun bookName(i: Int) = keys[i].removePrefix("book.curate/")

    /** A node's world center (a book lifts toward the camera while open), or null outside the library. */
    private fun center(i: Int): Vec3? {
        val c = disc[i]
        if (c == UNPLACED) return null
        if (c == TOP) return Vec3(ox[i], oy[i], oz[i] + rad[i] * OPEN_LIFT * openness(i))
        val p = center(c) ?: return null
        return Vec3(p.x + ox[i], p.y + oy[i], p.z)
    }

    private fun fitAll() {
        if (units.isEmpty()) return
        val b = frameOf(units.flatMap { it.discs.toList() }); cx = b[0]; cy = b[1]; zoom = b[2]; cz = b[3]
    }

    /** Center, zoom and focal plane that frame [ids] (and the open book's pages when it is among them):
     *  [cx, cy, zoom, cz], the plane at the region's nearest depth. */
    private fun frameOf(ids: List<Int>): DoubleArray {
        var x0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var y1 = -Double.MAX_VALUE; var near = -Double.MAX_VALUE
        fun cover(c: Vec3, r: Double) { x0 = min(x0, c.x - r); x1 = max(x1, c.x + r); y0 = min(y0, c.y - r); y1 = max(y1, c.y + r); near = max(near, c.z) }
        for (i in ids) { val c = center(i) ?: continue; cover(c, rad[i]); if (i == open) for (q in pageQuads(i)) for (p in q.b) cover(p, 0.0) }
        if (x0 > x1) return doubleArrayOf(cx, cy, zoom, cz)
        val w = x1 - x0 + PAD * 8; val h = y1 - y0 + PAD * 8
        val z = min(viewport.width / w, max(1.0, viewport.height - HUD) / h)
        return doubleArrayOf((x0 + x1) / 2, (y0 + y1) / 2, z.coerceIn(LandscapeNavigation.minZoom, DEEPEST), near)
    }

    // ── opening: a book or the pool into its circles, where it stands; a book to be read, lifted toward the camera, its sections fanned out as pages ──
    /** The books and the concept pool the operator opened into their circles, in the order opened. A closed one stands whole at any zoom. */
    private val opened = LinkedHashSet<Int>()
    /** The book being read, the one closing (animating back onto its shelf), and the section on the right-hand page. */
    var open = -1; private set
    private var closing = -1
    var page = 0; private set
    private var openedAt = -1e18; private var closedAt = -1e18
    private var leaves = IntArray(0)
    /** While true the camera eases once onto [aimed], the book being read, or the production (after [follow]); it stops on
     *  arrival or at operator input. */
    private var aim = false

    private fun openness(i: Int): Double {
        val t = when (i) { open -> (now - openedAt) / OPEN_MS; closing -> 1 - (now - closedAt) / OPEN_MS; else -> return 0.0 }
        val u = t.coerceIn(0.0, 1.0); return 1 - (1 - u).pow(3)
    }

    /** A book or the pool that the operator has not opened. */
    private fun shut(i: Int) = (isBook(i) || isPool(i)) && i !in opened

    /** The outermost shut book (or the shut pool) around [i], which stands for [i] while it is whole; [i] itself when all of them are opened. */
    private fun whole(i: Int): Int = chain(i).lastOrNull(::shut) ?: i

    /** Selects [i]: a book or the pool opens into its circles where it stands, or opened closes; a section opens its book to be read at that page; anything else is only selected. */
    fun select(i: Int) {
        selected = i
        if (i !in keys.indices) return
        if (isBook(i) || isPool(i)) {
            close()
            if (!opened.remove(i)) opened.add(i)
            return
        }
        val book = if (types[i] == "book.section" && parents[i] >= 0 && isBook(parents[i])) parents[i] else return
        if (book != open) {
            if (open >= 0) { closing = open; closedAt = now }
            open = book; openedAt = now
            leaves = IntArray(kidCount(book)) { kidList[kidStart[book] + it] }.filter { types[it] == "book.section" }.toIntArray()
        }
        page = leaves.indexOf(i).coerceAtLeast(0)
        aim = true
    }

    /** Closes the book being read, else the circle opened last. */
    fun back() { if (open >= 0) close() else opened.lastOrNull()?.let(opened::remove) }

    /** Closes the book being read back onto its shelf. */
    fun close() { if (open < 0) return; closing = open; closedAt = now; open = -1; aim = false }

    /** Turns [spreads] two-page spreads forward (negative: back). */
    fun turn(spreads: Int) { if (open >= 0 && leaves.isNotEmpty()) page = (page + 2 * spreads).coerceIn(0, leaves.size - 1) }

    // ── what curation read, per section key: the `/api/curation/section` value as page lines ──
    private class PageLine(val text: String, val color: Rgba, val size: Double, val mono: Boolean)
    private val readings = HashMap<String, List<PageLine>>()
    private val asked = HashSet<String>()
    private val pageLines = HashMap<Int, List<PageLine>>()

    /** Section keys the open spread (and the next spread either way) needs read; each is asked once. */
    fun wanted(): List<String> {
        if (open < 0) return emptyList()
        return (page - 3..page + 2).mapNotNull { leaves.getOrNull(it)?.let { s -> keys[s] } }.filter { asked.add(it) }
    }

    /** Folds a `/api/curation/section` value for section [key] into its page. */
    fun read(key: String, v: Map<*, *>) {
        fun list(x: Any?) = x as? List<*> ?: emptyList<Any?>()
        fun map(x: Any?) = x as? Map<*, *> ?: emptyMap<Any?, Any?>()
        val out = ArrayList<PageLine>()
        if (v.containsKey("error")) { out.add(PageLine(v["error"].toString(), Rgba(140, 60, 60), 1.0, false)); readings[key] = out; return }
        out.add(PageLine("${v["heading"]}", INK, 1.5, false))
        out.add(PageLine("section ${num(v["ordinal"]).toInt()} of ${num(v["of"]).toInt()} · ${v["book"]}", FADED, .8, false))
        val classes = list(v["classes"]).joinToString("  ") { "${map(it)["class"]} ${num(map(it)["n"]).toInt()}" }
        if (classes.isNotEmpty()) out.add(PageLine(classes, CLASS_INK, .8, true))
        for (s0 in list(v["sentences"])) {
            val s = map(s0)
            out.add(PageLine(s["text"].toString(), INK, 1.0, false))
            val concepts = list(s["concepts"]).joinToString("  ") { c -> map(c).let { "${it["lemma"]}‹${it["class"] ?: "?"}›" } }
            if (concepts.isNotEmpty()) out.add(PageLine(concepts, CLASS_INK, .8, true))
            for (st0 in list(s["statements"])) {
                val st = map(st0)
                out.add(PageLine(listOfNotNull(st["bearer"], st["force"]?.toString()?.uppercase(), st["action"], st["object"], st["condition"]).joinToString(" · "),
                    dim(forceColor(st["force"]?.toString())).let { Rgba(it.red - 20, it.green - 20, it.blue - 20) }, .85, true))
            }
        }
        readings[key] = out
    }

    /** The lines a page shows: what curation read, or until it arrives the statements the trail carried. */
    private fun lines(s: Int): List<PageLine> = readings[keys[s]] ?: pageLines.getOrPut(s) {
        listOf(PageLine(keys[s].substringAfterLast('/'), INK, 1.5, false), PageLine("reading…", FADED, .8, false)) +
            IntArray(kidCount(s)) { kidList[kidStart[s] + it] }.map { k -> PageLine(lastNote[k] ?: "", dim(forceColor(force(k))), .85, true) }
    }

    /** The open (or closing) book's page quads, back to front: (section, world corners). */
    private fun pageQuads(b: Int): List<Join<Int, List<Vec3>>> {
        val o = openness(b); if (o <= 0 || leaves.isEmpty() || b != open) return emptyList()
        val c = center(b) ?: return emptyList()
        val w = rad[b] * o; val h = rad[b] * 1.35 * o
        val pivot = Vec3(c.x, c.y - h / 2, c.z + rad[b] * .02)
        val out = ArrayList<Join<Int, List<Vec3>>>()
        fun leaf(s: Int, d: Int, right: Boolean) {
            val a = min(FAN_MAX, d * FAN_STEP) * PI / 180 * o
            val sign = if (right) 1.0 else -1.0
            val z = pivot.z - d * rad[b] * .004
            out.add(s j listOf(0.0 to 0.0, 1.0 to 0.0, 1.0 to 1.0, 0.0 to 1.0).map { (u, v) ->
                val x = sign * u * w; val y = v * h
                Vec3(pivot.x + x * cos(a) + sign * y * sin(a), pivot.y - sign * x * sin(a) + y * cos(a), z)
            })
        }
        for (d in FAN downTo 1) { leaves.getOrNull(page + d)?.let { leaf(it, d, true) }; leaves.getOrNull(page - 1 - d)?.let { leaf(it, d, false) } }
        leaves.getOrNull(page - 1)?.let { leaf(it, 0, false) }
        leaves.getOrNull(page)?.let { leaf(it, 0, true) }
        return out
    }

    // ── camera: a perspective eye over the focal plane z = [cz] whose [zoom] is its pixels per world unit there;
    //    the spatial surfaces' own navigation — LandscapeNavigation's wheel step and zoom clamps,
    //    LandscapeMomentum's flick and wheel glide. Operator input takes the camera for [hold] ms. ──
    val momentum = LandscapeMomentum()

    /** Pixels per world unit at unit distance: the lens of [GraphCamera]'s field of view on this viewport. */
    private fun focal() = viewport.height / (2 * tan(GraphCamera().fieldOfView * PI / 360))

    private fun percentOf(z: Double) = 100 * ln(z / LandscapeNavigation.minZoom) / ln(LandscapeNavigation.detailZoom / LandscapeNavigation.minZoom)
    private fun zoomOf(p: Double) = LandscapeNavigation.minZoom * (LandscapeNavigation.detailZoom / LandscapeNavigation.minZoom).pow(p / 100)

    private fun camera(z: Double = zoom): GraphCamera {
        val d = focal() / z
        return GraphCamera(center = Vec3(cx, cy, cz), zoom = 1.0, mode = CameraMode.PERSPECTIVE,
            position = Vec3(cx, cy + d * TILT, cz + d), near = d * .02, far = d * 4 + cz + libraryDepth())
    }
    private fun libraryDepth() = units.maxOfOrNull { -it.z + it.d } ?: 0.0

    /** Moves the focal plane to depth [z] without moving the eye, so the view is unchanged and zoom then
     *  steps relative to what lies at that depth (a lifted page, a far bay). */
    private fun refocus(z: Double) {
        val d = focal() / zoom; val ez = cz + d; val d1 = ez - z
        if (!(d1 > focal() / DEEPEST) || !(d1 < focal() / LandscapeNavigation.minZoom)) return
        cy += (d - d1) * TILT; cz = z; zoom = focal() / d1
    }

    fun pan(dx: Double, dy: Double) { cx -= dx / zoom; cy += dy / zoom; touched = now; aim = false }

    /** Zooms by [factor] at screen ([sx], [sy]) within LandscapeNavigation's clamps; returns (before, after). */
    fun zoom(factor: Double, sx: Double, sy: Double): DoubleArray {
        val before = zoom
        val target = (zoom * factor).coerceIn(LandscapeNavigation.minZoom, DEEPEST)
        val p = Vec3(sx, sy)
        val a = camera().unproject(p, viewport, cz); val b = camera(target).unproject(p, viewport, cz)
        if (a != null && b != null) { cx += a.x - b.x; cy += a.y - b.y }
        zoom = target; touched = now; aim = false
        return doubleArrayOf(before, zoom)
    }

    fun press(sx: Double, sy: Double, t: Double) { now = t; momentum.press(sx, sy, t); touched = now }
    fun drag(dx: Double, dy: Double, sx: Double, sy: Double, t: Double) { now = t; pan(dx, dy); momentum.drag(sx, sy, t) }
    fun release(t: Double) { now = t; momentum.release(t); touched = now }
    /** A wheel event: [deltaY] in [deltaMode] units, stepped by LandscapeNavigation and left to glide. */
    fun wheel(deltaY: Double, deltaMode: Int, sx: Double, sy: Double, t: Double) {
        now = t
        if (!momentum.live) pick(sx, sy).takeIf { it >= 0 }?.let(::center)?.let { refocus(it.z) }
        val f = LandscapeNavigation.wheelFactor(LandscapeMomentum.wheelPixels(deltaY, deltaMode, viewport.height.toDouble()))
        val (before, after) = zoom(f, sx, sy).let { it[0] to it[1] }
        momentum.wheel(sx, sy, f, before, after, DEEPEST, t)
    }

    /** Applies one glide step; the hold restarts while the glide moves. */
    private fun glide() {
        if (!momentum.live) return
        val g = momentum.frame(now) ?: return
        if (g.dx != 0.0 || g.dy != 0.0) pan(g.dx, g.dy)
        if (g.factor != 1.0) { val r = zoom(g.factor, g.ax, g.ay); momentum.landed(g, r[0], r[1], DEEPEST) }
    }
    /** Returns the camera to the production, closing any open book: it eases there once and keeps following while it produces. */
    fun follow() { pinned = false; touched = -1e18; close(); aim = true }
    fun pin() { pinned = true; touched = now }
    /** True while the followed production is live and the operator has not taken the camera since it began. */
    fun following(): Boolean = !pinned && open < 0 && now - lastEventAt < LIVE_MS && touched < burstFrom

    // ── what the last frame drew, for picking: circles (screen center, radius) and pages (screen quads) ──
    private var drawnId = IntArray(4096); private var drawnX = DoubleArray(4096); private var drawnY = DoubleArray(4096); private var drawnR = DoubleArray(4096)
    private var drawn = 0
    /** Per node: one more than its place among the circles drawn, 0 when it was not drawn. Node ordinals already index the ring; a relation finds the circles that carry its ends without a per-frame hash table. */
    private var shown = IntArray(0)
    /** What the circles drawn come to, in order: when it changes, the lines of the circle in hand are counted again. */
    private var shownSum = 0
    private val drawnPages = ArrayList<Join<Int, Rect>>()
    private fun mark(i: Int, p: Vec3, r: Double) {
        if (drawn == drawnId.size) { drawnId = drawnId.copyOf(drawn * 2); drawnX = drawnX.copyOf(drawn * 2); drawnY = drawnY.copyOf(drawn * 2); drawnR = drawnR.copyOf(drawn * 2) }
        drawnId[drawn] = i; drawnX[drawn] = p.x; drawnY[drawn] = p.y; drawnR[drawn] = r; drawn++
        shown[i] = drawn; shownSum = shownSum * 31 + i
    }

    /** The node under screen point ([sx], [sy]): a page of the open book, else the smallest circle drawn there, or -1. */
    fun pick(sx: Double, sy: Double): Int {
        for (q in drawnPages.asReversed()) if (q.b.contains(Vec3(sx, sy))) return q.a
        var best = -1; var bestR = Double.MAX_VALUE
        for (k in 0 until drawn) {
            val r = max(drawnR[k], 4.0)
            if (hypot(drawnX[k] - sx, drawnY[k] - sy) <= r && drawnR[k] < bestR) { best = drawnId[k]; bestR = drawnR[k] }
        }
        return best
    }

    /** The run the camera follows: the pinned [followRun], else the last run that moved. */
    private fun followed() = if (followRun >= 0) followRun else lastRun

    private var trailHead = -1L
    private var trailRun = -1
    private var trailSize = 0
    private var trailNodes: Series<Int> = emptySeriesOf()

    /** The production's recent path, oldest first. Intake/run changes invalidate it, not animation frames. */
    fun trail(n: Int): Series<Int> {
        require(n >= 0)
        val run = followed()
        if (trailHead != evHead || trailRun != run || n > trailSize) {
            val out = ArrayList<Int>()
            val limit = max(n, max(TRAIL, FOLLOW))
            for (s in history().view) {
                if (out.size >= limit) break
                if (evRun[s] == run && (evKind[s] == END || evKind[s] == BEGIN || evKind[s] == RING) && evNode[s] >= 0 &&
                    (out.isEmpty() || out.last() != evNode[s])) out.add(evNode[s])
            }
            trailNodes = out.toSeries()
            trailHead = evHead; trailRun = run; trailSize = limit
        }
        val size = min(n, trailNodes.size)
        val nodes = trailNodes
        return size j { nodes[size - 1 - it] }
    }

    /** Ancestors of [i] up to its top circle, [i] first. */
    private fun chain(i: Int): List<Int> {
        val out = ArrayList<Int>(4); var n = i
        while (n >= 0 && disc[n] != UNPLACED) { out.add(n); if (disc[n] == TOP) break; n = disc[n] }
        return out
    }

    // ── relations as lines: from the circle in hand to the circle that carries the other end, counted per kind ──
    /** The circle that carries [i] in this frame: itself when it is drawn, else the nearest circle around it that is, else its top circle; -1 outside the library. */
    private fun carrier(i: Int): Int {
        var n = i
        while (shown[n] == 0 && disc[n] >= 0) n = disc[n]
        return if (disc[n] == UNPLACED) -1 else n
    }

    /** Whether [i] is [h] or stands inside it. */
    private fun holds(h: Int, i: Int): Boolean {
        var n = i
        while (n >= 0) { if (n == h) return true; n = disc[n] }
        return false
    }

    /** The lines of the circle in hand: the circle that carries the far end of each and, per line, its relations by kind and then the last of them. */
    private val lineTo = IntColumn(); private val lineN = ArrayList<IntArray>()
    /** Per node: one more than its line among [lineTo], 0 where no line ends. */
    private var lineAt = IntArray(0)
    /** What the lines stand counted for: the circle in hand, the relations and their mask, the circles drawn. */
    private var linesAt = 0

    /**
     * Counts every relation with one end in [hand] into the line from [hand] to the circle that carries its other end,
     * unless the lines stand counted for [hand] and for what is drawn. A relation with both ends in [hand] is no line.
     */
    private fun gather(hand: Int) {
        val at = ((hand * 31 + linkFrom.n) * 31 + hidden) * 31 + shownSum
        if (at == linesAt) return
        linesAt = at
        for (j in 0 until lineTo.n) lineAt[lineTo[j]] = 0
        lineTo.reset(); lineN.clear()
        if (lineAt.size < disc.size) lineAt = IntArray(disc.size)
        val top = topOf[hand]
        for (l in 0 until linkFrom.n) {
            val k = linkKind[l]
            if (hidden and (1 shl (KINDS + k)) != 0) continue
            val from = linkFrom[l]; val to = linkTo[l]
            val near = topOf[from] == top && (hand == top || holds(hand, from))
            if (near == (topOf[to] == top && (hand == top || holds(hand, to)))) continue
            if (!visible(from) || !visible(to)) continue
            val far = carrier(if (near) to else from)
            if (far < 0) continue
            if (lineAt[far] == 0) { lineTo.add(far); lineN.add(IntArray(5)); lineAt[far] = lineTo.n }
            val n = lineN[lineAt[far] - 1]
            n[k]++; n[4] = l
        }
    }

    /** Advances the camera to [localNow] and plans the frame. */
    fun frame(localNow: Double): FramePlan {
        // A queued animation frame can predate a drain; event age must not run backwards.
        now = max(now, localNow)
        glide()
        if (closing >= 0 && openness(closing) <= 0) closing = -1
        if (moving || layout == Layout.FORCE && temp >= COLD) place(1 - exp(-EASE))
        if (!aim) aimed = IntArray(0)
        if (units.isNotEmpty() && (aim || following())) {
            // The production is followed where it shows: inside an opened book at its sections, and for a book not opened at the bay it stands in.
            val focus = if (open >= 0) listOf(open) else if (aimed.isNotEmpty()) aimed.toList() else trail(FOLLOW).view.map { if (types[it] == "book.statement") parents[it] else it }.filter { disc.getOrElse(it) { UNPLACED } != UNPLACED }
                .flatMap { n -> whole(n).let { w -> units.firstOrNull { u -> shut(w) && w in u.discs }?.discs?.toList() ?: listOf(w) } }
                .ifEmpty { if (aim) units.flatMap { it.discs.toList() } else emptyList() }
            if (focus.isNotEmpty()) {
                val b = frameOf(focus)
                val k = 1 - exp(-(EASE))
                cx += (b[0] - cx) * k; cy += (b[1] - cy) * k; zoom *= (b[2] / zoom).pow(k); cz += (b[3] - cz) * k
                if (aim && !moving && abs(ln(b[2] / zoom)) < .01 && hypot(b[0] - cx, b[1] - cy) * zoom < 1 && abs(b[3] - cz) * zoom < 1 && (open < 0 || openness(open) >= 1)) aim = false
            } else aim = false
        }
        val cam = camera(); val eye = cam.position; val f = focal()
        val vp = viewport.bounds
        val items = ArrayList<Join<Double, DrawItem>>()
        /** The shelves' wood: painted before everything else of the scene (see [Bay]). */
        val timber = ArrayList<Join<Double, DrawItem>>()
        /** The layout's own links: under every circle. */
        val under = ArrayList<DrawItem>()
        val over = ArrayList<DrawItem>()
        val labels = ArrayList<DrawItem>()
        if (shown.size < nodes) shown = IntArray(nodes)
        else for (k in 0 until drawn) shown[drawnId[k]] = 0
        drawn = 0; shownSum = 0; drawnPages.clear()
        /** Inside an opened circle, children show once they would be as large on screen as the median book's sections are at the snap zoom. */
        val split = max(MIN_SPLIT_PX, refKid * snap)
        /** Screen cells a circle's label already covers: a circle is labelled whenever its label lands on free cells. */
        val cols = (vp.width / CELL).toInt() + 1; val rows = (vp.height / CELL).toInt() + 1
        val taken = BooleanArray(cols * rows)
        fun claim(b: Rect): Boolean {
            val c0 = (b.x / CELL).toInt(); val c1 = (b.right / CELL).toInt(); val r0 = (b.y / CELL).toInt(); val r1 = (b.bottom / CELL).toInt()
            if (c1 < 0 || r1 < 0 || c0 >= cols || r0 >= rows) return false
            for (y in max(0, r0)..min(rows - 1, r1)) for (x in max(0, c0)..min(cols - 1, c1)) if (taken[y * cols + x]) return false
            for (y in max(0, r0)..min(rows - 1, r1)) for (x in max(0, c0)..min(cols - 1, c1)) taken[y * cols + x] = true
            return true
        }
        /** A label beside circle ([p], [r]) when it is legible and its box is free; [force] labels regardless. */
        fun beside(id: String, text: String, p: Vec3, r: Double, color: Rgba, size: Double, force: Boolean = false, mono: Boolean = false) {
            if (r >= INSIDE_R) {
                // A circle this large holds its text: wrapped inside it, sized to it.
                val s = (r / 7).coerceIn(size, 28.0); val w = r * 1.5
                val per = max(8, (w / (s * (if (mono) .6 else .52))).toInt())
                val rows = ArrayList<String>(); val row = StringBuilder()
                for (word in text.split(' ')) {
                    if (row.isNotEmpty() && row.length + 1 + word.length > per) { rows.add(row.toString()); row.clear() }
                    if (row.isNotEmpty()) row.append(' ')
                    row.append(word)
                }
                if (row.isNotEmpty()) rows.add(row.toString())
                var y = p.y - (rows.size - 1) * s * .65 + s * .35
                claim(Rect(p.x - r, p.y - r, 2 * r, 2 * r))
                for ((k, row) in rows.withIndex()) { labels.add(DrawItem.Text("$id-$k", row, Vec3(p.x - w / 2, y), color, s, maxWidth = w,
                    font = if (mono) "monospace" else "sans-serif", clip = Rect(p.x - r, p.y - r, 2 * r, 2 * r))); y += s * 1.3 }
                return
            }
            val w = min(LABEL_W, text.length * size * (if (mono) .6 else .56)); val at = Vec3(p.x + r + 3, p.y + size * .35)
            if (force || claim(Rect(at.x, at.y - size, w, size * 1.3)))
                labels.add(DrawItem.Text(id, text, at, color, size, maxWidth = LABEL_W, font = if (mono) "monospace" else "sans-serif"))
        }

        // Shelf units: posts, boards, back and ladder as lit solids; faces turned away are not drawn. Off the shelf there is no wood.
        val light = Vec3(-.35, .8, .5).normalized()
        if (layout == Layout.SHELF) for ((k, u) in units.withIndex()) {
            val wood = if (u.name == "concepts") Rgba(52, 64, 86) else Rgba(92, 64, 40)
            val ladder = u.ladder
            for ((si, b) in u.solids().withIndex()) for (fi in 0..5) {
                val n = ExtrudedSceneProjection.faceNormals[fi]
                val fc = b.center + Vec3(n.x * b.size.x, n.y * b.size.y, n.z * b.size.z) * .5
                if (n.dot(eye - fc) <= 0) continue
                val p = ExtrudedSceneProjection.face(b, fi, cam, viewport) ?: continue
                val span = Rect(p.minOf { it.x }, p.minOf { it.y }, p.maxOf { it.x } - p.minOf { it.x }, p.maxOf { it.y } - p.minOf { it.y })
                if (span.intersection(vp) == null || (span.width < .5 && span.height < .5)) continue
                val shade = .45 + .55 * max(0.0, n.dot(light))
                timber.add(p.sumOf { it.z } / 4 j DrawItem.Path("shelf-$k-$si-$fi", s_[PathPart.Move(p[0]), PathPart.Line(p[1]), PathPart.Line(p[2]), PathPart.Line(p[3]), PathPart.Close],
                    fill = Rgba((wood.red * shade).roundToInt(), (wood.green * shade).roundToInt(), (wood.blue * shade).roundToInt())))
            }
            val title = if (u.name == "concepts") "SUMO concepts · ${u.discs.sumOf { kidCount(it) }} classes" else "${u.name} · ${u.discs.size} book" + if (u.discs.size == 1) "" else "s"
            val tl = cam.project(Vec3(u.x0 + ladder, u.h + u.board * 4, u.z + u.d), viewport); val tr = cam.project(Vec3(u.x1, u.h, u.z + u.d), viewport)
            if (tl != null && tr != null) {
                val size = ((tr.x - tl.x) / 18).coerceIn(10.0, 22.0)
                if (title.length * size * .56 <= tr.x - tl.x && vp.contains(Vec3(tl.x.coerceIn(0.0, vp.width), tl.y)))
                    labels.add(DrawItem.Text("unit-$k", title, tl, Rgba(240, 214, 150), size, weight = 600))
            }
        }

        // Circles: a top circle and, where it is opened and large enough on screen, its children, recursively.
        val maxDeg = max(1, maxConcept)
        fun circle(i: Int, c: Vec3, key: Double) {
            val p = cam.project(c, viewport)
            if (p == null) {
                // Deep in, a large circle's center can fall behind the tilted eye while its children fill the view:
                // walk on into the children that reach the view instead of dropping the whole circle.
                if (kidCount(i) == 0 || shut(i) || hypot(c.x - cx, c.y - cy) > rad[i] + hypot(vp.width, vp.height) / zoom) return
                for (k in kidStart[i] until kidStart[i + 1]) { val q = kidList[k]; if (disc[q] == i) circle(q, Vec3(c.x + ox[q], c.y + oy[q], c.z), key) }
                return
            }
            val r = rad[i] * f / p.z * growth(i)
            if (p.x + r < 0 || p.x - r > vp.width || p.y + r < 0 || p.y - r > vp.height || r < MIN_PX) return
            val type = types[i]
            if ((type == "concept" || type == "book.statement") && !visible(i)) return
            mark(i, p, r)
            val heat = heat(i)
            val hot = i == hovered || i == selected
            val kids = kidCount(i)
            val book = isBook(i); val pool = isPool(i); val section = type == "book.section"
            // A book and the pool split when the operator opened them; the circles inside split by their size on screen.
            val splits = kids > 0 && i != open && if (book || pool) i in opened else meanKid[i] * f / p.z >= split
            val sides = (r * .8).toInt().coerceIn(8, 40)
            when (type) {
                "concept" -> {
                    val w = degree[i].toDouble() / maxDeg
                    val tone = mix(Rgba(120, 160, 210), Rgba(255, 244, 200), max(heat, sqrt(w)))
                    if (heat > .05) items.add(key - .003 j DrawItem.Path("glow-$i", disc(p, r * (1.8 + heat), 14), fill = Rgba(tone.red, tone.green, tone.blue, .22 * heat)))
                    items.add(key - .002 j DrawItem.Path("c-$i", outline(i, p, r), fill = tone, stroke = if (hot) Rgba(255, 255, 255) else null, width = 1.0))
                    if (r >= LABEL_R || hot) {
                        val text = keys[i].substringAfterLast('/')
                        beside("cl-$i", if (hot) "$text ×${degree[i]}" else text, p, r, Rgba(200, 222, 246, if (hot) 1.0 else .8), (r * 1.4).coerceIn(9.0, 13.0), hot)
                    }
                    return
                }
                "book.statement" -> {
                    items.add(key - .002 j DrawItem.Path("s-$i", disc(p, r, 10), fill = mix(dim(forceColor(force(i))), forceColor(force(i)), .6 + .4 * heat),
                        stroke = if (hot) Rgba(255, 255, 255) else null, width = 1.0))
                    if (r >= LABEL_R || hot) lastNote[i]?.let { beside("sl-$i", it, p, r, INK_LIGHT, (r / 2).coerceIn(9.0, 12.0), hot, mono = true) }
                    return
                }
            }
            // A masked section draws nothing of its own; its statements still stand where it would.
            val bare = section && !visible(i)
            val base = when { book -> Rgba(96, 72, 44); pool -> Rgba(34, 52, 78); section -> Rgba(70, 60, 44); else -> Rgba(40, 62, 92) }
            val lit = mix(base, Rgba(240, 214, 150), heat * .7)
            val rim = when { hot -> Rgba(255, 255, 255); activeSince[i] >= 0 -> Rgba(255, 220, 120); i in conflicted -> Rgba(230, 80, 90, .8); else -> Rgba(lit.red + 30, lit.green + 30, lit.blue + 30, .55) }
            val cited = if (book) (kidStart[i] until kidStart[i + 1]).count { isBook(kidList[it]) } else 0
            if (book && !splits) {
                // A book that is not opened is a book at any zoom: a cover standing on its board with its spine band and title plate.
                val hw = r * COVER; val hh = r * .97
                val tone = mix(leather(i), Rgba(240, 214, 150), heat * .6)
                items.add(key j DrawItem.Path("d-$i", cover(p, hw, hh), fill = tone, stroke = rim, width = if (hot) 1.6 else .8))
                if (activeSince[i] >= 0) items.add(key - .001 j DrawItem.Path("pulse-$i", cover(p, hw * 1.06, hh * 1.04), stroke = Rgba(255, 240, 200, .9), width = 1.4))
                // The cover carries the document's own title, its first heading; hovered, the shelf reads its name and contents.
                val title = (kidStart[i] until kidStart[i + 1]).firstOrNull { types[kidList[it]] == "book.section" }?.let { keys[kidList[it]].substringAfterLast('/') }
                    ?: name(i).substringBeforeLast('.')
                if (hh >= 2) {
                    items.add(key - .001 j DrawItem.Path("sp-$i", box(Rect(p.x - hw, p.y - hh, hw * .2, 2 * hh)),
                        fill = Rgba(tone.red * 2 / 3, tone.green * 2 / 3, tone.blue * 2 / 3)))
                    for ((k, y) in doubleArrayOf(p.y - hh * .62, p.y + hh * .58).withIndex())
                        items.add(key - .0011 j DrawItem.Path("rb-$i-$k", box(Rect(p.x - hw, y, hw * .2, max(.6, hh * .035))), fill = Rgba(226, 204, 150, .7)))
                    val plate = Rect(p.x - hw * .66, p.y - hh * .6, hw * 1.52, hh * .62)
                    items.add(key - .001 j DrawItem.Path("pl-$i", box(plate), fill = Rgba(232, 216, 176, .92)))
                    // The title rides its plate where it is legible there; smaller, the plate stands for it, as on a far shelf.
                    val s = min(plate.height / 3.9, 14.0)
                    if (s >= TITLE_PX) {
                        val per = max(6, (plate.width * .92 / (s * .55)).toInt())
                        val rows = ArrayList<String>(); val row = StringBuilder()
                        for (word in title.split(' ')) {
                            if (row.isNotEmpty() && row.length + 1 + word.length > per) { rows.add(row.toString()); row.clear() }
                            if (row.isNotEmpty()) row.append(' ')
                            row.append(word)
                        }
                        if (row.isNotEmpty()) rows.add(row.toString())
                        claim(plate)
                        for ((k, t) in rows.take(3).withIndex()) labels.add(DrawItem.Text("bt-$i-$k", if (k == 2 && rows.size > 3) t.take(per - 1) + "…" else t,
                            Vec3(plate.x + plate.width * .04, plate.y + s * (1.1 + 1.2 * k)), INK, s, maxWidth = plate.width * .92, clip = plate, weight = 600))
                    }
                }
                if (hot) labels.add(DrawItem.Text("bl-$i", "${name(i)} · ${kids - cited} §" + (if (cited > 0) " · $cited cited" else ""),
                    Vec3(p.x + hw + 4, p.y - hh + 12), Rgba(240, 214, 150), 12.0, maxWidth = LABEL_W * 2, weight = 600))
                return
            }
            if (!bare) items.add(key j DrawItem.Path("d-$i", disc(p, r, sides), fill = Rgba(lit.red, lit.green, lit.blue, if (splits) .28 else .8), stroke = rim, width = if (hot) 1.6 else .8))
            if (!bare && activeSince[i] >= 0) items.add(key - .001 j DrawItem.Path("pulse-$i", disc(p, r * (1.1 + .08 * sin((now - activeSince[i]) / 90.0)), sides), stroke = Rgba(255, 240, 200, .9), width = 1.4))
            if (!splits && section && kids > 0 && r >= 3) {
                // An aggregate section: its law at a glance, statements by force as a band across it (shown forces only).
                var x0 = p.x - r * .7
                val all = IntArray(kids) { kidList[kidStart[i] + it] }
                for ((fi, fc) in FORCES.withIndex()) {
                    if (hidden and (1 shl fi) != 0) continue
                    val share = all.count { force(it) == fc }.toDouble() / kids; if (share <= 0) continue
                    items.add(key - .001 j DrawItem.Path("f-$i-$fc", box(Rect(x0, p.y - r * .08, r * 1.4 * share, max(1.0, r * .16))), fill = forceColor(fc)))
                    x0 += r * 1.4 * share
                }
            }
            val caption = when { book -> name(i).substringBeforeLast('.'); pool -> "concepts"; else -> keys[i].substringAfterLast('/') }
            val count = when { book -> "${kids - cited} §" + (if (cited > 0) " · $cited cited" else ""); pool -> "$kids classes"; section -> "$kids st"; else -> "$kids" }
            val text = if (splits || r < 30) caption else "$caption · $count"
            val size = (if (book || pool) r / 7 else r / 5).coerceIn(if (book || pool) 11.0 else 9.0, if (book || pool) 20.0 else 14.0)
            val inside = text.length * size * .56 <= 2 * r
            val y = if (splits || !inside) p.y - r - 4 else p.y + size * .35
            val at = Vec3(p.x - min(r, text.length * size * .28), y); val w = max(2 * r, if (book || pool) 240.0 else LABEL_W)
            // A title inside its circle, the pool's and a hovered circle's always print; a rim title prints where it lands free.
            val forced = inside && !splits || hot || pool
            val spot = Rect(at.x, y - size, min(w, text.length * size * .56), size * 1.3)
            if (!bare && (forced || (r >= LABEL_R && claim(spot)))) {
                if (forced) claim(spot)
                labels.add(DrawItem.Text("dl-$i", text, at, if (book || pool) Rgba(240, 214, 150) else Rgba(226, 230, 236, .9),
                    size, maxWidth = w, weight = if (book || pool) 600 else 400))
            }
            if (splits) for (k in kidStart[i] until kidStart[i + 1]) { val q = kidList[k]; if (disc[q] == i) circle(q, Vec3(c.x + ox[q], c.y + oy[q], c.z), key) }
        }
        for (u in units) for (t in u.discs) {
            val c = center(t) ?: continue
            val d = cam.project(c, viewport)?.z ?: (focal() / zoom)
            circle(t, c, d)
        }

        // The open book's pages: fanned leaves, and the spread readable once it is large enough.
        val b = open
        var spread: Rect? = null
        if (b >= 0) for ((q, pageAt) in pageQuads(b).withIndex()) {
            val s = pageAt.a
            val p0 = pageAt.b.map { cam.project(it, viewport) }
            if (p0.any { it == null }) continue
            val p = p0.filterNotNull()
            val depth = p.sumOf { it.z } / 4 - q * 1e-6
            val flat = s == leaves.getOrNull(page) || s == leaves.getOrNull(page - 1)
            val paper = if (flat) PAPER else mix(PAPER, Rgba(120, 110, 90), .45)
            items.add(depth j DrawItem.Path("pg-$s", s_[PathPart.Move(p[0]), PathPart.Line(p[1]), PathPart.Line(p[2]), PathPart.Line(p[3]), PathPart.Close],
                fill = paper, stroke = if (s == hovered || s == selected) Rgba(255, 255, 255) else if (s in conflicted) Rgba(200, 60, 70, .8) else Rgba(90, 80, 60, .6), width = .8))
            val sheet = Rect(p.minOf { it.x }, p.minOf { it.y }, p.maxOf { it.x } - p.minOf { it.x }, p.maxOf { it.y } - p.minOf { it.y })
            drawnPages.add(s j sheet)
            if (flat) spread = spread?.let { u -> Rect(min(u.x, sheet.x), min(u.y, sheet.y), max(u.right, sheet.right) - min(u.x, sheet.x), max(u.bottom, sheet.bottom) - min(u.y, sheet.y)) } ?: sheet
            if (!flat || sheet.intersection(vp) == null) continue
            // Text: sized to the page, wrapped to its width; below a legible size the lines are greeked as bars.
            val size = sheet.height / PAGE_LINES; val pad = sheet.width * .06
            var y = sheet.y + pad + size
            val clip = sheet
            for (line in lines(s)) {
                val ls = size * line.size
                val per = max(8, ((sheet.width - 2 * pad) / (ls * (if (line.mono) .6 else .5))).toInt())
                for (row in line.text.chunked(per)) {
                    if (y > sheet.bottom - pad) break
                    if (ls >= 6) labels.add(DrawItem.Text("pt-$s-${y.toInt()}", row, Vec3(sheet.x + pad, y), line.color, ls, font = if (line.mono) "monospace" else "serif",
                        maxWidth = sheet.width - 2 * pad, clip = clip, weight = if (line.size > 1.2) 700 else 400))
                    else over.add(DrawItem.Path("pb-$s-${y.toInt()}", box(Rect(sheet.x + pad, y - ls * .6, (sheet.width - 2 * pad) * row.length / per, max(.6, ls * .5))),
                        fill = Rgba(line.color.red, line.color.green, line.color.blue, .5)))
                    y += ls * 1.35
                }
            }
        }

        // The open book's close: a box at the spread's top-right corner, kept on screen.
        closer = null
        spread?.let { u ->
            val s = 22.0
            val x = min(u.right + 6, vp.width - s - 6).coerceAtLeast(6.0); val y = max(u.y - s - 6, 6.0)
            val r = Rect(x, y, s, s); closer = r
            over.add(DrawItem.Path("close-box", box(r), fill = Rgba(30, 26, 20, .85), stroke = Rgba(240, 214, 150), width = 1.2))
            over.add(DrawItem.Path("close-x1", s_[PathPart.Move(Vec3(x + 6, y + 6)), PathPart.Line(Vec3(x + s - 6, y + s - 6))], stroke = Rgba(240, 214, 150), width = 1.6))
            over.add(DrawItem.Path("close-x2", s_[PathPart.Move(Vec3(x + s - 6, y + 6)), PathPart.Line(Vec3(x + 6, y + s - 6))], stroke = Rgba(240, 214, 150), width = 1.6))
        }

        /** Circle [i] on screen: its center and, in z, its radius there; null behind the eye. */
        fun spot(i: Int): Vec3? {
            val k = shown[i] - 1
            if (k >= 0) return Vec3(drawnX[k], drawnY[k], drawnR[k])
            val p = cam.project(center(i) ?: return null, viewport) ?: return null
            return Vec3(p.x, p.y, rad[i] * f / p.z)
        }
        /** The relations counted in [n] between circles [a] and [b], as lines from rim to rim, a lane for each kind. One relation alone takes [tone]. */
        fun tie(id: String, a: Int, b: Int, n: IntArray, tone: Rgba?, alpha: Double, out: MutableList<DrawItem>): Boolean {
            val p = spot(a) ?: return false; val q = spot(b) ?: return false
            val dx = q.x - p.x; val dy = q.y - p.y; val d = hypot(dx, dy)
            if (d <= p.z + q.z) return false
            val ux = dx / d; val uy = dy / d
            var lane = (1 - (0 until 4).count { n[it] > 0 }) / 2.0
            for (k in 0 until 4) {
                if (n[k] == 0) continue
                val sx = -uy * lane * LANE; val sy = ux * lane * LANE; lane++
                val c = tone ?: BUNDLE_TONES[k]
                out.add(DrawItem.Path("$id-$k", s_[PathPart.Move(Vec3(p.x + ux * p.z + sx, p.y + uy * p.z + sy)), PathPart.Line(Vec3(q.x - ux * q.z + sx, q.y - uy * q.z + sy))],
                    stroke = Rgba(c.red, c.green, c.blue, alpha), width = (.6 + .25 * ln(1.0 + n[k])).coerceAtMost(2.2)))
            }
            return true
        }
        // The layout's own links, under the circles: what each circle hangs from, the rings round each hub; the force layout shows every edge.
        mapping?.let { m ->
            for ((hub, radii) in m.rings) {
                val c = center(tops[hub]) ?: continue
                for ((d, radius) in radii.withIndex()) {
                    val ring = ((0 until RING_POINTS).toSeries() α { k -> cam.project(Vec3(c.x + radius * cos(k * 2 * PI / RING_POINTS), c.y + radius * sin(k * 2 * PI / RING_POINTS), c.z), viewport) }).view.filterNotNull()
                    if (ring.size == RING_POINTS) under.add(DrawItem.Path("ring-$hub-$d", (RING_POINTS + 1) j { k: Int -> if (k == RING_POINTS) PathPart.Close else if (k == 0) PathPart.Move(ring[0]) else PathPart.Line(ring[k]) },
                        stroke = Rgba(120, 132, 150, .25), width = 1.0))
                }
            }
            // Tree and radial: position carries the relation, so the tree's links stand. Force: only the links of the circle in hand's top circle.
            val held = (if (hovered >= 0) hovered else selected).let { if (it in topOf.indices && topOf[it] >= 0) tops.indexOf(topOf[it]) else -1 }
            for (e in 0 until edges.size) if (if (layout == Layout.FORCE) held >= 0 && (m.a[e] == held || m.b[e] == held) else m.link[e]) tie("e$e", tops[m.a[e]], tops[m.b[e]], edges[e], null, .4, under)
        }
        // The relations of the circle in hand, over the circles: each a line from it (from the circle that carries it) to the circle that carries the other end.
        // The [LINES] far circles with the most relations are drawn; the far circles not drawn are one count under the circle in hand.
        val hand = if (hovered >= 0) hovered else selected
        if (hand in topOf.indices && topOf[hand] >= 0) {
            gather(hand)
            val near = carrier(hand)
            val strongest = (0 until lineTo.n).sortedByDescending { j -> lineN[j].let { it[0] + it[1] + it[2] + it[3] } }
            var drawnLines = 0
            for (j in strongest) {
                if (drawnLines == LINES) break
                val n = lineN[j]
                // A statement's one reading keeps the colour of what it says: its subject, or the force of its predicate.
                val said = if (n[READS] == 1 && n[CITES] + n[CONFLICT] + n[SHARED] == 0) linkLabel[n[4]] else null
                if (tie("r$j", near, lineTo[j], n, said?.let { if (it == "subject") Rgba(120, 190, 240) else forceColor(it.substringBefore(' ')) }, .55, over)) drawnLines++
            }
            if (strongest.size > drawnLines) spot(near)?.let { p ->
                labels.add(DrawItem.Text("r-more", "+${strongest.size - drawnLines}", Vec3(p.x - 14, p.y + p.z + 16, 0.0), Rgba(226, 230, 236, .9), 14.0))
            }
        }
        // The trail: the followed run's path between the circles that stand for its steps, older segments fading.
        val path = trail(TRAIL).view.mapNotNull { n -> center(whole(n))?.let { cam.project(it, viewport) } }
        for (k in 1 until path.size) {
            val age = (path.size - k).toDouble() / path.size
            over.add(DrawItem.Path("trail-$k", s_[PathPart.Move(path[k - 1]), PathPart.Line(path[k])],
                stroke = Rgba(255, 214, 120, (0.7 * (1 - age)).coerceIn(.06, .7)), width = 1.2))
        }
        spikes(over, labels)
        return FramePlan(viewport, (timber.sortedByDescending { it.a }.map { it.b } + under + items.sortedByDescending { it.a }.map { it.b } + over + labels).toSeries(), Rgba(11, 14, 20))
    }

    // ── the fill/drain sparkline: events per 250 ms over 30 s, a spike is a bin over 3× the mean ──
    private fun spikes(items: MutableList<DrawItem>, labels: MutableList<DrawItem>) {
        val bins = IntArray(BINS)
        for (s in history().view) {
            val b = ((now - evT[s]) / BIN_MS).toInt()
            if (b >= BINS) break; if (b >= 0) bins[BINS - 1 - b]++
        }
        val mean = bins.average().coerceAtLeast(.5); val peak = max(1, bins.max())
        val x0 = 14.0; val y0 = viewport.height - 16.0; val w = 3.0
        for (i in 0 until BINS) {
            val h = 40.0 * bins[i] / peak; if (h <= 0) continue
            val x = x0 + i * w
            items.add(DrawItem.Path("spike-$i", s_[PathPart.Move(Vec3(x, y0)), PathPart.Line(Vec3(x + w - 1, y0)),
                PathPart.Line(Vec3(x + w - 1, y0 - h)), PathPart.Line(Vec3(x, y0 - h)), PathPart.Close],
                fill = if (bins[i] > 3 * mean) Rgba(236, 96, 88) else Rgba(96, 170, 150)))
        }
        val rate = bins.takeLast(4).sum()
        // The law so far: statements by force, concepts, relations — the numbers a reader watches climb.
        val (must, mustNot, may, presumed) = tally.let { listOf(it[0], it[1], it[2], it[3]) }
        val statements = tally[4]; val concepts = tally[5]; val sections = tally[6]
        toggles.clear()
        if (statements > 0) {
            val yT = 28.0; var xT = 14.0
            // Each count is also its category's switch: the box before its name masks that category in the scope.
            fun cell(label: String, bit: Int, n: Int, c: Rgba) {
                val on = hidden and (1 shl bit) == 0
                val w = max(70.0, 14.0 * "$n".length + 30)
                labels.add(DrawItem.Text("tally-$label", "$n", Vec3(xT, yT), if (on) c else Rgba(c.red, c.green, c.blue, .3), 22.0, weight = 700))
                items.add(DrawItem.Path("tally-b-$label", box(Rect(xT, yT + 5, 10.0, 10.0)), fill = if (on) c else null, stroke = c, width = 1.0))
                labels.add(DrawItem.Text("tally-l-$label", label, Vec3(xT + 14, yT + 14), Rgba(150, 160, 176, if (on) 1.0 else .5), 10.0))
                toggles.add(bit j Rect(xT, yT - 22, w - 8, 42.0))
                xT += w
            }
            cell("sections", SECTIONS, sections, Rgba(233, 226, 206)); cell("must", 0, must, forceColor("must")); cell("must not", 1, mustNot, forceColor("must-not"))
            cell("may", 2, may, forceColor("may")); cell("presumed", 3, presumed, forceColor("presumed"))
            cell("concepts", CONCEPTS, concepts, Rgba(140, 210, 255))
            // The relations by kind: the kinds switched on are drawn, and are the edges the layout places by.
            for (k in 0 until 4) cell(BUNDLE_NAMES[k], KINDS + k, related[k], BUNDLE_TONES[k])
        }
        labels.add(DrawItem.Text("hud", "ring ${cursor}  ·  ${rate}/s  ·  drained $lastDrained  ·  lost $dropped  ·  " +
            (if (pinned) "pinned — F follows" else if (following()) "following ${runNames.getOrNull(followed()) ?: "—"}" else if (now - lastEventAt < LIVE_MS) "yours — F follows" else "idle — F frames the library"),
            Vec3(x0 + BINS * w + 12, y0 - 4), Rgba(170, 182, 196), 12.0, font = "monospace"))
    }

    private var panelNode = -1
    private var panelRun = -1
    private var panelValue: Map<String, Any?>? = null

    /** What the illustrative panel shows for the node in view: hovered, the open book's right-hand page, selected, or the production's head.
     *  Its history and relations change on intake, not on animation frames. */
    fun panel(): Map<String, Any?>? {
        val ordinal = when { hovered >= 0 && hovered != open -> hovered; open >= 0 && leaves.isNotEmpty() -> leaves[page]; selected >= 0 -> selected; else -> -1 }
        if (ordinal == panelNode && (ordinal >= 0 || panelRun == followed())) panelValue?.let { return it }
        val i = if (ordinal >= 0) ordinal else trail(1).view.firstOrNull() ?: -1
        if (i !in keys.indices) return null
        val m = CuratorMetaphors.of(types[i])
        val story = ArrayList<String>()
        for (s in history().view) {
            if (story.size >= 8) break
            if (evNode[s] == i) story.add("${runNames.getOrNull(evRun[s]) ?: "run ${evRun[s]}"}: ${verbOf(m, evKind[s])}" + (evNote[s]?.let { " — $it" } ?: ""))
        }
        val relations = ArrayList<String>()
        for (l in linkFrom.n - 1 downTo 0) {
            if (relations.size >= 40) break
            if (linkFrom[l] == i) relations.add("→ ${linkLabel[l]} → ${keys[linkTo[l]].substringAfterLast('/')}")
            else if (linkTo[l] == i) relations.add("${lastNote[linkFrom[l]] ?: keys[linkFrom[l]].substringAfterLast('/')}  [${linkLabel[l]}]")
        }
        return linkedMapOf("key" to keys[i], "type" to types[i], "metaphor" to m.name, "shape" to m.shape.name, "relations" to relations,
            "degree" to degree[i], "glyph" to glyph(i), "glyphColor" to tone(i).css,
            "color" to m.color.css, "gloss" to m.gloss, "verb" to verb(i), "runs" to runs[i],
            "meanMs" to if (runs[i] > 0) spent[i] / runs[i] else null, "active" to (activeSince[i] >= 0), "story" to story)
            .also { panelNode = ordinal; panelRun = followed(); panelValue = it }
    }

    private fun verb(i: Int) = verbOf(CuratorMetaphors.of(types[i]), lastKind[i])
    private fun verbOf(m: CuratorMetaphors.Metaphor, kind: Int) = when (kind) {
        BEGIN -> m.begin; END -> m.end; RING -> "opens a bough"; YIELD -> "bears fruit"; TURN -> "turns again"
        SKIP -> "sleeps (unfed)"; FAIL -> "withers"; else -> m.end
    }

    private fun growth(i: Int) = ((now - born[i]) / GROW_MS).coerceIn(0.0, 1.0).let { 1 - (1 - it).pow(3) }
    /** 1 at the moment of work, fading to 0 over [GLOW_MS]; held at 1 while running. */
    private fun heat(i: Int) = if (activeSince[i] >= 0) 1.0 else exp(-(now - max(lastBegin[i], lastEnd[i])) / GLOW_MS)

    private fun box(r: Rect): Series<PathPart> = s_[PathPart.Move(Vec3(r.x, r.y)), PathPart.Line(Vec3(r.right, r.y)),
        PathPart.Line(Vec3(r.right, r.bottom)), PathPart.Line(Vec3(r.x, r.bottom)), PathPart.Close]

    private fun disc(c: Vec3, r: Double, n: Int): Series<PathPart> = (n + 1) j { k: Int ->
        if (k == n) PathPart.Close else Vec3(c.x + cos(k * 2 * PI / n) * r, c.y + sin(k * 2 * PI / n) * r).let { if (k == 0) PathPart.Move(it) else PathPart.Line(it) }
    }

    /** A book's cover about [c], half-width [hw] by half-height [hh], its corners eased. */
    private fun cover(c: Vec3, hw: Double, hh: Double): Series<PathPart> = (COVER_POINTS + 1) j { k: Int ->
        if (k == COVER_POINTS) PathPart.Close else {
            val t = k * 2 * PI / COVER_POINTS; val ct = cos(t); val st = sin(t)
            Vec3(c.x + hw * sign(ct) * abs(ct).pow(.1), c.y + hh * sign(st) * abs(st).pow(.1)).let { if (k == 0) PathPart.Move(it) else PathPart.Line(it) }
        }
    }

    /** A book's binding, chosen by its name: a shelf of books reads as a shelf of books. */
    private fun leather(i: Int): Rgba = LEATHER[(bookName(i).hashCode() and 0x7fffffff) % LEATHER.size]

    /** Node [i]'s outline as the scope draws it, centered on ([c]) at radius [r]. */
    private fun outline(i: Int, c: Vec3, r: Double): Series<PathPart> =
        if (types[i] == "concept") shape(CuratorMetaphors.Shape.STAR, c, r) else disc(c, r, (r * .8).toInt().coerceIn(8, 40))

    /** Node [i]'s resting colour in the scope: a concept's star by degree, a statement by its force, else its disc. */
    private fun tone(i: Int): Rgba = when {
        types[i] == "concept" -> mix(Rgba(120, 160, 210), Rgba(255, 244, 200), sqrt(degree[i].toDouble() / max(1, maxConcept)))
        types[i] == "book.statement" -> forceColor(force(i))
        isBook(i) -> Rgba(96, 72, 44); isPool(i) -> Rgba(34, 52, 78)
        types[i] == "book.section" -> Rgba(70, 60, 44)
        else -> Rgba(40, 62, 92)
    }

    /** The legend glyph for node [i]: its [outline] as an SVG path in a 44-unit box. */
    private fun glyph(i: Int): String {
        val out = StringBuilder()
        val parts = outline(i, Vec3(22.0, 22.0), 20.0)
        for (k in 0 until parts.a) when (val p = parts.b(k)) {
            is PathPart.Move -> out.append('M').append(p.p.x.roundToInt()).append(' ').append(p.p.y.roundToInt())
            is PathPart.Line -> out.append('L').append(p.p.x.roundToInt()).append(' ').append(p.p.y.roundToInt())
            else -> out.append('Z')
        }
        return out.toString()
    }

    /** Star-shaped outlines around their center, fanned from it, so the triangle provider needs no tessellator. */
    private fun shape(s: CuratorMetaphors.Shape, c: Vec3, r: Double): Series<PathPart> {
        val ring: List<Vec3> = when (s) {
            CuratorMetaphors.Shape.STAR -> (0 until 8).map { k -> val a = -PI / 2 + k * PI / 4; val q = if (k % 2 == 0) r else r * .38; Vec3(c.x + cos(a) * q, c.y + sin(a) * q) }
            else -> (0 until 14).map { k -> val a = k * 2 * PI / 14; Vec3(c.x + cos(a) * r, c.y + sin(a) * r) }
        }
        val pts = listOf(c) + ring + ring.first()
        return (pts.size + 1) j { k: Int -> if (k == pts.size) PathPart.Close else if (k == 0) PathPart.Move(pts[0]) else PathPart.Line(pts[k]) }
    }

    private fun mix(a: Rgba, b: Rgba, t: Double): Rgba { val u = t.coerceIn(0.0, 1.0)
        return Rgba((a.red + (b.red - a.red) * u).roundToInt(), (a.green + (b.green - a.green) * u).roundToInt(),
            (a.blue + (b.blue - a.blue) * u).roundToInt(), a.alpha + (b.alpha - a.alpha) * u) }
    private fun dim(c: Rgba) = Rgba(c.red / 3 + 20, c.green / 3 + 22, c.blue / 3 + 26)
    private fun num(v: Any?) = (v as? Number)?.toDouble() ?: v?.toString()?.toDoubleOrNull() ?: 0.0

    companion object {
        // LcncTrail.Kind ordinals.
        const val RUN = 0; const val BEGIN = 1; const val END = 2; const val SKIP = 3; const val RING = 4
        const val YIELD = 5; const val TURN = 6; const val FAIL = 7; const val LINK = 8
        /** [disc] markers: a book or the concept pool stands on a shelf; a node outside the library is not placed. */
        const val TOP = -1; const val UNPLACED = -2
        /** A relation's kind; between two top circles the relations are counted by it. */
        const val CITES = 0; const val CONFLICT = 1; const val SHARED = 2; const val READS = 3
        val BUNDLE_NAMES = listOf("cites", "conflicts", "shared", "reads")
        val BUNDLE_TONES = listOf(Rgba(110, 200, 230), Rgba(240, 90, 100), Rgba(240, 200, 110), Rgba(120, 150, 220))
        val FORCES = listOf("must", "must-not", "may", "presumed")
        /** Mask bits beside the force ordinals 0..3: a set bit hides that category in the scope. [KINDS] + a relation's kind hides that kind,
         *  and takes it out of the edges the layout places by. */
        const val CONCEPTS = 5; const val SECTIONS = 6; const val KINDS = 7
        /** Name index key: the first [NAME_CHARS] characters at 6 bits each over the ordinal's [ORDINAL_BITS]. */
        const val NAME_CHARS = 7; const val ORDINAL_BITS = 21; const val ORDINAL = (1L shl ORDINAL_BITS) - 1
        private const val ALPHABET = " 0123456789abcdefghijklmnopqrstuvwxyz"

        /** [name] folded to a sortable key: 6-bit symbols (space, digits, letters in order; anything else sorts last). */
        fun nameKey(name: String, ordinal: Int): Long {
            var k = 0L
            for (j in 0 until NAME_CHARS) {
                val c = name.getOrNull(j)?.lowercaseChar()
                val v = if (c == null) 0 else ALPHABET.indexOf(c).let { if (it < 0) 63 else it + 1 }
                k = (k shl 6) or v.toLong()
            }
            return (k shl ORDINAL_BITS) or (ordinal.toLong() and ORDINAL)
        }
        /** Between two circles, the lines of two kinds of relation run this far apart; points around a ring of the radial layout. */
        const val LINES = 5; const val LANE = 3.0; const val RING_POINTS = 64
        /** Clear space between two top circles placed by relation, as a share of the median book's radius. */
        const val CLEAR = .5
        /** The force layout's temperature: [WARM] when its circles or edges change, cooled by [COOLING] a step, at rest under [COLD];
         *  under [SETTLED] its circles count as arrived and the camera lets go of them. */
        const val WARM = .3; const val COOLING = .992; const val COLD = .004; const val SETTLED = .05
        /** World radius of a leaf star before its degree; packing gap between circles. */
        const val STAR = 2.0; const val PAD = 1.0
        /** Books per shelf. */
        const val ROW = 4
        /** Screen radius under which a circle is carried by its container. */
        const val MIN_PX = .6
        /** Deepest zoom: a statement's circle reaches several pixels and its note reads beside it. */
        const val DEEPEST = LandscapeNavigation.detailZoom * 16
        /** A circle this large on screen is labelled when its label lands on free cells ([CELL] px occupancy); labels run at most [LABEL_W] px. */
        const val LABEL_R = 2.0; const val CELL = 6.0; const val LABEL_W = 220.0
        /** A statement or concept circle this large on screen holds its text inside. */
        const val INSIDE_R = 60.0
        /** A book not opened: its cover's half-width as a share of its circle's radius; a title on its plate under this size is drawn
         *  as the plate alone; points around its outline. */
        const val COVER = .72; const val TITLE_PX = 7.0; const val COVER_POINTS = 32
        val LEATHER = listOf(Rgba(112, 42, 36), Rgba(44, 58, 98), Rgba(46, 84, 58), Rgba(142, 102, 58), Rgba(92, 36, 54), Rgba(68, 74, 84), Rgba(106, 74, 42))
        /** However low the snap depth, children under this mean screen radius stay aggregated in their container. */
        const val MIN_SPLIT_PX = 2.0
        /** An open book rises toward the camera by this share of its radius. */
        const val OPEN_LIFT = .6; const val OPEN_MS = 450.0
        /** Leaves fanned either side of the spread, the angle between them, and the fan's limit (degrees). */
        const val FAN = 12; const val FAN_STEP = 5.0; const val FAN_MAX = 80.0
        /** Lines a page holds at body size. */
        const val PAGE_LINES = 46.0
        /** The eye stands above the plane it looks at by this share of its distance. */
        const val TILT = .18
        const val HUD = 70.0
        const val GROW_MS = 700.0; const val GLOW_MS = 2400.0; const val EASE = .08
        /** A run is producing while its latest event is younger than this. */
        const val LIVE_MS = 4000.0
        const val FOLLOW = 10; const val TRAIL = 48; const val BINS = 120; const val BIN_MS = 250.0
        val PAPER = Rgba(236, 228, 206); val INK = Rgba(40, 34, 28); val FADED = Rgba(120, 110, 96); val CLASS_INK = Rgba(40, 80, 130)
        val INK_LIGHT = Rgba(236, 230, 214)
    }
}
