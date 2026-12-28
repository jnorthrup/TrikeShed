package borg.trikeshed.mlir

import java.io.File
import java.lang.classfile.ClassFile
import java.lang.classfile.CodeBuilder
import java.lang.constant.ClassDesc
import java.lang.constant.ConstantDescs.CD_Integer
import java.lang.constant.ConstantDescs.CD_Long
import java.lang.constant.ConstantDescs.CD_Object
import java.lang.constant.ConstantDescs.CD_int
import java.lang.constant.ConstantDescs.CD_long
import java.lang.constant.ConstantDescs.CD_void
import java.lang.constant.MethodTypeDesc
import java.net.URLClassLoader

/** The Kotlin types that are a JVM int (Int, Short, Byte, Char, Boolean and the unsigned UInt, UShort, UByte, inline classes erased) and a JVM long (Long, ULong). */
val INTS: Set<String> = setOf("kotlin.Int", "kotlin.Short", "kotlin.Byte", "kotlin.Char", "kotlin.Boolean", "kotlin.UInt", "kotlin.UShort", "kotlin.UByte").mapTo(HashSet()) { "!kir.type<\"$it\">" }
val LONGS: Set<String> = setOf("kotlin.Long", "kotlin.ULong").mapTo(HashSet()) { "!kir.type<\"$it\">" }

/** A kir type as its JVM kind: I an int, J a long, L a reference. */
fun kindOf(kirType: String): Char = if (kirType in INTS) 'I' else if (kirType in LONGS) 'J' else 'L'
fun asDesc(k: Char): ClassDesc = when (k) { 'I' -> CD_int; 'J' -> CD_long; else -> CD_Object }

/** A primitive operator the JVM has opcodes for: the kind it leaves, and the code over its operands on the stack. */
class Prim(val kind: Char, val code: CodeBuilder.() -> Unit)

/** The Kotlin primitive operators by the callee name the IR gives them: arithmetic, bits, conversions, not, hashCode. */
val ARITH: Map<String, Prim> = HashMap<String, Prim>().apply {
    for ((op, i, l) in listOf(
        Triple("plus", CodeBuilder::iadd, CodeBuilder::ladd), Triple("minus", CodeBuilder::isub, CodeBuilder::lsub),
        Triple("times", CodeBuilder::imul, CodeBuilder::lmul), Triple("div", CodeBuilder::idiv, CodeBuilder::ldiv),
        Triple("rem", CodeBuilder::irem, CodeBuilder::lrem), Triple("and", CodeBuilder::iand, CodeBuilder::land),
        Triple("or", CodeBuilder::ior, CodeBuilder::lor), Triple("xor", CodeBuilder::ixor, CodeBuilder::lxor),
    )) {
        put("kotlin.Int.$op(kotlin.Int)", Prim('I') { i(this) })
        put("kotlin.Long.$op(kotlin.Long)", Prim('J') { l(this) })
    }
    for ((op, i, l) in listOf(
        Triple("shl", CodeBuilder::ishl, CodeBuilder::lshl), Triple("shr", CodeBuilder::ishr, CodeBuilder::lshr),
        Triple("ushr", CodeBuilder::iushr, CodeBuilder::lushr),
    )) {
        put("kotlin.Int.$op(kotlin.Int)", Prim('I') { i(this) })
        put("kotlin.Long.$op(kotlin.Int)", Prim('J') { l(this) })
    }
    put("kotlin.Int.unaryMinus()", Prim('I') { ineg() })
    put("kotlin.Long.unaryMinus()", Prim('J') { lneg() })
    put("kotlin.Int.inc()", Prim('I') { loadConstant(1); iadd() })
    put("kotlin.Int.dec()", Prim('I') { loadConstant(1); isub() })
    put("kotlin.Boolean.not()", Prim('I') { loadConstant(1); ixor() })
    for (t in listOf("Int", "Short", "Byte")) {
        put("kotlin.$t.toLong()", Prim('J') { i2l() })
        put("kotlin.$t.toInt()", Prim('I') { })
        put("kotlin.$t.toShort()", Prim('I') { i2s() })
        put("kotlin.$t.toByte()", Prim('I') { i2b() })
        put("kotlin.$t.hashCode()", Prim('I') { })
    }
    put("kotlin.Long.toLong()", Prim('J') { })
    put("kotlin.Long.toInt()", Prim('I') { l2i() })
    put("kotlin.Long.toShort()", Prim('I') { l2i(); i2s() })
    put("kotlin.Long.toByte()", Prim('I') { l2i(); i2b() })
    // Long.hashCode is (x xor (x ushr 32)).toInt(), as java.lang.Long.hashCode
    put("kotlin.Long.hashCode()", Prim('I') { invokestatic(ClassDesc.of("java.lang", "Long"), "hashCode", MethodTypeDesc.of(CD_int, CD_long)) })
}

