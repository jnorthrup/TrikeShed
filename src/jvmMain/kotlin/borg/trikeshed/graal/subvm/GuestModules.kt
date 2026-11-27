package borg.trikeshed.graal.subvm

import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import borg.trikeshed.vm.GuestModuleEntry
import borg.trikeshed.vm.GuestModuleLayout
import borg.trikeshed.vm.GuestModuleManifest
import borg.trikeshed.vm.GuestModuleVerification
import borg.trikeshed.vm.verifyGuestModule
import java.io.File
import java.net.URLClassLoader
import java.security.MessageDigest

/** A guest module that was asked for and is not installed: a capability the host lacks, not a fault of the request. */
class GuestModuleUnavailable(val module: String, message: String) : IllegalStateException(message)

/**
 * The LAST MILE of a guest module: find the directory, read the bytes, build the classloader.
 *
 * Every decision about what a guest module IS — the `classes/` then `lib/` layout, the manifest
 * format, what counts as a verified classpath — lives in [borg.trikeshed.vm.GuestModuleLayout],
 * [GuestModuleManifest] and [verifyGuestModule], in commonMain, because that shape is continuity.
 * This object only binds it to one platform. Oroboros assembles; it does not define.
 *
 * Why the concept had to exist at all: [InProcessIsolate] built its context with
 * `allowHostClassLookup { bounds.hostTrusted }`, so a guest resolved classes from the HOST
 * classpath or nowhere. That is why `stanford-corenlp` (GPL v3, ~472MB with models) was an
 * `implementation` dependency of `jvmMain` despite having no compile-time reference anywhere in
 * `src/` — TrikeShed was paying Oroboros's runtime bill. Modules are resolved by the standalone
 * `utils/subvm` build and mounted here instead.
 *
 * PARENT IS THE PLATFORM LOADER, DELIBERATELY. Parenting to the app loader would let a guest reach
 * `borg.trikeshed.*` and every host dependency by name, which is the isolation this exists to
 * create. The platform loader supplies `java.*`/`javax.*` — the corenlp lego needs
 * `java.util.Properties` — and nothing of ours.
 */
object GuestModules {

    /** Override for a deployment whose modules do not live beside the checkout. */
    const val HOME_ENV = "TRIKESHED_SUBVM_HOME"

    private val mounts = MountTable()

    /**
     * Mounted classpaths under a forward-only lifecycle.
     *
     * A mount is a resource: a [URLClassLoader] holding open jar handles, from which the daemon
     * executes code. The first version of this object kept them in a static map and closed none of
     * them, so a module remounted after a re-resolve leaked its predecessor and the daemon kept
     * executing from file handles nobody could name any more.
     *
     * The CCEK facade that used to own these handles is gone; the resource ownership remains here,
     * at the one object that creates the handles. [closeAll] closes every loader in reverse mount
     * order and makes later mounts fail rather than leak into a closed daemon.
     */

    /** Module names currently mounted in this process. */
    fun mounted(): List<String> = mounts.mounted()

    /** Completes once [closeAll] has closed every mounted classpath. */
    val closed: Job get() = mounts.closed

    /**
     * Release every mounted classpath. After this the mount table is closed, so a later mount is
     * refused rather than silently retained; mounting during shutdown is a leak.
     */
    fun closeAll() = mounts.closeAll()

    /**
     * The `utils/subvm` directory: `$TRIKESHED_SUBVM_HOME` when set, else the nearest ancestor of
     * the working directory that contains `utils/subvm`. Null when nothing is installed — an absent
     * module is a lego that cannot run, never a daemon that cannot boot.
     */
    /** System-property form of [HOME_ENV]; wins over it, since a JVM can set it and env it cannot. */
    const val HOME_PROPERTY = "trikeshed.subvm.home"

