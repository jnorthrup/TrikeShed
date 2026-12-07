@file:Suppress("UNCHECKED_CAST")

package borg.trikeshed.parse.yaml

import borg.trikeshed.lib.TypeEvidence
import borg.trikeshed.cursor.RowVec
import borg.trikeshed.cursor.Cursor
import borg.trikeshed.isam.meta.IOMemento
import borg.trikeshed.lib.*
import borg.trikeshed.parse.confix.Syntax

/* ─── public API surface — preserved for DescriptorFragments.kt ─────────── */

typealias YamlSpan = Twin<Int>
val YamlSpan.startLine: Int get() = this.a
val YamlSpan.endLine: Int get() = this.b

/** Parse a YAML scalar string value into a primitive */
private fun parseScalar(raw: Series<Char>?): Any? {
    val value = raw?.trim() ?: return null
    if (value.isEmpty() || value.matches("~") || value.matches("null") || value.matches("Null") || value.matches("NULL")) return null
    if (value.matches("true") || value.matches("True") || value.matches("TRUE")) return true
    if (value.matches("false") || value.matches("False") || value.matches("FALSE")) return false
    if (value.isQuoted('"')) return unescapeDoubleQuoted(value.slice(1, value.size - 1).asString())
    if (value.isQuoted('\'')) return value.slice(1, value.size - 1).asString().replace("''", "'")
    hexInteger(value)?.let { return it }
    value.toIntOrNull()?.let { return it }
    value.toLongOrNull()?.let { return it }
    value.toDoubleOrNull()?.let { return it }
    return value.asString()
}

/** A hexadecimal integer, as YAML 1.1 and 1.2 both give it: `0x` and hex digits, a sign before them if it has one. An Int when it fits one, a Long when it fits that, and null for any other text. */
private fun hexInteger(value: Series<Char>): Any? {
    val sign = if (value.size > 0 && (value[0] == '-' || value[0] == '+')) 1 else 0
    if (value.size < sign + 3 || value[sign] != '0' || value[sign + 1] != 'x') return null
    val digits = value.slice(sign + 2, value.size).asString()
    if (!digits.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
    val magnitude = digits.toLongOrNull(16) ?: return null
    val n = if (value[0] == '-') -magnitude else magnitude
    return if (n >= Int.MIN_VALUE && n <= Int.MAX_VALUE) n.toInt() else n
}

/**
 * The scalar [raw] as the tag [tag] reads it: `!!str` keeps its text, `!!int`, `!!float`, `!!bool` and `!!null` read it as that type
 * whatever it looks like, and any other tag (a tag of this application's own, `!!binary`, `!!timestamp`, `!!set`, `!!omap`) is dropped
 * and the text read as it stands: a decision, the tag is metadata and refusing would lose the 4,094 `!REF` files of the corpus.
 */
private fun taggedScalar(tag: String?, raw: Series<Char>?): Any? {
    if (tag == null) return parseScalar(raw)
    val text = raw?.trim() ?: return null
    val name = if (tag.startsWith("!<")) tag.substring(2, tag.length - 1) else tag
    val resolved = parseScalar(raw)
    return when (name) {
        "!!str", "tag:yaml.org,2002:str" -> when {
            text.isQuoted('"') -> unescapeDoubleQuoted(text.slice(1, text.size - 1).asString())
            text.isQuoted('\'') -> text.slice(1, text.size - 1).asString().replace("''", "'")
            else -> text.asString()
        }
        "!!int", "tag:yaml.org,2002:int" -> when (resolved) {
            is Int, is Long -> resolved
            is Double -> resolved.toLong()
            else -> (resolved as? String)?.removePrefix("+")?.toIntOrNull() ?: (resolved as? String)?.toLongOrNull() ?: resolved
        }
        "!!float", "tag:yaml.org,2002:float" -> (resolved as? Number)?.toDouble() ?: (resolved as? String)?.toDoubleOrNull() ?: resolved
        "!!bool", "tag:yaml.org,2002:bool" -> when ((resolved as? String ?: text.asString()).lowercase()) { "true" -> true; "false" -> false; else -> resolved }
        "!!null", "tag:yaml.org,2002:null" -> null
        else -> resolved
    }
}

/** The tag that begins [text] (`!name`, `!!name`, `!<verbatim>`), and the text after it; (null, text) when it begins with none. */
private fun splitTag(text: String): Pair<String?, String> {
    if (text.isEmpty() || text[0] != '!') return null to text
    if (text.startsWith("!<")) {
        val end = text.indexOf('>')
        return if (end > 0) text.substring(0, end + 1) to text.substring(end + 1).trimStart() else null to text
    }
    val name = text.takeWhile { !it.isWhitespace() }
    return name to text.substring(name.length).trimStart()
}

/** [node] with [tag] attached when it is a scalar: a tag on a collection names its kind, which the collection already is. */
private fun tagged(node: YamlNode, tag: String?): YamlNode = if (tag != null && node is YamlScalarNode) node.copy(tag = tag) else node

/**
 * The text a double-quoted scalar encodes: its backslash escapes read as YAML reads them (`\"`, `\\`, `\/`, `\n`, `\t`, `\r`, `\0`, `\a`, `\b`,
 * `\e`, `\f`, `\v`, `\ `, `\N`, `\_`, `\L`, `\P`, `\xNN`, `\uNNNN`, `\UNNNNNNNN`). An escape YAML has no meaning for stays as written.
 */
internal fun unescapeDoubleQuoted(body: String): String {
    if (body.indexOf('\\') < 0) return body
    val out = StringBuilder(body.length)
    var i = 0
    while (i < body.length) {
        val c = body[i++]
        if (c != '\\' || i >= body.length) { out.append(c); continue }
        val e = body[i++]
        val simple = when (e) {
            '0' -> "\u0000"; 'a' -> "\u0007"; 'b' -> "\b"; 't' -> "\t"; 'n' -> "\n"; 'v' -> "\u000B"; 'f' -> "\u000C"; 'r' -> "\r"; 'e' -> "\u001B"
            ' ' -> " "; '"' -> "\""; '/' -> "/"; '\\' -> "\\"; 'N' -> "\u0085"; '_' -> "\u00A0"; 'L' -> "\u2028"; 'P' -> "\u2029"
            else -> null
        }
        if (simple != null) { out.append(simple); continue }
        val width = when (e) { 'x' -> 2; 'u' -> 4; 'U' -> 8; else -> 0 }
        val code = if (width > 0 && i + width <= body.length) body.substring(i, i + width).toIntOrNull(16) else null
        if (code != null && code in 0..0x10FFFF) {
            if (code <= 0xFFFF) out.append(code.toChar()) else { val v = code - 0x10000; out.append((0xD800 + (v shr 10)).toChar()).append((0xDC00 + (v and 0x3FF)).toChar()) }
            i += width
        } else out.append('\\').append(e)
    }
    return out.toString()
}

/**
 * Which chars of [text] lie inside a quoted scalar, the quotes included. A quote opens a scalar only where one can begin: at the start, or
 * after `-`, `:`, `,`, `[` or `{` (and the white space after them), so the apostrophe of `it's` opens nothing. A double-quoted scalar
 * closes at a quote no backslash escapes; a single-quoted one at a quote that is not doubled.
 */
internal fun quotedMask(text: CharSequence): BooleanArray {
    val inside = BooleanArray(text.length)
    var quote = '\u0000'
    var opens = true
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (quote != '\u0000') {
            inside[i] = true
            when {
                quote == '"' && c == '\\' && i + 1 < text.length -> { i++; inside[i] = true }
                quote == '\'' && c == '\'' && i + 1 < text.length && text[i + 1] == '\'' -> { i++; inside[i] = true }
                c == quote -> quote = '\u0000'
            }
        } else if (opens && (c == '"' || c == '\'')) {
            quote = c
            inside[i] = true
        }
        if (quote == '\u0000' && c != ' ' && c != '\t') opens = c == ':' || c == ',' || c == '[' || c == '{' || (c == '-' && (i == 0 || text[i - 1] == ' '))
        i++
    }
    return inside
}

