package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConfigTest {
    private val global = ConfigRoot("/global", values = mapOf("model" to "g", "ui" to "plain", "x" to "gx"))
    private val project = ConfigRoot("/project", values = mapOf("model" to "p"))
    private val untrusted = ConfigRoot("/untrusted", trusted = false, values = mapOf("model" to "u", "secret" to "s"))

    @Test
    fun theClosestRootWinsPerKey() {
        val settings = ConfigRoots(listOf(project, global)).settings()
        assertEquals("p", settings.get("model"))
        assertEquals("plain", settings.get("ui"))
        assertEquals("gx", settings.get("x"))
    }

    @Test
    fun anUntrustedRootIsNotRead() {
        val settings = ConfigRoots(listOf(untrusted, global)).settings()
        assertEquals("g", settings.get("model"))
        assertNull(settings.get("secret"))
    }

    @Test
    fun closestIsTheFirstTrustedRoot() {
        assertEquals(project, ConfigRoots(listOf(project, global)).closest())
        assertEquals(global, ConfigRoots(listOf(untrusted, global)).closest())
    }
}
