package borg.trikeshed.litebike

import java.net.InetAddress

/**
 * Where the daemon's listeners bind. A listener serves whoever can reach it, and the daemon runs programs, starts terminals and
 * answers psql with no password: with nothing named it is reachable from the machine itself only. Another machine reaches it by
 * the operator's word, `OROBOROS_BIND=0.0.0.0` (every interface) or one local address, or through an ssh tunnel to the loopback
 * (`oroboros-launch --ssh HOST` runs on the host and attaches there).
 */
object ListenAddress {
    const val ENV = "OROBOROS_BIND"
    const val LOOPBACK = "127.0.0.1"

    /** [requested] when it names an address, else the loopback. */
    fun of(requested: String? = System.getenv(ENV)): String = requested?.trim()?.takeIf { it.isNotEmpty() } ?: LOOPBACK

    /** True when [host] names this machine's own loopback, which no other machine can reach. A host that does not resolve is not. */
    fun isLoopback(host: String): Boolean = runCatching { InetAddress.getByName(host).isLoopbackAddress }.getOrDefault(false)

    /** [host] and [port] as a listener names an address: an IPv6 literal in brackets. */
    fun socket(host: String, port: Int): String = if (':' in host) "[$host]:$port" else "$host:$port"
}