/** The comparison intrinsics with a JVM conditional branch, by the callee name the IR gives them; a long compares by lcmp first. */
val CMP: Map<String, java.lang.classfile.Opcode> = HashMap<String, java.lang.classfile.Opcode>().apply {
    for ((op, ii, z) in listOf(
        Triple("less", java.lang.classfile.Opcode.IF_ICMPLT, java.lang.classfile.Opcode.IFLT),
        Triple("lessOrEqual", java.lang.classfile.Opcode.IF_ICMPLE, java.lang.classfile.Opcode.IFLE),
        Triple("greater", java.lang.classfile.Opcode.IF_ICMPGT, java.lang.classfile.Opcode.IFGT),
        Triple("greaterOrEqual", java.lang.classfile.Opcode.IF_ICMPGE, java.lang.classfile.Opcode.IFGE),
    )) {
        put("kotlin.internal.ir.$op(kotlin.Int,kotlin.Int)", ii)
        put("kotlin.internal.ir.$op(kotlin.Long,kotlin.Long)", z)
    }
}

/** `==` as the JVM has it: Objects.equals on references (Kotlin's EQEQ is Intrinsics.areEqual). */
val EQ: Set<String> = setOf("kotlin.internal.ir.EQEQ(kotlin.Any?,kotlin.Any?)")

val FUNC = Regex("""^\s*kir\.func @("(?:[^"\\]|\\.)*"|\S+) \((.*)\) -> (!kir\.type<.*>) (attributes \{[^}]*\} )?\{""")
val KONST = Regex("""^\s*%(\S+) = kir\.const (-?\d+|true|false)( : i(?:8|16|32|64))? -> (!kir\.type<[^>]*>)""")
val CALL = Regex("""^\s*%(\S+) = kir\.call "([^"]+)"\((.*)\) :""")
val RET = Regex("""^\s*kir\.return %(\S+) :""")
val ENTRY = Regex("""^\s*\^bb0\((.*)\):""")
val YIELD = Regex("""^\s*kir\.yield %(\S+) :""")
val WHEN = Regex("""^\s*%(\S+) = kir\.when.*: (!kir\.type<.*>) \{""")
/** a break or a continue, and how many loops are inside the one it is of (none said: the nearest) */
val JUMP = Regex("""kir\.(break|continue)(?: \{depth = (\d+) : i32\})?""")
val WHILE = Regex("""^\s*%(\S+) = kir\.while.*: (!kir\.type<.*>) cond \{""")
val LAMBDA = Regex("""^\s*%(\S+) = kir\.lambda \((.*)\) -> (.*?) as (!kir\.type<.*>) \{""")
val CELL = Regex("""^\s*%(\S+) = kir\.cell %(\S+) :""")
val CELLGET = Regex("""^\s*%(\S+) = kir\.cell_get %(\S+) :""")
val CELLSET = Regex("""^\s*kir\.cell_set %(\S+), %(\S+) :""")

/**
 * The JVM backend's identity schedule: a kir text (mlir-nix's kir dialect) is read for functions of
 * constants, same-module calls, Int operators and comparisons, whens, whiles, cells, lambdas and
 * returns over `kotlin.Int`, `kotlin.Boolean` (a JVM int) and reference types (a JVM Object).  Each is
 * a static method of one class; a lambda is a static method too, wrapped in a generated Function1
 * companion class.  The class is loaded and, with `run`, every method is invoked with sample
 * arguments to prove it runs.  A function outside that subset is skipped with its reason, never stubbed.
 *
 * Usage: KirToClassKt <kir file> <output dir> [run].
 */