/** Where the comment of [text] begins, or -1: a `#` that starts the text or follows white space, outside a quoted scalar. */
internal fun commentStart(text: String): Int {
    val inside = quotedMask(text)
    for (i in text.indices) if (text[i] == '#' && !inside[i] && (i == 0 || text[i - 1] == ' ' || text[i - 1] == '\t')) return i
    return -1
}

/** A `-` that begins a sequence entry: alone, or before white space (`-1` and `---` are text). */
internal fun isSequenceEntry(content: String): Boolean = content == "-" || content.startsWith("- ") || content.startsWith("-\t")

/** A document marker: [marker] (`---` or `...`) at the start of a line, alone or before a space. */
private fun isMarker(line: String, marker: String): Boolean = line.startsWith(marker) && (line.length == 3 || line[3] == ' ')

/**
 * The lines of the one document of a stream. A `---` that starts it (after comments, blank lines and `%` directives) is not text: what
 * follows it on its line is the document's first line. A `...` ends the document, and anything after that, but
 * blank lines, comments and more `...`, is a second document: a second `---`, or a line after the `...`. A second document is refused,
 * as PyYAML's `safe_load` refuses it ("expected a single document in the stream"), and not dropped.
 */
internal fun documentLines(all: List<String>): List<String> {
    var first = 0
    while (first < all.size && (all[first].isBlank() || all[first].startsWith("#") || all[first].startsWith("%"))) first++
    val explicit = first < all.size && isMarker(all[first], "---")
    val end = ((if (explicit) first + 1 else 0) until all.size).firstOrNull { isMarker(all[it], "---") || isMarker(all[it], "...") } ?: all.size
    for (i in end until all.size) require(all[i].isBlank() || all[i].startsWith("#") || isMarker(all[i], "...")) { "a second YAML document begins at line ${i + 1}" }
    if (!explicit && end == all.size) return all
    val lines = all.subList(0, end).toMutableList()
    if (explicit) {
        for (i in 0 until first) if (lines[i].startsWith("%")) lines[i] = ""
        lines[first] = lines[first].substring(3)
    }
    // the text before a marker ends in a line feed, which `lines()` shows as one empty line more
    if (end < all.size) lines.add("")
    return lines
}

