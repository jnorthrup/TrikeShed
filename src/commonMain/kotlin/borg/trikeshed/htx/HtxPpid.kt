package borg.trikeshed.htx

/**
 * SCTP payload protocol identifiers (RFC 9260 §3.3.1) of HTX framings: one HTX message per SCTP message, so the
 * message boundary is the transport's and no reader scans for a length to find it. The low byte names the version:
 * "HTX1" is HTTP/1.1 text.
 */
const val PPID_HTX11: Int = 0x48545831

/**
 * "HTX3": HTTP/3 frames (RFC 9114 §7) on one SCTP stream per request, each message a run of whole frames; the stream
 * stays open for the next message of the same exchange.
 */
const val PPID_HTX3: Int = 0x48545833

/** "HTXE": the last message of a request or a response on its stream, standing where QUIC's FIN would. */
const val PPID_HTX3_END: Int = 0x48545845
