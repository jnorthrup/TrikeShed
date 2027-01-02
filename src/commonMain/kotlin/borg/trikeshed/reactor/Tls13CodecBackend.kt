package borg.trikeshed.reactor

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.file.spi.FileOperations
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * [TlsCodecBackend] over [Tls13Client] and [Tls13Server], the codec of targets without a platform TLS engine: connections by
 * connection ordinal. A client verifies the server certificate against the PEM certificates of [TlsConfig.trustStore] (read
 * through [fileOperations]) or else [TLS_SERVER_ROOTS], its name checked when [TlsConfig.hostnameVerification]; a server's
 * identity is the PEM files of [TlsConfig.certificateFile] and [TlsConfig.privateKeyFile]. Flow state and frames are the JVM
 * backend's; a fatal alert surfaces as a thrown [TlsAlert].
 */
class Tls13CodecBackend(val fileOperations: FileOperations? = null) : TlsCodecBackend {
    val endpoints = HashMap<Long, Tls13Endpoint>()
    val mutex = Mutex()

    fun read(path: String): String = requireNotNull(fileOperations) { "TlsConfig names $path and needs FileOperations" }.readString(path)

    fun cipherSuites(config: TlsConfig): List<TlsCipherSuite> = config.cipherSuites.toList().filter { it.codePoint != null }

    fun groups(config: TlsConfig): List<TlsSupportedGroup> = config.supportedGroups.toList().filter { it.codePoint != null }

    fun protocolNames(config: TlsConfig): List<String> = config.alpnProtocols.toList().map { it.protocolName }

    fun endpoint(config: TlsConfig, route: TlsRoute): Tls13Endpoint {
        if (config.protocols.view.none { it == TlsProtocol.TLS13 }) TODO("TLS 1.2")
        if (route.a == TlsRole.SERVER) {
            val certificate = requireNotNull(config.certificateFile) { "a TLS server needs TlsConfig.certificateFile" }
            val privateKey = requireNotNull(config.privateKeyFile) { "a TLS server needs TlsConfig.privateKeyFile" }
            if (config.privateKeyPassword != null) TODO("encrypted private key")
            return server(config, TlsIdentity.pem(read(certificate), read(privateKey)))
        }
        if (config.certificateFile != null) TODO("TLS 1.3 client certificate")
        return Tls13Client(
            serverName = route.b.a,
            verifyName = config.hostnameVerification,
            anchors = config.trustStore?.let { path -> pemCertificates(read(path)).map { TrustAnchor.of(it) }.toTypedArray().toSeries() } ?: TLS_SERVER_ROOTS,
            cipherSuites = cipherSuites(config),
            groups = groups(config),
            applicationProtocols = protocolNames(config),
            time = { kotlinx.datetime.Clock.System.now().epochSeconds },
        )
    }

    fun server(config: TlsConfig, identity: TlsIdentity): Tls13Server {
        if (config.clientAuth != ClientAuth.NONE) TODO("TLS 1.3 client certificate request")
        return Tls13Server(identity, cipherSuites(config), groups(config), protocolNames(config))
    }

    override fun recordSession(config: TlsConfig, route: TlsRoute): TlsRecordSession = Tls13RecordSession(endpoint(config, route))

    fun lifecycle(endpoint: Tls13Endpoint): TlsConnectionState = when {
        endpoint.closed -> TlsConnectionState.CLOSED
        endpoint.connected -> TlsConnectionState.OPEN
        else -> TlsConnectionState.NEGOTIATING
    }

    fun frames(vararg frames: TlsChannelFrame?): TlsFrames {
        val present = frames.filterNotNull()
        return if (present.isEmpty()) emptyTlsFrames() else tlsFrames(*present.toTypedArray())
    }

    fun drain(parts: ArrayList<ByteArray>): ByteArray = Tls13Endpoint.concat(parts).also { parts.clear() }

    override suspend fun handshake(config: TlsConfig, state: TlsFlowState): TlsCodecResult {
        val endpoint = endpoint(config, state.route)
        mutex.withLock { endpoints[state.connectionOrdinal] = endpoint }
        val hello = (endpoint as? Tls13Client)?.clientHello() ?: ByteArray(0)
        val next = state.copy(lifecycle = lifecycle(endpoint), session = null, pendingUpstreamCiphertext = ByteSeries(hello))
        return TlsCodecResult(
            next,
            frames(
                TlsChannelFrame(route = state.route, stage = TlsFlowStage.HANDSHAKE),
                hello.takeIf { it.isNotEmpty() }?.let { TlsChannelFrame(route = state.route, stage = TlsFlowStage.UPSTREAM_CIPHERTEXT, payload = ByteSeries(it)) },
            ),
        )
    }

