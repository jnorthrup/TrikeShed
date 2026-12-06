# CCEK protocol audit

Audited at `079edba2` (origin/master, 2026-12-06). Read-only audit: no protocol code was changed.

## Result

Twenty protocol or transport sites have no CCEK encapsulation and no good reason to stay outside it. Under
PRELOAD they are slop. The worst is the JVM HTTP listener, because every daemon HTTP endpoint rides on it.

- **No CCEK, no good reason (20, fold or delete):** the JVM HTTP listener (`JvmLitebikeBindAdapter`) and the
  Kanban/Forge HTTP host on top of it, mDNS/SSDP multicast, the Pi `com.sun.net.httpserver` server, the
  `ProcessIsolate` sub-VM wire, `ProcessWorker`, MCP stdio framing on JVM and native, the macOS Jeva worker stdio,
  the Node CouchDB view-server stdio loop, browser `fetch`/`EventSource` (about 295 call sites), and ten dead or
  placeholder sites (`OroborosShell`, `NodeForgeWindowManager`, `NativeForgeWindowManager`, `JevaKaliSsh`,
  `TraceIoDispatcher`, `OroborosCoordinator`, the k8s operator, `SctpElement`/`SctpWire` and the SCTP stubs,
  `RoutingEventElement`/`CasReplicationElement`, the Oroboros IPFS content gateways and `BtrfsBlockStore`).
- **CCEK in shape, lifecycle rules broken (about 30, fold):** these have Element/Key and use the uring facade, but
  admit through flag Jobs, Semaphores or Mutex counters, check state then act, drain by `cancelAndJoin`, or poll
  EAGAIN with `delay()`. PRELOAD's RULES section forbids each of those, so these are not PRELOAD compliant
  either. This group holds most of the network stack: aria2, the BitTorrent socket layer, uTP, the libp2p
  dialer, SSH, SCTP-over-UDP, pgwire, `HtxElement` and `HtxClientReactorElement`.
- **Pass (about 17):** `HtxReactorElement`, the IPNS DHT, node and publisher, the peer wire handler, the HTTP
  tracker, the RequestFactory reactor, `MuxAdmission`, `ModelMuxSwarm`, the KeyMux sources, the process protocol
  channels, `PythonSocketElement` and a few others.
- **Kept outside with a real reason:** three kinds only.
  1. Pure synchronous codecs: wire formats with no I/O and no concurrency, called as stages.
  2. The userspace NIO/uring SPI actuals themselves.
  3. Synchronous foreign-runtime edges: Graal host callbacks, a JVM agent premain and the SSLEngine used as a codec.

The rubric below is how each verdict was reached. Sections 2 to 7 give file and line evidence for every site.

## 1. Rubric

