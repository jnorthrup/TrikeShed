package borg.trikeshed.landscape

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The form encoding of the hash a view is bookmarked by (`GroundCamera.hashOf` writes `path=` through it): `application/x-www-form-urlencoded`
 * over UTF-8, the text `URLSearchParams` writes and reads, so a name outside ASCII must be escaped by its UTF-8 bytes and read back.
 */
class LandscapeNavigationFormTest {
    @Test
    fun aCharacterOutsideAsciiIsEscapedByItsUtf8Bytes() {
        assertEquals("%E2%82%AC", LandscapeNavigation.formEscape("€"))
        assertEquals("%C3%B6", LandscapeNavigation.formEscape("ö"))
        assertEquals("%F0%9F%98%80", LandscapeNavigation.formEscape("😀"))
        assertEquals("a+b%2Fc%3Dd%25%26%2B", LandscapeNavigation.formEscape("a b/c=d%&+"))
    }

    @Test
    fun aCharacterOutsideAsciiThatIsNotEscapedReadsAsItself() {
        assertEquals("€", LandscapeNavigation.formUnescape("€"))
        assertEquals("😀+€", LandscapeNavigation.formUnescape("😀%2B€"))
        assertEquals("€", LandscapeNavigation.formUnescape("%E2%82%AC"))
    }

    @Test
    fun whatIsEscapedReadsBackAndIsAscii() {
        val random = Random(20261202)
        val parts = listOf("a", "b", " ", "Z", "0", "_", ".", "~", "-", "*", "+", "&", "=", "%", "/", "#", "?", "\"", "é", "€", "中", "😀")
        repeat(2_000) {
            val text = buildString { repeat(random.nextInt(0, 12)) { append(parts[random.nextInt(parts.size)]) } }
            val escaped = LandscapeNavigation.formEscape(text)
            assertTrue(escaped.all { it.code < 128 }, "escaped text of '$text' is ASCII: $escaped")
            assertEquals(text, LandscapeNavigation.formUnescape(escaped), "'$text' through '$escaped'")
        }
    }
}
