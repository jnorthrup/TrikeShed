package borg.trikeshed.graal.subvm

import borg.trikeshed.vm.GuestModuleEntry
import borg.trikeshed.vm.GuestModuleManifest
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.test.*

/**
 * What mounting a guest module owes its operator: a classpath whose bytes are exactly the ones the manifest names, and, when it is
 * not, a refusal that says which jars differ and which directory was looked at. The shape of the 2026-11-22 refusal (a `lib/` left
 * at CoreNLP 4.5.10 under a manifest that had named 4.6.0 since 2026-11-04) is one of the cases.
 */
class GuestModuleMountVerificationTest {
    @org.junit.jupiter.api.io.TempDir lateinit var root: Path
    private var priorHome: String? = null

    @BeforeTest fun pointTheMountsAtTheTempRoot() {
        priorHome = System.getProperty(GuestModules.HOME_PROPERTY)
        System.setProperty(GuestModules.HOME_PROPERTY, root.toString())
    }

    @AfterTest fun putTheMountsBack() {
        priorHome?.let { System.setProperty(GuestModules.HOME_PROPERTY, it) } ?: System.clearProperty(GuestModules.HOME_PROPERTY)
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun entry(file: String, bytes: ByteArray) = GuestModuleEntry(file, bytes.size.toLong(), sha256(bytes))

    /**
     * A module as `utils/subvm` writes one: `<module>/MANIFEST.tsv` naming [manifested], `<module>/lib/` holding [onDisk].
     * Module names are unique per test because [GuestModules] keeps a mounted loader for a name for the life of the process.
     */
    private fun install(module: String, manifested: Map<String, ByteArray>?, onDisk: Map<String, ByteArray>): File {
        val dir = File(root.toFile(), module).apply { mkdirs() }
        File(dir, "lib").apply { mkdirs() }.let { lib -> onDisk.forEach { (name, bytes) -> File(lib, name).writeBytes(bytes) } }
        manifested?.let { rows ->
            File(dir, "MANIFEST.tsv").writeText(GuestModuleManifest(module, listOf("test:$module:1"), rows.map { (n, b) -> entry(n, b) }).render())
        }
        return dir
    }

    private fun refusal(module: String): String = assertFailsWith<IllegalStateException> { GuestModules.loaderFor(module) }.message.orEmpty()

    @Test fun aModuleWhoseJarsAreExactlyItsManifestMountsOnceAndStays() {
        val jars = mapOf("core-1.0.jar" to "core".encodeToByteArray(), "util-2.0.jar" to "util".encodeToByteArray())
        install("zz-exact", jars, jars)
        val loader = assertNotNull(GuestModules.loaderFor("zz-exact"))
        assertSame(loader, GuestModules.loaderFor("zz-exact"), "mounted once per process")
        assertTrue("zz-exact" in GuestModules.mounted())
        assertEquals(listOf("core-1.0.jar", "util-2.0.jar"), loader.urLs.map { File(it.toURI()).name })
    }

    @Test fun aLibLeftAtOlderVersionsThanItsManifestIsRefusedNamingEveryJarAndTheDirectory() {
        val bytes = { name: String -> name.encodeToByteArray() }
        // 2026-11-22: manifest at stanford-corenlp 4.6.0, lib resolved when the manifest said 4.5.10.
        val manifested = listOf("stanford-corenlp-4.6.0.jar", "stanford-corenlp-4.6.0-models.jar", "joda-time-2.14.0.jar", "threeten-extra-1.5.0.jar", "ejml-core-0.39.jar")
            .associateWith(bytes)
        val onDisk = listOf("stanford-corenlp-4.5.10.jar", "stanford-corenlp-4.5.10-models.jar", "joda-time-2.13.0.jar", "AppleJavaExtensions-1.4.jar", "ejml-core-0.39.jar")
            .associateWith(bytes)
        val dir = install("zz-stale", manifested, onDisk)
        val message = refusal("zz-stale")
        assertTrue("failed verification against MANIFEST.tsv and was NOT mounted" in message, message)
        for (jar in listOf("stanford-corenlp-4.6.0.jar", "stanford-corenlp-4.6.0-models.jar", "joda-time-2.14.0.jar", "threeten-extra-1.5.0.jar"))
            assertTrue("missing: $jar" in message, "$jar in\n$message")
        for (jar in listOf("stanford-corenlp-4.5.10.jar", "stanford-corenlp-4.5.10-models.jar", "joda-time-2.13.0.jar", "AppleJavaExtensions-1.4.jar"))
            assertTrue("unmanifested artifact on the mounted classpath: $jar" in message, "$jar in\n$message")
        assertFalse("ejml-core-0.39.jar" in message, "the jar both sides agree on is not a problem")
        assertTrue("./gradlew -p utils/subvm installZzStale" in message, message)
        assertTrue(dir.absolutePath in message, "the refusal names the directory it looked in, which the run record of 2026-11-22 did not:\n$message")
        assertFalse("zz-stale" in GuestModules.mounted())
    }

    @Test fun aJarWhoseBytesMovedUnderTheSameNameIsRefused() {
        install("zz-drift", mapOf("a.jar" to "one".encodeToByteArray(), "b.jar" to "two".encodeToByteArray()),
            mapOf("a.jar" to "ONE".encodeToByteArray(), "b.jar" to "three-bytes-longer".encodeToByteArray()))
        val message = refusal("zz-drift")
        assertTrue("sha256 drift: a.jar" in message, message)
        assertTrue("size drift: b.jar 18 != 3" in message, message)
    }

    @Test fun aManifestWithNoRowsIsUnverifiableEvenWithJarsBesideIt() {
        install("zz-empty", emptyMap(), mapOf("x.jar" to "x".encodeToByteArray()))
        val message = refusal("zz-empty")
        assertTrue("unverifiable, not verified" in message, message)
    }

    @Test fun aModuleWithNoManifestMountsUnverifiedAndSaysSo() {
        install("zz-bare", null, mapOf("x.jar" to "x".encodeToByteArray()))
        val captured = ByteArrayOutputStream()
        val before = System.out
        System.setOut(PrintStream(captured, true))
        try { assertNotNull(GuestModules.loaderFor("zz-bare")) } finally { System.setOut(before) }
        assertTrue("guest module 'zz-bare' has no MANIFEST.tsv" in captured.toString() && "UNVERIFIED" in captured.toString(), captured.toString())
    }

    @Test fun aRefusedModuleMountsAsSoonAsItsLibIsResolvedWithoutARestart() {
        val wanted = mapOf("core-2.jar" to "core2".encodeToByteArray())
        val dir = install("zz-retry", wanted, mapOf("core-1.jar" to "core1".encodeToByteArray()))
        refusal("zz-retry")
        File(dir, "lib/core-1.jar").delete()
        File(dir, "lib/core-2.jar").writeBytes("core2".encodeToByteArray())
        assertNotNull(GuestModules.loaderFor("zz-retry"), "the refusal was not cached")
    }

    @Test fun verifyReportsTheSameProblemsWithoutMounting() {
        install("zz-audit", mapOf("a.jar" to "a".encodeToByteArray()), mapOf("b.jar" to "b".encodeToByteArray()))
        val verification = GuestModules.verify("zz-audit")
        assertFalse(verification.ok)
        assertEquals(listOf("missing: a.jar", "unmanifested artifact on the mounted classpath: b.jar"), verification.problems)
        assertFalse("zz-audit" in GuestModules.mounted())
    }

    @Test fun aModuleThatIsNotInstalledIsRefusedByTypeAndByName() {
        // The temp root holds nothing: `TikaRuntime.extract` asks for a module that is not there, as `POST /api/graal/ingest` does on a host without Tika.
        val refusal = assertFailsWith<GuestModuleUnavailable> { TikaRuntime.extract(ByteArray(8), name = "a.pdf", module = "zz-camel-mail") }
        assertEquals("zz-camel-mail", refusal.module)
        assertTrue("./gradlew -p utils/subvm installZzCamelMail" in refusal.message!!, refusal.message)
        assertEquals("installCamelMail", GuestModules.installTask("camel-mail"), "a dashed module is not advertised as installCamel-mail")
    }
}
