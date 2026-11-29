package borg.trikeshed.agent.modelmux

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.*

/** Model egress is admitted only when nothing prohibits it: either switch, a malformed switch, or a parent context. */
class AirgapTest {
    @Test fun eitherSwitchProhibitsEgressWhateverTheOtherSays() {
        assertFalse(Airgap.configured(null, null))
        for (off in listOf("false", "0", "no", "off", " FALSE ")) {
            assertFalse(Airgap.configured(off, off))
            assertTrue(Airgap.configured("true", off))
            assertTrue(Airgap.configured(off, "1"))
        }
    }

    @Test fun aMalformedOrEmptySwitchFailsClosed() {
        for (on in listOf("true", "1", "yes", "on", " TRUE ", "", "flase")) {
            assertTrue(Airgap.configured(on, null))
            assertTrue(Airgap.configured(null, on))
        }
    }

    @Test fun aContextThatSaysEnabledProhibitsRemoteCallsAndOneThatSaysNotAddsNothing() = runTest {
        withContext(Airgap(enabled = true)) {
            assertTrue(Airgap.active())
            assertFailsWith<Airgap.Rejection> { Airgap.requireRemote() }
        }
        withContext(Airgap(enabled = false)) { assertEquals(Airgap.configured(), Airgap.active()) }
    }
}
