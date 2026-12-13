package borg.trikeshed.mlir

import java.io.File
import java.lang.classfile.ClassFile
import java.lang.constant.ClassDesc

val CLASS = Regex("""^\s*kir\.class @(?:"([^"]+)"|([^\s"]+)) \[(.*)\] \{$""")
val FIELD = Regex("""^\s*kir\.field "([^"]+)" : !kir\.type<"(.*?)">( static)?( \{(capture, )?(?:enum_entry, )?(?:carrier = !kir\.type<"(.*)">)?(?:, )?(final)?\})?$""")
/** Every function of the module by callee name: the class (or facade) it is emitted in. */
val OWNER = HashMap<String, KClass>()
val UNSIGNED = setOf("kotlin.UByte", "kotlin.UShort", "kotlin.UInt", "kotlin.ULong", "kotlin.UByteArray", "kotlin.UShortArray", "kotlin.UIntArray", "kotlin.ULongArray")
/** Every kir.class with a JVM name, by its Kotlin name. */
val CLASSES = HashMap<String, KClass>()
/** A companion whose fields are its outer class's statics on the JVM: the outer class's internal name (an interface keeps them). */
val HOIST = HashMap<String, String>()
/** interface companions whose fields are their own statics */
val selfHoisted = HashSet<String>()
val OBJ = Regex("""^\s*%(\S+) = kir\.object "([^"]+)" :""")

/** The class and static field a module object's instance is read from: INSTANCE on itself, or Companion on its outer class. */
fun instanceOf(n: String): Pair<String, String>? {
    val k = CLASSES[n] ?: return null
    if (k.kind != "OBJECT") return null
    if (WHY.containsKey("$n.<init>()") || "$n.<init>()" !in k.funcs) return null
    val outer = CLASSES[n.substringBeforeLast('.')]
    return if (k.companion && outer != null) outer.internal!! to n.substringAfterLast('.') else k.internal!! to "INSTANCE"
}

/** The functions not emitted, and why. */
val WHY = HashMap<String, String>()

