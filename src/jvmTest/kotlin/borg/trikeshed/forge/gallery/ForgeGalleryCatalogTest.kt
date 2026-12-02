package borg.trikeshed.forge.gallery

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The gallery catalog is the support matrix the browser blackboard and the JVM printer both render, so what it says about a widget is read as
 * fact: an id is `<section>.<name>` and names one widget, a preview token names one renderer, and an API signature that says `class X` or
 * `object X` names a type that exists. (The catalog's `cas.blob` row named `IndexedAttachmentStore`, which no file of the repository declares;
 * the blob store is `CasStore`.) The declarations are read from the source tree, as a test that reads repository files does, from the worktree root.
 */
class ForgeGalleryCatalogTest {
    private val widgets = ForgeGalleryCatalog.widgets()

    @Test fun aWidgetHasOneIdOneRendererAndItsSectionsName() {
        assertEquals(emptySet(), widgets.groupBy { it.id }.filterValues { it.size > 1 }.keys, "ids that name two widgets")
        assertEquals(emptySet(), widgets.groupBy { it.previewToken }.filterValues { it.size > 1 }.keys, "preview tokens shared by two widgets")
        assertEquals(emptyList(), widgets.filter { !it.id.startsWith(it.section.name.lowercase() + ".") }.map { it.id }, "ids outside their section")
        assertEquals(emptyList(), widgets.filter { it.name.isBlank() || it.synopsis.isBlank() || it.supportTargets.isEmpty() }.map { it.id })
        assertEquals(widgets.size, ForgeGallerySection.entries.sumOf { ForgeGalleryCatalog.bySection(it).size })
        assertEquals(widgets.first().id, ForgeGalleryCatalog.find(widgets.first().id)?.id)
    }

    @Test fun everyTypeAnApiSignatureNamesIsDeclared() {
        val root = File("src")
        assertTrue(root.isDirectory, "run from the worktree root")
        val declaration = Regex("""\b(?:class|object|interface|typealias)\s+([A-Z][A-Za-z0-9_]*)""")
        val declared = HashSet<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" && !it.path.contains("/gallery/ForgeGalleryCatalog") }
            .forEach { file -> declaration.findAll(file.readText()).forEach { declared += it.groupValues[1] } }
        val named = Regex("""\b(?:class|object|interface)\s+([A-Z][A-Za-z0-9_]*)""")
        val missing = widgets.flatMap { w -> named.findAll(w.apiSignature.orEmpty()).map { w.id to it.groupValues[1] }.toList() }
            .filter { (_, type) -> type !in declared }
        assertEquals(emptyList(), missing, "signatures that name a type declared nowhere in src")
    }
}