fun main(args: Array<String>) {
    val lines = File(args[0]).readText().lines()
    val out = File(args[1])
    val funcs = LinkedHashMap<String, Fn>()
    var cur: Fn? = null
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        FUNC.find(line)?.let { m ->
            cur = Fn(m.groupValues[1].trim('"'), m.groupValues[2].split(", ").filter { it.isNotBlank() }.map { it.trim() }, m.groupValues[3])
            funcs[cur!!.name] = cur!!
        }
        val f = cur
        if (f != null) {
            // the function's own entry is the first ^bb0; a lambda's entry binds values the flat model does not name
            if (f.paramNames.isEmpty()) ENTRY.find(line)?.let { m -> f.paramNames.addAll(m.groupValues[1].split(", ").map { it.substringBefore(":").trim().removePrefix("%") }) }
            KONST.find(line)?.let { m ->
                val raw = m.groupValues[2]
                f.ops.add(Const(m.groupValues[1], if (raw == "true") 1 else if (raw == "false") 0 else raw.toLong(), kindOf(m.groupValues[4])))
            }
            CALL.find(line)?.let { m ->
                val a = m.groupValues[3]
                f.ops.add(Call(m.groupValues[1], m.groupValues[2], if (a.isBlank()) emptyList() else a.split(", ").map { it.trim().removePrefix("%") }))
            }
            RET.find(line)?.let { f.ops.add(Ret(it.groupValues[1])) }
            CELL.find(line)?.let { m -> f.ops.add(Cell(m.groupValues[1], m.groupValues[2])) }
            CELLGET.find(line)?.let { m -> f.ops.add(CellGet(m.groupValues[1], m.groupValues[2])) }
            CELLSET.find(line)?.let { m -> f.ops.add(CellSet(m.groupValues[1], m.groupValues[2])) }
            for (capture in CAPTURES) {
                capture.find(line)?.let { m ->
                    var depth = 0
                    val raw = ArrayList<String>()
                    var j = i
                    do {
                        val l = lines[j]
                        depth += l.count { it == '{' } - l.count { it == '}' }
                        raw.add(l)
                        j++
                    } while (depth > 0 && j < lines.size)
                    f.ops.add(makeOp(capture, m, raw))
                    i = j - 1
                }
            }
            if (line.trim() == "}") cur = null
        }
        i++
    }
    val pkg = "borg.trikeshed.kir.generated"
    val importable = importable(funcs)
    val methods = LinkedHashMap<String, Fn>()
    for ((idx, f) in funcs.values.withIndex()) {
        if (f in importable) methods["m$idx"] = f
        else println("skipped ${f.name}: ${reason(f, funcs) ?: undefined(f) ?: "calls a function that is not importable"}")
    }
    val lambdaMethods = LinkedHashMap<String, Lambda>()
    for ((m, f) in methods) {
        var k = 0
        for (op in f.ops) if (op is Lambda) lambdaMethods["$m\$l${k++}"] = op
    }
    val desc = ClassDesc.of(pkg, "K0")
    val companions = ArrayList<Pair<String, Lambda>>()
    val bytes = ClassFile.of().build(desc) { cb ->
        for ((m, f) in methods) {
            val mt = MethodTypeDesc.of(asDesc(kindOf(f.ret)), *Array(f.params.size) { asDesc(kindOf(f.params[it])) })
            cb.withMethodBody(m, mt, ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC) { c -> Emitter(c, methods, desc, f, m, companions).run() }
        }
        for ((ln, lop) in lambdaMethods) {
            val body = lambdaBody(lop)
            val mt = MethodTypeDesc.of(asDesc(kindOf(body.ret)), *Array(body.params.size) { asDesc(kindOf(body.params[it])) })
            cb.withMethodBody(ln, mt, ClassFile.ACC_PUBLIC or ClassFile.ACC_STATIC) { c -> Emitter(c, methods, desc, body, ln, companions).run() }
        }
    }
    val file = File(out, pkg.replace('.', '/') + "/K0.class")
    file.parentFile.mkdirs()
    file.writeBytes(bytes)
    // one FunctionN companion a lambda: invoke unboxes its arguments, calls the lambda method, boxes the result
    for ((name, lop) in companions) {
        val cls = ClassDesc.of(pkg, "L$name")
        val arity = lop.params.size
        val fn = ClassDesc.of("kotlin.jvm.functions", "Function$arity")
        val cb = ClassFile.of().build(cls) { b ->
            b.withFlags(ClassFile.ACC_PUBLIC or ClassFile.ACC_FINAL)
            b.withInterfaceSymbols(fn)
            b.withMethodBody("<init>", MethodTypeDesc.of(CD_void), ClassFile.ACC_PUBLIC) { c ->
                c.aload(0); c.invokespecial(CD_Object, "<init>", MethodTypeDesc.of(CD_void)); c.return_()
            }
            b.withMethodBody("invoke", MethodTypeDesc.of(CD_Object, *Array(arity) { CD_Object }), ClassFile.ACC_PUBLIC) { c ->
                for (i in 0 until arity) {
                    c.aload(i + 1)
                    when (kindOf(lop.params[i])) {
                        'I' -> { c.checkcast(CD_Integer); c.invokevirtual(CD_Integer, "intValue", MethodTypeDesc.of(CD_int)) }
                        'J' -> { c.checkcast(CD_Long); c.invokevirtual(CD_Long, "longValue", MethodTypeDesc.of(CD_long)) }
                    }
                }
                c.invokestatic(desc, name, MethodTypeDesc.of(asDesc(kindOf(lop.ret)), *Array(arity) { asDesc(kindOf(lop.params[it])) }))
                when (kindOf(lop.ret)) {
                    'I' -> c.invokestatic(CD_Integer, "valueOf", MethodTypeDesc.of(CD_Integer, CD_int))
                    'J' -> c.invokestatic(CD_Long, "valueOf", MethodTypeDesc.of(CD_Long, CD_long))
                }
                c.areturn()
            }
        }
        val lf = File(out, pkg.replace('.', '/') + "/L$name.class")
        lf.writeBytes(cb)
    }
    println("emitted ${methods.size} methods and ${companions.size} lambda companions: $file")
    if (args.size < 3 || args[2] != "run") return
    val loader = URLClassLoader(arrayOf(out.toURI().toURL()), ClassLoader.getSystemClassLoader())
    val cls = Class.forName("$pkg.K0", true, loader)
    for ((m, f) in methods) {
        val kinds = f.params.map(::kindOf)
        val argv = Array<Any?>(kinds.size) { when (kinds[it]) { 'I' -> (it + 1) * 5; 'J' -> (it + 1) * 5L; else -> null } }
        val method = cls.getMethod(m, *Array(kinds.size) { when (kinds[it]) { 'I' -> java.lang.Integer.TYPE; 'J' -> java.lang.Long.TYPE; else -> Any::class.java } })
        val shown = try { method.invoke(null, *argv)?.toString() } catch (t: Throwable) { "threw ${t.javaClass.simpleName}" }
        println("${f.name}(${argv.joinToString()}) = $shown")
    }
    for ((name, lop) in companions) {
        val l = Class.forName("$pkg.L$name", true, loader)
        val arity = lop.params.size
        val shown = try {
            val argv = Array<Any?>(arity) { (it + 1) * 5 }
            l.getMethod("invoke", *Array(arity) { Any::class.java }).invoke(l.getDeclaredConstructor().newInstance(), *argv)?.toString()
        } catch (t: Throwable) { "threw ${t.javaClass.simpleName}" }
        println("lambda $name(${(1..arity).joinToString { "${it * 5}" }}) = $shown")
    }
}

