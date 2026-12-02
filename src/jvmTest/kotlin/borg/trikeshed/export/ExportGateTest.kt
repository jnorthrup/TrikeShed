package borg.trikeshed.export

import borg.trikeshed.lcnc.RouteManifest.RouteEntry
import borg.trikeshed.lib.*
import kotlin.test.*

/** The route gate that `check` runs says something: it names a manifest line no wire source serves, and a wire path no manifest line lists. */
class ExportGateTest {
    private val corpus = """
        if (p == "/api/known/thing") serve()
        "/zzz/x" -> serve()
        request.startsWith("/api/prefix") -> serve()
    """.trimIndent()

    @Test fun aManifestLineNoSourceNamesIsUnserved() {
        val manifest = mapOf("W" to listOf(RouteEntry("GET", "/api/known/thing", "named"), RouteEntry("GET", "/api/ghost/thing", "named by no source")))
        assertEquals(listOf("GET /api/ghost/thing"), ExportGate.unserved(corpus, manifest).view.toList())
    }

    @Test fun aContinuationLineNeedsAGuardOnItsFirstSegment() {
        val manifest = mapOf("W" to listOf(RouteEntry("GET", "/api/prefix/…", "guarded by startsWith"), RouteEntry("GET", "/zzz/…", "named, never guarded")))
        assertEquals(listOf("GET /zzz/…"), ExportGate.unserved(corpus, manifest).view.toList())
    }

    @Test fun aWirePathNoManifestLineCoversIsUnlisted() {
        val manifest = mapOf("W" to listOf(RouteEntry("GET", "/api/known/{id}", "a parameter stands for one segment"), RouteEntry("GET", "/api/prefix/…", "a continuation covers any depth")))
        val served = s_[ServedPath("A.kt", 3, "/api/known/x"), ServedPath("B.kt", 9, "/api/known/x/y"), ServedPath("C.kt", 4, "/api/prefix/a/b"), ServedPath("D.kt", 7, "/api/unknown/y")]
        assertEquals(listOf("/api/known/x/y", "/api/unknown/y"), ExportGate.unlisted(served, manifest).view.map { it.path }.toList())
    }
}
