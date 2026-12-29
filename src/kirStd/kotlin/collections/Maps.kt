// TrikeShed's own maps and sets: insertion-ordered arrays searched linearly; equal keys are equal by Kotlin's ==.
package kotlin.collections

class KSet<E>(n: Int = 4) : MutableSet<E> {
    var items: KList<E> = KList<E>(n)
    override val size: Int get() = items.n
    override fun isEmpty(): Boolean = items.n == 0
    override fun contains(element: E): Boolean = items.indexOf(element) >= 0
    override fun containsAll(elements: Collection<*>): Boolean { for (e in elements) if (!hasAny(e)) return false; return true }
    fun hasAny(e: Any?): Boolean { if (e == null) { for (i in 0 until items.n) if (items.cells[i] == null) return true; return false }; for (i in 0 until items.n) if (items.cells[i] == e) return true; return false }
    override fun add(element: E): Boolean { if (items.indexOf(element) >= 0) return false; items.add(element); return true }
    override fun addAll(elements: Collection<E>): Boolean { var changed = false; val pending = KList<E>(elements.size); for (e in elements) pending.add(e); for (e in pending) if (add(e)) changed = true; return changed }
    override fun remove(element: E): Boolean { val i = items.indexOf(element); if (i < 0) return false; items.removeAt(i); return true }
    override fun removeAll(elements: Collection<*>): Boolean { var changed = false; var i = items.n - 1; while (i >= 0) { if (inCollection(elements, items.cells[i])) { items.removeAt(i); changed = true }; i = i - 1 }; return changed }
    override fun retainAll(elements: Collection<*>): Boolean { var changed = false; var i = items.n - 1; while (i >= 0) { if (!inCollection(elements, items.cells[i])) { items.removeAt(i); changed = true }; i = i - 1 }; return changed }
    override fun clear() { items.clear() }
    override fun iterator(): MutableIterator<E> = items.iterator()
    override fun hashCode(): Int { var h = 0; for (i in 0 until items.n) h = h + cellHash(items.cells[i]); return h }
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Set<*>) return false
        if (other.size != size) return false
        for (i in 0 until items.n) { val e = items.cells[i]; if (!anyIn(other, e)) return false }
        return true
    }
    override fun toString(): String { val b = StringBuilder("["); for (i in 0 until items.n) { if (i > 0) b.append(", "); b.append(items.cells[i].toString()) }; return b.append("]").toString() }
}
fun anyIn(other: Set<*>, e: Any?): Boolean { for (x in other) if (x == e) return true; return false }

class KMap<K, V>(n: Int = 4) : MutableMap<K, V> {
    var ks: KList<K> = KList<K>(n)
    var vs: KList<V> = KList<V>(n)
    override val size: Int get() = ks.n
    override fun isEmpty(): Boolean = ks.n == 0
    override fun containsKey(key: K): Boolean = ks.indexOf(key) >= 0
    override fun containsValue(value: V): Boolean { for (i in 0 until vs.n) if (vs.cells[i] == value) return true; return false }
    override operator fun get(key: K): V? { val i = ks.indexOf(key); if (i < 0) return null; return vs[i] }
    override fun getOrDefault(key: K, defaultValue: V): V { val i = ks.indexOf(key); if (i < 0) return defaultValue; return vs[i] }
    override fun put(key: K, value: V): V? { val i = ks.indexOf(key); if (i >= 0) { val was = vs[i]; vs[i] = value; return was }; ks.add(key); vs.add(value); return null }
    override fun remove(key: K): V? { val i = ks.indexOf(key); if (i < 0) return null; ks.removeAt(i); return vs.removeAt(i) }
    override fun putAll(from: Map<out K, V>): Unit { for ((k, v) in from.entries) put(k, v) }
    override fun clear() { ks.clear(); vs.clear() }
    override val keys: MutableSet<K> get() { val s = KSet<K>(ks.n); for (i in 0 until ks.n) s.add(ks.cells[i] as K); return s }
    override val values: MutableCollection<V> get() { val l = KList<V>(vs.n); for (i in 0 until vs.n) l.add(vs.cells[i] as V); return l }
    class EntryImpl<K, V>(val kk: K, var vv: V) : MutableMap.MutableEntry<K, V> {
        override val key: K get() = kk
        override var value: V
            get() = vv
            set(v) { vv = v }
        override fun setValue(newValue: V): V { val was = vv; vv = newValue; return was }
        override fun hashCode(): Int = cellHash(kk) xor cellHash(vv)
        override fun equals(other: Any?): Boolean = other is Map.Entry<*, *> && other.key == kk && other.value == vv
        override fun toString(): String = "$kk=$vv"
    }
    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() { val s = KSet<MutableMap.MutableEntry<K, V>>(ks.n); for (i in 0 until ks.n) s.add(EntryImpl(ks.cells[i] as K, vs.cells[i] as V)); return s }
    override fun hashCode(): Int { var h = 0; for (i in 0 until ks.n) h = h + (cellHash(ks.cells[i]) xor cellHash(vs.cells[i])); return h }
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Map<*, *>) return false
        if (other.size != size) return false
        for (i in 0 until ks.n) { val k = ks.cells[i]; if (!other.containsKey(k)) return false; if (other.get(k) != vs.cells[i]) return false }
        return true
    }
    override fun toString(): String { val b = StringBuilder("{"); for (i in 0 until ks.n) { if (i > 0) b.append(", "); b.append(ks.cells[i].toString()); b.append("="); b.append(vs.cells[i].toString()) }; return b.append("}").toString() }
}

