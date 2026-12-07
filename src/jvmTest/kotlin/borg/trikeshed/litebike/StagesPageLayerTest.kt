package borg.trikeshed.litebike

import kotlin.test.*

/**
 * `/stages` (Pachinko). Its page appends the canvas to `#stages` after the launcher form and the status line, and an absolutely
 * positioned canvas with no `z-index` paints over both: at the launcher's rectangle `document.elementFromPoint` answered the
 * canvas, the form of "+ new ball" opened and nothing showed, and the status line was never readable. The form and the line sit
 * above it by the page's own CSS. This pins that the two rules say so; the browser run that found it is in the ledger (S81).
 */
class StagesPageLayerTest {
    private val page: String = checkNotNull(javaClass.classLoader.getResourceAsStream("web/stages.html")) { "web/stages.html is not on the class path" }
        .use { it.readBytes().decodeToString() }

    private fun zIndexOf(selector: String): Int? {
        val at = page.indexOf("$selector{")
        require(at >= 0) { "no rule for $selector in web/stages.html" }
        return Regex("z-index:\\s*(-?\\d+)").find(page.substring(at, page.indexOf('}', at)))?.groupValues?.get(1)?.toInt()
    }

    @Test fun theLauncherFormStandsAboveTheCanvas() {
        val z = zIndexOf("#stages-launch")
        assertTrue(z != null && z >= 1, "#stages-launch has z-index $z: the canvas, appended after it, would paint over the form")
    }

    @Test fun theStatusLineStandsAboveTheCanvas() {
        val z = zIndexOf("#stages-status")
        assertTrue(z != null && z >= 1, "#stages-status has z-index $z: the canvas, appended after it, would paint over the line")
    }

    @Test fun theLauncherIsAboveTheStatusLine() {
        assertTrue((zIndexOf("#stages-launch") ?: 0) > (zIndexOf("#stages-status") ?: 0), "the form opens over the line, as it opens over the machine")
    }
}
