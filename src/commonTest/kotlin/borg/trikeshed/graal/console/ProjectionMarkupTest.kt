package borg.trikeshed.graal.console

import kotlin.test.*

/**
 * What the Graal console writes into its page from text a store holds: a document id (a file name is part of it), a markdown
 * file, a hash a reply names. The page sets it as `innerHTML`, so any `<` or any quote that survives ends a tag or an
 * attribute, and the rest of the text is then markup. The tests read the result the way a parser does: a quote-aware reader
 * lists the tags and the attribute names of the string, and the claim is that they are the builder's own and no more.
 */
class ProjectionMarkupTest {
    /** One start tag of a string of HTML: its name and the attributes as (name, value) with the value as the parser reads it. */
    private class Tag(val name: String, val attributes: List<Pair<String, String>>) {
        val names get() = attributes.map { it.first }
        fun value(attribute: String) = attributes.first { it.first == attribute }.second
    }

    private fun decode(text: String) = text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

    private fun tags(html: String): List<Tag> {
        val out = ArrayList<Tag>()
        var i = 0
        while (i < html.length) {
            if (html[i] != '<' || i + 1 >= html.length || !html[i + 1].isLetter()) { i++; continue }
            var j = i + 1
            while (j < html.length && !html[j].isWhitespace() && html[j] != '>' && html[j] != '/') j++
            val name = html.substring(i + 1, j)
            val attributes = ArrayList<Pair<String, String>>()
            while (j < html.length && html[j] != '>') {
                if (html[j].isWhitespace() || html[j] == '/') { j++; continue }
                val start = j
                while (j < html.length && !html[j].isWhitespace() && html[j] != '=' && html[j] != '>') j++
                val attribute = html.substring(start, j)
                var value = ""
                if (j < html.length && html[j] == '=') {
                    j++
                    if (j < html.length && (html[j] == '"' || html[j] == '\'')) {
                        val quote = html[j]; val end = html.indexOf(quote, j + 1).let { if (it < 0) html.length else it }
                        value = decode(html.substring(j + 1, end)); j = end + 1
                    } else {
                        val from = j
                        while (j < html.length && !html[j].isWhitespace() && html[j] != '>') j++
                        value = decode(html.substring(from, j))
                    }
                }
                attributes.add(attribute to value)
            }
            out.add(Tag(name, attributes)); i = j
        }
        return out
    }

    /** Text a store holds that has ended a tag, an attribute, a script string or a markdown link in this console. */
    private val hostile = listOf(
        "<img src=x onerror=window.__p7.push(1)>",
        "a\" data-q7=\"1\" x=\"",
        "a' data-s7='1' y='",
        "a');window.__p7.push(1);('",
        "a&#39;);window.__p7.push(1);(&#39;",
        "a\\",
        "a</td><script>window.__p7.push(1)</script>",
        "a&amp;b < c > d",
    )

    private fun assertOnly(html: String, tagNames: List<String>, attributes: Set<String>, what: String) {
        val read = tags(html)
        assertEquals(tagNames, read.map { it.name }, "$what: tags of $html")
        for (tag in read) assertTrue(attributes.containsAll(tag.names), "$what: <${tag.name}> carries ${tag.names} beyond $attributes in $html")
    }

    @Test fun aLedgerRowOpensTheIdItWasGiven() {
        for ((n, id) in hostile.withIndex()) {
            val row = Projection.ledgerRow(n + 1, id, "12", "340")
            assertOnly(row, listOf("tr", "td", "td", "td", "td"), setOf("style", "data-id", "onclick"), "ledger row")
            val cell = tags(row)[2]
            assertEquals("openDoc(this.dataset.id)", cell.value("onclick"), "the handler holds no id: $row")
            assertEquals(id, cell.value("data-id"), "the handler reads back the id it was given: $row")
        }
    }

    @Test fun aNotionRowOpensTheIdItWasGiven() {
        for (id in hostile) {
            val row = Projection.notionRow(id, id.substringBefore('/'), "12", "3", "4", "50")
            assertOnly(row, listOf("tr", "td", "td", "td", "td", "td", "td"), setOf("style", "data-id", "onclick"), "notion row")
            val tr = tags(row)[0]
            assertEquals("openDoc(this.dataset.id)", tr.value("onclick"), row)
            assertEquals(id, tr.value("data-id"), row)
        }
    }

