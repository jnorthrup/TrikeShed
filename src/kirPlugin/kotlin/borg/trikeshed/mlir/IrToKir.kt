package borg.trikeshed.mlir

import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.compiler.plugin.AbstractCliOption
import org.jetbrains.kotlin.compiler.plugin.CliOption
import org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.CompilerConfigurationKey
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.classifierOrNull
import org.jetbrains.kotlin.ir.types.defaultType
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid
import java.io.File
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/** An IR node the importer has no kir op for: the function holding it is not written, and the node's class is counted. */
class Unimported(val reason: String) : Exception(reason, null, false, false)

/**
 * An IrModuleFragment as kir text (mlir-nix include/NixDialect/Kir.td), op for op.  The compiler plugin runs it after Fir2Ir
 * and before any lowering, so the IR is the frontend's own.  A value is an SSA name: a parameter, a `val`, or an expression's
 * result; a `var` lives in a cell, which son promotion turns back into SSA when it does not escape.
 */
@OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)
class IrToKir {
    val unimported = LinkedHashMap<String, Int>()
    var imported = 0
    val text = StringBuilder()
    var next = 0
    val named = HashMap<IrValueDeclaration, String>()
    val cells = HashSet<IrVariable>()
    /** The vars a local class captures: shared with it as their cell (K2's kotlin.jvm.internal.Ref), a field of the class. */
    val cellCaps = HashSet<IrVariable>()
    val typeOf = HashMap<String, String>()
    val targets = ArrayList<IrFunction>()
    val lambdas = HashSet<IrFunction>(); val labels = HashMap<IrFunction, String>() // of those, the lambdas, and the labels of the ones returned out of
    /** The enclosing `this` of each function being imported, innermost last; a lambda inherits its parent's. */
    val thisOf = ArrayList<String?>()
    /** The JVM name prefix of each enclosing function or lambda, innermost last: a local class is named under it. */
    val prefixes = ArrayList<String?>()
    val localCount = HashMap<String, Int>()
    val localName = HashMap<IrClass, String>()
    /** Each local class's kir name to its JVM name (dotted). */
    val rename = HashMap<String, String>()
    /** A local class's captures: the value, its field name, its kir type. */
    val localCaptures = HashMap<IrClass, List<Triple<IrValueDeclaration, String, String>>>()
    /** A captured value, while its class's members are imported: the field it is read from. */
    val captureField = HashMap<IrValueDeclaration, String>()
    val moduleFiles = HashSet<org.jetbrains.kotlin.ir.declarations.IrFile>()
    var enumArgs: Pair<String, String>? = null
    /** A local class's captures that keep a field. */
    val fieldCaps = HashMap<IrClass, Set<IrValueDeclaration>>()
    /** A local function lifted as K2 lifts it: a private static `outer$name` of the enclosing class (or facade), its captures first. */
    val lifted = HashMap<IrFunction, Pair<String, List<Triple<IrValueDeclaration, String, String>>>>()
    /** Where the local functions of the function being imported are written: after it, into the same class. */
    val liftStack = ArrayList<StringBuilder>()
    /** An inline function's lambda parameters, while its class is regenerated at a call site: the lambda each is bound to. */
    val inlined = HashMap<IrValueDeclaration, IrFunctionExpression>()
    /** The facade whose property initializers are being imported: their call sites are K2's `special`. */
    var staticSite: String? = null
    val siteCount = HashMap<String, Int>()

    fun module(m: IrModuleFragment): String {
        moduleFiles.addAll(m.files)
        val once = HashSet<String>()
        for (file in m.files) for (d in file.declarations) for (name in when (d) {
            is IrSimpleFunction -> if (d.isExpect) emptyList() else listOf(signed(d))
            is IrProperty -> if (d.isExpect) emptyList() else listOfNotNull(d.getter?.let(::signed), d.setter?.let(::signed), d.backingField?.fqNameWhenAvailable?.asString())
            else -> emptyList()
        }) if (!once.add(name)) twice.add(name)
        for (file in m.files) {
            for (d in file.declarations) declaration(d)
            statics(file)
        }
        // each local class by the JVM name K2 gives it, everywhere it is named (a longer name before a name it extends)
        var t = text.toString()
        for ((old, new) in rename.entries.sortedByDescending { it.key.length }) t = t.replace(old, new)
        return t
    }

    /** A file-level declaration: a function, or a class whose members are declarations in turn. */
    fun declaration(d: IrDeclaration) {
        when (d) {
            is IrSimpleFunction -> function(d)
            is IrClass -> klass(d)
            is IrProperty -> property(d)
            // A type alias is erased: there is no declaration to import.
            is IrTypeAlias -> Unit
            else -> count(kind(d))
        }
    }

    /** A class's members: its functions and constructors, its properties' accessors, its nested classes. */
    /** A class: a kir.class over its supertypes, whose region holds its fields, functions, accessors and nested classes. */
    fun klass(c: IrClass, into: StringBuilder = text) {
        val out = StringBuilder()
        val name = c.fqNameWhenAvailable?.asString() ?: c.name.asString()
        out.append("  kir.class @").append(quote(name)).append(' ')
            .append(c.superTypes.joinToString(", ", "[", "]") { quote(it.render()) }).append(" {\n")
        // a local class's captures: final fields its constructor sets
        // (a capture the constructor alone reads has no field: it is the constructor's parameter)
        for ((d, fname, t) in localCaptures[c].orEmpty()) if (d in fieldCaps[c].orEmpty()) out.append("    kir.field ").append(quote(fname)).append(" : ").append(t).append(" {capture, final}\n")
        // an inner class: its outer `this` in a final this$0 field its constructor sets, read wherever the outer `this` is
        val outerThis = if (c.isInner) (c.parent as? IrClass)?.thisReceiver else null
        val outerPrev = outerThis?.let { captureField[it] }
        if (outerThis != null) { out.append("    kir.field ").append(quote("this\$0")).append(" : ").append(type(outerThis.type)).append(" {capture, final}\n")
            captureField[outerThis] = "$name.this\$0" }
        try {
        if (c.kind == ClassKind.ENUM_CLASS) enumStatics(c, out)
        for (d in c.declarations) when (d) {
            is IrEnumEntry -> Unit
            is IrSimpleFunction -> function(d, out)
            is IrConstructor -> function(d, out)
            is IrProperty -> property(d, out, inClass = true)
            is IrClass -> klass(d, out)
            is IrTypeAlias -> Unit
            is IrField -> field(d, out)
            // an init block runs inside each primary-delegating constructor (instanceInit); a static one has no kir op yet
            is IrAnonymousInitializer -> if (d.isStatic) count(kind(d))
            else -> count(kind(d))
        }
        } finally { if (outerThis != null) { if (outerPrev == null) captureField.remove(outerThis) else captureField[outerThis] = outerPrev } }
        out.append("  }")
        // the class kind, and the one supertype that is a class (the rest are interfaces)
        val sup = c.superTypes.firstOrNull { (it.classOrNull?.owner?.kind ?: ClassKind.INTERFACE) != ClassKind.INTERFACE }
        out.append(" {kind = ").append(quote(c.kind.name))
        if (sup != null) out.append(", superclass = ").append(quote(sup.classOrNull!!.owner.fqNameWhenAvailable?.asString() ?: sup.render()))
        boundsOf(c.typeParameters)?.let { out.append(", ").append(it) }
        if (c.isCompanion) out.append(", companion")
        if (c.isValue) out.append(", value")
        if (c.modality == org.jetbrains.kotlin.descriptors.Modality.OPEN) out.append(", open")
        if (c.modality == org.jetbrains.kotlin.descriptors.Modality.ABSTRACT || c.modality == org.jetbrains.kotlin.descriptors.Modality.SEALED) out.append(", abstract")
        // a local class of an inline function is regenerated at each call site: K2 makes it public
        val inInline = generateSequence(c.parent) { (it as? org.jetbrains.kotlin.ir.declarations.IrDeclaration)?.parent }.any { (it as? IrSimpleFunction)?.isInline == true }
        if (c.visibility != org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC && !inInline) out.append(", access = ").append(quote(c.visibility.name))
        out.append("}\n")
        into.append(out)
    }

    /** A function's visibility when not public, whether the compiler wrote it as a property's accessor, and the declared
     *  (not fake) functions it overrides. */
    fun memberAttrs(f: IrFunction): List<String> {
        val out = ArrayList<String>()
        if (f.visibility != org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC) out.add("access = " + quote(f.visibility.name))
        if (f.origin == org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR) out.add("default_accessor")
        if (f is IrSimpleFunction && f.modality == org.jetbrains.kotlin.descriptors.Modality.OPEN) out.add("open")
        // an annotated property: K2 writes an empty synthetic get<X>$annotations holding its class-file annotations
        // (each "B fq" or "R fq" by retention; source-only ones leave the method and no entry). One with arguments is left out whole.
        (f as? IrSimpleFunction)?.correspondingPropertySymbol?.owner?.takeIf { it.getter == f && it.annotations.isNotEmpty() }?.let { p ->
            val ents = p.annotations.mapNotNull { a -> val ac = a.symbol.owner.parentAsClass
                val ret = ac.annotations.firstOrNull { it.type.classFqName?.asString() == "kotlin.annotation.Retention" }
                    ?.let { (it.arguments.firstOrNull() as? org.jetbrains.kotlin.ir.expressions.IrGetEnumValue)?.symbol?.owner?.name?.asString() } ?: "RUNTIME"
                if (ret == "SOURCE") null else if (a.arguments.any { it != null }) "?" else (if (ret == "BINARY") "B " else "R ") + ac.fqNameWhenAvailable!!.asString() }
            if ("?" !in ents) out.add("prop_annotations = [" + ents.joinToString(", ") { quote(it) } + "]") }
        // an inline function: K2 copies its body into each call site (and regenerates the classes it builds there)
        if (f is IrSimpleFunction && f.isInline) out.add("inline_fun")
        // @JvmName on the function (or, for an accessor, @get:/@set:JvmName): the JVM name it is given instead
        val jvmn = org.jetbrains.kotlin.name.FqName("kotlin.jvm.JvmName")
        f.annotations.firstOrNull { it.type.classFqName == jvmn }?.let { a -> ((a.arguments.firstOrNull() as? org.jetbrains.kotlin.ir.expressions.IrConst)?.value as? String)?.let { out.add("jvm_name = " + quote(it)) } }
        // @JvmOverloads: the indices of its defaulted parameters, from which K2 writes one overload per trailing omission
        val ovl = org.jetbrains.kotlin.name.FqName("kotlin.jvm.JvmOverloads")
        if (f.annotations.any { it.type.classFqName == ovl } && f.parameters.all { it.kind == IrParameterKind.Regular })
            f.parameters.withIndex().filter { it.value.defaultValue != null }.map { it.index }.takeIf { it.isNotEmpty() }
                ?.let { out.add(it.joinToString(", ", "jvm_overloads = [", "]")) }
        val pub = org.jetbrains.kotlin.name.FqName("kotlin.PublishedApi")
        if (f.visibility == org.jetbrains.kotlin.descriptors.DescriptorVisibilities.INTERNAL && (f.annotations.any { it.type.classFqName == pub } ||
                (f as? IrSimpleFunction)?.correspondingPropertySymbol?.owner?.annotations?.any { it.type.classFqName == pub } == true)) out.add("published_api")
        if (f is IrSimpleFunction) {
            val seen = LinkedHashSet<String>()
            fun walk(g: IrSimpleFunction) { for (o in g.overriddenSymbols) { val og = o.owner; if (og.isFakeOverride) walk(og) else if (seen.add(callee(og))) walk(og) } }
            walk(f)
            if (seen.isNotEmpty()) out.add(seen.joinToString(", ", "overrides = [", "]") { quote(it) })
        }
        return out
    }

    /** The `bounds` attribute of type parameters: each one bounded by more than Any?, by its erased bound (a bound that is itself a
     *  type parameter followed to its own); null when none is. */
    fun boundsOf(tps: List<IrTypeParameter>): String? {
        fun erased(tp: IrTypeParameter, seen: Set<IrTypeParameter>): String? {
            val b = tp.superTypes.firstOrNull() ?: return null
            val c = b.classOrNull?.owner
            if (c != null) return c.fqNameWhenAvailable?.asString()?.takeIf { it != "kotlin.Any" }
            val p = (b.classifierOrNull?.owner as? IrTypeParameter) ?: return null
            return if (p in seen) null else erased(p, seen + tp)
        }
        val bs = tps.mapNotNull { tp -> erased(tp, emptySet())?.let { quote(tp.defaultType.render() + ": " + it) } }
        return if (bs.isEmpty()) null else bs.joinToString(", ", "bounds = [", "]")
    }

