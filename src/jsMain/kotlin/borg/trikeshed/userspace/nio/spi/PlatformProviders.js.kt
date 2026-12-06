package borg.trikeshed.userspace.nio.spi

import borg.trikeshed.context.Synchronization
import borg.trikeshed.userspace.nio.channels.spi.JsChannelOperations
import borg.trikeshed.userspace.nio.channels.spi.JsProcessOperations
import borg.trikeshed.userspace.nio.channels.spi.JsReactorOperations
import borg.trikeshed.userspace.nio.file.spi.JsFileOperations
import borg.trikeshed.userspace.nio.file.spi.JsSystemOperations
import borg.trikeshed.htx.HtxReactorElement
import borg.trikeshed.reactor.StubTlsCodecBackend
import kotlin.coroutines.CoroutineContext

actual fun platformNioProviders(reactorSynchronization: Synchronization): List<CoroutineContext.Element> {
    val channelOperations = JsChannelOperations()
    val tlsBackend = StubTlsCodecBackend()
    return listOf(
    currentNioCapabilityReport(),
    JsFileOperations(),
    JsSystemOperations(),
    channelOperations,
        tlsBackend,
        // fetch() is this host's HTTP wire; the reactor below stays for callers that hold channels.
        borg.trikeshed.htx.HtxFetchRouteService { borg.trikeshed.htx.jsFetch(it) },
        HtxReactorElement(channelOperations = channelOperations, tlsBackend = tlsBackend),
    JsReactorOperations(),
    JsProcessOperations(),
)


}

/** No matrix or encoder backend on this target. */
actual fun platformMatrixProviders(): List<CoroutineContext.Element> = emptyList()
