package borg.trikeshed.lcnc

import borg.trikeshed.parse.reify
import borg.trikeshed.parse.reifyStrict
import borg.trikeshed.parse.jsonOf

import borg.trikeshed.lib.*
import borg.trikeshed.util.oroboros.CouchAttachmentGateway
import borg.trikeshed.util.oroboros.OroborosAttachmentRef
import borg.trikeshed.job.ContentId

/**
 * LcncProgram <-> Confix, no JavaScript anywhere in the loop. ALL DATA IS
 * CONFIX: a stored program is a plain Confix document —
 * `{nodes:[{id,type,params,x,y}], wires:[{from:[id,port],to:[id,port]}]}` —
 * read and written from pure Kotlin. [ProgramNavigator] dives into stored
 * programs; [LcncRunner] executes them; no browser anywhere in the loop
 * (the panel editor and its `panels/` occupancy were rooted out 2026-08-27).
 */
object LcncProgramConfix {

    /**
     * Compare authored definitions, ignoring only node presentation and the viewport.
     * This is NOT program identity, execution equivalence, or evidence freshness: wires,
     * order, parameters, subprogram references, controls, Kanban and seq remain compared.
     * Canonical storage and receipt CIDs continue to include all presentation fields.
     */
    fun sameDefinition(left: LcncProgram, right: LcncProgram): Boolean {
        fun definition(program: LcncProgram) = reify(toJson(program.copy(nodes = definitionNodes(program.nodes), view = null)))
        return definition(left) == definition(right)
    }

    fun definitionNodes(values: Series<LcncNode>): Series<LcncNode> = values α { node ->
        node.copy(x = 0.0, y = 0.0, width = null, height = null, collapsed = false, preview = false,
            children = definitionNodes(node.children))
    }

    private fun nodeMap(n: LcncNode): LinkedHashMap<String, Any?> = linkedMapOf(
        "id" to n.id,
        "type" to n.type,
        "params" to n.publicParams,
        "x" to n.x,
        "y" to n.y,
        "width" to n.width,
        "height" to n.height,
        "collapsed" to n.collapsed,
        "subprogram" to n.subprogram,
        // Concentric containment: a ring's statements nest INSIDE it — one
        // document, rings inside rings, recursively.
        "children" to (0 until n.children.size).map { nodeMap(n.children[it]) },
    ).apply { if (n.preview) put("preview", true) }

    fun toJson(program: LcncProgram): String {
        val nodes = (0 until program.nodes.size).map { i -> nodeMap(program.nodes[i]) }
        val wires = (0 until program.wires.size).map { i ->
            val w = program.wires[i]
            linkedMapOf(
                "from" to listOf(w.fromNode, w.fromPort),
                "to" to listOf(w.toNode, w.toPort),
            )
        }
        val matingPoints = (0 until program.controls.matingPoints.size).map { i ->
            val p = program.controls.matingPoints[i]
            linkedMapOf("id" to p.id, "fromNode" to p.fromNode, "fromPort" to p.fromPort, "toNode" to p.toNode, "toPort" to p.toPort, "cardinality" to p.cardinality.name, "function" to p.function)
        }
        return jsonOf(linkedMapOf(
            "nodes" to nodes,
            "wires" to wires,
            "controls" to linkedMapOf("humanOversight" to program.controls.humanOversight, "matingPoints" to matingPoints).apply {
                if (program.controls.inspectionOnly) put("inspectionOnly", true)
                program.controls.subnet?.let { put("subnet", it) }
            },
            "kanban" to program.kanban?.let { reify(borg.trikeshed.kanban.KanbanGraphConfix.toJson(it)) },
            "view" to program.view?.let { linkedMapOf("x" to it.x, "y" to it.y, "z" to it.zoom) },
            "seq" to program.seq,
        ))
    }

    private fun nodeFrom(raw: Any?, path: String): LcncNode {
        val m = requireNotNull(raw as? Map<*, *>) { "$path is not a node object" }
        val id = text(m, "id", path)
        val type = text(m, "type", path)
        val params = m["params"]?.let { value ->
            val entries = requireNotNull(value as? Map<*, *>) { "$path.params is not an object" }
            require(entries.keys.all { it is String }) { "$path.params names must be strings" }
            require(type != "panel.vote" || "quorum" !in entries || entries["quorum"] != null) {
                "$path.params.quorum is null"
            }
            entries.entries.associate { (it.key as String) to (it.value?.toString() ?: "") }
        } ?: emptyMap()
        val children = childList(m["children"], "$path.children").mapIndexed { index, child ->
            nodeFrom(child, "$path.children[$index]")
        }
        val subprogram = m["subprogram"]?.let {
            requireNotNull(it as? String) { "$path.subprogram is not a string" }
        }
        return LcncNode(id, type, params, num(m["x"]), num(m["y"]), optionalNum(m["width"]), optionalNum(m["height"]),
            collapsed = boolean(m, "collapsed", false, path),
            subprogram = subprogram,
            children = children.toSeries(),
            preview = boolean(m, "preview", false, path))
    }

    /** reify backends reify arrays as List or Array — accept both. */
    private fun childList(v: Any?, path: String): List<*> = when (v) {
        null -> emptyList<Any?>()
        is List<*> -> v
        is Array<*> -> v.toList()
        else -> throw IllegalArgumentException("$path is not an array")
    }

    private fun text(value: Map<*, *>, key: String, path: String): String =
        requireNotNull((value[key] as? String)?.takeIf { it.isNotBlank() }) { "$path.$key must be a nonblank string" }

