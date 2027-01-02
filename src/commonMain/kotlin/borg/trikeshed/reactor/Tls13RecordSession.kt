package borg.trikeshed.reactor

/**
 * [TlsRecordSession] over one [Tls13Endpoint]. An alert raised here is written before the session closes, and the peer's
 * close_notify is answered with ours. Nothing is held between calls but the ciphertext of one record.
 */
class Tls13RecordSession(val endpoint: Tls13Endpoint) : TlsRecordSession {
    var partial = ByteArray(0)

    override var failure: TlsAlert? = null
    override val established: Boolean get() = endpoint.connected
    override var closed: Boolean = false
    override val session: TlsSession? get() = endpoint.session
    override val pendingCiphertext: Int get() = partial.size

    override fun begin(sink: TlsRecordSink) {
        if (endpoint is Tls13Client && endpoint.state == Tls13Client.State.START) endpoint.clientHello().let { sink.ciphertext(it, 0, it.size) }
    }

    /** What the endpoint has for the sink: the peer's plaintext, then the records to write. */
    fun deliver(sink: TlsRecordSink) {
        for (plaintext in endpoint.applicationData) sink.plaintext(plaintext, 0, plaintext.size)
        endpoint.applicationData.clear()
        for (record in endpoint.outgoing) sink.ciphertext(record, 0, record.size)
        endpoint.outgoing.clear()
    }

    override fun receive(bytes: ByteArray, from: Int, to: Int, sink: TlsRecordSink): Boolean {
        if (closed) return false
        begin(sink)
        val input = partial + bytes.copyOfRange(from, to)
        try {
            val consumed = endpoint.receive(input)
            partial = input.copyOfRange(consumed, input.size)
        } catch (alert: TlsAlert) {
            failure = alert
            deliver(sink)
            if (!alert.received) endpoint.alert(alert.description).let { sink.ciphertext(it, 0, it.size) }
            closed = true
            return false
        }
        deliver(sink)
        if (endpoint.closed) close(sink)
        return !closed
    }

    override fun send(bytes: ByteArray, from: Int, to: Int, sink: TlsRecordSink): TlsSendOutcome = when {
        closed -> TlsSendOutcome.CLOSED
        !established -> TlsSendOutcome.NOT_ESTABLISHED
        else -> {
            endpoint.seal(bytes.copyOfRange(from, to)).let { sink.ciphertext(it, 0, it.size) }
            TlsSendOutcome.ACCEPTED
        }
    }

    override fun close(sink: TlsRecordSink) {
        if (closed) return
        closed = true
        endpoint.closeNotify().let { if (it.isNotEmpty()) sink.ciphertext(it, 0, it.size) }
    }
}