    override suspend fun upstream(config: TlsConfig, state: TlsFlowState, payload: TlsPayload): TlsCodecResult {
        val endpoint = mutex.withLock { endpoints[state.connectionOrdinal] }
        check(endpoint != null && endpoint.connected) {
            "TLS handshake not complete for ${state.route.b.a}:${state.route.b.b}"
        }
        val plaintext = payload.toArray()
        val ciphertext = endpoint.seal(plaintext)
        val session = endpoint.session ?: state.session
        val next = state.copy(
            lifecycle = lifecycle(endpoint),
            session = session,
            pendingUpstreamPlaintext = ByteSeries(plaintext),
            pendingUpstreamCiphertext = ByteSeries(ciphertext),
        )
        return TlsCodecResult(
            next,
            frames(
                plaintext.takeIf { it.isNotEmpty() }?.let {
                    TlsChannelFrame(route = state.route, stage = TlsFlowStage.UPSTREAM_PLAINTEXT, payload = ByteSeries(it), session = session)
                },
                ciphertext.takeIf { it.isNotEmpty() }?.let {
                    TlsChannelFrame(route = state.route, stage = TlsFlowStage.UPSTREAM_CIPHERTEXT, payload = ByteSeries(it), session = session)
                },
            ),
        )
    }

    override suspend fun downstream(config: TlsConfig, state: TlsFlowState, payload: TlsPayload): TlsCodecResult {
        val endpoint = checkNotNull(mutex.withLock { endpoints[state.connectionOrdinal] }) {
            "TLS handshake not begun for ${state.route.b.a}:${state.route.b.b}"
        }
        val incoming = payload.toArray()
        val combined = state.pendingDownstreamCiphertext.toArray() + incoming
        val consumed = endpoint.receive(combined)
        val outbound = drain(endpoint.outgoing)
        val plaintext = drain(endpoint.applicationData)
        val session = endpoint.session ?: state.session
        val next = state.copy(
            lifecycle = lifecycle(endpoint),
            session = session,
            pendingUpstreamCiphertext = ByteSeries(outbound),
            pendingDownstreamCiphertext = ByteSeries(combined.copyOfRange(consumed, combined.size)),
            pendingDownstreamPlaintext = ByteSeries(plaintext),
        )
        return TlsCodecResult(
            next,
            frames(
                incoming.takeIf { it.isNotEmpty() }?.let {
                    TlsChannelFrame(route = state.route, stage = TlsFlowStage.DOWNSTREAM_CIPHERTEXT, payload = ByteSeries(it), session = session)
                },
                (state.lifecycle != next.lifecycle || state.session == null && session != null).takeIf { it }?.let {
                    TlsChannelFrame(route = state.route, stage = TlsFlowStage.HANDSHAKE, session = session)
                },
                outbound.takeIf { it.isNotEmpty() }?.let {
                    TlsChannelFrame(route = state.route, stage = TlsFlowStage.UPSTREAM_CIPHERTEXT, payload = ByteSeries(it), session = session)
                },
                plaintext.takeIf { it.isNotEmpty() }?.let {
                    TlsChannelFrame(route = state.route, stage = TlsFlowStage.DOWNSTREAM_PLAINTEXT, payload = ByteSeries(it), session = session)
                },
            ),
        )
    }

    override suspend fun close(config: TlsConfig, state: TlsFlowState): TlsCodecResult {
        val endpoint = mutex.withLock { endpoints.remove(state.connectionOrdinal) }
        val ciphertext = endpoint?.closeNotify() ?: ByteArray(0)
        val session = endpoint?.session ?: state.session
        val next = state.copy(lifecycle = TlsConnectionState.CLOSED, session = session, pendingUpstreamCiphertext = ByteSeries(ciphertext))
        return TlsCodecResult(
            next,
            frames(TlsChannelFrame(route = state.route, stage = TlsFlowStage.CLOSE_NOTIFY, payload = ByteSeries(ciphertext), session = session)),
        )
    }
}