/** What a block scalar's header says: `|` keeps the lines, `>` folds them; [indentation] is its digit (0 when it has none); [chomp] is `-` (strip), `+` (keep) or a space (clip). */
internal class BlockHeader(val folded: Boolean, val indentation: Int, val chomp: Char)

/** The header of a block scalar, `|` or `>` and then a digit and a chomping sign in either order, or null for any other text. */
internal fun blockScalarHeader(text: String): BlockHeader? {
    if (text.isEmpty() || text.length > 3 || (text[0] != '|' && text[0] != '>')) return null
    var indentation = 0
    var chomp = ' '
    for (i in 1 until text.length) {
        val c = text[i]
        when {
            c in '1'..'9' && indentation == 0 -> indentation = c - '0'
            (c == '-' || c == '+') && chomp == ' ' -> chomp = c
            else -> return null
        }
    }
    return BlockHeader(text[0] == '>', indentation, chomp)
}

/** The spaces a line begins with: a tab is not indentation. */
private fun blockIndentOf(line: String): Int = line.length - line.trimStart(' ').length

/** A line PyYAML counts as a break inside a block scalar of [indent]: nothing but spaces, and no more of them than the indent. */
private fun isBlockBlank(line: String, indent: Int): Boolean = line.length <= indent && line.all { it == ' ' }

/** Where the closing quote of the quoted scalar [text] is, or -1 while it is open: a single-quoted scalar doubles its quote, a double-quoted one escapes with a backslash. */
private fun quoteEnd(text: CharSequence, quote: Char): Int {
    var i = 1
    while (i < text.length) {
        val c = text[i]
        if (quote == '"') {
            if (c == '\\') i++ else if (c == '"') return i
        } else if (c == '\'') {
            if (i + 1 < text.length && text[i + 1] == '\'') i++ else return i
        }
        i++
    }
    return -1
}

/** A mapping key as YAML reads it: a quoted key (`"200":`, `'404':`) loses its quotes, as a quoted scalar does. */
val Series<Char>.yamlKey: String
    get() {
        val key = trim()
        return if (key.isQuoted('"')) unescapeDoubleQuoted(key.slice(1, key.size - 1).asString()) else if (key.isQuoted('\'')) key.slice(1, key.size - 1).asString().replace("''", "'") else key.asString()
    }

/** AST node types used by DescriptorFragments.describeYamlNode */
sealed interface YamlNode {
    val span: YamlSpan
    /** How many nodes the node is, an alias counted as the node it stands for: what reading it out in full (to JSON, say) comes to. */
    val weight: Long
    fun reify(
        nodeEvidence: MutableList<TypeEvidence> = mutableListOf(),
        rowVecCallback: (RowVec) -> Unit = {},
    ): Any?
}

data class YamlScalarNode(
    val value: Series<Char>?,
    override val span: YamlSpan,
    /** a block scalar's text: a string, whatever it looks like */
    val verbatim: Boolean = false,
    /** the tag that named this scalar (`!!str`, `!Foo`), which decides how its text reads; null for none */
    val tag: String? = null,
) : YamlNode {
    override val weight: Long get() = 1L

    override fun reify(
        nodeEvidence: MutableList<TypeEvidence>,
        rowVecCallback: (RowVec) -> Unit,
    ): Any? {
        val evidence = TypeEvidence.sample(value ?: "".toSeries())
        nodeEvidence.add(evidence)
        rowVecCallback(evidence.toRowVec())
        return if (verbatim) value?.asString() ?: "" else taggedScalar(tag, value)
    }
}

data class YamlSequenceNode(
    val items: Series<YamlNode>,
    override val span: YamlSpan,
) : YamlNode {
    override val weight: Long by lazy { 1L + items.toList().sumOf { it.weight } }

    override fun reify(
        nodeEvidence: MutableList<TypeEvidence>,
        rowVecCallback: (RowVec) -> Unit,
    ): Any? {
        val evidence = TypeEvidence.sample("[]".toSeries())
        nodeEvidence.add(evidence)
        rowVecCallback(evidence.toRowVec())
        return (items α { it.reify(nodeEvidence, rowVecCallback) }).toList()
    }
}

data class YamlMappingEntry(
    val key: Series<Char>,
    val value: YamlNode,
    val span: YamlSpan,
)