    fun root(): File? {
        System.getProperty(HOME_PROPERTY)?.takeIf { it.isNotBlank() }?.let { prop ->
            return File(prop).takeIf { it.isDirectory }
        }
        System.getenv(HOME_ENV)?.takeIf { it.isNotBlank() }?.let { env ->
            return File(env).takeIf { it.isDirectory }
        }
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "utils/subvm")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        return null
    }

    fun moduleDir(module: String): File? = root()?.let { File(it, module).takeIf { d -> d.isDirectory } }

    fun libDir(module: String): File? =
        moduleDir(module)?.let { File(it, GuestModuleLayout.LIB).takeIf { d -> d.isDirectory } }

    fun classesDir(module: String): File? =
        moduleDir(module)?.let { File(it, GuestModuleLayout.CLASSES).takeIf { d -> d.isDirectory } }

    fun manifestFile(module: String): File? =
        moduleDir(module)?.let { File(it, GuestModuleLayout.MANIFEST).takeIf { f -> f.isFile } }

    /** Jars of a module, sorted so a mounted classpath is deterministic. */
    fun jars(module: String): List<File> =
        libDir(module)?.listFiles { f -> f.isFile && f.name.endsWith(".jar") }?.sortedBy { it.name } ?: emptyList()

    /** Classpath roots in the order [GuestModuleLayout] specifies: `classes/` first, then the jars. */
    fun classpath(module: String): List<File> = listOfNotNull(classesDir(module)) + jars(module)

    /**
     * A module and everything it extends, nearest first: `camel-mail` -> [camel-mail, camel].
     *
     * The relation is read from each module's own MANIFEST (`# parent`), so the shape of a
     * deployment is a property of what is on disk rather than of a table in here. Cycles are
     * cut rather than diagnosed — a manifest that names itself an ancestor is a broken install,
     * and looping forever while mounting is a worse answer than mounting the prefix.
     */
    fun chain(module: String): List<String> {
        val seen = LinkedHashSet<String>()
        var cur: String? = module
        while (cur != null && seen.add(cur)) cur = manifest(cur).parent?.takeIf { moduleDir(it) != null }
        return seen.toList()
    }

    /** Every classpath root of [chain], child-first so a department shadows its parent. */
    fun composedClasspath(module: String): List<File> = chain(module).flatMap { classpath(it) }

    fun isInstalled(module: String): Boolean = classpath(module).isNotEmpty()

    /**
     * [module] is installed, or [GuestModuleUnavailable] names it and the Gradle task that installs it. A caller that
     * answers over HTTP can tell the missing capability (503) from a request that failed (4xx) or the server (500)
     * by the type, not by the message.
     */
    fun requireInstalled(module: String) {
        if (!isInstalled(module)) {
            throw GuestModuleUnavailable(module, "guest module '$module' is not installed - install it: ./gradlew -p utils/subvm ${installTask(module)}")
        }
    }

    /** The Gradle task of `utils/subvm` that installs [module]: `camel-mail` is `installCamelMail`. */
    fun installTask(module: String): String = "install${gradleTaskName(module)}"

    /** Installed module names. */
    fun installed(): List<String> =
        root()?.listFiles { f -> f.isDirectory }?.map { it.name }?.filter { isInstalled(it) }?.sorted() ?: emptyList()

    /**
     * The mounted classloader for a module, created once and cached. Null when the module is not
     * installed, so a caller can name the install command rather than let a ClassNotFoundException
     * surface from inside a guest script where the cause is invisible.
     */
    fun loaderFor(module: String): URLClassLoader? {
        if (!isInstalled(module)) return null
        return mounts.loader(module) {
            // Verify BEFORE handing back a loader. A mounted classpath is code the daemon
            // executes, so "a drifted jar should be visible, not silent" has to be enforced at the
            // one place that makes it executable — otherwise verify() is a function nobody calls.
            // MountTable means this hashes the module's bytes once per process, not per eval.
            // The branch is on whether a manifest EXISTS, not on whether it has rows. A manifest
            // present but empty is not a debug drop — it is a manifest that accounts for nothing,
            // and every jar beside it is unaccounted for. Keying on `entries.isEmpty()` let exactly
            // that case mount unverified, which is what GuestModuleMountVerificationTest caught.
            if (manifestFile(module) == null) {
                // A hand-assembled module — `classes/` dropped in for debugging, per the deploy
                // convention — legitimately has no manifest. Allowed, but never silently: an
                // unpinned classpath the operator forgot about should still announce itself.
                println("[SUBVM] guest module '$module' has no ${GuestModuleLayout.MANIFEST} — mounting UNVERIFIED (${classpath(module).size} roots)")
            } else {
                val v = verify(module)
                check(v.ok) {
                    "guest module '$module' failed verification against ${GuestModuleLayout.MANIFEST} " +
                        "and was NOT mounted:\n  " + v.problems.joinToString("\n  ") +
                        // Which directory was read: the working directory, TRIKESHED_SUBVM_HOME and trikeshed.subvm.home all
                        // choose it, and a run record that only lists jars cannot say which checkout's lib/ was stale.
                        "\nMounted from: ${moduleDir(module)?.absolutePath} (modules root: ${root()?.absolutePath})" +
                        "\nRe-resolve it: ./gradlew -p utils/subvm install${gradleTaskName(module)}"
                }
            }
            // A DEPARTMENT is parented at the module it extends, not at the platform loader, so
            // `camel-mail` resolves MailComponent from its own 4 jars and CamelContext from the
            // spine behind it. Delegation is parent-first, which is also the shape's one limit:
            // the parent cannot see the child, so a CamelContext built in the spine's loader will
            // not find the department's META-INF/services. Build it in the DEPARTMENT's loader —
            // VmSpec.module = "camel-mail" already does exactly that — and both halves resolve.
            // A route needing two departments at once still wants a composed loader over
            // [composedClasspath]; that case is not this one and is deliberately not built.
            val parentModule = manifest(module).parent?.takeIf { moduleDir(it) != null }
            val parentLoader = parentModule?.let { loaderFor(it) } ?: ClassLoader.getPlatformClassLoader()
            URLClassLoader(
                // File.toURI() appends the trailing slash for an existing directory, which is what
                // URLClassLoader needs to treat `classes/` as a directory rather than a jar.
                classpath(module).map { f -> f.toURI().toURL() }.toTypedArray(),
                parentLoader,
            )
        }
    }

    /**
     * The install task's name for a module: `camel-mail` -> `installCamelMail`. Mirrors
     * `gradleName` in `utils/subvm/build.gradle.kts`; a dashed module would otherwise be
     * advertised as `installCamel-mail`, which is not a task anyone can run.
     */
    private fun gradleTaskName(module: String): String =
        module.split('-').filter { it.isNotEmpty() }.joinToString("") { it.replaceFirstChar { c -> c.uppercase() } }

    /** Whether a binary name resolves in this module — the predicate `allowHostClassLookup` wants. */
    fun canResolve(loader: ClassLoader, binaryName: String): Boolean =
        runCatching { Class.forName(binaryName, false, loader) }.isSuccess

    /** The module's manifest as the common shape, or an empty one when absent. */
    fun manifest(module: String): GuestModuleManifest =
        manifestFile(module)?.let { GuestModuleManifest.parse(it.readText(), fallbackModule = module) }
            ?: GuestModuleManifest(module)

    /** Hash what is actually on the mounted classpath, so the pure comparator has something to compare. */
    fun observed(module: String): List<GuestModuleEntry> = jars(module).map { f ->
        GuestModuleEntry(
            f.name,
            f.length(),
            MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { b -> "%02x".format(b) },
        )
    }

    /** Read the bytes here; decide in commonMain. */
    fun verify(module: String): GuestModuleVerification = verifyGuestModule(manifest(module), observed(module))

    internal class MountTable {
        private val lock = Any()
        private val loaders = LinkedHashMap<String, URLClassLoader>()

        /** Completes after [closeAll] has closed every loader; mounts refuse after it. */
        val closed: CompletableJob = Job()

        fun mounted(): List<String> = synchronized(lock) { loaders.keys.sorted() }

        fun loader(module: String, create: () -> URLClassLoader): URLClassLoader = synchronized(lock) {
            check(!closed.isCompleted) {
                "guest module mounts are closed - restart before mounting '$module'"
            }
            loaders[module]?.let { return it }
            val loader = create()
            loaders[module] = loader
            loader
        }

        fun closeAll(): Unit = synchronized(lock) {
            if (closed.isCompleted) return
            val current = loaders.values.toList().asReversed()
            loaders.clear()
            for (loader in current) runCatching { loader.close() }
            closed.complete()
        }
    }
}