val FACADEATTR = Regex("""facade = "([^"]+)"""")
val CLASSEND = Regex("""^\s*\}( \{(.*)\})?$""")
val CLASSKIND = Regex("""(?:^|, )kind = "([A-Z_]+)"""")
val SUPERCLASS = Regex("""(?:^|, )superclass = "([^"]+)"""")
/** A bounds list entry, `"T of f: kotlin.Comparable"`. */
val BOUND = Regex(""""((?:[^"\\]|\\.)*): ((?:[^"\\]|\\.)*)"""")
/** Each bounded type parameter of the module, by its rendered name: its erased bound. */
val BOUNDS = HashMap<String, String>()
/** The function whose signature or body is being lowered: its name and its own header's bounds. Overloads share the rendered
 *  names of their type parameters (`T of f`), so for that function its header decides: a parameter it leaves unbounded is Object. */
var SCOPE: Pair<String, Map<String, String>>? = null
fun <R> scoped(fl0: String, callee: String, body: () -> R): R {
    val own = HashMap<String, String>()
    fl0.substringAfter("bounds = [", "").takeIf { it.isNotEmpty() }?.let { b -> BOUND.findAll(b.substringBefore(']')).forEach { own[it.groupValues[1]] = it.groupValues[2] } }
    val saved = SCOPE; SCOPE = callee.substringBefore('(') to own
    try { return body() } finally { SCOPE = saved }
}

/** A kir.class: its Kotlin name, its JVM internal name (null for a local or anonymous class), its kind, supertypes and fields. */
class KClass(val name: String, val internal: String?, val supertypes: List<String>) {
    var kind = "CLASS"
    var superclass: String? = null
    var companion = false
    /** open or abstract (a sealed class too): not final; access its visibility when not public */
    var open = false
    var abstract = false
    var access: String? = null
    /** a local class's capture fields (package-private, as K2 writes them) */
    val captures = HashSet<String>()
    var value = false
    val fields = ArrayList<Triple<String, String, Boolean>>()
    /** the fields written once, at construction */
    val finals = HashSet<String>()
    /** a facade's public statics (the rest are private) */
    val publicStatics = HashSet<String>()
    /** an enum class's entries, its public static final fields */
    val enumEntries = HashSet<String>()
    /** Its member functions' lines, header to closing brace, by callee name. */
    val funcs = LinkedHashMap<String, List<String>>()
    /** The fields of a value-class type, stored as their carrier. */
    val carried = HashSet<String>()
}

/** The kir.classes of a kir text, nested ones named `Outer$Inner` after their enclosing class. */
fun classesOf(lines: List<String>): List<KClass> {
    val all = ArrayList<KClass>()
    for (l in lines) l.substringAfter("bounds = [", "").takeIf { it.isNotEmpty() }?.let { b -> BOUND.findAll(b.substringBefore(']')).forEach { BOUNDS[it.groupValues[1]] = it.groupValues[2] } }
    // the open regions: a class, or any other op's region (null)
    val open = ArrayList<KClass?>()
    val facades = HashMap<String, KClass>()
    var cap: MutableList<String>? = null
    var capDepth = 0
    for (l0 in lines) { val l = cellField(l0)
        if (cap != null) cap.add(l)
        val fm = if (cap == null) FUNC.find(l) else null
        if (fm != null && open.lastOrNull() != null) {
            cap = arrayListOf(l); capDepth = open.size
            open.last()!!.funcs[unescape(fm.groupValues[1].trim('"'))] = cap
        } else if (fm != null && open.all { it == null }) {
            // a top-level function: a static of its file facade, a class of kind FACADE named by its package
            val fac = FACADEATTR.find(fm.groupValues[4])?.groupValues?.get(1)
            if (fac != null) {
                val k = facades.getOrPut(fac) { KClass(fac.substringBeforeLast('/').replace('/', '.'), fac, emptyList()).also { it.kind = "FACADE"; all.add(it) } }
                cap = arrayListOf(l); capDepth = open.size
                k.funcs[unescape(fm.groupValues[1].trim('"'))] = cap
                open.add(null); continue
            }
        }
        STATICDECL.find(l)?.let { sm -> val fac = Regex("""facade = "([^"]+)"""").find(sm.groupValues[3])!!.groupValues[1]
            val k = facades.getOrPut(fac) { KClass(fac.substringBeforeLast('/').replace('/', '.'), fac, emptyList()).also { it.kind = "FACADE"; all.add(it) } }
            val fq = sm.groupValues[1]; val simple = fq.substringAfterLast('.'); val t = sm.groupValues[2].removePrefix("!kir.type<\"").removeSuffix("\">").replace("\\\"", "\"")
            k.fields.add(Triple(simple, t, true))
            if (Regex("""(^|, )final(,|$)""").containsMatchIn(sm.groupValues[3])) k.finals.add(simple)
            if (!sm.groupValues[3].contains("access = ")) k.publicStatics.add(simple)
            STATICS[fq] = k to t
        }
        val c = CLASS.find(l)
        if (c != null) {
            val outer = open.lastOrNull { it != null }
            val n = unescape(c.groupValues[1].ifEmpty { c.groupValues[2] })
            val internal = when {
                n.contains("<") -> null
                outer == null -> n.replace('.', '/')
                outer.internal == null -> null
                else -> outer.internal + "$" + n.removePrefix(outer.name + ".")
            }
            val k = KClass(n, internal, splitTop(c.groupValues[3]).map { it.trim().removeSurrounding("\"") })
            all.add(k); open.add(k); continue
        }
        val top = open.lastOrNull()
        if (top != null) FIELD.find(l)?.let { m -> if (m.groupValues[5].isNotEmpty()) top.captures.add(m.groupValues[1]); if (m.groupValues[6].isNotEmpty()) { top.carried.add(m.groupValues[1]); OUTERVALUE[m.groupValues[2].removeSuffix("?").substringBefore('<').trim()] = m.groupValues[6] }; if (m.groupValues[7].isNotEmpty()) top.finals.add(m.groupValues[1])
            // an enum's statics: its entries (public), $VALUES and $ENTRIES (private, synthetic), each read through STATICS
            if (l.contains("enum_entry") || (m.groupValues[3].isNotEmpty() && (m.groupValues[1] == "\$VALUES" || m.groupValues[1] == "\$ENTRIES"))) {
                if (l.contains("enum_entry")) top.enumEntries.add(m.groupValues[1]); STATICS[top.name + "." + m.groupValues[1]] = top to m.groupValues[2].replace("\\\"", "\"") }
            top.fields.add(Triple(m.groupValues[1], m.groupValues[6].ifEmpty { m.groupValues[2] }.replace("\\\"", "\""), m.groupValues[3].isNotEmpty())) }
        val opens = l.count { it == '{' }; val closes = l.count { it == '}' }
        if (closes > opens) {
            val e = CLASSEND.find(l)
            val k = open.removeAt(open.lastIndex)
            if (cap != null && open.size == capDepth) cap = null
            val ad = e?.groupValues?.get(2)?.replace(Regex("""bounds = \[[^\]]*\]"""), "")
            val kd = ad?.let { CLASSKIND.find(it) }
            if (k != null && kd != null) { val flags = ad.split(", ").map { it.trim() }.toSet()
                k.kind = kd.groupValues[1]; k.superclass = SUPERCLASS.find(ad)?.groupValues?.get(1)
                k.open = "open" in flags || "abstract" in flags; k.abstract = "abstract" in flags; k.access = Regex("""access = "([^"]*)"""").find(ad)?.groupValues?.get(1)
                k.companion = "companion" in flags; k.value = "value" in flags }
        } else if (opens > closes && c == null) repeat(opens - closes) { open.add(null) }
    }
    return all
}

/** An MLIR string's text: its \XX escapes (the bytes of UTF-8 past ASCII) decoded. */
fun unescape(s: String): String {
    if (!s.contains('\\')) return s
    val b = java.io.ByteArrayOutputStream(); var i = 0
    while (i < s.length) {
        if (s[i] == '\\' && i + 2 < s.length && s.substring(i + 1, i + 3).all { it.isLetterOrDigit() }) { b.write(s.substring(i + 1, i + 3).toInt(16)); i += 3 }
        else { b.write(s.substring(i, i + 1).toByteArray()); i++ }
    }
    return b.toString(Charsets.UTF_8)
}

/** A comma list split at its top level only (a generic's commas stay inside its type). */
fun splitTop(s: String): List<String> {
    val out = ArrayList<String>(); var d = 0; var st = 0
    for ((i, ch) in s.withIndex()) when (ch) {
        '<', '[' -> d++
        '>', ']' -> d--
        ',' -> if (d == 0) { out.add(s.substring(st, i)); st = i + 1 }
    }
    if (s.substring(st).isNotBlank()) out.add(s.substring(st))
    return out
}

/** The Kotlin built-ins the JVM names otherwise. */
val JVMNAME: Map<String, String> = HashMap<String, String>().apply {
    put("kotlin.Any", "java/lang/Object"); put("kotlin.Nothing", "java/lang/Void"); put("kotlin.String", "java/lang/String"); put("kotlin.CharSequence", "java/lang/CharSequence")
    put("kotlin.Throwable", "java/lang/Throwable"); put("kotlin.Number", "java/lang/Number"); put("kotlin.Comparable", "java/lang/Comparable")
    put("kotlin.Enum", "java/lang/Enum"); put("kotlin.Annotation", "java/lang/annotation/Annotation")
    for (n in listOf("Iterable" to "java/lang/Iterable", "Iterator" to "java/util/Iterator", "List" to "java/util/List", "Set" to "java/util/Set",
        "Map" to "java/util/Map", "Collection" to "java/util/Collection", "ListIterator" to "java/util/ListIterator", "Map.Entry" to "java/util/Map\$Entry")) {
        put("kotlin.collections.${n.first}", n.second); put("kotlin.collections.Mutable${n.first}", n.second)
    }
    put("kotlin.collections.MutableMap.MutableEntry", "java/util/Map\$Entry")
}

/** The read-only Kotlin collections: a class implementing one is marked KMappedMarker. */
val READONLY: Set<String> = listOf("Iterable", "Iterator", "Collection", "List", "Set", "Map", "ListIterator", "Map.Entry").mapTo(HashSet()) { "kotlin.collections.$it" }

/** The JVM descriptors of the Kotlin primitives, and of their boxes when nullable; the unsigned ones are their signed carriers. */
val PRIMDESC: Map<String, Pair<String, String>> = mapOf(
    "kotlin.Int" to ("I" to "Ljava/lang/Integer;"), "kotlin.Long" to ("J" to "Ljava/lang/Long;"), "kotlin.Boolean" to ("Z" to "Ljava/lang/Boolean;"),
    "kotlin.Short" to ("S" to "Ljava/lang/Short;"), "kotlin.Byte" to ("B" to "Ljava/lang/Byte;"), "kotlin.Char" to ("C" to "Ljava/lang/Character;"),
    "kotlin.Float" to ("F" to "Ljava/lang/Float;"), "kotlin.Double" to ("D" to "Ljava/lang/Double;"),
    "kotlin.UInt" to ("I" to "Lkotlin/UInt;"), "kotlin.ULong" to ("J" to "Lkotlin/ULong;"), "kotlin.UShort" to ("S" to "Lkotlin/UShort;"), "kotlin.UByte" to ("B" to "Lkotlin/UByte;"),
)

/** A Kotlin class name as a JVM internal name: a class of this module by its own, else packages lower case and classes after. */
fun internalOf(n: String, known: Map<String, String>): String {
    known[n]?.let { return it }
    JVMNAME[n]?.let { return it }
    if (Regex("""kotlin\.Function\d+""").matches(n)) return "kotlin/jvm/functions/" + n.removePrefix("kotlin.")
    // a suspend function type is the function of one more parameter (its continuation) on the JVM
    Regex("""kotlin\.coroutines\.SuspendFunction(\d+)""").matchEntire(n)?.let { return "kotlin/jvm/functions/Function" + (it.groupValues[1].toInt() + 1) }
    val parts = n.split('.')
    val first = parts.indexOfFirst { it.first().isUpperCase() }.let { if (it < 0) parts.lastIndex else it }
    return parts.subList(0, first).joinToString("/") + (if (first > 0) "/" else "") + parts.subList(first, parts.size).joinToString("$")
}

/** A rendered Kotlin type as a JVM field descriptor: annotations dropped, generics erased, a type parameter its bound Object. */
fun descOf(t0: String, known: Map<String, String>): String {
    val t = t0.replace(Regex("""@\[[^\]]*\] """), "").trim()
    val nullable = t.endsWith("?")
    val bare = t.removeSuffix("?")
    if (Regex("""^[^\s<]+ of .*""").matches(bare)) SCOPE?.let { (f, own) -> if (bare.substringAfter(" of ") == f) return own[bare]?.let { descOf(it, known) } ?: "Ljava/lang/Object;" }
    if (Regex("""^[^\s<]+ of .*""").matches(bare)) return BOUNDS[bare]?.let { descOf(it, known) } ?: "Ljava/lang/Object;"
    val head = bare.substringBefore('<')
    PRIMDESC[head]?.let { return if (nullable) it.second else it.first }
    val arrays = mapOf("kotlin.IntArray" to "[I", "kotlin.LongArray" to "[J", "kotlin.ByteArray" to "[B", "kotlin.ShortArray" to "[S",
        "kotlin.CharArray" to "[C", "kotlin.BooleanArray" to "[Z", "kotlin.FloatArray" to "[F", "kotlin.DoubleArray" to "[D",
        "kotlin.UIntArray" to "[I", "kotlin.ULongArray" to "[J", "kotlin.UByteArray" to "[B", "kotlin.UShortArray" to "[S")
    arrays[head]?.let { return it }
    if (head == "kotlin.Array") {
        val arg = splitTop(bare.substringAfter('<').removeSuffix(">")).first().trim().removePrefix("out ").removePrefix("in ")
        val d = descOf(if (arg == "*") "kotlin.Any?" else arg, known)
        return "[" + (if (d.length == 1) PRIMDESC.values.first { it.first == d }.second else d)
    }
    return "L" + internalOf(head, known) + ";"
}

/**
 * The JVM backend's class shells: each named kir.class as a class file with its kind, superclass, interfaces and fields (no
 * methods yet).  With a reference classpath on the system loader, each shell is checked against the class K2 made of the same
 * name: its superclass, its interfaces, and every field kir declares, by name and descriptor.
 *
 * Usage: KirClassesKt <kir file> <output dir> [diff]
 */
fun main(args: Array<String>) {
    val classes = classesOf(rowsOf(funcRefs(entries(File(args[0]).readText().lines()))))
    val out = File(args[1])
    val known = classes.filter { it.internal != null }.associate { it.name to it.internal!! }
    // the stack maps' class hierarchy: this module's classes as kir declares them, then the class path for the rest
    val byInternal = classes.filter { it.internal != null }.associateBy { it.internal!! }
    val cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(java.lang.classfile.ClassHierarchyResolver { cd ->
        if (COUNTERS != null && cd.descriptorString() == "L$COUNTERS;") java.lang.classfile.ClassHierarchyResolver.ClassHierarchyInfo.ofClass(ClassDesc.of("java.lang.Thread")) else
        byInternal[cd.descriptorString().removePrefix("L").removeSuffix(";")]?.let { k ->
            if (k.kind == "INTERFACE") java.lang.classfile.ClassHierarchyResolver.ClassHierarchyInfo.ofInterface()
            else java.lang.classfile.ClassHierarchyResolver.ClassHierarchyInfo.ofClass(java.lang.constant.ClassDesc.ofInternalName(
                k.superclass?.let { internalOf(it, known) } ?: "java/lang/Object")) } }
        .orElse(java.lang.classfile.ClassHierarchyResolver.defaultResolver())))
    var emitted = 0; var verifyErrors = 0; var lambdaBodies = 0
    val skippedMembers = LinkedHashMap<String, Int>()
    val emittedMembers = LinkedHashMap<KClass, MutableList<Pair<String, String>>>()
    val built = LinkedHashMap<KClass, ByteArray>()
    // a companion object's fields are the outer class's statics on the JVM (the companion keeps none)
    val hoisted = HashMap<String, List<Triple<String, String, Boolean>>>()
    for (k in classes) if (k.internal != null) CLASSES[k.name] = k
    for (k in classes) if (k.companion && k.internal != null) {
        val outer = CLASSES[k.name.substringBeforeLast('.')]
        // an interface's companion keeps its fields itself, as private statics (an interface holds no private field)
        if (outer == null || outer.kind == "INTERFACE") { if (k.fields.isEmpty() || k.fields.any { it.third }) continue
            HOIST[k.name] = k.internal; hoisted[k.name] = k.fields.map { Triple(it.first, it.second, true) }; selfHoisted.add(k.name); continue }
        HOIST[k.name] = outer.internal!!
        hoisted[outer.name] = k.fields.map { Triple(it.first, it.second, true) }
    }
    for (k in classes) if (k.internal != null) for (n in k.funcs.keys) OWNER[n] = k
    // the private functions another class calls: each owner gives them a synthetic access$ accessor (the JVM refuses the call)
    fun scanAccess(k: KClass, ls: List<String>, depth: Int = 0) { if (depth > 32) return
        for (l in ls) { CALL.find(l)?.let { m -> val n = unescape(m.groupValues[2]); val o = OWNER[n]
                if (o != null && o !== k && isPrivate(o.funcs.getValue(n))) ACCESS.getOrPut(o) { LinkedHashSet() }.add(n) }
            DEFER.find(l)?.let { d -> ROWS[d.groupValues[2]]?.let { scanAccess(k, it.lines, depth + 1) } } } }
    for (k in classes) if (k.internal != null) for (fl in k.funcs.values) scanAccess(k, fl)
    // the emittable functions, a greatest fixed point: each is assumed emittable until its own body or a callee says otherwise
    val why = WHY
    System.getenv("KIRWHY")?.let { w -> Runtime.getRuntime().addShutdownHook(Thread { println("why $w: " + why[w])
        // the callees (its deferred rows' included) that are not emitted, each with its reason
        fun walk(ls: List<String>, depth: Int) { if (depth > 32) return
            for (l in ls) { CALL.find(l)?.let { val n = unescape(it.groupValues[2]); why[n]?.let { r -> println("why-callee $n: $r") } }
                DEFER.find(l)?.let { d -> ROWS[d.groupValues[2]]?.let { walk(it.lines, depth + 1) } } } }
        OWNER[w]?.funcs?.get(w)?.let { walk(it, 0) } }) }
    do {
        var changed = false
        for (k in classes) if (k.internal != null) for ((callee, fl) in k.funcs) if (callee !in why) {
            memberProblem(k, callee, fl, known)?.let { why[callee] = it; changed = true }
        }
    } while (changed)
    System.getenv("KIRWHYR")?.let { r -> why.filterValues { it.startsWith(r) }.keys.forEach { println("whyr $it") } }
    // KIRROOT: each function the chain blocks, by the root reasons beneath it (a function counted once per root reason)
    if (System.getenv("KIRROOT") != null) {
        val tally = HashMap<String, Int>()
        fun callees(ls: List<String>, acc: MutableSet<String>, depth: Int = 0) { if (depth > 32) return
            for (l in ls) { CALL.find(l)?.let { acc.add(unescape(it.groupValues[2])) }; DEFER.find(l)?.let { d -> ROWS[d.groupValues[2]]?.let { callees(it.lines, acc, depth + 1) } } } }
        for ((f, r) in why) if (r == "calls a function not emitted") {
            val seen = HashSet<String>(); val roots = HashSet<String>(); val todo = ArrayDeque(listOf(f))
            while (todo.isNotEmpty()) { val g = todo.removeFirst(); if (!seen.add(g)) continue
                val gl = OWNER[g]?.funcs?.get(g) ?: continue
                val cs = HashSet<String>(); callees(gl, cs)
                for (n in cs) { val rn = why[n] ?: continue; if (rn == "calls a function not emitted") todo.add(n) else roots.add(rn) } }
            for (rt in roots) tally.merge(rt, 1, Int::plus)
        }
        tally.entries.sortedByDescending { it.value }.take(25).forEach { println("root ${it.value} ${it.key.take(150)}") }
    }
    for (k in classes) {
        val internal = k.internal ?: continue
        val sup = k.superclass?.let { internalOf(it, known) } ?: "java/lang/Object"
        val heads = k.supertypes.map { it.substringBefore('<').trim() }
        // a class over a read-only Kotlin collection carries the KMappedMarker K2 adds, which tells it from a mutable one
        val mapped = k.kind != "INTERFACE" && heads.any { it in READONLY }
        val ifaces = heads.map { internalOf(it, known) }.filter { it != sup && it != "java/lang/Object" } +
            (if (mapped) listOf("kotlin/jvm/internal/markers/KMappedMarker") else emptyList())
        val fields = (if (k.name in HOIST) emptyList() else k.fields) + hoisted[k.name].orEmpty()
        // the singletons this class holds: its own INSTANCE (an object), its companion's (an outer class)
        val holds = listOfNotNull(instanceOf(k.name)?.takeIf { it.first == internal }?.let { k.name }, classes.firstOrNull { it.companion && it.name.substringBeforeLast('.') == k.name }?.name?.takeIf { instanceOf(it) != null })
        val bytes0 = cf.build(ClassDesc.ofInternalName(internal)) { b ->
            val abstractClass = k.kind == "CLASS" && (k.abstract || k.funcs.values.any(::isAbstract))
            // final unless open, abstract or an interface; a private class is package-private (internal is public on the JVM)
            val finalClass = k.kind != "INTERFACE" && !k.open && !abstractClass
            b.withFlags((if (k.access == "private") 0 else ClassFile.ACC_PUBLIC) or (if (finalClass && k.kind != "FACADE") ClassFile.ACC_FINAL else 0) or (if (k.kind == "INTERFACE") ClassFile.ACC_INTERFACE or ClassFile.ACC_ABSTRACT else ClassFile.ACC_SUPER) or (if (k.kind == "FACADE") ClassFile.ACC_FINAL else 0) or (if (abstractClass) ClassFile.ACC_ABSTRACT else 0))
            if (k.kind == "ENUM_CLASS") b.withFlags(ClassFile.ACC_PUBLIC or ClassFile.ACC_FINAL or ClassFile.ACC_SUPER or ClassFile.ACC_ENUM)
            b.withSuperclass(ClassDesc.ofInternalName(sup))
            b.withInterfaceSymbols(ifaces.map { ClassDesc.ofInternalName(it) })
            // a hoisted companion field is written by the companion's constructor, so it is package-visible, not private
            for ((n, t, st) in fields)
                if (k.kind == "ENUM_CLASS" && st) b.withField(n, ClassDesc.ofDescriptor(descOf(t, known)), ClassFile.ACC_STATIC or ClassFile.ACC_FINAL or
                    (if (n in k.enumEntries) ClassFile.ACC_PUBLIC or ClassFile.ACC_ENUM else ClassFile.ACC_PRIVATE or ClassFile.ACC_SYNTHETIC))
                else b.withField(n, ClassDesc.ofDescriptor(descOf(t, known)), (if ((st && k.name !in selfHoisted && hoisted[k.name]?.any { it.first == n } == true) || n in k.captures) 0 else ClassFile.ACC_PRIVATE) or (if (st) ClassFile.ACC_STATIC else 0) or (if (n in k.finals && (!st || k.kind == "FACADE")) ClassFile.ACC_FINAL else 0))
            for (h in holds) b.withField(instanceOf(h)!!.second, ClassDesc.ofInternalName(CLASSES.getValue(h).internal!!),
                ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC or ClassFile.ACC_FINAL)
            // a companion builds itself, into its synthetic $$INSTANCE (its constructor is private); its outer class copies that
            val outerKind = CLASSES[k.name.substringBeforeLast('.')]?.kind
            val selfBuilt = k.companion && outerKind == "INTERFACE" && instanceOf(k.name) != null
            // a class's companion (or nested object held by it) is built by its outer class through a synthetic public constructor
            val marked = k.kind == "OBJECT" && !selfBuilt && instanceOf(k.name)?.first != internal && instanceOf(k.name) != null
            val marker = "(Lkotlin/jvm/internal/DefaultConstructorMarker;)V"
            if (marked) b.withMethodBody("<init>", java.lang.constant.MethodTypeDesc.ofDescriptor(marker), ClassFile.ACC_PUBLIC or ClassFile.ACC_SYNTHETIC) { c ->
                c.aload(0); c.invokespecial(ClassDesc.ofInternalName(internal), "<init>", java.lang.constant.MethodTypeDesc.ofDescriptor("()V")); c.return_() }
            if (selfBuilt) b.withField("\$\$INSTANCE", ClassDesc.ofInternalName(internal), ClassFile.ACC_STATIC or ClassFile.ACC_FINAL or ClassFile.ACC_SYNTHETIC)
            // <clinit>: an object's INSTANCE built by its constructor; a companion's read from its $$INSTANCE
            if (holds.isNotEmpty() || selfBuilt) b.withMethodBody("<clinit>", java.lang.constant.MethodTypeDesc.ofDescriptor("()V"), ClassFile.ACC_STATIC) { c ->
                val me = ClassDesc.ofInternalName(internal)
                if (selfBuilt) { c.new_(me); c.dup(); c.invokespecial(me, "<init>", java.lang.constant.MethodTypeDesc.ofDescriptor("()V")); c.putstatic(me, "\$\$INSTANCE", me) }
                for (h in holds) { val hc = ClassDesc.ofInternalName(CLASSES.getValue(h).internal!!)
                    if (h == k.name) { c.new_(hc); c.dup(); c.invokespecial(hc, "<init>", java.lang.constant.MethodTypeDesc.ofDescriptor("()V")) }
                    else if (k.kind == "INTERFACE") c.getstatic(hc, "\$\$INSTANCE", hc)
                    else { c.new_(hc); c.dup(); c.aconst_null(); c.invokespecial(hc, "<init>", java.lang.constant.MethodTypeDesc.ofDescriptor("(Lkotlin/jvm/internal/DefaultConstructorMarker;)V")) }
                    c.putstatic(me, instanceOf(h)!!.second, hc) }
                c.return_()
            }
            // a bridge for each overridden member whose erased descriptor differs: its arguments as ours, our result as its
            fun bridges(sig: Pair<String, String>, fl: List<String>) {
                val bridged = emittedMembers.getOrPut(k) { ArrayList() }.filter { it.first == sig.first }.map { it.second }.toHashSet()
                for (o in overridden(fl)) { val ok = OWNER[o]
                    // a library member (kotlin.Comparable.compareTo is java.lang.Comparable's): its erased descriptor from the classpath
                    val od = if (ok != null) rawSig(ok, o, ok.funcs.getValue(o), known).second else run {
                        val on = o.substringBefore('(').substringBeforeLast('.'); val mn = o.substringBefore('(').substringAfterLast('.')
                        if (mn.startsWith("<") || on in READONLY) return@run null
                        val lc = try { Class.forName(internalOf(on, known).replace('/', '.'), false, ClassLoader.getSystemClassLoader()) } catch (e: Throwable) { null } ?: return@run null
                        try { lc.methods.filter { it.name == mn && !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.parameterCount == paramDescs(sig.second).size }
                            .singleOrNull()?.let { java.lang.invoke.MethodType.methodType(it.returnType, it.parameterTypes).toMethodDescriptorString() } } catch (e: LinkageError) { null } } ?: continue
                    if (od == sig.second || !bridged.add(od)) continue
                    b.withMethodBody(sig.first, java.lang.constant.MethodTypeDesc.ofDescriptor(od), ClassFile.ACC_PUBLIC or ClassFile.ACC_SYNTHETIC or ClassFile.ACC_BRIDGE) { c ->
                        val e = MemberEmitter(c, k, fl, known); c.aload(0); var sl = 1
                        val ours = paramDescs(sig.second)
                        for ((i, d) in paramDescs(od).withIndex()) { when (stackKind(d)) { 'I' -> c.iload(sl); 'J' -> c.lload(sl); 'F' -> c.fload(sl); 'D' -> c.dload(sl); else -> c.aload(sl) }
                            sl += if (stackKind(d) == 'J' || stackKind(d) == 'D') 2 else 1; e.coerce(d, ours[i]) }
                        if (k.kind == "INTERFACE") c.invokeinterface(ClassDesc.ofInternalName(internal), sig.first, java.lang.constant.MethodTypeDesc.ofDescriptor(sig.second))
                        else c.invokevirtual(ClassDesc.ofInternalName(internal), sig.first, java.lang.constant.MethodTypeDesc.ofDescriptor(sig.second))
                        val rd = od.substringAfter(')'); e.coerce(sig.second.substringAfter(')'), rd)
                        when (stackKind(rd)) { 'V' -> c.return_(); 'I' -> c.ireturn(); 'J' -> c.lreturn(); 'F' -> c.freturn(); 'D' -> c.dreturn(); else -> c.areturn() }
                    }
                    emittedMembers.getValue(k).add(sig.first to od)
                }
            }
            // each lambda body as a private static synthetic method; a body's own lambdas after it
            fun drain(lams: MutableList<Lam>) {
                while (lams.isNotEmpty()) { val lm = lams.removeAt(0)
                    b.withMethodBody(lm.name, java.lang.constant.MethodTypeDesc.ofDescriptor(LAMDESC.getValue(lm.name)), ClassFile.ACC_PRIVATE or ClassFile.ACC_STATIC or ClassFile.ACC_SYNTHETIC) { c ->
                        try { MemberEmitter(c, k, lm.fl, known, impl = true, sig = lm.name to LAMDESC.getValue(lm.name), lams = lams).run() } catch (e: NoSuchElementException) { throw IllegalStateException("${lm.name}: ${e.message}", e) } }
                    lambdaBodies++ }
            }
            fun ld(c: java.lang.classfile.CodeBuilder, d: String, s: Int) = when (stackKind(d)) { 'I' -> c.iload(s); 'J' -> c.lload(s); 'F' -> c.fload(s); 'D' -> c.dload(s); else -> c.aload(s) }
            fun rt(c: java.lang.classfile.CodeBuilder, d: String) = when (stackKind(d)) { 'V' -> c.return_(); 'I' -> c.ireturn(); 'J' -> c.lreturn(); 'F' -> c.freturn(); 'D' -> c.dreturn(); else -> c.areturn() }
            fun width(d: String) = if (stackKind(d) == 'J' || stackKind(d) == 'D') 2 else 1
            val md = java.lang.constant.MethodTypeDesc::ofDescriptor
            if (k.value) {
                // a value class as K2 lowers it: its carrier in a private field, built by constructor-impl, boxed by box-impl,
                // its members static `-impl` functions of the carrier, an override an instance method that unboxes and calls one
                val vf = k.fields.first { !it.third }; val cd = descOf(vf.second, known); val me = ClassDesc.ofInternalName(internal)
                val vlist = emittedMembers.getOrPut(k) { ArrayList() }
                b.withMethodBody("<init>", md("($cd)V"), ClassFile.ACC_PRIVATE) { c -> c.aload(0); c.invokespecial(ClassDesc.ofInternalName(sup), "<init>", md("()V")); c.aload(0); ld(c, cd, 1); c.putfield(me, vf.first, ClassDesc.ofDescriptor(cd)); c.return_() }
                if (k.funcs.keys.any { it.substringBefore('(').endsWith(".<init>") && it !in why }) {
                    b.withMethodBody("constructor-impl", md("($cd)$cd"), ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC) { c -> ld(c, cd, 0); rt(c, cd) }; vlist.add("constructor-impl" to "($cd)$cd") }
                b.withMethodBody("box-impl", md("($cd)L$internal;"), ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC or ClassFile.ACC_FINAL or ClassFile.ACC_SYNTHETIC) { c ->
                    c.new_(me); c.dup(); ld(c, cd, 0); c.invokespecial(me, "<init>", md("($cd)V")); c.areturn() }; vlist.add("box-impl" to "($cd)L$internal;")
                b.withMethodBody("unbox-impl", md("()$cd"), ClassFile.ACC_PUBLIC or ClassFile.ACC_FINAL or ClassFile.ACC_SYNTHETIC) { c -> c.aload(0); c.getfield(me, vf.first, ClassDesc.ofDescriptor(cd)); rt(c, cd) }
                b.withMethodBody("equals-impl0", md("($cd$cd)Z"), ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC or ClassFile.ACC_FINAL) { c ->
                    ld(c, cd, 0); ld(c, cd, width(cd))
                    when (stackKind(cd)) {
                        'I' -> MemberEmitter(c, k, emptyList(), known).pushBool(java.lang.classfile.Opcode.IF_ICMPEQ)
                        'J' -> { c.lcmp(); MemberEmitter(c, k, emptyList(), known).pushBool(java.lang.classfile.Opcode.IFEQ) }
                        'F' -> { c.invokestatic(ClassDesc.ofInternalName("java/lang/Float"), "compare", md("(FF)I")); MemberEmitter(c, k, emptyList(), known).pushBool(java.lang.classfile.Opcode.IFEQ) }
                        'D' -> { c.invokestatic(ClassDesc.ofInternalName("java/lang/Double"), "compare", md("(DD)I")); MemberEmitter(c, k, emptyList(), known).pushBool(java.lang.classfile.Opcode.IFEQ) }
                        else -> c.invokestatic(ClassDesc.ofInternalName("kotlin/jvm/internal/Intrinsics"), "areEqual", md("(Ljava/lang/Object;Ljava/lang/Object;)Z"))
                    }
                    c.ireturn() }; vlist.add("equals-impl0" to "($cd$cd)Z")
                for ((callee, fl) in k.funcs) {
                    // a secondary constructor: a static constructor-impl of its parameters, the carrier its result
                    if (secondaryVctor(k, callee, fl)) { val w0 = why[callee]; if (w0 != null) { skippedMembers.merge(w0, 1, Int::plus); continue }
                        val vsig = "constructor-impl" to vctorDesc(k, callee, fl, known); val lams = ArrayList<Lam>()
                        b.withMethodBody(vsig.first, md(vsig.second), ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC) { c -> try { MemberEmitter(c, k, fl, known, impl = true, sig = vsig, lams = lams, vctor = true).run() } catch (e: NoSuchElementException) { throw IllegalStateException("$callee: ${e.message}", e) } }
                        drain(lams); vlist.add(vsig); continue }
                    if (callee.substringBefore('(').endsWith(".<init>") || isPrivateAccessor(fl)) continue
                    val w = why[callee]
                    if (w != null) { skippedMembers.merge(w, 1, Int::plus); continue }
                    if (isUnderlyingGetter(k, fl)) { val sig = memberSig(k, callee, fl, known)
                        b.withMethodBody(sig.first, md(sig.second), ClassFile.ACC_PUBLIC or ClassFile.ACC_FINAL) { c -> c.aload(0); c.getfield(me, vf.first, ClassDesc.ofDescriptor(cd)); rt(c, cd) }
                        vlist.add(sig); continue }
                    val isig = implSig(k, callee, fl, known)
                    val lams = ArrayList<Lam>()
                    // K2 marks the static replacement final unless the member overrides an interface's
                    val accFinal = if (overridden(fl).isEmpty()) ClassFile.ACC_FINAL else 0
                    b.withMethodBody(isig.first, md(isig.second), ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC or accFinal) { c -> try { MemberEmitter(c, k, fl, known, impl = true, lams = lams).run() } catch (e: NoSuchElementException) { throw IllegalStateException("$callee: ${e.message}", e) } }
                    drain(lams)
                    vlist.add(isig)
                    if (overridden(fl).isEmpty()) continue
                    val sig = memberSig(k, callee, fl, known)
                    b.withMethodBody(sig.first, md(sig.second), ClassFile.ACC_PUBLIC) { c ->
                        c.aload(0); c.getfield(me, vf.first, ClassDesc.ofDescriptor(cd)); var sl = 1
                        for (pd0 in paramDescs(sig.second)) { ld(c, pd0, sl); sl += width(pd0) }
                        c.invokestatic(me, isig.first, md(isig.second)); rt(c, sig.second.substringAfter(')')) }
                    vlist.add(sig); bridges(sig, fl)
                }
            } else
            for ((callee, fl) in k.funcs) {
                val w = why[callee]
                if (w != null) skippedMembers.merge(w, 1, Int::plus) else if (isPrivateAccessor(fl)) Unit else if (isAbstract(fl)) {
                    val sig = memberSig(k, callee, fl, known)
                    b.withMethod(sig.first, java.lang.constant.MethodTypeDesc.ofDescriptor(sig.second), ClassFile.ACC_PUBLIC or ClassFile.ACC_ABSTRACT) { }
                    emittedMembers.getOrPut(k) { ArrayList() }.add(sig)
                } else run {
                val sig = memberSig(k, callee, fl, known)
                val lams = ArrayList<Lam>()
                val vctor = valueCtor(callee, fl)
                // a constructor taking a value class: private, reached by a public synthetic one with a trailing DefaultConstructorMarker
                if (vctor) b.withMethodBody("<init>", java.lang.constant.MethodTypeDesc.ofDescriptor(markedDesc(sig.second)), ClassFile.ACC_PUBLIC or ClassFile.ACC_SYNTHETIC) { c ->
                    c.aload(0); var sl = 1; for (pd0 in paramDescs(sig.second)) { when (stackKind(pd0)) { 'I' -> c.iload(sl); 'J' -> c.lload(sl); 'F' -> c.fload(sl); 'D' -> c.dload(sl); else -> c.aload(sl) }; sl += if (stackKind(pd0) == 'J' || stackKind(pd0) == 'D') 2 else 1 }
                    c.invokespecial(ClassDesc.ofInternalName(internal), "<init>", java.lang.constant.MethodTypeDesc.ofDescriptor(sig.second)); c.return_() }
                b.withMethodBody(sig.first, java.lang.constant.MethodTypeDesc.ofDescriptor(sig.second), if (sig.first == "<clinit>") ClassFile.ACC_STATIC else if (isStaticStub(fl)) ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC or ClassFile.ACC_SYNTHETIC
                    else if (isStaticMember(fl)) ClassFile.ACC_STATIC or (if (isPrivate(fl)) ClassFile.ACC_PRIVATE or ClassFile.ACC_FINAL else ClassFile.ACC_PUBLIC) else (if (isPrivate(fl) || vctor) ClassFile.ACC_PRIVATE else if (sig.first == "<init>" && k.access == "local") 0 else ClassFile.ACC_PUBLIC) or (if (k.kind != "INTERFACE" && !isOpen(fl) && sig.first != "<init>") ClassFile.ACC_FINAL else 0) or (if (k.kind == "FACADE") ClassFile.ACC_STATIC else 0)) { c -> try { MemberEmitter(c, k, fl, known, lams = lams).run() } catch (e: NoSuchElementException) { throw IllegalStateException("$callee: ${e.message}", e) } }
                drain(lams)
                emittedMembers.getOrPut(k) { ArrayList() }.add(sig)
                // an interface's default body: K2's public static access$X$jd(Iface, …), which its DefaultImpls calls (invokespecial)
                if (k.kind == "INTERFACE" && !isPrivate(fl) && !isStaticMember(fl) && !isStaticStub(fl) && !sig.first.startsWith("<")) {
                    val jd = "access\$${sig.first}\$jd" to "(L$internal;" + sig.second.substringAfter('(')
                    b.withMethodBody(jd.first, md(jd.second), ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC or ClassFile.ACC_SYNTHETIC) { c ->
                        var sl = 0; for (pd0 in paramDescs(jd.second)) { ld(c, pd0, sl); sl += width(pd0) }
                        c.invokespecial(ClassDesc.ofInternalName(internal), sig.first, md(sig.second), true); rt(c, sig.second.substringAfter(')')) }
                    emittedMembers.getOrPut(k) { ArrayList() }.add(jd) }
                bridges(sig, fl)
                // @JvmOverloads on a top-level function: for each trailing omission of its defaulted parameters, an overload
                // passing zero for each omitted one and calling the $default form with their mask
                if (k.kind == "FACADE") JVMOVERLOADS.find(fl[0])?.let { om ->
                    val dflt = om.groupValues[1].split(',').map { it.trim().toInt() }; val pds = paramDescs(sig.second); val r = sig.second.substringAfter(')')
                    val dd = sig.second.substringBefore(')') + "ILjava/lang/Object;)" + r
                    for (j in dflt.indices.reversed()) { val omit = dflt.subList(j, dflt.size).toSet()
                        val od = pds.withIndex().filter { it.index !in omit }.joinToString("", "(", ")") { it.value } + r
                        b.withMethodBody(sig.first, md(od), ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC or ClassFile.ACC_FINAL) { c ->
                            var sl = 0
                            for ((i, pd0) in pds.withIndex()) if (i in omit) when (stackKind(pd0)) { 'I' -> c.iconst_0(); 'J' -> c.lconst_0(); 'F' -> c.fconst_0(); 'D' -> c.dconst_0(); else -> c.aconst_null() }
                                else { ld(c, pd0, sl); sl += width(pd0) }
                            c.loadConstant(omit.sumOf { 1 shl it }); c.aconst_null()
                            c.invokestatic(ClassDesc.ofInternalName(internal), sig.first + "\$default", md(dd)); rt(c, r) }
                        emittedMembers.getOrPut(k) { ArrayList() }.add(sig.first to od) } }
                }
            }
            if (k.kind != "INTERFACE" && k.kind != "FACADE") for ((callee, fl) in k.funcs) { if (why[callee] != null) continue
                val have = emittedMembers.getOrPut(k) { ArrayList() }; val me = ClassDesc.ofInternalName(internal)
                // Kotlin's CharSequence members under Java's names: length() and charAt(I), final, calling the Kotlin ones
                val ov = overridden(fl)
                if ("kotlin.CharSequence.<get-length>()" in ov && have.none { it.first == "length" }) {
                    val sig = memberSig(k, callee, fl, known)
                    b.withMethodBody("length", md("()I"), ClassFile.ACC_PUBLIC or ClassFile.ACC_FINAL) { c -> c.aload(0); c.invokevirtual(me, sig.first, md(sig.second)); c.ireturn() }
                    have.add("length" to "()I") }
                if ("kotlin.CharSequence.get(kotlin.Int)" in ov && have.none { it.first == "charAt" }) {
                    val sig = memberSig(k, callee, fl, known)
                    b.withMethodBody("charAt", md("(I)C"), ClassFile.ACC_PUBLIC or ClassFile.ACC_FINAL) { c -> c.aload(0); c.iload(1); c.invokevirtual(me, sig.first, md(sig.second)); c.ireturn() }
                    have.add("charAt" to "(I)C") }
                // `val x by ::y` (no delegate field kept): K2's private static get<X>$delegate, the reference kotlin-reflect reads
                if (Regex("""attributes \{[^}]*\bthis_delegate\b""").containsMatchIn(fl[0])) run {
                    val target = fl.firstNotNullOfOrNull { CALL.find(it) }?.groupValues?.get(2)?.let(::unescape) ?: return@run
                    val tk = OWNER[target] ?: return@run
                    val (tn, td) = rawSig(tk, target, tk.funcs.getValue(target), known).let { (n0, d0) -> jvmName(tk, target).ifEmpty { n0 } to d0 }
                    val prop = target.substringBefore('(').substringAfterLast('.').removePrefix("<get-").removeSuffix(">")
                    val gname = memberSig(k, callee, fl, known).first + "\$delegate"
                    val capf = fl.firstNotNullOfOrNull { GETF.find(it) }?.groupValues?.get(2)?.let(::unescape)?.removePrefix(k.name + ".")
                    val ref = ClassDesc.ofInternalName("kotlin/jvm/internal/PropertyReference0Impl")
                    b.withMethodBody(gname, md("(L$internal;)Ljava/lang/Object;"), ClassFile.ACC_PRIVATE or ClassFile.ACC_STATIC) { c ->
                        c.new_(ref); c.dup(); c.aload(0)
                        if (capf != null) c.getfield(me, capf, ClassDesc.ofDescriptor(descOf(k.fields.first { it.first == capf }.second, known)))
                        c.ldc(ClassDesc.ofInternalName(tk.internal!!) as java.lang.constant.ConstantDesc); c.ldc(prop as java.lang.constant.ConstantDesc); c.ldc((tn + td) as java.lang.constant.ConstantDesc)
                        c.loadConstant(if (tk.kind == "FACADE") 1 else 0)
                        c.invokespecial(ref, "<init>", md("(Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;I)V")); c.areturn() }
                    have.add(gname to "(L$internal;)Ljava/lang/Object;") }
            }
            // an annotated property's empty get<X>$annotations: public static synthetic, deprecated, its receiver (an extension's) its parameter
            for ((callee, fl) in k.funcs) { if (why[callee] != null) continue
                val pa = Regex("""prop_annotations = \[([^\]]*)\]""").find(fl[0]) ?: continue
                val sig = memberSig(k, callee, fl, known)
                val ps = if (k.kind == "FACADE") sig.second.substringBefore(')') + ")V" else "()V"
                val name = sig.first + "\$annotations"
                val anns = Regex(""""([BR]) ([^"]+)"""").findAll(pa.groupValues[1]).map { it.groupValues[1] to it.groupValues[2] }.toList()
                b.withMethod(name, md(ps), ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC or ClassFile.ACC_SYNTHETIC) { mb ->
                    mb.withCode { c -> c.return_() }
                    mb.with(java.lang.classfile.attribute.DeprecatedAttribute.of())
                    fun at(r: String) = anns.filter { it.first == r }.map { java.lang.classfile.Annotation.of(ClassDesc.of(it.second)) }
                    at("B").takeIf { it.isNotEmpty() }?.let { mb.with(java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute.of(it)) }
                    at("R").takeIf { it.isNotEmpty() }?.let { mb.with(java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute.of(it)) } }
                emittedMembers.getOrPut(k) { ArrayList() }.add(name to md(ps).descriptorString())
            }
            // the accessors of this class's private functions that another class calls
            for (n in ACCESS[k].orEmpty()) { if (why[n] != null) continue
                val afl = k.funcs.getValue(n); val (tn, td) = if (k.value) implSig(k, n, afl, known) else memberSig(k, n, afl, known)
                val ad = accessDesc(k, td)
                b.withMethodBody("access\$$tn", md(ad), ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC or ClassFile.ACC_FINAL or ClassFile.ACC_SYNTHETIC) { c ->
                    var sl = 0; for (pd0 in paramDescs(ad)) { ld(c, pd0, sl); sl += width(pd0) }
                    if (k.value || k.kind == "FACADE") c.invokestatic(ClassDesc.ofInternalName(internal), tn, md(td))
                    else c.invokespecial(ClassDesc.ofInternalName(internal), tn, md(td))
                    rt(c, td.substringAfter(')')) }
                emittedMembers.getOrPut(k) { ArrayList() }.add("access\$$tn" to ad)
            }
            // a companion field hoisted here, which the companion's default getter reads: K2's access$get<X>$cp reading the static
            if (k.name !in selfHoisted) CLASSES[k.name + ".Companion"]?.let { ck -> for ((cn, cfl) in ck.funcs) { if (why[cn] != null || !cfl[0].contains("default_accessor")) continue
                val fname = cfl.firstNotNullOfOrNull { GETF.find(it) }?.groupValues?.get(2)?.let(::unescape)?.removePrefix(ck.name + ".") ?: continue
                val ft = hoisted[k.name]?.firstOrNull { it.first == fname }?.second ?: continue
                val an = "access\$" + jvmName(ck, cn) + "\$cp"; val ad = "()" + descOf(ft, known)
                b.withMethodBody(an, md(ad), ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC or ClassFile.ACC_FINAL or ClassFile.ACC_SYNTHETIC) { c ->
                    c.getstatic(ClassDesc.ofInternalName(internal), fname, ClassDesc.ofDescriptor(descOf(ft, known))); rt(c, descOf(ft, known)) }
                emittedMembers.getOrPut(k) { ArrayList() }.add(an to ad) } }
            // a sub-interface: K2's access$X$jd for each default it inherits, at its own type arguments, calling it (invokespecial)
            if (k.kind == "INTERFACE") {
                val have = emittedMembers.getOrPut(k) { ArrayList() }; val haveSet = have.map { it.first + it.second }.toHashSet()
                for ((_, ifl, callee, isig, ssig) in inheritedStubs(k, known)) {
                    if (k.funcs.values.any { callee in overridden(it) }) continue
                    // a type argument that is a primitive gives the primitive result (Join<Int, …>.component1 is int)
                    val sr = ssig.second.substringAfter(')').let { r -> WRAP.entries.firstOrNull { "L${it.value.first};" == r }?.key ?: r }
                    val jd = "access\$${ssig.first}\$jd" to "(L$internal;" + ssig.second.substringAfter('(').substringBefore(')') + ")" + sr
                    if (!haveSet.add(jd.first + jd.second)) continue
                    b.withMethodBody(jd.first, md(jd.second), ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC or ClassFile.ACC_SYNTHETIC) { c ->
                        val e = MemberEmitter(c, k, ifl, known); c.aload(0); var sl = 1; val want = paramDescs(isig.second)
                        for ((i, pd0) in paramDescs(ssig.second).withIndex()) { ld(c, pd0, sl); sl += width(pd0); e.coerce(pd0, want[i]) }
                        c.invokespecial(ClassDesc.ofInternalName(internal), isig.first, md(isig.second), true)
                        e.coerce(isig.second.substringAfter(')'), sr); rt(c, sr) }
                    have.add(jd)
                }
            }
            // an inherited interface member with a body: a stub that calls it (invokespecial), at the class's own type arguments,
            // with an erased bridge where those narrow it; K2 writes them so a caller compiled against the class links
            if (k.kind != "INTERFACE" && k.kind != "FACADE") {
                val have = emittedMembers.getOrPut(k) { ArrayList() }
                val haveSet = have.map { it.first + it.second }.toHashSet()
                for ((iface, ifl, callee, isig, ssig) in inheritedStubs(k, known)) {
                    if (k.funcs.values.any { callee in overridden(it) }) continue
                    val idesc = ClassDesc.ofInternalName(iface.internal!!)
                    if (haveSet.add(ssig.first + ssig.second)) {
                        b.withMethodBody(ssig.first, md(ssig.second), ClassFile.ACC_PUBLIC) { c ->
                            val e = MemberEmitter(c, k, ifl, known); c.aload(0); var sl = 1
                            val want = paramDescs(isig.second)
                            for ((i, pd0) in paramDescs(ssig.second).withIndex()) { ld(c, pd0, sl); sl += width(pd0); e.coerce(pd0, want[i]) }
                            c.invokespecial(idesc, isig.first, md(isig.second), true)
                            e.coerce(isig.second.substringAfter(')'), ssig.second.substringAfter(')')); rt(c, ssig.second.substringAfter(')')) }
                        have.add(ssig)
                        // the stub's library overrides (kotlin.Comparable.compareTo): K2's erased bridge to it in the class too
                        if (overridden(ifl).any { OWNER[it] == null }) {
                            val before = have.size; bridges(ssig, ifl)
                            for (x in have.subList(before, have.size)) haveSet.add(x.first + x.second) }
                    }
                    if (ssig.second != isig.second && haveSet.add(isig.first + isig.second)) {
                        b.withMethodBody(isig.first, md(isig.second), ClassFile.ACC_PUBLIC or ClassFile.ACC_SYNTHETIC or ClassFile.ACC_BRIDGE) { c ->
                            val e = MemberEmitter(c, k, ifl, known); c.aload(0); var sl = 1
                            val want = paramDescs(ssig.second)
                            for ((i, pd0) in paramDescs(isig.second).withIndex()) { ld(c, pd0, sl); sl += width(pd0); e.coerce(pd0, want[i]) }
                            c.invokevirtual(ClassDesc.ofInternalName(internal), ssig.first, md(ssig.second))
                            e.coerce(ssig.second.substringAfter(')'), isig.second.substringAfter(')')); rt(c, isig.second.substringAfter(')')) }
                        have.add(isig)
                    }
                    // a value class: the static replacement, which boxes the carrier and calls the member (erased), cast to its type
                    if (k.value) { val cd = descOf(carrierOf(k.name), known)
                        val impl = (if (ssig.first.contains('-')) ssig.first else ssig.first + "-impl") to ("(" + cd + ssig.second.substringAfter('('))
                        if (haveSet.add(impl.first + impl.second)) {
                            b.withMethodBody(impl.first, md(impl.second), ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC) { c ->
                                val e = MemberEmitter(c, k, ifl, known); ld(c, cd, 0); var sl = width(cd)
                                c.invokestatic(ClassDesc.ofInternalName(internal), "box-impl", md("(" + cd + ")L" + internal + ";"))
                                val want = paramDescs(isig.second)
                                for ((i, pd0) in paramDescs(ssig.second).withIndex()) { ld(c, pd0, sl); sl += width(pd0); e.coerce(pd0, want[i]) }
                                c.invokevirtual(ClassDesc.ofInternalName(internal), isig.first, md(isig.second))
                                e.coerce(isig.second.substringAfter(')'), impl.second.substringAfter(')')); rt(c, impl.second.substringAfter(')')) }
                            have.add(impl)
                        }
                    }
                }
                // a library interface (outside the module, so kir declares none): read from the classpath. Each default method
                // gets a stub that calls it; each member of ours overriding one gets a bridge at the interface's erased descriptor
                for (st in k.supertypes) {
                    val iname = st.substringBefore('<').trim(); if (CLASSES[iname] != null) continue
                    val ic = try { Class.forName(internalOf(iname, known).replace('/', '.'), false, ClassLoader.getSystemClassLoader()) } catch (e: Throwable) { null }
                    // a Kotlin interface only (K2 writes no stubs for a Java one's defaults)
                    if (ic == null || !ic.isInterface || !ic.isAnnotationPresent(Metadata::class.java)) continue
                    val idesc = ClassDesc.ofInternalName(ic.name.replace('.', '/'))
                    fun descOfM(m: java.lang.reflect.Method) = java.lang.invoke.MethodType.methodType(m.returnType, m.parameterTypes).toMethodDescriptorString()
                    for (m in declared(ic)) { if (java.lang.reflect.Modifier.isStatic(m.modifiers) || m.declaringClass != ic) continue
                        val md0 = descOfM(m)
                        // a member of ours that overrides it: a bridge when our descriptor differs
                        val mine = k.funcs.entries.firstOrNull { (cal, fl) -> why[cal] == null && overridden(fl).any { o -> o.startsWith(iname + ".") } &&
                            memberSig(k, cal, fl, known).first.substringBefore('-') == m.name && paramDescs(memberSig(k, cal, fl, known).second).size == m.parameterCount }
                        if (mine != null) { val (cal, fl) = mine; val sig = memberSig(k, cal, fl, known)
                            if (sig.second != md0 && haveSet.add(m.name + md0)) {
                                val retT = Regex("""\) -> !kir\.type<"((?:[^"\\]|\\.)*)">""").find(fl[0])?.groupValues?.get(1)?.replace("\\\"", "\"")
                                b.withMethodBody(m.name, md(md0), ClassFile.ACC_PUBLIC or ClassFile.ACC_SYNTHETIC or ClassFile.ACC_BRIDGE) { c ->
                                    val e = MemberEmitter(c, k, fl, known); c.aload(0); var sl = 1; val ours = paramDescs(sig.second)
                                    for ((pi, pd0) in paramDescs(md0).withIndex()) { ld(c, pd0, sl); sl += width(pd0); e.coerce(pd0, ours[pi]) }
                                    c.invokevirtual(ClassDesc.ofInternalName(internal), sig.first, md(sig.second))
                                    val rd = md0.substringAfter(')'); if (retT != null) e.coerceFrom(retT, rd) else e.coerce(sig.second.substringAfter(')'), rd); rt(c, rd) }
                                have.add(m.name to md0) }
                            continue }
                        if (!m.isDefault || !haveSet.add(m.name + md0)) continue
                        b.withMethodBody(m.name, md(md0), ClassFile.ACC_PUBLIC) { c -> c.aload(0); var sl = 1
                            for (pd0 in paramDescs(md0)) { ld(c, pd0, sl); sl += width(pd0) }
                            c.invokespecial(idesc, m.name, md(md0), true); rt(c, md0.substringAfter(')')) }
                        have.add(m.name to md0)
                    }
                }
                // a class over a read-only Kotlin collection: the Java collection's methods K2 writes for it. Mutators throw;
                // size() and contains(Object) are final bridges to the Kotlin members; toArray goes through CollectionToArray.
                if (mapped) {
                    val uoe = ClassDesc.ofInternalName("java/lang/UnsupportedOperationException")
                    fun stub(n: String, d0: String, fl0: Int) { if (!haveSet.add(n + d0)) return
                        b.withMethodBody(n, md(d0), fl0) { c -> c.new_(uoe); c.dup(); c.ldc("Operation is not supported for read-only collection" as java.lang.constant.ConstantDesc)
                            c.invokespecial(uoe, "<init>", md("(Ljava/lang/String;)V")); c.athrow() }
                        have.add(n to d0) }
                    val coll = heads.any { it == "kotlin.collections.Collection" || it == "kotlin.collections.Set" }
                    if (heads.contains("kotlin.collections.Iterator")) stub("remove", "()V", ClassFile.ACC_PUBLIC)
                    if (coll) {
                        val et = k.supertypes.first { it.substringBefore('<').trim().let { h -> h == "kotlin.collections.Collection" || h == "kotlin.collections.Set" } }
                            .substringAfter('<', "kotlin.Any?").removeSuffix(">").trim()
                        val ed = descOf(et, known).let { if (stackKind(it) == 'L') it else WRAP[it]?.let { w -> "L${w.first};" } ?: it }
                        stub("add", "(${ed})Z", ClassFile.ACC_PUBLIC)
                        for ((n, d0) in listOf("remove" to "(Ljava/lang/Object;)Z", "addAll" to "(Ljava/util/Collection;)Z", "removeAll" to "(Ljava/util/Collection;)Z",
                            "retainAll" to "(Ljava/util/Collection;)Z", "clear" to "()V")) stub(n, d0, ClassFile.ACC_PUBLIC)
                        if (ed != "Ljava/lang/Object;") stub("add", "(Ljava/lang/Object;)Z", ClassFile.ACC_PUBLIC or ClassFile.ACC_SYNTHETIC or ClassFile.ACC_BRIDGE)
                        val me = ClassDesc.ofInternalName(internal); val ctoa = ClassDesc.ofInternalName("kotlin/jvm/internal/CollectionToArray")
                        if (haveSet.add("size()I")) { b.withMethodBody("size", md("()I"), ClassFile.ACC_PUBLIC or ClassFile.ACC_FINAL or ClassFile.ACC_BRIDGE) { c ->
                            c.aload(0); c.invokevirtual(me, "getSize", md("()I")); c.ireturn() }; have.add("size" to "()I") }
                        // contains(Object): an element of the wrong class is not contained; else the typed member
                        if (ed != "Ljava/lang/Object;" && haveSet.add("contains(Ljava/lang/Object;)Z")) {
                            b.withMethodBody("contains", md("(Ljava/lang/Object;)Z"), ClassFile.ACC_PUBLIC or ClassFile.ACC_FINAL or ClassFile.ACC_BRIDGE) { c ->
                                val ec = ClassDesc.ofDescriptor(ed); val yes = c.newLabel()
                                c.aload(1); c.instanceOf(ec); c.ifne(yes); c.iconst_0(); c.ireturn()
                                c.labelBinding(yes); c.aload(0); c.aload(1); c.checkcast(ec); c.invokevirtual(me, "contains", md("(${ed})Z")); c.ireturn() }
                            have.add("contains" to "(Ljava/lang/Object;)Z") }
                        if (haveSet.add("toArray()[Ljava/lang/Object;")) { b.withMethodBody("toArray", md("()[Ljava/lang/Object;"), ClassFile.ACC_PUBLIC) { c ->
                            c.aload(0); c.checkcast(ClassDesc.ofInternalName("java/util/Collection")); c.invokestatic(ctoa, "toArray", md("(Ljava/util/Collection;)[Ljava/lang/Object;")); c.areturn() }
                            have.add("toArray" to "()[Ljava/lang/Object;") }
                        if (haveSet.add("toArray([Ljava/lang/Object;)[Ljava/lang/Object;")) { b.withMethodBody("toArray", md("([Ljava/lang/Object;)[Ljava/lang/Object;"), ClassFile.ACC_PUBLIC) { c ->
                            c.aload(1); c.ldc("array" as java.lang.constant.ConstantDesc); c.invokestatic(ClassDesc.ofInternalName("kotlin/jvm/internal/Intrinsics"), "checkNotNullParameter", md("(Ljava/lang/Object;Ljava/lang/String;)V"))
                            c.aload(0); c.checkcast(ClassDesc.ofInternalName("java/util/Collection")); c.aload(1)
                            c.invokestatic(ctoa, "toArray", md("(Ljava/util/Collection;[Ljava/lang/Object;)[Ljava/lang/Object;")); c.areturn() }
                            have.add("toArray" to "([Ljava/lang/Object;)[Ljava/lang/Object;") }
                    }
                }
                // a library Kotlin interface compiled without JVM defaults (stdlib's CoroutineContext.Element): its bodies are statics
                // of Iface$DefaultImpls taking the receiver first; each member the class does not have gets a stub calling one
                if (k.superclass?.let { CLASSES[it.substringBefore('<').trim()] } == null) {
                    val libs = LinkedHashSet<Class<*>>()
                    fun reach(st: String) { val n = st.substringBefore('<').trim()
                        CLASSES[n]?.let { o -> o.supertypes.forEach(::reach); return }
                        val ic = try { Class.forName(internalOf(n, known).replace('/', '.'), false, ClassLoader.getSystemClassLoader()) } catch (e: Throwable) { null } ?: return
                        fun up(x: Class<*>) { if (x.isInterface && libs.add(x)) try { x.interfaces } catch (e: LinkageError) { emptyArray() }.forEach(::up) }; up(ic) }
                    k.supertypes.forEach(::reach)
                    for (ic in libs) { if (!ic.isAnnotationPresent(Metadata::class.java)) continue
                        val di = try { Class.forName(ic.name + "\$DefaultImpls", false, ClassLoader.getSystemClassLoader()) } catch (e: Throwable) { continue }
                        val dms = try { di.declaredMethods } catch (e: LinkageError) { continue }
                        for (dm in dms.sortedBy { it.name + java.lang.invoke.MethodType.methodType(it.returnType, it.parameterTypes).toMethodDescriptorString() }) { if (!java.lang.reflect.Modifier.isStatic(dm.modifiers) || dm.parameterCount == 0 || dm.parameterTypes[0] != ic) continue
                            val full = java.lang.invoke.MethodType.methodType(dm.returnType, dm.parameterTypes).toMethodDescriptorString()
                            val d0 = "(" + full.substringAfter(';'); if (!haveSet.add(dm.name + d0)) continue
                            b.withMethodBody(dm.name, md(d0), ClassFile.ACC_PUBLIC) { c -> c.aload(0); var sl = 1
                                for (pd0 in paramDescs(d0)) { ld(c, pd0, sl); sl += width(pd0) }
                                c.invokestatic(ClassDesc.ofInternalName(di.name.replace('.', '/')), dm.name, md(full)); rt(c, d0.substringAfter(')')) }
                            have.add(dm.name to d0) }
                    }
                }
            }
        }
        val bytes = counted(cf, colored(cf, bytes0))
        val errs = cf.verify(bytes)
        if (errs.isNotEmpty()) { verifyErrors++; println("verify ${k.name}: ${errs.first().message}") }
        File(out, "$internal.class").apply { parentFile.mkdirs() }.writeBytes(bytes)
        built[k] = bytes; emitted++
    }
    // each suspend lambda's frame class, as K2 writes it (its body emitted above has registered it)
    for (sp in SUSPS) {
        val f = sp.frame; val fc = ClassDesc.ofInternalName(f.internal); val md = java.lang.constant.MethodTypeDesc::ofDescriptor
        val restricted = f.recvD == "Lkotlin/sequences/SequenceScope;"
        val sup = ClassDesc.ofInternalName(if (restricted) "kotlin/coroutines/jvm/internal/RestrictedSuspendLambda" else "kotlin/coroutines/jvm/internal/SuspendLambda")
        val cont = ClassDesc.ofInternalName("kotlin/coroutines/Continuation")
        val ctorD = "(" + f.capD.joinToString("") + "Lkotlin/coroutines/Continuation;)V"
        val bytes0 = cf.build(fc) { b ->
            b.withFlags(ClassFile.ACC_FINAL or ClassFile.ACC_SUPER); b.withSuperclass(sup)
            b.withInterfaceSymbols(ClassDesc.ofInternalName("kotlin/jvm/functions/Function2"))
            b.withMethodBody("invokeSuspend", md("(Ljava/lang/Object;)Ljava/lang/Object;"), ClassFile.ACC_PUBLIC or ClassFile.ACC_FINAL) { c ->
                MemberEmitter(c, sp.owner, sp.fl, known, impl = true, sig = "invokeSuspend" to "(Ljava/lang/Object;)Ljava/lang/Object;", frame = f).run() }
            b.withField("label", java.lang.constant.ConstantDescs.CD_int, 0)
            b.withField("L\$0", java.lang.constant.ConstantDescs.CD_Object, ClassFile.ACC_PRIVATE)
            for ((fname, fd) in f.fields) b.withField(fname, ClassDesc.ofDescriptor(fd), 0)
            for ((i, cd) in f.capD.withIndex()) b.withField("\$c$i", ClassDesc.ofDescriptor(cd), ClassFile.ACC_FINAL)
            b.withMethodBody("<init>", md(ctorD), 0) { c -> var sl = 1
                for ((i, cd) in f.capD.withIndex()) { c.aload(0); c.loadLocal(java.lang.classfile.TypeKind.fromDescriptor(cd), sl); c.putfield(fc, "\$c$i", ClassDesc.ofDescriptor(cd)); sl += if (cd == "J" || cd == "D") 2 else 1 }
                c.aload(0); c.iconst_2(); c.aload(sl); c.invokespecial(sup, "<init>", md("(ILkotlin/coroutines/Continuation;)V")); c.return_() }
            b.withMethodBody("create", md("(Ljava/lang/Object;Lkotlin/coroutines/Continuation;)Lkotlin/coroutines/Continuation;"), ClassFile.ACC_PUBLIC or ClassFile.ACC_FINAL) { c ->
                c.new_(fc); c.dup(); for ((i, cd) in f.capD.withIndex()) { c.aload(0); c.getfield(fc, "\$c$i", ClassDesc.ofDescriptor(cd)) }
                c.aload(2); c.invokespecial(fc, "<init>", md(ctorD)); c.astore(3)
                c.aload(3); c.aload(1); c.putfield(fc, "L\$0", java.lang.constant.ConstantDescs.CD_Object); c.aload(3); c.checkcast(cont); c.areturn() }
            b.withMethodBody("invoke", md("(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"), ClassFile.ACC_PUBLIC or ClassFile.ACC_FINAL) { c ->
                c.aload(0); c.aload(1); c.aload(2); c.checkcast(cont)
                c.invokevirtual(fc, "create", md("(Ljava/lang/Object;Lkotlin/coroutines/Continuation;)Lkotlin/coroutines/Continuation;")); c.checkcast(fc)
                c.getstatic(ClassDesc.ofInternalName("kotlin/Unit"), "INSTANCE", ClassDesc.ofInternalName("kotlin/Unit"))
                c.invokevirtual(fc, "invokeSuspend", md("(Ljava/lang/Object;)Ljava/lang/Object;")); c.areturn() }
        }
        val bytes = counted(cf, colored(cf, bytes0))
        val errs = cf.verify(bytes)
        if (errs.isNotEmpty()) { verifyErrors++; println("verify ${f.internal}: ${errs.first().message}") }
        File(out, "${f.internal}.class").apply { parentFile.mkdirs() }.writeBytes(bytes)
        emitted++
    }
    println("emitted ${emittedMembers.values.sumOf { it.size }} member methods; skipped ${skippedMembers.values.sum()}: " +
        skippedMembers.entries.sortedByDescending { it.value }.take(30).joinToString { "${it.key}=${it.value}" })
    if (System.getenv("KIRALL") != null) skippedMembers.entries.sortedByDescending { it.value }.forEach { println("skip ${it.value} ${it.key}") }
    println("lambda bodies: $lambdaBodies")
    if (COUNTERS != null) { val cb = countersClass(cf, COUNTERS); File(out, "$COUNTERS.class").apply { parentFile.mkdirs() }.writeBytes(cb)
        val ce = cf.verify(cb); if (ce.isNotEmpty()) { verifyErrors++; println("verify $COUNTERS: ${ce.first().message}") }
        println("jit counters: ${COUNTED.size} methods counted in $COUNTERS") }
    if (COLOR) println("register coloring: $colorMethods methods recolored, $colorSkips kept (mixed slot kinds or widths), $colorFallbacks classes whose colored form failed verification")
    println("emitted $emitted class shells (${classes.size - emitted} local or anonymous skipped), $verifyErrors failing verification: $out")
    if (args.size < 3 || args[2] != "diff") return
    var same = 0; var wrong = 0; var absent = 0; var msame = 0; var mwrong = 0; var fsame = 0; var fwrong = 0
    val complete = ArrayList<String>()
    // the access bits a source declaration decides: visibility, final, abstract, static
    val BITS = 0x0001 or 0x0002 or 0x0004 or 0x0010 or 0x0400 or 0x0008
    fun flagCheck(what: String, want: Int, got: Int) {
        if ((want and BITS) == (got and BITS)) fsame++ else { fwrong++; println("DIFF flags $what: K2 ${java.lang.reflect.Modifier.toString(want and BITS)}, kir ${java.lang.reflect.Modifier.toString(got and BITS)}") }
    }
    fun check(what: String, want: String, got: String) {
        if (want == got) same++ else { wrong++; println("DIFF $what: K2 $want, kir $got") }
    }
    for ((k, bytes) in built) {
        val ref = try { Class.forName(k.internal!!.replace('/', '.'), false, ClassLoader.getSystemClassLoader()) } catch (e: Throwable) { absent++; println("no K2 class ${k.internal}"); continue }
        val m = cf.parse(bytes)
        check("${k.name} superclass", (ref.superclass?.name ?: "java.lang.Object").replace('.', '/').let { if (ref.isInterface) "java/lang/Object" else it }, m.superclass().get().asInternalName())
        check("${k.name} interfaces", ref.interfaces.map { it.name.replace('.', '/') }.sorted().toString(), m.interfaces().map { it.asInternalName() }.sorted().toString())
        check("${k.name} kind", if (ref.isInterface) "interface" else "class", if (m.flags().has(java.lang.reflect.AccessFlag.INTERFACE)) "interface" else "class")
        // every method kir emitted is one K2 declares, by name and descriptor
        val k2m = ref.declaredMethods.map { it.name + java.lang.invoke.MethodType.methodType(it.returnType, it.parameterTypes).toMethodDescriptorString() }.toHashSet() +
            ref.declaredConstructors.map { "<init>" + java.lang.invoke.MethodType.methodType(Void.TYPE, it.parameterTypes).toMethodDescriptorString() }
        // a class's own flags, as K2 writes them (the inner-class attribute's visibility for a nested one aside)
        flagCheck(k.name, ref.modifiers and 0x0008.inv() and (if (ref.isInterface) 0x0400.inv() else -1) and (if (ref.enclosingClass != null || ref.isMemberClass) 0x0006.inv() else -1),
            m.flags().flagsMask() and (if (ref.isInterface) 0x0400.inv() else -1) and (if (ref.enclosingClass != null || ref.isMemberClass) 0x0006.inv() else -1))
        val k2mods = HashMap<String, Int>()
        for (it in ref.declaredMethods) k2mods[it.name + java.lang.invoke.MethodType.methodType(it.returnType, it.parameterTypes).toMethodDescriptorString()] = it.modifiers
        for (it in ref.declaredConstructors) k2mods["<init>" + java.lang.invoke.MethodType.methodType(Void.TYPE, it.parameterTypes).toMethodDescriptorString()] = it.modifiers
        val ours = m.methods().map { it.methodName().stringValue() + it.methodType().stringValue() }.toHashSet()
        val oursF = m.fields().map { it.fieldName().stringValue() }.toHashSet()
        val lacking = k2m.filter { !it.contains("\$lambda\$") && it !in ours } + ref.declaredFields.map { it.name }.filter { it !in oursF }
        if (lacking.isEmpty()) complete.add(k.internal) else if (System.getenv("KIRALL") != null) lacking.forEach { println("lack ${k.name} $it") }
        for (mm in m.methods()) { val sig = mm.methodName().stringValue() + mm.methodType().stringValue()
            if (sig == "<clinit>()V" || sig.contains("\$lambda\$")) continue
            if (sig in k2m) { msame++; flagCheck("${k.name}.$sig", k2mods.getValue(sig), mm.flags().flagsMask()) } else { mwrong++; println("DIFF method ${k.name}.$sig: K2 has none") } }
        for (f in m.fields()) {
            val rf = try { ref.getDeclaredField(f.fieldName().stringValue()) } catch (e: NoSuchFieldException) { null }
            check("${k.name}.${f.fieldName()}", rf?.type?.descriptorString() ?: "absent", f.fieldType().stringValue())
            if (rf != null) flagCheck("${k.name}.${f.fieldName()} field", rf.modifiers, f.flags().flagsMask())
        }
    }
    println("class shells: $same same, $wrong wrong, $absent with no K2 class")
    println("method names: $msame same as K2's, $mwrong that K2 has not")
    println("flags: $fsame same, $fwrong wrong")
    println("complete classes: ${complete.size} of ${built.size} (every method, constructor and field K2's has, its lambda bodies aside)")
    File(out, "complete.txt").writeText(complete.joinToString("\n", postfix = "\n"))
    runDiff(out, emittedMembers)
}

/** A member function's JVM name and descriptor: `this` dropped, a constructor `<init>` returning V, accessors as getX/setX. */
fun memberSig(k: KClass, callee: String, fl: List<String>, known: Map<String, String>): Pair<String, String> {
    val (name, raw) = rawSig(k, callee, fl, known)
    // an override of a member whose parameter or result is a reference (a type parameter) keeps a primitive boxed there, as K2 does
    val over = overridden(fl).mapNotNull { o -> OWNER[o]?.let { ok -> rawSig(ok, o, ok.funcs.getValue(o), known).second } }
    if (over.isEmpty()) return name to raw
    val ps = paramDescs(raw); val r = raw.substringAfter(')')
    fun boxed(d: String, i: Int?) = if (stackKind(d) != 'L' && d != "V" && over.any { od -> (if (i == null) od.substringAfter(')') else paramDescs(od).getOrNull(i))?.let { stackKind(it) == 'L' } == true }) "L" + WRAP.getValue(d).first + ";" else d
    return name to ps.mapIndexed { i, d -> boxed(d, i) }.joinToString("", "(", ")") + boxed(r, null)
}

/** The declared functions a kir.func overrides. */
fun overridden(fl: List<String>): List<String> = Regex("""overrides = \[([^\]]*)\]""").find(fl[0])?.groupValues?.get(1)?.let { Regex(""""((?:[^"\\]|\\.)*)"""").findAll(it).map { m -> unescape(m.groupValues[1]) }.toList() } ?: emptyList()

/** A private accessor's field: its name, and whether it reads it; null when its body is not one field read or write. */
fun accessorField(fl: List<String>): Pair<String, Boolean>? {
    fl.firstNotNullOfOrNull { GETF.find(it) }?.let { return unescape(it.groupValues[2]) to true }
    fl.firstNotNullOfOrNull { SETF.find(it) }?.let { return unescape(it.groupValues[1]) to false }
    return null
}

/** A private accessor the compiler wrote: K2 emits none, its callers in the class read or write the field. */
fun isPrivateAccessor(fl: List<String>): Boolean = fl[0].contains("access = \"private\"") && fl[0].contains("default_accessor")

fun isPrivate(fl: List<String>): Boolean = fl[0].contains("access = \"private\"")

/** A member's JVM name and descriptor from its own kir signature alone. */
fun rawSig(k: KClass, callee: String, fl: List<String>, known: Map<String, String>): Pair<String, String> = scoped(fl[0], callee) { rawSig0(k, callee, fl, known) }
fun rawSig0(k: KClass, callee: String, fl: List<String>, known: Map<String, String>): Pair<String, String> {
    val m = FUNC.find(fl[0])!!
    val params = splitTop(m.groupValues[2]).map { cellParam(it.trim(), known).removePrefix("!kir.type<\"").removeSuffix("\">").replace("\\\"", "\"") }.drop(if (k.kind == "FACADE" || isStaticFn(fl)) 0 else 1)
    val ret = m.groupValues[3].removePrefix("!kir.type<\"").removeSuffix("\">")
    // a file's static initializer is named by its facade, `<facade>.<clinit>()`: on the JVM it is the facade's <clinit>
    val given = JVMNAMEATTR.find(fl[0])?.groupValues?.get(1)
    val name = given ?: if (callee.substringBefore('(').endsWith(".<clinit>")) "<clinit>" else jvmName(k, callee)
    val r = if (name == "<init>" || ret == "kotlin.Unit") "V" else descOf(ret, known)
    // a value class among the parameters: the JVM name takes the hash of their erased signature (Kotlin's InlineClassAbi)
    val retV = k.kind != "FACADE" && name != "<init>" && isValueType(ret)
    // a $default form: its function's mangled name (the hash of that function's parameters, not the receiver, mask or marker), then $default
    val stub = given == null && fl[0].contains("default_stub") && name.endsWith("\$default")
    val hp = if (stub) params.dropLast(2).drop(if (k.kind == "FACADE") 0 else 1) else params
    val mangled = if (stub) (if (hp.any(::isValueType)) name.removeSuffix("\$default") + "-" + hashSuffix(hp) + "\$default" else name)
        else if (given == null && name != "<init>" && (params.any(::isValueType) || retV)) name + "-" + hashSuffix(params, if (retV) ret else null) else name
    // a suspend function on the JVM: its continuation last, its result (or COROUTINE_SUSPENDED) an Object
    if (Regex("""attributes \{[^}]*\bsuspend\b""").containsMatchIn(fl[0]))
        return mangled to params.joinToString("", "(", "") { descOf(carrierOf(it), known) } + "Lkotlin/coroutines/Continuation;)Ljava/lang/Object;"
    // a value class's value is its carrier on the JVM
    return mangled to params.joinToString("", "(", ")") { descOf(carrierOf(it), known) } + (if (r == "V") r else descOf(carrierOf(ret), known))
}

/** A function's JVM name before any mangling: an accessor as getX, isX or setX. */
fun jvmName(k: KClass, callee: String): String {
    val raw = callee.removePrefix(k.name + ".").substringBefore('(')
    return when {
        raw.startsWith("<get-") -> raw.removePrefix("<get-").removeSuffix(">").let { if (Regex("is[A-Z].*").matches(it)) it else "get" + it.replaceFirstChar(Char::uppercaseChar) }
        raw.startsWith("<set-") -> "set" + raw.removePrefix("<set-").removeSuffix(">").let { if (Regex("is[A-Z].*").matches(it)) it.removePrefix("is") else it }.replaceFirstChar(Char::uppercaseChar)
        else -> raw
    }
}

/** The JVM kind of a descriptor's value on the stack: I (int, short, byte, char, boolean), J, F, D or L. */
fun stackKind(d: String): Char = when (d[0]) { 'I', 'S', 'B', 'C', 'Z' -> 'I'; 'J' -> 'J'; 'F' -> 'F'; 'D' -> 'D'; 'V' -> 'V'; else -> 'L' }

val GETF = Regex("""^\s*%(\S+) = kir\.get_field "([^"]+)" %(\S+) :""")
val SETF = Regex("""^\s*kir\.set_field "([^"]+)" %(\S+), %(\S+) :""")
val STRK = Regex("""^\s*%(\S+) = kir\.const "((?:[^"\\]|\\.)*)" ->""")
val FLTK = Regex("""^\s*%(\S+) = kir\.const 0x([0-9A-F]+) : f(32|64) ->""")
/** A float constant MLIR prints in decimal (it does when the decimal reads back to the same bits). */
val FLTD = Regex("""^\s*%(\S+) = kir\.const (-?\d+\.\d+e[+-]\d+) : f(32|64) ->""")
val TYPEOP = Regex("""^\s*%(\S+) = kir\.type_op "([A-Z_]+)" %(\S+) : !kir\.type<"(.*?)"> to "(.*?)" -> !kir\.type<"(.*)">$""")

/** The calls the member emitter lowers to JVM code of its own: identity, the primitive conversions K2 makes intrinsic, array reads. */
/** The primitive array element types: their descriptor. */
val PRIMARRAY = mapOf("Int" to "I", "Long" to "J", "Byte" to "B", "Short" to "S", "Char" to "C", "Double" to "D", "Float" to "F", "Boolean" to "Z")
val INTRINSIC: Set<String> = setOf("kotlin.internal.ir.EQEQ(kotlin.Any?,kotlin.Any?)", "kotlin.internal.ir.EQEQEQ(kotlin.Any?,kotlin.Any?)",
    "kotlin.Int.toChar()", "kotlin.<get-code>(kotlin.Char)", "kotlin.toRawBits(kotlin.Float)", "kotlin.toRawBits(kotlin.Double)",
    "kotlin.Long.times(kotlin.Int)", "kotlin.UByte.toInt()", "kotlin.UShort.toInt()", "kotlin.UInt.toInt()", "kotlin.UByte.toLong()",
    "kotlin.UShort.toLong()", "kotlin.UInt.toLong()", "kotlin.ULong.toLong()", "kotlin.ULong.toInt()", "kotlin.Comparable.compareTo(T of kotlin.Comparable)", "kotlin.IntArray.<get-size>()", "kotlin.LongArray.<get-size>()", "kotlin.IntArray.get(kotlin.Int)", "kotlin.LongArray.get(kotlin.Int)") + PRIMARRAY.keys.flatMap { a ->
    listOf("kotlin.${a}Array.<get-size>()", "kotlin.${a}Array.get(kotlin.Int)", "kotlin.${a}Array.set(kotlin.Int,kotlin.$a)", "kotlin.${a}Array.<init>(kotlin.Int)") } +
    listOf("UByte", "UShort", "UInt", "ULong").flatMap { u -> listOf("kotlin.${u}Array.<get-size>()", "kotlin.${u}Array.get(kotlin.Int)") } +
    setOf("kotlin.Array.<get-size>()", "kotlin.Int.inv()", "kotlin.Long.inv()", "kotlin.CharSequence.<get-length>()", "kotlin.CharSequence.get(kotlin.Int)",
        "kotlin.math.min(kotlin.Int,kotlin.Int)", "kotlin.math.max(kotlin.Int,kotlin.Int)", "kotlin.comparisons.minOf(kotlin.Int,kotlin.Int)", "kotlin.comparisons.maxOf(kotlin.Int,kotlin.Int)",
        "kotlin.math.min(kotlin.Long,kotlin.Long)", "kotlin.math.max(kotlin.Long,kotlin.Long)", "kotlin.comparisons.minOf(kotlin.Long,kotlin.Long)", "kotlin.comparisons.maxOf(kotlin.Long,kotlin.Long)")


/** Why a type_op cannot be emitted, or null: a coercion to Unit, a cast or test whose operand and target are both references,
 *  or a cast between two types of one JVM descriptor. */
fun typeOpProblem(m: MatchResult, known: Map<String, String>): String? {
    val op = m.groupValues[2]
    if (op == "IMPLICIT_COERCION_TO_UNIT") return null
    if (isValueType(m.groupValues[4]) && stackKind(descOf(m.groupValues[5], known)) == 'L') return null
    if (isValueType(m.groupValues[5]) && stackKind(descOf(carrierOf(m.groupValues[4]), known)) == 'L') return null
    val src = descOf(carrierOf(m.groupValues[4]), known); val to = descOf(carrierOf(m.groupValues[5]), known)
    if (op in setOf("IMPLICIT_CAST", "CAST", "IMPLICIT_NOTNULL") && (src == to || (stackKind(src) == 'L' && (stackKind(to) == 'L' || to in WRAP)))) return null
    if (op in setOf("INSTANCEOF", "NOT_INSTANCEOF") && stackKind(src) == 'L' && (stackKind(to) == 'L' || to in WRAP)) return null
    if (op == "SAFE_CAST" && stackKind(src) == 'L' && stackKind(to) == 'L' && !isValueType(m.groupValues[4]) && !isValueType(m.groupValues[5])) return null
    return "a type_op $op from $src to $to"
}

/** A primitive array of its vararg (intArrayOf etc.): that array, as built by kir.vararg. */
val ARRAYOF = Regex("""^kotlin\.(int|long|byte|short|char|double|float|boolean)ArrayOf\(kotlin\.(Int|Long|Byte|Short|Char|Double|Float|Boolean)Array\)$|^kotlin\.arrayOf\(kotlin\.Array<out T of kotlin\.arrayOf>\)$""")

/** The ops whose second operand is an Any? or a T: a primitive there is boxed first. */
val OBJARG1 = setOf("kotlin.String.plus(kotlin.Any?)", "kotlin.collections.plusAssign(kotlin.collections.MutableCollection<in T of kotlin.collections.plusAssign>,T of kotlin.collections.plusAssign)")

/** A class's public methods in its class file's order (reflection's order is the JVM's to choose, and varies by run). */
fun declared(c: Class<*>): List<java.lang.reflect.Method> {
    val order = try { c.classLoader?.getResourceAsStream(c.name.replace('.', '/') + ".class")?.use { java.lang.classfile.ClassFile.of().parse(it.readAllBytes()) }
        ?.methods()?.mapIndexed { i, m -> (m.methodName().stringValue() + m.methodType().stringValue()) to i }?.toMap() } catch (e: Exception) { null } ?: emptyMap()
    fun key(m: java.lang.reflect.Method) = m.name + java.lang.invoke.MethodType.methodType(m.returnType, m.parameterTypes).toMethodDescriptorString()
    return try { c.methods } catch (e: LinkageError) { emptyArray() }.sortedWith(compareBy<java.lang.reflect.Method> { order[key(it)] ?: Int.MAX_VALUE }.thenBy { key(it) })
}

/** A SAM conversion of a lambda made here: the lambda (a kir.lambda or son.defer) is made as the interface itself, as K2
 *  makes it, and the casts between are the same value. `lines` holds each line of the chain, the lambda's first; `iface` the
 *  interface and `sam` its one abstract method. */
class SamChain(val lines: Set<String>, val source: String, val iface: Class<*>, val sam: java.lang.reflect.Method)

/** The SAM conversions of a body that reach back, through casts only, to a lambda of the body used nowhere else. */
fun samChains(fl: List<String>, known: Map<String, String>): List<SamChain> {
    val out = ArrayList<SamChain>()
    fun uses(n: String, from: Int): Int { val u = Regex("""%${Regex.escape(n)}(?![0-9A-Za-z_])"""); var c = 0
        for (j in from until fl.size) { if (DEF.find(fl[j])?.groupValues?.get(1) == n) break; if (u.containsMatchIn(fl[j])) c++ }; return c }
    for ((j, l) in fl.withIndex()) { val m = TYPEOP.find(l) ?: continue; if (m.groupValues[2] != "SAM_CONVERSION") continue
        val iface = try { Class.forName(internalOf(m.groupValues[5].substringBefore('<'), known).replace('/', '.'), false, ClassLoader.getSystemClassLoader()) } catch (e: Throwable) { continue }
        if (!iface.isInterface) continue
        val objs = Any::class.java.methods.map { it.name to it.parameterTypes.toList() }.toSet()
        val sam = try { iface.methods.filter { java.lang.reflect.Modifier.isAbstract(it.modifiers) && (it.name to it.parameterTypes.toList()) !in objs }.singleOrNull() } catch (e: LinkageError) { null } ?: continue
        val chain = HashSet<String>(); chain.add(l)
        var x = m.groupValues[3]; var at = j; var src: String? = null
        while (true) { val d = (at - 1 downTo 0).firstOrNull { DEF.find(fl[it])?.groupValues?.get(1) == x } ?: break
            if (uses(x, d + 1) != 1) break
            val dl = fl[d]; chain.add(dl)
            val tm = TYPEOP.find(dl)
            if (tm != null && tm.groupValues[2] in setOf("IMPLICIT_CAST", "CAST")) { x = tm.groupValues[3]; at = d; continue }
            if (DEFER.find(dl) != null || LAMBDAOP.find(dl) != null) src = dl
            break }
        if (src != null) out.add(SamChain(chain, src, iface, sam)) }
    return out
}

val STRCAT = Regex("""^\s*%(\S+) = kir\.string_concat (.*) : (.*) -> !kir\.type<"kotlin\.String">$""")

val UNITK = Regex("""^\s*%(\S+) = kir\.const unit ->""")

/** Why a member cannot be emitted yet, or null: straight-line consts, own fields, primitive operators, calls of the class's own members, Any's constructor. */
fun memberProblem(k: KClass, callee: String, fl: List<String>, known: Map<String, String>, why: Map<String, String> = WHY): String? {
    val (name, desc) = memberSig(k, callee, fl, known)
    if (name.contains('<') && name != "<init>" && name != "<clinit>") return "a member named $name"
    if (jvmName(k, callee).contains('-')) return "a mangled member"
    if (k.value && callee.substringBefore('(').endsWith(".<init>") && !secondaryVctor(k, callee, fl) && fl.any { it.contains("kir.call") && !it.contains("\"kotlin.Any.<init>()\"") }) return "a value-class constructor with init code"
    // a suspend body needs its continuation state machine; an abstract one is only its CPS signature
    if (Regex("""attributes \{[^}]*\bsuspend\b""").containsMatchIn(fl[0]) && !isAbstract(fl)) return "a suspend function"
    // an internal member of a class has its module's name appended; a top-level internal function keeps its own
    if (k.kind != "FACADE" && fl[0].contains("access = \"internal\"") && !fl[0].contains("published_api")) return "an internal member (a module-mangled name)"
    val cells = fl.mapNotNull { CELL.find(it)?.groupValues?.get(1) }.toSet()
    val samLines = HashSet<String>().apply { samChains(fl, known).forEach { addAll(it.lines) } }
    for ((i, l) in fl.withIndex()) if (TRY.find(l) != null) {
        var d = 0; var j = i
        do { d += fl[j].count { it == '{' } - fl[j].count { it == '}' }; j++ } while (d > 0 && j < fl.size)
        if (j < fl.size && fl[j].trim() == "{") { do { d += fl[j].count { it == '{' } - fl[j].count { it == '}' }; j++ } while (d > 0 && j < fl.size) }
        if (fl.subList(i, j).any { it.trim() == "kir.break" || it.trim() == "kir.continue" }) return "a break or continue inside a try"
    }
    // a return out of a lambda to the function around it (K2 inlines let/run/forEach, so that return leaves the function):
    // a lambda kept as an object cannot leave its caller
    for ((i, l) in fl.withIndex()) if (LAMBDAOP.find(l) != null) {
        var d = 0; var j = i
        do { d += fl[j].count { it == '{' } - fl[j].count { it == '}' }; j++ } while (d > 0 && j < fl.size)
        if (nonLocal(fl.subList(i, j)) && inlineUse(fl.subList(j, fl.size), LAMBDAOP.find(l)!!.groupValues[1]) == null) return "a non-local return out of a lambda not given to let or run"
    }
    // a suspend lambda: its own class, a state machine over one receiver, with no lambda or try inside it yet
    for ((i, l) in fl.withIndex()) { val st = LAMBDAOP.find(l)?.groupValues?.get(4) ?: DEFER.find(l)?.groupValues?.get(4) ?: continue
        if (!st.contains("SuspendFunction")) continue
        val body = DEFER.find(l)?.let { ROWS[it.groupValues[2]]?.lines } ?: run { var d = 0; var j = i
            do { d += fl[j].count { it == '{' } - fl[j].count { it == '}' }; j++ } while (d > 0 && j < fl.size); fl.subList(i + 1, j) }
        if (!st.contains("SuspendFunction1<")) return "a suspend lambda of other than one parameter"
        if (body.any { LAMBDAOP.find(it) != null || DEFER.find(it) != null || TRY.find(it) != null }) return "a suspend lambda holding a lambda or a try" }
    // a son.defer: its row's body is part of this member, checked as its own scope (its names are its own)
    for (l in fl) DEFER.find(l)?.let { dm -> val row = ROWS[dm.groupValues[2]] ?: return "a son.defer of no row: " + dm.groupValues[2]
        memberProblem(k, callee, listOf(fl[0]) + row.lines.drop(1), known, why)?.let { return it } }
    for (l in fl.drop(1)) {
        val t = l.trim()
        if (t == "}" || t.startsWith("^bb0")) continue
        if (CELL.find(l) != null || CELLGET.find(l) != null || CELLSET.find(l) != null || WHILE.find(l) != null) continue
        if (t == "} body {" || t == "kir.break" || t == "kir.continue") continue
        if (TRY.find(l) != null || t == "} {" || t == "{" || t == "kir.unreachable" || CATCH.find(l) != null || CATCHP.find(l) != null || THROW.find(l) != null) continue
        if (KONST.find(l) != null || UNITK.find(l) != null || RET.find(l) != null || YIELD.find(l) != null || LIVE.find(l) != null) continue
        GETS.find(l)?.let { m -> if (staticAt(m.groupValues[2], known) == null) return "a static outside: " + m.groupValues[2]
            // a module static is set by its facade's initializer: without that, a read would see null
            STATICS[m.groupValues[2]]?.let { (fk, _) -> val init = fk.funcs.keys.firstOrNull { it.substringBefore('(').endsWith(".<clinit>") }
                if (init == null || init in why) return "a static whose initializer is not emitted: " + m.groupValues[2] } }?.let { continue }
        if (GETS.find(l) != null) continue
        if (SPREAD.find(l) != null) continue
        VARARG.find(l)?.let { m -> if (varargSpread(m) && m.groupValues[2].split(",").size != 1) return "a vararg passing an array through" }?.let { continue }
        if (VARARG.find(l) != null) continue
        SETS.find(l)?.let { m -> if (STATICS[m.groupValues[1]] == null) return "a write of a static outside: " + m.groupValues[1] }
        if (SETS.find(l) != null) continue
        if (STRK.find(l) != null || FLTK.find(l) != null || FLTD.find(l) != null || STRCAT.find(l) != null) continue
        OBJ.find(l)?.let { m -> if (instanceOf(m.groupValues[2]) == null && m.groupValues[2] !in BUILTINCOMP && outerObject(m.groupValues[2], known) == null) return "an object outside: " + m.groupValues[2] }?.let { continue }
        if (OBJ.find(l) != null) continue
        if (samLines.contains(l)) continue
        TYPEOP.find(l)?.let { m -> typeOpProblem(m, known)?.let { return it }; null }?.let { continue }
        if (TYPEOP.find(l) != null) continue
        if (WHEN.find(l) != null || t == "kir.branch cond {" || t == "} then {") continue
        if (LAMBDAOP.find(l) != null || DEFER.find(l) != null) continue
        if (t.startsWith("kir.return") && t.contains("{target")) return "a non-local return"
        GETF.find(l)?.let { m -> val fq = unescape(m.groupValues[2]); if (!fq.startsWith(k.name + ".") || k.fields.none { it.first == fq.removePrefix(k.name + ".") }) return "a field of another class"; null }?.let { continue }
        if (GETF.find(l) != null) continue
        SETF.find(l)?.let { m -> val fq = unescape(m.groupValues[1]); if (!fq.startsWith(k.name + ".") || k.fields.none { it.first == fq.removePrefix(k.name + ".") }) return "a field of another class" }
        if (SETF.find(l) != null) continue
        val c = CALL.find(l) ?: return "an op: " + t.substringAfter("= ").substringBefore(' ')
        val n = unescape(c.groupValues[2])
        if (n in RANGES || n in OPS || n in IEEE) continue
        if (OWNER[n] == null && extern(n, known) != null) continue
        if (n == "kotlin.Any.<init>()" || n == "kotlin.enumValueOf(kotlin.String)" || n == "kotlin.arrayOfNulls(kotlin.Int)" || ARRAYOF.matches(n) || n in ARITH || n in CMP || n in INTRINSIC || FNINVOKE.containsMatchIn(n) || STDINLINE.containsMatchIn(n)) continue
        val owner = OWNER[n]
        if (owner != null) {
            val ofl = owner.funcs.getValue(n)
            // a call K2 inlines, whose body builds a local class: K2 regenerates that class per call site, which kir does not yet
            if (ofl[0].contains("inline_fun") && ofl.any { l -> CALL.find(l)?.groupValues?.get(2)?.let(::unescape)?.let { it.substringBefore('(').endsWith(".<init>") && OWNER[it]?.access == "local" || OWNER[it]?.let { o -> Regex("""\$\d+$""").containsMatchIn(o.internal ?: "") } == true } == true })
                return "calls an inline function that builds a class (K2 regenerates it per call site)"
            if (isUnderlyingGetter(owner, ofl)) continue
            if (isPrivateAccessor(ofl)) { if (owner !== k || (accessorField(ofl) == null && staticRead(ofl) == null)) return "a private accessor of another class"
                // a private top-level val's getter, which K2 does not write: its read is the static read, under that static's conditions
                staticRead(ofl)?.let { st -> STATICS[st]?.let { (fk, _) -> val init = fk.funcs.keys.firstOrNull { it.substringBefore('(').endsWith(".<clinit>") }
                    if (init == null || init in why) return "a static whose initializer is not emitted: $st" } }
                continue }
            if (n in why) return "calls a function not emitted"; continue }
        // a suspend function's call, in the suspend lambda that holds it (Kotlin admits no other)
        if (suspendExtern(n, known) != null) continue
        return "calls outside: " + n
    }
    if (desc.contains("Lkotlin/U") ) return "an unsigned value class in the signature"
    return null
}

/** A member's body: SSA names to locals, `this` in slot 0. */
class MemberEmitter(val c: java.lang.classfile.CodeBuilder, val k: KClass, val fl: List<String>, val known: Map<String, String>, val impl: Boolean = false,
    val sig: Pair<String, String>? = null, val lams: MutableList<Lam> = ArrayList(), val vctor: Boolean = false, val frame: Frame? = null) {
    /** In a value class's secondary constructor: the receiver's name (it has no value), and the name the delegation gives the carrier. */
    var thisName: String? = null; var vres: String? = null
    /** A kir type's descriptor as a local holds it: a non-null value class as its carrier. */
    fun d(t: String) = descOf(carrierOf(t), known)
    fun boxV(t: String) { val i = vInternal(t); c.invokestatic(ClassDesc.ofInternalName(i), "box-impl", java.lang.constant.MethodTypeDesc.ofDescriptor("(" + d(t) + ")L" + i + ";")) }
    fun unboxV(t: String) { val i = ClassDesc.ofInternalName(vInternal(t)); c.checkcast(i); c.invokevirtual(i, "unbox-impl", java.lang.constant.MethodTypeDesc.ofDescriptor("()" + d(t))) }
    /** A value of kir type t on the stack, as descriptor `to`: a value class boxed by its box-impl where a reference is wanted. */
    fun coerceFrom(t: String, to: String) {
        val fd = d(t); if (fd == to || to == "V") return
        if (isValueType(t) && stackKind(to) == 'L') { boxV(t); if (to != "L${vInternal(t)};" && to != "Ljava/lang/Object;") c.checkcast(ClassDesc.ofDescriptor(to)); return }
        coerce(fd, to)
    }
    /** A value of descriptor `from` on the stack, as kir type t holds it: a reference unboxed by unbox-impl into a value class. */
    fun coerceTo(from: String, t: String) {
        val td = d(t); if (from == td) return
        if (isValueType(t) && stackKind(from) == 'L') { unboxV(t); return }
        coerce(from, td)
    }
    val at = HashMap<String, Int>(); val kindAt = HashMap<Int, Char>(); var slot = 0
    val own = ClassDesc.ofInternalName(k.internal!!)
    fun local(kd: Char): Int { val s = slot; slot += if (kd == 'J' || kd == 'D') 2 else 1; kindAt[s] = kd; return s }
    /** names defined as Unit (no slot): read as Unit.INSTANCE, never as a value an earlier region left under the name */
    val units = HashSet<String>()
    fun unitName(n: String) { at.remove(n); units.add(n) }
    /** a name's stack kind: its slot's, or a reference for a Unit name (read as Unit.INSTANCE) */
    fun kindOf(n: String): Char = at[n]?.let { kindAt.getValue(it) } ?: if (n in units) 'L' else kindAt.getValue(at.getValue(n))
    fun load(n: String) { if (n !in at && n in units) { c.getstatic(ClassDesc.ofInternalName("kotlin/Unit"), "INSTANCE", ClassDesc.ofInternalName("kotlin/Unit")); return }
        val s = at.getValue(n); when (kindAt.getValue(s)) { 'I' -> c.iload(s); 'J' -> c.lload(s); 'F' -> c.fload(s); 'D' -> c.dload(s); else -> c.aload(s) } }
    fun store(n: String, kd: Char) { val s = local(kd); when (kd) { 'I' -> c.istore(s); 'J' -> c.lstore(s); 'F' -> c.fstore(s); 'D' -> c.dstore(s); else -> c.astore(s) }; at[n] = s; units.remove(n) }
    fun fieldDesc(f: String) = descOf(k.fields.first { it.first == f }.second, known)
    fun run() = scoped(fl[0], FUNC.find(fl[0])!!.groupValues[1].removeSurrounding("\"").let(::unescape)) { run0() }
    fun run0() {
        frame?.let { runFrame(it); return }
        val m = FUNC.find(fl[0])!!
        val ps0 = splitTop(m.groupValues[2]).map { cellParam(it.trim(), known).removePrefix("!kir.type<\"").removeSuffix("\">").replace("\\\"", "\"") }
        val names0 = ENTRY.find(fl[1])?.groupValues?.get(1)?.let(::splitTop)?.map { it.substringBefore(":").trim().removePrefix("%") } ?: emptyList()
        // a secondary constructor's receiver is not a parameter of its constructor-impl
        if (vctor) thisName = names0[0]
        val ps = if (vctor) ps0.drop(1) else ps0; val names = if (vctor) names0.drop(1) else names0
        val callee0 = FUNC.find(fl[0])!!.groupValues[1].trim('"').let(::unescape)
        val (name, desc) = sig ?: if (impl) implSig(k, callee0, fl, known) else memberSig(k, callee0, fl, known)
        val pd = paramDescs(desc).let { if (k.kind == "FACADE" || impl || isStaticFn(fl)) it else listOf("L${k.internal};") + it }
        ps.forEachIndexed { i, t -> val s = local(stackKind(pd[i])); at[names[i]] = s; if (t.startsWith("kotlin.jvm.internal.Ref.")) refs[names[i]] = t }
        // the vars a lambda or a son.defer here captures: each a kotlin.jvm.internal.Ref the lambda shares, as K2 shares it
        run { val cellNames = fl.mapNotNull { CELL.find(it)?.groupValues?.get(1) }.toSet()
            for ((i, l) in fl.withIndex()) {
                if (LAMBDAOP.find(l) != null) { var dd = 0; var j = i
                    do { dd += fl[j].count { it == '{' } - fl[j].count { it == '}' }; j++ } while (dd > 0 && j < fl.size)
                    if (!nonLocal(fl.subList(i, j))) capturesOf(fl.subList(i, j)).filter { it in cellNames }.forEach { sharedCells.add(it) } }
                DEFER.find(l)?.let { dm -> deferOperands(dm).map { it.first }.filter { it in cellNames }.forEach { sharedCells.add(it) } }
                // a cell passed to a lifted local function, which takes it as the Ref it shares
                CALL.find(l)?.let { cm -> Regex("""%([^\s,)]+)""").findAll(cm.groupValues[3]).map { it.groupValues[1] }.filter { it in cellNames }.forEach { sharedCells.add(it) } } } }
        // Son stage 2 (kir-cell-escape) decides each cell exactly: a name is shared when a cell of that name escapes
        run { val marked = fl.filter { CELL.find(it) != null && it.contains("escapes = ") }
            if (marked.isNotEmpty()) { sharedCells.clear()
                for (l in marked) if (l.contains("escapes = true")) sharedCells.add(CELL.find(l)!!.groupValues[1]) } }
        // a parameter boxed by an override's signature: unboxed into a local as its own type holds it
        ps.forEachIndexed { i, t -> val own = d(t); if ((i > 0 || vctor) && pd[i] != own && stackKind(pd[i]) == 'L' && (stackKind(own) != 'L' || isValueType(t))) {
            c.aload(at.getValue(names[i])); coerceTo(pd[i], t); store(names[i], stackKind(own)) } }
        rk = stackKind(desc.substringAfter(')')); rdesc = desc.substringAfter(')')
        self = FUNC.find(fl[0])!!.groupValues[1].trim('"').let(::unescape)
        selfName = name
        if (fl[0].contains("tailrec")) { tails.addAll(tailNames(fl)); paramSlots.addAll(names.map { at.getValue(it) }) }
        // a non-null reference parameter of a non-private function is checked on entry, as K2's JVM backend does
        // (kir keeps no source parameter names, so the message names it by position)
        // a $default form checks nothing: the function it calls does
        if (!fl[0].contains("default_stub")) ps.forEachIndexed { i, t -> if ((i > 0 || k.kind == "FACADE" || vctor) && !t.trimEnd().endsWith("?") && stackKind(d(t)) == 'L' && !Regex("""^[^\s<]+ of .*""").matches(t)) {
            c.aload(at.getValue(names[i])); c.ldc(c.constantPool().stringEntry("p$i"))
            c.invokestatic(ClassDesc.ofInternalName("kotlin/jvm/internal/Intrinsics"), "checkNotNullParameter", java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;Ljava/lang/String;)V")) } }
        c.labelBinding(top)
        block(fl.subList(2, fl.size - 1))
    }

    var rk = 'V'
    var rdesc = "V"
    var selfName = ""
    var self = ""
    val top: java.lang.classfile.Label = c.newLabel()
    /** In a tailrec function: the names whose value is the function's result, and the parameters' slots. */
    val tails = HashSet<String>(); val paramSlots = ArrayList<Int>()
    /** The vars shared with a lambda, by name: their Ref class's Kotlin name (kotlin.jvm.internal.Ref.IntRef). */
    val refs = HashMap<String, String>(); val sharedCells = HashSet<String>()

    /** Box a primitive on the stack of kind kd into its wrapper (Kotlin's boxing of a value typed Any). */
    fun box(kd: Char) {
        val (w, p) = when (kd) { 'I' -> "java/lang/Integer" to "I"; 'J' -> "java/lang/Long" to "J"; 'F' -> "java/lang/Float" to "F"; 'D' -> "java/lang/Double" to "D"; else -> return }
        c.invokestatic(ClassDesc.ofInternalName(w), "valueOf", java.lang.constant.MethodTypeDesc.ofDescriptor("($p)L$w;"))
    }
    /** True when the last line emitted jumped (a return): nothing after it in its region runs. */
    var jumped = false
    /** The names bound to `kir.const true`: a branch whose condition yields one is the else. */
    val trues = HashSet<String>()

    /** The lines of a region, a kir.when taken whole; the name the region yields, if it yields one. */
    fun block(ls: List<String>): String? {
        var y: String? = null; var i = 0
        while (i < ls.size) {
            // a name defined again by a region op (when, try, lambda) is a new value too: the old one's facts do not hold
            DEF.find(ls[i])?.let { nothings.remove(it.groupValues[1]); trues.remove(it.groupValues[1]) }
            val w = WHEN.find(ls[i])
            if (w != null) {
                var d = 0; var j = i
                do { d += ls[j].count { it == '{' } - ls[j].count { it == '}' }; j++ } while (d > 0 && j < ls.size)
                whenOp(w.groupValues[1], w.groupValues[2].removePrefix("!kir.type<\"").removeSuffix("\">"), ls.subList(i, j))
                i = j; continue
            }
            val tm = TRY.find(ls[i])
            if (tm != null) {
                var d = 0; var j = i
                do { d += ls[j].count { it == '{' } - ls[j].count { it == '}' }; j++ } while (d > 0 && j < ls.size)
                val k0 = j
                if (j < ls.size && ls[j].trim() == "{") { do { d += ls[j].count { it == '{' } - ls[j].count { it == '}' }; j++ } while (d > 0 && j < ls.size) }
                tryOp(tm.groupValues[1], tm.groupValues[2], ls.subList(i, k0), if (j > k0) ls.subList(k0 + 1, j - 1) else null)
                i = j; continue
            }
            val wl = WHILE.find(ls[i])
            if (wl != null) {
                var d = 0; var j = i
                do { d += ls[j].count { it == '{' } - ls[j].count { it == '}' }; j++ } while (d > 0 && j < ls.size)
                whileOp(ls.subList(i, j)); i = j; continue
            }
            val lm = LAMBDAOP.find(ls[i])
            if (lm != null) {
                var d = 0; var j = i
                do { d += ls[j].count { it == '{' } - ls[j].count { it == '}' }; j++ } while (d > 0 && j < ls.size)
                if (nonLocal(ls.subList(i, j))) inlined[lm.groupValues[1]] = lm to ls.subList(i, j) else lambdaOp(lm, ls.subList(i, j))
                i = j; continue
            }
            jumped = false
            line(ls[i])?.let { y = it }
            i++
        }
        return y
    }

    /** A lambda: its body a private static method of the captures then the parameters, the value a FunctionN made by
     *  LambdaMetafactory over it (as K2's indy lambdas), the captures its call-site arguments. */
    fun lambdaOp(m: MatchResult, region: List<String>) {
        val caps = capturesOf(region)
        if (m.groupValues[4].contains("SuspendFunction")) {
            val at0s = fl.indexOfFirst { it === region[0] }
            val capT = caps.map { refs[it]?.let { r -> "!kir.type<\"$r\">" } ?: (if (at0s >= 0) rawTypeAt(fl, it, at0s) else null) ?: rawTypeOf(fl, it) ?: throw IllegalStateException("no type for captured %$it") }
            val pT = splitTop(m.groupValues[2]).map { it.trim() }
            val pN = ENTRY.find(region[1])!!.groupValues[1].let(::splitTop).map { it.substringBefore(":").trim() }
            val bb = "  ^bb0(" + (caps.map { "%$it" } + pN).zip(capT + pT).joinToString(", ") { (a, b) -> "$a: $b" } + "):"
            suspendLambda(m.groupValues[1], listOf("  kir.func @\"invokeSuspend\" (" + (capT + pT).joinToString(", ") + ") -> " + m.groupValues[3] + " {", bb) +
                region.subList(2, region.size - 1) + listOf("  }"), caps, capT, pT); return }
        // a capture's type is its definition's in scope here (the printer numbers sibling regions alike)
        val at0 = fl.indexOfFirst { it === region[0] }
        val capT = caps.map { refs[it]?.let { r -> "!kir.type<\"$r\">" } ?: (if (at0 >= 0) rawTypeAt(fl, it, at0) else null) ?: rawTypeOf(fl, it) ?: throw IllegalStateException("no type for captured %$it") }
        val entry = region.getOrNull(1)?.takeIf { it.trim().startsWith("^bb0(") }
        val pT = if (m.groupValues[2].isBlank()) emptyList() else splitTop(m.groupValues[2]).map { it.trim() }
        val pN = entry?.let { ENTRY.find(it)!!.groupValues[1] }?.let(::splitTop)?.map { it.substringBefore(":").trim() } ?: emptyList()
        val retRaw = m.groupValues[3]
        fun kt(raw: String) = raw.removePrefix("!kir.type<\"").removeSuffix("\">").replace("\\\"", "\"")
        val retT = kt(retRaw)
        val n = LAMN.merge(k.internal!!, 1, Int::plus)!! - 1
        val lname = selfName.substringBefore('-').replace("<init>", "_init_").replace("<clinit>", "_clinit_") + "\$lambda\$" + n
        val all = capT + pT
        val header = "  kir.func @\"$lname\" (" + all.joinToString(", ") + ") -> " + retRaw + " {"
        val bb = "  ^bb0(" + (caps.map { "%$it" } + pN).zip(all).joinToString(", ") { (a, b) -> "$a: $b" } + "):"
        val body = region.subList(if (entry != null) 2 else 1, region.size - 1)
        lams.add(Lam(lname, listOf(header, bb) + body + listOf("  }")))
        val implDesc = "(" + all.joinToString("") { d(kt(it)) } + ")" + lamRet(retT)
        LAMDESC[lname] = implDesc
        val arity = pT.size
        val fn = "kotlin/jvm/functions/Function$arity"
        fun boxed(dd: String) = WRAP[dd]?.let { "L" + it.first + ";" } ?: dd
        val inst = "(" + pT.joinToString("") { boxed(d(kt(it))) } + ")" + boxed(lamRet(retT))
        val md = java.lang.constant.MethodTypeDesc::ofDescriptor
        val own = ClassDesc.ofInternalName(k.internal)
        val bsm = java.lang.constant.MethodHandleDesc.ofMethod(java.lang.constant.DirectMethodHandleDesc.Kind.STATIC, ClassDesc.of("java.lang.invoke.LambdaMetafactory"), "metafactory",
            md("(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;"))
        lambdaIndy(samBy[region[0]], caps, capT.joinToString("") { d(kt(it)) }, lname, implDesc, pT.map { d(kt(it)) }, lamRet(retT))
        store(m.groupValues[1], 'L')
    }

    /** A son.defer: its row a private static method of the row's block arguments (the captures, then the parameters), as
     *  lambdaOp makes of an inline body; the value a FunctionN over it, the defer's operands its call-site arguments. */
    /** The SAM conversions of this body (see samChains): by the lambda's line, and every line of each chain. */
    val samBy: HashMap<String, SamChain> by lazy { HashMap<String, SamChain>().apply { samChains(fl, known).forEach { put(it.source, it) } } }
    val samLines: Set<String> by lazy { HashSet<String>().apply { samBy.values.forEach { addAll(it.lines) } } }

    /** A lambda's value: an indy over its body, as a FunctionN, or (a SAM chain's source) as the interface itself. */
    fun lambdaIndy(sam: SamChain?, caps: List<String>, capD: String, lname: String, implDesc: String, pD: List<String>, rD: String) {
        val md = java.lang.constant.MethodTypeDesc::ofDescriptor
        fun boxed(dd: String) = WRAP[dd]?.let { "L" + it.first + ";" } ?: dd
        val bsm = java.lang.constant.MethodHandleDesc.ofMethod(java.lang.constant.DirectMethodHandleDesc.Kind.STATIC, ClassDesc.of("java.lang.invoke.LambdaMetafactory"), "metafactory",
            md("(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;"))
        val implH = java.lang.constant.MethodHandleDesc.ofMethod((if (k.kind == "INTERFACE") java.lang.constant.DirectMethodHandleDesc.Kind.INTERFACE_STATIC else java.lang.constant.DirectMethodHandleDesc.Kind.STATIC), ClassDesc.ofInternalName(k.internal!!), lname, md(implDesc))
        for (x in caps) load(x)
        if (sam == null) {
            val fn = "kotlin/jvm/functions/Function${pD.size}"
            c.invokedynamic(java.lang.constant.DynamicCallSiteDesc.of(bsm, "invoke", md("($capD)L$fn;"),
                md("(" + "Ljava/lang/Object;".repeat(pD.size) + ")Ljava/lang/Object;"), implH, md("(" + pD.joinToString("") { boxed(it) } + ")" + boxed(rD))))
        } else {
            val sd = java.lang.invoke.MethodType.methodType(sam.sam.returnType, sam.sam.parameterTypes).toMethodDescriptorString()
            val sp = paramDescs(sd); val sr = sd.substringAfter(')')
            val inst = "(" + pD.withIndex().joinToString("") { (i, p) -> if (stackKind(sp[i]) != 'L') p else boxed(p) } + ")" + (if (sr == "V") "V" else if (stackKind(sr) != 'L') rD else boxed(rD))
            c.invokedynamic(java.lang.constant.DynamicCallSiteDesc.of(bsm, sam.sam.name, md("($capD)L" + sam.iface.name.replace('.', '/') + ";"), md(sd), implH, md(inst)))
        }
    }

    fun deferOp(dm: MatchResult) {
        val row = ROWS.getValue(dm.groupValues[2])
        val ops = deferOperands(dm)
        val caps = ops.map { it.first }; val capT = ops.map { (n0, t) -> refs[n0]?.let { r -> "!kir.type<\"$r\">" } ?: t }
        if (dm.groupValues[4].contains("SuspendFunction")) {
            suspendLambda(dm.groupValues[1], listOf("  kir.func @\"invokeSuspend\" (" + (capT + row.params).joinToString(", ") + ") -> " + row.result + " {") + row.lines.drop(1),
                caps, capT, row.params); return }
        fun kt(raw: String) = raw.removePrefix("!kir.type<\"").removeSuffix("\">").replace("\\\"", "\"")
        val pT = row.params; val retRaw = row.result; val retT = kt(retRaw)
        val n = LAMN.merge(k.internal!!, 1, Int::plus)!! - 1
        val lname = selfName.substringBefore('-').replace("<init>", "_init_").replace("<clinit>", "_clinit_") + "\$lambda\$" + n
        val all = capT + pT
        val header = "  kir.func @\"$lname\" (" + all.joinToString(", ") + ") -> " + retRaw + " {"
        lams.add(Lam(lname, listOf(header) + row.lines.drop(1)))
        val implDesc = "(" + all.joinToString("") { d(kt(it)) } + ")" + lamRet(retT)
        LAMDESC[lname] = implDesc
        val arity = pT.size
        val fn = "kotlin/jvm/functions/Function$arity"
        fun boxed(dd: String) = WRAP[dd]?.let { "L" + it.first + ";" } ?: dd
        val inst = "(" + pT.joinToString("") { boxed(d(kt(it))) } + ")" + boxed(lamRet(retT))
        val md = java.lang.constant.MethodTypeDesc::ofDescriptor
        val own = ClassDesc.ofInternalName(k.internal)
        val bsm = java.lang.constant.MethodHandleDesc.ofMethod(java.lang.constant.DirectMethodHandleDesc.Kind.STATIC, ClassDesc.of("java.lang.invoke.LambdaMetafactory"), "metafactory",
            md("(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;"))
        lambdaIndy(samBy[dm.value], caps, capT.joinToString("") { d(kt(it)) }, lname, implDesc, pT.map { d(kt(it)) }, lamRet(retT))
        store(dm.groupValues[1], 'L')
    }

    /** A suspend lambda's value: a new instance of its frame class over the captures (no completion yet: create gives one). */
    fun suspendLambda(res: String, sfl: List<String>, caps: List<String>, capT: List<String>, pT: List<String>) {
        fun kt(raw: String) = raw.removePrefix("!kir.type<\"").removeSuffix("\">").replace("\\\"", "\"")
        val base = k.internal + "$" + selfName.substringBefore('-')
        val internal = base + "$" + SUSPN.merge(base, 1, Int::plus)!!
        val capD = capT.map { d(kt(it)) }
        SUSPS.add(Susp(k, Frame(internal, capD, d(kt(pT[0]))), sfl))
        val sc = ClassDesc.ofInternalName(internal)
        c.new_(sc); c.dup(); for (x in caps) load(x); c.aconst_null()
        c.invokespecial(sc, "<init>", java.lang.constant.MethodTypeDesc.ofDescriptor("(" + capD.joinToString("") + "Lkotlin/coroutines/Continuation;)V"))
        store(res, 'L')
    }

    /** invokeSuspend: the captures and receiver from the frame's fields, then the label's switch: 0 starts the body, n resumes
     *  after the n-th suspension point. */
    fun runFrame(f: Frame) {
        val names = ENTRY.find(fl[1])!!.groupValues[1].let(::splitTop).map { it.substringBefore(":").trim().removePrefix("%") }
        val types = FUNC.find(fl[0])!!.groupValues[2].let(::splitTop).map { it.trim().removePrefix("!kir.type<\"").removeSuffix("\">") }
        rk = 'L'; rdesc = "Ljava/lang/Object;"; self = "invokeSuspend"; selfName = "invokeSuspend"
        local('L'); local('L')
        val fc = ClassDesc.ofInternalName(f.internal); val md = java.lang.constant.MethodTypeDesc::ofDescriptor
        c.aload(1); c.invokestatic(ClassDesc.ofInternalName("kotlin/ResultKt"), "throwOnFailure", md("(Ljava/lang/Object;)V"))
        val n = fl.count { l -> CALL.find(l)?.let { OWNER[unescape(it.groupValues[2])] == null && suspendExtern(unescape(it.groupValues[2]), known) != null } == true }
        f.resumes = List(n) { c.newLabel() }
        val start = c.newLabel(); val bad = c.newLabel()
        c.aload(0); c.getfield(fc, "label", java.lang.constant.ConstantDescs.CD_int)
        c.tableswitch(0, n, bad, listOf(java.lang.classfile.instruction.SwitchCase.of(0, start)) + f.resumes.mapIndexed { i, lb -> java.lang.classfile.instruction.SwitchCase.of(i + 1, lb) })
        c.labelBinding(bad)
        val ise = ClassDesc.ofInternalName("java/lang/IllegalStateException")
        c.new_(ise); c.dup(); c.ldc(c.constantPool().stringEntry("call to 'resume' before 'invoke' with coroutine")); c.invokespecial(ise, "<init>", md("(Ljava/lang/String;)V")); c.athrow()
        c.labelBinding(start)
        for ((i, nm) in names.withIndex()) { c.aload(0)
            if (i < f.capD.size) { c.getfield(fc, "\$c$i", ClassDesc.ofDescriptor(f.capD[i])); store(nm, stackKind(f.capD[i]))
                if (types[i].startsWith("kotlin.jvm.internal.Ref.")) refs[nm] = types[i] }
            else { c.getfield(fc, "L\$0", java.lang.constant.ConstantDescs.CD_Object); c.checkcast(ClassDesc.ofDescriptor(f.recvD)); store(nm, 'L') } }
        block(fl.subList(2, fl.size - 1))
    }

    /** A suspension point: every value in scope kept in the frame, the label set, the call made with the frame as its continuation;
     *  COROUTINE_SUSPENDED returned as is, and on resume the values read back and the result taken from invokeSuspend's argument. */
    fun suspendCall(e: Ext, l: String, res: String, args: List<String>) {
        val f = frame!!; val fc = ClassDesc.ofInternalName(f.internal); val md = java.lang.constant.MethodTypeDesc::ofDescriptor
        val i = f.next++
        val idx = fl.indexOfFirst { it === l }
        val counts = HashMap<Char, Int>(); val spills = ArrayList<Triple<String, String, String>>()
        // stage 1 names what the coroutine needs on resume; stage 0 keeps everything in scope
        val live = fl.getOrNull(idx - 1)?.let(::liveNames)
        for (nm in visibleAt(fl, idx)) { val s = at[nm] ?: continue; if (nm in units || nm == res || (live != null && nm !in live)) continue
            val kd = kindAt.getValue(s); val j = counts.merge(kd, 1, Int::plus)!! - 1 + (if (kd == 'L') 1 else 0)
            val fname = "$kd\$$j"; val fd = if (kd == 'L') "Ljava/lang/Object;" else kd.toString()
            f.fields[fname] = fd; c.aload(0); load(nm); c.putfield(fc, fname, ClassDesc.ofDescriptor(fd)); spills.add(Triple(nm, fname, fd)) }
        c.aload(0); c.loadConstant(i + 1); c.putfield(fc, "label", java.lang.constant.ConstantDescs.CD_int)
        val st = CALLTYPES.find(l)!!; val sa = splitTop(st.groupValues[1]).map { it.trim().removePrefix("!kir.type<\"").removeSuffix("\">") }
        val pw = listOf("L${e.owner};") + paramDescs(e.desc).dropLast(1)
        for ((j, x) in args.withIndex()) { load(x); coerceFrom(sa[j], pw[j]) }
        c.aload(0)
        if (e.op == 'i') c.invokeinterface(ClassDesc.ofInternalName(e.owner), e.name, md(e.desc)) else c.invokevirtual(ClassDesc.ofInternalName(e.owner), e.name, md(e.desc))
        val cont = c.newLabel()
        c.dup(); c.invokestatic(ClassDesc.ofInternalName("kotlin/coroutines/intrinsics/IntrinsicsKt"), "getCOROUTINE_SUSPENDED", md("()Ljava/lang/Object;"))
        c.if_acmpne(cont); c.areturn()
        c.labelBinding(f.resumes[i])
        for ((nm, fname, fd) in spills) { c.aload(0); c.getfield(fc, fname, ClassDesc.ofDescriptor(fd))
            if (fd == "Ljava/lang/Object;") { val raw = rawTypeAt(fl, nm, idx) ?: ""
                val want = if (nm in refs) "L" + refOf(d(Regex("""!kir\.cell<"((?:[^"\\]|\\.)*)">""").find(raw)!!.groupValues[1])).first + ";"
                    else d((KTYPE.find(raw) ?: Regex("""!kir\.cell<"((?:[^"\\]|\\.)*)">""").find(raw))!!.groupValues[1])
                if (want != fd) c.checkcast(ClassDesc.ofDescriptor(want)) }
            storeSlot(at.getValue(nm)) }
        c.aload(1)
        c.labelBinding(cont)
        val rt = st.groupValues[2]
        if (rt == "kotlin.Unit") c.pop() else { coerceTo("Ljava/lang/Object;", rt); store(res, stackKind(d(rt))) }
    }

    fun fnInvoke(ar: Int) = c.invokeinterface(ClassDesc.ofInternalName("kotlin/jvm/functions/Function$ar"), "invoke",
        java.lang.constant.MethodTypeDesc.ofDescriptor("(" + "Ljava/lang/Object;".repeat(ar) + ")Ljava/lang/Object;"))
    /** Lambdas with a non-local return, held to be emitted in place at their let/run (their names: the op, the region). */
    val inlined = HashMap<String, Pair<MatchResult, List<String>>>()
    /** The inlined lambdas open around the current line: each one's end label, result slot (-1 for none) and result type. */
    val inlines = ArrayList<Triple<java.lang.classfile.Label, IntArray, String>>()
    var inlineJumps = 0

    /** let/run over a lambda with a non-local return: its body in place (as K2 inlines it). The parameter is the receiver;
     *  the lambda's own return gives the result and jumps past the body; a return to the function returns from the method. */
    fun inlineLet(lm: MatchResult, region: List<String>, args: List<String>, r: String, sa: List<String>, rt: String) {
        val entry = region.getOrNull(1)?.takeIf { it.trim().startsWith("^bb0(") }
        val pN = entry?.let { ENTRY.find(it)!!.groupValues[1] }?.let(::splitTop)?.map { it.substringBefore(":").trim().removePrefix("%") } ?: emptyList()
        val pT = if (lm.groupValues[2].isBlank()) emptyList() else splitTop(lm.groupValues[2]).map { it.trim().removePrefix("!kir.type<\"").removeSuffix("\">").replace("\\\"", "\"") }
        if (args.size == 2 && pN.isNotEmpty()) { load(args[0]); coerce(d(sa[0]), d(pT[0])); store(pN[0], stackKind(d(pT[0]))) }
        val end = c.newLabel()
        val none = rt == "kotlin.Unit" || rt == "kotlin.Nothing"
        val slot = IntArray(1) { if (none) -1 else local(stackKind(d(rt))) }
        inlines.add(Triple(end, slot, rt)); val j0 = inlineJumps; inlineJumps = 0
        block(region.subList(if (entry != null) 2 else 1, region.size - 1))
        val reached = inlineJumps > 0 || !jumped
        inlines.removeAt(inlines.lastIndex); inlineJumps = j0
        if (!reached) { nothings.add(r); jumped = true; return }
        c.labelBinding(end); jumped = false
        if (slot[0] >= 0) { at[r] = slot[0]; units.remove(r) } else unitName(r)
    }

    /** A lambda body's return descriptor: a value class boxed (as K2's lambdas return it, the metafactory boxing only primitives). */
    fun lamRet(t: String) = if (isValueType(t)) "L${vInternal(t)};" else d(t)

    fun loadFn(x: String, ar: Int) { load(x); c.checkcast(ClassDesc.ofInternalName("kotlin/jvm/functions/Function$ar")) }

    /** A STDINLINE call: apply/also invoke the lambda on the receiver and give the receiver; let/run give the lambda's result;
     *  require throws IllegalArgumentException with the lambda's message when false; an array constructor fills each index. */
    fun stdInline(n: String, args: List<String>, r: String, l: String) {
        val st = CALLTYPES.find(l) ?: throw IllegalStateException("no call types: $l")
        val sa = splitTop(st.groupValues[1]).map { a -> a.trim().removePrefix("!kir.type<\"").removeSuffix("\">") }
        val rt = st.groupValues[2]
        val md = java.lang.constant.MethodTypeDesc::ofDescriptor
        val head = n.substringBefore('(')
        inlined.remove(args.last())?.let { (lm, region) -> inlineLet(lm, region, args, r, sa, rt); return }
        when {
            head == "kotlin.apply" || head == "kotlin.also" -> { loadFn(args[1], 1); load(args[0]); coerceFrom(sa[0], "Ljava/lang/Object;"); fnInvoke(1); c.pop(); at[r] = at.getValue(args[0]) }
            (head == "kotlin.let" || head == "kotlin.run") && args.size == 2 -> { loadFn(args[1], 1); load(args[0]); coerceFrom(sa[0], "Ljava/lang/Object;"); fnInvoke(1)
                if (rt == "kotlin.Unit") c.pop() else { coerceTo("Ljava/lang/Object;", rt); store(r, stackKind(d(rt))) } }
            // a primitive array's isEmpty/isNotEmpty (InlineOnly): its length against zero
            head == "kotlin.collections.isEmpty" || head == "kotlin.collections.isNotEmpty" -> { load(args[0]); c.arraylength()
                val no = c.newLabel(); val done = c.newLabel()
                if (head == "kotlin.collections.isNotEmpty") c.ifeq(no) else c.ifne(no)
                c.iconst_1(); c.goto_(done); c.labelBinding(no); c.iconst_0(); c.labelBinding(done); store(r, 'I') }
            // takeIf/takeUnless: the predicate on the receiver, then the receiver or null
            head == "kotlin.takeIf" || head == "kotlin.takeUnless" -> { loadFn(args[1], 1); load(args[0]); coerceFrom(sa[0], "Ljava/lang/Object;"); fnInvoke(1)
                coerce("Ljava/lang/Object;", "Z"); val no = c.newLabel(); val done = c.newLabel()
                if (head == "kotlin.takeIf") c.ifeq(no) else c.ifne(no)
                load(args[0]); coerceFrom(sa[0], d(rt)); c.goto_(done); c.labelBinding(no); c.aconst_null(); c.labelBinding(done); store(r, 'L') }
            head == "kotlin.run" -> { loadFn(args[0], 0); fnInvoke(0); if (rt == "kotlin.Unit") c.pop() else { coerceTo("Ljava/lang/Object;", rt); store(r, stackKind(d(rt))) } }
            // buildString: a new StringBuilder (of the capacity, when given), the lambda on it, its String
            head == "kotlin.text.buildString" -> { val sb = ClassDesc.ofInternalName("java/lang/StringBuilder")
                c.new_(sb); c.dup(); if (args.size == 2) { load(args[0]); c.invokespecial(sb, "<init>", md("(I)V")) } else c.invokespecial(sb, "<init>", md("()V"))
                c.dup(); loadFn(args.last(), 1); c.swap(); fnInvoke(1); c.pop()
                c.invokevirtual(sb, "toString", md("()Ljava/lang/String;")); store(r, 'L') }
            // Sequence { }: a Sequence whose iterator() is the lambda's invoke (K2 regenerates a class per call site; the
            // metafactory makes the one interface method of the lambda the same way)
            head == "kotlin.sequences.Sequence" -> { loadFn(args[0], 0)
                val bsm = java.lang.constant.MethodHandleDesc.ofMethod(java.lang.constant.DirectMethodHandleDesc.Kind.STATIC, ClassDesc.of("java.lang.invoke.LambdaMetafactory"), "metafactory",
                    md("(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;"))
                val inv = java.lang.constant.MethodHandleDesc.ofMethod(java.lang.constant.DirectMethodHandleDesc.Kind.INTERFACE_VIRTUAL, ClassDesc.ofInternalName("kotlin/jvm/functions/Function0"), "invoke", md("()Ljava/lang/Object;"))
                c.invokedynamic(java.lang.constant.DynamicCallSiteDesc.of(bsm, "iterator", md("(Lkotlin/jvm/functions/Function0;)Lkotlin/sequences/Sequence;"),
                    md("()Ljava/util/Iterator;"), inv, md("()Ljava/util/Iterator;")))
                store(r, 'L') }
            head == "kotlin.require" -> { val ok = c.newLabel(); load(args[0]); c.ifne(ok)
                val iae = ClassDesc.ofInternalName("java/lang/IllegalArgumentException")
                c.new_(iae); c.dup(); loadFn(args[1], 0); fnInvoke(0)
                c.invokevirtual(ClassDesc.ofInternalName("java/lang/Object"), "toString", md("()Ljava/lang/String;"))
                c.invokespecial(iae, "<init>", md("(Ljava/lang/String;)V")); c.athrow(); c.labelBinding(ok); unitName(r) }
            // Array(n) { }: an array of the element's erased class (a reified parameter of this function marked, as K2 marks it)
            head == "kotlin.Array.<init>" -> {
                val et = rt.removePrefix("kotlin.Array<").removeSuffix(">").replace(Regex("""^(out|in) """), "")
                val ed = descOf(et, known).let { if (stackKind(it) == 'L') it else WRAP[it]?.let { w -> "L${w.first};" } ?: it }
                val reified = fl[0].substringAfter("reified = [", "").substringBefore(']')
                load(args[0])
                if (Regex(""""${Regex.escape(et)}"""").containsMatchIn(reified)) { c.iconst_0(); c.ldc(et.substringBefore(" of ") as java.lang.constant.ConstantDesc)
                    c.invokestatic(ClassDesc.ofInternalName("kotlin/jvm/internal/Intrinsics"), "reifiedOperationMarker", md("(ILjava/lang/String;)V")) }
                c.anewarray(ClassDesc.ofDescriptor(ed)); val arr = local('L'); c.astore(arr)
                val i = local('I'); c.loadConstant(0); c.istore(i)
                val loop = c.newLabel(); val end = c.newLabel()
                c.labelBinding(loop); c.iload(i); load(args[0]); c.if_icmpge(end)
                c.aload(arr); c.iload(i); loadFn(args[1], 1); c.iload(i); boxDesc("I"); fnInvoke(1)
                if (ed != "Ljava/lang/Object;") c.checkcast(ClassDesc.ofDescriptor(ed))
                c.aastore(); c.iinc(i, 1); c.goto_(loop); c.labelBinding(end)
                at[r] = arr
            }
            else -> { // an array of n, each index's element the lambda's value at it; an unsigned one in its signed array,
                // each element unboxed to its carrier, the array passed through constructor-impl (as K2 inlines it)
                val et = head.removeSuffix(".<init>").removeSuffix("Array").removePrefix("kotlin.").let { "kotlin.$it" }
                val ed = d(et)
                val tk = java.lang.classfile.TypeKind.fromDescriptor(ed)
                load(args[0]); c.newarray(tk); val arr = local('L'); c.astore(arr)
                val i = local('I'); c.loadConstant(0); c.istore(i)
                val loop = c.newLabel(); val end = c.newLabel()
                c.labelBinding(loop); c.iload(i); load(args[0]); c.if_icmpge(end)
                c.aload(arr); c.iload(i); loadFn(args[1], 1); c.iload(i); boxDesc("I"); fnInvoke(1); coerceTo("Ljava/lang/Object;", et)
                c.arrayStore(tk); c.iinc(i, 1); c.goto_(loop); c.labelBinding(end)
                if (et in UNSIGNED) { c.aload(arr); c.invokestatic(ClassDesc.ofInternalName("kotlin/${et.removePrefix("kotlin.")}Array"), "constructor-impl", md("([$ed)[$ed")); c.astore(arr) }
                at[r] = arr
            }
        }
    }

    class Br(val cond: MutableList<String> = ArrayList(), val then: MutableList<String> = ArrayList())

    /** A kir.when's branches, nested regions kept inside the branch that holds them. */
    fun branchesOf(raw: List<String>): List<Br> {
        val bs = ArrayList<Br>(); var b: Br? = null; var inThen = false; var d = 0
        for (l in raw.subList(1, raw.size - 1)) {
            val t = l.trim()
            if (d == 0 && t == "kir.branch cond {") { b = Br(); bs.add(b); inThen = false; continue }
            if (d == 0 && t == "} then {") { inThen = true; continue }
            if (d == 0 && t == "}") { b = null; continue }
            (if (inThen) b!!.then else b!!.cond).add(l)
            d += l.count { it == '{' } - l.count { it == '}' }
        }
        return bs
    }

    /** A when: each branch's condition tested unless it is `true` (the else); with no else, a value-typed when that matches
     *  nothing throws NoWhenBranchMatchedException, as K2's does, and a Unit one does nothing. */
    fun whenOp(slotName: String, type: String, raw: List<String>) {
        val unit = type == "kotlin.Unit" || type == "kotlin.Unit?"
        val end = c.newLabel(); var result = -1; var hasElse = false
        for (b in branchesOf(raw)) {
            val cond = block(b.cond) ?: throw IllegalStateException("a branch with no condition: " + b.cond.joinToString("\n"))
            val isElse = cond in trues
            val next = if (isElse) null else c.newLabel()
            if (next != null) { load(cond); c.ifeq(next) }
            val y = block(b.then)
            if (!jumped && !(y != null && y in tails && y !in at)) {
                if (!unit && y != null) {
                    // the slot is of the when's own type, so a null in one branch and a primitive in another agree (boxed)
                    val td = try { d(type) } catch (e: Exception) { null }
                    val yk = kindOf(y)
                    if (result < 0) result = local(td?.let(::stackKind)?.takeIf { it != 'V' } ?: yk)
                    load(y)
                    val rk0 = kindAt.getValue(result)
                    // a value class into a result of another type (an interface, Any, nullable): boxed by its box-impl, whatever its carrier
                    val yt = yieldType
                    if (rk0 == 'L' && yt != null && isValueType(yt) && td != d(yt)) { boxV(yt); if (td != null && td != "Ljava/lang/Object;" && td != "L${vInternal(yt)};") c.checkcast(ClassDesc.ofDescriptor(td)) }
                    else if (yk != rk0) { if (rk0 == 'L') box(yk) else coerce("Ljava/lang/Object;", td!!) }
                    storeSlot(result)
                }
                c.goto_(end)
            }
            if (next != null) c.labelBinding(next)
            if (isElse) { hasElse = true; break }
        }
        if (!hasElse && !unit) {
            val e = ClassDesc.ofInternalName("kotlin/NoWhenBranchMatchedException")
            c.new_(e); c.dup(); c.invokespecial(e, "<init>", java.lang.constant.MethodTypeDesc.ofDescriptor("()V")); c.athrow()
        }
        c.labelBinding(end)
        jumped = false
        // a Unit when holds no value: its name is unbound (a name reused from an earlier region must not alias that value)
        if (result >= 0) { at[slotName] = result; units.remove(slotName) } else unitName(slotName)
    }

    /** The loops open around the current line: each one's condition label and end label, for continue and break. */
    val loops = ArrayList<Pair<java.lang.classfile.Label, java.lang.classfile.Label>>()
    /** The results of calls that never return (kotlin.error): a yield of one is no value, the code after it unreachable. */
    val nothings = HashSet<String>()
    /** The kir type of the last yield read: a value class yielded where the result is a reference is boxed by its box-impl. */
    var yieldType: String? = null

    /** A kir.while: the condition tested at the top, the body after it, a jump back; break to the end, continue to the top. */
    fun whileOp(raw: List<String>) {
        var d = 0; var split = -1
        for ((i, l) in raw.withIndex()) {
            if (i > 0 && d == 1 && l.trim() == "} body {") { split = i; break }
            d += l.count { it == '{' } - l.count { it == '}' }
        }
        check(split > 0) { "a while with no body" }
        val top = c.newLabel(); val end = c.newLabel()
        c.labelBinding(top)
        val cond = block(raw.subList(1, split)) ?: throw IllegalStateException("a while with no condition")
        load(cond); c.ifeq(end)
        loops.add(top to end)
        block(raw.subList(split + 1, raw.size - 1))
        loops.removeAt(loops.lastIndex)
        if (!jumped) c.goto_(top)
        c.labelBinding(end)
        jumped = false
    }

    /** The tries with a finally around the current line, innermost last: their finally lines and the protected segments. */
    class Fin(val lines: List<String>, val segs: ArrayList<Pair<java.lang.classfile.Label, java.lang.classfile.Label>>, var from: java.lang.classfile.Label)
    val fins = ArrayList<Fin>()

    /** The finally of every enclosing try, innermost first, before a return leaves them: each copy outside its own protection. */
    fun leaveFins() {
        val saved = ArrayList(fins)
        for (i in saved.indices.reversed()) {
            val f = saved[i]; val e = c.newLabel(); c.labelBinding(e); f.segs.add(f.from to e)
            fins.removeAt(fins.lastIndex)
            block(f.lines); jumped = false
        }
        fins.addAll(saved)
        for (f in saved) { val s0 = c.newLabel(); c.labelBinding(s0); f.from = s0 }
    }

    /** A kir.try: the body under a handler per catch (in order) and, with a finally, a catch-all that runs it and rethrows;
     *  the finally also runs after the body or a catch ends normally.  The value is the body's or the catch's yield. */
    fun tryOp(slotName: String, type: String, raw: List<String>, fin: List<String>?) {
        var d = 0; var split = -1
        for ((i, l) in raw.withIndex()) { if (i > 0 && d == 1 && l.trim() == "} {") { split = i; break }; d += l.count { it == '{' } - l.count { it == '}' } }
        check(split > 0) { "a try with no catches region" }
        // the MLIR printer opens the finally region on the line that closes the catches (`} {`); the importer on its own line
        var split2 = -1; d = 1
        for (i in split + 1 until raw.size) { val l = raw[i]; if (d == 1 && l.trim() == "} {") { split2 = i; break }; d += l.count { it == '{' } - l.count { it == '}' } }
        if (split2 > 0) { check(fin == null) { "a try with two finally regions" }
            return tryOp(slotName, type, raw.subList(0, split2) + listOf(raw[split2].replace("} {", "}")), raw.subList(split2 + 1, raw.size - 1)) }
        val body = raw.subList(1, split); val catchLines = raw.subList(split + 1, raw.size - 1)
        val catches = ArrayList<Pair<String, List<String>>>()
        var i = 0
        while (i < catchLines.size) {
            val cm = CATCH.find(catchLines[i]); if (cm == null) { i++; continue }
            var dd = 0; var j = i
            do { dd += catchLines[j].count { it == '{' } - catchLines[j].count { it == '}' }; j++ } while (dd > 0 && j < catchLines.size)
            catches.add(cm.groupValues[1] to catchLines.subList(i + 1, j - 1)); i = j
        }
        val tk = if (type == "kotlin.Unit" || type == "kotlin.Nothing") null else try { d(type) } catch (e: Exception) { null }
        var result = -1
        fun keep(y: String?) {
            if (tk == null || y == null || jumped) return
            val yk = kindOf(y)
            if (result < 0) result = local(stackKind(tk))
            load(y); val rk0 = kindAt.getValue(result)
            val yt = yieldType
            if (rk0 == 'L' && yt != null && isValueType(yt) && tk != d(yt)) { boxV(yt); if (tk != "Ljava/lang/Object;" && tk != "L${vInternal(yt)};") c.checkcast(ClassDesc.ofDescriptor(tk)) }
            else if (yk != rk0) { if (rk0 == 'L') box(yk) else coerce("Ljava/lang/Object;", tk) }
            storeSlot(result)
        }
        val after = c.newLabel()
        val f = fin?.let { Fin(it, ArrayList(), c.newLabel()) }
        val start = c.newLabel(); c.labelBinding(start)
        if (f != null) { f.from = start; fins.add(f) }
        val bodySegs = ArrayList<Pair<java.lang.classfile.Label, java.lang.classfile.Label>>()
        // the typed catches cover the body only; the body's segments are its range less the finally copies inlined at returns
        val mark = f?.segs?.size ?: 0
        val y = block(body); keep(y)
        val bodyEnd = c.newLabel(); c.labelBinding(bodyEnd)
        if (f != null) { f.segs.add(f.from to bodyEnd); bodySegs.addAll(f.segs.subList(mark, f.segs.size)); fins.removeAt(fins.lastIndex) } else bodySegs.add(start to bodyEnd)
        val bodyJumped = jumped
        if (!bodyJumped) { if (f != null) { block(f.lines) }; if (!jumped) c.goto_(after) }
        jumped = false
        val handlers = ArrayList<Pair<String, java.lang.classfile.Label>>()
        for ((ct, cl) in catches) {
            val h = c.newLabel(); c.labelBinding(h); handlers.add(ct to h)
            val hs = c.newLabel(); c.labelBinding(hs)
            if (f != null) { f.from = hs; fins.add(f) }
            var rest = cl
            CATCHP.find(cl.firstOrNull() ?: "")?.let { pm -> store(pm.groupValues[1], 'L'); rest = cl.drop(1) } ?: c.pop()
            val cy = block(rest); keep(cy)
            val ce = c.newLabel(); c.labelBinding(ce)
            if (f != null) { f.segs.add(f.from to ce); fins.removeAt(fins.lastIndex) }
            if (!jumped) { if (f != null) block(f.lines); if (!jumped) c.goto_(after) }
            jumped = false
        }
        for ((ct, h) in handlers) for ((a, b) in bodySegs) c.exceptionCatch(a, b, h, ClassDesc.ofInternalName(internalOf(ct, known)))
        if (f != null) {
            val any = c.newLabel(); c.labelBinding(any)
            val ex = local('L'); c.astore(ex)
            block(f.lines); jumped = false
            c.aload(ex); c.athrow()
            for ((a, b) in f.segs) c.exceptionCatchAll(a, b, any)
        }
        c.labelBinding(after)
        jumped = false
        if (result >= 0) at[slotName] = result
    }

    fun pushBool(op: java.lang.classfile.Opcode) {
        val yes = c.newLabel(); val done = c.newLabel()
        c.branch(op, yes); c.loadConstant(0); c.goto_(done); c.labelBinding(yes); c.loadConstant(1); c.labelBinding(done)
    }

    /** An intrinsic call, its arguments already on the stack. */
    fun intrinsic(n: String, args: List<String>, r: String) {
        val ks = args.map { kindOf(it) }
        val md = java.lang.constant.MethodTypeDesc::ofDescriptor
        when (n) {
            "kotlin.internal.ir.EQEQ(kotlin.Any?,kotlin.Any?)", "kotlin.internal.ir.EQEQEQ(kotlin.Any?,kotlin.Any?)" -> when {
                ks.all { it == 'I' } -> pushBool(java.lang.classfile.Opcode.IF_ICMPEQ)
                ks.all { it == 'J' } -> { c.lcmp(); pushBool(java.lang.classfile.Opcode.IFEQ) }
                // EQEQ over two Double or Float values typed Any? (a data class's equals): Kotlin's equals, by compare
                ks.all { it == 'D' } -> { c.invokestatic(ClassDesc.ofInternalName("java/lang/Double"), "compare", md("(DD)I")); pushBool(java.lang.classfile.Opcode.IFEQ) }
                ks.all { it == 'F' } -> { c.invokestatic(ClassDesc.ofInternalName("java/lang/Float"), "compare", md("(FF)I")); pushBool(java.lang.classfile.Opcode.IFEQ) }
                ks.all { it == 'L' } && n.contains("EQEQEQ") -> pushBool(java.lang.classfile.Opcode.IF_ACMPEQ)
                ks.all { it == 'L' } -> c.invokestatic(ClassDesc.ofInternalName("kotlin/jvm/internal/Intrinsics"), "areEqual", md("(Ljava/lang/Object;Ljava/lang/Object;)Z"))
                // a reference and a primitive: the primitive boxed, then Kotlin's equals (identity for ===)
                ks.size == 2 && 'L' in ks -> { popKind(ks[1]); popKind(ks[0])
                    for ((i, x) in args.withIndex()) { load(x); if (ks[i] != 'L') box(ks[i]) }
                    if (n.contains("EQEQEQ")) pushBool(java.lang.classfile.Opcode.IF_ACMPEQ)
                    else c.invokestatic(ClassDesc.ofInternalName("kotlin/jvm/internal/Intrinsics"), "areEqual", md("(Ljava/lang/Object;Ljava/lang/Object;)Z")) }
                else -> throw IllegalStateException("== over unlike kinds $ks")
            }
            "kotlin.Int.toChar()" -> c.i2c()
            // unsigned to signed: the carrier's bits, zero-extended (UByte and UShort ride in an int already sign-extended)
            "kotlin.UByte.toInt()" -> { c.sipush(0xFF); c.iand() }
            "kotlin.UShort.toInt()" -> { c.ldc(c.constantPool().intEntry(0xFFFF)); c.iand() }
            "kotlin.UInt.toInt()", "kotlin.ULong.toLong()" -> { store(r, ks[0]); return }
            "kotlin.ULong.toInt()" -> c.l2i()
            "kotlin.UByte.toLong()" -> { c.i2l(); c.ldc(c.constantPool().longEntry(0xFFL)); c.land(); store(r, 'J'); return }
            "kotlin.UShort.toLong()" -> { c.i2l(); c.ldc(c.constantPool().longEntry(0xFFFFL)); c.land(); store(r, 'J'); return }
            "kotlin.UInt.toLong()" -> { c.i2l(); c.ldc(c.constantPool().longEntry(0xFFFFFFFFL)); c.land(); store(r, 'J'); return }
            // over references: Comparable's own; boxed primitives arrive as references, so this is the one form
            "kotlin.Comparable.compareTo(T of kotlin.Comparable)" -> c.invokeinterface(ClassDesc.ofInternalName("java/lang/Comparable"), "compareTo", md("(Ljava/lang/Object;)I"))
            "kotlin.<get-code>(kotlin.Char)" -> Unit
            "kotlin.toRawBits(kotlin.Float)" -> { c.invokestatic(ClassDesc.ofInternalName("java/lang/Float"), "floatToRawIntBits", md("(F)I")) }
            "kotlin.toRawBits(kotlin.Double)" -> { c.invokestatic(ClassDesc.ofInternalName("java/lang/Double"), "doubleToRawLongBits", md("(D)J")); store(r, 'J'); return }
            "kotlin.Long.times(kotlin.Int)" -> { c.i2l(); c.lmul(); store(r, 'J'); return }
            "kotlin.Array.<get-size>()" -> c.arraylength()
            "kotlin.CharSequence.<get-length>()" -> c.invokeinterface(ClassDesc.ofInternalName("java/lang/CharSequence"), "length", md("()I"))
            "kotlin.CharSequence.get(kotlin.Int)" -> c.invokeinterface(ClassDesc.ofInternalName("java/lang/CharSequence"), "charAt", md("(I)C"))
            "kotlin.Int.inv()" -> { c.loadConstant(-1); c.ixor() }
            "kotlin.Long.inv()" -> { c.loadConstant(-1L); c.lxor(); store(r, 'J'); return }
            "kotlin.math.min(kotlin.Int,kotlin.Int)", "kotlin.comparisons.minOf(kotlin.Int,kotlin.Int)" -> c.invokestatic(ClassDesc.ofInternalName("java/lang/Math"), "min", md("(II)I"))
            "kotlin.math.max(kotlin.Int,kotlin.Int)", "kotlin.comparisons.maxOf(kotlin.Int,kotlin.Int)" -> c.invokestatic(ClassDesc.ofInternalName("java/lang/Math"), "max", md("(II)I"))
            "kotlin.math.min(kotlin.Long,kotlin.Long)", "kotlin.comparisons.minOf(kotlin.Long,kotlin.Long)" -> { c.invokestatic(ClassDesc.ofInternalName("java/lang/Math"), "min", md("(JJ)J")); store(r, 'J'); return }
            "kotlin.math.max(kotlin.Long,kotlin.Long)", "kotlin.comparisons.maxOf(kotlin.Long,kotlin.Long)" -> { c.invokestatic(ClassDesc.ofInternalName("java/lang/Math"), "max", md("(JJ)J")); store(r, 'J'); return }
            else -> { // a primitive array's size, element, store or new array
                // an unsigned array rides in its signed one (UIntArray in int[]), its element in the signed carrier
                val a = n.removePrefix("kotlin.").substringBefore("Array.").let { if (it.startsWith("U")) it.removePrefix("U") else it }; val ed = PRIMARRAY.getValue(a)
                val tk = java.lang.classfile.TypeKind.fromDescriptor(ed)
                when (n.substringAfter("Array.").substringBefore('(')) {
                    "<get-size>" -> c.arraylength()
                    "get" -> { c.arrayLoad(tk); store(r, stackKind(ed)); return }
                    "set" -> { c.arrayStore(tk); return }
                    "<init>" -> { c.newarray(tk); store(r, 'L'); return }
                }
            }
        }
        store(r, 'I')
    }

    /** A type_op: Unit coercion nothing, a cast a checkcast (or nothing between one descriptor), a type test instanceof. */
    fun typeOp(m: MatchResult) {
        val (r, op, x) = Triple(m.groupValues[1], m.groupValues[2], m.groupValues[3])
        if (m.value in samLines) { at[r] = at.getValue(x); return }
        if (op == "IMPLICIT_COERCION_TO_UNIT") { unitName(r); return }
        val (sT, tT) = m.groupValues[4] to m.groupValues[5]
        if (isValueType(sT) && d(sT) != d(tT)) {
            // out of a value class: boxed, then tested or cast as a reference
            load(x); boxV(sT)
            if (op == "INSTANCEOF" || op == "NOT_INSTANCEOF") { c.instanceOf(ClassDesc.ofDescriptor(descOf(tT, known))); if (op == "NOT_INSTANCEOF") { c.loadConstant(1); c.ixor() }; store(r, 'I'); return }
            val td = descOf(tT, known); if (td != "Ljava/lang/Object;" && td != "L${vInternal(sT)};") c.checkcast(ClassDesc.ofDescriptor(td)); store(r, 'L'); return
        }
        if (isValueType(tT) && op != "INSTANCEOF" && op != "NOT_INSTANCEOF" && d(sT) != d(tT)) { load(x); unboxV(tT); store(r, stackKind(d(tT))); return }
        val to = descOf(m.groupValues[5], known)
        // `is Int`: an instanceof of the box (a reference holds a primitive only boxed)
        val target = ClassDesc.ofDescriptor(if ((op == "INSTANCEOF" || op == "NOT_INSTANCEOF") && stackKind(to) != 'L') "L" + WRAP.getValue(to).first + ";" else to)
        when (op) {
            "INSTANCEOF", "NOT_INSTANCEOF" -> { load(x); c.instanceOf(target); if (op == "NOT_INSTANCEOF") { c.loadConstant(1); c.ixor() }; store(r, 'I') }
            // `x as? T`: x when it is a T, else null (as K2 writes it: dup, instanceof, checkcast or pop and null)
            "SAFE_CAST" -> { val no = c.newLabel(); val end = c.newLabel()
                load(x); c.dup(); c.instanceOf(target); c.ifeq(no); c.checkcast(target); c.goto_(end)
                c.labelBinding(no); c.pop(); c.aconst_null(); c.labelBinding(end); store(r, 'L') }
            // a reference cast to a primitive: the box checked and unboxed
            else -> if (stackKind(to) != 'L' && stackKind(d(m.groupValues[4])) == 'L') { load(x); coerce(d(m.groupValues[4]), to); store(r, stackKind(to)) }
            else if (d(m.groupValues[4]) == d(m.groupValues[5])) at[r] = at.getValue(x) else {
                load(x); if (to != "Ljava/lang/Object;") c.checkcast(target); store(r, 'L') }
        }
    }

    /** A string template: a StringBuilder, each part appended by its JVM type (as K2 does), then its string. */
    fun concat(m: MatchResult) {
        val sb = ClassDesc.ofInternalName("java/lang/StringBuilder")
        val parts = m.groupValues[2].split(", ").map { it.trim().removePrefix("%") }
        val types = splitTop(m.groupValues[3]).map { it.trim().removePrefix("!kir.type<\"").removeSuffix("\">") }
        c.new_(sb); c.dup(); c.invokespecial(sb, "<init>", java.lang.constant.MethodTypeDesc.ofDescriptor("()V"))
        for ((i, p) in parts.withIndex()) {
            load(p)
            if (isValueType(types[i])) { val vi = vInternal(types[i]); c.invokestatic(ClassDesc.ofInternalName(vi), "toString-impl", java.lang.constant.MethodTypeDesc.ofDescriptor("(" + d(types[i]) + ")Ljava/lang/String;")) }
            val d = if (isValueType(types[i])) "Ljava/lang/String;" else descOf(types[i], known)
            val ad = when { d in setOf("Z", "C", "J", "F", "D") -> d; d in setOf("I", "S", "B") -> "I"; d == "Ljava/lang/String;" -> d; else -> "Ljava/lang/Object;" }
            c.invokevirtual(sb, "append", java.lang.constant.MethodTypeDesc.ofDescriptor("($ad)Ljava/lang/StringBuilder;"))
        }
        c.invokevirtual(sb, "toString", java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/lang/String;"))
        store(m.groupValues[1], 'L')
    }

    fun popKind(kd: Char) { if (kd == 'J' || kd == 'D') c.pop2() else c.pop() }

    /** The value on the stack, of descriptor `from`, as descriptor `to`: boxed, unboxed (checkcast first), or checkcast. */
    fun coerce(from: String, to: String) {
        if (from == to || to == "V") return
        val fk = stackKind(from); val tk = stackKind(to)
        if (fk != 'L' && tk == 'L') { boxDesc(from); if (to != "Ljava/lang/Object;" && !to.startsWith("Ljava/lang/Number;") && !to.startsWith("Ljava/lang/Comparable;")) c.checkcast(ClassDesc.ofDescriptor(to)); return }
        if (fk == 'L' && tk != 'L') {
            val (w, m) = WRAP.getValue(to)
            c.checkcast(ClassDesc.ofInternalName(w)); c.invokevirtual(ClassDesc.ofInternalName(w), m, java.lang.constant.MethodTypeDesc.ofDescriptor("()$to")); return
        }
        if (fk == 'L' && tk == 'L') { if (to != "Ljava/lang/Object;") c.checkcast(ClassDesc.ofDescriptor(to)); return }
        throw IllegalStateException("coerce $from to $to")
    }

    /** Box a primitive of descriptor d into its wrapper. */
    fun boxDesc(d: String) {
        val w = WRAP.getValue(d).first
        c.invokestatic(ClassDesc.ofInternalName(w), "valueOf", java.lang.constant.MethodTypeDesc.ofDescriptor("($d)L$w;"))
    }

    fun storeSlot(s: Int) { when (kindAt.getValue(s)) { 'I' -> c.istore(s); 'J' -> c.lstore(s); 'F' -> c.fstore(s); 'D' -> c.dstore(s); else -> c.astore(s) } }

    /** One straight line; the yielded name when it is a yield. */
    fun line(l: String): String? {
            if (LIVE.find(l) != null) return null
            YIELD.find(l)?.let { if (it.groupValues[1] in nothings) { jumped = true; return null }; yieldType = KTYPE.find(l)?.groupValues?.get(1); return it.groupValues[1] }
            val t0 = l.trim()
            // a name defined again (the printer numbers each region anew) is a new value: none of the old one's facts hold
            DEF.find(l)?.let { nothings.remove(it.groupValues[1]); trues.remove(it.groupValues[1]) }
            // a var: its own local, written by cell_set; a read copies it out, so an earlier read keeps its value
            CELL.find(l)?.let { mm -> val ct = CELLTYPE.find(t0)!!.groupValues[1]; val it0 = KTYPE.find(t0)!!.groupValues[1]
                if (mm.groupValues[1] in sharedCells) { val (rn, ed) = refOf(d(ct)); val rc = ClassDesc.ofInternalName(rn)
                    c.new_(rc); c.dup(); c.invokespecial(rc, "<init>", java.lang.constant.MethodTypeDesc.ofDescriptor("()V")); c.dup()
                    load(mm.groupValues[2]); coerceFrom(it0, d(ct))
                    c.putfield(rc, "element", ClassDesc.ofDescriptor(ed)); store(mm.groupValues[1], 'L'); refs[mm.groupValues[1]] = rn.replace('/', '.').replace('$', '.'); return null }
                load(mm.groupValues[2]); coerceFrom(it0, d(ct)); store(mm.groupValues[1], stackKind(d(ct))); return null }
            CELLGET.find(l)?.let { mm -> if (mm.groupValues[2] in refs) { val ct = Regex("""!kir\.cell<"((?:[^"\\]|\\.)*)">""").find(t0)!!.groupValues[1]
                    val (rn, ed) = refOf(d(ct)); load(mm.groupValues[2]); val rc = ClassDesc.ofInternalName(rn); c.checkcast(rc)
                    c.getfield(rc, "element", ClassDesc.ofDescriptor(ed)); if (ed == "Ljava/lang/Object;") coerce(ed, d(ct)); store(mm.groupValues[1], stackKind(d(ct))); return null }
                val s0 = at.getValue(mm.groupValues[2]); load(mm.groupValues[2]); store(mm.groupValues[1], kindAt.getValue(s0)); return null }
            CELLSET.find(l)?.let { mm -> val ct = Regex("""!kir\.cell<"((?:[^"\\]|\\.)*)">""").find(t0)!!.groupValues[1]
                val vt = KTYPE.findAll(t0).last().groupValues[1]
                if (mm.groupValues[1] in refs) { val (rn, ed) = refOf(d(ct)); val rc = ClassDesc.ofInternalName(rn); load(mm.groupValues[1]); c.checkcast(rc)
                    load(mm.groupValues[2]); coerceFrom(vt, d(ct))
                    c.putfield(rc, "element", ClassDesc.ofDescriptor(ed)); return null }
                val s0 = at.getValue(mm.groupValues[1])
                load(mm.groupValues[2]); coerceFrom(vt, d(ct)); storeSlot(s0); return null }
            DEFER.find(l)?.let { dm -> deferOp(dm); return null }
            // a vararg: a new array of the parameter's element type, each element stored in order
            // *a: a copy of the array (K2's Arrays.copyOf(a, a.length))
            SPREAD.find(l)?.let { sm -> val ad = descOf(KTYPE.find(sm.groupValues[3])!!.groupValues[1], known)
                val cd = if (stackKind(ad.substring(1)) == 'L') "[Ljava/lang/Object;" else ad
                load(sm.groupValues[2]); c.dup(); c.arraylength()
                c.invokestatic(ClassDesc.ofInternalName("java/util/Arrays"), "copyOf", java.lang.constant.MethodTypeDesc.ofDescriptor("($cd" + "I)$cd"))
                if (cd != ad) c.checkcast(ClassDesc.ofDescriptor(ad))
                store(sm.groupValues[1], 'L'); return null }
            // a vararg of one spread array: that array itself
            VARARG.find(l)?.takeIf { varargSpread(it) && it.groupValues[2].split(",").size == 1 }?.let { vm ->
                at[vm.groupValues[1]] = at.getValue(vm.groupValues[2].trim().removePrefix("%")); return null }
            VARARG.find(l)?.let { vm -> val names = if (vm.groupValues[2].isBlank()) emptyList() else vm.groupValues[2].split(", ").map { it.trim().removePrefix("%") }
                val ts = if (vm.groupValues[3].isBlank()) emptyList() else splitTop(vm.groupValues[3]).map { KTYPE.find(it)!!.groupValues[1] }
                val ad = descOf(KTYPE.find(vm.groupValues[4])!!.groupValues[1], known); val comp = ad.substring(1)
                val tk = java.lang.classfile.TypeKind.fromDescriptor(comp)
                c.loadConstant(names.size); if (stackKind(comp) == 'L') c.anewarray(ClassDesc.ofDescriptor(comp)) else c.newarray(tk)
                for ((i, x) in names.withIndex()) { c.dup(); c.loadConstant(i); load(x); coerceFrom(ts[i], comp); c.arrayStore(tk) }
                store(vm.groupValues[1], 'L'); return null }
            GETS.find(l)?.let { gm -> val (o, f, fd) = staticAt(gm.groupValues[2], known)!!
                c.getstatic(ClassDesc.ofInternalName(o), f, ClassDesc.ofDescriptor(fd))
                val st = KTYPE.find(gm.groupValues[3])!!.groupValues[1]; coerceTo(fd, st); store(gm.groupValues[1], stackKind(d(st))); return null }
            SETS.find(l)?.let { sm -> val (o, f, fd) = staticAt(sm.groupValues[1], known)!!
                load(sm.groupValues[2]); coerceFrom(KTYPE.find(sm.groupValues[3])!!.groupValues[1], fd)
                c.putstatic(ClassDesc.ofInternalName(o), f, ClassDesc.ofDescriptor(fd)); return null }
            THROW.find(l)?.let { mm -> load(mm.groupValues[1]); c.athrow(); jumped = true; return null }
            if (t0 == "kir.unreachable") { if (!jumped) { c.aconst_null(); c.athrow() }; jumped = true; return null }
            if (t0 == "kir.break") { c.goto_(loops.last().second); jumped = true; return null }
            if (t0 == "kir.continue") { c.goto_(loops.last().first); jumped = true; return null }
            STRK.find(l)?.let { mm -> c.ldc(c.constantPool().stringEntry(unquote(mm.groupValues[2]))); store(mm.groupValues[1], 'L'); return null }
            FLTD.find(l)?.let { mm -> if (mm.groupValues[3] == "32") { c.loadConstant(mm.groupValues[2].toFloat()); store(mm.groupValues[1], 'F') }
                else { c.loadConstant(mm.groupValues[2].toDouble()); store(mm.groupValues[1], 'D') }; return null }
            FLTK.find(l)?.let { mm -> val bits = java.lang.Long.parseUnsignedLong(mm.groupValues[2], 16)
                if (mm.groupValues[3] == "32") { c.loadConstant(java.lang.Float.intBitsToFloat(bits.toInt())); store(mm.groupValues[1], 'F') }
                else { c.loadConstant(java.lang.Double.longBitsToDouble(bits)); store(mm.groupValues[1], 'D') }
                return null }
            TYPEOP.find(l)?.let { mm -> typeOp(mm); return null }
            STRCAT.find(l)?.let { mm -> concat(mm); return null }
            // a builtin's companion (Float.Companion): the stdlib's kotlin.jvm.internal singleton for it
            OBJ.find(l)?.let { mm -> BUILTINCOMP[mm.groupValues[2]] }?.let { h -> c.getstatic(ClassDesc.ofInternalName(h), "INSTANCE", ClassDesc.ofInternalName(h))
                store(OBJ.find(l)!!.groupValues[1], 'L'); return null }
            OBJ.find(l)?.let { mm -> if (instanceOf(mm.groupValues[2]) != null) null else outerObject(mm.groupValues[2], known) }?.let { (o, f, od) ->
                c.getstatic(ClassDesc.ofInternalName(o), f, ClassDesc.ofDescriptor(od)); store(OBJ.find(l)!!.groupValues[1], 'L'); return null }
            OBJ.find(l)?.let { mm -> val (h, f) = instanceOf(mm.groupValues[2])!!
                c.getstatic(ClassDesc.ofInternalName(h), f, ClassDesc.ofInternalName(CLASSES.getValue(mm.groupValues[2]).internal!!)); store(mm.groupValues[1], 'L'); return null }
            KONST.find(l)?.let { mm -> val raw = mm.groupValues[2]; val v = if (raw == "true") 1L else if (raw == "false") 0L else raw.toLong()
                if (raw == "true") trues.add(mm.groupValues[1])
                val kd = stackKind(descOf(mm.groupValues[4].removePrefix("!kir.type<\"").removeSuffix("\">"), known))
                if (kd == 'J') c.loadConstant(v) else c.loadConstant(v.toInt()); store(mm.groupValues[1], kd) }
            // `kir.const unit` of a type other than Unit is null (the importer writes Kotlin's null that way)
            UNITK.find(l)?.let { mm -> if (!l.trimEnd().endsWith("!kir.type<\"kotlin.Unit\">")) { c.aconst_null(); store(mm.groupValues[1], 'L') } else unitName(mm.groupValues[1]) }
            GETF.find(l)?.let { mm -> val fq = unescape(mm.groupValues[2]); val fo = CLASSES[fq.substringBeforeLast('.')]
                if (fo != null && fo.value && fo.fields.any { !it.third && fo.name + "." + it.first == fq }) { at[mm.groupValues[1]] = at.getValue(mm.groupValues[3]); return null }
                val f = fq.removePrefix(k.name + ".")
                HOIST[k.name]?.let { o -> val d = fieldDesc(f); c.getstatic(ClassDesc.ofInternalName(o), f, ClassDesc.ofDescriptor(d)); store(mm.groupValues[1], stackKind(d)); return null }
                load(mm.groupValues[3])
                val d = fieldDesc(f); c.getfield(own, f, ClassDesc.ofDescriptor(d)); store(mm.groupValues[1], stackKind(d))
                // a captured var's cell: the Ref the field holds, which cell_get and cell_set read and write through
                if (d.startsWith("Lkotlin/jvm/internal/Ref$")) refs[mm.groupValues[1]] = d.removePrefix("L").removeSuffix(";").replace('/', '.').replace('$', '.') }
            SETF.find(l)?.let { mm -> val f = unescape(mm.groupValues[1]).removePrefix(k.name + ".")
                HOIST[k.name]?.let { o -> load(mm.groupValues[3]); c.putstatic(ClassDesc.ofInternalName(o), f, ClassDesc.ofDescriptor(fieldDesc(f))); return null }
                load(mm.groupValues[2]); load(mm.groupValues[3])
                c.putfield(own, f, ClassDesc.ofDescriptor(fieldDesc(f))) }
            CALL.find(l)?.let { mm ->
                val n = unescape(mm.groupValues[2]); val a = mm.groupValues[3]
                val args = if (a.isBlank()) emptyList() else a.split(", ").map { it.trim().removePrefix("%") }
                // a call of the class's own constructor builds an instance: new, dup, the arguments, <init>
                // a module class's constructor: a new instance (new, dup, the arguments, <init>), or, given `this` first, a delegation
                if (STDINLINE.containsMatchIn(n)) { stdInline(n, args, mm.groupValues[1], l); return null }
                // == of nullable Double or Float: Intrinsics.areEqual over the boxes (IEEE when both are present, else both null)
                IEEE[n]?.let { w -> for (x in args) { load(x); val kd = kindOf(x); if (kd != 'L') box(kd) else c.checkcast(ClassDesc.ofInternalName(w)) }
                    c.invokestatic(ClassDesc.ofInternalName("kotlin/jvm/internal/Intrinsics"), "areEqual", java.lang.constant.MethodTypeDesc.ofDescriptor("(L$w;L$w;)Z"))
                    store(mm.groupValues[1], 'I'); return null }
                // enumValueOf<T>(name): java.lang.Enum.valueOf(T.class, name), T the call's result type
                // intArrayOf(…) and its kin: the vararg's array itself (K2's intrinsic)
                if (ARRAYOF.matches(n)) { at[mm.groupValues[1]] = at.getValue(args[0]); return null }
                // arrayOfNulls<T>(n): an array of T's erased class, every element null
                if (n == "kotlin.arrayOfNulls(kotlin.Int)") { val et = CALLTYPES.find(l)!!.groupValues[2].removePrefix("kotlin.Array<").removeSuffix(">").replace(Regex("""^(out|in) """), "")
                    val ed = descOf(et, known).let { if (stackKind(it) == 'L') it else WRAP[it]?.let { w -> "L${w.first};" } ?: it }
                    load(args[0]); c.anewarray(ClassDesc.ofDescriptor(ed)); store(mm.groupValues[1], 'L'); return null }
                if (n == "kotlin.enumValueOf(kotlin.String)") { val ec = ClassDesc.ofDescriptor(d(CALLTYPES.find(l)!!.groupValues[2]))
                    c.ldc(ec as java.lang.constant.ConstantDesc); load(args[0])
                    c.invokestatic(ClassDesc.ofInternalName("java/lang/Enum"), "valueOf", java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Enum;"))
                    c.checkcast(ec); store(mm.groupValues[1], 'L'); return null }
                // a primitive into an op's Any? or T second operand (String.plus, MutableCollection +=): boxed by its declared type
                if (n in OBJARG1 && kindOf(args[1]) != 'L') { val st = CALLTYPES.find(l)!!; val t1 = splitTop(st.groupValues[1])[1].trim().removePrefix("!kir.type<\"").removeSuffix("\">")
                    load(args[0]); load(args[1]); coerceFrom(t1, "Ljava/lang/Object;")
                    val op = OPS.getValue(n); op.code(c); if (op.kind != 'V') store(mm.groupValues[1], op.kind); return null }
                OPS[n]?.let { op -> for (x in args) load(x); op.code(c)
                    // a lowered op leaving an erased Object: narrowed to the type kir gives its result (as K2's checkcast)
                    if (op.kind == 'L') CALLTYPES.find(l)?.groupValues?.get(2)?.takeIf { !isValueType(it) }?.let { rt -> coerceTo("Ljava/lang/Object;", rt) }
                    when (op.kind) { 'N' -> { jumped = true; nothings.add(mm.groupValues[1]) }; 'V' -> {}; else -> store(mm.groupValues[1], op.kind) }
                    return null }
                if (frame != null && OWNER[n] == null) suspendExtern(n, known)?.let { e -> suspendCall(e, l, mm.groupValues[1], args); return null }
                if (OWNER[n] == null && n !in RANGES && n !in ARITH && n !in CMP && n !in INTRINSIC && n != "kotlin.Any.<init>()") extern(n, known)?.let { e ->
                    val st = CALLTYPES.find(l)!!; val sa = splitTop(st.groupValues[1]).map { a -> a.trim().removePrefix("!kir.type<\"").removeSuffix("\">") }
                    val md = java.lang.constant.MethodTypeDesc.ofDescriptor(e.desc); val od = ClassDesc.ofInternalName(e.owner)
                    // a superclass constructor called from a subclass's: `this` first, no new, nothing stored (K2's invokespecial)
                    if (e.op == 'n' && st.groupValues[2] == "kotlin.Unit" && args.size == paramDescs(e.desc).size + 1) {
                        load(args[0]); for ((i, x) in args.drop(1).withIndex()) { load(x); coerceFrom(sa[i + 1], paramDescs(e.desc)[i]) }
                        c.invokespecial(od, "<init>", md); return null }
                    val pw = paramDescs(e.desc).let { if (e.op == 'v' || e.op == 'i') listOf("L${e.owner};") + it else it }
                    if (e.op == 'n') { c.new_(od); c.dup() }
                    for ((i, x) in args.withIndex()) { load(x); coerceFrom(sa[i], pw[i]) }
                    when (e.op) { 's' -> c.invokestatic(od, e.name, md); 'S' -> c.invokestatic(od, e.name, md, Class.forName(e.owner.replace('/', '.'), false, ClassLoader.getSystemClassLoader()).isInterface); 'v' -> c.invokevirtual(od, e.name, md); 'i' -> c.invokeinterface(od, e.name, md)
                        else -> c.invokespecial(od, "<init>", md) }
                    val rd = if (e.op == 'n') "L${e.owner};" else e.desc.substringAfter(')')
                    val rt = st.groupValues[2]
                    if (rd != "V") { if (rt == "kotlin.Unit" || rt == "kotlin.Nothing") popKind(stackKind(rd)) else { coerceTo(rd, rt); store(mm.groupValues[1], stackKind(d(rt))) } }
                    // a call that never returns: what follows is unreachable, closed by a throw (as K2 closes it)
                    if (rt == "kotlin.Nothing") { c.aconst_null(); c.athrow(); jumped = true; nothings.add(mm.groupValues[1]) }
                    return null }
                RANGES[n]?.let { rc -> val owner = rc.owner; val nm = rc.name; val desc = rc.desc; val op = rc.op
                    for (x in args) load(x)
                    val od = ClassDesc.ofInternalName(owner); val md = java.lang.constant.MethodTypeDesc.ofDescriptor(desc)
                    when (op) {
                        's' -> c.invokestatic(od, nm, md)
                        'v' -> c.invokevirtual(od, nm, md)
                        else -> { // a new range of the two bounds on the stack (ints, chars or longs)
                            val tk = java.lang.classfile.TypeKind.from(md.parameterType(0)); val k = if (tk == java.lang.classfile.TypeKind.LONG) 'J' else 'I'
                            val iv = local(k); c.storeLocal(tk, iv); val iu = local(k); c.storeLocal(tk, iu)
                            c.new_(od); c.dup(); c.loadLocal(tk, iu); c.loadLocal(tk, iv); if (md.parameterCount() == 3) c.aconst_null(); c.invokespecial(od, "<init>", md) }
                    }
                    val rd = if (op == 'n') "L$owner;" else desc.substringAfter(')')
                    store(mm.groupValues[1], stackKind(rd)); return null }
                FNINVOKE.find(n)?.let { fm -> val ar = fm.groupValues[1].toInt()
                    val st = CALLTYPES.find(l)!!; val sa = splitTop(st.groupValues[1]).map { a -> a.trim().removePrefix("!kir.type<\"").removeSuffix("\">") }
                    load(args[0]); c.checkcast(ClassDesc.ofInternalName("kotlin/jvm/functions/Function$ar"))
                    for (i in 1..ar) { load(args[i]); coerceFrom(sa[i], "Ljava/lang/Object;") }
                    c.invokeinterface(ClassDesc.ofInternalName("kotlin/jvm/functions/Function$ar"), "invoke", java.lang.constant.MethodTypeDesc.ofDescriptor("(" + "Ljava/lang/Object;".repeat(ar) + ")Ljava/lang/Object;"))
                    val rt = st.groupValues[2]
                    if (rt == "kotlin.Unit") c.pop() else { coerceTo("Ljava/lang/Object;", rt); store(mm.groupValues[1], stackKind(d(rt))) }
                    return null }
                OWNER[n]?.let { o -> o.funcs.getValue(n).takeIf { isUnderlyingGetter(o, it) } }?.let { at[mm.groupValues[1]] = at.getValue(args[0]); return null }
                OWNER[n]?.funcs?.get(n)?.takeIf(::isPrivateAccessor)?.let { afl -> staticRead(afl)?.let { st ->
                    line("    %${mm.groupValues[1]} = kir.get_static \"$st\" : " + GETS.find(afl.first { GETS.find(it) != null })!!.groupValues[3]); return null }
                    val (f0, get) = accessorField(afl)!!
                    val l2 = if (get) "    %${mm.groupValues[1]} = kir.get_field \"$f0\" %${args[0]} :" else "    kir.set_field \"$f0\" %${args[0]}, %${args[1]} :"
                    line(l2); return null }
                val ctorOwner = OWNER[n]?.takeIf { n.substringBefore('(').endsWith(".<init>") }
                val ctorDesc = ctorOwner?.let { memberSig(it, n, it.funcs.getValue(n), known).second }
                val isNew = ctorDesc != null && paramDescs(ctorDesc).size == args.size
                val isDelegation = ctorDesc != null && !isNew
                val ctorClass = ctorOwner?.let { ClassDesc.ofInternalName(it.internal!!) }
                // a value class's constructor: its constructor-impl, the carrier in and out
                // a value class's constructor: its constructor-impl (the primary's of the carrier, a secondary's of its parameters)
                if (vctor && ctorOwner == k && args.firstOrNull() == thisName) { for (x in args.drop(1)) load(x)
                    val cd = descOf(carrierOf(k.name), known)
                    val dd = if (secondaryVctor(k, n, k.funcs.getValue(n))) vctorDesc(k, n, k.funcs.getValue(n), known) else "($cd)$cd"
                    c.invokestatic(ctorClass!!, "constructor-impl", java.lang.constant.MethodTypeDesc.ofDescriptor(dd)); store(mm.groupValues[1], stackKind(cd)); vres = mm.groupValues[1]; return null }
                if (isNew && ctorOwner!!.value) { for (x in args) load(x)
                    val cd = descOf(carrierOf(ctorOwner.name), known)
                    val dd = if (secondaryVctor(ctorOwner, n, ctorOwner.funcs.getValue(n))) vctorDesc(ctorOwner, n, ctorOwner.funcs.getValue(n), known) else "($cd)$cd"
                    c.invokestatic(ctorClass!!, "constructor-impl", java.lang.constant.MethodTypeDesc.ofDescriptor(dd)); store(mm.groupValues[1], stackKind(cd)); return null }
                if (isNew) { c.new_(ctorClass!!); c.dup() }
                // a tailrec function's self call in tail position: the arguments into the parameters, a jump to the top
                if (n == self && mm.groupValues[1] in tails) {
                    for (x in args) load(x)
                    for (s2 in paramSlots.asReversed()) storeSlot(s2)
                    c.goto_(top); jumped = true; return null
                }
                // a constructor's arguments as its parameters take them: a primitive boxed into a generic one, a box unboxed into a primitive one
                if (ctorDesc != null) { val pds = paramDescs(ctorDesc); val off = if (isDelegation) 1 else 0
                    for ((i, x) in args.withIndex()) { load(x); val pd = pds.getOrNull(i - off) ?: continue; val kd = kindOf(x)
                        if (stackKind(pd) == 'L' && kd != 'L') box(kd) else if (stackKind(pd) != 'L' && kd == 'L') coerce("Ljava/lang/Object;", pd) } }
                else for (x in args) load(x)
                when {
                    isNew && valueCtor(n, ctorOwner!!.funcs.getValue(n)) -> { c.aconst_null()
                        c.invokespecial(ctorClass!!, "<init>", java.lang.constant.MethodTypeDesc.ofDescriptor(markedDesc(ctorDesc!!))); store(mm.groupValues[1], 'L') }
                    isNew -> { c.invokespecial(ctorClass!!, "<init>", java.lang.constant.MethodTypeDesc.ofDescriptor(ctorDesc!!)); store(mm.groupValues[1], 'L') }
                    isDelegation -> c.invokespecial(ctorClass!!, "<init>", java.lang.constant.MethodTypeDesc.ofDescriptor(ctorDesc!!))
                    n == "kotlin.Any.<init>()" -> { val sup = k.superclass?.let { internalOf(it, known) } ?: "java/lang/Object"
                        c.invokespecial(ClassDesc.ofInternalName(sup), "<init>", java.lang.constant.MethodTypeDesc.ofDescriptor("()V")) }
                    n in ARITH -> { val p = ARITH.getValue(n); p.code(c); store(mm.groupValues[1], p.kind) }
                    n in INTRINSIC -> intrinsic(n, args, mm.groupValues[1])
                    n in CMP -> { if (n.endsWith("(kotlin.Long,kotlin.Long)")) c.lcmp()
                        val yes = c.newLabel(); val done = c.newLabel()
                        c.branch(CMP.getValue(n), yes); c.loadConstant(0); c.goto_(done); c.labelBinding(yes); c.loadConstant(1); c.labelBinding(done)
                        store(mm.groupValues[1], 'I') }
                    else -> { val o = OWNER.getValue(n); val (tn, td) = if (o.value) implSig(o, n, o.funcs.getValue(n), known) else memberSig(o, n, o.funcs.getValue(n), known)
                        // the arguments were pushed as their own kinds: re-push each as the callee's erased parameter wants it
                        val ostub = isStaticFn(o.funcs.getValue(n))
                        val want = paramDescs(td).let { if (o.kind == "FACADE" || o.value || ostub) it else listOf("L${o.internal};") + it }
                        val site = CALLTYPES.find(l)
                        val siteArgs = site?.let { splitTop(it.groupValues[1]).map { a -> a.trim().removePrefix("!kir.type<\"").removeSuffix("\">") } }
                        if (siteArgs != null && siteArgs.size == args.size && args.indices.any { stackKind(d(siteArgs[it])) != stackKind(want[it]) || (want[it] != d(siteArgs[it]) && stackKind(want[it]) == 'L') }) {
                            repeat(args.size) { popKind(kindOf(args[args.size - 1 - it])) }
                            for ((i, x) in args.withIndex()) { load(x); coerceFrom(siteArgs[i], want[i]) }
                        }
                        if (o !== k && isPrivate(o.funcs.getValue(n))) c.invokestatic(ClassDesc.ofInternalName(o.internal!!), "access\$$tn",
                            java.lang.constant.MethodTypeDesc.ofDescriptor(accessDesc(o, td)))
                        else if (o.value) c.invokestatic(ClassDesc.ofInternalName(o.internal!!), tn, java.lang.constant.MethodTypeDesc.ofDescriptor(td))
                        else if (o.kind == "FACADE" || ostub) c.invokestatic(ClassDesc.ofInternalName(o.internal!!), tn, java.lang.constant.MethodTypeDesc.ofDescriptor(td))
                        else if (o.kind == "INTERFACE") c.invokeinterface(ClassDesc.ofInternalName(o.internal!!), tn, java.lang.constant.MethodTypeDesc.ofDescriptor(td))
                        else c.invokevirtual(ClassDesc.ofInternalName(o.internal!!), tn, java.lang.constant.MethodTypeDesc.ofDescriptor(td))
                        val rd = td.substringAfter(')')
                        if (rd != "V") {
                            // an erased result, as the call site's type: a checkcast, or an unboxing
                            val st = site?.groupValues?.get(2)
                            val sd = st?.let(::d) ?: rd
                            if (st != null) coerceTo(rd, st) else coerce(rd, sd); store(mm.groupValues[1], stackKind(sd))
                        } }
                }
            }
            if (vctor) RET.find(l)?.let { load(vres!!); when (rk) { 'I' -> c.ireturn(); 'J' -> c.lreturn(); 'F' -> c.freturn(); 'D' -> c.dreturn(); else -> c.areturn() }; jumped = true; return null }
            if (inlines.isNotEmpty() && !l.contains("{target = ")) RET.find(l)?.let { mm -> val (end, slot, rt) = inlines.last()
                if (slot[0] >= 0) { load(mm.groupValues[1]); val td = d(rt); val yk = kindOf(mm.groupValues[1])
                    if (yk != kindAt.getValue(slot[0])) { if (kindAt.getValue(slot[0]) == 'L') box(yk) else coerce("Ljava/lang/Object;", td) }
                    storeSlot(slot[0]) }
                c.goto_(end); inlineJumps++; jumped = true; return null }
            RET.find(l)?.let { mm ->
                // the finally runs first and may define the returned value's name again (the printer numbers each region anew):
                // the return reads the slot the name had here
                if (fins.isNotEmpty()) { val n0 = mm.groupValues[1]; val s0 = at[n0]; leaveFins(); if (s0 != null) at[n0] = s0 }
                when (rk) { 'V' -> c.return_(); 'I' -> { load(mm.groupValues[1]); c.ireturn() }; 'J' -> { load(mm.groupValues[1]); c.lreturn() }
                    'F' -> { load(mm.groupValues[1]); c.freturn() }; 'D' -> { load(mm.groupValues[1]); c.dreturn() }
                    else -> { val rt = RETTYPE.find(l)?.groupValues?.get(1)
                        if (rt == "kotlin.Unit") { c.getstatic(ClassDesc.ofInternalName("kotlin/Unit"), "INSTANCE", ClassDesc.ofInternalName("kotlin/Unit")); c.areturn(); jumped = true; return null }
                        load(mm.groupValues[1])
                        if (rt != null) coerceFrom(rt, rdesc) else box(kindOf(mm.groupValues[1])); c.areturn() } }
                jumped = true
            }
            return null
    }
}

/** A loader that takes the kir-built classes first, so both a kir class and the K2 class of one name can be loaded at once. */
class ChildFirst(val dir: File) : ClassLoader(ClassLoader.getSystemClassLoader()) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        findLoadedClass(name)?.let { return it }
        val f = File(dir, name.replace('.', '/') + ".class")
        if (!f.exists()) return super.loadClass(name, resolve)
        val b = f.readBytes(); return defineClass(name, b, 0, b.size)
    }
}

/** Differential: each class whose constructor kir emitted, built by kir and by K2 from the same sample arguments; every emitted
 *  zero-argument member then called on both, the results compared. */
fun runDiff(out: File, emitted: Map<KClass, List<Pair<String, String>>>) {
    // a lambda's toString names its generated class and identity: the same function prints differently each run
    fun lam(x: String?) = lamText(x)
    // a call into a member kir left out (an incomplete class): not a wrong answer, a missing one
    fun missing(x: String?) = x != null && x.startsWith("threw java.lang.AbstractMethodError")
    var absentM = 0
    val loader = ChildFirst(out)
    var same = 0; var wrong = 0; var built = 0; var noK2 = 0; var varies = 0
    fun sample(t: Class<*>): Any? = when (t) {
        Int::class.javaPrimitiveType -> 37; Long::class.javaPrimitiveType -> 0x1234_5678_9abcL; Double::class.javaPrimitiveType -> 2.5
        Boolean::class.javaPrimitiveType -> true; Short::class.javaPrimitiveType -> 7.toShort(); Byte::class.javaPrimitiveType -> 5.toByte()
        Char::class.javaPrimitiveType -> 'q'; Float::class.javaPrimitiveType -> 1.5f; String::class.java -> "s"; else -> fresh(t) }
    var fsame = 0; var fwrong = 0; var fcalls = 0; var fmissing = 0; var fhung = 0; var fvaries = 0
    for ((k, sigs) in emitted) if (k.kind == "FACADE" || k.value) {
        val ours = loader.loadClass(k.internal!!.replace('/', '.'))
        val ref = try { Class.forName(k.internal.replace('/', '.'), false, ClassLoader.getSystemClassLoader()) } catch (e: Throwable) { println("DIFF no K2 facade ${k.internal}"); fwrong++; continue }
        for ((n, d) in sigs) {
            val om = ours.declaredMethods.firstOrNull { it.name == n && java.lang.invoke.MethodType.methodType(it.returnType, it.parameterTypes).toMethodDescriptorString() == d } ?: continue
            if (!java.lang.reflect.Modifier.isStatic(om.modifiers)) continue
            if (om.returnType == Void.TYPE || om.parameterTypes.any { !it.isPrimitive && fresh(it) == null }) continue
            val rm = ref.declaredMethods.firstOrNull { it.name == n && java.lang.invoke.MethodType.methodType(it.returnType, it.parameterTypes).toMethodDescriptorString() == d }
            if (rm == null) { noK2++; continue }
            rm.isAccessible = true; om.isAccessible = true
            // a grid of edge values per parameter, the same arguments to both
            val grid = om.parameterTypes.map { edges(it) }
            var idx = 0
            for (row in 0 until 17) {
                val argv = grid.mapIndexed { i, g -> g[(row + i * 5) % g.size] }.toTypedArray()
                // a reference argument: a fresh copy each side, so a mutation on one is not seen by the other
                val argv2 = argv.map { a -> if (a is Class<*>) fresh(a) else a }.toTypedArray()
                for (i in argv.indices) if (argv[i] is Class<*>) argv[i] = fresh(argv[i] as Class<*>)!!
                // K2's first, bounded: an input on which K2's never returns (a loop the source never leaves) is not compared
                val want = bounded { try { show(rm.invoke(null, *argv2)) } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause?.javaClass?.simpleName } }
                if (want == HUNG) { fhung++; continue }
                // a value K2's own second call does not reproduce (a clock, an address) is not compared
                val argv3 = grid.mapIndexed { i, g -> g[(row + i * 5) % g.size] }.map { a -> if (a is Class<*>) fresh(a) else a }.toTypedArray()
                // kir's run past the bound while K2's returned: run again with a wider one (threads of earlier hung inputs share the cpu)
                val got = bounded { try { show(om.invoke(null, *argv)) } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause?.javaClass?.simpleName } }
                    .let { g -> if (g != HUNG) g else bounded(60) { try { show(om.invoke(null, *argv)) } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause?.javaClass?.simpleName } } }
                // K2's again after kir's, so the two K2 calls bracket kir's
                if (bounded { try { show(rm.invoke(null, *argv3)) } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause?.javaClass?.simpleName } } != want) { fvaries++; continue }
                fcalls++; idx++
                if (got == want) fsame++ else if (got != null && got.startsWith("threw AbstractMethodError")) fmissing++ else { fwrong++; println("DIFF ${k.internal}.$n(${argv.joinToString()}): K2 $want, kir $got") }
            }
        }
    }
    println("statics: ${emitted.keys.count { it.kind == "FACADE" }} facade classes and ${emitted.keys.count { it.value }} value classes, $fcalls calls, $fsame same, $fwrong wrong, $fmissing reaching a member kir skips, $fhung inputs on which K2's does not return, $fvaries whose K2 value varies call to call")
    // objects: K2's singleton and kir's, each read from its holder; every emitted member of no or one sampled argument called on both
    var osame = 0; var owrong = 0; var objs = 0
    for ((k, sigs) in emitted) if (k.kind == "OBJECT") {
        val (h, f) = instanceOf(k.name) ?: continue
        val oi = try { loader.loadClass(h.replace('/', '.')).getField(f).get(null) } catch (e: Throwable) { println("DIFF ${k.name}: kir singleton ${e.cause ?: e}"); owrong++; continue }
        val ri = Class.forName(h.replace('/', '.'), true, ClassLoader.getSystemClassLoader()).getField(f).get(null)
        objs++
        for ((n, d) in sigs) {
            if (n == "<init>" || d.endsWith("V")) continue
            val om = oi.javaClass.declaredMethods.firstOrNull { it.name == n && java.lang.invoke.MethodType.methodType(it.returnType, it.parameterTypes).toMethodDescriptorString() == d } ?: continue
            if (om.parameterCount > 1 || om.parameterTypes.any { !it.isPrimitive && fresh(it) == null }) continue
            val rm = try { ri.javaClass.getMethod(n, *om.parameterTypes).also { it.isAccessible = true } } catch (e: NoSuchMethodException) { noK2++; if (System.getenv("KIRALL") != null) println("noK2 ${k.name}.$n"); continue }
            val rows: List<Any?> = if (om.parameterCount == 0) listOf(null) else edges(om.parameterTypes[0])
            for (a in rows) {
                fun argv() = if (om.parameterCount == 0) arrayOf() else arrayOf(if (a is Class<*>) fresh(a) else a)
                val got = try { show(om.invoke(oi, *argv())) } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause?.javaClass?.simpleName }
                val want = try { show(rm.invoke(ri, *argv())) } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause?.javaClass?.simpleName }
                if (lamText(got) == lamText(want)) osame++ else { owrong++; println("DIFF ${k.name}.$n($a): K2 $want, kir $got") }
            }
        }
    }
    println("objects: $objs singletons built by both, $osame calls same, $owrong wrong")
    for ((k, sigs) in emitted) {
        if (k.kind == "FACADE" || k.kind == "OBJECT" || k.kind == "ENUM_CLASS") continue
        val ctor = sigs.firstOrNull { it.first == "<init>" } ?: continue
        val ours = loader.loadClass(k.internal!!.replace('/', '.'))
        val ref = Class.forName(k.internal.replace('/', '.'), false, ClassLoader.getSystemClassLoader())
        val oc = ours.declaredConstructors.firstOrNull { java.lang.invoke.MethodType.methodType(Void.TYPE, it.parameterTypes).toMethodDescriptorString() == ctor.second }?.also { it.isAccessible = true } ?: continue
        if (oc.parameterTypes.any { !it.isPrimitive && fresh(it) == null }) continue
        val rc = try { ref.getDeclaredConstructor(*oc.parameterTypes).also { it.isAccessible = true } } catch (e: Throwable) { println("DIFF ${k.name}: K2 has no constructor ${ctor.second}"); wrong++; continue }
        // an abstract class has no instance to build (kir records no modality yet)
        if (java.lang.reflect.Modifier.isAbstract(ref.modifiers)) continue
        fun args() = oc.parameterTypes.map(::sample).toTypedArray()
        // a constructor that rejects the sample arguments must reject them in both builds alike
        fun build(cc: java.lang.reflect.Constructor<*>): Pair<Any?, String?> = try { cc.newInstance(*args()) to null } catch (e: java.lang.reflect.InvocationTargetException) { null to "threw " + e.cause }
        val (o, oe) = build(oc); val (r, re) = build(rc)
        if (o == null || r == null) { if (oe == re) same++ else { wrong++; println("DIFF ${k.name}.<init>: K2 ${re ?: "built"}, kir ${oe ?: "built"}") }; continue }
        built++
        val o2 = oc.newInstance(*args()); val r2 = rc.newInstance(*args())
        for ((n, d) in sigs) {
            if (n == "<init>" || d.endsWith("V") || d.startsWith("()")) continue
            val om = ours.declaredMethods.firstOrNull { it.name == n && java.lang.invoke.MethodType.methodType(it.returnType, it.parameterTypes).toMethodDescriptorString() == d }?.also { it.isAccessible = true } ?: continue
            if (om.parameterCount != 1) continue
            val pt = om.parameterTypes[0]
            // a reference argument: the twin instance (equal, not identical) and null; a primitive one: its sample
            val cases: List<Pair<Any?, Any?>> = if (pt.isPrimitive) listOf(sample(pt) to sample(pt)) else if (fresh(pt) != null) listOf(fresh(pt) to fresh(pt), null to null) else if (pt.isAssignableFrom(ours)) listOf(o2 to r2, null to null, o to r) else continue
            val rm = try { ref.getMethod(n, if (pt.isPrimitive || pt == String::class.java) pt else (if (pt == ours) ref else pt)).also { it.isAccessible = true } } catch (e: NoSuchMethodException) { noK2++; if (System.getenv("KIRALL") != null) println("noK2 ${k.name}.$n"); continue }
            for ((oa, ra) in cases) {
                // a result that is the receiver or the argument is named by that role: each build has its own instances
                fun role(x: Any?, me: Any?, arg: Any?) = if (x != null && x === me) "<this>" else if (x != null && x === arg) "<arg>" else x?.toString()
                val got = try { role(om.invoke(o, oa), o, oa) } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause?.javaClass?.simpleName }
                val want = try { role(rm.invoke(r, ra), r, ra) } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause?.javaClass?.simpleName }
                if (lam(got) == lam(want)) same++ else if (missing(got)) absentM++ else { wrong++; println("DIFF ${k.name}.$n($oa): K2 $want, kir $got") }
            }
        }
        for ((n, d) in sigs) {
            if (n == "<init>" || !d.startsWith("()") || d.endsWith("V")) continue
            val om = ours.getDeclaredMethod(n).also { it.isAccessible = true }
            val got = try { show(om.invoke(o)) } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause }
            // K2 writes no accessor for a private property: the field is read directly, so there is nothing to compare
            val rm = try { ref.getMethod(n).also { it.isAccessible = true } } catch (e: NoSuchMethodException) { noK2++; if (System.getenv("KIRALL") != null) println("noK2 ${k.name}.$n"); continue }
            val want = try { show(rm.invoke(r)) } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause }
            // K2's twin instance gives another value: the value varies (an address, a clock), not compared
            if (lam(want) != lam(try { show(rm.invoke(r2)) } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause })) { varies++; continue }
            if (lam(got) == lam(want)) same++ else if (missing(got)) absentM++ else { wrong++; println("DIFF ${k.name}.$n: K2 $want, kir $got") }
        }
    }
    // enums: each class's values() (names and ordinals in order), then every entry's zero-argument methods, against K2's
    run { var esame = 0; var ewrong = 0; var eclasses = 0
        for ((k, sigs) in emitted) if (k.kind == "ENUM_CLASS") {
            val ours = try { loader.loadClass(k.internal!!.replace('/', '.')) } catch (e: Throwable) { continue }
            val ref = Class.forName(k.internal.replace('/', '.'), false, ClassLoader.getSystemClassLoader())
            fun vals(c: Class<*>) = try { (c.getMethod("values").invoke(null) as Array<*>).map { it as Enum<*> } } catch (e: java.lang.reflect.InvocationTargetException) { null }
            val ov = vals(ours) ?: run { ewrong++; println("DIFF ${k.name}.values(): kir threw"); null } ?: continue
            val rv = vals(ref)!!; eclasses++
            if (ov.map { it.name to it.ordinal } == rv.map { it.name to it.ordinal }) esame++ else { ewrong++; println("DIFF ${k.name}.values(): K2 ${rv.map { it.name }}, kir ${ov.map { it.name }}") }
            for ((n, d) in sigs) { if (!d.startsWith("()") || d.endsWith("V") || n.startsWith("<") || n == "values" || n == "\$values" || n == "getEntries") continue
                val om = ours.declaredMethods.firstOrNull { it.name == n && java.lang.invoke.MethodType.methodType(it.returnType, it.parameterTypes).toMethodDescriptorString() == d && !java.lang.reflect.Modifier.isStatic(it.modifiers) }?.also { it.isAccessible = true } ?: continue
                val rm = try { ref.getDeclaredMethod(n).also { it.isAccessible = true } } catch (e: NoSuchMethodException) { continue }
                for ((o, r) in ov.zip(rv)) { val got = try { show(om.invoke(o)) } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause }
                    val want = try { show(rm.invoke(r)) } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause }
                    if (got == want) esame++ else { ewrong++; println("DIFF ${k.name}.${o.name}.$n: K2 $want, kir $got") } } }
            // valueOf: each entry's name, and a name no entry has (both builds throw alike)
            run { val om = ours.getMethod("valueOf", String::class.java); val rm = ref.getMethod("valueOf", String::class.java)
                for (nm in rv.map { it.name } + "no such entry") {
                    val got = try { (om.invoke(null, nm) as Enum<*>).name } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause?.javaClass?.name }
                    val want = try { (rm.invoke(null, nm) as Enum<*>).name } catch (e: java.lang.reflect.InvocationTargetException) { "threw " + e.cause?.javaClass?.name }
                    if (got == want) esame++ else { ewrong++; println("DIFF ${k.name}.valueOf($nm): K2 $want, kir $got") } } }
            // the entries getter: the same entries, in order
            try { val oe = (ours.getMethod("getEntries").invoke(null) as List<*>).map { (it as Enum<*>).name }; val re = (ref.getMethod("getEntries").invoke(null) as List<*>).map { (it as Enum<*>).name }
                if (oe == re) esame++ else { ewrong++; println("DIFF ${k.name}.entries: K2 $re, kir $oe") } } catch (e: NoSuchMethodException) { }
        }
        println("enums: $eclasses classes, $esame same, $ewrong wrong") }
    println("members: $built classes built by both, $same calls same, $wrong wrong, $absentM reaching a member kir skips, $noK2 with no K2 method (private accessors), $varies whose K2 value varies instance to instance")
}