    /** The `reified` attribute: an inline function's reified type parameters (K2 marks each use of one for its inliner). */
    fun reifiedOf(tps: List<IrTypeParameter>): String? =
        tps.filter { it.isReified }.takeIf { it.isNotEmpty() }?.joinToString(", ", "reified = [", "]") { quote(it.defaultType.render()) }

    /** A field declaration: the storage slot its reads and writes name. */
    fun field(f: IrField, into: StringBuilder) {
        into.append("    kir.field ").append(quote(f.name.asString())).append(" : ").append(type(f.type))
        if (f.isStatic) into.append(" static")
        val attrs = listOfNotNull(carrier(f.type)?.let { "carrier = " + type(it) }, if (f.isFinal) "final" else null)
        if (attrs.isNotEmpty()) into.append(attrs.joinToString(", ", " {", "}"))
        into.append('\n')
    }

    /** The type a non-null value class is stored as on the JVM: its underlying type, value classes unwrapped; null for any other type. */
    fun carrier(t: IrType): IrType? {
        if (t.isMarkedNullable()) return null
        var u: IrType? = null
        var c = t.classOrNull?.owner
        while (c != null && c.isValue) {
            val r = c.valueClassRepresentation as? org.jetbrains.kotlin.descriptors.InlineClassRepresentation<*> ?: return null
            u = r.underlyingType as IrType
            if (u.isMarkedNullable()) break
            c = u.classOrNull?.owner
        }
        return u
    }

    fun property(p: IrProperty, into: StringBuilder = text, inClass: Boolean = false) {
        // a const property has no accessor on the JVM: its reads are its value, folded in already
        val getter = if (p.isConst) null else p.getter
        val setter = p.setter
        // `val x by ::y` on this: no delegate field, the getter reads y (as the JVM backend lowers it)
        if (inClass && getter != null && setter == null && delegatedToThis(p, getter, into)) return
        // a member property's storage: kir.field lives in its class (a top-level one has no class to declare it in)
        p.backingField?.let { if (inClass) field(it, into) }
        if (getter == null && setter == null) { if (p.backingField == null && !p.isConst) count(kind(p)) } else {
            if (getter != null) function(getter, into)
            if (setter != null) function(setter, into)
        }
    }

    /** A property delegated to a property reference bound to its own `this`: its getter as a call of the target's getter. */
    /** The target getter of `val x by ::y` bound to its own class's `this`, when the property is one (no delegate field is kept). */
    fun thisDelegate(p: IrProperty): IrSimpleFunction? {
        if (!p.isDelegated || p.setter != null) return null
        val getter = p.getter ?: return null
        val ref = p.backingField?.initializer?.expression as? IrRichPropertyReference ?: return null
        val bound = ref.boundValues.singleOrNull() as? IrGetValue ?: return null
        val cls = getter.parentClassOrNull ?: return null
        // bound to the class's own `this`, or to a value it captures (a local class's enclosing receiver or val)
        val owner = bound.symbol.owner
        if (owner != cls.thisReceiver) {
            if (owner is IrVariable && owner.isVar) return null
            // declared outside the class (so the class captures it), not a constructor's parameter or a member's local
            var q: Any? = owner.parent
            while (q is org.jetbrains.kotlin.ir.declarations.IrDeclaration) { if (q == cls) return null; q = q.parent }
        }
        val target = (ref.reflectionTargetSymbol?.owner as? IrProperty)?.getter ?: return null
        return target.takeIf { it.parameters.size == 1 }
    }

    fun delegatedToThis(p: IrProperty, getter: IrSimpleFunction, into: StringBuilder): Boolean {
        val target = thisDelegate(p) ?: return false
        // a local class is imported inside its enclosing function's body: that function's names are kept
        val saved = arrayOf<Any>(next, HashMap(named), HashSet(cells), HashMap(typeOf), targets.size, thisOf.size)
        try { delegatedGetter(p, getter, target, into) } finally { restore(saved) }
        return true
    }

    fun delegatedGetter(p: IrProperty, getter: IrSimpleFunction, target: IrSimpleFunction, into: StringBuilder) {
        next = 0; named.clear(); cells.clear(); typeOf.clear()
        into.append("  kir.func @").append(quote(callee(getter))).append(' ').append(signature(getter))
        val attrs = memberAttrs(getter) + "this_delegate"; if (attrs.isNotEmpty()) into.append(" attributes {").append(attrs.joinToString(", ")).append('}')
        into.append(" {\n")
        entry(getter, into, "  ")
        val self = named.getValue(getter.parameters.first())
        val ref = p.backingField!!.initializer!!.expression as IrRichPropertyReference
        val bound = ref.boundValues.single() as IrGetValue
        // a captured value is read off the class's `this` (its capture field)
        val recv = if (bound.symbol.owner == getter.parentClassOrNull?.thisReceiver) self else { thisOf.add(self); try { operand(bound, into, "    ") } finally { thisOf.removeAt(thisOf.lastIndex) } }
        val r = fresh(type(getter.returnType))
        emitCall(callee(target), listOf(recv), r, into, "    ")
        into.append("    kir.return ").append(r).append(" : ").append(typeOf[r]).append('\n')
        into.append("  }\n")
        imported++
    }

    /** An enum class's statics, as K2 lowers them: each entry a public static final field, `$VALUES` and `$ENTRIES`; the
     *  static initializer that builds each entry (its name and ordinal ahead of its arguments) then both arrays; and `$values()`. */
    fun enumStatics(c: IrClass, out: StringBuilder) {
        val cn = c.fqNameWhenAvailable!!.asString(); val ct = "!kir.type<${quote(cn)}>"
        val at = "!kir.type<${quote("kotlin.Array<$cn>")}>"; val et = "!kir.type<${quote("kotlin.enums.EnumEntries<$cn>")}>"
        val entries = c.declarations.filterIsInstance<IrEnumEntry>()
        if (entries.any { it.correspondingClass != null }) { count("an enum entry with a body"); return }
        for (e in entries) out.append("    kir.field ").append(quote(e.name.asString())).append(" : ").append(ct).append(" static {enum_entry, final}\n")
        out.append("    kir.field \"\$VALUES\" : ").append(at).append(" static {final}\n")
        out.append("    kir.field \"\$ENTRIES\" : ").append(et).append(" static {final}\n")
        synthetic(out) { b ->
            b.append("    kir.func @").append(quote("$cn.<clinit>()")).append(" () -> ").append(UNIT).append(" attributes {static_init, static_member} {\n")
            for ((i, e) in entries.withIndex()) {
                val call = e.initializerExpression?.expression as? IrEnumConstructorCall ?: throw Unimported("an enum entry without its constructor call")
                val n = fresh("!kir.type<\"kotlin.String\">"); b.append("      ").append(n).append(" = kir.const ").append(quote(e.name.asString())).append(" -> ").append(typeOf[n]).append('\n')
                val o = fresh("!kir.type<\"kotlin.Int\">"); b.append("      ").append(o).append(" = kir.const ").append(i).append(" : i32 -> ").append(typeOf[o]).append('\n')
                if (call.arguments.any { it == null }) throw Unimported("an enum entry omitting an argument")
                val args = operands(call, b, "      ")
                val v = fresh(ct); emitCall(callee(call.symbol.owner), listOf(n, o) + args, v, b, "      ")
                b.append("      kir.set_static ").append(quote("$cn.${e.name.asString()}")).append(' ').append(v).append(" : ").append(ct).append('\n')
            }
            val vs = fresh(at); emitCall("$cn.\$values()", emptyList(), vs, b, "      ")
            b.append("      kir.set_static ").append(quote("$cn.\$VALUES")).append(' ').append(vs).append(" : ").append(at).append('\n')
            val en = fresh(et); emitCall("kotlin.enums.enumEntries(kotlin.Array<E of kotlin.enums.enumEntries>)", listOf(vs), en, b, "      ")
            b.append("      kir.set_static ").append(quote("$cn.\$ENTRIES")).append(' ').append(en).append(" : ").append(et).append('\n')
            val u = fresh(UNIT); b.append("      ").append(u).append(" = kir.const unit -> ").append(UNIT).append("\n      kir.return ").append(u).append(" : ").append(UNIT).append("\n    }\n")
        }
        synthetic(out) { b ->
            b.append("    kir.func @").append(quote("$cn.\$values()")).append(" () -> ").append(at).append(" attributes {access = \"private\", static_member} {\n")
            val xs = entries.map { e -> fresh(ct).also { b.append("      ").append(it).append(" = kir.get_static ").append(quote("$cn.${e.name.asString()}")).append(" : ").append(ct).append('\n') } }
            val r = fresh(at); b.append("      ").append(r).append(" = kir.vararg ").append(xs.joinToString(", ")).append(" : ").append(xs.joinToString(", ") { ct }).append(" -> ").append(at).append('\n')
            b.append("      kir.return ").append(r).append(" : ").append(at).append("\n    }\n")
        }
    }

    /** A function kir writes itself (not from a body the IR has): in names of its own, dropped whole when a part is unimported. */
    fun synthetic(into: StringBuilder, body: (StringBuilder) -> Unit) {
        val saved = arrayOf<Any>(next, HashMap(named), HashSet(cells), HashMap(typeOf), targets.size, thisOf.size)
        next = 0; named.clear(); cells.clear(); typeOf.clear()
        val b = StringBuilder()
        try { body(b); into.append(b); imported++ } catch (u: Unimported) { count(u.reason) } finally { restore(saved) }
    }

    /** An enum's values() and entries getter, whose bodies the IR leaves synthetic: a copy of `$VALUES`, and `$ENTRIES`. */
    fun enumSynthetic(f: IrFunction, body: org.jetbrains.kotlin.ir.expressions.IrSyntheticBody, into: StringBuilder) {
        val c = f.parentClassOrNull ?: throw Unimported("a synthetic body outside a class"); val cn = c.fqNameWhenAvailable!!.asString()
        synthetic(into) { b ->
            b.append("  kir.func @").append(quote(callee(f))).append(' ').append(signature(f)).append(" attributes {static_member} {\n")
            val rt = type(f.returnType)
            when (body.kind) {
                org.jetbrains.kotlin.ir.expressions.IrSyntheticBodyKind.ENUM_VALUES -> {
                    val at = "!kir.type<${quote("kotlin.Array<$cn>")}>"
                    val v = fresh(at); b.append("    ").append(v).append(" = kir.get_static ").append(quote("$cn.\$VALUES")).append(" : ").append(at).append('\n')
                    val cl = fresh("!kir.type<\"kotlin.Any\">"); emitCall("kotlin.Array.clone()", listOf(v), cl, b, "    ")
                    val r = fresh(rt); b.append("    ").append(r).append(" = kir.type_op \"CAST\" ").append(cl).append(" : ").append(typeOf[cl]).append(" to ").append(quote(f.returnType.render())).append(" -> ").append(rt).append('\n')
                    b.append("    kir.return ").append(r).append(" : ").append(rt).append('\n') }
                org.jetbrains.kotlin.ir.expressions.IrSyntheticBodyKind.ENUM_ENTRIES -> {
                    val r = fresh(rt); b.append("    ").append(r).append(" = kir.get_static ").append(quote("$cn.\$ENTRIES")).append(" : ").append(rt).append('\n')
                    b.append("    kir.return ").append(r).append(" : ").append(rt).append('\n') }
                // valueOf(name): Kotlin's enumValueOf<T>(name), which the backend lowers to java.lang.Enum.valueOf(T.class, name)
                org.jetbrains.kotlin.ir.expressions.IrSyntheticBodyKind.ENUM_VALUEOF -> {
                    val p0 = f.parameters.single(); val n = fresh(type(p0.type)); named[p0] = n
                    b.insert(b.indexOf("{\n") + 2, "  ^bb0($n: ${typeOf[n]}):\n")
                    val r = fresh(rt); emitCall("kotlin.enumValueOf(kotlin.String)", listOf(n), r, b, "    ")
                    b.append("    kir.return ").append(r).append(" : ").append(rt).append('\n') }
                else -> throw Unimported("an enum ${body.kind}")
            }
            b.append("  }\n")
        }
    }

    /** An enum class's constructor: the entry's name and ordinal after its `this`, as K2 passes them to java.lang.Enum. */
    fun enumCtor(f: IrFunction): Boolean = f is IrConstructor && f.constructedClass.kind == ClassKind.ENUM_CLASS

    /** A fake override of a kotlin.Enum member (an enum's name or ordinal): kotlin.Enum's own declaration, which the JVM backend lowers. */
    fun enumMember(f: IrSimpleFunction): IrSimpleFunction {
        if (!f.isFakeOverride) return f
        var o: IrSimpleFunction = f
        while (o.isFakeOverride) o = o.overriddenSymbols.firstOrNull()?.owner ?: return f
        return if (o.parentClassOrNull?.fqNameWhenAvailable?.asString() == "kotlin.Enum") o else f
    }

