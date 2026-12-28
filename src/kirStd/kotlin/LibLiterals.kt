// The algebra's literal objects as the lowered module carries them: _s[a, b] is a set.  The repo's own Join.kt is the
// JVM's; this is the same name for a module that lowers without the compiled lib classes.
package borg.trikeshed.lib

object _s {
    operator fun <T> get(vararg t: T): Set<T> {
        val s = mutableSetOf<T>()
        for (x in t) s.add(x)
        return s
    }
}
