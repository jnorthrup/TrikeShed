package borg.trikeshed.host

import kotlin.test.Test
import kotlin.test.assertEquals

class ConfigRootsTest {
    @Test
    fun theHierarchyIsClosestFirst() {
        val roots = configRoots(cwd = "/a/b", home = "/home/me").roots.map { it.locator }
        assertEquals(
            listOf(
                "/home/me/.a0lite/config/a/b/.a0lite",
                "/home/me/.a0lite/config/a/.a0lite",
                "/home/me/.a0lite/config/.a0lite",
                "/home/me/.a0lite/app",
            ),
            roots,
        )
    }

    @Test
    fun aTrustedFolderAddsItsOwnRoot() {
        val roots = configRoots(cwd = "/a/b", home = "/home/me", trusted = { it == "/a/b" }).roots.map { it.locator }
        assertEquals(
            listOf(
                "/home/me/.a0lite/config/a/b/.a0lite",
                "/a/b/.a0lite",
                "/home/me/.a0lite/config/a/.a0lite",
                "/home/me/.a0lite/config/.a0lite",
                "/home/me/.a0lite/app",
            ),
            roots,
        )
    }

    @Test
    fun dotsAreSettledAndSaveGoesToTheClosestTrusted() {
        val roots = configRoots(cwd = "/a/./b/../c", home = "/home/me", installation = "/opt/app")
        assertEquals("/home/me/.a0lite/config/a/c/.a0lite", roots.closest()?.locator)
        assertEquals("/opt/app", roots.roots.last().locator)
    }

    @Test
    fun loadingReadsOnlyTrustedRoots() {
        val roots = ConfigRoots(
            listOf(
                ConfigRoot("/a", trusted = true),
                ConfigRoot("/b", trusted = false),
                ConfigRoot("/c", trusted = true),
            ),
        )
        val asked = mutableListOf<String>()
        val settings = roots.load { locator ->
            asked += locator
            when (locator) {
                "/a" -> """{"model": {"name": "a-model"}, "port": 1}"""
                "/c" -> """{"model": {"name": "c-model"}, "host": "x"}"""
                else -> null
            }
        }
        assertEquals(listOf("/a", "/c"), asked)
        assertEquals("a-model", settings.get("model.name")) // the closer root wins
        assertEquals("1", settings.get("port"))
        assertEquals("x", settings.get("host"))
    }
}
