package borg.trikeshed.reactor

import borg.trikeshed.lib.*
import kotlin.test.*

/** [Tls13Server] against [Tls13Client] in memory, and what a [KeyAuthority] issues against the verifier a client has. */
class Tls13ServerTest {
    val now = 1_800_000_000L
    val authority = KeyAuthority.generate("test authority", time = { now })
    val names = s_["legion.test", "*.ring.test", "127.0.0.1", "::1"]
    val suites = _l[TlsCipherSuite.TLS_AES_128_GCM_SHA256, TlsCipherSuite.TLS_AES_256_GCM_SHA384, TlsCipherSuite.TLS_CHACHA20_POLY1305_SHA256]
    val groups = _l[TlsSupportedGroup.X25519, TlsSupportedGroup.P256, TlsSupportedGroup.P384]

    fun client(
        name: String = "legion.test", trust: KeyAuthority = authority, suites: List<TlsCipherSuite> = this.suites,
        groups: List<TlsSupportedGroup> = this.groups, protocols: List<String> = emptyList(),
    ) = Tls13RecordSession(Tls13Client(name, true, s_[trust.anchor], suites, groups, protocols, { now }))

    fun server(
        identity: TlsIdentity = authority.issue(names), suites: List<TlsCipherSuite> = this.suites,
        groups: List<TlsSupportedGroup> = this.groups, protocols: List<String> = emptyList(),
    ) = Tls13RecordSession(Tls13Server(identity, suites, groups, protocols))

    /** Both ends' records passed on in pieces of [piece] bytes until neither has more to say; what each end was given to read. */
    inner class Wire(val client: Tls13RecordSession, val server: Tls13RecordSession, val piece: Int = Int.MAX_VALUE) {
        val read = _l[ArrayList<Byte>(), ArrayList<Byte>()]
        val waiting = _l[ArrayDeque<ByteArray>(), ArrayDeque<ByteArray>()]
        val sinks = (0..1).map { end ->
            object : TlsRecordSink {
                override fun plaintext(bytes: ByteArray, from: Int, to: Int) { read[end] += bytes.copyOfRange(from, to).asList() }
                override fun ciphertext(bytes: ByteArray, from: Int, to: Int) { waiting[1 - end] += bytes.copyOfRange(from, to) }
            }
        }

        fun run(): Wire {
            client.begin(sinks[0])
            while (true) {
                val end = (0..1).firstOrNull { waiting[it].isNotEmpty() } ?: return this
                val bytes = waiting[end].removeFirst()
                var at = 0
                while (at < bytes.size) {
                    val to = if (bytes.size - at > piece) at + piece else bytes.size
                    (if (end == 0) client else server).receive(bytes, at, to, sinks[end])
                    at = to
                }
            }
        }

        fun say(end: Int, bytes: ByteArray): TlsSendOutcome = (if (end == 0) client else server).send(bytes, 0, bytes.size, sinks[end])
    }

    @Test fun everySuiteGroupAndKey() {
        val text = ByteArray(40_000) { (it * 31).toByte() }
        for (scheme in SigningKey.SCHEMES.view) {
            val identity = authority.issue(names, scheme = scheme)
            for (suite in suites) for (group in groups) {
                val wire = Wire(client(suites = _l[suite], groups = _l[group]), server(identity)).run()
                assertTrue(wire.client.established && wire.server.established, "$scheme $suite $group")
                assertEquals(suite, wire.server.session!!.cipherSuite)
                assertEquals("CN=legion.test", wire.client.session!!.peerCertificate!!.subject)
                wire.say(0, text)
                wire.say(1, text)
                wire.run()
                assertContentEquals(text, wire.read[1].toByteArray())
                assertContentEquals(text, wire.read[0].toByteArray())
            }
        }
    }

    @Test fun recordsInPiecesAndACloseFromEitherEnd() {
        for (end in 0..1) {
            val wire = Wire(client(), server(), piece = 7).run()
            assertEquals(TlsSendOutcome.ACCEPTED, wire.say(end, "last".encodeToByteArray()))
            (if (end == 0) wire.client else wire.server).close(wire.sinks[end])
            wire.run()
            assertEquals("last", wire.read[1 - end].toByteArray().decodeToString())
            assertTrue(wire.client.closed && wire.server.closed)
            assertEquals(_l[null, null], _l[wire.client.failure, wire.server.failure])
        }
    }

    @Test fun aShareTheServerCannotUseIsAskedForAgain() {
        val wire = Wire(client(groups = groups), server(groups = _l[TlsSupportedGroup.P384, TlsSupportedGroup.P256])).run()
        assertTrue(wire.client.established && wire.server.established)
        assertEquals(TlsSupportedGroup.P384, (wire.client.endpoint as Tls13Client).keyShare.group)
        assertTrue(wire.server.endpoint.retried)
    }

