package narchy.spacegraph

import borg.trikeshed.lib.*
import narchy.spacegraph.graphics.spi.DrawItem
import kotlin.test.*

/**
 * The lines of the curator scope over a library written here: one book of one section of 36 statements, and a concept
 * pool of 8 classes of one concept each; the statements read the concepts, 1 for the first, 2 for the second, up to 8 for the eighth.
 */
class CuratorLinesTest {
    private val keys = ArrayList<String>(); private val types = ArrayList<String>(); private val parents = ArrayList<Int>()
    private fun node(key: String, type: String, parent: Int): Int { keys.add(key); types.add(type); parents.add(parent); return keys.size - 1 }

    private fun scope(): CuratorScope {
        val shelf = node("book.curate", "program", -1)
        val book = node("book.curate/a.pdf", "scope", shelf)
        val section = node("book.curate/a.pdf/h", "book.section", book)
        val pool = node("concepts", "program", -1)
        val concepts = (0 until 8).map { k -> node("concepts/C$k/c", "concept", node("concepts/C$k", "scope", pool)) }
        val from = ArrayList<Int>(); val to = ArrayList<Int>()
        for (k in 0 until 8) for (m in 0..k) { from.add(node("book.curate/a.pdf/h/s${from.size}", "book.statement", section)); to.add(concepts[k]) }
        val n = from.size
        val scope = CuratorScope(Viewport(1500, 900))
        scope.drain(mapOf(
            "reset" to true, "epoch" to 1, "now" to 0.0, "head" to n, "nodesFrom" to 0,
            "nodeKeys" to keys, "nodeTypes" to types, "nodeParents" to parents,
            "t" to List(n) { 0.0 }, "kind" to List(n) { CuratorScope.LINK }, "run" to List(n) { 0 },
            "node" to from, "note" to List(n) { "${to[it]}|subject" },
        ), 0.0)
        return scope
    }

    private fun settle(scope: CuratorScope, frames: Int = 200) { var t = 0.0; repeat(frames) { t += 16.0; scope.frame(t) } }
    private fun lines(scope: CuratorScope, prefix: String): Int =
        scope.frame(1e6).items.view.count { it is DrawItem.Path && Regex("$prefix\\d+-\\d").matches(it.entityId) }
    private fun more(scope: CuratorScope): String? =
        scope.frame(1e6).items.view.filterIsInstance<DrawItem.Text>().firstOrNull { it.entityId == "r-more" }?.text

    @Test
    fun theBookInHandDrawsItsFiveStrongestFarCirclesAndCountsTheRest() {
        val scope = scope(); settle(scope)
        val book = scope.nodeOf("book.curate/a.pdf"); val pool = scope.nodeOf("concepts")
        scope.select(book); scope.select(pool); settle(scope)
        scope.hovered = book
        assertEquals(5, lines(scope, "r"), "five of the eight classes' lines")
        assertEquals("+3", more(scope), "the other three, as a number")
    }

    @Test
    fun aCircleWithFewFarCirclesDrawsAllAndCountsNone() {
        val scope = scope(); settle(scope)
        scope.hovered = scope.nodeOf("book.curate/a.pdf")
        assertEquals(1, lines(scope, "r"), "the shut pool is one far circle")
        assertNull(more(scope))
    }

    @Test
    fun theForceLayoutDrawsNoLinkUntilACircleIsInHand() {
        val scope = scope(); settle(scope)
        scope.layout = Layout.FORCE; settle(scope, 400)
        assertEquals(0, lines(scope, "e"), "nothing in hand: no link stands")
        scope.hovered = scope.nodeOf("book.curate/a.pdf")
        assertEquals(1, lines(scope, "e"), "the book's one link, to the pool")
    }
}