    @Test fun aTreeSheetRowShowsTheNameAsText() {
        for (name in hostile) {
            val row = Projection.treeSheetRow(7, "    ▸ $name", "1", "2 B", "3%")
            assertOnly(row, listOf("tr", "td", "td", "td", "td"), setOf("style", "onclick"), "tree sheet row")
            assertEquals("flyTo(window._sheetRows[7].node);", tags(row)[1].value("onclick"), row)
        }
        assertTrue(Projection.treeSheetRow(0, "<img src=x>", "1", "2", "3").contains("&lt;img src=x>"), "a name's < is text")
    }

    @Test fun aDagChipAndTheProjectAnywayButtonCarryNoIdInScript() {
        for (id in hostile) {
            assertOnly(Projection.dagChip(3, id, id), listOf("span"), setOf("class", "onclick"), "dag chip")
            val button = Projection.projectAnywayButton(id, "2.0 MiB")
            assertOnly(button, listOf("button"), setOf("style", "data-id", "onclick"), "project anyway")
            val tag = tags(button).single()
            assertEquals(id, tag.value("data-id"), button)
            assertEquals("this.parentElement.textContent='…';projectBytes(this.dataset.id)", tag.value("onclick"), button)
        }
    }

    @Test fun aHashChipKeepsItsValueInOneAttribute() {
        for (hex in hostile) {
            val chip = Projection.chip(hex, hostile.first())
            assertOnly(chip, listOf("span"), setOf("class", "title", "onclick"), "hash chip")
            assertEquals(hex, tags(chip).single().value("title"), chip)
        }
    }

    @Test fun aVmsButtonsReadItsIdBack() {
        for (id in hostile) {
            val buttons = Projection.vmButtons(id)
            assertOnly(buttons, listOf("button", "button"), setOf("class", "data-id", "onclick"), "vm buttons")
            val (eval, revoke) = tags(buttons)
            assertEquals("vmEval(this.dataset.id)", eval.value("onclick"))
            assertEquals("vmRevoke(this.dataset.id)", revoke.value("onclick"))
            assertEquals(id, eval.value("data-id")); assertEquals(id, revoke.value("data-id"))
        }
    }

    @Test fun aVmLogLineAndAPointcutRowAreText() {
        for (text in hostile) {
            assertOnly(Projection.vmLogLine(text, "12:00:00", text, text), listOf("div", "span", "span", "span", "span"), setOf("class", "style"), "vm log line")
            assertOnly(Projection.pointcutRow(text, text, text, text, text, text, text), listOf("tr", "td", "td", "td", "td", "td"), emptySet(), "pointcut row")
        }
        assertEquals(listOf("class"), tags(Projection.vmLogLine("a\" onclick=\"x", "t", "i", "d")).first().names, "a kind cannot add an attribute to the line")
    }

    @Test fun aZoomRepresentativeLinksToBytesOnlyWhenTheAddressIsSafe() {
        for (id in hostile) {
            assertOnly(Projection.zoomRepresentative(id, id, "/_cas/sha256:abc"), listOf("div", "span", "span", "a"), setOf("style", "class", "title", "onclick", "href", "target", "rel"), "zoom row")
            assertEquals(id, tags(Projection.zoomRepresentative(id, null, "/_cas/x")).first { it.name == "span" }.value("title"))
        }
        assertEquals("/_cas/sha256:a\"b", tags(Projection.zoomRepresentative("i", null, "/_cas/sha256:a\"b")).single { it.name == "a" }.value("href"))
        for (cas in listOf("javascript:window.__p7.push(1)", "JaVaScRiPt:1", "//evil.example/x", "/\\evil.example/x", "data:text/html,x", "")) {
            assertTrue(tags(Projection.zoomRepresentative("i", null, cas)).none { it.name == "a" }, "no link to $cas")
        }
    }