class Fn(val name: String, val params: List<String>, val ret: String) { val ops = ArrayList<Op>(); val paramNames = ArrayList<String>() }
sealed interface Op
data class Const(val slot: String, val v: Long, val kind: Char) : Op
data class Call(val slot: String, val callee: String, val args: List<String>) : Op
data class Ret(val v: String) : Op

/** A when as one op: its lines kept whole, parsed by the emitter. */
data class When(val slot: String, val raw: List<String>) : Op

/** A while as one op: its lines kept whole. */
data class While(val slot: String, val raw: List<String>) : Op
data class Cell(val slot: String, val init: String) : Op
data class CellGet(val slot: String, val cell: String) : Op
data class CellSet(val cell: String, val value: String) : Op

/** A lambda as one op: its signature, its lines kept whole, and the entry block's parameter names. */
class Lambda(val slot: String, val params: List<String>, val ret: String, val raw: List<String>) : Op {
    val paramNames = ArrayList<String>()
}

/** The region-capturing ops of the reader, by regex. */
val CAPTURES: List<Regex> = listOf(WHILE, WHEN, LAMBDA)

fun makeOp(r: Regex, m: MatchResult, raw: List<String>): Op = when (r) {
    WHILE -> While(m.groupValues[1], raw)
    WHEN -> When(m.groupValues[1], raw)
    else -> Lambda(m.groupValues[1], m.groupValues[2].split(", ").filter { it.isNotBlank() }.map { it.trim() }, m.groupValues[3], raw).also { l ->
        raw.firstOrNull { ENTRY.find(it) != null }?.let { e -> l.paramNames.addAll(ENTRY.find(e)!!.groupValues[1].split(", ").map { it.substringBefore(":").trim().removePrefix("%") }) }
    }
}