    fun count(reason: String) { unimported.merge(reason, 1, Int::plus) }

    fun kind(e: Any): String = e.javaClass.simpleName.removeSuffix("Impl")

    fun function(f: IrFunction, into: StringBuilder = text) {
        prefixes.add(prefixOf(f))
        try { function0(f, into); if (f.body != null && stubbable(f)) { defaultStub(f, into); noArgCtor(f, into) } } finally { prefixes.removeAt(prefixes.lastIndex) }
    }

    /** A function declaring default values, whose K2 `$default` form kir writes: no value class in its signature (whose names K2 mangles),
     *  not an interface member, at most 32 parameters (one mask). */
    fun stubbable(f: IrFunction): Boolean {
        val regular = f.parameters.filter { it.kind == IrParameterKind.Regular }
        if (regular.none { it.defaultValue != null } || regular.size > 32) return false
        if ((f.parent as? IrClass)?.let { it.kind == ClassKind.INTERFACE || it.isValue } == true) return false
        // a value class parameter mangles a function's name (its `$default` too: the backend hashes the function's own
        // parameters), not a constructor's; a value class result is not stubbed yet
        return f is IrConstructor || carrier(f.returnType) == null
    }

    /** The `$default` form's callee: a function's static `f$default(receivers, params, mask, marker)`, a constructor's synthetic
     *  `<init>(params, mask, DefaultConstructorMarker)`. */
    fun stubCallee(f: IrFunction): String {
        val tail = if (f is IrConstructor) ",kotlin.Int,kotlin.jvm.internal.DefaultConstructorMarker?)" else ",kotlin.Int,kotlin.Any?)"
        val ps = if (f is IrConstructor) f.parameters else f.parameters
        return (f.fqNameWhenAvailable?.asString() ?: f.name.asString()) + (if (f is IrConstructor) "" else "\$default") + ps.joinToString(",", "(", tail) { it.type.render() }
    }

    /** The function that declares the defaults a call omits: the callee, or the declaration it overrides that has them. */
    fun defaultHost(f: IrFunction): IrFunction? {
        if (f.parameters.any { it.defaultValue != null }) return f
        for (o in (f as? IrSimpleFunction)?.overriddenSymbols.orEmpty()) defaultHost(o.owner)?.let { return it }
        return null
    }

    /** A function's `$default` form: each regular parameter whose mask bit is set takes its default (later defaults see the values
     *  before them), then the function is called with them; a constructor's delegates to the constructor. */
    fun defaultStub(f: IrFunction, into: StringBuilder) {
        val saved = arrayOf<Any>(next, HashMap(named), HashSet(cells), HashMap(typeOf), targets.size, thisOf.size)
        next = 0; named.clear(); cells.clear(); typeOf.clear()
        val out = StringBuilder()
        try {
            val ctor = f is IrConstructor
            val self = if (ctor) (f as IrConstructor).constructedClass.thisReceiver!! else null
            val ins = listOfNotNull(self) + f.parameters
            val maskT = "!kir.type<\"kotlin.Int\">"; val markT = if (ctor) "!kir.type<\"kotlin.jvm.internal.DefaultConstructorMarker?\">" else "!kir.type<\"kotlin.Any?\">"
            out.append("  kir.func @").append(quote(stubCallee(f))).append(" (").append((ins.map { type(it.type) } + maskT + markT).joinToString(", "))
                .append(") -> ").append(if (ctor) UNIT else type(f.returnType))
            val facade = (f.parent as? org.jetbrains.kotlin.ir.declarations.IrFile)?.let(::facadeOf)
            out.append(" attributes {").append(listOfNotNull("default_stub", facade?.let { "facade = " + quote(it) }, if (ctor) null else "static_stub").joinToString(", ")).append("} {\n")
            val names = ins.map { p -> fresh(type(p.type)).also { named[p] = it } }
            val mask = fresh("!kir.type<\"kotlin.Int\">"); val mark = fresh(markT.removePrefix("!kir.type<\"").removeSuffix("\">").let { "!kir.type<\"$it\">" })
            typeOf[mark] = markT
            out.append("  ^bb0(").append((names + mask + mark).joinToString(", ") { "$it: ${typeOf[it]}" }).append("):\n")
            targets.add(f); thisOf.add(self?.let { named[it] } ?: receiverOf(f))
            val ind = "    "; val boolT = "!kir.type<\"kotlin.Boolean\">"
            for ((i, p) in f.parameters.filter { it.kind == IrParameterKind.Regular }.withIndex()) {
                val dv = p.defaultValue ?: continue
                val bit = fresh(maskT); out.append(ind).append(bit).append(" = kir.const ").append(1 shl i).append(" : i32 -> ").append(maskT).append('\n')
                val and = fresh(maskT); out.append(ind).append(and).append(" = kir.call \"kotlin.Int.and(kotlin.Int)\"(").append(mask).append(", ").append(bit).append(") : (").append(maskT).append(", ").append(maskT).append(") -> ").append(maskT).append('\n')
                val v = fresh(type(p.type))
                out.append(ind).append(v).append(" = kir.when : ").append(typeOf[v]).append(" {\n")
                out.append(ind).append("  kir.branch cond {\n")
                val z = fresh(maskT); out.append(ind).append("    ").append(z).append(" = kir.const 0 : i32 -> ").append(maskT).append('\n')
                val eq = fresh(boolT); out.append(ind).append("    ").append(eq).append(" = kir.call \"kotlin.internal.ir.EQEQ(kotlin.Any?,kotlin.Any?)\"(").append(and).append(", ").append(z).append(") : (").append(maskT).append(", ").append(maskT).append(") -> ").append(boolT).append(" {origin = \"EQEQ\"}\n")
                out.append(ind).append("    kir.yield ").append(eq).append(" : ").append(boolT).append('\n')
                out.append(ind).append("  } then {\n")
                out.append(ind).append("    kir.yield ").append(named.getValue(p)).append(" : ").append(typeOf.getValue(named.getValue(p))).append('\n')
                out.append(ind).append("  }\n")
                out.append(ind).append("  kir.branch cond {\n")
                val t = fresh(boolT); out.append(ind).append("    ").append(t).append(" = kir.const true -> ").append(boolT).append('\n')
                out.append(ind).append("    kir.yield ").append(t).append(" : ").append(boolT).append('\n')
                out.append(ind).append("  } then {\n")
                val dval = operand(dv.expression, out, "$ind    ")
                out.append(ind).append("    kir.yield ").append(dval).append(" : ").append(typeOf.getValue(dval)).append('\n')
                out.append(ind).append("  }\n")
                out.append(ind).append("}\n")
                named[p] = v
            }
            val r = fresh(if (ctor) UNIT else type(f.returnType))
            emitCall(callee(f), ins.map { named.getValue(it) }, r, out, ind)
            if (ctor) { val u = fresh(UNIT); out.append(ind).append(u).append(" = kir.const unit -> ").append(UNIT).append('\n'); out.append(ind).append("kir.return ").append(u).append(" : ").append(UNIT).append('\n') }
            else out.append(ind).append("kir.return ").append(r).append(" : ").append(typeOf[r]).append('\n')
            out.append("  }\n")
        } catch (u: Unimported) { count("a \$default form: " + u.reason); restore(saved); return }
        into.append(out); imported++
        restore(saved)
    }

    /** A call that omits arguments of a module function with a `$default` form: the form's callee and its arguments (each omitted
     *  one a zero placeholder, then the mask and a null marker); null when the call omits none or the form is not written. */
    /** An omitted argument's placeholder: its type's zero (a value class: its carrier's, which K2 passes) or null. */
    fun zero(pt: IrType, out: StringBuilder, ind: String): String {
        val t = type(pt); val z = fresh(t)
        val payload = when ((carrier(pt) ?: pt).render()) { "kotlin.Int", "kotlin.Char" -> "0 : i32"; "kotlin.Short" -> "0 : i16"; "kotlin.Byte" -> "0 : i8"; "kotlin.Long" -> "0 : i64"
            "kotlin.Boolean" -> "false"; "kotlin.Float" -> "0x00000000 : f32"; "kotlin.Double" -> "0x0000000000000000 : f64"; else -> "unit" }
        out.append(ind).append(z).append(" = kir.const ").append(payload).append(" -> ").append(t).append('\n'); return z
    }

    /** The JVM's no-argument constructor K2 adds to a class whose primary constructor defaults every parameter: the `$default`
     *  constructor with every mask bit set. */
    fun noArgCtor(f: IrFunction, into: StringBuilder) {
        val k = f as? IrConstructor ?: return
        val c = k.constructedClass
        val regular = k.parameters.filter { it.kind == IrParameterKind.Regular }
        if (!k.isPrimary || c.kind != ClassKind.CLASS || c.isInner || c.isValue || c.visibility == org.jetbrains.kotlin.descriptors.DescriptorVisibilities.LOCAL ||
            k.visibility == org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PRIVATE || regular.isEmpty() || regular.size != k.parameters.size ||
            regular.any { it.defaultValue == null } || c.constructors.any { it.parameters.isEmpty() }) return
        val saved = arrayOf<Any>(next, HashMap(named), HashSet(cells), HashMap(typeOf), targets.size, thisOf.size)
        next = 0; named.clear(); cells.clear(); typeOf.clear()
        val out = StringBuilder(); val ind = "    "
        val self = fresh(type(c.thisReceiver!!.type))
        val name = (k.fqNameWhenAvailable?.asString() ?: "<init>") + "()"
        out.append("  kir.func @").append(quote(name)).append(" (").append(typeOf[self]).append(") -> ").append(UNIT)
        memberAttrs(k).takeIf { it.isNotEmpty() }?.let { out.append(" attributes {").append(it.joinToString(", ")).append("}") }
        out.append(" {\n  ^bb0(").append(self).append(": ").append(typeOf[self]).append("):\n")
        val args = regular.map { zero(it.type, out, ind) }
        val m = fresh("!kir.type<\"kotlin.Int\">"); out.append(ind).append(m).append(" = kir.const ").append(if (regular.size == 32) -1 else (1 shl regular.size) - 1).append(" : i32 -> ").append(typeOf[m]).append('\n')
        val mk = fresh("!kir.type<\"kotlin.jvm.internal.DefaultConstructorMarker?\">"); out.append(ind).append(mk).append(" = kir.const unit -> ").append(typeOf[mk]).append('\n')
        val r = fresh(UNIT); emitCall(stubCallee(k), listOf(self) + args + m + mk, r, out, ind)
        val u = fresh(UNIT); out.append(ind).append(u).append(" = kir.const unit -> ").append(UNIT).append('\n')
        out.append(ind).append("kir.return ").append(u).append(" : ").append(UNIT).append("\n  }\n")
        into.append(out); imported++
        restore(saved)
    }

    fun defaulted(e: IrMemberAccessExpression<*>, out: StringBuilder, ind: String): Pair<String, List<String>>? {
        val f = e.symbol.owner as? IrFunction ?: return null
        if (e.arguments.none { it == null }) return null
        val host = defaultHost(f) ?: return null
        // in the module, the form this import writes; outside it, the library's own (K2 wrote it there)
        if (!stubbable(host) || (host.fileOrNull in moduleFiles && host.body == null)) return null
        var mask = 0
        val regular = f.parameters.withIndex().filter { it.value.kind == IrParameterKind.Regular }.map { it.index }
        val args = e.arguments.mapIndexed { i, a ->
            if (a != null) operand(a, out, ind) else {
                val bit = regular.indexOf(i); if (bit < 0) throw Unimported("an omitted receiver")
                mask = mask or (1 shl bit)
                zero(f.parameters[i].type, out, ind)
            } }
        val m = fresh("!kir.type<\"kotlin.Int\">"); out.append(ind).append(m).append(" = kir.const ").append(mask).append(" : i32 -> ").append(typeOf[m]).append('\n')
        val ctor = f is IrConstructor
        val mk = fresh(if (ctor) "!kir.type<\"kotlin.jvm.internal.DefaultConstructorMarker?\">" else "!kir.type<\"kotlin.Any?\">")
        out.append(ind).append(mk).append(" = kir.const unit -> ").append(typeOf[mk]).append('\n')
        return stubCallee(host) to (args + m + mk)
    }

