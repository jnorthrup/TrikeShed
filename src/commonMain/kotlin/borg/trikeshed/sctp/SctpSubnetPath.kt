package borg.trikeshed.sctp

import borg.trikeshed.context.nuid.Subnet
import borg.trikeshed.context.nuid.contains
import borg.trikeshed.lib.Series
import borg.trikeshed.lib.get
import borg.trikeshed.lib.size

/** One multi-homing path and the concentric scope it serves: a peer at [subnet] is reached by it. */
data class SctpSubnetPath(val subnet: Subnet, val address: String)

/**
 * The path for a peer at [scope]: among the paths whose scope contains it, the innermost scope wins
 * (the most specific route); ties keep declaration order. Null when no path covers the scope.
 */
fun Series<SctpSubnetPath>.pathFor(scope: Subnet): SctpSubnetPath? {
    var best: SctpSubnetPath? = null
    for (i in 0 until size) {
        val candidate = this[i]
        if (!(candidate.subnet contains scope)) continue
        if (best == null || candidate.subnet.level > best.subnet.level) best = candidate
    }
    return best
}