/** The text of an MLIR string literal: its \\, \" and \XX escapes decoded (UTF-8 bytes). */
fun unquote(s: String): String {
    val b = java.io.ByteArrayOutputStream(); var i = 0
    while (i < s.length) {
        if (s[i] == '\\' && i + 1 < s.length) {
            val n = s[i + 1]
            if (n == '\\' || n == '"') { b.write(n.code); i += 2; continue }
            if (n == 'n') { b.write(10); i += 2; continue }
            if (n == 't') { b.write(9); i += 2; continue }
            if (i + 2 < s.length) { b.write(s.substring(i + 1, i + 3).toInt(16)); i += 3; continue }
        }
        b.write(s.substring(i, i + 1).toByteArray()); i++
    }
    return b.toString(Charsets.UTF_8)
}

/** Edge values of a primitive type: zero, one, minus one, the extremes and a few in between. */
fun edges(t: Class<*>): List<Any> = when (t) {
    Int::class.javaPrimitiveType -> listOf(0, 1, -1, 2, 7, 31, 32, 255, 65535, -65536, 1 shl 20, Int.MAX_VALUE, Int.MIN_VALUE, 1234567, -42, 16, 100)
    Long::class.javaPrimitiveType -> listOf(0L, 1L, -1L, 2L, 63L, 64L, 0xFFFFFFFFL, Long.MAX_VALUE, Long.MIN_VALUE, 0x123456789abcdefL, -42L, 1L shl 40, 100L)
    Short::class.javaPrimitiveType -> listOf<Short>(0, 1, -1, Short.MAX_VALUE, Short.MIN_VALUE, 255, 42)
    Byte::class.javaPrimitiveType -> listOf<Byte>(0, 1, -1, Byte.MAX_VALUE, Byte.MIN_VALUE, 42)
    Boolean::class.javaPrimitiveType -> listOf(true, false)
    Char::class.javaPrimitiveType -> listOf('a', '0', ' ', '\u0000', '\uffff', 'Z')
    Double::class.javaPrimitiveType -> listOf(0.0, -0.0, 1.5, -2.25, Double.NaN, Double.MAX_VALUE, Double.MIN_VALUE, Double.POSITIVE_INFINITY)
    Float::class.javaPrimitiveType -> listOf(0f, -0f, 1.5f, -2.25f, Float.NaN, Float.MAX_VALUE, Float.POSITIVE_INFINITY)
    else -> if (fresh(t) != null) listOf(t) else listOf()
}