    fun function0(f: IrFunction, into: StringBuilder = text) {
        // an abstract or interface member: its signature, an empty body; a fake override or external one: nothing to import
        if (f.body == null) {
            if (f is IrSimpleFunction && f.modality == org.jetbrains.kotlin.descriptors.Modality.ABSTRACT && !f.isFakeOverride) {
                val attrs = listOf("abstract") + listOfNotNull(if (f.isSuspend) "suspend" else null, boundsOf(f.typeParameters)) + memberAttrs(f)
                into.append("  kir.func @").append(quote(callee(f))).append(' ').append(signature(f))
                    .append(" attributes {").append(attrs.joinToString(", ")).append("} {\n  }\n")
            }
            return
        }
        val out = StringBuilder()
        // a local or anonymous class inside a body imports its own functions: the enclosing function's names are put back after
        val saved = arrayOf<Any>(next, HashMap(named), HashSet(cells), HashMap(typeOf), targets.size, thisOf.size)
        next = 0
        named.clear()
        cells.clear()
        typeOf.clear()
        val liftDepth = liftStack.size
        try {
            (f.body as? org.jetbrains.kotlin.ir.expressions.IrSyntheticBody)?.let { restore(saved); enumSynthetic(f, it, into); return }
            val body = f.body as? IrBlockBody ?: throw Unimported("IrFunction without a block body")
            out.append("  kir.func @").append(quote(callee(f))).append(' ').append(signature(f))
            // a top-level function: its file facade (no file in this module carries @file:JvmName, so it is always <File>Kt)
            val facade = (if (f in lifted) liftFile(f) else f.parent as? org.jetbrains.kotlin.ir.declarations.IrFile)?.let(::facadeOf)
            val attrs = listOfNotNull(if (f.isSuspend) "suspend" else null, facade?.let { "facade = " + quote(it) },
                if ((f as? IrSimpleFunction)?.isTailrec == true) "tailrec" else null, boundsOf(f.typeParameters), reifiedOf(f.typeParameters)) +
                (if (f in lifted) (if (facade == null) listOf("access = \"private\"", "static_member") else listOf("access = \"private\"")) else memberAttrs(f))
            if (attrs.isNotEmpty()) out.append(" attributes {").append(attrs.joinToString(", ")).append('}')
            out.append(" {\n")
            liftStack.add(StringBuilder())
            entry(f, out, "  ")
            targets.add(f)
            thisOf.add(receiverOf(f))
            if (!block(body.statements, out, "    ")) unitReturn(f, out)
            thisOf.removeAt(thisOf.lastIndex)
            targets.removeAt(targets.lastIndex)
            out.append("  }\n")
            out.append(liftStack.removeAt(liftStack.lastIndex))
        } catch (u: Unimported) {
            while (liftStack.size > liftDepth) liftStack.removeAt(liftStack.lastIndex)
            count(u.reason); if (System.getenv("KIRSKIP") != null) { System.err.println("kirskip " + callee(f) + ": " + u.reason); if (callee(f).contains(System.getenv("KIRSKIP"))) u.printStackTrace() }
            restore(saved)
            return
        }
        into.append(out)
        imported++
        restore(saved)
    }

    /** A file's facade class, its JVM internal name. */
    fun facadeOf(fl: org.jetbrains.kotlin.ir.declarations.IrFile): String {
        val stem = fl.fileEntry.name.substringAfterLast('/').removeSuffix(".kt")
        return fl.packageFqName.asString().replace('.', '/').let { if (it.isEmpty()) "" else "$it/" } + stem.replaceFirstChar(Char::uppercaseChar).map { if (Character.isJavaIdentifierPart(it)) it else '_' }.joinToString("") + "Kt"
    }

    /** A file's top-level property storage: a kir.static each (a static of the file's facade), and the facade's static
     *  initializer, `<facade>.<clinit>()`, which sets each from its initializer in declaration order. */
    fun statics(file: org.jetbrains.kotlin.ir.declarations.IrFile) {
        val fields = file.declarations.mapNotNull { (it as? IrProperty)?.let { p -> p.backingField?.let { f -> p to f } } }.filter { (p, _) -> !(p.isDelegated && p.backingField?.initializer?.expression is IrRichPropertyReference) }
        if (fields.isEmpty()) return
        val facade = facadeOf(file)
        for ((p, f) in fields) {
            val attrs = listOfNotNull("facade = " + quote(facade), if (f.isFinal) "final" else null, if (p.isConst) "constant" else null,
                if (f.visibility != org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC) "access = " + quote(f.visibility.name) else null)
            text.append("  kir.static ").append(quote(fieldRef(f))).append(" : ").append(type(f.type)).append(attrs.joinToString(", ", " {", "}")).append('\n')
        }
        val inits = fields.filter { it.second.initializer != null }
        if (inits.isEmpty()) return
        prefixes.add(facade)
        try { staticInit(facade, inits) } finally { prefixes.removeAt(prefixes.lastIndex) }
    }

    fun staticInit(facade: String, inits: List<Pair<IrProperty, IrField>>) {
        val saved = arrayOf<Any>(next, HashMap(named), HashSet(cells), HashMap(typeOf), targets.size, thisOf.size)
        next = 0; named.clear(); cells.clear(); typeOf.clear()
        val out = StringBuilder()
        try {
            out.append("  kir.func @").append(quote("${facade.replace('/', '.')}.<clinit>()")).append(" () -> ").append(UNIT)
                .append(" attributes {facade = ").append(quote(facade)).append(", static_init} {\n  ^bb0():\n")
            thisOf.add(null)
            staticSite = facade
            for ((pp, f) in inits) {
                prefixes.add(facade + "$" + pp.name.asString())
                val v = try { operand(f.initializer!!.expression, out, "    ") } finally { prefixes.removeAt(prefixes.lastIndex) }
                out.append("    kir.set_static ").append(quote(fieldRef(f))).append(' ').append(v).append(" : ").append(typeOf.getValue(v)).append('\n')
            }
            val u = fresh(UNIT)
            out.append("    ").append(u).append(" = kir.const unit -> ").append(UNIT).append('\n')
            out.append("    kir.return ").append(u).append(" : ").append(UNIT).append("\n  }\n")
        } catch (u: Unimported) { staticSite = null; count("a top-level initializer: " + u.reason); restore(saved); return }
        staticSite = null
        text.append(out); imported++
        restore(saved)
    }

    /** The JVM name prefix of what a function encloses: its owner (file class or class) and, but for a constructor, its name
     *  (a property's for an accessor), as K2 names local classes; a local function's is its parent's. */
    fun prefixOf(f: IrFunction): String? {
        val owner = when (val p = f.parent) { is org.jetbrains.kotlin.ir.declarations.IrFile -> facadeOf(p); is IrClass -> classInternal(p); else -> null }
            ?: return prefixes.lastOrNull()
        if (f is IrConstructor) return owner
        val n = f.name.asString()
        return owner + "$" + (if (n.startsWith("<get-") || n.startsWith("<set-")) n.substring(5).removeSuffix(">") else n)
    }

    /** A class's JVM internal name: a local class's as named, a nested one's under its outer's. */
    fun classInternal(c: IrClass): String? = localName[c] ?: when (val p = c.parent) {
        is IrClass -> classInternal(p)?.let { it + "$" + c.name.asString() }
        is org.jetbrains.kotlin.ir.declarations.IrPackageFragment -> p.packageFqName.asString().replace('.', '/').let { if (it.isEmpty()) "" else "$it/" } + c.name.asString()
        else -> null
    }

    /** A local class in a body: named by its enclosing prefix and a counter (lambdas count), its captures found, then imported. */
    fun localClass(c: IrClass) {
        val top = prefixes.lastOrNull() ?: throw Unimported("a local class outside a function")
        val internal = top + "$" + localCount.merge(top, 1, Int::plus)
        localName[c] = internal
        rename[c.fqNameWhenAvailable?.asString() ?: c.name.asString()] = internal.replace('/', '.')
        val declared = HashSet<IrValueDeclaration>(); val used = LinkedHashSet<IrValueDeclaration>()
        c.thisReceiver?.let { declared.add(it) }
        c.acceptChildrenVoid(object : org.jetbrains.kotlin.ir.visitors.IrVisitorVoid() {
            override fun visitElement(element: org.jetbrains.kotlin.ir.IrElement) { element.acceptChildrenVoid(this) }
            override fun visitClass(declaration: IrClass) { declaration.thisReceiver?.let { declared.add(it) }; super.visitClass(declaration) }
            override fun visitValueParameter(declaration: IrValueParameter) { declared.add(declaration); super.visitValueParameter(declaration) }
            override fun visitVariable(declaration: IrVariable) { declared.add(declaration); super.visitVariable(declaration) }
            override fun visitGetValue(expression: IrGetValue) { used.add(expression.symbol.owner); super.visitGetValue(expression) }
        })
        // a var lives in a cell, which the class shares (K2's kotlin.jvm.internal.Ref): it captures the cell
        val free = used.filter { it !in declared }
        free.filter { it is IrVariable && (it in cells || it in cellCaps) }.forEach { cellCaps.add(it as IrVariable) }
        val caps = free.filter { it in captureField || it in named }.map { d -> Triple(d, captureName(d), if (d in cellCaps) cellType(d) else captureType(d)) }
        localCaptures[c] = caps
        // the captures read outside the constructors (and the property initializers and init blocks they run): those keep a field
        val outside = HashSet<IrValueDeclaration>()
        for (m in c.declarations) if (m !is IrConstructor && m !is IrAnonymousInitializer) {
            val v = object : org.jetbrains.kotlin.ir.visitors.IrVisitorVoid() {
                override fun visitElement(element: org.jetbrains.kotlin.ir.IrElement) { element.acceptChildrenVoid(this) }
                // this class's field initializer runs in its constructor; a nested class's runs outside it
                override fun visitField(declaration: IrField) { if (declaration.parent != c) super.visitField(declaration) }
                override fun visitGetValue(expression: IrGetValue) { outside.add(expression.symbol.owner); super.visitGetValue(expression) } }
            if (m is IrProperty) { m.getter?.acceptVoid(v); m.setter?.acceptVoid(v) } else m.acceptVoid(v)
            // `val x by ::y` bound to a captured value: the getter reads it, so it keeps a field
            if (m is IrProperty && thisDelegate(m) != null) ((m.backingField!!.initializer!!.expression as IrRichPropertyReference).boundValues.single() as IrGetValue).let { outside.add(it.symbol.owner) }
        }
        fieldCaps[c] = caps.map { it.first }.filter { it in outside }.toHashSet()
        val prev = caps.associate { (d, _, _) -> d to captureField[d] }
        val cname = c.fqNameWhenAvailable?.asString() ?: c.name.asString()
        for ((d, fname, _) in caps) if (d in fieldCaps.getValue(c)) captureField[d] = "$cname.$fname"
        try { klass(c) } finally { for ((d, p) in prev) if (p == null) captureField.remove(d) else captureField[d] = p }
    }

    /** A call of an inline function whose body is an object expression: K2 regenerates that class at each call site as
     *  `<site>$$inlined$<fn>$N`, each lambda argument inlined where the class invokes it (no field holds it). Null when the
     *  call is not of that form: it stays a call. */
    fun inlineSite(e: IrCall, out: StringBuilder, ind: String): String? {
        val g = e.symbol.owner
        if (!g.isInline || g.typeParameters.any { it.isReified }) return null
        val blk = ((g.body as? IrBlockBody)?.statements?.singleOrNull() as? IrReturn)?.value as? IrBlock ?: return null
        val c = blk.statements.getOrNull(0) as? IrClass ?: return null
        val cc = blk.statements.getOrNull(1) as? IrConstructorCall ?: return null
        if (blk.statements.size != 2 || cc.symbol.owner.constructedClass != c || cc.arguments.any { it != null }) return null
        val caps = localCaptures[c] ?: return null
        if (e.arguments.size != g.parameters.size || caps.any { it.first !in g.parameters }) return null
        // a captured parameter given a lambda that captures nothing, and that the class only invokes
        val invoked = HashSet<IrValueDeclaration>(); val other = HashSet<IrValueDeclaration>()
        c.acceptChildrenVoid(object : org.jetbrains.kotlin.ir.visitors.IrVisitorVoid() {
            override fun visitElement(element: org.jetbrains.kotlin.ir.IrElement) { element.acceptChildrenVoid(this) }
            override fun visitCall(expression: IrCall) { val r = expression.arguments.firstOrNull() as? IrGetValue
                if (r != null && expression.symbol.owner.name.asString() == "invoke") { invoked.add(r.symbol.owner); expression.arguments.drop(1).forEach { it?.acceptVoid(this) } } else super.visitCall(expression) }
            override fun visitGetValue(expression: IrGetValue) { other.add(expression.symbol.owner) } })
        val lams = HashMap<IrValueDeclaration, IrFunctionExpression>()
        for ((i, p) in g.parameters.withIndex()) { val a = e.arguments[i] as? IrFunctionExpression ?: continue
            if (caps.any { it.first == p } && p in invoked && p !in other && closed(a)) lams[p] = a }
        if (lams.isEmpty()) return null
        // the other arguments, in order: the regenerated constructor's captures
        val vals = HashMap<IrValueDeclaration, String>()
        for ((i, p) in g.parameters.withIndex()) if (p !in lams) vals[p] = operand(e.arguments[i] ?: return null, out, ind)
        val site = staticSite?.let { it + "\$special" } ?: prefixes.lastOrNull() ?: return null
        val key = site + "\$\$inlined\$" + g.name.asString()
        val internal = key + "$" + siteCount.merge(key, 1, Int::plus)
        val orig = c.fqNameWhenAvailable?.asString() ?: c.name.asString()
        val keep = caps.filter { it.first !in lams }
        val saved = Triple(localCaptures[c], fieldCaps[c], localName[c])
        val prev = keep.associate { (d, _, _) -> d to captureField[d] }
        localCaptures[c] = keep; fieldCaps[c] = fieldCaps[c].orEmpty() - lams.keys; localName[c] = internal
        for ((d, fname, _) in keep) if (d in fieldCaps.getValue(c)) captureField[d] = "$orig.$fname"
        inlined.putAll(lams)
        val buf = StringBuilder()
        try { klass(c, buf) } finally {
            lams.keys.forEach { inlined.remove(it) }
            localCaptures[c] = saved.first!!; saved.second?.let { fieldCaps[c] = it }; saved.third?.let { localName[c] = it }
            for ((d, p) in prev) if (p == null) captureField.remove(d) else captureField[d] = p }
        val dotted = internal.replace('/', '.')
        text.append(buf.toString().replace(orig, dotted))
        val args = keep.map { vals.getValue(it.first) }
        val r = fresh(type(e.type))
        out.append(ind).append(r).append(" = kir.call ").append(quote("$dotted.<init>()")).append(args.joinToString(", ", "(", ")")).append(" : ")
            .append(args.joinToString(", ", "(", ")") { typeOf.getValue(it) }).append(" -> ").append(typeOf[r]).append('\n')
        return r
    }

