package borg.trikeshed.landscape

import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** The form encoding of a bookmark against the JDK's, which is what a browser's `URLSearchParams` agrees with on every text: each reads the other's output. */
class LandscapeNavigationFormJvmTest {
    private val parts = listOf("a", "b", " ", "Z", "0", "_", ".", "~", "-", "*", "+", "&", "=", "%", "/", "#", "?", "\"", "é", "€", "中", "😀")

    private fun texts(): List<String> {
        val random = Random(20261203)
        return List(2_000) { buildString { repeat(random.nextInt(0, 12)) { append(parts[random.nextInt(parts.size)]) } } }
    }

    @Test
    fun whatTheJdkEscapesReadsBack() {
        for (text in texts()) assertEquals(text, LandscapeNavigation.formUnescape(URLEncoder.encode(text, Charsets.UTF_8)), "'$text'")
    }

    @Test
    fun whatIsEscapedReadsBackInTheJdk() {
        for (text in texts()) assertEquals(text, URLDecoder.decode(LandscapeNavigation.formEscape(text), Charsets.UTF_8), "'$text'")
    }
}