/** A lambda's body as a function: its own parameters and the lines after the header. */
fun lambdaBody(l: Lambda): Fn {
    val f = Fn("<lambda ${l.slot}>", l.params, l.ret)
    f.paramNames.addAll(l.paramNames)
    for (line in l.raw.drop(1)) {
        KONST.find(line)?.let { m ->
            val raw = m.groupValues[2]
            f.ops.add(Const(m.groupValues[1], if (raw == "true") 1 else if (raw == "false") 0 else raw.toLong(), kindOf(m.groupValues[4])))
        }
        CALL.find(line)?.let { m ->
            val a = m.groupValues[3]
            f.ops.add(Call(m.groupValues[1], m.groupValues[2], if (a.isBlank()) emptyList() else a.split(", ").map { it.trim().removePrefix("%") }))
        }
        RET.find(line)?.let { f.ops.add(Ret(it.groupValues[1])) }
        CELL.find(line)?.let { m -> f.ops.add(Cell(m.groupValues[1], m.groupValues[2])) }
        CELLGET.find(line)?.let { m -> f.ops.add(CellGet(m.groupValues[1], m.groupValues[2])) }
        CELLSET.find(line)?.let { m -> f.ops.add(CellSet(m.groupValues[1], m.groupValues[2])) }
    }
    return f
}

/** Why a lambda cannot be emitted, or null when it can: straight-line lines that read only their own parameters. */
fun lambdaProblem(l: Lambda): String? {
    if (l.raw.drop(1).any { r -> CAPTURES.any { it.find(r) != null } }) return "a lambda with a nested region"
    if (l.params.size !in 1..2) return "a lambda of ${l.params.size} parameters (only Function1 and Function2 are emitted)"
    val known = HashSet<String>(l.paramNames)
    for (line in l.raw.drop(1)) {
        if (line.trim().startsWith("^bb0") || line.trim() == "}") continue
        KONST.find(line)?.let { known.add(it.groupValues[1]) }
        CALL.find(line)?.let { m ->
            for (a in m.groupValues[3].split(", ").map { it.trim().removePrefix("%") }) if (a.isNotBlank() && a !in known) return "a lambda that captures $a"
            known.add(m.groupValues[1])
        }
        for (r in listOf(CELL, CELLGET)) r.find(line)?.let { m ->
            if (m.groupValues[2] !in known) return "a lambda that captures ${m.groupValues[2]}"
            known.add(m.groupValues[1])
        }
        CELLSET.find(line)?.let { m -> if (m.groupValues[1] !in known || m.groupValues[2] !in known) return "a lambda that captures ${m.groupValues[2]}" }
        YIELD.find(line)?.let { m -> if (m.groupValues[1] !in known) return "a lambda that captures ${m.groupValues[1]}" }
    }
    return null
}

/** The straight-line body of one function: SSA names to JVM local slots (and each slot's kind), and the region ops. */
class Emitter(val c: CodeBuilder, val methods: Map<String, Fn>, val desc: ClassDesc, val f: Fn, val m: String = "", val companions: MutableList<Pair<String, Lambda>> = ArrayList()) {
    var slot = 0
    var lambdas = 0
    val at = HashMap<String, Int>()
    val slotKind = HashMap<Int, Char>()