    /** Whether a lambda reads only what it declares, and returns (to itself) only as its last statement. */
    fun closed(l: IrFunctionExpression): Boolean {
        val st = (l.function.body as? IrBlockBody)?.statements ?: return false
        val last = st.lastOrNull() as? IrReturn ?: return false
        val declared = HashSet<IrValueDeclaration>(); val used = HashSet<IrValueDeclaration>(); var returns = 0
        l.function.acceptVoid(object : org.jetbrains.kotlin.ir.visitors.IrVisitorVoid() {
            override fun visitElement(element: org.jetbrains.kotlin.ir.IrElement) { element.acceptChildrenVoid(this) }
            override fun visitClass(declaration: IrClass) { declaration.thisReceiver?.let { declared.add(it) }; super.visitClass(declaration) }
            override fun visitValueParameter(declaration: IrValueParameter) { declared.add(declaration); super.visitValueParameter(declaration) }
            override fun visitVariable(declaration: IrVariable) { declared.add(declaration); super.visitVariable(declaration) }
            override fun visitGetValue(expression: IrGetValue) { used.add(expression.symbol.owner); super.visitGetValue(expression) }
            override fun visitReturn(expression: IrReturn) { if (expression.returnTargetSymbol.owner == l.function) returns++; super.visitReturn(expression) } })
        return returns == 1 && last.returnTargetSymbol.owner == l.function && used.all { it in declared }
    }

    /** A lambda's body where its invoke stands: its parameters bound to the arguments (cast to their types), its result the value. */
    fun inlineLambda(l: IrFunctionExpression, e: IrCall, out: StringBuilder, ind: String): String {
        val f = l.function
        val vals = e.arguments.drop(1).map { operand(it ?: throw Unimported("an inlined lambda's missing argument"), out, ind) }
        for ((p, v) in f.parameters.zip(vals)) { val t = type(p.type)
            if (typeOf[v] == t) { named[p] = v; continue }
            val r = fresh(t)
            out.append(ind).append(r).append(" = kir.type_op \"IMPLICIT_CAST\" ").append(v).append(" : ").append(typeOf[v])
                .append(" to ").append(quote(p.type.render())).append(" -> ").append(t).append('\n')
            named[p] = r }
        val st = (f.body as IrBlockBody).statements
        if (block(st.dropLast(1), out, ind)) throw Unimported("an inlined lambda that jumps")
        return operand((st.last() as IrReturn).value, out, ind)
    }

    /** A local function: lifted to a private static `outer$name` beside its enclosing function, its free values (in order of first
     *  use, a sibling's included) as leading parameters; each call passes them first. */
    fun localFun(g: IrSimpleFunction) {
        val encl = targets.lastOrNull() as? IrFunction ?: throw Unimported("a local function outside a function")
        if (encl !in lifted && encl.parent !is IrClass && encl.parent !is org.jetbrains.kotlin.ir.declarations.IrFile) throw Unimported("a local function in a lambda")
        if (g.parameters.any { it.defaultValue != null } || g.typeParameters.isNotEmpty() || g.isInline) throw Unimported("a local function with defaults or type parameters")
        // its own reads first, in order of first use, then a sibling's captures (as K2 orders them)
        val declared = HashSet<IrValueDeclaration>(); val used = LinkedHashSet<IrValueDeclaration>(); val sib = LinkedHashSet<IrValueDeclaration>()
        g.acceptVoid(object : org.jetbrains.kotlin.ir.visitors.IrVisitorVoid() {
            override fun visitElement(element: org.jetbrains.kotlin.ir.IrElement) { element.acceptChildrenVoid(this) }
            override fun visitClass(declaration: IrClass) { declaration.thisReceiver?.let { declared.add(it) }; super.visitClass(declaration) }
            override fun visitValueParameter(declaration: IrValueParameter) { declared.add(declaration); super.visitValueParameter(declaration) }
            override fun visitVariable(declaration: IrVariable) { declared.add(declaration); super.visitVariable(declaration) }
            override fun visitGetValue(expression: IrGetValue) { used.add(expression.symbol.owner); super.visitGetValue(expression) }
            override fun visitCall(expression: IrCall) { lifted[expression.symbol.owner]?.let { sib.addAll(it.second.map { c -> c.first }) }; super.visitCall(expression) }
        })
        used.addAll(sib)
        val free = used.filter { it !in declared }
        if (free.any { it !in named }) throw Unimported("a local function capturing a value from further out")
        val name = callee(encl).substringBefore('(') + "$" + g.name.asString()
        // a captured var is passed as its cell (K2 passes the kotlin.jvm.internal.Ref it shares)
        lifted[g] = name to free.map { d -> Triple(d, d.name.asString(), if (d is IrVariable && d in cells) typeOf.getValue(named.getValue(d)) else type(d.type)) }
        val before = imported
        prefixes.add((prefixes.lastOrNull() ?: "") + "$" + g.name.asString())
        try { function0(g, liftStack.last()) } finally { prefixes.removeAt(prefixes.lastIndex) }
        if (imported == before) { lifted.remove(g); throw Unimported("a local function not imported") }
    }

    /** The file whose facade holds a lifted local function: its outermost enclosing top-level function's, or null in a class. */
    fun liftFile(g: IrFunction): org.jetbrains.kotlin.ir.declarations.IrFile? {
        var p: org.jetbrains.kotlin.ir.declarations.IrDeclarationParent = g.parent
        while (p is IrFunction) p = p.parent
        return p as? org.jetbrains.kotlin.ir.declarations.IrFile
    }

    fun hasLocalClass(f: IrFunction): Boolean { var found = false
        f.acceptChildrenVoid(object : org.jetbrains.kotlin.ir.visitors.IrVisitorVoid() {
            override fun visitElement(element: org.jetbrains.kotlin.ir.IrElement) { if (!found) element.acceptChildrenVoid(this) }
            override fun visitClass(declaration: IrClass) { found = true }
        })
        return found }

    /** A capture's kir type: a value class's `this` as its carrier (what K2 stores), any other its own. */
    fun captureType(d: IrValueDeclaration): String {
        val p = d as? IrValueParameter
        val owner = p?.let { (it.parent as? IrClass) ?: (it.parent as? IrFunction)?.parentClassOrNull }
        if (p != null && owner != null && owner.isValue && (owner.thisReceiver == p || p.kind == IrParameterKind.DispatchReceiver)) carrier(d.type)?.let { return type(it) }
        return type(d.type)
    }

    /** K2's field name for a captured value: `this$0` an outer `this`, `$this_<f>` an extension receiver, else `$<name>`. */
    fun captureName(d: IrValueDeclaration): String {
        val p = d as? IrValueParameter
        val vcls = p?.let { (it.parent as? IrClass) ?: (it.parent as? IrFunction)?.parentClassOrNull }
        // a value class's `this` is its static's first parameter: K2 names the capture after it
        if (p != null && vcls != null && vcls.isValue && (p.kind == IrParameterKind.DispatchReceiver || vcls.thisReceiver == p)) return "\$arg0"
        if (p != null && (p.kind == IrParameterKind.DispatchReceiver || (p.parent as? IrClass)?.thisReceiver == p)) return "this\$0"
        if (p != null && p.kind == IrParameterKind.ExtensionReceiver) return "\$this_" + ((p.parent as? IrFunction)?.name?.asString()?.let { if (it.startsWith("<get-") || it.startsWith("<set-")) it.substring(5).removeSuffix(">") else it } ?: "")
        return "$" + d.name.asString()
    }

    /** A value by its declaration: its SSA name (a cell read for a var), or a captured one's field on this. */
    fun readDecl(d: IrValueDeclaration, out: StringBuilder, ind: String): String {
        if (d is IrVariable && d in cellCaps) return cellGet(d, cellOf(d, out, ind), out, ind)
        val n = named[d] ?: return captured(d, out, ind)
        if (d !is IrVariable || d !in cells) return n
        return cellGet(d, n, out, ind)
    }

    /** A var's cell type. */
    fun cellType(d: IrValueDeclaration): String = "!kir.cell<${quote(d.type.render())}>"

    /** A var's cell: its own, or (in a local class that captured it) the class's field holding it. */
    fun cellOf(d: IrVariable, out: StringBuilder, ind: String): String = named[d] ?: captured(d, out, ind)

    fun cellGet(d: IrValueDeclaration, n: String, out: StringBuilder, ind: String): String {
        val r = fresh(type(d.type))
        out.append(ind).append(r).append(" = kir.cell_get ").append(n).append(" : ").append(typeOf[n]).append(" -> ").append(typeOf[r]).append('\n')
        return r
    }

    /** A captured value read inside the local class that captured it: its field on the class's `this`. */
    fun captured(d: IrValueDeclaration, out: StringBuilder, ind: String): String {
        val f = captureField[d] ?: throw Unimported("IrGetValue of an unimported ${kind(d)}")
        val self = thisValue() ?: throw Unimported("a captured value outside its class")
        val r = fresh(if (d is IrVariable && d in cellCaps) cellType(d) else type(d.type))
        out.append(ind).append(r).append(" = kir.get_field ").append(quote(f)).append(' ').append(self)
            .append(" : ").append(typeOf.getValue(self)).append(" -> ").append(typeOf[r]).append('\n')
        return r
    }

    @Suppress("UNCHECKED_CAST")
    fun restore(saved: Array<Any>) {
        next = saved[0] as Int
        named.clear(); named.putAll(saved[1] as Map<IrValueDeclaration, String>)
        cells.clear(); cells.addAll(saved[2] as Set<IrVariable>)
        typeOf.clear(); typeOf.putAll(saved[3] as Map<String, String>)
        while (targets.size > saved[4] as Int) targets.removeAt(targets.lastIndex)
        while (thisOf.size > saved[5] as Int) thisOf.removeAt(thisOf.lastIndex)
    }

    /** A body that falls through: a Unit function (a constructor included) returns the unit value; any other function does not fall through. */
    fun unitReturn(f: IrFunction, out: StringBuilder) {
        val t = if (f is IrConstructor) UNIT else {
            if (f.returnType.render() != "kotlin.Unit") throw Unimported("IrFunction body falls through")
            type(f.returnType)
        }
        val u = fresh(t)
        out.append("    ").append(u).append(" = kir.const unit -> ").append(typeOf[u]).append('\n')
        out.append("    kir.return ").append(u).append(" : ").append(typeOf[u]).append('\n')
    }

    /** The values a body binds at entry: its parameters, and before them a constructor's `this` (the instance it initializes). */
    fun inParams(f: IrFunction): List<IrValueParameter> {
        val self = if (f is IrConstructor) f.constructedClass.thisReceiver else null
        return if (self == null) f.parameters else listOf(self) + f.parameters
    }