data class YamlMappingNode(
    val entries: Series<YamlMappingEntry>,
    override val span: YamlSpan,
) : YamlNode {
    override val weight: Long by lazy { 1L + entries.toList().sumOf { 1L + it.value.weight } }

    override fun reify(
        nodeEvidence: MutableList<TypeEvidence>,
        rowVecCallback: (RowVec) -> Unit,
    ): Any? {
        val evidence = TypeEvidence.sample("{}".toSeries())
        nodeEvidence.add(evidence)
        rowVecCallback(evidence.toRowVec())
        return entries.view.associate { it.key.yamlKey to it.value.reify(nodeEvidence, rowVecCallback) }
    }
}

data class YamlDocument(
    val root: YamlNode,
)

/**
 * The anchors a text has named so far, and what its aliases have cost. An alias is the node its anchor names, shared and not copied, so reading
 * a text is cheap whatever its aliases hold; reading the result out in full is not, and aliases that hold aliases double (20 levels of them are
 * 437 bytes of text and four million nodes). Each alias costs the [YamlNode.weight] of its node, and a text whose aliases cost more than
 * [LIMIT] in all is refused as the alias is read.
 */
class YamlAnchors {
    private val named = HashMap<String, YamlNode>()
    private var spent = 0L

    fun name(name: String, node: YamlNode) { named[name] = node }

    /** The node [name] names, paid for; null when no such anchor has been met. */
    fun alias(name: String): YamlNode? = named[name]?.also {
        spent += it.weight
        require(spent <= LIMIT) { "the aliases of this text expand to more than $LIMIT nodes" }
    }

    companion object {
        const val LIMIT = 1_000_000L
    }
}

/* ─── thin parser layer backed by confix Syntax.YAML.scan ─────────────── */

/** Parse YAML text to a plain Map — mirrors the old openapi/Yaml.kt API */
fun parse(text: String): Map<String, Any?> {
    val doc: YamlDocument = YamlParser.parse(text)
    return (doc.root.reify() as? Map<String, Any?>) ?: emptyMap()
}

class DirectYamlParser(val lines: List<String>, val anchors: YamlAnchors = YamlAnchors()) {
    var lineIdx = 0

    /** [lineNum] counts from 1, so it is also the index of the line after this one: a line is taken by `lineIdx = lineNum`, which moves past the blank and comment lines [peekLine] skipped to reach it. */
    data class LineInfo(val lineNum: Int, val indent: Int, val content: String)