    fun loadSlot(s: Int) = when (slotKind.getValue(s)) { 'I' -> c.iload(s); 'J' -> c.lload(s); else -> c.aload(s) }
    fun storeSlot(s: Int) = when (slotKind.getValue(s)) { 'I' -> c.istore(s); 'J' -> c.lstore(s); else -> c.astore(s) }
    /** A fresh local of kind k: a long takes two slots. */
    fun local(k: Char): Int { val s = slot; slot += if (k == 'J') 2 else 1; slotKind[s] = k; return s }
    fun load(n: String) = loadSlot(at.getValue(n))
    fun store(n: String, k: Char) { val s = local(k); storeSlot(s); at[n] = s }
    fun storeAt(n: String) = storeSlot(at.getValue(n))
    fun konst(n: String, v: Long, k: Char) {
        when (k) { 'J' -> c.loadConstant(v); 'I' -> c.loadConstant(v.toInt()); else -> throw IllegalStateException("a constant of a reference type") }
        store(n, k)
    }
    fun kindOfSlot(n: String): Char = slotKind.getValue(at.getValue(n))

    fun run() {
        val ps = f.params.map { local(kindOf(it)) }
        ps.forEachIndexed { i, s -> at["#p$i"] = s }
        f.paramNames.forEachIndexed { i, n -> at[n] = ps[i] }
        for (op in f.ops) when (op) {
            is Const -> konst(op.slot, op.v, op.kind)
            is Call -> call(op)
            is Ret -> { load(op.v); when (kindOf(f.ret)) { 'I' -> c.ireturn(); 'J' -> c.lreturn(); else -> c.areturn() } }
            is When -> whenOp(op)
            is While -> whileOp(op)
            is Cell -> { load(op.init); store(op.slot, kindOfSlot(op.init)) }
            is CellGet -> { load(op.cell); store(op.slot, kindOfSlot(op.cell)) }
            is CellSet -> { load(op.value); storeAt(op.cell) }
            is Lambda -> lambdaOp(op, lambdas++)
        }
    }