    /** `(P0, P1) -> R` over every parameter, the dispatch receiver first.  A constructor returns Unit, not the class it builds. */
    fun signature(f: IrFunction): String = lifted[f]?.let { (_, caps) -> (caps.map { it.third } + f.parameters.map { type(it.type) }).joinToString(", ", "(", ")") + " -> " + type(f.returnType) } ?: (inParams(f).map { type(it.type) }.let { if (enumCtor(f)) listOf(it[0], "!kir.type<\"kotlin.String\">", "!kir.type<\"kotlin.Int\">") + it.drop(1) else it } + ctorCaptures(f).map { it.third }).joinToString(", ", "(", ")") + " -> " + (if (f is IrConstructor) UNIT else type(f.returnType))

    /** A local class's constructor: the captures it takes after its own parameters. */
    fun ctorCaptures(f: IrFunction): List<Triple<IrValueDeclaration, String, String>> = (f as? IrConstructor)?.let { localCaptures[it.constructedClass] }.orEmpty()

    /** The entry block header: one argument per parameter, bound to its SSA name. */
    fun entry(f: IrFunction, out: StringBuilder, ind: String) {
        out.append(ind).append("^bb0")
        val ps = inParams(f)
        val capNames = lifted[f]?.second.orEmpty().map { (d, _, t) -> fresh(t).also { named[d] = it; if (t.startsWith("!kir.cell<")) cells.add(d as IrVariable) } }
        val names0 = capNames + ps.map { p -> fresh(type(p.type)).also { named[p] = it } }
        val names = (if (enumCtor(f)) { val en = fresh("!kir.type<\"kotlin.String\">"); val eo = fresh("!kir.type<\"kotlin.Int\">"); enumArgs = en to eo; listOf(names0[0], en, eo) + names0.drop(1) } else names0) + ctorCaptures(f).map { (d, _, t) -> fresh(t).also { named[d] = it } }
        if (names.isNotEmpty()) out.append(names.joinToString(", ", "(", ")") { "$it: ${typeOf[it]}" })
        out.append(":\n")
        // a local class's constructor stores its captures first (before its super call, as K2 does)
        if (f is IrConstructor) { val self = named[f.constructedClass.thisReceiver!!]!!
            // an inner class's constructor: its outer receiver into this$0 first
            if (f.constructedClass.isInner) f.parameters.firstOrNull { it.kind == IrParameterKind.DispatchReceiver }?.let { op -> val v = named.getValue(op)
                out.append(ind).append("  kir.set_field ").append(quote((f.constructedClass.fqNameWhenAvailable?.asString() ?: f.constructedClass.name.asString()) + ".this\$0")).append(' ').append(self).append(", ").append(v)
                    .append(" : ").append(typeOf.getValue(self)).append(", ").append(typeOf.getValue(v)).append('\n') }
            for ((d, fname, _) in ctorCaptures(f)) { if (d !in fieldCaps[f.constructedClass].orEmpty()) continue; val v = named.getValue(d)
                out.append(ind).append("  kir.set_field ").append(quote((f.constructedClass.fqNameWhenAvailable?.asString() ?: f.constructedClass.name.asString()) + "." + fname)).append(' ').append(self).append(", ").append(v)
                    .append(" : ").append(typeOf.getValue(self)).append(", ").append(typeOf.getValue(v)).append('\n') } }
    }

    /** The statements of a body; true when the last of them jumps (a return), so no op may follow it. */
    fun block(statements: List<IrStatement>, out: StringBuilder, ind: String): Boolean {
        for (s in statements) when (s) {
            is IrVariable -> declare(s, out, ind)
            is IrBlock -> if (block(s.statements, out, ind)) return true
            is IrComposite -> if (block(s.statements, out, ind)) return true
            is IrClass -> localClass(s)
            is IrSimpleFunction -> localFun(s)
            is IrSetValue -> setValue(s, out, ind)
            is IrExpression -> if (value(s, out, ind) == null) return true
            else -> throw Unimported(kind(s))
        }
        return false
    }

    /** `val` names its initializer's value; `var` gets a cell that reads and writes go through. */
    fun declare(s: IrVariable, out: StringBuilder, ind: String) {
        // one that is assigned later is a cell whatever it is; its zero is never read
        val init = s.initializer?.let { operand(it, out, ind) } ?: zero(s.type, out, ind)
        if (!s.isVar && s.initializer != null) { named[s] = init; return }
        val c = fresh("!kir.cell<${quote(s.type.render())}>")
        out.append(ind).append(c).append(" = kir.cell ").append(init).append(" : ").append(typeOf[init]).append(" -> ").append(typeOf[c]).append('\n')
        named[s] = c
        cells.add(s)
    }

    /** Reading a name: a `val` is its SSA value, a `var` is a cell read. */
    fun read(e: IrGetValue, out: StringBuilder, ind: String): String {
        val d = e.symbol.owner
        if (d is IrVariable && d in cellCaps && d !in cells) return cellGet(d, cellOf(d, out, ind), out, ind)
        val n = named[d] ?: return captured(d, out, ind)
        if (d !is IrVariable || d !in cells) return n
        val r = fresh(type(e.type))
        out.append(ind).append(r).append(" = kir.cell_get ").append(n).append(" : ").append(typeOf[n]).append(" -> ").append(typeOf[r]).append('\n')
        return r
    }

    /** `x = e` on a `var`: a write to its cell.  The assignment is an expression of type Unit, its value minted on demand. */
    fun setValue(s: IrSetValue, out: StringBuilder, ind: String, used: Boolean = false): String? {
        val d = s.symbol.owner
        if (d !is IrVariable || (d !in cells && d !in cellCaps)) throw Unimported("IrSetValue of an unimported ${kind(d)}")
        val v = operand(s.value, out, ind)
        val c = cellOf(d, out, ind)
        out.append(ind).append("kir.cell_set ").append(c).append(", ").append(v).append(" : ").append(typeOf.getValue(c)).append(", ").append(typeOf[v]).append('\n')
        if (!used) return null
        val u = fresh(type(s.type))
        out.append(ind).append(u).append(" = kir.const unit -> ").append(typeOf[u]).append('\n')
        return u
    }

    /** A field's owner and name: what a get or set names, and what a callee outside the module is told apart by. */
    fun fieldRef(f: IrField): String = ofFile(f.fqNameWhenAvailable?.asString() ?: f.name.asString(), f, f.correspondingPropertySymbol?.owner?.visibility)

    /** The SSA name of a function's `this`, when it has one: its dispatch receiver. */
    fun receiverOf(f: IrFunction): String? =
        (if (f is IrConstructor) f.constructedClass.thisReceiver else null)?.let { named[it] } ?: (f.dispatchReceiverParameter ?: f.parameters.firstOrNull { it.kind == IrParameterKind.DispatchReceiver })
            ?.let { named[it] }

    /** The enclosing `this`, when it has one: a member function's dispatch receiver, or the lambda's parent's. */
    fun thisValue(): String? = thisOf.lastOrNull()

    /** Reading a field: the receiver's value, explicit or the enclosing `this`, then the field's. */
    fun getField(e: IrGetField, out: StringBuilder, ind: String): String {
        if (e.symbol.owner.isStatic) {
            val r = fresh(type(e.type))
            out.append(ind).append(r).append(" = kir.get_static ").append(quote(fieldRef(e.symbol.owner))).append(" : ").append(typeOf[r]).append('\n')
            return r
        }
        val recv = e.receiver?.let { operand(it, out, ind) } ?: thisValue() ?: throw Unimported("field access without a receiver")
        val r = fresh(type(e.type))
        out.append(ind).append(r).append(" = kir.get_field ").append(quote(fieldRef(e.symbol.owner))).append(' ').append(recv)
            .append(" : ").append(typeOf.getValue(recv)).append(" -> ").append(typeOf[r]).append('\n')
        return r
    }

    /** Writing a field: an effect, and the assignment's Unit value is minted only when it is used. */
    fun setField(e: IrSetField, out: StringBuilder, ind: String, used: Boolean = false): String? {
        if (e.symbol.owner.isStatic) {
            val v = operand(e.value, out, ind)
            out.append(ind).append("kir.set_static ").append(quote(fieldRef(e.symbol.owner))).append(' ').append(v).append(" : ").append(typeOf.getValue(v)).append('\n')
            if (!used) return null
            val u = fresh(type(e.type))
            out.append(ind).append(u).append(" = kir.const unit -> ").append(typeOf[u]).append('\n')
            return u
        }
        val recv = e.receiver?.let { operand(it, out, ind) } ?: thisValue() ?: throw Unimported("field access without a receiver")
        val v = operand(e.value, out, ind)
        out.append(ind).append("kir.set_field ").append(quote(fieldRef(e.symbol.owner))).append(' ').append(recv).append(", ").append(v)
            .append(" : ").append(typeOf.getValue(recv)).append(", ").append(typeOf.getValue(v)).append('\n')
        if (!used) return null
        val u = fresh(type(e.type))
        out.append(ind).append(u).append(" = kir.const unit -> ").append(typeOf[u]).append('\n')
        return u
    }

    /** A call to a constructor: the callee is the class's `<init>`, its arguments positional. */
    fun constructorCall(e: IrConstructorCall, out: StringBuilder, ind: String): String {
        if (localCaptures[e.symbol.owner.constructedClass].isNullOrEmpty()) defaulted(e, out, ind)?.let { (n, a) -> val r = fresh(type(e.type)); emitCall(n, a, r, out, ind); return r }
        val args = operands(e, out, ind) + localCaptures[e.symbol.owner.constructedClass].orEmpty().map { (d, _, _) -> if (d is IrVariable && d in cellCaps) cellOf(d, out, ind) else readDecl(d, out, ind) }
        val r = fresh(type(e.type))
        emitCall(callee(e.symbol.owner), args, r, out, ind)
        return r
    }

    /** `this(...)` or `super(...)` at the top of a constructor: a call on the instance being built, whose Unit result nothing reads. */
    fun delegatingCall(e: IrDelegatingConstructorCall, out: StringBuilder, ind: String): String {
        // the instance being built is the delegated constructor's first argument: its `this`
        val self0 = thisValue() ?: throw Unimported("a delegating call outside a constructor")
        defaulted(e, out, ind)?.let { (n, a) -> val r = fresh(type(e.type)); emitCall(n, listOf(self0) + a, r, out, ind); return r }
        val args = listOf(self0) + operands(e, out, ind)
        val r = fresh(type(e.type))
        emitCall(callee(e.symbol.owner), args, r, out, ind)
        return r
    }

    fun emitCall(name: String, args: List<String>, result: String, out: StringBuilder, ind: String) {
        out.append(ind).append(result).append(" = kir.call ").append(quote(name))
            .append(args.joinToString(", ", "(", ")"))
            .append(" : ").append(args.joinToString(", ", "(", ")") { typeOf.getValue(it) })
            .append(" -> ").append(typeOf.getValue(result)).append('\n')
    }

    /** The SSA name of an expression's value, or null when the expression is a jump and has none. */
    fun value(e: IrExpression, out: StringBuilder, ind: String): String? = when (e) {
        is IrConst -> const(e, out, ind)
        is IrGetValue -> read(e, out, ind)
        is IrCall -> call(e, out, ind)
        is IrTypeOperatorCall -> typeOp(e, out, ind)
        is IrWhen -> whenOf(e, out, ind)
        is IrWhileLoop -> whileLoop(e, out, ind)
        is IrDoWhileLoop -> doWhileLoop(e, out, ind)
        is IrTry -> tryOf(e, out, ind)
        is IrVararg -> vararg(e, out, ind)
        is IrInstanceInitializerCall -> instanceInit(e, out, ind)
        is IrBlock -> blockValue(e, out, ind)
        is IrComposite -> statementsValue(e.statements, out, ind)
        is IrSetValue -> setValue(e, out, ind, used = true)
        is IrGetField -> getField(e, out, ind)
        is IrSetField -> setField(e, out, ind, used = true)
        is IrConstructorCall -> constructorCall(e, out, ind)
        is IrDelegatingConstructorCall -> delegatingCall(e, out, ind)
        is IrGetObjectValue -> objectValue(e, out, ind)
        is IrGetEnumValue -> enumValue(e, out, ind)
        is IrEnumConstructorCall -> enumSuper(e, out, ind)
        is IrFunctionExpression -> lambda(e, out, ind)
        is IrReturn -> { jump(e, out, ind); null }
        is IrThrow -> { throwOf(e, out, ind); null }
        is IrContinue -> { out.append(ind).append("kir.continue").append(depth(e.loop)).append('\n'); null }
        is IrBreak -> { out.append(ind).append("kir.break").append(depth(e.loop)).append('\n'); null }
        is IrStringConcatenation -> stringConcat(e, out, ind)
        is IrRichFunctionReference -> funcRef(e, out, ind)
        is IrRichPropertyReference -> propRef(e, out, ind)
        else -> throw Unimported(kind(e))
    }

