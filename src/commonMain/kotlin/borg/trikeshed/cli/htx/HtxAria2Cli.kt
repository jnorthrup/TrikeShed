package borg.trikeshed.cli.htx

import borg.trikeshed.htx.*
import borg.trikeshed.lib.*
import borg.trikeshed.reactor.TlsApplicationProtocol
import borg.trikeshed.reactor.TlsConfig
import borg.trikeshed.userspace.nio.file.spi.FileOperations
import borg.trikeshed.userspace.nio.spi.NioSupervisor

suspend fun runAria2Cli(args: Array<String>) {
    try {
        val options = HtxAria2CliArgs.parse(args)

        val supervisor = NioSupervisor()
        supervisor.open()

        val reactor = openHtxReactorElement(nioSupervisor = supervisor, keepAlive = true,
            tlsConfig = TlsConfig(alpnProtocols = s_[TlsApplicationProtocol.H2, TlsApplicationProtocol.HTTP_1_1]))
        val clientReactor = openHtxClientReactorElement(routeService = reactor, nioSupervisor = supervisor)

        val fileOps = supervisor.service<FileOperations>() ?: error("FileOperations missing")

        val engine = HtxAria2Engine(options, clientReactor, fileOps)
        try {
            engine.execute()
        } finally {
            engine.drain()
            clientReactor.drain()
            reactor.drain()
        }
        supervisor.close()
    } catch (e: UnsupportedOperationException) {
        println(e.message)
    } catch (e: IllegalArgumentException) {
        println("Error: ${e.message}")
        println("Use --help for usage.")
    }
}
