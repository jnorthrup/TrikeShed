package borg.trikeshed.ssh

import borg.trikeshed.lib.*

/** What a client offers in RFC 4252: a password or a key that signs. */
sealed interface SshCredential {
    class Password(val secret: String) : SshCredential
    class Key(val signer: SshSigner) : SshCredential
}

/** What a server consults in RFC 4252: which methods it takes and whether a password or a public key is acceptable for a user. */
interface SshAuthenticator {
    val methods: List<String> get() = _l["publickey", "password"]
    suspend fun password(user: String, password: String): Boolean = false

    /** True when [key] is authorized for [user]; the library has not yet checked a signature when it asks. */
    suspend fun publicKey(user: String, key: SshPublicKey): Boolean = false
}

/** RFC 4252 8, the data a publickey signature covers. */
fun SshTransport.signedAuthentication(user: String, algorithm: String, blob: ByteArray): ByteArray =
    SshWriter().string(sessionId).byte(SshMessageNumber.USERAUTH_REQUEST.code).string(user).string("ssh-connection")
        .string("publickey").boolean(true).string(algorithm).string(blob).bytes()

/** The next authentication reply, past banners and RFC 8308 EXT_INFO. */
suspend fun SshTransport.receiveAuthentication(): ByteArray {
    while (true) {
        val packet = receive()
        if (packet[0].toInt() != SshMessageNumber.USERAUTH_BANNER.code && packet[0].toInt() != SshMessageNumber.EXT_INFO.code) return packet
    }
}

/** RFC 4252 client: the ssh-userauth service, then each credential in order until one succeeds. */
suspend fun SshTransport.authenticate(user: String, credentials: List<SshCredential>) {
    send(SshWriter().byte(SshMessageNumber.SERVICE_REQUEST.code).string("ssh-userauth").bytes())
    val accept = receiveAuthentication()
    if (accept[0].toInt() != SshMessageNumber.SERVICE_ACCEPT.code) throw SshException(SshDisconnectReason.SERVICE_NOT_AVAILABLE, "server refused ssh-userauth")
    for (credential in credentials) {
        val request = SshWriter().byte(SshMessageNumber.USERAUTH_REQUEST.code).string(user).string("ssh-connection")
        when (credential) {
            is SshCredential.Password -> request.string("password").boolean(false).string(credential.secret)
            is SshCredential.Key -> {
                val algorithm = credential.signer.algorithms.first()
                val blob = credential.signer.publicKey.blob
                request.string("publickey").boolean(true).string(algorithm).string(blob)
                    .string(credential.signer.sign(signedAuthentication(user, algorithm, blob), algorithm))
            }
        }
        send(request.bytes())
        val reply = receiveAuthentication()
        when (reply[0].toInt()) {
            SshMessageNumber.USERAUTH_SUCCESS.code -> return
            SshMessageNumber.USERAUTH_FAILURE.code -> Unit
            else -> throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "unexpected message ${reply[0]} during authentication")
        }
    }
    throw SshException(SshDisconnectReason.NO_MORE_AUTH_METHODS_AVAILABLE, "authentication failed")
}

/** RFC 4252 server: serves ssh-userauth until a request succeeds and returns the user; [attempts] refused requests end the connection. */
suspend fun SshTransport.serveAuthentication(authenticator: SshAuthenticator, attempts: Int = 6): String {
    val service = receive()
    if (service[0].toInt() != SshMessageNumber.SERVICE_REQUEST.code || SshReader(service, 1).text() != "ssh-userauth")
        throw SshException(SshDisconnectReason.SERVICE_NOT_AVAILABLE, "expected the ssh-userauth service")
    send(SshWriter().byte(SshMessageNumber.SERVICE_ACCEPT.code).string("ssh-userauth").bytes())
    var refused = 0
    while (true) {
        val packet = receive()
        if (packet[0].toInt() != SshMessageNumber.USERAUTH_REQUEST.code) throw SshException(SshDisconnectReason.PROTOCOL_ERROR, "expected USERAUTH_REQUEST")
        val r = SshReader(packet, 1)
        val user = r.text()
        if (r.text() != "ssh-connection") throw SshException(SshDisconnectReason.SERVICE_NOT_AVAILABLE, "only ssh-connection follows authentication")
        val method = r.text()
        var accepted = false
        if (method in authenticator.methods) when (method) {
            "password" -> {
                val change = r.boolean()
                accepted = !change && authenticator.password(user, r.text())
            }
            "publickey" -> {
                val signed = r.boolean()
                val algorithm = r.text()
                val blob = r.string()
                val key = SshPublicKey(blob)
                if (algorithm in SshAlgorithms.hostKey && authenticator.publicKey(user, key)) {
                    if (!signed) {
                        send(SshWriter().byte(SshMessageNumber.USERAUTH_PK_OK.code).string(algorithm).string(blob).bytes())
                        continue
                    }
                    val signature = r.string()
                    accepted = SshReader(signature).text() == algorithm && key.verify(signedAuthentication(user, algorithm, blob), signature)
                }
            }
        }
        if (accepted) {
            send(_a[SshMessageNumber.USERAUTH_SUCCESS.code.toByte()])
            return user
        }
        if (method != "none" && ++refused >= attempts) throw SshException(SshDisconnectReason.NO_MORE_AUTH_METHODS_AVAILABLE, "too many authentication failures")
        send(SshWriter().byte(SshMessageNumber.USERAUTH_FAILURE.code).nameList(authenticator.methods).boolean(false).bytes())
    }
}