    fun peekLine(): LineInfo? {
        var idx = lineIdx
        while (idx < lines.size) {
            val line = lines[idx]
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                idx++
                continue
            }
            val indent = line.length - line.trimStart().length
            return LineInfo(idx + 1, indent, commentStart(trimmed).let { if (it < 0) trimmed else trimmed.substring(0, it).trimEnd() })
        }
        return null
    }

    fun parseBlock(indent: Int, parentIndent: Int = -1): YamlNode {
        val first = peekLine() ?: return YamlScalarNode(null, lines.size j lines.size)
        val anchor = anchorOf(first.content)
        val afterAnchor = if (anchor == null) first.content else first.content.substring(anchor.length + 1).trim()
        val (tag, rest) = splitTag(afterAnchor)
        val node = when {
            // an anchor or a tag alone on its line names the node on the lines below it
            (anchor != null || tag != null) && rest.isEmpty() -> { lineIdx = first.lineNum; parseBlock(indent, parentIndent) }
            // `&a k: v` anchors the key, which this reader does not read: the line is read as it stands
            anchor != null && findColon(rest) >= 0 && !rest.startsWith("[") && !rest.startsWith("{") -> blockOf(first.copy(content = afterAnchor), parentIndent)
            else -> blockOf(first.copy(content = rest), parentIndent)
        }
        if (anchor != null) anchors.name(anchor, node)
        return tagged(node, tag)
    }

    /** The block that begins with [first], whose content may have lost an anchor that began it. */
    private fun blockOf(first: LineInfo, parentIndent: Int): YamlNode {
        if (isSequenceEntry(first.content)) {
            return parseSequence(first.indent)
        }
        aliasOf(first.content, first.lineNum)?.let { lineIdx = first.lineNum; return it }
        if (first.content.startsWith("[") || first.content.startsWith("{")) {
            lineIdx = first.lineNum
            return flowNode(first.content, first.lineNum)
        }
        // an explicit key begins a mapping though its line has no colon: `? key` and the `: value` under it
        if (findColon(first.content) >= 0 || first.content == "?" || first.content.startsWith("? ")) {
            return parseMapping(first.indent)
        }
        return parseScalar(parentIndent, first.content)
    }

    fun findColon(str: String): Int {
        val inside = quotedMask(str)
        for (i in str.indices) if (str[i] == ':' && !inside[i] && (i + 1 == str.length || str[i + 1].isWhitespace())) return i
        return -1
    }

    fun parseMapping(indent: Int): YamlNode {
        val startLine = lineIdx + 1
        val entries = mutableListOf<YamlMappingEntry>()
        val merged = mutableListOf<YamlMappingEntry>()
        var endLine = startLine
        
        while (true) {
            val line = peekLine() ?: break
            if (line.indent < indent) break
            if (line.indent > indent) {
                lineIdx = line.lineNum
                endLine = line.lineNum
                continue
            }
            lineIdx = line.lineNum
            endLine = line.lineNum
            val keyStr: String
            val valStr: String?
            if (line.content == "?" || line.content.startsWith("? ")) {
                // an explicit key: `? key` on this line, its value on a `: value` line at the same indent, or under it
                keyStr = splitTag(line.content.substring(1).trim()).second
                val next = peekLine()
                if (next != null && next.indent == indent && (next.content == ":" || next.content.startsWith(": "))) {
                    lineIdx = next.lineNum
                    endLine = next.lineNum
                    valStr = next.content.substring(1).trim()
                } else valStr = null
            } else {
                val colonIdx = findColon(line.content)
                if (colonIdx < 0) break
                keyStr = splitTag(line.content.substring(0, colonIdx).trim()).second
                valStr = line.content.substring(colonIdx + 1).trim()
            }

            val valAnchor = valStr?.let { anchorOf(it) }
            val afterAnchor = if (valStr == null || valAnchor == null) valStr else valStr.substring(valAnchor.length + 1).trim()
            val (valTag, valText) = if (afterAnchor == null) null to null else splitTag(afterAnchor)
            val alias = valText?.let { aliasOf(it, line.lineNum) }
            
            val keySeries = keyStr.toSeries()
            var valNode: YamlNode
            
            val header = valText?.let { blockScalarHeader(it) }
            if (valStr == null) {
                valNode = YamlScalarNode(null, line.lineNum j line.lineNum)
            } else if (alias != null) {
                valNode = alias
            } else if (header != null) {
                valNode = readBlockScalar(header, indent, line.lineNum)
                endLine = valNode.span.b
            } else if (!valText.isNullOrEmpty()) {
                valNode = if (valText.startsWith("[") || valText.startsWith("{")) flowNode(valText, line.lineNum) else continuedScalarNode(valText, indent, line.lineNum)
                endLine = valNode.span.b
            } else {
                val nextLine = peekLine()
                // a block sequence may sit at its key's own indent: `a:` and then `- x` in the same column
                if (nextLine != null && (nextLine.indent > indent || (nextLine.indent == indent && isSequenceEntry(nextLine.content)))) {
                    valNode = parseBlock(nextLine.indent, indent)
                    endLine = valNode.span.b
                } else {
                    valNode = YamlScalarNode(null, line.lineNum j line.lineNum)
                }
            }
            valNode = tagged(valNode, valTag)
            if (valAnchor != null) anchors.name(valAnchor, valNode)
            val sources = if (keyStr == "<<") mergeSources(valNode) else null
            if (sources != null) sources.reversed().forEach { merged.addAll(it.entries.toList()) }
            else entries.add(YamlMappingEntry(keySeries, valNode, line.lineNum j endLine))
        }
        return YamlMappingNode((merged + entries).toSeries(), startLine j endLine)
    }

    fun parseSequence(indent: Int): YamlNode {
        val startLine = lineIdx + 1
        val items = mutableListOf<YamlNode>()
        var endLine = startLine
        
        while (true) {
            val line = peekLine() ?: break
            if (line.indent < indent) break
            if (!isSequenceEntry(line.content)) break
            
            lineIdx = line.lineNum
            endLine = line.lineNum
            
            val rest0 = line.content.substring(1).trim()
            // the mapping of an item begins where its first key does: after the dash and the spaces that follow it (`-   key: v`)
            val itemIndent = indent + line.content.length - line.content.substring(1).trimStart().length
            val anchor = anchorOf(rest0)
            val afterAnchor0 = if (anchor != null) rest0.substring(anchor.length + 1).trim() else rest0
            val (tag, rest) = splitTag(afterAnchor0)
            val alias = aliasOf(rest, line.lineNum)
            val valNode: YamlNode
            
            val header = blockScalarHeader(rest)
            if (alias != null) {
                valNode = alias
            } else if (header != null) {
                valNode = readBlockScalar(header, indent, line.lineNum)
                endLine = valNode.span.b
            } else if (rest.isNotEmpty()) {
                val colonIdx = findColon(rest)
                // `- { name: id, in: query }` is a flow mapping item, not a block mapping whose key is `{ name`.
                if ((colonIdx >= 0 || isSequenceEntry(rest)) && !rest.startsWith("[") && !rest.startsWith("{")) {
                    val savedLines = lines.toMutableList()
                    val savedIdx = lineIdx
                    savedLines[savedIdx - 1] = " ".repeat(itemIndent) + rest
                    val parser = DirectYamlParser(savedLines, anchors)
                    parser.lineIdx = savedIdx - 1
                    valNode = parser.parseBlock(itemIndent)
                    lineIdx = parser.lineIdx
                    endLine = valNode.span.b
                } else {
                    valNode = if (rest.startsWith("[") || rest.startsWith("{")) flowNode(rest, line.lineNum) else continuedScalarNode(rest, indent, line.lineNum)
                }
                endLine = valNode.span.b
            } else {
                val nextLine = peekLine()
                if (nextLine != null && nextLine.indent > indent) {
                    valNode = parseBlock(nextLine.indent, indent)
                    endLine = valNode.span.b
                } else {
                    valNode = YamlScalarNode(null, line.lineNum j line.lineNum)
                }
            }
            if (anchor != null) anchors.name(anchor, valNode)
            items.add(tagged(valNode, tag))
        }
        return YamlSequenceNode(items.toSeries(), startLine j endLine)
    }

    /** The name of the anchor `&name` that begins [text], or null. */
    private fun anchorOf(text: String): String? = if (text.length > 1 && text[0] == '&') text.substring(1).takeWhile { !it.isWhitespace() } else null

    /** The node that the alias [text] (`*name`, and nothing else) names, as a node of line [lineNum]; null when [text] is no alias, or names no anchor met so far (it is text then, as before). */
    private fun aliasOf(text: String, lineNum: Int): YamlNode? {
        if (text.length < 2 || text[0] != '*') return null
        val node = anchors.alias(text.substring(1)) ?: return null
        val span = lineNum j lineNum
        return when (node) {
            is YamlScalarNode -> node.copy(span = span)
            is YamlSequenceNode -> node.copy(span = span)
            is YamlMappingNode -> node.copy(span = span)
        }
    }

    /** The mappings that the value of a merge key `<<` stands for: the mapping itself, or the mappings of a sequence of them; null for any other value. */
    private fun mergeSources(node: YamlNode): List<YamlMappingNode>? = when {
        node is YamlMappingNode -> listOf(node)
        node is YamlSequenceNode && node.items.toList().all { it is YamlMappingNode } -> node.items.toList().map { it as YamlMappingNode }
        else -> null
    }

    /**
     * The text of the block scalar that [header] begins on line [headerLine], in a collection indented [parentIndent]: the lines that are
     * blank or indented to the scalar's own indent, which its first line sets unless the header gives a digit. A literal keeps its
     * line breaks. A folded scalar turns the break between two lines that are not indented further into a space, and a blank line
     * into a break. As PyYAML reads them, a blank line is at most the indent in spaces and a line of more holds the rest of them.
     * The chomping sign decides the breaks at the end: clip keeps the last one, strip none, keep that one and every blank line after it.
     */
    internal fun readBlockScalar(header: BlockHeader, parentIndent: Int, headerLine: Int): YamlScalarNode {
        // a text that ends in a line feed splits into one empty line more than it holds
        val end = if (lines.isNotEmpty() && lines.last().isEmpty()) lines.size - 1 else lines.size
        val minIndent = parentIndent + 1
        var i = lineIdx
        var breaks = 0
        val indent: Int
        if (header.indentation > 0) {
            indent = minIndent + header.indentation - 1
            while (i < end && isBlockBlank(lines[i], indent)) { breaks++; i++ }
        } else {
            var widest = 0
            while (i < end && lines[i].all { it == ' ' }) { widest = maxOf(widest, lines[i].length); breaks++; i++ }
            if (i < end) widest = maxOf(widest, blockIndentOf(lines[i]))
            indent = maxOf(minIndent, widest)
        }
        val text = StringBuilder()
        var lineBreak = ""
        while (i < end && blockIndentOf(lines[i]) >= indent) {
            repeat(breaks) { text.append('\n') }
            val line = lines[i]
            text.append(line.substring(indent))
            lineBreak = if (i < lines.size - 1) "\n" else ""
            val plain = line[indent] != ' ' && line[indent] != '\t'
            i++
            breaks = 0
            while (i < end && isBlockBlank(lines[i], indent)) { breaks++; i++ }
            if (i >= end || blockIndentOf(lines[i]) < indent) break
            // PyYAML's own comment calls these folding rules ambiguous; this is the one it applies
            if (header.folded && plain && lines[i][indent] != ' ' && lines[i][indent] != '\t') { if (breaks == 0) text.append(' ') } else text.append(lineBreak)
        }
        if (header.chomp != '-') text.append(lineBreak)
        if (header.chomp == '+') repeat(breaks) { text.append('\n') }
        lineIdx = i
        return YamlScalarNode(text.toString().toSeries(), headerLine j i, verbatim = true)
    }

    /** [continuedScalar] as a node: it spans the lines it took. */
    private fun continuedScalarNode(first: String, indent: Int, lineNum: Int): YamlScalarNode {
        val text = continuedScalar(first, indent)
        return YamlScalarNode(text.toSeries(), lineNum j lineIdx)
    }

    /**
     * The flow collection, `[...]` or `{...}`, that begins with [first], the content of the line before [lineIdx]. It goes on over the lines
     * after it to the bracket that closes it, which are taken (`lineIdx` moves past them): a line joins the one before it by a space, a
     * blank line and a comment line are skipped, and so is the comment after a line's text. What follows the closing bracket is dropped.
     * A collection that the text does not close is refused, as PyYAML refuses it, and does not take the rest of the text for its items.
     */
    private fun flowNode(first: String, lineNum: Int): YamlNode {
        val text = StringBuilder()
        var piece = first
        var depth = 0
        while (true) {
            val inside = quotedMask(piece)
            for (i in piece.indices) {
                if (inside[i]) continue
                if (piece[i] == '[' || piece[i] == '{') depth++
                else if ((piece[i] == ']' || piece[i] == '}') && --depth == 0) {
                    val flow = text.append(piece.substring(0, i + 1)).toString().toSeries()
                    val span = lineNum j lineIdx
                    return if (flow[0] == '[') YamlSequenceNode(YamlParser.parseInlineSequence(flow, anchors), span) else YamlMappingNode(YamlParser.parseInlineMapping(flow, anchors), span)
                }
            }
            text.append(piece).append(' ')
            piece = ""
            while (piece.isEmpty()) {
                require(lineIdx < lines.size) { "the flow collection that begins on line $lineNum is never closed" }
                val next = lines[lineIdx++].trim()
                piece = commentStart(next).let { if (it < 0) next else next.substring(0, it).trimEnd() }
            }
        }
    }

    /**
     * The scalar that begins with [first] on the line before [lineIdx], in a collection indented [indent], with the lines that continue it,
     * which are taken (`lineIdx` moves past them). A plain scalar goes on over the lines indented further than [indent], up to a comment
     * line; a quoted one goes on to its closing quote, and what follows that is a comment. A break between two lines is a space and a
     * blank line is a break, the spaces at the ends of the lines go, and a backslash that ends a line of a double-quoted scalar takes
     * the break with it. As PyYAML reads them.
     */
    internal fun continuedScalar(first: String, indent: Int): String {
        val quote = if (first.startsWith("\"") || first.startsWith("'")) first[0] else ' '
        val text = StringBuilder(first)
        while (quote == ' ' || quoteEnd(text, quote) < 0) {
            var next = lineIdx
            var blanks = 0
            while (next < lines.size && lines[next].isBlank()) { blanks++; next++ }
            if (next >= lines.size) break
            val piece = lines[next].trim()
            if (quote == ' ' && (blockIndentOf(lines[next]) <= indent || piece.startsWith("#"))) break
            var backslashes = 0
            while (backslashes < text.length && text[text.length - 1 - backslashes] == '\\') backslashes++
            if (quote == '"' && backslashes % 2 == 1) text.setLength(text.length - 1)
            else text.append(if (blanks == 0) " " else "\n".repeat(blanks))
            text.append(if (quote == ' ') commentStart(piece).let { if (it < 0) piece else piece.substring(0, it).trimEnd() } else piece)
            lineIdx = next + 1
        }
        val end = if (quote == ' ') -1 else quoteEnd(text, quote)
        return if (end >= 0) text.substring(0, end + 1) else text.toString()
    }

    /**
     * The scalar that begins on the next line, in a collection indented [parentIndent] (-1 at the root): a plain or quoted scalar, which goes on
     * over the lines under it that are indented further than that collection, as a scalar after its key does ([continuedScalar]).
     */
    fun parseScalar(parentIndent: Int, content: String? = null): YamlNode {
        val startLine = lineIdx + 1
        val line = peekLine() ?: return YamlScalarNode(null, startLine j startLine)
        lineIdx = line.lineNum
        return continuedScalarNode(content ?: line.content, parentIndent, line.lineNum)
    }
}