    @Test fun aMarkdownLinkEndsNoAttributeAndRunsNoScript() {
        val attack = Projection.mdView("[dq](http://x\" onmouseover=\"window.__p7.push(1) y=\")\n\n[js](javascript:window.__p7.push(1))\n\n<img src=x onerror=window.__p7.push(1)>")
        assertTrue(tags(attack).none { it.name == "img" || it.name == "script" }, "raw html in markdown stays text: $attack")
        for (a in tags(attack).filter { it.name == "a" }) assertTrue(setOf("href", "target", "rel").containsAll(a.names), "an anchor of the markdown carries ${a.names}: $attack")
        assertTrue(tags(attack).none { it.name == "a" && it.value("href").startsWith("javascript", ignoreCase = true) }, "javascript: is no anchor: $attack")
        val link = tags(Projection.mdView("[dq](http://x\" onmouseover=\"y)")).single { it.name == "a" }
        assertEquals("http://x\" onmouseover=\"y", link.value("href"), "the quote stayed inside the one href")
    }

    @Test fun aMarkdownLinkToAnOriginPathOrFragmentStaysALink() {
        for (url in listOf("https://example.com/a?b=1&c=2", "http://example.com", "/docs/a.md", "#top")) {
            val a = tags(Projection.mdView("see [here]($url) now")).single { it.name == "a" }
            assertEquals(url, a.value("href"))
        }
        for (url in listOf("//evil.example/x", "/\\evil.example/x", "mailto:a@b", "ftp://x/y", "vbscript:x")) {
            assertTrue(tags(Projection.mdView("[x]($url)")).none { it.name == "a" }, "$url is not a link")
        }
        assertTrue(Projection.mdView("[x](/a)").contains(">x</a>"), "the label is the link's text")
    }

    private val endpointAttributes = setOf("style", "href", "target", "rel", "type", "checked", "disabled", "data-uname", "data-flag", "data-del")

    /** The KeyMux dialog of Panels and Harness (ledger row S90): a user declares an endpoint with any text, and discovery fills in a provider's model ids. */
    @Test fun anEndpointRowShowsWhatTheStoreHoldsAsText() {
        for (text in hostile) for (user in listOf(false, true)) {
            val row = Projection.endpointRow(text, "http://127.0.0.1:9/$text", text, text, user, keyPresent = true, discovered = true, enabled = true, preferred = false)
            val expected = listOf("div", "b", "a", "label", "input", "label", "input", "span") + if (user) listOf("s") else emptyList()
            assertOnly(row, expected, endpointAttributes, if (user) "user endpoint row" else "built-in endpoint row")
        }
        assertTrue(Projection.endpointRow("n", "http://a", "<img src=x>", "E", false, false, false, true, false).contains("&lt;img src=x>"), "a model's < is text")
    }

    @Test fun aUserEndpointIsReadBackByItsName() {
        for (name in hostile) {
            val row = Projection.endpointRow(name, "http://x.example", "m", "", user = true, keyPresent = false, discovered = false, enabled = true, preferred = false)
            val read = tags(row)
            assertEquals(name, read.first { it.name == "div" }.value("data-uname"), row)
            assertEquals(name, read.first { it.name == "s" }.value("data-del"), row)
        }
    }

    @Test fun anEndpointAddressIsALinkOnlyWhenItIsHttpAPathOrAFragment() {
        val quoted = tags(Projection.endpointRow("n", "http://x\" onmouseover=\"y", "m", "", false, false, false, true, false)).single { it.name == "a" }
        assertEquals(listOf("href", "target", "rel", "style"), quoted.names, "an address cannot add an attribute to its link")
        assertEquals("http://x\" onmouseover=\"y", quoted.value("href"), "the quote stayed inside the one href")
        for (base in listOf("javascript:window.__p7.push(1)", "JaVaScRiPt:1", "//evil.example/x", "/\\evil.example/x", "data:text/html,x", "")) {
            val row = Projection.endpointRow("n", base, "m", "", false, false, false, true, false)
            assertTrue(tags(row).none { it.name == "a" }, "no link to $base: $row")
        }
    }
}