    fun call(op: Call) {
        for (a in op.args) load(a)
        val arith = ARITH[op.callee]
        val cmp = CMP[op.callee]
        if (arith != null) { arith.code(c); store(op.slot, arith.kind) } else if (cmp != null) {
            if (op.callee.endsWith("(kotlin.Long,kotlin.Long)")) c.lcmp()
            pushBranch(cmp); store(op.slot, 'I')
        } else if (op.callee in EQ) {
            // == on two primitives of one kind is their comparison; else Objects.equals over references
            val ks = op.args.map(::kindOfSlot)
            when {
                ks.all { it == 'I' } -> pushBranch(java.lang.classfile.Opcode.IF_ICMPEQ)
                ks.all { it == 'J' } -> { c.lcmp(); pushBranch(java.lang.classfile.Opcode.IFEQ) }
                ks.all { it == 'L' } -> c.invokestatic(ClassDesc.of("java.util", "Objects"), "equals", MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_boolean, CD_Object, CD_Object))
                else -> throw IllegalStateException("== over a primitive and a reference")
            }
            store(op.slot, 'I')
        } else {
            val target = methods.entries.first { it.value.name == op.callee }
            val t = target.value
            c.invokestatic(desc, target.key, MethodTypeDesc.of(asDesc(kindOf(t.ret)), *Array(t.params.size) { asDesc(kindOf(t.params[it])) }))
            store(op.slot, kindOf(t.ret))
        }
    }

    /** A conditional branch that pushes its 0 or 1. */
    fun pushBranch(op: java.lang.classfile.Opcode) {
        val yes = c.newLabel(); val done = c.newLabel()
        c.branch(op, yes); c.loadConstant(0); c.branch(java.lang.classfile.Opcode.GOTO, done)
        c.labelBinding(yes); c.loadConstant(1); c.labelBinding(done)
    }

    /** A lambda: its value is a Function1 companion instance over the lambda method emitted for it. */
    fun lambdaOp(op: Lambda, k: Int) {
        val name = "$m\$l$k"
        val cls = ClassDesc.of("borg.trikeshed.kir.generated", "L$name")
        c.new_(cls); c.dup(); c.invokespecial(cls, "<init>", MethodTypeDesc.of(CD_void))
        store(op.slot, 'L')
        companions.add(name to op)
    }

    /** A while: the condition at the head, an exit branch, the body, and a back edge; a continue is that edge. */
    fun whileOp(op: While) {
        val condLines = ArrayList<String>(); val bodyLines = ArrayList<String>()
        var inBody = false
        for (l in op.raw.drop(1)) {
            val t = l.trim()
            if (t == "} body {") { inBody = true; continue }
            if (t == "}") break
            (if (inBody) bodyLines else condLines).add(l)
        }
        val head = c.newLabel(); val end = c.newLabel()
        c.labelBinding(head)
        var cond: String? = null
        for (l in condLines) lineEmit(l)?.let { cond = it }
        load(cond ?: throw IllegalStateException("a while with no condition")); c.ifeq(end)
        var jumped = false
        for (l in bodyLines) {
            if (l.trim() == "kir.continue") { c.branch(java.lang.classfile.Opcode.GOTO, head); jumped = true; break }
            lineEmit(l)
        }
        if (!jumped) c.branch(java.lang.classfile.Opcode.GOTO, head)
        c.labelBinding(end)
        c.loadConstant(0); store(op.slot, 'I')
    }

    /** One line of a region: a const, a call, a cell op, or a yield of the region's value.  Returns the yielded name. */
    fun lineEmit(l: String): String? {
        var yielded: String? = null
        KONST.find(l)?.let { m ->
            val raw = m.groupValues[2]
            konst(m.groupValues[1], if (raw == "true") 1 else if (raw == "false") 0 else raw.toLong(), kindOf(m.groupValues[4]))
        }
        CALL.find(l)?.let { m ->
            val a = m.groupValues[3]
            call(Call(m.groupValues[1], m.groupValues[2], if (a.isBlank()) emptyList() else a.split(", ").map { it.trim().removePrefix("%") }))
        }
        CELL.find(l)?.let { m -> load(m.groupValues[2]); store(m.groupValues[1], kindOfSlot(m.groupValues[2])) }
        CELLGET.find(l)?.let { m -> load(m.groupValues[2]); store(m.groupValues[1], kindOfSlot(m.groupValues[2])) }
        CELLSET.find(l)?.let { m -> load(m.groupValues[2]); storeAt(m.groupValues[1]) }
        YIELD.find(l)?.let { m -> yielded = m.groupValues[1] }
        return yielded
    }

    class Br(val cond: MutableList<String> = ArrayList(), val then: MutableList<String> = ArrayList())

    /** The branches of a when's lines: a kir.branch's cond region, then its then region. */
    fun branches(raw: List<String>): List<Br> {
        val bs = ArrayList<Br>()
        var b: Br? = null
        var inThen = false
        for (l in raw.drop(1)) {
            val t = l.trim()
            when {
                t.startsWith("kir.branch cond {") -> { b = Br(); bs.add(b!!); inThen = false }
                t == "} then {" -> inThen = true
                t == "}" -> if (inThen) { b = null; inThen = false }
                b != null -> (if (inThen) b!!.then else b!!.cond).add(l)
            }
        }
        return bs
    }

    /** A when: each branch tests its condition and stores its value; the last branch is the else. */
    fun whenOp(op: When) {
        val end = c.newLabel()
        var result = -1
        val bs = branches(op.raw)
        for ((bi, b) in bs.withIndex()) {
            val last = bi == bs.lastIndex
            var cond: String? = null
            for (l in b.cond) lineEmit(l)?.let { cond = it }
            val next = if (last) null else c.newLabel()
            if (next != null) { load(cond ?: throw IllegalStateException("a branch with no condition")); c.ifeq(next) }
            var res: String? = null
            for (l in b.then) lineEmit(l)?.let { res = it }
            val k = kindOfSlot(res ?: throw IllegalStateException("a branch with no value"))
            if (result < 0) result = local(k)
            load(res); storeSlot(result)
            if (next != null) { c.branch(java.lang.classfile.Opcode.GOTO, end); c.labelBinding(next) }
        }
        c.labelBinding(end)
        at[op.slot] = result
    }
}