object YamlParser {
    /** Parse a YAML string into a YamlNode AST, then wrap as YamlDocument */
    fun parse(text: String): YamlDocument {
        val lines = documentLines(text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').lines())
        val parser = DirectYamlParser(lines)
        val root = parser.parseBlock(0)
        return YamlDocument(root)
    }

    fun parse(src: Series<Char>): YamlDocument = parse(src.asString())

    fun reify(
        src: Series<Char>,
        nodeEvidence: MutableList<TypeEvidence> = mutableListOf(),
        rowVecCallback: (RowVec) -> Unit = {},
    ): Any? = parse(src.asString()).root.reify(nodeEvidence, rowVecCallback)

    fun reify(
        text: String,
        nodeEvidence: MutableList<TypeEvidence> = mutableListOf(),
        rowVecCallback: (RowVec) -> Unit = {},
    ): Any? = parse(text).root.reify(nodeEvidence, rowVecCallback)

    /** Parse a YAML inline flow sequence `[a, b, c]` into child YamlNodes. */
    internal fun parseInlineSequence(src: Series<Char>, anchors: YamlAnchors? = null): Series<YamlNode> {
        val items = mutableListOf<YamlNode>()
        val inside = quotedMask(src.asString())
        var start = 1
        val end = src.size - 1
        var depth = 0
        var i = start
        while (i <= end) {
            if (inside[i]) { i++; continue }
            when (src[i]) {
                '[', '{' -> depth++
                ']', '}' -> if (depth > 0) depth-- else { /* closing bracket of this seq */ }
                ',' -> if (depth == 0) {
                    items.add(parseInlineToken(src.slice(start, i), anchors, inSequence = true))
                    start = i + 1
                }
            }
            i++
        }
        if (start < end && src.slice(start, end).trimInlineWhitespace().size > 0) items.add(parseInlineToken(src.slice(start, end), anchors, inSequence = true))
        return items.toSeries()
    }

    internal fun parseInlineMapping(src: Series<Char>, anchors: YamlAnchors? = null): Series<YamlMappingEntry> {
        val entries = mutableListOf<YamlMappingEntry>()
        val inside = quotedMask(src.asString())
        var start = 1
        val end = src.size - 1
        var depth = 0
        var i = start
        while (i <= end) {
            if (inside[i]) { i++; continue }
            when (src[i]) {
                '[', '{' -> depth++
                ']', '}' -> if (depth > 0) depth--
                ',' -> if (depth == 0) {
                    (parseInlinePair(src.slice(start, i), anchors) ?: parseInlineKey(src.slice(start, i)))?.let { entries.add(it) }
                    start = i + 1
                }
            }
            i++
        }
        if (start < end) (parseInlinePair(src.slice(start, end), anchors) ?: parseInlineKey(src.slice(start, end)))?.let { entries.add(it) }
        return entries.toSeries()
    }

    private fun parseInlinePair(token: Series<Char>, anchors: YamlAnchors?): YamlMappingEntry? {
        val trimmed = token.trimInlineWhitespace()
        val colon = pairColon(trimmed.asString())
        if (colon < 0) return null
        val key = trimmed.slice(0, colon).trimInlineWhitespace()
        val value = parseInlineToken(trimmed.slice(colon + 1, trimmed.size), anchors)
        return YamlMappingEntry(splitTag(key.asString()).second.toSeries(), value, 1 j 1)
    }

    /** An item of a flow mapping that has no colon is a key with no value (`{a, b}`); an item with nothing in it is no item. */
    private fun parseInlineKey(token: Series<Char>): YamlMappingEntry? {
        val key = token.trimInlineWhitespace()
        return if (key.size == 0) null else YamlMappingEntry(key, YamlScalarNode(null, 1 j 1), 1 j 1)
    }

    /** The colon that ends the key of the flow item [t]: one outside quotes that white space or the end follows, or that follows the closing quote of a quoted key; -1 when there is none. */
    private fun pairColon(t: String): Int {
        val inside = quotedMask(t)
        for (i in t.indices) if (t[i] == ':' && !inside[i] && (i + 1 == t.length || t[i + 1] == ' ' || (i > 0 && inside[i - 1]))) return i
        return -1
    }

    /** An item of a flow collection: a collection, or a scalar; in a sequence, `key: value` is a mapping of that one pair. */
    private fun parseInlineToken(token: Series<Char>, anchors: YamlAnchors?, inSequence: Boolean = false): YamlNode {
        val t = token.trimInlineWhitespace()
        if (t.size == 0) return YamlScalarNode(null, 1 j 1)
        return when (t[0]) {
            '[' -> YamlSequenceNode(parseInlineSequence(t, anchors), 1 j 1)
            '{' -> YamlMappingNode(parseInlineMapping(t, anchors), 1 j 1)
            '*' -> anchors?.alias(t.asString().substring(1)) ?: YamlScalarNode(t, 1 j 1)
            '!' -> { val (tag, rest) = splitTag(t.asString()); tagged(parseInlineToken(rest.toSeries().trimInlineWhitespace(), anchors, inSequence), tag) }
            else -> (if (inSequence) parseInlinePair(t, anchors) else null)?.let { YamlMappingNode(listOf(it).toSeries(), 1 j 1) } ?: YamlScalarNode(t, 1 j 1)
        }
    }

    private fun Series<Char>.trimInlineWhitespace(): Series<Char> {
        var s = 0; var e = size
        while (s < e && (this[s] == ' ' || this[s] == '\t')) s++
        while (e > s && (this[e - 1] == ' ' || this[e - 1] == '\t')) e--
        return if (s == 0 && e == size) this else slice(s, e)
    }
}
