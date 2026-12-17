package borg.trikeshed.ssh

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The engine's boundary, as a test: the SSH sources are suspend functions (continuations) over the userspace NIO
 * facade, with no platform IO, no threads of their own and no blocking bridge.
 */
class SshEngineBoundaryTest {
    val forbidden = Regex(
        """^\s*import\s+(java\.|javax\.|kotlin\.concurrent\.)|^\s*import\s+[^\n]*\.Thread$|runBlocking|Thread\.sleep|Dispatchers\.""",
        RegexOption.MULTILINE,
    )

    @Test fun theEngineUsesOnlyUserspaceNioAndContinuations() {
        val sources = File("src/commonMain/kotlin/borg/trikeshed/ssh").listFiles { file -> file.extension == "kt" }.orEmpty()
        assertEquals(true, sources.size >= 10, "expected the SSH engine sources, found ${sources.size}")
        for (file in sources) {
            val hit = forbidden.find(file.readText())
            assertNull(hit, "${file.name} leaves the boundary: ${hit?.value?.trim()}")
        }
    }
}