/** Why a function's body reads a value no earlier line defines, or null when every read is defined first. */
fun undefined(f: Fn): String? {
    val known = HashSet<String>(f.paramNames)
    fun line(l: String) {
        KONST.find(l)?.let { known.add(it.groupValues[1]) }
        CALL.find(l)?.let { m ->
            for (a in m.groupValues[3].split(", ").map { it.trim().removePrefix("%") }) if (a.isNotBlank() && a !in known) throw NoSuchElementException(a)
            known.add(m.groupValues[1])
        }
        for (r in listOf(CELL, CELLGET)) r.find(l)?.let { m ->
            if (m.groupValues[2] !in known) throw NoSuchElementException(m.groupValues[2])
            known.add(m.groupValues[1])
        }
        CELLSET.find(l)?.let { m -> if (m.groupValues[1] !in known || m.groupValues[2] !in known) throw NoSuchElementException(m.groupValues[2]) }
        YIELD.find(l)?.let { m -> if (m.groupValues[1] !in known) throw NoSuchElementException(m.groupValues[1]) }
    }
    return try {
        for (op in f.ops) when (op) {
            is Const -> known.add(op.slot)
            is Call -> { for (a in op.args) if (a !in known) throw NoSuchElementException(a); known.add(op.slot) }
            is Ret -> if (op.v !in known) throw NoSuchElementException(op.v)
            is Cell -> { if (op.init !in known) throw NoSuchElementException(op.init); known.add(op.slot) }
            is CellGet -> { if (op.cell !in known) throw NoSuchElementException(op.cell); known.add(op.slot) }
            is CellSet -> if (op.cell !in known || op.value !in known) throw NoSuchElementException(op.value)
            is Lambda -> known.add(op.slot)
            is When -> { op.raw.forEach(::line); known.add(op.slot) }
            is While -> { op.raw.forEach(::line); known.add(op.slot) }
        }
        null
    } catch (e: NoSuchElementException) {
        "reads ${e.message}, which no earlier line defines"
    }
}

/** Every callee a function names, in its body and in its whens, whiles and lambdas. */
fun callsOf(f: Fn): List<String> = f.ops.flatMap { op ->
    when (op) {
        is Call -> listOf(op.callee)
        is When -> op.raw.mapNotNull { CALL.find(it)?.groupValues?.get(2) }
        is While -> op.raw.mapNotNull { CALL.find(it)?.groupValues?.get(2) }
        is Lambda -> op.raw.mapNotNull { CALL.find(it)?.groupValues?.get(2) }
        else -> emptyList()
    }
}

/** The functions the backend can emit: those in the subset whose every callee is in it too (or an intrinsic, or itself). */
fun importable(funcs: Map<String, Fn>): Set<Fn> {
    val passing = funcs.values.filter { reason(it, funcs) == null && undefined(it) == null }
    val done = LinkedHashSet<Fn>()
    var changed = true
    while (changed) {
        changed = false
        for (f in passing) if (f !in done && callsOf(f).all { n -> n in ARITH || n in CMP || n in EQ || n == f.name || done.any { it.name == n } }) {
            done.add(f); changed = true
        }
    }
    return done
}

/** Why a function is outside the identity schedule, or null when it is in it. */
fun reason(f: Fn, funcs: Map<String, Fn>): String? {
    if (f.ops.none { it is Ret }) return "no return"
    fun ok(n: String) = n in funcs || n in ARITH || n in CMP || n in EQ
    for (op in f.ops) when (op) {
        is Call -> if (!ok(op.callee)) return "calls ${op.callee}, not in this module"
        is When -> for (l in op.raw) CALL.find(l)?.let { m -> if (!ok(m.groupValues[2])) return "calls ${m.groupValues[2]}, not in this module" }
        is While -> for (l in op.raw) CALL.find(l)?.let { m -> if (!ok(m.groupValues[2])) return "calls ${m.groupValues[2]}, not in this module" }
        is Lambda -> {
            lambdaProblem(op)?.let { return it }
            for (l in op.raw) CALL.find(l)?.let { m -> if (!ok(m.groupValues[2])) return "calls ${m.groupValues[2]}, not in this module" }
        }
        else -> Unit
    }
    return null
}
