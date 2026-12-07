package borg.trikeshed.ssh

import borg.trikeshed.torrent.PeerAddress
import borg.trikeshed.torrent.TorrentTcpStream
import kotlinx.coroutines.CoroutineScope

/**
 * A direct-tcpip handler that dials the requested target through the peer TCP stack:
 * `ssh -W` and `ssh -L` over [SshServerElement] need nothing else. A failed dial refuses the channel.
 */
fun tcpDirect(scope: CoroutineScope, timeoutMillis: Long = 5_000): SshDirectHandler =
    SshDirectHandler { host, port, _, _ ->
        runCatching { TorrentTcpStream.connect(scope, PeerAddress(host, port), timeoutMillis) }.getOrNull()
    }