    @Test fun aKeyUpdateChangesBothDirections() {
        val wire = Wire(client(), server()).run()
        val endpoint = wire.client.endpoint
        val update = Tls13Endpoint.handshakeMessage(Tls13Endpoint.HandshakeType.key_update, byteArrayOf(1))
        val sealed = endpoint.write!!.seal(Tls13Endpoint.ContentType.handshake, update)
        endpoint.writeSecret = endpoint.suite!!.hkdfExpandLabel(endpoint.writeSecret, "traffic upd", ByteArray(0), 32)
        endpoint.write = RecordProtection(endpoint.suite!!, endpoint.writeSecret)
        wire.sinks[0].ciphertext(sealed, 0, sealed.size)
        wire.say(0, "up".encodeToByteArray())
        wire.run()
        wire.say(1, "down".encodeToByteArray())
        wire.run()
        assertEquals("up", wire.read[1].toByteArray().decodeToString())
        assertEquals("down", wire.read[0].toByteArray().decodeToString())
    }

    @Test fun theApplicationProtocolIsTheServersChoice() {
        assertEquals("h2", Wire(client(protocols = _l["http/1.1", "h2"]), server(protocols = _l["h2", "http/1.1"])).run().client.endpoint.applicationProtocol)
        assertNull(Wire(client(), server(protocols = _l["h2"])).run().also { assertTrue(it.client.established) }.client.endpoint.applicationProtocol)
        val refused = Wire(client(protocols = _l["spdy/3"]), server(protocols = _l["h2"])).run()
        assertEquals(AlertDescription.no_application_protocol.code, refused.client.failure!!.description)
    }

    /** Each refusal is the same alert at both ends: raised at one, received at the other. */
    @Test fun refusalsReachThePeer() {
        fun refused(wire: Wire, raisedByClient: Boolean, description: AlertDescription) {
            wire.run()
            val (raised, received) = if (raisedByClient) wire.client to wire.server else wire.server to wire.client
            assertEquals(description.code, raised.failure?.description)
            assertFalse(raised.failure!!.received)
            assertEquals(description.code, received.failure?.description)
            assertTrue(received.failure!!.received)
        }
        refused(Wire(client(trust = KeyAuthority.generate("another", time = { now })), server()), true, AlertDescription.unknown_ca)
        refused(Wire(client(name = "other.test"), server()), true, AlertDescription.bad_certificate)
        val past = KeyAuthority(authority.certificate, authority.privateKey) { now - 30 * KeyAuthority.DAY }
        refused(Wire(client(), server(past.issue(names, days = 10))), true, AlertDescription.certificate_expired)
        refused(Wire(client(suites = _l[suites[0]]), server(suites = _l[suites[2]])), false, AlertDescription.handshake_failure)
        refused(Wire(client(groups = _l[groups[0]]), server(groups = _l[groups[1]])), false, AlertDescription.handshake_failure)
    }

    @Test fun whatIsNotAHandshakeIsAnswered() {
        val server = server()
        val sent = ArrayList<Byte>()
        val sink = object : TlsRecordSink {
            override fun plaintext(bytes: ByteArray, from: Int, to: Int) = fail("plaintext before a handshake")
            override fun ciphertext(bytes: ByteArray, from: Int, to: Int) { sent += bytes.copyOfRange(from, to).asList() }
        }
        val request = "GET / HTTP/1.1\r\n\r\n".encodeToByteArray()
        assertFalse(server.receive(request, 0, request.size, sink))
        assertEquals(21, sent[0].toInt())
        assertFalse(server.receive(request, 0, request.size, sink))
    }

    @Test fun anIdentityIsItsNamesAndNoOther() {
        val chain = authority.issue(names).chain.toList()
        for (name in _l["legion.test", "a.ring.test", "127.0.0.1", "::1"]) verifyServerCertificate(chain, s_[authority.anchor], name, now)
        for (name in _l["ring.test", "a.b.ring.test", "127.0.0.2", "::2", "test authority"])
            assertEquals(CertificateError.CertNotValidForName, assertFailsWith<CertificateException> { verifyServerCertificate(chain, s_[authority.anchor], name, now) }.error, name)
        assertFailsWith<IllegalArgumentException> { authority.issue(s_["not a name"]) }
        assertFailsWith<IllegalArgumentException> { authority.issue(emptySeries()) }
    }

    @Test fun thePemTextOfBothIsReadBack() {
        for (scheme in SigningKey.SCHEMES.view) {
            val made = KeyAuthority.generate("kept", scheme, time = { now })
            val read = KeyAuthority.pem(made.certificatePem, made.privateKeyPem) { now }
            verifyServerCertificate(read.issue(names).chain.toList(), s_[made.anchor], "legion.test", now)
            val identity = made.issue(names, scheme = scheme)
            assertContentEquals(identity.chain[0], TlsIdentity.pem(identity.certificatePem, identity.privateKeyPem).chain[0])
        }
        val other = authority.issue(names)
        assertFailsWith<IllegalArgumentException> { TlsIdentity.pem(authority.certificatePem, other.privateKeyPem) }
    }

    @Test fun anIdentityIsIssuedAgainBeforeItEnds() {
        var clock = now
        val identity = KeyAuthority(authority.certificate, authority.privateKey) { clock }.identity(names, days = 9)
        val first = identity()
        clock += 6 * KeyAuthority.DAY - 1
        assertSame(first, identity())
        clock += 1
        val second = identity()
        assertNotSame(first, second)
        verifyServerCertificate(second.chain.toList(), s_[authority.anchor], "legion.test", clock + 8 * KeyAuthority.DAY)
    }
}