fun <K, V> emptyMap(): Map<K, V> = KMap()
fun <K, V> mutableMapOf(): MutableMap<K, V> = KMap()
fun <K, V> mutableMapOf(vararg pairs: Pair<K, V>): MutableMap<K, V> { val m = KMap<K, V>(pairs.size); for (i in 0 until pairs.size) m.put(pairs[i].first, pairs[i].second); return m }
fun <K, V> mapOf(): Map<K, V> = KMap()
fun <K, V> mapOf(pair: Pair<K, V>): Map<K, V> { val m = KMap<K, V>(1); m.put(pair.first, pair.second); return m }
fun <K, V> mapOf(vararg pairs: Pair<K, V>): Map<K, V> { val m = KMap<K, V>(pairs.size); for (i in 0 until pairs.size) m.put(pairs[i].first, pairs[i].second); return m }

operator fun <K, V> MutableMap<K, V>.set(key: K, value: V) { put(key, value) }

fun <K, V> Map<K, V>.getOrElse(key: K, defaultValue: () -> V): V = if (containsKey(key)) get(key) as V else defaultValue()
fun <K, V> Map<K, V>.getOrPut(key: K, defaultValue: () -> V): V { val v = get(key); if (v == null) { val d = defaultValue(); (this as MutableMap<K, V>).put(key, d); return d }; return v }
fun <K, V> Map<K, V>.filterValues(predicate: (V) -> Boolean): Map<K, V> { val m = KMap<K, V>(); for ((k, v) in entries) if (predicate(v)) m.put(k, v); return m }
fun <K, V> Map<K, V>.filterKeys(predicate: (K) -> Boolean): Map<K, V> { val m = KMap<K, V>(); for ((k, v) in entries) if (predicate(k)) m.put(k, v); return m }
fun <K, V> Map<K, V>.forEach(action: (Map.Entry<K, V>) -> Unit) { for ((k, v) in entries) action(EntryImpl(k, v)) }
class EntryImpl<K, V>(val kk: K, var vv: V) : Map.Entry<K, V> {
    override val key: K get() = kk
    override val value: V get() = vv
    override fun toString(): String = "$kk=$vv"
}

fun <T> emptySet(): Set<T> = KSet()
fun <T> setOf(): Set<T> = KSet()
fun <T> setOf(element: T): Set<T> { val s = KSet<T>(1); s.add(element); return s }
fun <T> setOf(vararg elements: T): Set<T> { val s = KSet<T>(elements.size); for (i in 0 until elements.size) s.add(elements[i]); return s }
fun <T> mutableSetOf(): MutableSet<T> = KSet()
fun <T> mutableSetOf(vararg elements: T): MutableSet<T> { val s = KSet<T>(elements.size); for (i in 0 until elements.size) s.add(elements[i]); return s }
fun <T> Iterable<T>.toSet(): Set<T> { val s = KSet<T>(); for (e in this) s.add(e); return s }
fun <T> Iterable<T>.toMutableSet(): MutableSet<T> { val s = KSet<T>(); for (e in this) s.add(e); return s }
fun <T> Array<out T>.toSet(): Set<T> { val s = KSet<T>(size); for (e in this) s.add(e); return s }
fun <T> Iterable<T>.union(other: Iterable<T>): Set<T> { val s = KSet<T>(); for (e in this) s.add(e); for (e in other) s.add(e); return s }
fun <T> Iterable<T>.intersect(other: Iterable<T>): Set<T> { val s = KSet<T>(); val o = other.toSet(); for (e in this) if (o.contains(e)) s.add(e); return s }
fun <T> Iterable<T>.subtract(other: Iterable<T>): Set<T> { val s = KSet<T>(); val o = other.toSet(); for (e in this) if (!o.contains(e)) s.add(e); return s }
operator fun <T> Iterable<T>.contains(element: T): Boolean { for (e in this) if (e == element) return true; return false }
fun <T> MutableCollection<in T>.retainAll(elements: Iterable<T>): Boolean { val keep = elements.toSet(); var changed = false; val it = iterator(); while (it.hasNext()) if (!keep.contains(it.next())) { it.remove(); changed = true }; return changed }
fun <T> MutableCollection<in T>.removeAll(elements: Iterable<T>): Boolean { val drop = elements.toSet(); var changed = false; val it = iterator(); while (it.hasNext()) if (drop.contains(it.next())) { it.remove(); changed = true }; return changed }

operator fun <K, V> Map.Entry<K, V>.component1(): K = key
operator fun <K, V> Map.Entry<K, V>.component2(): V = value

fun <K> Map<out K, *>.containsKey(key: K): Boolean { for ((k, _) in entries) if (k == key) return true; return false }

operator fun <K, V> Map<out K, V>.get(key: K): V? { for ((k, v) in entries) if (k == key) return v; return null }

operator fun <K, V> Map<out K, V>.contains(key: K): Boolean { for ((k, _) in entries) if (k == key) return true; return false }

operator fun <K, V> Map<out K, V>.iterator(): Iterator<Map.Entry<K, V>> = (this as Map<K, V>).entries.iterator()
operator fun <K, V> MutableMap<K, V>.iterator(): MutableIterator<MutableMap.MutableEntry<K, V>> = entries.iterator()