/** The names whose value is a function's result: the returned name, and, through each kir.when it names, its branches' yields. */
fun tailNames(fl: List<String>): Set<String> {
    val out = HashSet<String>()
    fl.forEach { l -> RET.find(l)?.let { out.add(it.groupValues[1]) } }
    var changed = true
    while (changed) {
        changed = false
        var i = 0
        while (i < fl.size) {
            val w = WHEN.find(fl[i])
            if (w != null && w.groupValues[1] in out) {
                // the yields at the when's own depth, ending a then region
                var d = 0; var j = i; var inThen = false
                do {
                    val t = fl[j].trim()
                    if (d == 2 && t == "} then {") inThen = true
                    if (d == 1 && t.startsWith("kir.branch")) inThen = false
                    if (d == 2 && inThen) YIELD.find(fl[j])?.let { if (out.add(it.groupValues[1])) changed = true }
                    d += fl[j].count { it == '{' } - fl[j].count { it == '}' }; j++
                } while (d > 0 && j < fl.size)
            }
            i++
        }
    }
    return out
}

/** An abstract member: kir writes it with the `abstract` attribute and an empty body. */
fun isOpen(fl: List<String>): Boolean = Regex("""attributes \{[^}]*\bopen\b""").containsMatchIn(fl[0])
fun isAbstract(fl: List<String>): Boolean = Regex("""attributes \{[^}]*\babstract\b""").containsMatchIn(fl[0])

