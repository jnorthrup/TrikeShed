package borg.trikeshed.util.oroboros

import borg.trikeshed.sctp.SctpElement
import borg.trikeshed.context.StreamTransport
import borg.trikeshed.lib.OpK
import borg.trikeshed.lib.MetaSeries
import borg.trikeshed.lib.FacetedRow
import borg.trikeshed.lib.j

// docs/gaps/serve.md S41 (open): no caller as of f9f2570dc (grep over src and utils).
sealed class NgSctpGatewayK<out R> : OpK<R>() {
    object GetSctpElement : NgSctpGatewayK<SctpElement>()
}

class NgSctpGateway(
    private val sctpElement: SctpElement
) {
    /** The element as the multi-stream transport: staged pool manifests ride its streams. */
    val transport: StreamTransport get() = sctpElement
    fun facetRow(): FacetedRow<NgSctpGatewayK<*>> {
        return object : FacetedRow<NgSctpGatewayK<*>> {
            override val a: NgSctpGatewayK<*> = NgSctpGatewayK.GetSctpElement
            override val b: (NgSctpGatewayK<*>) -> Any? = { key ->
                when (key) {
                    NgSctpGatewayK.GetSctpElement -> sctpElement
                }
            }
        }
    }
}