From `PRELOAD.md` ("Userspace async context algebra", "CCEK composition mandate", "RFC: CCEK element
completeness", "Userspace I/O and structured completion", "RULES — current mechanics"). A protocol is under
CCEK only if all three hold.

| Leg | Requirement | PRELOAD source |
|---|---|---|
| **E** element | a `CoroutineContext.Element` with `companion object Key : CoroutineContext.Key<T>`, resolved by typed context lookup | "An element is `CoroutineContext.Element` with `companion object Key`" |
| **L** lifecycle | channel composition under an owning `SupervisorJob`; admission is a bounded channel send; drain closes input, empties, joins; no lifecycle enum or flag, no check-then-act, no hard cancel as drain, no detached work | "the Job and the Channel are the lifecycle"; "Admission is the channel send. Never check a state and then act on it."; "Detached work and hard cancellation do not substitute for drain." |
| **IO** | through the userspace NIO/uring facade in `commonMain` (`ChannelOperations`, `NioSupervisor`, `FunctionalUringFacade`, `userspace.nio.channels`, `ProcessOperations`) | "Implement these asynchronous compositions exclusively through userspace NIO/uring in `commonMain`" |

A reason to stay outside counts only if it holds in the code.

- **Pure codec:** no I/O and no `suspend` work. PRELOAD mandates CCEK for "all asynchronous code", and a frame
  parser is a stage an element calls.
- **SPI substrate:** the facade cannot be built on itself. `expect`/`actual` lives only there.
- **Synchronous foreign edge:** a platform API that calls the host synchronously and cannot be made otherwise.
- **Not reasons:** "it works", "legacy", "JVM convenience", "the facade lacks X" (fix the SPI instead) and "it's
  a main" (a main may build the context, but the protocol it starts is still held to the rubric).

The JVM facade does serve SOCKET, BIND, LISTEN, ACCEPT, SEND, RECV and CONNECT
(`src/jvmMain/kotlin/borg/trikeshed/userspace/UserspaceIO.jvm.kt:17-24`), and `PgServerElement` already runs a
listener over it in the daemon (`src/jvmMain/kotlin/org/trikeshed/oroboros/OroborosDaemon.kt:2130`). So no JVM
server in this repo needs raw `java.nio.channels`.

Path prefixes below: `cm/` = `src/commonMain/kotlin/borg/trikeshed/`, `jvm/` = `src/jvmMain/kotlin/borg/trikeshed/`.

## 2. No CCEK and no good reason

| # | Protocol | Where | What is wrong | Verdict |
|---|---|---|---|---|
| 1 | Litebike HTTP/1.1 listener (JVM) | `jvm/litebike/JvmLitebikeBindAdapter.kt:149-158` (`AsynchronousChannelGroup.withFixedThreadPool`, `Executors`, `AsynchronousServerSocketChannel`), `:234` per-connection launch, `:355` `runBlocking` in a `CompletionHandler`; `jvm/litebike/ConnectionRegistry.kt:7,44,61,88` | IO: raw JDK sockets. L: executor pool, `runBlocking` in library code, unbounded launches. Serves `/torrent`, `_replicate`, `/api/transfers`, `/api/mcp` and the Hermes routes. | **FOLD** into one commonMain `LitebikeBindElement` (Key): accept on `UringChannels` POLL_ADD/ACCEPT as `PgServerElement.kt:159-170` does, fds into a bounded `Channel<Int>`, N connection workers under the listener supervisor, READ/WRITE SQEs. Delete both platform adapters (see row 17 of section 3). |
| 2 | Kanban/Forge HTTP host | `jvm/litebike/JvmKanbanServer.kt:121-123` detached `surfaceScope`, `:170` unparented `SupervisorJob()`, `:238` shutdown-hook `Thread`, `:269` unparented `httpScope`, `:287,:351,:313` unbounded launches, `:380,:383` hard cancel; `jvm/forge/server/KanbanHttpServerJvm.kt:28,32`; `jvm/kanban/JvmTikaIngestAdapter.kt:60` `runBlocking` | Not an Element; L fails throughout; IO rides row 1. Wires build `CoroutineScope(... .minusKey(Job))` (`EnglishCorpusWire.kt:16`, `DocumentEnglishWire.kt:24`, `DocumentPdfLinksWire.kt:19`), detaching from the owner. | **FOLD** into `HttpServerElement` (Key) owned by the caller's Job; route workers range over a bounded channel; drain closes the slot, joins workers, joins the supervisor. Wires take the element's scope. |
| 3 | mDNS/SSDP multicast | `jvm/litebike/JvmMulticastAdapter.kt:94` `DatagramChannel.open`, `:114` detached `SupervisorJob()` on `Dispatchers.IO`, `:122` blocking `receive`, `:81` global `liveHandles`, `:153-167` hard cancel | E, L and IO all fail. The SPI has generic `prepSetsockopt` (`cm/userspace/nio/channels/spi/ChannelOperations.kt:84`) for IP_ADD_MEMBERSHIP. | **FOLD** into `MulticastElement` (Key), child of the listener's supervisor: SOCKET, SETSOCKOPT, RECVMSG SQEs, datagrams into a bounded channel to `listener.accept`. |
| 4 | Pi HTTP server | `jvm/pi/GraalPiMain.kt:14,120-128` `com.sun.net.httpserver.HttpServer`, `:108` `Executors.newFixedThreadPool(4)`, `:105` unparented `SupervisorJob()`, `:109,:129` latch and hook thread, `:177` `runBlocking` per request | E, L and IO fail. Outbound already uses `openHtxElement` (`:114`). | **FOLD**: mount `PiWire::route` on the row 2 element; `main` only builds the context. |
| 5 | Sub-VM process isolate wire | `jvm/graal/subvm/ProcessIsolate.kt:112` `runBlocking` in `init`, `:131,:141` `Dispatchers.Default` with no Job (detached supervisors), `:82` `LinkedBlockingQueue`, `:80` `ReentrantLock`, `:88-91` `@Volatile` flags, about 12 `runBlocking` sites | Duplicates the CCEK `cm/userspace/nio/process/ProcessVmChannel.kt:13`, which `cm/vm/ProcessIsolateHost.kt:11-27` already wraps behind the same synchronous handle. Used by `HermesPythonWorker.kt:28`, `Hypervisor.kt:151`, `pi/PiModelPort.kt:45`. | **FOLD** onto `ProcessVmChannel` with one `ProcessProtocolBinding.await` bridge; pass the owner's Job; delete the queue and flags. |
| 6 | `ProcessWorker` / `ProcessWorkerFactory` | `cm/userspace/nio/process/ProcessWorker.kt:3`, `ProcessWorkerFactory.kt:3` (`expect object`); `ProcessWorkerJvm.kt:12-36` (`ProcessBuilder`, `readNBytes`, `waitFor`) | A second process SPI with no Element; duplicates `ProcessOperations.exec`. One user: `cm/pointcut/polyglot/PointcutPolyglotBlackboardTaxonomy.kt:78`. | **Delete**; the caller uses `coroutineContext[ProcessOperations.Key]` or `ProcessCaptureChannel`. |
| 7 | MCP stdio JSON-RPC transport | `cm/mcp/McpLineServer.kt:59,72-75,131-141` (Mutex plus `var active` counter, raw launch per request); `jvm/mcp/StreamLines.kt:13-18` (`InputStream` on `Dispatchers.IO`); `jvm/mux/McpStdioMain.kt:32-47` (`FileInputStream(FileDescriptor.in)`, hook `Thread` with `runBlocking`); `src/posixMain/.../mux/McpStdioNative.kt:37-69` (raw `read(2)`/`write(2)`/`dup2`); `cm/mux/McpStdio.kt:142` unparented `jevaOwner = SupervisorJob()` | E: the line server is not an Element. L: counter admission, detached owner, hard cancel. IO: stdio bypasses the facade. The stated reason, that a blocking read is not cancellable (`cm/mcp/StreamLines.kt:12`), is already solved by `JvmProcessProtocolStream.stdio()` (an interruptible FileChannel). | **FOLD** into `McpLineElement` (Key): stdio framed by `ProcessFrameChannel` (JVM) or an fd-backed `ProcessProtocolStream` from the posix SPI; `Channel<Request>(maxInFlight)`; `jevaOwner` parented to the caller's Job. |
| 8 | Jeva MLX worker stdio (macOS) | `src/macosMain/.../narsese/JevaWorkerNative.kt:18-36` raw fd I/O, `:75-91` `runBlocking` request loop, `:93` `cancelAndJoin` | E, L and IO fail for the transport. The real reason (the worker must stay SIGKILL-able while MLX blocks) justifies the separate process, not the stdio bypass. | **FOLD** the transport onto row 7's line channel with one worker under the monitor's supervisor; keep `terminate` and footprint enforcement as they are. |
| 9 | CouchDB view-server stdio (Node) | `src/jsViewserver/.../viewserver/NodeViewServer.kt:54-110` (`require('readline')`, `on("line")`, `println`) | No element, job or channel. The codec (`cm/viewserver/CommonViewServer.kt:21`) is pure and stays. | **FOLD** (low priority): stdin through the facade into a bounded line channel and one worker. |
| 10 | Browser HTTP and SSE | about 284 `fetch` sites (jsSpacegraph 85, jsHarness 78, jsGraal 40, jsPages 39, jsMain 23, jsDocuments 13, jsForge 6; wrappers `src/jsMain/.../web/PatchJs.kt:45,58`, `GraalJs.kt:51`, `src/jsPages/.../PageDom.kt:43`, `src/jsHarness/.../Dom.kt:84`) and 11 `EventSource` sites (`ForgeBrowserHost.kt:117`, `Harness.kt:1225`, `KanbanPage.kt:791`, `HermesTerminalPage.kt:334`, `VmTerminalPage.kt:136`, `PanelsRun.kt:285,296`, `GraalPanels.kt:667` and others) | Owners: 67 `GlobalScope` sites in jsHarness, process-lifetime `MainScope`s (`PageDom.kt:14-17`, `ForgeBrowser.kt:48`, `GraalConsole.kt:61`, a new `MainScope` per click at `AssetTreeDialog.kt:25,64,69`). Only `PanelsElement`-owned pages have an element (Key at `cm/lcnc/PanelsElement.kt:29`), and they still call `fetch` directly. | **FOLD**. The browser-sandbox reason justifies `fetch` existing, not 295 scattered calls. Make `fetch` the single jsMain SPI actual behind `HtxRouteService` (and an SSE stream service); pages resolve `HtxKey` under the page's `PanelsElement` supervisor; `AbortController` tied to drain. |
| 11 | Oroboros UNIX health socket | `jvm/util/oroboros/OroborosShell.kt:132-151` (`java.nio.channels.ServerSocketChannel`, blocking accept on `Dispatchers.IO`, `:124` hook thread, `:100` hard cancel) | No caller in `src`. The CCEK version exists: `OroborosDaemon.kt:401-424` (`healthSocket` over `ChannelOperations.socket/bindUnix/listen`). | **Delete.** |
| 12 | Node HTTP server | `src/jsMain/.../forge/window/NodeForgeWindowManager.kt:13-19` (`require('http')`, `listen(8080)`, never closed) | No caller. | **Delete.** |
| 13 | Shell browser launch | `src/posixMain/.../forge/window/NativeForgeWindowManager.kt:19-27` (`fopen`, `system("open …")`) | No caller. | **Delete.** |
| 14 | OpenSSH shell-out | `jvm/narsese/JevaKaliSsh.kt:28-38` (`ProcessBuilder("ssh", …)`, blocking `waitFor`) | Not `suspend`; no caller outside the file. | **Delete**, or use `ProcessOperations.exec`. |
| 15 | Trace I/O dispatcher | `jvm/daemon/TraceIoDispatcher.kt:9-18` (raw `ThreadPoolExecutor`) | No caller. | **Delete.** |
| 16 | `OroborosCoordinator` | `cm/util/oroboros/OroborosCoordinator.kt:14-60` | Channels with no worker or supervisor; only works inside `drain()`; never constructed. | **Delete**, or give it a worker under a Key. |
| 17 | k8s operator | `cm/k8s/operator/TrikeShedOperator.kt:13` (its own comment at `:12` says there is no caller), `cm/operator/OperatorSdk.kt:29-58` (`MutableSharedFlow`, check-then-act `:34-37`, `cancelAndJoin` `:46`) | Not an Element; unused; no API client. | **Delete**, or fold into `OperatorElement` with channel admission. |
| 18 | `SctpElement` and SCTP stubs | `cm/context/sctp/SctpElement.kt:395-546` ("In a real impl" at `:480,:497`; `connect` never sends INIT at `:489-493`); `SctpWire.kt:28-39` global `SctpWire.default`, `LoopbackSctpWire` `closed` flag `:73-82`; `cm/sctp/AssociationScope.kt` (empty); unused `BoundedChannelStream`, `PartialReliabilityBuffer`, `SctpBoundedStream`, `TlvChunkParser`; no-op `LiburingFacadeSeam`/`JvmLiburingFacadeSeam`; `jvm/context/sctp/JvmKernelSctpWire.kt:14-24` throws on every call | A Key and nothing behind it: PRELOAD's "no do-nothing placeholder modules". Not connected to the real `SctpTcbTable`. | **Delete**, or make `SctpElement` wrap the folded `SctpPortElement` (section 3) and resolve `SctpWire.Key`. Mark real gaps with `TODO()`. |
| 19 | Inert hook elements | `cm/dht/routing/RoutingEvent.kt:24-38` (`parentJob` unused, no supervisor, no consumer); `cm/cas/CasReplicationElement.kt` (self-described "intentionally inert"; `:40` `isActive` check, `:59` check-then-act, `:62-64` swallowed failures, `:77-80` `cancelAndJoin`) | Placeholders with a Key. | **Delete**, or finish as real channel stages. |
| 20 | Oroboros content gateways and `BtrfsBlockStore` | `cm/util/oroboros/OroborosNetwork.kt:50-67` (`MOCK_PAYLOAD` in production), `:69-95` `IpfsContentGateway` (compares a sha256 `ContentId` with a CID string at `:81-86`), `:152-200` fan-out with hard-cancelled losers; `jvm/htx/client/ipfs/BtrfsBlockStore.kt:31` (`runBlocking` inside `suspend`, `java.io.File`) | Never constructed in production. | **Delete**. Native IPFS fetch is being built on another branch (section 8). |

## 3. CCEK in shape, lifecycle rules broken (fold)

These pass E and IO, or most of them, but fail L. None has a reason to keep the flag, Semaphore or polling.

| # | Protocol | Where | L defects | Fold |
|---|---|---|---|---|
| 1 | aria2 segmented download | `cm/cli/htx/HtxAria2Engine.kt:35-39` (plain class, reactor via constructor), `:48-58` Mutex-guarded `state`, `:150` Semaphore, `:152-158` `async`/`awaitAll`, `:72` `runCatching` swallowing cancellation; `HtxAria2Cli.kt:21-23` closes only on success; `jvm/lcnc/OroborosLcncWiring.kt:127-138` builds an engine per fetch into a global registry | E fails too. | `Aria2Element` (Key) resolving `HtxClientKey` and `FileOperations`; `Channel<Aria2Job>`; ranges through the existing `HtxClientReactorElement.blob` composition (`:147-176`) with mirror failover; drain in `finally`. |
| 2 | `HtxElement` façade | `cm/htx/HtxElement.kt:104` separate `object HtxKey`, `:121` supervisor that owns no work, `:123` unsynchronised ordinal, `:170-186` sequential fan-out, `:209` hard cancel, `:237` `parentJob = null` | Detached root, vacuous drain. | `companion object Key`; default `parentJob` to `currentCoroutineContext()[Job]`; fan-out under the supervisor. |
| 3 | `HtxClientReactorElement` | `cm/htx/HtxClientReactorElement.kt:25,353,422` separate key objects, `:91` `Dispatchers.Default`, `:99` `admission` Job as flag, `:345-349` check, `:147` `Channel.BUFFERED`, `:157` workers outside `supervisor`, `:487` `parentJob` null | Flag admission; work not owned by the supervisor. | Companion Keys; one bounded `Channel<HtxTransferElement>` drained by `channelParallelism` workers under `supervisor`; delete `admission`. |
| 4 | `HtxReactorElement` (the reference) | `cm/htx/HtxReactorElement.kt:67` `for (dispatch in requests) launch {…}`, `:63,:97` check on `worker`; `HtxExchangeLifecycle` enum at `cm/htx/HtxElement.kt:61-67` (CLOSED never set) | Concurrency unbounded behind a 16-slot queue; residual lifecycle enum. | N workers ranging over the channel; drop the enum for `failure`. Otherwise PASS. |
| 5 | TLS session element | `cm/reactor/TlsEndpoint.kt:46-56` (Key ok), `:171,:196-198` `closed` Job flag; `cm/reactor/TlsTypes.kt:111-118` `TlsConnectionState{CREATED,NEGOTIATING,OPEN,DRAINING,CLOSED,FAILED}` | The forbidden CREATED/OPEN/DRAINING/CLOSED enum, by name. Supervisor owns nothing. | Keep `TlsCodecBackend` as the stage; reduce state to protocol facts (handshake done, close_notify); drop the supervisor or give it a real channel pair. |
| 6 | BitTorrent engine and session | `cm/torrent/TorrentElement.kt:168` top-level `object TorrentElementKey`; `TorrentEngine.kt:38,52,62` `closed` Job flag with check-then-act, `:158` `cancelAndJoin`; `TorrentSession.kt:78` `@Volatile paused`, `:167,:196,:523` check-then-act, `:305` `Channel.UNLIMITED`, `:578` hard-cancelled tracker loops | Flags, unbounded channel, hard cancel. | Pause/resume and add as commands on the existing channels; bound `fetched`; stop loops by closing a stop channel; companion Key. |
| 7 | BitTorrent TCP transport | `cm/torrent/TorrentTransport.kt:31,111,197` `@Volatile closed`, `:54` `check(!closed)`, `:38-42` a ring per connection, `:120,:138,:177` `delay(2)` EAGAIN polls, `:203` `delay(5)` accept poll | No Key; ignores the context's `ChannelOperations`. SSH reuses it. | Move `PeerStream` and the listener into userspace nio; resolve `ChannelOperations.Key`; one ring per engine; completion-driven ops. |
| 8 | uTP manager | `cm/torrent/UtpManager.kt:39,48,59` `stopped` Job flag, `:43` Semaphore | `UtpStream` (`:96-113`) is fine. | `Channel<Connect>` to a worker under `supervisor`. |
| 9 | UDP tracker transport | `cm/torrent/TorrentUdpTracker.kt:62-87` ring per call, `:121,:149` `delay(5)` polls | Codec half (`:29-60`) is pure and stays. | Ride the shared socket element from row 7. |
| 10 | Mainline DHT lookup | `cm/torrent/TorrentDht.kt:19` `object`, `:32` own ring, `:48-55` `async` rounds, `:103-133` polls | Never runs in production: `TorrentElement.kt:40` passes no bootstrap nodes. | Copy `cm/ipns/IpnsDht.kt:264-292` (bounded fan-out and fan-in under a parented supervisor). |
| 11 | libp2p dialer and streams | `cm/ipns/Libp2pTcp.kt:56,64,110` `admission` flag, `:58` Semaphore, `:98,:137` `closed`, `:124` `cancelAndJoin`, `:156,:177` `delay(1)`; `Libp2pTlsStream.kt:18`, `Libp2pYamux.kt:166-167` flags | Multistream, TLS and yamux framing are codecs and stay. | `Channel<DialRequest>(maxConnections)`; drain by close and join; reactor readiness instead of `delay`. |
| 12 | IPNS CLI | `jvm/ipns/IpnsMain.kt:21-24,92` hook `Thread`, `AtomicBoolean`, `CountDownLatch`; `:92-101` polls `publisher.lastReport`; `:51-53,:75` rebuilds `IpnsNode.open` by hand | Root is fine; the rest is not. | Build `IpnsNode` into the context; reports from a channel. |
| 13 | SSH transport | `cm/ssh/SshConnection.kt:50-53` `Channel.UNLIMITED` per channel; `cm/ssh/SshServerElement.kt:97` `while (true) serve(listener.accept())`; inherits row 7's flags and polls | No production caller (tests only). Packet, wire, keys and auth are codecs and stay. | Bound channel queues to the window; `Channel<PeerStream>(n)` admission. |
| 14 | SCTP over UDP (RFC 6951) | `cm/context/sctp/SctpUdpPort.kt:61` plain class, `:141` CONFLATED `kick`, `:249` direct `submit`, `:413-418` owner loop, `:427-433` synchronous `close()` | IO passes (`ChannelOperations`, `ReactorOperations.poll`). `SctpTcb`/`SctpPacket` are codecs and stay; `SctpState` is the RFC state, a domain enum. | `SctpPortElement` (Key); `run()` as the worker under a supervisor; `Channel<SctpSend>(n)`. |
| 15 | CouchDB replication | `cm/couch/replicate/CouchReplicator.kt:13-15` `HttpExchange` closure, `:71` plain class; `jvm/forge/server/CouchWire.kt:38-49` `ConcurrentHashMap` of `@Volatile` jobs, `:203-208` `launch`+`delay` loop per request, `:195,:201` hard cancel, `:205,:216` `runCatching` swallowing cancellation | E fails; no drain. Same `HttpExchange` seam in `cm/relaxfactory/RequestFactoryProxy.kt:53-60`. | `CouchReplicationElement` (Key) resolving `HtxKey`; `Channel<ReplicationSpec>`; each continuous job a child stopped by its own channel. |
| 16 | Litebike listener element | `cm/litebike/LitebikeListenerElement.kt:55` public `var worker`, `:145,:240` check-then-act, `:187-192` drain = `supervisor.cancel()` with no join | Hard-cancel drain. | Close `fanoutChannel` and slots, join the worker, complete and join the supervisor. |
| 17 | Litebike POSIX bind | `src/posixMain/.../litebike/PosixLitebikeBindAdapter.kt:28-31,53-56` `delay` polls, `:34` unbounded launch | IO passes; no caller; uses only common APIs. | Becomes the commonMain bind element of section 2, row 1. |
| 18 | PostgreSQL wire | `cm/pgwire/PgServerElement.kt:63` `closed` Job flag, `:89,:136` check-then-act, `:174-183` Mutex count admission, `:105` `delay(1)`, `:271` `job.cancel()` drain | IO passes (pure uring). | Accept stage sends fds into `Channel<Int>(maxConnections)`; sessions finish before join. |
| 19 | Model API admission | `cm/agent/modelmux/ModelMux.kt:926` runs unadmitted when no `MuxReactorElement` is present; `ModelDiscovery.kt:131` and `keymux/KeyMux.kt:191,205` call `htx.request` unadmitted; `cm/userspace/reactor/MuxReactorElement.kt:53` `admission = Job()` checked at `:74-75` | `MuxAdmission` itself passes. Same flag at `SharedContextElement.kt:209,215`. | Require `MuxReactorElement.Key`; route discovery and `ApiSource` through `modelAdmission`; use `isClosedForSend`. |
| 20 | Zenith mission tools | `cm/agent/zenith/ZenithTools.kt:176,219` new `NioSupervisor()` per call | E fails. | Resolve `NioSupervisor.Key` from the MCP root. |
| 21 | Hermes console chain | `jvm/hermes/HermesVmConsole.kt:55` `State { CLOSED, BOOTING, READY, FAILED }`, `:130-140` flags; `jvm/hermes/HermesConsoleGeneration.kt:20-26,42,45` flags and `runBlocking`; `jvm/forge/server/HermesConsoleWire.kt:36` `@Volatile closed` | A forbidden lifecycle enum, by name. `cm/hermes/HermesConsoleElement.kt` is close to correct. | Replace `State` with the worker Job and `ProcessVmChannel` completion; `retire` as a suspend drain. |
| 22 | JVM process side channel | `jvm/userspace/nio/channels/spi/JvmProcessProtocolPipes.kt:145` loopback `java.net.ServerSocket`, `:154-168` 250 ms `soTimeout` accept poll, `:205-207` `Socket.connect`; `JvmProcessProtocolBinding.kt:12,21`; child side `jvm/graal/subvm/PythonWorkerMain.kt:36,43,87-95,118` | Spawning via `ProcessBuilder` is substrate and stays. The protocol socket is a bypass: `ChannelOperations.socket/bindUnix/listen/accept` exist (`ChannelOperations.kt:34-77`). | AF_UNIX listen and connect through `ChannelOperations`; binding gets the owner's Job. |
| 23 | Callers bypassing `ProcessOperations` | `jvm/agent/JvmAgentRunner.kt:199`, `jvm/agent/AgentCli.kt:85`, `jvm/lcnc/NativeHornQuery.kt:220`, `jvm/lcnc/CamelCorpusProcess.kt:51`, `jvm/forge/server/PdfLinks.kt:50`, `jvm/vm/PlatformVmProviders.jvm.kt:12`, `ProcessIsolate.kt:112`; `OroborosDaemon.kt:435` constructs `JvmProcessOperations()`; `OroborosDaemon.kt:3081-3103` `preflight` with raw `ProcessBuilder` and `CompletableFuture`; `cm/util/oroboros/VersionGateway.kt` injected concretely at `OroborosMain.kt:67` | Root cause: `ProcessOperations.open` (`ProcessOperations.kt:38-42`) has no cwd, merge-stderr or protocol-socket parameters. That is an SPI gap, not a reason. | Add those parameters; resolve `coroutineContext[ProcessOperations.Key]`. |
| 24 | Python socket provider | `jvm/graal/subvm/PythonSocketProvider.kt:19,23` builds `JvmTlsCodecBackend()` and `JvmChannelOperations()` as fallbacks; `:24` unsynchronised map | `runBlocking` at the guest call (`:39`) is a real foreign edge. The fallbacks are not. | Require both from the context. |
| 25 | File-watch reactor | `cm/util/oroboros/FileWatchReactorElement.kt:13` `expect class` outside the SPI; `jvm/util/oroboros/JvmFileWatchReactorElement.kt:78` `WatchService`, `:120` `runBlocking { send }` in the FSEvents callback | "The facade has no watch op" is an SPI gap. | Add watch to `FileOperations` (inotify read on Linux; WatchService/FSEvents as the actual); `trySend` in the callback. |
| 26 | Transfer reporting | `cm/transfers/Transfers.kt:88-91` global unsynchronised `TransferReports.reporters` | Ambient registry instead of context lookup. | A keyed reporter Element. |
| 27 | JVM SSLEngine file reads | `jvm/reactor/JvmTlsContexts.kt:85,124,152-161` `java.nio.file.Files.readString`; `jvm/reactor/JvmTlsCodecBackend.kt:43` `started` flag | The engine stays (section 5); the reads do not. `Tls13CodecBackend` already reads via `FileOperations` (`cm/reactor/Tls13CodecBackend.kt:21-24`). | Certificates and trust store via `FileOperations`. |
| 28 | DNS resolution | `src/posixMain/.../PosixChannelOperations.kt:18-31`, `src/mingwMain/.../WinsockChannelOperations.kt:34` (blocking `getaddrinfo` in non-suspend `resolve`) | Substrate, but blocks the calling coroutine's thread. | Make `resolve` suspend on a dedicated dispatcher. |

Smaller L nits in otherwise passing code: `RequestFactoryReactorElement` `stopped`/`closed` Jobs
(`cm/relaxfactory/RequestFactoryReactorElement.kt:37-39`), `HtxRequestFactoryClient.kt:104` building the reactor
without `NioSupervisor`, `IpnsNode.kt:78` and `IpnsPublisher.kt:223` check-then-act, `PeerWireHandler.kt:126,155`
`worker` null checks, `ProcessProtocolChannel.kt:25,44` `ended` latch and `yield()` spin,
`WorktreeReconcileElement.kt:42` `opened` Job, `KuboContextBlockExchange.kt:135,153` `yield()` polling.

## 4. Pass

| Protocol | Evidence |
|---|---|
| HTX HTTP/1.1 and HTTPS transport | `cm/htx/HtxReactorElement.kt:54` Key, `:55` `SupervisorJob`, `:57` `Channel<HtxDispatch>(16)`, `:266` `ChannelOperations.openChannel`; nits in section 3 row 4 |
| HTX consumers | `cm/htx/TrikeHtxHttpClient.kt:25-27`, `cm/reactor/openapi/OpenApiCallPipeline.kt:23-43`, `jvm/forge/server/LinkGrab.kt:259` |
| IPNS Kademlia DHT `/ipfs/kad/1.0.0` | `cm/ipns/IpnsDht.kt:84-104` Key, `:264-292` bounded fan-out and fan-in under a parented supervisor (the best shape in the repo) |
| IPNS node and publisher | `cm/ipns/IpnsNode.kt:24,27,57-67,87-101`; `cm/ipns/IpnsPublisher.kt:157,159,170,246-253` |
| LCNC DHT discovery | `cm/lcnc/ccek/LcncDht.kt:63-148` |
| BitTorrent peer wire | `cm/torrent/PeerWireHandler.kt:74-92,125-150` |
| HTTP tracker | `cm/torrent/TrackerClient.kt:18-19,61,70` |
| Web seeds (BEP 19) | `cm/torrent/PieceSource.kt:42,50`; wiring bug in section 7 |
| GWT RequestFactory RPC | `cm/relaxfactory/RequestFactoryReactorElement.kt:31,42,52,109-118` |
| Model transport admission | `cm/agent/modelmux/MuxAdmission.kt:48,58,67,180-185` |
| Model swarm fan-out | `cm/agent/modelmux/ModelMuxSwarm.kt:54-110` |
| KeyMux credential sources | `cm/agent/keymux/ClaudeCodeSource.kt:52,59`, `OAuth.kt:46`, `HarnessSource.kt:401` |
| Process protocol channels | `cm/userspace/nio/process/ProcessProtocolChannel.kt`, `ProcessFrameChannel.kt`, `ProcessLineChannel.kt`, `ProcessCaptureChannel.kt`, `ProcessCalls.kt`, `ProcessVmChannel.kt`, `KernelSeat.kt` |
| Python socket lease | `cm/graal/subvm/PythonSocketElement.kt:16,35,39,41` |
| Kubo block exchange (via `ipfs` CLI) | `cm/cas/KuboContextBlockExchange.kt:64-124`, composed by `cm/agent/modelmux/SharedContextElement.kt:169-205`; small gaps in section 3 |
| Worktree and Git reconcile | `cm/util/oroboros/element/WorktreeReconcileElement.kt:30-70`, `GitReconcileElement.kt:20` |
| CLI roots that build the context | `jvm/mux/MuxCli.kt:157-186`, `jvm/mux/MissionCli.kt:48-99`, `OroborosDaemon.kt:359,375,789` |

## 5. Kept outside, with the reason

**Userspace NIO/uring SPI actuals (substrate).** The facade cannot be built on itself, and PRELOAD puts
`expect`/`actual` here.

- `src/posixMain/.../userspace/UserspaceIO.posix.kt:392-605,803,825` (emulated socket SQEs)
- `src/linuxMain/.../userspace/Liburing.linux.kt:35,134-149,382-394` and `DatagramWheel.linux.kt`
- `src/mingwMain/.../UserspaceIO.mingw.kt:21,100-236` (Winsock)
- the reactor wake primitives (`PosixCompletionWait.kt:25`, `WsaPollReactorOperations.kt:38-99`, kqueue, Linux)
- the process spawn actuals (`PosixProcessOperations.kt:22-78`, `MingwProcessOperations.kt:15`,
  `JsProcessOperations.kt:15,31`, and `ProcessBuilder` inside `JvmProcessProtocolPipes`)

Substrate defects still to fix:

- `src/posixMain/.../userspace/NativeUringAdapter.kt:6` declares `expect` in posixMain, not commonMain.
- `JsProcessOperations.kt:31-33` uses blocking `spawnSync` and casts a Buffer to `String?`.
- `src/posixMain/.../process/ProcessWorkerNative.kt:11` constructs `PosixProcessOperations()` instead of looking it
  up, and carries placeholder comments at `:12-21`.

**Pure synchronous codecs.** No I/O and no `suspend` work; elements call them as stages.

- **HTTP and TLS:** HTX wire (`cm/htx/HtxRequest.kt:93,124,171`, `HtxMessage`, `HtxPpid`); TLS 1.3, X.509 and
  roots (`cm/reactor/Tls13Client.kt`, `X509.kt`, `TlsServerRoots.kt`); WebSocket RFC 6455 (`cm/ws/`).
- **Peer-to-peer framing:** libp2p multistream, TLS and yamux framing (`cm/ipns/Libp2pStream.kt:37-69`,
  `Libp2pTlsStream.kt`, `Libp2pYamux.kt`); `IpnsDhtCodec.kt:23`; SSH packet, wire, keys and auth; SCTP TCB and
  packet (`cm/context/sctp/SctpTcb.kt`, `SctpPacket.kt`).
- **BitTorrent:** `TorrentBencode`, `TorrentFile`, `TorrentMetadata`, `MagnetUri`, `Sha1`, `PercentEncoding`,
  `PeerWireProtocol`, `UtpProtocol`, the UDP tracker packet codec and KRPC.
- **Envelopes and content formats:** reactor verb envelope (`cm/reactor/ReactorEndpoint.kt`, `ReactorCodec.kt`,
  `cm/wireproto/ConfixWorker.kt`); Xet CAS (`cm/reactor/xet/`, header "No network code"); `IpfsBridge` and `UnixFsFile`.
- **Model, MCP and catalog handlers:** `Wire.kt`, `acp/AcpProtocol.kt`, `OpenAiModelHost.kt`, `QuotaHttp.kt`; MCP
  tool handlers (`McpToolServer`, `LcncKanbanMcp`, `SparqlKifMcpServer`, `McpServerHandler`); MirrorMux catalog
  (`cm/agent/mirrormux/MirrorMux.kt`; a future fetch must ride `HtxClientReactorElement`).
- **Routing and data structures:** `CouchWireRouter` and `CommonViewServer`; the `dht` routing table
  (`cm/dht/routing/RoutingTable.kt`); pijul, chronicle, crdt, blackboard and dag.

`TlsRecordSession`/`JvmTlsRecordSession` (`cm/reactor/TlsRecordSession.kt:14-87`) qualifies only as a codec. Its
contract text describes a thread-owned event loop and it has no caller, so rewrite the contract or delete it.

**Synchronous foreign-runtime edges.**

- **JVM SSLEngine as `TlsCodecBackend`** (`jvm/reactor/JvmTlsCodecBackend.kt`): ciphertext still moves through HTX
  and uring.
- **libp2p TLS identity** (`jvm/ipns/JvmLibp2pTls.kt`): `java.net.Socket` appears only in `X509ExtendedTrustManager`
  override signatures (`:52-53`); no socket is opened.
- **Graal host callbacks** in `jvm/hermes/HermesPenDelegates.kt:104-117` and `PythonSocketProvider.kt:39`: the
  polyglot context calls the host synchronously, so one `runBlocking` bridge is the sanctioned point.
- **In-process Graal isolate** (`jvm/graal/subvm/InProcessIsolate.kt`): a thread-affine context with no I/O.
- **`HotSwapAgent` premain** (`jvm/daemon/HotSwapAgent.kt:23-58`): it runs before any `NioSupervisor` exists.
- **Graal guest terminal streams** in `PythonWorkerMain.kt:37-39`.

Weak but acceptable:

- `jvm/litebike/StaticAssets.kt:44-48` reads jar resources, which only the ClassLoader can reach.
- `cm/reactor/openapi/GenerateSources.kt` is a build-time codegen main, not a runtime protocol.

**Not protocols:** process `main` and benchmark roots that use `runBlocking` (`HtxAria2CliJvm.kt:5`,
`HtxAria2CliNative.kt:5`, `NativeUringBenchmark.kt:5`, `TrikeShedCanary.kt:102`), and
`src/jsForge/.../ForgeNodeMain.kt:84` (a pure-CPU export).

## 6. Absent

These protocols are not in the tree: QUIC, HTTP/3, noise, mplex, libp2p identify, inbound libp2p listen, native
kernel SCTP (`IPPROTO_SCTP`), BitTorrent DHT `announce_peer`, and a k8s API client.

`HtxPpid.PPID_HTX11` (`cm/htx/HtxPpid.kt:8`) has zero references. `cm/userspace/network/Adapters.kt:16-23`
(`SessionChannel`) has zero implementations.

## 7. Bugs found on the way (not CCEK)

- **Web seeds fail in the daemon.** The daemon's torrent context lacks an `HtxClientReactorElement`
  (`OroborosDaemon.kt:927-931`), so `PieceSource.kt:42` finds no `HtxClientKey`.
- **BitTorrent DHT never runs in production.** `TorrentElement.kt:40` builds the engine without bootstrap nodes.
- **Node registers HTX over sockets that always throw.** `src/jsMain/.../nio/spi/PlatformProviders.js.kt:22`
  registers `HtxReactorElement` over `JsChannelOperations`, which throws on every call (`JsChannelOperations.kt:10-13`).
  There is no Node TCP SPI actual.
- **The `derived:` nonce tag is lost.** `cm/wireproto/ConfixWorker.kt:104-109` always returns `Nonce.Restored`.
- **`CID` is misnamed.** In `cm/htx/client/ipfs/CidAndStore.kt:8-29` it is a raw sha256, not a multihash CID.
- **Stray files in source sets:** `jvm/forge/donor/HermesDonorTrace.kt.orig`, and the 0-byte
  `jvm/daemon/OroborosDaemon.kt` and `jvm/daemon/ReapAppend.kt`.

## 8. Overlap with concurrent work

Neither branch was on origin when this audit ran, so the overlap below comes from their stated scope, not their diffs.

- **`claude/aria2-htx-reactor`** (aria2 engine onto the HTX reactor) touches:
  - section 3 rows 1 (aria2), 3 (`HtxClientReactorElement`) and 4 (`HtxReactorElement`);
  - possibly row 2 (`HtxElement`).

  Folding aria2 into an element that admits ranges through a bounded channel under the client reactor's
  supervisor is that branch's job; this report's sketch is the target shape. Row 3's flag admission and detached
  `parentJob` default should be fixed in the same pass, because aria2 sits directly on them.
- **`claude/native-ipfs-fetch`** touches:
  - section 2 row 20 (the Oroboros content gateways and `BtrfsBlockStore`, which native fetch should replace);
  - `parseIpfsTarget` (`cm/htx/HtxRequest.kt:226-249`, which maps `ipfs://` to a gateway at `127.0.0.1:8080`);
  - the misnamed `CID` (section 7);
  - section 3 row 11 if it dials bitswap over the libp2p stack, where the dialer's flag admission and `delay(1)`
    polling would carry over unless fixed first.

## 9. Method and limits

- **What was read:** every source set under `src/`, by grepping for platform I/O (`java.net`, `java.nio.channels`,
  `javax.net.ssl`, `com.sun.net.httpserver`, posix socket calls, Node `require`, `fetch`, `EventSource`) and for
  unstructured concurrency (`GlobalScope`, `runBlocking`, `Thread`, `Executors`), plus every `companion object Key`
  declaration. Each protocol package was then read in five parallel passes.
- **Verification:** the highest-impact findings were checked again by hand: the litebike bind, the multicast
  adapter, the Pi server, the dead-code callers, the libp2p TLS socket use, the torrent transport flags, pgwire
  and the JVM facade's socket ops.
- **Line numbers** are at `079edba2`.
- **Tests** were not audited (`*Test*` source sets), and `linuxMain/resources/liburing` (vendored C) was skipped.
- **PRELOAD rules not found:** the rules "one typed allocation per site, no free or pointer arithmetic on heap
  references, packed addresses only in SSA values" do not appear in this repo's `PRELOAD.md`. PRELOAD compliance
  here means the CCEK and RULES sections quoted in section 1.