/** A primitive descriptor's wrapper class and its unboxing method. */
val WRAP: Map<String, Pair<String, String>> = mapOf("I" to ("java/lang/Integer" to "intValue"), "J" to ("java/lang/Long" to "longValue"),
    "Z" to ("java/lang/Boolean" to "booleanValue"), "C" to ("java/lang/Character" to "charValue"), "S" to ("java/lang/Short" to "shortValue"),
    "B" to ("java/lang/Byte" to "byteValue"), "F" to ("java/lang/Float" to "floatValue"), "D" to ("java/lang/Double" to "doubleValue"))

/** A call line's functional type: the argument types, the result type. */
val CALLTYPES = Regex("""\) : \((.*)\) -> !kir\.type<"(.*?)">( \{(?:[^{}"]|"(?:[^"\\]|\\.)*")*\})?$""")

/** A method descriptor's parameter descriptors. */
fun paramDescs(md: String): List<String> {
    val out = ArrayList<String>(); var i = 1
    while (md[i] != ')') {
        val st = i
        while (md[i] == '[') i++
        if (md[i] == 'L') i = md.indexOf(';', i)
        i++; out.add(md.substring(st, i))
    }
    return out
}

/** A sample of a reference parameter type, new on each call: a small array, a string; null for a type with no sample. */
fun fresh(t: Class<*>): Any? = when (t) {
    IntArray::class.java -> intArrayOf(3, 1, 4, 1, 5, -9, 2, 6)
    LongArray::class.java -> longArrayOf(3L, -1L, 4L shl 40, 1L, Long.MIN_VALUE)
    ByteArray::class.java -> byteArrayOf(1, 0, -1, 127, -128, 42, 7)
    ShortArray::class.java -> shortArrayOf(1, -1, 300, Short.MIN_VALUE)
    CharArray::class.java -> charArrayOf('a', 'b', '{', '"')
    DoubleArray::class.java -> doubleArrayOf(0.5, -0.0, Double.NaN)
    String::class.java, CharSequence::class.java -> "ab{c}\"d"
    else -> null
}

