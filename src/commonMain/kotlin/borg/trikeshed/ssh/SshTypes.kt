package borg.trikeshed.ssh

import borg.trikeshed.context.nuid.Capability
import borg.trikeshed.context.nuid.Subnet
import kotlin.jvm.JvmInline

/**
 * SSH Protocol Numbers per RFC 4250 / RFC 4251 / RFC 4253 / RFC 4252 / RFC 4254 / RFC 8308.
 */
enum class SshMessageNumber(val code: Int) {
    DISCONNECT(1),
    IGNORE(2),
    UNIMPLEMENTED(3),
    DEBUG(4),
    SERVICE_REQUEST(5),
    SERVICE_ACCEPT(6),
    EXT_INFO(7),
    KEXINIT(20),
    NEWKEYS(21),
    KEX_ECDH_INIT(30),
    KEX_ECDH_REPLY(31),
    USERAUTH_REQUEST(50),
    USERAUTH_FAILURE(51),
    USERAUTH_SUCCESS(52),
    USERAUTH_BANNER(53),
    USERAUTH_PK_OK(60),
    GLOBAL_REQUEST(80),
    REQUEST_SUCCESS(81),
    REQUEST_FAILURE(82),
    CHANNEL_OPEN(90),
    CHANNEL_OPEN_CONFIRMATION(91),
    CHANNEL_OPEN_FAILURE(92),
    CHANNEL_WINDOW_ADJUST(93),
    CHANNEL_DATA(94),
    CHANNEL_EXTENDED_DATA(95),
    CHANNEL_EOF(96),
    CHANNEL_CLOSE(97),
    CHANNEL_REQUEST(98),
    CHANNEL_SUCCESS(99),
    CHANNEL_FAILURE(100);

    companion object {
        fun fromCode(code: Int): SshMessageNumber? = entries.firstOrNull { it.code == code }
    }
}

/** RFC 4253 11.1 disconnect reason codes. */
object SshDisconnectReason {
    const val PROTOCOL_ERROR = 2
    const val KEY_EXCHANGE_FAILED = 3
    const val MAC_ERROR = 5
    const val SERVICE_NOT_AVAILABLE = 7
    const val HOST_KEY_NOT_VERIFIABLE = 9
    const val CONNECTION_LOST = 10
    const val BY_APPLICATION = 11
    const val NO_MORE_AUTH_METHODS_AVAILABLE = 14
}

/** RFC 4254 5.1 channel open failure reason codes. */
object SshOpenFailure {
    const val ADMINISTRATIVELY_PROHIBITED = 1
    const val CONNECT_FAILED = 2
    const val UNKNOWN_CHANNEL_TYPE = 3
    const val RESOURCE_SHORTAGE = 4
}

/** The connection ended: a protocol violation, a refused key, a failed authentication or a DISCONNECT from the peer. */
class SshException(val reason: Int, message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Concentric SSH zero-cost value types and capabilities.
 */
@JvmInline
value class SshChannelId(val id: Int)

@JvmInline
value class SshSequenceNumber(val seq: Int) {
    inline fun next(): SshSequenceNumber = SshSequenceNumber(seq + 1)
}

/**
 * Capability for concentric SSH invocation within TrikeShed NUID routing.
 */
typealias SshCapability = Capability.Ssh

/**
 * Concentric boundary scope for SSH operations.
 */
data class SshScope(
    val subnet: Subnet,
    val capability: SshCapability,
)