    /** A block in a value position: its statements run for effect, its last expression is the value.  A block whose
     *  statements end in a jump (return, throw, continue) has no value: the jump is emitted, and null says so. */
    fun blockValue(e: IrBlock, out: StringBuilder, ind: String): String? = statementsValue(e.statements, out, ind)
    /** An IrComposite's statements in a value position, as a block's: the front end groups with it an if or a when. */
    fun statementsValue(stmts: List<IrStatement>, out: StringBuilder, ind: String): String? {
        if (stmts.isEmpty()) { // an empty branch of a when or an if is the unit
            val u = fresh("!kir.type<\"kotlin.Unit\">")
            out.append(ind).append(u).append(" = kir.const unit -> ").append(typeOf[u]).append('\n')
            return u
        }
        if (block(stmts.subList(0, stmts.size - 1), out, ind)) return null
        return value(stmts.last() as? IrExpression ?: throw Unimported("IrBlock ending in ${kind(stmts.last())}"), out, ind)
    }

    fun operand(e: IrExpression, out: StringBuilder, ind: String): String = value(e, out, ind) ?: throw Unimported("a jump where a value is read")

    fun fresh(type: String): String = "%v${next++}".also { typeOf[it] = type }

    fun type(t: IrType): String = "!kir.type<${quote(t.render())}>"

    /** A function's name and the parameter types it is told apart by: `t.f(kotlin.Int)`. */
    fun callee(f: IrFunction): String = lifted[f]?.let { (n, caps) -> n + (caps.map { it.first.type.render() } + f.parameters.map { it.type.render() }).joinToString(",", "(", ")") } ?:
        ofFile(signed(f), f, (f as? IrSimpleFunction)?.visibility)
    fun signed(f: IrFunction): String =
        (f.fqNameWhenAvailable?.asString() ?: f.name.asString()) + f.parameters.filter { it.kind != IrParameterKind.DispatchReceiver }.joinToString(",", "(", ")") { it.type.render() }

    /** The names that top-level declarations of two files both have. Kotlin tells the private ones apart by their file, so each of
     *  those is named under its file's facade, where the JVM has it. */
    val twice = HashSet<String>()
    fun ofFile(name: String, d: org.jetbrains.kotlin.ir.declarations.IrDeclaration, v: org.jetbrains.kotlin.descriptors.DescriptorVisibility?): String {
        val file = d.parent as? org.jetbrains.kotlin.ir.declarations.IrFile ?: return name
        if (name !in twice || v != org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PRIVATE) return name
        return facadeOf(file).replace('/', '.') + "." + name.removePrefix(file.packageFqName.asString()).removePrefix(".")
    }

    fun const(e: IrConst, out: StringBuilder, ind: String): String {
        val payload = when (val v = e.value) {
            null -> "unit"
            is Boolean -> "$v"
            is Byte -> "$v : i8"
            is Short -> "$v : i16"
            is Int -> "$v : i32"
            is Long -> "$v : i64"
            is Char -> "${v.code} : i32"
            is Float -> "0x%08X : f32".format(v.toRawBits())
            is Double -> "0x%016X : f64".format(v.toRawBits())
            is String -> quote(v)
            else -> throw Unimported("IrConst ${v.javaClass.simpleName}")
        }
        val r = fresh(type(e.type))
        out.append(ind).append(r).append(" = kir.const ").append(payload).append(" -> ").append(typeOf[r]).append('\n')
        return r
    }

    /** An object's singleton instance.  kotlin.Unit is the `unit` payload of kir.const; every other object is kir.object. */
    fun objectValue(e: IrGetObjectValue, out: StringBuilder, ind: String): String {
        val owner = e.symbol.owner
        val r = fresh(type(e.type))
        if (owner.fqNameWhenAvailable?.asString() == "kotlin.Unit") {
            out.append(ind).append(r).append(" = kir.const unit -> ").append(typeOf[r]).append('\n')
            return r
        }
        out.append(ind).append(r).append(" = kir.object ").append(quote(owner.fqNameWhenAvailable?.asString() ?: owner.name.asString()))
            .append(" : ").append(typeOf[r]).append('\n')
        return r
    }

    /** An enum entry: a singleton of its enum class, named `Class.ENTRY`. */
    /** An enum entry: its enum class's public static field. */
    fun enumValue(e: IrGetEnumValue, out: StringBuilder, ind: String): String {
        val entry = e.symbol.owner
        val cls = entry.parent as? IrClass
        val name = (cls?.fqNameWhenAvailable?.asString() ?: "") + "." + entry.name.asString()
        val r = fresh(type(e.type))
        out.append(ind).append(r).append(" = kir.get_static ").append(quote(name)).append(" : ").append(typeOf[r]).append('\n')
        return r
    }

    /** An enum constructor's call of java.lang.Enum's, with the name and ordinal it was given. */
    fun enumSuper(e: IrEnumConstructorCall, out: StringBuilder, ind: String): String {
        if (e.symbol.owner.constructedClass.fqNameWhenAvailable?.asString() != "kotlin.Enum") throw Unimported("an enum constructor calling another")
        val self = thisValue() ?: throw Unimported("an enum constructor call outside a constructor")
        val (n, o) = enumArgs ?: throw Unimported("an enum constructor call outside an enum constructor")
        val r = fresh(type(e.type)); emitCall("kotlin.Enum.<init>(kotlin.String,kotlin.Int)", listOf(self, n, o), r, out, ind); return r
    }

    /** A call's arguments, in order; a null slot is a default, marked with the parameter's type. */
    fun operands(e: IrMemberAccessExpression<*>, out: StringBuilder, ind: String): List<String> = e.arguments.mapIndexed { i, a ->
        if (a != null) operand(a, out, ind)
        else {
            // A defaulted argument that no `$default` form takes, an interface member's: a constant is written here, for no
            // override can give another; any other value is the callee's default, named by the parameter's type.
            val f = e.symbol.owner as? IrFunction
            val p = f?.parameters?.getOrNull(i) ?: throw Unimported("default argument with no parameter")
            val host = defaultHost(f)
            val c = if (host != null && host.fileOrNull in moduleFiles) host.parameters[i].defaultValue?.expression as? IrConst else null
            if (c != null) return@mapIndexed operand(c, out, ind)
            val d = fresh(type(p.type))
            out.append(ind).append(d).append(" = kir.default_arg : ").append(typeOf[d]).append('\n')
            d
        }
    }

    fun call(e: IrCall, out: StringBuilder, ind: String): String {
        if (e.superQualifierSymbol != null) throw Unimported("IrCall through a super qualifier")
        // a lambda parameter's invoke, in a class regenerated at a call site: the lambda's body, inlined
        (e.arguments.firstOrNull() as? IrGetValue)?.symbol?.owner?.let { inlined[it] }?.let { if (e.symbol.owner.name.asString() == "invoke") return inlineLambda(it, e, out, ind) }
        inlineSite(e, out, ind)?.let { return it }
        defaulted(e, out, ind)?.let { (n, a) -> val r = fresh(type(e.type)); emitCall(n, a, r, out, ind); return r }
        val args = lifted[e.symbol.owner]?.second.orEmpty().map { (d, _, t) -> if (t.startsWith("!kir.cell<")) named.getValue(d) else readDecl(d, out, ind) } + operands(e, out, ind)
        val r = fresh(type(e.type))
        val attrs = StringBuilder()
        e.origin?.let { attrs.append("origin = ").append(quote(it.toString())) }
        // a call of a suspend function: a suspension point of the coroutine holding it
        if (e.symbol.owner.isSuspend) { if (attrs.isNotEmpty()) attrs.append(", "); attrs.append("suspend") }
        val typeArgs = e.typeArguments.filterNotNull()
        if (typeArgs.isNotEmpty()) {
            if (attrs.isNotEmpty()) attrs.append(", ")
            attrs.append("type_args = [").append(typeArgs.joinToString(", ") { quote(it.render()) }).append(']')
        }
        out.append(ind).append(r).append(" = kir.call ").append(quote(callee(enumMember(e.symbol.owner))))
            .append(args.joinToString(", ", "(", ")")).append(" : ")
            .append(args.joinToString(", ", "(", ")") { typeOf.getValue(it) }).append(" -> ").append(typeOf[r])
        if (attrs.isNotEmpty()) out.append(" {").append(attrs).append('}')
        out.append('\n')
        return r
    }

    fun typeOp(e: IrTypeOperatorCall, out: StringBuilder, ind: String): String {
        val a = operand(e.argument, out, ind)
        val r = fresh(type(e.type))
        out.append(ind).append(r).append(" = kir.type_op ").append(quote(e.operator.name)).append(' ').append(a).append(" : ").append(typeOf[a])
            .append(" to ").append(quote(e.typeOperand.render())).append(" -> ").append(typeOf[r]).append('\n')
        return r
    }

    /** The loops around what is being imported, the innermost last. */
    val loops = ArrayList<org.jetbrains.kotlin.ir.expressions.IrLoop>()
    /** Which of them a break or a continue is of: how many are inside it, said when it is not the nearest. */
    fun depth(loop: org.jetbrains.kotlin.ir.expressions.IrLoop): String {
        val at = loops.lastIndexOf(loop)
        if (at < 0) throw Unimported("a jump of a loop that is not around it")
        return if (at == loops.lastIndex) "" else " {depth = ${loops.lastIndex - at} : i32}"
    }

    /** An IrWhileLoop: the condition region yields its Boolean, then the body's statements run; the loop's value is Unit. */
    fun whileLoop(e: IrWhileLoop, out: StringBuilder, ind: String): String? {
        val r = fresh(type(e.type))
        out.append(ind).append(r).append(" = kir.while : ").append(typeOf[r]).append(" cond {\n")
        val in1 = "$ind  "
        val c = operand(e.condition, out, in1)
        out.append(in1).append("kir.yield ").append(c).append(" : ").append(typeOf[c]).append('\n')
        out.append(ind).append("} body {\n")
        val body = e.body ?: throw Unimported("IrWhileLoop without a body")
        loops.add(e)
        try { if (body is IrBlock) block(body.statements, out, in1) else value(body, out, in1) } finally { loops.removeAt(loops.lastIndex) }
        out.append(ind).append("}\n")
        // `while (true)` with no break of its own: it leaves only by a return or a throw, so nothing follows it
        val forever = (e.condition as? org.jetbrains.kotlin.ir.expressions.IrConst)?.value == true && !breaks(e)
        if (forever) { out.append(ind).append("kir.unreachable\n"); return null }
        return r
    }

    /** An IrDoWhileLoop: kir.while (true) { body; when (condition) { false -> break } } (a continue that targets it
     *  re-tests the condition, as the JVM does). */
    fun doWhileLoop(e: IrDoWhileLoop, out: StringBuilder, ind: String): String? {
        val r = fresh(type(e.type))
        val in1 = "$ind  "
        out.append(ind).append(r).append(" = kir.while : ").append(typeOf[r]).append(" cond {\n")
        val t = fresh("!kir.type<\"kotlin.Boolean\">")
        out.append(in1).append(t).append(" = kir.const true -> ").append(typeOf[t]).append('\n')
        out.append(in1).append("kir.yield ").append(t).append(" : ").append(typeOf[t]).append('\n')
        out.append(ind).append("} body {\n")
        val body = e.body ?: throw Unimported("IrDoWhileLoop without a body")
        loops.add(e)
        var alwaysLeaves = false
        try {
            if (body is IrBlock) {
                block(body.statements, out, in1)
                val last = body.statements.lastOrNull()
                alwaysLeaves = last is IrReturn || last is IrThrow || last is IrBreak || last is IrContinue
            } else value(body, out, in1)
        } finally { loops.removeAt(loops.lastIndex) }
        if (!alwaysLeaves) {
            val c = operand(e.condition!!, out, in1)
            val n = fresh("!kir.type<\"kotlin.Boolean\">")
            out.append(in1).append(n).append(" = kir.call \"kotlin.Boolean.not()\"(").append(c).append(") : (")
                .append(typeOf[c]).append(") -> ").append(typeOf[n]).append('\n')
            val w = fresh("!kir.type<\"kotlin.Unit\">")
            out.append(in1).append(w).append(" = kir.when : ").append(typeOf[w]).append(" {\n")
            out.append(in1).append("  kir.branch cond {\n")
            out.append(in1).append("    kir.yield ").append(n).append(" : ").append(typeOf[n]).append('\n')
            out.append(in1).append("  } then {\n")
            out.append(in1).append("    kir.break\n")
            out.append(in1).append("  }\n")
            out.append(in1).append("}\n")
            out.append(in1).append("kir.yield ").append(w).append(" : ").append(typeOf[w]).append('\n')
        }
        out.append(ind).append("}\n")
        return r
    }