/** A call that did not return within its bound. */
const val HUNG = "<did not return>"
/** A call run on a daemon thread, its result, or HUNG after `seconds` (the thread is left spinning; it ends with the run). */
fun bounded(seconds: Long = 5, call: () -> String?): String? {
    val f = java.util.concurrent.CompletableFuture<String?>()
    Thread { try { f.complete(call()) } catch (t: Throwable) { f.complete("threw " + t.javaClass.simpleName) } }.apply { isDaemon = true; start() }
    return try { f.get(seconds, java.util.concurrent.TimeUnit.SECONDS) } catch (e: java.util.concurrent.TimeoutException) { HUNG }
}

/** A result as text: an array by its elements (two equal arrays are two objects, their toString differs). */
fun show(x: Any?): String? = when (x) {
    is IntArray -> x.contentToString(); is LongArray -> x.contentToString(); is ByteArray -> x.contentToString()
    is ShortArray -> x.contentToString(); is CharArray -> x.contentToString(); is DoubleArray -> x.contentToString()
    is BooleanArray -> x.contentToString(); is FloatArray -> x.contentToString()
    is Array<*> -> x.joinToString(", ", "[", "]") { show(it).toString() }
    null -> null
    else -> if (isLambda(x)) "<fn>" else if (x.javaClass.getMethod("toString").declaringClass == Any::class.java) stateOf(x, 0) else x.toString()
}

/** An object of the default toString by its class name and its instance fields (to a small depth): two builds of one state agree. */
fun stateOf(x: Any?, depth: Int): String? {
    if (x == null) return null
    if (isLambda(x)) return "<fn>"
    if (depth > 2) return x.javaClass.name
    if (x.javaClass.getMethod("toString").declaringClass != Any::class.java || x.javaClass.isArray) return show(x)
    val fs = generateSequence<Class<*>>(x.javaClass) { it.superclass }.flatMap { it.declaredFields.asSequence() }
        .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        .mapNotNull { f -> try { f.isAccessible = true; f.name + "=" + stateOf(f.get(x), depth + 1) } catch (e: Exception) { null } }
    return x.javaClass.name + fs.joinToString(", ", "{", "}")
}

/** A non-null value-class type: an unsigned type, or a module class marked `value`. */
/** A constructor with a non-null value-class parameter (K2 makes it private behind a DefaultConstructorMarker one); the
 *  `$default` form already ends in its marker and is public as written. */
fun valueCtor(callee: String, fl: List<String>): Boolean = callee.substringBefore('(').endsWith(".<init>") &&
    !callee.endsWith(",kotlin.Int,kotlin.jvm.internal.DefaultConstructorMarker?)") &&
    FUNC.find(fl[0])!!.groupValues[2].let(::splitTop).drop(1).any { isValueType(it.trim().removePrefix("!kir.type<\"").removeSuffix("\">")) }
fun markedDesc(d: String) = d.substringBefore(')') + "Lkotlin/jvm/internal/DefaultConstructorMarker;)V"
fun isValueType(t: String): Boolean = !t.trimEnd().endsWith("?") && t.substringBefore('<').trim().let { it in UNSIGNED || CLASSES[it]?.value == true || outerValue(it) != null }
val NOTVALUE = HashSet<String>()
val PRIMNAME = mapOf(Long::class.javaPrimitiveType to "kotlin.Long", Int::class.javaPrimitiveType to "kotlin.Int", Short::class.javaPrimitiveType to "kotlin.Short",
    Byte::class.javaPrimitiveType to "kotlin.Byte", Char::class.javaPrimitiveType to "kotlin.Char", Boolean::class.javaPrimitiveType to "kotlin.Boolean",
    Double::class.javaPrimitiveType to "kotlin.Double", Float::class.javaPrimitiveType to "kotlin.Float")
/** An outside class K2 compiles as a value class over a primitive (an `unbox-impl` returning it, as kotlin.time.Duration): that
 *  primitive, recorded in OUTERVALUE. */
fun outerValue(h: String): String? {
    OUTERVALUE[h]?.let { return it }
    if (h in NOTVALUE || h in CLASSES || h in UNSIGNED || !h.contains('.') || h.contains(' ')) return null
    val c = try { Class.forName(internalOf(h, emptyMap()).replace('/', '.'), false, ClassLoader.getSystemClassLoader()) } catch (e: Throwable) { null }
    // a class linking to this module's (absent from the class path: kir writes them) is not one K2 compiled as a value class over a primitive here
    val k = try { c?.declaredMethods?.firstOrNull { it.name == "unbox-impl" && it.parameterCount == 0 }?.returnType?.let { PRIMNAME[it] } } catch (e: LinkageError) { null }
    if (k == null) { NOTVALUE.add(h); return null }
    OUTERVALUE[h] = k; return k
}
/** Value classes outside the module, by a field of theirs the importer gave a carrier: their carrier. */
val OUTERVALUE = HashMap<String, String>()

/** A value-class type as the type the JVM carries it as: the underlying type of its single field (unsigned types their signed twin). */
fun carrierOf(t: String): String {
    if (!isValueType(t)) return t
    val h = t.substringBefore('<').trim()
    UNSIGNEDCARRIER[h]?.let { return it }
    OUTERVALUE[h]?.let { return it }
    val f = CLASSES.getValue(h).fields.firstOrNull { !it.third } ?: return t
    return carrierOf(f.second)
}
val UNSIGNEDCARRIER = mapOf("kotlin.UByte" to "kotlin.Byte", "kotlin.UShort" to "kotlin.Short", "kotlin.UInt" to "kotlin.Int", "kotlin.ULong" to "kotlin.Long",
    "kotlin.UByteArray" to "kotlin.ByteArray", "kotlin.UShortArray" to "kotlin.ShortArray", "kotlin.UIntArray" to "kotlin.IntArray", "kotlin.ULongArray" to "kotlin.LongArray")

/** Kotlin's mangling suffix: the first 5 bytes of the MD5 of the parameters' elements (a value class `Lkotlin.UByte;`, any
 *  other `_`), then `:` and the result's when it is a value class, in URL-safe base64 without padding. */
fun hashSuffix(params: List<String>, ret: String? = null): String {
    // a value class as `L<its dotted name>;` (`?` when nullable), any other type as `_`
    fun erase(t0: String): String {
        val t = t0.replace(Regex("""@\[[^\]]*\] """), "").trim()
        val nullable = t.endsWith("?")
        val bare = t.removeSuffix("?")
        if (!isValueType(bare)) return "_"
        return "L" + bare.substringBefore('<').trim() + (if (nullable) "?" else "") + ";"
    }
    val sig = params.joinToString("", transform = ::erase) + (ret?.let { ":" + erase(it) } ?: "")
    val d = java.security.MessageDigest.getInstance("MD5").digest(sig.toByteArray()).copyOfRange(0, 5)
    return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(d)
}

/** A value class's (or unsigned type's) JVM internal name. */
fun vInternal(t: String): String = t.substringBefore('<').trim().let { h -> CLASSES[h]?.internal ?: (if (h in UNSIGNED) h.replace('.', '/') else null) ?: descOf(h, emptyMap()).removePrefix("L").removeSuffix(";") }

/** A value-class member's static form: `name-impl`, its carrier first. */
fun implSig(o: KClass, n: String, fl: List<String>, known: Map<String, String>): Pair<String, String> {
    val (nm, d) = memberSig(o, n, fl, known)
    return (if (nm.contains('-')) nm else nm + "-impl") to "(" + descOf(carrierOf(o.name), known) + d.substringAfter('(')
}

/** A value class's accessor of its own underlying field: its value is the carrier itself. */
fun isUnderlyingGetter(o: KClass, fl: List<String>): Boolean = o.value && fl[0].contains("default_accessor") &&
    accessorField(fl)?.let { (f, get) -> get && o.fields.any { !it.third && o.name + "." + it.first == f } } == true

val RETTYPE = Regex("""^\s*kir\.return %\S+ : !kir\.type<"(.*?)">""")

val LAMBDAOP = Regex("""^\s*%(\S+) = kir\.lambda \((.*)\) -> (!kir\.type<"(?:[^"\\]|\\.)*">) as !kir\.type<"((?:[^"\\]|\\.)*)"> \{$""")
val KTYPE = Regex("""!kir\.type<"((?:[^"\\]|\\.)*)">""")
val FNINVOKE = Regex("""^kotlin\.Function(\d+)\.invoke\(""")
/** A lambda body's method: its name, its kir header, entry and body lines. */
class Lam(val name: String, val fl: List<String>)
/** The lambdas emitted per class, for their method names. */
val LAMN = HashMap<String, Int>()

/** The raw kir type text a function's line gives a name: its block argument's, or the result of the op defining it. */
/** A name's raw kir type as line `at` sees it: the nearest definition before it in an enclosing scope, a sibling region's not.
 *  Walking back, a closing brace enters a region that ended (deeper), an opening one leaves the current region (shallower):
 *  a line is in scope when the depth is the least it has been. */
fun rawTypeAt(fl: List<String>, n: String, at: Int): String? {
    var d = 0; var low = 0
    for (i in at - 1 downTo 0) {
        val l = fl[i]
        for (ch in l.reversed()) { if (ch == '}') d++ else if (ch == '{') { d--; if (d < low) low = d } }
        if (d != low) continue
        rawTypeOf(listOf(l), n)?.let { return it }
    }
    return null
}

