package borg.trikeshed.lcnc

import borg.trikeshed.graal.subvm.GuestModules
import borg.trikeshed.vm.VmHost
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.*

/** A vm lego refused for a guest module this host lacks names the Gradle task that installs it, the one `utils/subvm` registers. */
class SubVmLegoModuleHintTest {
    @Test fun aDashedModuleIsAdvertisedByTheTaskThatInstallsIt() = runBlocking {
        val noModules = Files.createTempDirectory("subvm-none").toFile()
        val before = System.getProperty(GuestModules.HOME_PROPERTY)
        System.setProperty(GuestModules.HOME_PROPERTY, noModules.path)
        try {
            val refusal = assertFailsWith<IllegalStateException> {
                SubVmLegos.graalce(VmHost.NONE).run(
                    LcncNode("hint", SubVmLegos.GRAALCE, mapOf("module" to "camel-mail", "source" to "1")),
                    emptyMap(),
                )
            }
            assertTrue("./gradlew -p utils/subvm installCamelMail" in refusal.message!!, refusal.message)
        } finally {
            if (before == null) System.clearProperty(GuestModules.HOME_PROPERTY) else System.setProperty(GuestModules.HOME_PROPERTY, before)
            noModules.deleteRecursively()
        }
    }
}