    private fun boolean(value: Map<*, *>, key: String, default: Boolean, path: String): Boolean =
        if (key !in value) default else requireNotNull(value[key] as? Boolean) { "$path.$key is not a Boolean" }

    /** Tolerant of the shapes JSON parsing actually produces (Double vs Int, missing optional fields). */
    fun fromJson(name: String, json: String): LcncProgram {
        // Whole or not at all: the lenient reader loads a document that stops after any element as a program with the elements before it.
        val parsed = (try { reifyStrict(json) } catch (e: Exception) { throw IllegalArgumentException("not a program document: $name: ${e.message}", e) }) as? Map<*, *>
            ?: error("not a program document: $name")
        val nodes = childList(parsed["nodes"], "$name.nodes").mapIndexed { index, raw -> nodeFrom(raw, "$name.nodes[$index]") }
        // A malformed cable is CORRUPT DATA, not an absent one. Dropping it silently
        // meant a document could execute with wires the author wrote and the engine
        // never saw — the same class of lie the type checker exists to end. (Stale
        // cables that name a missing node or port are a different thing: those parse,
        // and LcncTypeCheck names them before the run.)
        val wires = childList(parsed["wires"], "$name.wires").mapIndexed { i, raw ->
            val m = raw as? Map<*, *>
                ?: throw IllegalArgumentException("$name: wire[$i] is not an object")
            val from = m["from"] as? List<*>
                ?: throw IllegalArgumentException("$name: wire[$i] has no from:[node,port]")
            val to = m["to"] as? List<*>
                ?: throw IllegalArgumentException("$name: wire[$i] has no to:[node,port]")
            if (from.size != 2 || to.size != 2) {
                throw IllegalArgumentException("$name: wire[$i] endpoints must be [node,port]")
            }
            require((from + to).all { it is String && it.isNotBlank() }) { "$name: wire[$i] endpoints must contain nonblank strings" }
            LcncWire(from[0] as String, from[1] as String, to[0] as String, to[1] as String)
        }
        val controls = parsed["controls"]?.let { raw ->
            val c = requireNotNull(raw as? Map<*, *>) { "$name.controls is not an object" }
            val points = childList(c["matingPoints"], "$name.controls.matingPoints").mapIndexed { index, point ->
                val path = "$name.controls.matingPoints[$index]"
                val m = requireNotNull(point as? Map<*, *>) { "$path is not an object" }
                LcncPatchMatingPoint(
                    id = text(m, "id", path), fromNode = text(m, "fromNode", path), fromPort = text(m, "fromPort", path),
                    toNode = text(m, "toNode", path), toPort = text(m, "toPort", path),
                    cardinality = if ("cardinality" in m) LcncCardinality.valueOf(text(m, "cardinality", path)) else LcncCardinality.ONE,
                    function = if ("function" in m) text(m, "function", path) else "identity",
                ).validate()
            }.toSeries()
            val subnet = if ("subnet" in c) requireNotNull(c["subnet"] as? String) {
                "Invalid LCNC workgroup subnet"
            } else null
            LcncConfixControls(boolean(c, "humanOversight", true, "$name.controls"), points,
                boolean(c, "inspectionOnly", false, "$name.controls"), subnet)
        } ?: LcncConfixControls()
        val kanban = (parsed["kanban"] as? Map<*, *>)?.let { borg.trikeshed.kanban.KanbanGraphConfix.fromJson(jsonOf(it)) }
        val view = (parsed["view"] as? Map<*, *>)?.let { v ->
            LcncView(num(v["x"]), num(v["y"]), num(v["z"]))
        }
        val seq = (parsed["seq"] as? Number)?.toInt() ?: 1
        return LcncProgram(name, nodes.toSeries(), wires.toSeries(), controls, kanban, view, seq)
    }

    private fun num(v: Any?): Double = when (v) {
        is Number -> v.toDouble()
        is String -> v.toDoubleOrNull() ?: 0.0
        else -> 0.0
    }

    private fun optionalNum(v: Any?): Double? = when (v) {
        null -> null
        else -> v.toString().toDoubleOrNull()?.takeIf { it > 0.0 }
    }
}

/**
 * The real, live loader: `ProgramNavigator.diveInto("kanban")` reads
 * `lcnc/kanban` straight out of Oroboros' CAS-backed attachment store —
 * no HTTP, no serialization boundary crossed twice, no JS runtime anywhere
 * in the call path. (The prefix moved `panels/` → `lcnc/` when the panel
 * editor's occupancy was rooted out.)
 */
fun oroborosProgramLoader(gateway: CouchAttachmentGateway): suspend (String) -> LcncProgram? = { name ->
    gateway.getAttachment("lcnc/$name")?.let { (_, bytes) ->
        LcncProgramConfix.fromJson(name, bytes.decodeToString())
    }
}

/** Save a program back to the same store, addressed by its own name. */
fun saveProgramToOroboros(gateway: CouchAttachmentGateway, program: LcncProgram, agentId: String = "lcnc-kotlin") {
    val bytes = LcncProgramConfix.toJson(program).encodeToByteArray()
    val cid = ContentId.of(bytes)
    gateway.putAttachment(
        OroborosAttachmentRef(
            path = "lcnc/${program.name}",
            contentType = "application/json",
            length = bytes.size.toLong(),
            contentId = cid,
            agentId = agentId,
            revision = cid.hex.take(12),
            sequence = 0L,
        ),
        bytes,
    )
}