fun rawTypeOf(fl: List<String>, n: String): String? {
    for (l in fl) {
        val t = l.trim()
        if (t.startsWith("^bb0(")) Regex("""%${Regex.escape(n)}: (!kir\.type<"(?:[^"\\]|\\.)*">)""").find(t)?.let { return it.groupValues[1] }
        if (t.startsWith("%$n = ")) {
            LAMBDAOP.find(l)?.let { return "!kir.type<\"" + it.groupValues[4] + "\">" }
            DEFER.find(l)?.let { return it.groupValues[4] }
            if (t.startsWith("%$n = kir.when")) return WHEN.find(l)?.groupValues?.get(2)
            return KTYPE.findAll(t).lastOrNull()?.value
        }
    }
    return null
}

/** A region's lines (its opening line first, its closing brace last): the names it reads that it does not define, by first use. */
fun capturesOf(region: List<String>): List<String> {
    val defined = HashSet<String>(); val used = LinkedHashSet<String>()
    for (l in region.drop(1)) {
        val t = l.trim()
        if (t.startsWith("^bb0(")) { Regex("""%(\w+):""").findAll(t).forEach { defined.add(it.groupValues[1]) }; continue }
        val lhs = Regex("""^%(\w+) = """).find(t)
        val rest = if (lhs != null) t.substring(lhs.range.last + 1) else t
        Regex("""%(\w+)""").findAll(rest).forEach { if (it.groupValues[1] !in defined) used.add(it.groupValues[1]) }
        if (lhs != null) defined.add(lhs.groupValues[1])
        if (LAMBDAOP.find(l) == null) Unit
    }
    return used.filter { it !in defined }
}

/** Each lambda body method's descriptor, by its name. */
val LAMDESC = HashMap<String, String>()

/** The standard library's inline functions that take a lambda, lowered here as K2's inlining behaves: the lambda invoked in place. */
val STDINLINE = Regex("""^kotlin\.(apply|also|let|run|require|takeIf|takeUnless)\(|^kotlin\.text\.buildString\(|^kotlin\.(Int|Long|Byte|Short|Char|Double|Float|Boolean|)Array\.<init>\(kotlin\.Int,kotlin\.Function1<|^kotlin\.U(Byte|Short|Int|Long)Array\(kotlin\.Int,kotlin\.Function1<|^kotlin\.sequences\.Sequence\(kotlin\.Function0<|^kotlin\.collections\.is(Not)?Empty\(kotlin\.(Int|Long|Byte|Short|Char|Double|Float|Boolean)Array\)$""")

/** The range and progression calls of the standard library, by kir callee: owner, JVM name, descriptor, and how it is called
 *  (s static, v virtual, n a constructor). */
class RangeCall(val owner: String, val name: String, val desc: String, val op: Char)
val RANGES: Map<String, RangeCall> = HashMap<String, RangeCall>().apply {
    put("kotlin.ranges.until(kotlin.Int,kotlin.Int)", RangeCall("kotlin/ranges/RangesKt", "until", "(II)Lkotlin/ranges/IntRange;", 's'))
    put("kotlin.Int.rangeTo(kotlin.Int)", RangeCall("kotlin/ranges/IntRange", "<init>", "(II)V", 'n'))
    put("kotlin.Int.rangeUntil(kotlin.Int)", RangeCall("kotlin/ranges/RangesKt", "until", "(II)Lkotlin/ranges/IntRange;", 's'))
    put("kotlin.Long.rangeTo(kotlin.Long)", RangeCall("kotlin/ranges/LongRange", "<init>", "(JJ)V", 'n'))
    // an unsigned range's constructor is synthetic: its bounds' carriers and a null marker
    put("kotlin.UInt.rangeTo(kotlin.UInt)", RangeCall("kotlin/ranges/UIntRange", "<init>", "(IILkotlin/jvm/internal/DefaultConstructorMarker;)V", 'n'))
    put("kotlin.ULong.rangeTo(kotlin.ULong)", RangeCall("kotlin/ranges/ULongRange", "<init>", "(JJLkotlin/jvm/internal/DefaultConstructorMarker;)V", 'n'))
    put("kotlin.Char.rangeTo(kotlin.Char)", RangeCall("kotlin/ranges/CharRange", "<init>", "(CC)V", 'n'))
    put("kotlin.ranges.CharRange.contains(kotlin.Char)", RangeCall("kotlin/ranges/CharRange", "contains", "(C)Z", 'v'))
    put("kotlin.ranges.IntRange.iterator()", RangeCall("kotlin/ranges/IntProgression", "iterator", "()Lkotlin/collections/IntIterator;", 'v'))
    put("kotlin.collections.IntIterator.hasNext()", RangeCall("kotlin/collections/IntIterator", "hasNext", "()Z", 'v'))
    put("kotlin.collections.IntIterator.next()", RangeCall("kotlin/collections/IntIterator", "nextInt", "()I", 'v'))
    put("kotlin.ranges.IntRange.contains(kotlin.Int)", RangeCall("kotlin/ranges/IntRange", "contains", "(I)Z", 'v'))
    put("kotlin.ranges.IntRange.<get-first>()", RangeCall("kotlin/ranges/IntProgression", "getFirst", "()I", 'v'))
    put("kotlin.ranges.IntRange.<get-last>()", RangeCall("kotlin/ranges/IntProgression", "getLast", "()I", 'v'))
    put("kotlin.ranges.coerceAtLeast(kotlin.Int,kotlin.Int)", RangeCall("kotlin/ranges/RangesKt", "coerceAtLeast", "(II)I", 's'))
    put("kotlin.ranges.coerceAtMost(kotlin.Int,kotlin.Int)", RangeCall("kotlin/ranges/RangesKt", "coerceAtMost", "(II)I", 's'))
}
val CELLTYPE = Regex("""-> !kir\.cell<"(.*)">(?: \{escapes = (?:true|false)\})?$""")

/** Operators K2 lowers inline, beyond ARITH and INTRINSIC: the result kind ('V' none, 'N' the call never returns) and the code,
 *  the arguments already on the stack. */
class Lowered(val kind: Char, val code: java.lang.classfile.CodeBuilder.() -> Unit)
val OPS: Map<String, Lowered> = HashMap<String, Lowered>().apply {
    val md = java.lang.constant.MethodTypeDesc::ofDescriptor
    fun cd(n: String) = ClassDesc.ofInternalName(n)
    for ((t, k) in listOf("Double" to 'D', "Float" to 'F')) {
        val dd = k == 'D'
        put("kotlin.$t.plus(kotlin.$t)", Lowered(k) { if (dd) dadd() else fadd() })
        put("kotlin.$t.minus(kotlin.$t)", Lowered(k) { if (dd) dsub() else fsub() })
        put("kotlin.$t.times(kotlin.$t)", Lowered(k) { if (dd) dmul() else fmul() })
        put("kotlin.$t.div(kotlin.$t)", Lowered(k) { if (dd) ddiv() else fdiv() })
        put("kotlin.$t.unaryMinus()", Lowered(k) { if (dd) dneg() else fneg() })
        // < and <= by cmpg, > and >= by cmpl: a NaN operand makes each false, as K2 compiles them
        for ((op, br, g) in listOf(Triple("less", java.lang.classfile.Opcode.IFLT, true), Triple("lessOrEqual", java.lang.classfile.Opcode.IFLE, true),
                Triple("greater", java.lang.classfile.Opcode.IFGT, false), Triple("greaterOrEqual", java.lang.classfile.Opcode.IFGE, false)))
            put("kotlin.internal.ir.$op(kotlin.$t,kotlin.$t)", Lowered('I') { if (dd) { if (g) dcmpg() else dcmpl() } else { if (g) fcmpg() else fcmpl() }
                val y = newLabel(); val e = newLabel(); branch(br, y); loadConstant(0); goto_(e); labelBinding(y); loadConstant(1); labelBinding(e) })
    }
    // kotlin.Number is java.lang.Number: its conversions are the xValue methods (toShort and toByte too, as K2 maps them)
    for ((kt, jv, k) in listOf(Triple("Double", "doubleValue", 'D'), Triple("Float", "floatValue", 'F'), Triple("Long", "longValue", 'J'),
            Triple("Int", "intValue", 'I'), Triple("Short", "shortValue", 'I'), Triple("Byte", "byteValue", 'I')))
        put("kotlin.Number.to$kt()", Lowered(k) { val nb = cd("java/lang/Number"); checkcast(nb)
            invokevirtual(nb, jv, md("()" + mapOf('D' to "D", 'F' to "F", 'J' to "J").getOrElse(k) { if (kt == "Short") "S" else if (kt == "Byte") "B" else "I" })) })
    // mixed-type arithmetic: both operands widened to the wider type (Short and Byte ride as Int), then the operator of that type
    val numK = mapOf("Byte" to 'I', "Short" to 'I', "Int" to 'I', "Long" to 'J', "Float" to 'F', "Double" to 'D')
    val rank = mapOf('I' to 0, 'J' to 1, 'F' to 2, 'D' to 3)
    fun java.lang.classfile.CodeBuilder.conv(f: Char, t: Char) { when ("$f$t") { "IJ" -> i2l(); "IF" -> i2f(); "ID" -> i2d(); "JF" -> l2f(); "JD" -> l2d(); "FD" -> f2d() } }
    for ((an, ak) in numK) for ((bn, bk) in numK) {
        if (an == bn && an != "Byte" && an != "Short") continue
        val w = if (rank.getValue(ak) >= rank.getValue(bk)) ak else bk
        for (op in listOf("plus", "minus", "times", "div", "rem")) {
            val key = "kotlin.$an.$op(kotlin.$bn)"; if (key in this) continue
            put(key, Lowered(w) {
                if (bk != w) conv(bk, w)
                if (ak != w) { val sw = if (w == 'J' || w == 'D') 2 else 1; val sa = if (ak == 'J' || ak == 'D') 2 else 1
                    when { sw == 1 -> { swap(); conv(ak, w); swap() }; sa == 1 -> { dup2_x1(); pop2(); conv(ak, w); dup2_x2(); pop2() }
                        else -> { dup2_x2(); pop2(); conv(ak, w); dup2_x2(); pop2() } } }
                when (w) {
                    'I' -> when (op) { "plus" -> iadd(); "minus" -> isub(); "times" -> imul(); "div" -> idiv(); else -> irem() }
                    'J' -> when (op) { "plus" -> ladd(); "minus" -> lsub(); "times" -> lmul(); "div" -> ldiv(); else -> lrem() }
                    'F' -> when (op) { "plus" -> fadd(); "minus" -> fsub(); "times" -> fmul(); "div" -> fdiv(); else -> frem() }
                    else -> when (op) { "plus" -> dadd(); "minus" -> dsub(); "times" -> dmul(); "div" -> ddiv(); else -> drem() }
                } })
        }
    }
    // kotlin.assert, as K2 inlines it: when kotlin._Assertions.ENABLED and the value is false, an AssertionError of the message
    put("kotlin.assert(kotlin.Boolean)", Lowered('V') { val ae = cd("java/lang/AssertionError"); val ok = newLabel()
        iconst_1(); ixor(); getstatic(cd("kotlin/_Assertions"), "ENABLED", java.lang.constant.ConstantDescs.CD_boolean); iand(); ifeq(ok)
        new_(ae); dup(); ldc("Assertion failed" as java.lang.constant.ConstantDesc); invokespecial(ae, "<init>", md("(Ljava/lang/Object;)V")); athrow(); labelBinding(ok) })
    put("kotlin.assert(kotlin.Boolean,kotlin.Function0<kotlin.Any>)", Lowered('V') { val ae = cd("java/lang/AssertionError"); val f0 = cd("kotlin/jvm/functions/Function0")
        val ok = newLabel(); swap(); iconst_1(); ixor(); getstatic(cd("kotlin/_Assertions"), "ENABLED", java.lang.constant.ConstantDescs.CD_boolean); iand(); ifeq(ok)
        checkcast(f0); invokeinterface(f0, "invoke", md("()Ljava/lang/Object;")); new_(ae); dup_x1(); swap(); invokespecial(ae, "<init>", md("(Ljava/lang/Object;)V")); athrow()
        labelBinding(ok); pop() })
    // an enum's lowering: java.lang.Enum's constructor, name and ordinal; values() as a clone of $VALUES; $ENTRIES from it
    put("kotlin.Enum.<init>(kotlin.String,kotlin.Int)", Lowered('V') { invokespecial(cd("java/lang/Enum"), "<init>", md("(Ljava/lang/String;I)V")) })
    put("kotlin.Enum.<get-ordinal>()", Lowered('I') { checkcast(cd("java/lang/Enum")); invokevirtual(cd("java/lang/Enum"), "ordinal", md("()I")) })
    put("kotlin.Enum.<get-name>()", Lowered('L') { checkcast(cd("java/lang/Enum")); invokevirtual(cd("java/lang/Enum"), "name", md("()Ljava/lang/String;")) })
    put("kotlin.Array.clone()", Lowered('L') { invokevirtual(cd("java/lang/Object"), "clone", md("()Ljava/lang/Object;")) })
    put("kotlin.enums.enumEntries(kotlin.Array<E of kotlin.enums.enumEntries>)", Lowered('L') { checkcast(ClassDesc.ofDescriptor("[Ljava/lang/Enum;"))
        invokestatic(cd("kotlin/enums/EnumEntriesKt"), "enumEntries", md("([Ljava/lang/Enum;)Lkotlin/enums/EnumEntries;")) })
    put("kotlin.comparisons.maxOf(kotlin.Double,kotlin.Double)", Lowered('D') { invokestatic(cd("java/lang/Math"), "max", md("(DD)D")) })
    put("kotlin.Double.rem(kotlin.Double)", Lowered('D') { drem() }); put("kotlin.Float.rem(kotlin.Float)", Lowered('F') { frem() })
    put("kotlin.Double.hashCode()", Lowered('I') { invokestatic(cd("java/lang/Double"), "hashCode", md("(D)I")) })
    put("kotlin.Char.minus(kotlin.Char)", Lowered('I') { isub() }); put("kotlin.Char.minus(kotlin.Int)", Lowered('I') { isub(); i2c() })
    put("kotlin.Char.plus(kotlin.Int)", Lowered('I') { iadd(); i2c() })
    put("kotlin.Long.dec()", Lowered('J') { lconst_1(); lsub() }); put("kotlin.Long.inc()", Lowered('J') { lconst_1(); ladd() })
    put("kotlin.String.plus(kotlin.Any?)", Lowered('L') { invokestatic(cd("java/lang/String"), "valueOf", md("(Ljava/lang/Object;)Ljava/lang/String;"))
        invokevirtual(cd("java/lang/String"), "concat", md("(Ljava/lang/String;)Ljava/lang/String;")) })
    put("kotlin.String.get(kotlin.Int)", Lowered('I') { invokevirtual(cd("java/lang/String"), "charAt", md("(I)C")) })
    put("kotlin.text.lowercase(kotlin.String)", Lowered('L') { getstatic(cd("java/util/Locale"), "ROOT", cd("java/util/Locale"))
        invokevirtual(cd("java/lang/String"), "toLowerCase", md("(Ljava/util/Locale;)Ljava/lang/String;")) })
    put("kotlin.math.pow(kotlin.Double,kotlin.Double)", Lowered('D') { invokestatic(cd("java/lang/Math"), "pow", md("(DD)D")) })
    put("kotlin.math.ln(kotlin.Double)", Lowered('D') { invokestatic(cd("java/lang/Math"), "log", md("(D)D")) })
    put("kotlin.math.sqrt(kotlin.Float)", Lowered('F') { f2d(); invokestatic(cd("java/lang/Math"), "sqrt", md("(D)D")); d2f() })
    put("kotlin.comparisons.minOf(kotlin.Double,kotlin.Double)", Lowered('D') { invokestatic(cd("java/lang/Math"), "min", md("(DD)D")) })
    put("kotlin.isNaN(kotlin.Float)", Lowered('I') { invokestatic(cd("java/lang/Float"), "isNaN", md("(F)Z")) })
    put("kotlin.isInfinite(kotlin.Float)", Lowered('I') { invokestatic(cd("java/lang/Float"), "isInfinite", md("(F)Z")) })
    put("kotlin.Int.toDouble()", Lowered('D') { i2d() }); put("kotlin.Int.toFloat()", Lowered('F') { i2f() })
    put("kotlin.Long.toDouble()", Lowered('D') { l2d() }); put("kotlin.Double.toInt()", Lowered('I') { d2i() }); put("kotlin.Double.toLong()", Lowered('J') { d2l() })
    put("kotlin.Float.toDouble()", Lowered('D') { f2d() }); put("kotlin.Double.toFloat()", Lowered('F') { d2f() })
    put("kotlin.Int.compareTo(kotlin.Int)", Lowered('I') { invokestatic(cd("java/lang/Integer"), "compare", md("(II)I")) })
    put("kotlin.Long.compareTo(kotlin.Long)", Lowered('I') { invokestatic(cd("java/lang/Long"), "compare", md("(JJ)I")) })
    put("kotlin.Char.compareTo(kotlin.Char)", Lowered('I') { invokestatic(cd("kotlin/jvm/internal/Intrinsics"), "compare", md("(II)I")) })
    put("kotlin.Long.minus(kotlin.Int)", Lowered('J') { i2l(); lsub() }); put("kotlin.Long.plus(kotlin.Int)", Lowered('J') { i2l(); ladd() })
    put("kotlin.Char.hashCode()", Lowered('I') { })
    put("kotlin.countLeadingZeroBits(kotlin.Int)", Lowered('I') { invokestatic(cd("java/lang/Integer"), "numberOfLeadingZeros", md("(I)I")) })
    put("kotlin.countLeadingZeroBits(kotlin.Long)", Lowered('I') { invokestatic(cd("java/lang/Long"), "numberOfLeadingZeros", md("(J)I")) })
    // Float.fromBits / Double.fromBits: the companion receiver dropped, then the JVM's bit conversion
    put("kotlin.fromBits(kotlin.Float.Companion,kotlin.Int)", Lowered('F') { swap(); pop(); invokestatic(cd("java/lang/Float"), "intBitsToFloat", md("(I)F")) })
    put("kotlin.fromBits(kotlin.Double.Companion,kotlin.Long)", Lowered('D') { dup2_x1(); pop2(); pop(); invokestatic(cd("java/lang/Double"), "longBitsToDouble", md("(J)D")) })
    put("kotlin.toBits(kotlin.Double)", Lowered('J') { invokestatic(cd("java/lang/Double"), "doubleToLongBits", md("(D)J")) })
    put("kotlin.toBits(kotlin.Float)", Lowered('I') { invokestatic(cd("java/lang/Float"), "floatToIntBits", md("(F)I")) })
    // unsigned values ride in their signed carrier: the bit operators are the signed ones, shr the unsigned shift
    for ((u, k) in listOf("UInt" to 'I', "ULong" to 'J')) {
        val i = k == 'I'
        put("kotlin.$u.and(kotlin.$u)", Lowered(k) { if (i) iand() else land() }); put("kotlin.$u.or(kotlin.$u)", Lowered(k) { if (i) ior() else lor() })
        put("kotlin.$u.xor(kotlin.$u)", Lowered(k) { if (i) ixor() else lxor() })
        put("kotlin.$u.inv()", Lowered(k) { if (i) { loadConstant(-1); ixor() } else { loadConstant(-1L); lxor() } })
        put("kotlin.$u.shl(kotlin.Int)", Lowered(k) { if (i) ishl() else lshl() }); put("kotlin.$u.shr(kotlin.Int)", Lowered(k) { if (i) iushr() else lushr() })
    }
    put("kotlin.toUInt(kotlin.Int)", Lowered('I') { }); put("kotlin.toULong(kotlin.Long)", Lowered('J') { })
    put("kotlin.toUByte(kotlin.Byte)", Lowered('I') { }); put("kotlin.UByte.toByte()", Lowered('I') { })
    put("kotlin.toUShort(kotlin.Short)", Lowered('I') { }); put("kotlin.UShort.toShort()", Lowered('I') { })
    // an unsigned value's hashCode: its class's static hashCode-impl over the carrier, as K2 calls it
    for ((u, d) in listOf("UByte" to "B", "UShort" to "S", "UInt" to "I", "ULong" to "J"))
        put("kotlin.$u.hashCode()", Lowered('I') { invokestatic(cd("kotlin/$u"), "hashCode-impl", md("($d)I")) })
    // narrowing to UByte/UShort keeps the low bits (sign-extended in the int slot, as K2 holds them); widening a small unsigned zero-extends
    put("kotlin.toUShort(kotlin.Int)", Lowered('I') { i2s() }); put("kotlin.toUByte(kotlin.Int)", Lowered('I') { i2b() })
    put("kotlin.UShort.toUInt()", Lowered('I') { ldc(0xFFFF as java.lang.constant.ConstantDesc); iand() })
    put("kotlin.UByte.toUInt()", Lowered('I') { sipush(0xFF); iand() })
    put("kotlin.UInt.toUShort()", Lowered('I') { i2s() }); put("kotlin.UInt.toUByte()", Lowered('I') { i2b() })
    // unsigned order: a UInt compared unsigned; a small unsigned widened (zero-extended) first
    val cu: java.lang.classfile.CodeBuilder.() -> Unit = { invokestatic(cd("java/lang/Integer"), "compareUnsigned", md("(II)I")) }
    val m16: java.lang.classfile.CodeBuilder.() -> Unit = { ldc(0xFFFF as java.lang.constant.ConstantDesc); iand() }
    put("kotlin.UInt.compareTo(kotlin.UInt)", Lowered('I') { cu() })
    put("kotlin.UShort.compareTo(kotlin.UInt)", Lowered('I') { swap(); m16(); swap(); cu() })
    put("kotlin.UInt.compareTo(kotlin.UShort)", Lowered('I') { m16(); cu() })
    put("kotlin.UShort.compareTo(kotlin.UShort)", Lowered('I') { m16(); swap(); m16(); swap(); cu() })
    // UInt + - * wrap as Int's do; a small unsigned operand widens to UInt first
    for ((op, f) in listOf<Pair<String, java.lang.classfile.CodeBuilder.() -> Unit>>("plus" to { iadd() }, "minus" to { isub() }, "times" to { imul() })) {
        put("kotlin.UInt.$op(kotlin.UInt)", Lowered('I') { f() })
        put("kotlin.UShort.$op(kotlin.UInt)", Lowered('I') { swap(); ldc(0xFFFF as java.lang.constant.ConstantDesc); iand(); swap(); f() })
        put("kotlin.UInt.$op(kotlin.UShort)", Lowered('I') { ldc(0xFFFF as java.lang.constant.ConstantDesc); iand(); f() })
        put("kotlin.UShort.$op(kotlin.UShort)", Lowered('I') { ldc(0xFFFF as java.lang.constant.ConstantDesc); iand(); swap(); ldc(0xFFFF as java.lang.constant.ConstantDesc); iand(); swap(); f() })
    }
    put("kotlin.error(kotlin.Any)", Lowered('N') { val e = cd("java/lang/IllegalStateException")
        invokestatic(cd("java/lang/String"), "valueOf", md("(Ljava/lang/Object;)Ljava/lang/String;")); new_(e); dup_x1(); swap()
        invokespecial(e, "<init>", md("(Ljava/lang/String;)V")); athrow() })
    put("kotlin.internal.ir.CHECK_NOT_NULL(T0 of kotlin.internal.ir.CHECK_NOT_NULL?)", Lowered('L') { dup(); invokestatic(cd("kotlin/jvm/internal/Intrinsics"), "checkNotNull", md("(Ljava/lang/Object;)V")) })
    put("kotlin.collections.mutableListOf()", Lowered('L') { val a = cd("java/util/ArrayList"); new_(a); dup(); invokespecial(a, "<init>", md("()V")) })
    put("kotlin.io.println(kotlin.Any?)", Lowered('V') { getstatic(cd("java/lang/System"), "out", cd("java/io/PrintStream")); swap(); invokevirtual(cd("java/io/PrintStream"), "println", md("(Ljava/lang/Object;)V")) })
    put("kotlin.text.trim(kotlin.String)", Lowered('L') { checkcast(cd("java/lang/CharSequence")); invokestatic(cd("kotlin/text/StringsKt"), "trim", md("(Ljava/lang/CharSequence;)Ljava/lang/CharSequence;"))
        invokevirtual(cd("java/lang/Object"), "toString", md("()Ljava/lang/String;")) })
    put("kotlin.Array.get(kotlin.Int)", Lowered('L') { aaload() })
    // `val (k, v) = entry`: Map.Entry's inline component1/component2, its key and value (as K2 inlines them)
    put("kotlin.collections.component1(kotlin.collections.Map.Entry<K of kotlin.collections.component1, V of kotlin.collections.component1>)",
        Lowered('L') { invokeinterface(cd("java/util/Map\$Entry"), "getKey", md("()Ljava/lang/Object;")) })
    put("kotlin.collections.component2(kotlin.collections.Map.Entry<K of kotlin.collections.component2, V of kotlin.collections.component2>)",
        Lowered('L') { invokeinterface(cd("java/util/Map\$Entry"), "getValue", md("()Ljava/lang/Object;")) })
    put("kotlin.math.abs(kotlin.Double)", Lowered('D') { invokestatic(cd("java/lang/Math"), "abs", md("(D)D")) })
    put("kotlin.math.abs(kotlin.Float)", Lowered('F') { invokestatic(cd("java/lang/Math"), "abs", md("(F)F")) })
    // MutableCollection += x: Collection.add, its Boolean dropped (as K2 inlines plusAssign)
    put("kotlin.collections.plusAssign(kotlin.collections.MutableCollection<in T of kotlin.collections.plusAssign>,T of kotlin.collections.plusAssign)", Lowered('V') { invokeinterface(cd("java/util/Collection"), "add", md("(Ljava/lang/Object;)Z")); pop() })
    put("kotlin.Array.set(kotlin.Int,T of kotlin.Array)", Lowered('V') { aastore() })
    // String.toDouble: java.lang.Double.parseDouble, as K2 calls it
    put("kotlin.text.toDouble(kotlin.String)", Lowered('D') { invokestatic(cd("java/lang/Double"), "parseDouble", md("(Ljava/lang/String;)D")) })
    // a primitive's toString: String.valueOf of it (Byte and Short as an int, as K2 calls it)
    for ((a, e) in listOf("Int" to "I", "Long" to "J", "Double" to "D", "Float" to "F", "Byte" to "I", "Short" to "I", "Char" to "C", "Boolean" to "Z"))
        put("kotlin.$a.toString()", Lowered('L') { invokestatic(cd("java/lang/String"), "valueOf", md("($e)Ljava/lang/String;")) })
    for ((a, e) in listOf("Int" to "I", "Long" to "J", "Double" to "D", "Float" to "F", "Byte" to "B", "Short" to "S", "Char" to "C", "Boolean" to "Z")) {
        put("kotlin.collections.copyOf(kotlin.${a}Array,kotlin.Int)", Lowered('L') { invokestatic(cd("java/util/Arrays"), "copyOf", md("([${e}I)[$e")) })
        put("kotlin.collections.copyOf(kotlin.${a}Array)", Lowered('L') { dup(); arraylength(); invokestatic(cd("java/util/Arrays"), "copyOf", md("([${e}I)[$e")) })
    }
}

/** A call into the standard library or the JDK that their jars hold as a public method: how the JVM reaches it. */
class Ext(val owner: String, val name: String, val desc: String, val op: Char)

/** A library suspend function by its Kotlin name: the JVM method taking a Continuation after its parameters and returning
 *  Object (its value, or COROUTINE_SUSPENDED). */
val SEXTS = HashMap<String, Ext?>()
/** son.live (Son stage 1, kir-suspend-live): the values the suspension point after it keeps. */
val LIVE = Regex("""^\s*son\.live\((.*)\)\s*$""")
fun liveNames(l: String): Set<String>? = LIVE.find(l)?.groupValues?.get(1)?.substringBefore(" : ")?.let { t ->
    Regex("""%([^\s,:]+)""").findAll(t).map { it.groupValues[1] }.toSet() }
fun suspendExtern(n: String, known: Map<String, String>): Ext? = SEXTS.getOrPut(n) { try {
    val head = n.substringBefore('('); val nm = head.substringAfterLast('.'); val on = head.substringBeforeLast('.')
    val inner = n.substringAfter('(').removeSuffix(")"); val np = if (inner.isBlank()) 0 else splitTop(inner).size
    val oi = internalOf(on, known); val oc = Class.forName(oi.replace('/', '.'), false, ClassLoader.getSystemClassLoader())
    val m = oc.methods.singleOrNull { it.name == nm && it.parameterCount == np + 1 && !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
        it.parameterTypes.last() == kotlin.coroutines.Continuation::class.java && it.returnType == Any::class.java } ?: return@getOrPut null
    Ext(oi, nm, java.lang.invoke.MethodType.methodType(m.returnType, m.parameterTypes).toMethodDescriptorString(), if (oc.isInterface) 'i' else 'v')
} catch (e: Throwable) { null } }

/** A suspend lambda's frame, as K2 writes the class: a (Restricted)SuspendLambda whose invokeSuspend runs the body as a state
 *  machine on `label`. Its captures are fields, its receiver L$0; at a suspension point every value in scope is kept in a
 *  field (L$n, I$n, J$n, F$n, D$n) and read back on resume. */
class Frame(val internal: String, val capD: List<String>, val recvD: String) {
    var resumes: List<java.lang.classfile.Label> = emptyList(); var next = 0
    val fields = LinkedHashMap<String, String>()
}
class Susp(val owner: KClass, val frame: Frame, val fl: List<String>)
val SUSPS = ArrayList<Susp>()
val SUSPN = HashMap<String, Int>()

/** The names in scope at line `at` (its enclosing regions' definitions and entry arguments before it), as rawTypeAt walks. */
fun visibleAt(fl: List<String>, at: Int): List<String> {
    val out = LinkedHashSet<String>(); var d = 0; var low = 0
    for (i in at - 1 downTo 0) {
        val l = fl[i]; val low0 = low
        for (ch in l.reversed()) { if (ch == '}') d++ else if (ch == '{') { d--; if (d < low) low = d } }
        if (d != low) continue
        // an op whose region holds the line: its own value is not yet defined there
        if (low < low0 && !l.trim().startsWith("}")) { if (!l.trim().startsWith("^bb0(") && DEF.find(l) != null) continue }
        DEF.find(l)?.let { out.add(it.groupValues[1]) }
        if (l.trim().startsWith("^bb0(")) Regex("""%([^\s:,()]+):""").findAll(l).forEach { out.add(it.groupValues[1]) }
    }
    return out.toList()
}
val EXTS = HashMap<String, Ext?>()
/** The standard library's file classes (multifile facades and single-file classes), by package. */
val FACADES: Map<String, List<String>> by lazy {
    val out = HashMap<String, ArrayList<String>>()
    fun add(n: String) { if (!n.endsWith("Kt.class") || n.contains('$') || n.contains("__")) return
        out.getOrPut(n.substringBeforeLast('/').replace('/', '.')) { ArrayList() }.add(n.removeSuffix(".class")) }
    // the standard library's, then those of every jar and class directory the lowering's classpath holds (the module's dependencies)
    val roots = LinkedHashSet<java.io.File>(); roots.add(java.io.File(Unit::class.java.protectionDomain.codeSource.location.toURI()))
    System.getProperty("java.class.path").split(java.io.File.pathSeparator).filter { it.isNotBlank() }.forEach { roots.add(java.io.File(it)) }
    for (r in roots) when {
        r.isDirectory -> r.walkTopDown().filter { it.isFile }.forEach { add(it.relativeTo(r).invariantSeparatorsPath) }
        r.isFile && r.name.endsWith(".jar") -> try { java.util.jar.JarFile(r).use { j -> for (e in j.entries()) add(e.name) } } catch (e: Exception) {}
    }
    out
}

/** A kir callee outside the module, as a public JVM method of a library on the classpath, or null.  A value class anywhere in
 *  its signature is left out (its JVM names are mangled). */
/** A library function by its Kotlin name, from the class path. A class there that links to this module's own classes (which
 *  kir writes, so they are not on the class path) is not resolved: the function stays unknown. */
fun extern(n: String, known: Map<String, String>): Ext? = EXTS.getOrPut(n) { try { extern0(n, known) } catch (e: LinkageError) { null } }
fun extern0(n: String, known: Map<String, String>): Ext? {
    val head = n.substringBefore('('); if (Regex("""\bkotlin\.U(Int|Long|Short|Byte)\b""").containsMatchIn(n)) return null
    val inner = n.substringAfter('(').removeSuffix(")")
    val ps = if (inner.isBlank()) emptyList() else splitTop(inner).map { it.trim() }
    val want = try { ps.map { descOf(carrierOf(it), known) } } catch (e: Exception) { return null }
    val nm0 = head.substringAfterLast('.'); val ownerName = head.substringBeforeLast('.')
    val isClass = ownerName.substringAfterLast('.').firstOrNull()?.isUpperCase() == true
    val ld = ClassLoader.getSystemClassLoader()
    fun cls(d: String): Class<*>? = when (d) { "I" -> Int::class.javaPrimitiveType; "J" -> Long::class.javaPrimitiveType; "Z" -> Boolean::class.javaPrimitiveType
        "B" -> Byte::class.javaPrimitiveType; "S" -> Short::class.javaPrimitiveType; "C" -> Char::class.javaPrimitiveType; "D" -> Double::class.javaPrimitiveType
        "F" -> Float::class.javaPrimitiveType
        else -> try { Class.forName(if (d.startsWith("[")) d.replace('/', '.') else d.removePrefix("L").removeSuffix(";").replace('/', '.'), false, ld) } catch (e: Throwable) { null } }
    val wantC = want.map { cls(it) ?: return null }
    fun fits(got: Array<Class<*>>) = got.size == wantC.size && got.indices.all { got[it] == wantC[it] || (!got[it].isPrimitive && !wantC[it].isPrimitive && got[it].isAssignableFrom(wantC[it])) }
    fun descOfM(m: java.lang.reflect.Method) = java.lang.invoke.MethodType.methodType(m.returnType, m.parameterTypes).toMethodDescriptorString()
    if (!isClass) {
        for (f in FACADES[ownerName] ?: emptyList()) {
            val c = try { Class.forName(f.replace('/', '.'), false, ld) } catch (e: Throwable) { continue }
            val jn = if (nm0.startsWith("<get-")) "get" + nm0.removePrefix("<get-").removeSuffix(">").replaceFirstChar(Char::uppercaseChar) else nm0
            val m = c.methods.filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.name == jn && fits(it.parameterTypes) }
            m.firstOrNull { it.parameterTypes.contentEquals(wantC.toTypedArray()) }?.let { return Ext(f, jn, descOfM(it), 's') }
            if (m.size == 1) return Ext(f, jn, descOfM(m[0]), 's')
        }
        return null
    }
    val oi = try { internalOf(ownerName, known) } catch (e: Exception) { return null }
    val oc = cls("L$oi;") ?: return null
    if (oc.isPrimitive || oi.startsWith("kotlin/") && !oi.startsWith("kotlin/collections/") && !oi.startsWith("kotlin/text/") && !oi.startsWith("kotlin/ranges/") && !oi.startsWith("kotlin/Pair") && oi != "kotlin/Lazy" && !oi.startsWith("kotlin/time/") && !oi.startsWith("kotlin/enums/") && !oi.startsWith("kotlin/coroutines/")) return null
    // a value class's member (Duration.times, a getter, toString): K2 calls a static on the class, the carrier first, named
    // `name-impl` or mangled `name-<hash>`
    if (nm0 != "<init>") outerValue(ownerName)?.let { cv ->
        val all = listOf(cls(descOf(cv, known)) ?: return null) + wantC
        val base = if (nm0.startsWith("<get-")) "get" + nm0.removePrefix("<get-").removeSuffix(">").replaceFirstChar(Char::uppercaseChar) else nm0
        val m = oc.methods.filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && (it.name == "$base-impl" || it.name.startsWith("$base-") && !it.name.endsWith("\$default")) &&
            it.parameterTypes.contentEquals(all.toTypedArray()) }
        // several fitting the carriers (ValueTimeMark.minus of a mark or of a Duration): the one named by its parameters' hash
        (m.singleOrNull() ?: m.singleOrNull { it.name == "$base-" + hashSuffix(ps) })?.let { return Ext(oi, it.name, descOfM(it), 's') }
    }
    if (nm0 == "<init>") {
        // a protected constructor too (an abstract superclass's, called from its subclass)
        val k0 = oc.declaredConstructors.filter { !java.lang.reflect.Modifier.isPrivate(it.modifiers) && fits(it.parameterTypes) }
        val k1 = k0.firstOrNull { it.parameterTypes.contentEquals(wantC.toTypedArray()) } ?: k0.singleOrNull() ?: return null
        return Ext(oi, "<init>", java.lang.invoke.MethodType.methodType(Void.TYPE, k1.parameterTypes).toMethodDescriptorString(), 'n')
    }
    // a member's $default form: static on its class, the receiver its first parameter
    if (nm0.endsWith("\$default")) {
        val m = oc.methods.filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.name == nm0 && fits(it.parameterTypes) }
        val m1 = m.firstOrNull { it.parameterTypes.contentEquals(wantC.toTypedArray()) } ?: m.singleOrNull() ?: return null
        return Ext(oi, nm0, descOfM(m1), 's')
    }
    val prop = nm0.removePrefix("<get-").removeSuffix(">")
    val names = if (nm0.startsWith("<get-")) listOf("get" + prop.replaceFirstChar(Char::uppercaseChar), "is" + prop.replaceFirstChar(Char::uppercaseChar), prop) +
        // a Map's `entries`/`keys` are the JVM's entrySet()/keySet()
        (when (prop) { "entries" -> listOf("entrySet"); "keys" -> listOf("keySet"); else -> emptyList() }) else listOf(nm0)
    // a member whose signature carries a value class: K2 calls its mangled `name-<hash>` form (the plain name, where present, is a
    // bridge returning the boxed class), the one that fits
    if (!nm0.startsWith("<") && (ps.any(::isValueType) || oc.methods.count { !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.name == nm0 && fits(it.parameterTypes) } > 1))
        oc.methods.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.name.startsWith("$nm0-") && fits(it.parameterTypes) }.singleOrNull()
            ?.let { return Ext(oi, it.name, descOfM(it), if (oc.isInterface) 'i' else 'v') }
    for (jn in names) {
        val m = oc.methods.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.name == jn && fits(it.parameterTypes) }
        val m1 = m.firstOrNull { it.parameterTypes.contentEquals(wantC.toTypedArray()) } ?: m.singleOrNull() ?: continue
        return Ext(oi, jn, descOfM(m1), if (oc.isInterface) 'i' else 'v')
    }
    // a Java class's static method (as Arena.ofConfined()): no receiver among the call's arguments
    if (!nm0.startsWith("<")) {
        val m = oc.methods.filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.declaringClass == oc && it.name == nm0 && fits(it.parameterTypes) }
        (m.firstOrNull { it.parameterTypes.contentEquals(wantC.toTypedArray()) } ?: m.singleOrNull())?.let { return Ext(oi, nm0, descOfM(it), 'S') }
    }
    // an interface receiver calling Object's own members (hashCode, equals, toString): K2 calls them on Object, virtually
    if (oc.isInterface) Any::class.java.methods.firstOrNull { !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.name == nm0 && fits(it.parameterTypes) }
        ?.let { return Ext("java/lang/Object", nm0, descOfM(it), 'v') }
    return null
}