    /** Whether a break leaves this loop (a nested loop's breaks leave that one). */
    fun breaks(loop: IrWhileLoop): Boolean { var found = false
        loop.body?.acceptChildrenVoid(object : org.jetbrains.kotlin.ir.visitors.IrVisitorVoid() {
            override fun visitElement(element: org.jetbrains.kotlin.ir.IrElement) { element.acceptChildrenVoid(this) }
            override fun visitBreak(jump: IrBreak) { if (jump.loop == loop) found = true } })
        return found }

    /** The implicit call that runs a class's property initializers, inlined where it stands (as the JVM backend does): each
     *  field's initializer and each init block, in the class's declaration order, on the constructor's `this`. */
    fun instanceInit(e: IrInstanceInitializerCall, out: StringBuilder, ind: String): String {
        val self = thisValue() ?: throw Unimported("an instance initializer outside a constructor")
        for (d in e.classSymbol.owner.declarations) {
            // a property delegated to its own `this` keeps no delegate field: nothing to initialize
            val fld = when (d) { is IrProperty -> if (thisDelegate(d) != null) null else d.backingField; is IrField -> d; else -> null }
            if (fld != null && !fld.isStatic) fld.initializer?.let { init ->
                // a local class in a property's initializer is named under the property
                val pre = if (d is IrProperty) classInternal(e.classSymbol.owner)?.let { it + "$" + d.name.asString() } else prefixes.lastOrNull()
                prefixes.add(pre)
                val v = try { operand(init.expression, out, ind) } finally { prefixes.removeAt(prefixes.lastIndex) }
                out.append(ind).append("kir.set_field ").append(quote(fieldRef(fld))).append(' ').append(self).append(", ").append(v)
                    .append(" : ").append(typeOf.getValue(self)).append(", ").append(typeOf.getValue(v)).append('\n')
            }
            if (d is IrAnonymousInitializer && !d.isStatic && block(d.body.statements, out, ind)) throw Unimported("a jump out of an init block")
        }
        val r = fresh(type(e.type))
        out.append(ind).append(r).append(" = kir.const unit -> ").append(typeOf[r]).append('\n')
        return r
    }

    /** An IrVararg: its elements, in order; a spread element is a whole array, marked by kir.spread. */
    fun vararg(e: IrVararg, out: StringBuilder, ind: String): String {
        val parts = e.elements.map {
            when (it) {
                is IrSpreadElement -> spread(it, out, ind)
                is IrExpression -> operand(it, out, ind)
                is IrComposite -> statementsValue(it.statements, out, ind) ?: throw Unimported("a jump in a vararg")
                else -> throw Unimported(kind(it))
            }
        }
        val r = fresh(type(e.type))
        out.append(ind).append(r).append(" = kir.vararg ").append(parts.joinToString(", "))
            .append(" : ").append(parts.joinToString(", ") { typeOf.getValue(it) })
            .append(" -> ").append(typeOf[r]).append('\n')
        return r
    }

    /** An IrSpreadElement: the array it spreads, kept whole. */
    fun spread(e: IrSpreadElement, out: StringBuilder, ind: String): String {
        val a = operand(e.expression, out, ind)
        val r = fresh(typeOf.getValue(a))
        out.append(ind).append(r).append(" = kir.spread ").append(a).append(" : ").append(typeOf.getValue(a)).append(" -> ").append(typeOf[r]).append('\n')
        return r
    }

    /** An IrTry: the body region yields its value; the catches region holds one kir.catch a handler; finally runs after.
     *  A region whose last op is a jump (return, throw) ends with that jump instead of a yield; a try whose body and every
     *  catch jump has no value, and null says so. */
    fun tryOf(e: IrTry, out: StringBuilder, ind: String): String? {
        val r = fresh(type(e.type))
        val in1 = "$ind  "
        var produced = false
        out.append(ind).append(r).append(" = kir.try : ").append(typeOf[r]).append(" {\n")
        value(e.tryResult, out, in1)?.let { v -> produced = true; out.append(in1).append("kir.yield ").append(v).append(" : ").append(typeOf.getValue(v)).append('\n') }
        out.append(ind).append("} {\n")
        for (c in e.catches) {
            val p = c.catchParameter
            out.append(in1).append("kir.catch ").append(quote(p.type.render())).append(" {\n")
            val pn = fresh(type(p.type))
            out.append("$in1  ").append(pn).append(" = kir.catch_param : ").append(typeOf.getValue(pn)).append('\n')
            named[p] = pn
            value(c.result, out, "$in1  ")?.let { cv -> produced = true; out.append("$in1  ").append("kir.yield ").append(cv).append(" : ").append(typeOf.getValue(cv)).append('\n') }
            out.append(in1).append("}\n")
        }
        out.append(ind).append("}\n")
        val fin = e.finallyExpression
        if (fin != null) {
            out.append(ind).append("{\n")
            value(fin, out, in1)?.let { fv -> out.append(in1).append("kir.yield ").append(fv).append(" : ").append(typeOf.getValue(fv)).append('\n') }
            out.append(ind).append("}\n")
        }
        return if (produced) r else {
            // The try is a jump: the enclosing block still needs its terminator.
            out.append(ind).append("kir.unreachable\n")
            null
        }
    }

    fun whenOf(e: IrWhen, out: StringBuilder, ind: String): String {
        val r = fresh(type(e.type))
        out.append(ind).append(r).append(" = kir.when")
        e.origin?.let { out.append(" {origin = ").append(quote(it.toString())).append('}') }
        out.append(" : ").append(typeOf[r]).append(" {\n")
        val in1 = "$ind  "
        val in2 = "$ind    "
        for (b in e.branches) {
            out.append(in1).append("kir.branch cond {\n")
            val c = operand(b.condition, out, in2)
            out.append(in2).append("kir.yield ").append(c).append(" : ").append(typeOf[c]).append('\n')
            out.append(in1).append("} then {\n")
            val v = value(b.result, out, in2)
            if (v != null) out.append(in2).append("kir.yield ").append(v).append(" : ").append(typeOf[v]).append('\n')
            out.append(in1).append("}\n")
        }
        out.append(ind).append("}\n")
        return r
    }

    fun lambda(e: IrFunctionExpression, out: StringBuilder, ind: String): String {
        // a lambda takes a number in the names under it only when a local class is among them (as K2 numbers them)
        val top = prefixes.lastOrNull()
        prefixes.add(if (top != null && hasLocalClass(e.function)) top + "$" + localCount.merge(top, 1, Int::plus) else top)
        try { return lambda0(e, out, ind) } finally { prefixes.removeAt(prefixes.lastIndex) }
    }

    fun lambda0(e: IrFunctionExpression, out: StringBuilder, ind: String): String {
        val f = e.function
        val r = fresh(type(e.type))
        out.append(ind).append(r).append(" = kir.lambda ").append(signature(f)).append(" as ").append(typeOf[r])
        val head = out.length
        out.append(" {\n")
        entry(f, out, ind)
        targets.add(f)
        lambdas.add(f)
        thisOf.add(thisOf.lastOrNull())
        if (!block((f.body as? IrBlockBody ?: throw Unimported("IrFunctionExpression without a block body")).statements, out, "$ind  ")) unitReturn(f, out)
        thisOf.removeAt(thisOf.lastIndex)
        targets.removeAt(targets.lastIndex)
        out.append(ind).append("}\n")
        labels[f]?.let { out.insert(head, " attributes {label = " + quote(it) + "}") }
        return r
    }

    fun jump(e: IrReturn, out: StringBuilder, ind: String) {
        val target = e.returnTargetSymbol.owner as? IrFunction ?: throw Unimported("IrReturn to a non-function target")
        val v = operand(e.value, out, ind)
        // A non-local return leaves an outer function: it must be one this import is already inside, and it is named.
        if (target !== targets.lastOrNull()) {
            if (target !in targets) throw Unimported("IrReturn to a function outside the module")
            // a lambda has no name but that of the function around it: the label it is given then tells it from the others there
            val name = if (target in lambdas) labels.getOrPut(target) { callee(target) + "#" + targets.indexOf(target) } else callee(target)
            out.append(ind).append("kir.return ").append(v).append(" : ").append(typeOf[v]).append(" {target = ").append(quote(name)).append("}\n")
            return
        }
        out.append(ind).append("kir.return ").append(v).append(" : ").append(typeOf[v]).append('\n')
    }

    /** A callable reference: the target it refers to, and the receiver it is bound to when it has one. */
    fun richRef(target: String, bound: String?, e: IrExpression, out: StringBuilder, ind: String): String {
        val r = fresh(type(e.type))
        out.append(ind).append(r).append(" = kir.func_ref ").append(quote(target))
        if (bound != null) out.append(' ').append(bound).append(" : ").append(typeOf.getValue(bound))
        out.append(" -> ").append(typeOf[r]).append('\n')
        return r
    }

    /** An IrRichFunctionReference: the function it refers to, and the receiver it is bound to when it has one. */
    fun funcRef(e: IrRichFunctionReference, out: StringBuilder, ind: String): String {
        if (e.boundValues.size > 1) throw Unimported("IrRichFunctionReference with several bound values")
        val bound = e.boundValues.firstOrNull()?.let { operand(it, out, ind) }
        val target = e.reflectionTargetSymbol?.owner?.let { callee(it) } ?: e.invokeFunction.name.asString()
        return richRef(target, bound, e, out, ind)
    }

    /** An IrRichPropertyReference: the property it refers to, and the receiver it is bound to when it has one. */
    fun propRef(e: IrRichPropertyReference, out: StringBuilder, ind: String): String {
        if (e.boundValues.size > 1) throw Unimported("IrRichPropertyReference with several bound values")
        val bound = e.boundValues.firstOrNull()?.let { operand(it, out, ind) }
        val owner = e.reflectionTargetSymbol?.owner as? IrProperty
        val target = owner?.let { it.fqNameWhenAvailable?.asString() ?: it.name.asString() } ?: "<property>"
        return richRef(target, bound, e, out, ind)
    }

    /** An IrStringConcatenation: the parts' strings joined in order. */
    fun stringConcat(e: IrStringConcatenation, out: StringBuilder, ind: String): String {
        val parts = e.arguments.map { operand(it, out, ind) }
        val r = fresh(type(e.type))
        out.append(ind).append(r).append(" = kir.string_concat ").append(parts.joinToString(", "))
            .append(" : ").append(parts.joinToString(", ") { typeOf.getValue(it) })
            .append(" -> ").append(typeOf[r]).append('\n')
        return r
    }

    /** An IrThrow: the value is raised, and the block ends (nothing after it is imported). */
    fun throwOf(e: IrThrow, out: StringBuilder, ind: String) {
        val v = operand(e.value, out, ind)
        out.append(ind).append("kir.throw ").append(v).append(" : ").append(typeOf.getValue(v)).append('\n')
    }
}

/** A string as an MLIR string literal: ASCII as it is, every other byte of its UTF-8 as `\XX`; a lone surrogate is refused. */
fun quote(s: String): String {
    val bytes = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(s))
    val out = StringBuilder("\"")
    while (bytes.hasRemaining()) {
        val c = bytes.get().toInt() and 0xFF
        if (c == '"'.code || c == '\\'.code || c < 0x20 || c >= 0x7F) out.append('\\').append("%02X".format(c)) else out.append(c.toChar())
    }
    return out.append('"').toString()
}

val KirOut = CompilerConfigurationKey<String>("file the kir text is written to")

/** The kir type of Unit: what a constructor returns, since it builds a value nothing of its body produces. */
const val UNIT = "!kir.type<\"kotlin.Unit\">"

const val KirPluginId = "borg.trikeshed.kir"

/** `-P plugin:borg.trikeshed.kir:out=<file>`: where the module's kir text goes. */
@OptIn(ExperimentalCompilerApi::class)
class IrToKirOptions : CommandLineProcessor {
    override val pluginId = KirPluginId
    override val pluginOptions = ArrayList<AbstractCliOption>().also { it.add(CliOption("out", "<file>", "the file the kir text of the module is written to", required = true)) }
    override fun processOption(option: AbstractCliOption, value: String, configuration: CompilerConfiguration) {
        if (option.optionName == "out") configuration.put(KirOut, value) else error("unknown option ${option.optionName}")
    }
}

@OptIn(ExperimentalCompilerApi::class)
class IrToKirRegistrar : CompilerPluginRegistrar() {
    override val pluginId = KirPluginId
    override val supportsK2 = true
    override fun ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        val out = configuration.get(KirOut) ?: return
        IrGenerationExtension.registerExtension(object : IrGenerationExtension {
            override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
                val kir = IrToKir()
                val text = kir.module(moduleFragment)
                File(out).writeText("module {\n$text}\n")
                System.err.println("kir: ${kir.imported} functions imported, ${kir.unimported.values.sum()} declarations not: ${kir.unimported}")
                // the module's lowering is kir's, Son's and the JVM backend's: K2's own backend is left no file to lower
                moduleFragment.files.clear()
            }
        })
    }
}