val TRY = Regex("""^\s*%(\S+) = kir\.try : !kir\.type<"((?:[^"\\]|\\.)*)"> \{$""")
val CATCH = Regex("""^\s*kir\.catch "((?:[^"\\]|\\.)*)" \{$""")
val CATCHP = Regex("""^\s*%(\S+) = kir\.catch_param :""")
val THROW = Regex("""^\s*kir\.throw %(\S+) :""")

/** An op line's result name. */
val DEF = Regex("""^\s*%(\S+) = """)

/** The lines with each function's and lambda's entry block written out: the MLIR printer leaves `^bb0():` out when the block takes
 *  no arguments, and the emitter reads a body from the line after its entry. */
fun entries(ls: List<String>): List<String> {
    val out = ArrayList<String>(ls.size)
    for ((i, l) in ls.withIndex()) {
        out.add(l)
        if (l.endsWith("{") && (FUNC.find(l) != null || LAMBDAOP.find(l) != null) && i + 1 < ls.size && ENTRY.find(ls[i + 1]) == null && ls[i + 1].trim() != "}")
            out.add(l.takeWhile { it == ' ' } + "^bb0():")
    }
    return out
}

/** A son.pool row of kir (kir-defer): its lines (header, entry, body, closing brace), the lambda's parameter types and result. */
class Row(val lines: List<String>, val params: List<String>, val result: String)
/** The module's son.pool rows, by name. */
val ROWS = HashMap<String, Row>()
val ROW = Regex("""^\s*son\.body @(\S+) captures (\d+) lambda \{function_type = (.*)\} attributes \{origin = "kir\.lambda"\} \{$""")
val DEFER = Regex("""^\s*%(\S+) = son\.defer @bodies::@(\S+)\((.*)\) -> (!kir\.type<"(?:[^"\\]|\\.)*">)$""")
/** A son.defer's operands: name and type. */
fun deferOperands(dm: MatchResult): List<Pair<String, String>> =
    if (dm.groupValues[3].isBlank()) emptyList() else splitTop(dm.groupValues[3]).map { val t = it.trim(); t.substringBefore(" : ").removePrefix("%") to t.substringAfter(" : ") }

/** The lines without their son.pool, its kir rows read into ROWS: each row's entry written out when the printer left it out. */
fun rowsOf(ls: List<String>): List<String> {
    val out = ArrayList<String>(ls.size); var i = 0
    while (i < ls.size) {
        if (ls[i].trim() != "son.pool @bodies {") { out.add(ls[i]); i++; continue }
        var d = 0; var j = i
        do { d += ls[j].count { it == '{' } - ls[j].count { it == '}' }; j++ } while (d > 0 && j < ls.size)
        var r = i + 1
        while (r < j - 1) {
            val m = ROW.find(ls[r]); if (m == null) { r++; continue }
            var dd = 0; var e = r
            do { dd += ls[e].count { it == '{' } - ls[e].count { it == '}' }; e++ } while (dd > 0 && e < ls.size)
            // function_type: (P, ...) -> R, the parameter list closed at the first top-level ") -> "
            val ft = m.groupValues[3]; var depth = 0; var q = false; var close = -1
            for ((x, ch) in ft.withIndex()) { if (ch == '"' && (x == 0 || ft[x - 1] != '\\')) q = !q; if (q) continue
                if (ch == '(' || ch == '<') depth++; if (ch == ')' || ch == '>') { depth--; if (depth == 0 && ch == ')') { close = x; break } } }
            val inner = ft.substring(1, close); val res = ft.substring(close + ") -> ".length)
            var body = ls.subList(r, e).toMutableList()
            if (ENTRY.find(body[1]) == null) body.add(1, "  ^bb0():")
            ROWS[m.groupValues[1]] = Row(body, if (inner.isBlank()) emptyList() else splitTop(inner).map { it.trim() }, res)
            r = e
        }
        i = j
    }
    return out
}

/** A stub for an inherited interface member: the interface, the member's lines and callee, its erased JVM signature, and the
 *  signature at the class's type arguments (a primitive boxed where the erased one is a reference). */
data class Stub(val iface: KClass, val fl: List<String>, val callee: String, val erased: Pair<String, String>, val at: Pair<String, String>)

/** The class's direct module interfaces that its superclass does not implement already, with the members they give a body. */
fun inheritedStubs(k: KClass, known: Map<String, String>): List<Stub> {
    val out = ArrayList<Stub>()
    val sup = k.superclass?.let { CLASSES[it.substringBefore('<').trim()] }
    fun implemented(c: KClass?, i: String, depth: Int = 0): Boolean = c != null && depth < 16 &&
        (c.supertypes.any { it.substringBefore('<').trim() == i } || implemented(c.superclass?.let { CLASSES[it.substringBefore('<').trim()] }, i, depth + 1))
    for (st in k.supertypes) {
        val base = st.substringBefore('<').trim(); val iface = CLASSES[base] ?: continue
        if (iface.kind != "INTERFACE" || iface.internal == null || implemented(sup, base)) continue
        val args = if (st.contains('<')) splitTop(st.substringAfter('<').substringBeforeLast('>')).map { a -> a.trim().removePrefix("out ").removePrefix("in ").let { if (it == "*") "kotlin.Any?" else it } } else emptyList()
        // the interface's type parameters, in order, from a member's receiver type
        val recv = iface.funcs.values.firstNotNullOfOrNull { fl -> FUNC.find(fl[0])?.groupValues?.get(2)?.let(::splitTop)?.firstOrNull()?.trim() } ?: continue
        val tps = recv.removePrefix("!kir.type<\"").removeSuffix("\">").let { r -> if (r.contains('<')) splitTop(r.substringAfter('<').substringBeforeLast('>')).map { it.trim() } else emptyList() }
        if (tps.size != args.size) continue
        for ((callee, fl) in iface.funcs) {
            if (isAbstract(fl) || isPrivate(fl) || callee.substringBefore('(').endsWith(".<init>") || why(callee) != null) continue
            var h = fl[0]; for ((i, tp) in tps.withIndex()) h = h.replace(tp, args[i])
            val erased = rawSig(iface, callee, fl, known)
            val raw = rawSig(iface, callee, listOf(h) + fl.drop(1), known)
            val ep = paramDescs(erased.second); val ap = paramDescs(raw.second)
            fun boxAt(e: String, a: String) = if (stackKind(e) == 'L' && stackKind(a) != 'L' && a != "V") "L" + WRAP.getValue(a).first + ";" else a
            val at = raw.first to ("(" + ap.indices.joinToString("") { boxAt(ep[it], ap[it]) } + ")" + boxAt(erased.second.substringAfter(')'), raw.second.substringAfter(')')))
            out.add(Stub(iface, fl, callee, erased, at))
        }
    }
    return out
}
fun why(callee: String): String? = WHY[callee]

/** A value class's secondary constructor: it delegates to one of the class's own constructors. */
fun secondaryVctor(k: KClass, callee: String, fl: List<String>): Boolean = k.value && callee.substringBefore('(').endsWith(".<init>") &&
    fl.drop(1).any { it.contains("kir.call \"" + k.name + ".<init>(") }
/** Its constructor-impl's descriptor: its parameters, the carrier its result. */
fun vctorDesc(k: KClass, callee: String, fl: List<String>, known: Map<String, String>): String =
    memberSig(k, callee, fl, known).second.substringBefore(')') + ")" + descOf(carrierOf(k.name), known)

/** The private functions other classes call, by owner. */
val ACCESS = HashMap<KClass, LinkedHashSet<String>>()
/** A synthetic accessor's descriptor: a static's own, a member's with its receiver first. */
fun accessDesc(o: KClass, td: String) = if (o.value || o.kind == "FACADE") td else "(L" + o.internal + ";" + td.substringAfter('(')

/** Kotlin's IEEE == on nullable floating values, by callee: the box class Intrinsics.areEqual takes. */
val IEEE: Map<String, String> = mapOf("kotlin.internal.ir.ieee754equals(kotlin.Double?,kotlin.Double?)" to "java/lang/Double",
    "kotlin.internal.ir.ieee754equals(kotlin.Float?,kotlin.Float?)" to "java/lang/Float")

val STATICDECL = Regex("""^\s*kir\.static "([^"]+)" : (!kir\.type<"(?:[^"\\]|\\.)*">) \{(.*)\}$""")
val GETS = Regex("""^\s*%(\S+) = kir\.get_static "([^"]+)" : (!kir\.type<"(?:[^"\\]|\\.)*">)""")
val SETS = Regex("""^\s*kir\.set_static "([^"]+)" %(\S+) : (!kir\.type<"(?:[^"\\]|\\.)*">)""")
/** The module's top-level statics, by Kotlin name: the facade that holds each, and its type. */
val STATICS = HashMap<String, Pair<KClass, String>>()
/** An object outside the module, from the classpath: the public static field that holds it. A companion (or an
 *  interface's `Key`) is a field of its outer class named after it; any other object its own INSTANCE. */
fun outerObject(n: String, known: Map<String, String>): Triple<String, String, String>? = try { outerObject0(n, known) } catch (e: LinkageError) { null }
fun outerObject0(n: String, known: Map<String, String>): Triple<String, String, String>? {
    if (CLASSES[n] != null) return null
    val oi = try { internalOf(n, known) } catch (e: Exception) { return null }
    val oc = try { Class.forName(oi.replace('/', '.'), false, ClassLoader.getSystemClassLoader()) } catch (e: Throwable) { return null }
    fun pub(c: Class<*>, f: String) = try { c.getField(f).takeIf { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == oc } } catch (e: NoSuchFieldException) { null }
    oc.enclosingClass?.let { e -> pub(e, oc.simpleName)?.let { return Triple(e.name.replace('.', '/'), oc.simpleName, oc.descriptorString()) } }
    pub(oc, "INSTANCE")?.let { return Triple(oi, "INSTANCE", oc.descriptorString()) }
    return null
}

/** A static field by its Kotlin name: owner, JVM name and descriptor; a module static, or a public static field of a library class. */
fun staticAt(n: String, known: Map<String, String>): Triple<String, String, String>? {
    STATICS[n]?.let { (k, t) -> return Triple(k.internal!!, n.substringAfterLast('.'), descOf(carrierOf(t), known)) }
    val owner = n.substringBeforeLast('.'); val f = n.substringAfterLast('.')
    val oi = try { internalOf(owner, known) } catch (e: Exception) { return null }
    val fld = try { Class.forName(oi.replace('/', '.'), false, ClassLoader.getSystemClassLoader()).getField(f) } catch (e: Throwable) { return null }
    if (!java.lang.reflect.Modifier.isStatic(fld.modifiers)) return null
    return Triple(oi, f, fld.type.descriptorString())
}

val SPREAD = Regex("""^\s*%(\S+) = kir\.spread %(\S+) : (!kir\.type<"(?:[^"\\]|\\.)*">) -> """)
val VARARG = Regex("""^\s*%(\S+) = kir\.vararg (.*?) ?: (.*?) ?-> (!kir\.type<"(?:[^"\\]|\\.)*">)$""")
/** A vararg whose one element is an array of its own type: an array passed through, which K2 copies. */
fun varargSpread(m: MatchResult): Boolean { val r = KTYPE.find(m.groupValues[4])!!.groupValues[1]
    return m.groupValues[3].isNotBlank() && splitTop(m.groupValues[3]).any { KTYPE.find(it)?.groupValues?.get(1) == r } }

/** A getter whose body is one read of a static and its return: that static's name. */
fun staticRead(fl: List<String>): String? { val body = fl.drop(2).dropLast(1).map { it.trim() }
    if (body.size != 2) return null
    val g = GETS.find(body[0]) ?: return null; val r = RET.find(body[1]) ?: return null
    return if (r.groupValues[1] == g.groupValues[1]) g.groupValues[2] else null }

/** A top-level function's @JvmOverloads: the indices of its defaulted parameters. */
val JVMOVERLOADS = Regex("""\bjvm_overloads = \[([0-9, ]+)\]""")
/** A function's @JvmName. */
val JVMNAMEATTR = Regex("""\bjvm_name = "([^"]+)"""")

/** A lambda's value: an indy lambda or a compiler-made one (synthetic or anonymous); which a compiler made is not behaviour. */
fun isLambda(x: Any): Boolean = x is Function<*> && x.javaClass.let { c -> c.isSynthetic || c.isAnonymousClass || c.name.contains("\$\$Lambda") || Regex("""\$\d+$""").containsMatchIn(c.name) }

/** A text with each lambda's default toString (its class and identity: an indy lambda's or a compiler-made `$N`'s) as <fn>. */
fun lamText(x: String?) = x?.replace(Regex("[\\w.\$]+?([\$][\$]Lambda[/\\w]*@[0-9a-f]+|[\$]\\d+@[0-9a-f]+)"), "<fn>")

/** The builtins' companions, by Kotlin name: the stdlib singleton class that holds each instance. */
val BUILTINCOMP: Map<String, String> = listOf("Float", "Double", "Int", "Long", "Short", "Byte", "Char", "String", "Boolean").associate {
    "kotlin.$it.Companion" to "kotlin/jvm/internal/${it}CompanionObject" }

val FUNCREF = Regex("""^(\s*)%(\S+) = kir\.func_ref "((?:[^"\\]|\\.)*)"(?: %(\S+) : (!kir\.type<"(?:[^"\\]|\\.)*">))? -> !kir\.type<"((?:[^"\\]|\\.)*)">$""")
/** A function reference as the lambda it is: `x::f` (KFunctionN) a kir.lambda of the reference's parameters that calls f with x
 *  bound first; behaviour the same, the lambda's class aside (as kir's lambdas are). A property reference stays as it is. */
fun funcRefs(ls: List<String>): List<String> {
    val out = ArrayList<String>(ls.size)
    // the module's getters by property: `X::p` unbound (KProperty1<R, T>) is the lambda (R) -> T of p's getter
    val getters = ls.mapNotNull { Regex("""^\s*kir\.func @"(((?:[^"\\]|\\.)*)\.<get-([^>]+)>\((?:[^"\\]|\\.)*)"""").find(it) }
        .groupBy { it.groupValues[2] + "." + it.groupValues[3] }.filterValues { it.size == 1 }.mapValues { it.value[0].groupValues[1] }
    for (l in ls) {
        val m = FUNCREF.find(l)
        val ft = m?.groupValues?.get(6)?.replace(Regex("""@\[[^\]]*\] """), "")
        val pm = ft?.let { Regex("""^kotlin\.reflect\.KProperty1<(.*)>$""").find(it) }
        val getter = m?.groupValues?.get(3)?.let { getters[it] }
        val prop = pm != null && getter != null && m.groupValues[4].isEmpty()
        val targsText = ft?.let { Regex("""^kotlin\.reflect\.KFunction\d+<(.*)>$""").find(it) }?.groupValues?.get(1)
            ?: if (prop) pm!!.groupValues[1] else null
        if (m == null || targsText == null) { out.add(l); continue }
        val ind = m.groupValues[1]; val r = m.groupValues[2]; val target = if (prop) getter!! else m.groupValues[3]
        val targs = splitTop(targsText).map { it.trim() }
        val ps = targs.dropLast(1); val ret = targs.last()
        fun kt(t: String) = "!kir.type<\"" + t + "\">"
        val bound = m.groupValues[4].takeIf { it.isNotEmpty() }
        val pn = ps.indices.map { "%${r}_p$it" }
        val callArgs = listOfNotNull(bound?.let { "%$it" }) + pn
        val callTs = listOfNotNull(m.groupValues[5].takeIf { it.isNotEmpty() }) + ps.map(::kt)
        out.add("$ind%$r = kir.lambda (" + ps.joinToString(", ") { kt(it) } + ") -> " + kt(ret) + " as " + kt("kotlin.Function${ps.size}<" + targs.joinToString(", ") + ">") + " {")
        out.add("$ind^bb0(" + pn.zip(ps).joinToString(", ") { (n, t) -> "$n: " + kt(t) } + "):")
        out.add("$ind  %${r}_r = kir.call \"$target\"(" + callArgs.joinToString(", ") + ") : (" + callTs.joinToString(", ") + ") -> " + kt(ret))
        out.add("$ind  kir.return %${r}_r : " + kt(ret))
        out.add("$ind}")
    }
    return out
}

/** A lambda's region with a return out of it to a function around it (the importer names such a return's target). */
fun nonLocal(region: List<String>): Boolean = region.any { RET.find(it) != null && it.contains("{target = ") }

/** The call that takes lambda %n (the first use of the name after its region, `after`), when it is let or run's
 *  function (inlined there, as K2 inlines them): that call's line. */
fun inlineUse(after: List<String>, n: String): String? {
    val use = Regex("""%${Regex.escape(n)}(?![0-9A-Za-z_])""")
    val u = after.firstOrNull { use.containsMatchIn(it) } ?: return null
    val m = CALL.find(u) ?: return null
    if (!Regex("""^kotlin\.(let|run)\(""").containsMatchIn(unescape(m.groupValues[2]))) return null
    val args = splitTop(m.groupValues[3]).map { it.trim().removePrefix("%") }
    return u.takeIf { args.size == 2 && args[1] == n }
}

/** A function's static `$default` form (a constructor's is an instance constructor). */
fun isStaticStub(fl: List<String>): Boolean = Regex("""attributes \{[^}]*\bstatic_stub\b""").containsMatchIn(fl[0])

/** A shared var's kotlin.jvm.internal.Ref class (internal name) and its element field's descriptor, by the var's descriptor. */
/** A parameter that is a cell (a var a lifted local function shares): the kotlin.jvm.internal.Ref holding its value. */
fun cellParam(t: String, known: Map<String, String>): String = if (!t.startsWith("!kir.cell<\"")) t else
    "!kir.type<\"" + refOf(descOf(t.removePrefix("!kir.cell<\"").removeSuffix("\">").replace("\\\"", "\""), known)).first.replace('/', '.').replace('$', '.') + "\">"

/** A field holding a captured var's cell (a local class's capture): the kotlin.jvm.internal.Ref it is on the JVM. */
fun cellField(l: String): String = if (!l.trimStart().startsWith("kir.field ") || !l.contains(": !kir.cell<\"")) l else
    Regex(""": !kir\.cell<"((?:[^"\\]|\\.)*)">""").replace(l) { m -> ": !kir.type<\"" +
        refOf(PRIMDESC[m.groupValues[1]]?.first ?: "Ljava/lang/Object;").first.replace('/', '.').replace('$', '.') + "\">" }

fun refOf(vd: String): Pair<String, String> = when (vd) {
    "Z" -> "kotlin/jvm/internal/Ref\$BooleanRef" to "Z"; "B" -> "kotlin/jvm/internal/Ref\$ByteRef" to "B"; "S" -> "kotlin/jvm/internal/Ref\$ShortRef" to "S"
    "C" -> "kotlin/jvm/internal/Ref\$CharRef" to "C"; "I" -> "kotlin/jvm/internal/Ref\$IntRef" to "I"; "J" -> "kotlin/jvm/internal/Ref\$LongRef" to "J"
    "F" -> "kotlin/jvm/internal/Ref\$FloatRef" to "F"; "D" -> "kotlin/jvm/internal/Ref\$DoubleRef" to "D"
    else -> "kotlin/jvm/internal/Ref\$ObjectRef" to "Ljava/lang/Object;" }

/** A static function of a class (an enum's values(), entries getter, $values() and initializer). */
fun isStaticMember(fl: List<String>): Boolean = Regex("""attributes \{[^}]*\bstatic_member\b""").containsMatchIn(fl[0])
fun isStaticFn(fl: List<String>): Boolean = isStaticStub(fl) || isStaticMember(fl)


/** Son stage 4, SSA register coloring, on the JVM's locals: in each method the locals past its parameters are recolored so
 *  two never live at once share a slot.  Liveness is over the method's own bytecode (its branches, switches and exception
 *  handlers), so the slots the backend shares between names (a cast, apply, a when's result) are colored as the one local
 *  they are.  A method whose slots mix kinds or widths keeps its own; a class whose colored form fails verification is
 *  written uncolored and counted.  On with -Dkir.color=true. */
val COLOR = System.getProperty("kir.color") == "true"
var colorMethods = 0; var colorSkips = 0; var colorFallbacks = 0

fun colored(cf: ClassFile, bytes: ByteArray): ByteArray {
    if (!COLOR) return bytes
    val cm = cf.parse(bytes)
    val maps = HashMap<String, IntArray>()
    for (m in cm.methods()) { val code = m.code().orElse(null) ?: continue
        val map = colorMap(m, code as java.lang.classfile.attribute.CodeAttribute)
        if (map == null) colorSkips++ else if (map.isNotEmpty()) { maps[m.methodName().stringValue() + m.methodType().stringValue()] = map; colorMethods++ } }
    if (maps.isEmpty()) return bytes
    val out = cf.transformClass(cm, java.lang.classfile.ClassTransform { cb, ce ->
        val map = (ce as? java.lang.classfile.MethodModel)?.let { maps[it.methodName().stringValue() + it.methodType().stringValue()] }
        if (map == null) cb.with(ce)
        else cb.transformMethod(ce as java.lang.classfile.MethodModel, java.lang.classfile.MethodTransform.transformingCode(java.lang.classfile.CodeTransform { b, e ->
            when (e) {
                is java.lang.classfile.instruction.LoadInstruction -> b.loadLocal(e.typeKind(), map[e.slot()])
                is java.lang.classfile.instruction.StoreInstruction -> b.storeLocal(e.typeKind(), map[e.slot()])
                is java.lang.classfile.instruction.IncrementInstruction -> b.iinc(map[e.slot()], e.constant())
                else -> b.with(e)
            } }))
    })
    if (cf.verify(out).isNotEmpty()) { colorFallbacks++; return bytes }
    return out
}

/** A method's slot map (old slot to new), empty when coloring saves nothing, null when it is not colored. */
fun colorMap(m: java.lang.classfile.MethodModel, code: java.lang.classfile.attribute.CodeAttribute): IntArray? {
    val ins = ArrayList<java.lang.classfile.Instruction>(); val at = HashMap<java.lang.classfile.Label, Int>()
    for (e in code.elementList()) when (e) { is java.lang.classfile.instruction.LabelTarget -> at[e.label()] = ins.size; is java.lang.classfile.Instruction -> ins.add(e); else -> {} }
    var first = if (m.flags().has(java.lang.reflect.AccessFlag.STATIC)) 0 else 1
    for (p in m.methodTypeSymbol().parameterList()) first += if (p.descriptorString() == "J" || p.descriptorString() == "D") 2 else 1
    val kindOf = java.util.TreeMap<Int, java.lang.classfile.TypeKind>()
    fun acc(sl: Int, k: java.lang.classfile.TypeKind): Boolean { if (sl < first) return true; val k0 = kindOf.putIfAbsent(sl, k); return k0 == null || k0 == k }
    for (i in ins) { val ok = when (i) {
        is java.lang.classfile.instruction.LoadInstruction -> acc(i.slot(), i.typeKind())
        is java.lang.classfile.instruction.StoreInstruction -> acc(i.slot(), i.typeKind())
        is java.lang.classfile.instruction.IncrementInstruction -> acc(i.slot(), java.lang.classfile.TypeKind.INT)
        else -> true }
        if (!ok) return null }
    for ((sl, k) in kindOf) if (k.slotSize() == 2 && (kindOf.containsKey(sl + 1) || sl + 1 < first)) return null
    if (kindOf.isEmpty()) return IntArray(0)
    val vars = kindOf.keys.toList(); val id = HashMap<Int, Int>(); vars.forEachIndexed { j, v -> id[v] = j }
    val n = ins.size
    val use = arrayOfNulls<Int>(n); val def = arrayOfNulls<Int>(n)
    for ((i, x) in ins.withIndex()) when (x) {
        is java.lang.classfile.instruction.LoadInstruction -> use[i] = id[x.slot()]
        is java.lang.classfile.instruction.StoreInstruction -> def[i] = id[x.slot()]
        is java.lang.classfile.instruction.IncrementInstruction -> { use[i] = id[x.slot()]; def[i] = id[x.slot()] }; else -> {} }
    val succ = Array(n) { i -> when (val x = ins[i]) {
        is java.lang.classfile.instruction.BranchInstruction -> if (x.opcode() == java.lang.classfile.Opcode.GOTO || x.opcode() == java.lang.classfile.Opcode.GOTO_W) listOf(at.getValue(x.target())) else listOf(at.getValue(x.target()), i + 1)
        is java.lang.classfile.instruction.TableSwitchInstruction -> x.cases().map { at.getValue(it.target()) } + at.getValue(x.defaultTarget())
        is java.lang.classfile.instruction.LookupSwitchInstruction -> x.cases().map { at.getValue(it.target()) } + at.getValue(x.defaultTarget())
        is java.lang.classfile.instruction.ReturnInstruction, is java.lang.classfile.instruction.ThrowInstruction -> emptyList()
        else -> listOf(i + 1) }.filter { it < n }.toMutableList() }
    for (h in code.exceptionHandlers()) { val a = at.getValue(h.tryStart()); val z = at.getValue(h.tryEnd()); val hd = at.getValue(h.handler())
        for (i in a until z) succ[i].add(hd) }
    val liveIn = Array(n) { java.util.BitSet() }; val liveOut = Array(n) { java.util.BitSet() }
    var changed = true
    while (changed) { changed = false
        for (i in n - 1 downTo 0) {
            val o = java.util.BitSet(); for (s0 in succ[i]) o.or(liveIn[s0])
            val inn = o.clone() as java.util.BitSet; def[i]?.let { inn.clear(it) }; use[i]?.let { inn.set(it) }
            if (o != liveOut[i] || inn != liveIn[i]) { liveOut[i] = o; liveIn[i] = inn; changed = true } } }
    if (n > 0 && !liveIn[0].isEmpty) return null // a local read before any write on some path
    val inter = Array(vars.size) { java.util.BitSet() }
    for (i in 0 until n) { val d0 = def[i] ?: continue; val lo = liveOut[i]
        var w = lo.nextSetBit(0); while (w >= 0) { if (w != d0) { inter[d0].set(w); inter[w].set(d0) }; w = lo.nextSetBit(w + 1) } }
    // greedy, in order of first appearance; a color is (kind, index), its slot laid out in the same order
    val order = ArrayList<Int>(); val seen = java.util.BitSet()
    for (i in 0 until n) { (def[i] ?: use[i])?.let { if (!seen.get(it)) { seen.set(it); order.add(it) } } }
    val colorOf = IntArray(vars.size) { -1 }; val members = HashMap<Pair<java.lang.classfile.TypeKind, Int>, java.util.BitSet>()
    for (v in order) { val k = kindOf.getValue(vars[v]); var c = 0
        while (true) { val mem = members.getOrPut(k to c) { java.util.BitSet() }; if (!mem.intersects(inter[v])) { mem.set(v); colorOf[v] = c; break }; c++ } }
    val slotOf = LinkedHashMap<Pair<java.lang.classfile.TypeKind, Int>, Int>(); var next = first
    val map = IntArray(vars.last() + 2) { it }
    for (v in order) { val k = kindOf.getValue(vars[v]); map[vars[v]] = slotOf.getOrPut(k to colorOf[v]) { val s0 = next; next += k.slotSize(); s0 } }
    if (next >= code.maxLocals()) return IntArray(0)
    return map
}


/** Son stage 5, JIT counters: each method with code counts its calls on entry in COUNTERS.HITS (its index in COUNTED), and
 *  COUNTERS writes `count method` lines when the JVM exits, to the file -Dkir.counters.out names.  On with
 *  -Dkir.counters=<internal name of the counters class>. */
val COUNTERS: String? = System.getProperty("kir.counters")
val COUNTED = ArrayList<String>()

fun counted(cf: ClassFile, bytes: ByteArray): ByteArray {
    val cn = COUNTERS ?: return bytes
    val cm = cf.parse(bytes); val owner = cm.thisClass().asInternalName()
    val hc = ClassDesc.ofInternalName(cn); val la = ClassDesc.ofDescriptor("[J")
    return cf.transformClass(cm, java.lang.classfile.ClassTransform { cb, ce ->
        val m = ce as? java.lang.classfile.MethodModel
        if (m == null || m.code().isEmpty) { cb.with(ce); return@ClassTransform }
        val id = COUNTED.size; COUNTED.add(owner + "." + m.methodName().stringValue() + m.methodType().stringValue())
        cb.transformMethod(m, java.lang.classfile.MethodTransform.transformingCode(object : java.lang.classfile.CodeTransform {
            override fun atStart(b: java.lang.classfile.CodeBuilder) { b.getstatic(hc, "HITS", la); b.loadConstant(id); b.dup2(); b.laload(); b.lconst_1(); b.ladd(); b.lastore() }
            override fun accept(b: java.lang.classfile.CodeBuilder, e: java.lang.classfile.CodeElement) { b.with(e) }
        }))
    })
}

/** The counters class: HITS and NAMES built in <clinit>, itself a Thread registered as a shutdown hook whose run writes them. */
fun countersClass(cf: ClassFile, cn: String): ByteArray {
    val me = ClassDesc.ofInternalName(cn); val md = java.lang.constant.MethodTypeDesc::ofDescriptor
    val la = ClassDesc.ofDescriptor("[J"); val sa = ClassDesc.ofDescriptor("[Ljava/lang/String;")
    val str = ClassDesc.ofInternalName("java/lang/String"); val sb = ClassDesc.ofInternalName("java/lang/StringBuilder")
    val thread = ClassDesc.ofInternalName("java/lang/Thread")
    return cf.build(me) { b ->
        b.withFlags(ClassFile.ACC_PUBLIC or ClassFile.ACC_FINAL or ClassFile.ACC_SUPER); b.withSuperclass(thread)
        b.withField("HITS", la, ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC or ClassFile.ACC_FINAL)
        b.withField("NAMES", sa, ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC or ClassFile.ACC_FINAL)
        b.withMethodBody("<init>", md("()V"), ClassFile.ACC_PUBLIC) { c -> c.aload(0); c.invokespecial(thread, "<init>", md("()V")); c.return_() }
        // names in chunks of static methods, each under the 64 KiB a method may hold
        val chunks = COUNTED.indices.chunked(2000)
        for ((k, ch) in chunks.withIndex()) b.withMethodBody("names$k", md("([Ljava/lang/String;)V"), ClassFile.ACC_STATIC or ClassFile.ACC_PRIVATE) { c ->
            for (i in ch) { c.aload(0); c.loadConstant(i); c.ldc(c.constantPool().stringEntry(COUNTED[i])); c.aastore() }; c.return_() }
        b.withMethodBody("<clinit>", md("()V"), ClassFile.ACC_STATIC) { c ->
            c.loadConstant(COUNTED.size); c.newarray(java.lang.classfile.TypeKind.LONG); c.putstatic(me, "HITS", la)
            c.loadConstant(COUNTED.size); c.anewarray(str); c.dup(); c.putstatic(me, "NAMES", sa)
            for (k in chunks.indices) { if (k < chunks.size - 1) c.dup(); c.invokestatic(me, "names$k", md("([Ljava/lang/String;)V")) }
            if (chunks.isEmpty()) c.pop()
            c.invokestatic(ClassDesc.ofInternalName("java/lang/Runtime"), "getRuntime", md("()Ljava/lang/Runtime;"))
            c.new_(me); c.dup(); c.invokespecial(me, "<init>", md("()V"))
            c.invokevirtual(ClassDesc.ofInternalName("java/lang/Runtime"), "addShutdownHook", md("(Ljava/lang/Thread;)V")); c.return_() }
        // run: the lines of every method called at least once, to -Dkir.counters.out (nothing when unset)
        b.withMethodBody("run", md("()V"), ClassFile.ACC_PUBLIC) { c ->
            c.ldc(c.constantPool().stringEntry("kir.counters.out")); c.invokestatic(ClassDesc.ofInternalName("java/lang/System"), "getProperty", md("(Ljava/lang/String;)Ljava/lang/String;")); c.astore(1)
            val done = c.newLabel(); c.aload(1); c.ifnull(done)
            c.new_(sb); c.dup(); c.invokespecial(sb, "<init>", md("()V")); c.astore(2)
            c.iconst_0(); c.istore(3)
            val top = c.newLabel(); val next = c.newLabel(); val end = c.newLabel()
            c.labelBinding(top); c.iload(3); c.getstatic(me, "HITS", la); c.arraylength(); c.if_icmpge(end)
            c.getstatic(me, "HITS", la); c.iload(3); c.laload(); c.lconst_0(); c.lcmp(); c.ifeq(next)
            c.aload(2); c.getstatic(me, "HITS", la); c.iload(3); c.laload(); c.invokevirtual(sb, "append", md("(J)Ljava/lang/StringBuilder;"))
            c.bipush(32); c.invokevirtual(sb, "append", md("(C)Ljava/lang/StringBuilder;"))
            c.getstatic(me, "NAMES", sa); c.iload(3); c.aaload(); c.invokevirtual(sb, "append", md("(Ljava/lang/String;)Ljava/lang/StringBuilder;"))
            c.bipush(10); c.invokevirtual(sb, "append", md("(C)Ljava/lang/StringBuilder;")); c.pop()
            c.labelBinding(next); c.iinc(3, 1); c.goto_(top)
            c.labelBinding(end)
            c.aload(1); c.iconst_0(); c.anewarray(str); c.invokestatic(ClassDesc.ofInternalName("java/nio/file/Path"), "of", md("(Ljava/lang/String;[Ljava/lang/String;)Ljava/nio/file/Path;"), true)
            c.aload(2); c.iconst_0(); c.anewarray(ClassDesc.ofInternalName("java/nio/file/OpenOption"))
            c.invokestatic(ClassDesc.ofInternalName("java/nio/file/Files"), "writeString", md("(Ljava/nio/file/Path;Ljava/lang/CharSequence;[Ljava/nio/file/OpenOption;)Ljava/nio/file/Path;")); c.pop()
            c.labelBinding(done); c.return_() }
    }
}
