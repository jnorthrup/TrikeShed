# aria2 and IPFS client command line

One command line, written in `commonMain` (`borg.trikeshed.cli.htx`), built for every target. It has four modes:

```
trikeshed-aria2 [aria2c OPTIONS] [URI | MAGNET | TORRENT_FILE | METALINK_FILE]...   # aria2c's command line, submitted to a running aria2 over RPC
trikeshed-aria2 rpc [--rpc-url=URL] [--rpc-secret=TOKEN] METHOD [PARAM]...           # one aria2.* or system.* call, JSON-RPC (/jsonrpc) or XML-RPC (/rpc)
trikeshed-aria2 ipfs [ipfs OPTIONS] COMMAND [ARG]...                                # the Kubo `ipfs` command line against a daemon's /api/v0
trikeshed-aria2 fetch [OPTIONS] URI...                                              # the existing in-process downloader
```

Every platform source set holds only process glue (argv, stdout/stderr, stdin, exit code); the wire is the platform's registered `HtxRouteService` (sockets on the JVM and native, `fetch()` on js and wasmJs).

## Targets

| Target | Build | Run | Result here |
|---|---|---|---|
| jvm | `./gradlew aria2 --args="ipfs id"` | `java -cp … borg.trikeshed.cli.htx.HtxAria2CliJvmKt` | built; 91 of 93 Kubo cases identical to real `ipfs`; aria2 modes checked against aria2c 1.37.0 |
| js (node) | `./gradlew jsAria2Aria2ProductionExecutableCompileSync` | `node build/js/packages/TrikeShed-aria2/kotlin/TrikeShed-aria2.js` | built; 91 of 93 Kubo cases identical; aria2 rpc checked |
| wasmJs (node) | `./gradlew wasmJsAria2Aria2ProductionExecutableCompileSync` | `node build/wasm/packages/TrikeShed-aria2/kotlin/TrikeShed-aria2.mjs` | built; 91 of 93 Kubo cases identical; aria2 rpc checked |
| wasmWasi | `./gradlew compileAria2ProductionExecutableKotlinWasmWasi` | any WASI preview 1 host | built; parses and validates everything, then reports that WASI preview 1 has no outbound sockets |
| linuxX64 | `./gradlew linkAria2ReleaseExecutableLinuxX64` | `build/bin/linuxX64/aria2ReleaseExecutable/aria2.kexe` | declared; not linked in this environment (Kotlin/Native toolchain download refused) |
| macosArm64 | `./gradlew linkAria2ReleaseExecutableMacos` | `build/bin/macos/aria2ReleaseExecutable/aria2.kexe` | declared; needs a Mac |
| mingwX64 | `./gradlew linkAria2ReleaseExecutableMingwX64 -PenableMingwX64=true` | `aria2.exe` | declared; not linked here |

On node, the package needs its npm dependencies first (`./gradlew kotlinNpmInstall kotlinWasmNpmInstall`, or `npm install` in the package directory).
Browsers reach aria2 and Kubo only where those daemons allow the page's origin (aria2 `--rpc-allow-origin-all`, Kubo `API.HTTPHeaders`).
Kotlin's generated node launcher for wasmWasi does not pass the WASI exit status on; a WASI host that returns it (wasmtime, or node's `WASI.start` with `returnOnExit`) does.

## aria2 (1.37.0)

| Feature | Status |
|---|---|
| Option table | implemented: all 198 options `aria2c --help=#all` prints, getopt_long parsing (short bundles, `--name=value`, unique prefixes, optional values), aria2c's error text and exit code 28 |
| Download options (108) | implemented: sent in the options struct of `aria2.addUri` / `addTorrent` / `addMetalink`; cumulative options as arrays |
| Global options (13) | implemented: `aria2.changeGlobalOption` |
| Client options (11, plus `--rpc-url`, `--rpc-detach`) | implemented: endpoint, `--rpc-secret` token, `--rpc-user`/`--rpc-passwd`, `-i` input file, `-Z`, `-v` (asks the daemon's version) |
| Process options (64, e.g. `--daemon`, `--enable-rpc`, `--log-level`) | partial by nature: fixed when aria2c starts, RPC cannot set them; the client warns and ignores them |
| URIs, magnets, `.torrent`, `.metalink`/`.meta4` files, input files | implemented |
| Waiting for results | implemented: polls `aria2.tellStatus`, follows `followedBy`, prints aria2c's "Download Results" table, exit code of the last failed download (or 7 if any is still in progress) |
| Console progress readout | missing: only start/complete/error notices |
| `-h` / `--help=#tag` | partial: prints this client's usage, not aria2c's tagged help |

| RPC method | Status |
|---|---|
| all 36 of `system.listMethods` (`aria2.*`, `system.multicall`, `system.listMethods`, `system.listNotifications`) | implemented in `rpc` mode, JSON-RPC and XML-RPC, with the token placed as aria2 expects (inside each call for multicall) |
| WebSocket notifications (`aria2.onDownloadStart` …) | missing: HTTP only |

## Kubo (0.44 command set)

Requests follow go-ipfs-cmds' HTTP client: `POST /api/v0/<path>?<options>&arg=…`, `User-Agent: go-ipfs-cmds/http`, multipart `file` parts with `application/x-directory` for folders, `--api` / `$IPFS_PATH/api` / `~/.ipfs/api` for the address, `--api-auth`, Kubo's error lines and exit codes, `--enc=json|text`, and the text encoders listed as implemented. The last column marks commands covered by the comparison run against a real `ipfs` (93 cases).

Totals: 108 implemented, 84 partial (31 group help pages, 53 commands that print JSON where Kubo has a text encoder), 18 missing (commands that run inside the `ipfs` binary against its own repo).

| `ipfs` command | Status | Checked against real `ipfs` |
|---|---|---|
| `add` | implemented | yes |
| `bitswap` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `bitswap ledger` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `bitswap reprovide` | implemented |  |
| `bitswap stat` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `bitswap wantlist` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `block` | partial: lists subcommands; Kubo's help prose is not carried | yes |
| `block get` | implemented | yes |
| `block put` | implemented | yes |
| `block rm` | implemented | yes |
| `block stat` | implemented | yes |
| `bootstrap` | implemented | yes |
| `bootstrap add` | implemented |  |
| `bootstrap list` | implemented | yes |
| `bootstrap rm` | implemented |  |
| `bootstrap rm all` | implemented |  |
| `cat` | implemented | yes |
| `cid` | partial: lists subcommands; Kubo's help prose is not carried | yes |
| `cid base32` | implemented | yes |
| `cid bases` | implemented | yes |
| `cid codecs` | implemented | yes |
| `cid format` | implemented | yes |
| `cid hashes` | implemented |  |
| `cid inspect` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `commands` | implemented | yes |
| `commands completion` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `commands completion bash` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `commands completion fish` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `commands completion zsh` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `config` | implemented | yes |
| `config edit` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `config profile` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `config profile apply` | implemented |  |
| `config replace` | implemented |  |
| `config show` | implemented | yes |
| `daemon` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `dag` | partial: lists subcommands; Kubo's help prose is not carried | yes |
| `dag export` | implemented |  |
| `dag get` | implemented | yes |
| `dag import` | implemented |  |
| `dag put` | implemented |  |
| `dag resolve` | implemented | yes |
| `dag stat` | implemented | yes |
| `dht` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `dht findpeer` | implemented |  |
| `dht findprovs` | implemented |  |
| `dht get` | implemented |  |
| `dht provide` | implemented |  |
| `dht put` | implemented |  |
| `dht query` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `diag` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `diag cmds` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `diag cmds clear` | implemented |  |
| `diag cmds set-time` | implemented |  |
| `diag datastore` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `diag datastore count` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `diag datastore get` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `diag datastore put` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `diag healthy` | implemented |  |
| `diag profile` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `diag sys` | implemented |  |
| `files` | partial: lists subcommands; Kubo's help prose is not carried | yes |
| `files chcid` | implemented |  |
| `files chmod` | implemented |  |
| `files chroot` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `files cp` | implemented |  |
| `files flush` | implemented |  |
| `files ls` | implemented | yes |
| `files mkdir` | implemented | yes |
| `files mv` | implemented |  |
| `files read` | implemented |  |
| `files rm` | implemented |  |
| `files stat` | implemented | yes |
| `files touch` | implemented |  |
| `files write` | implemented |  |
| `filestore` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `filestore dups` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `filestore ls` | implemented |  |
| `filestore verify` | implemented |  |
| `get` | implemented | yes |
| `id` | implemented | yes |
| `init` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `key` | partial: lists subcommands; Kubo's help prose is not carried | yes |
| `key export` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `key gen` | implemented | yes |
| `key import` | implemented |  |
| `key list` | implemented | yes |
| `key ls` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `key rename` | implemented |  |
| `key rm` | implemented | yes |
| `key rotate` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `key sign` | implemented |  |
| `key verify` | implemented |  |
| `log` | partial: lists subcommands; Kubo's help prose is not carried | yes |
| `log level` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `log ls` | partial: prints the JSON reply; Kubo's text encoder not ported | yes |
| `log tail` | implemented |  |
| `ls` | implemented | yes |
| `mount` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `multibase` | partial: lists subcommands; Kubo's help prose is not carried | yes |
| `multibase decode` | implemented |  |
| `multibase encode` | implemented | yes |
| `multibase list` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `multibase transcode` | implemented |  |
| `name` | partial: lists subcommands; Kubo's help prose is not carried | yes |
| `name get` | implemented |  |
| `name inspect` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `name publish` | implemented | yes |
| `name pubsub` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `name pubsub cancel` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `name pubsub state` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `name pubsub subs` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `name put` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `name resolve` | implemented | yes |
| `object` | partial: lists subcommands; Kubo's help prose is not carried | yes |
| `object data` | implemented |  |
| `object diff` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `object get` | implemented |  |
| `object links` | implemented |  |
| `object new` | implemented |  |
| `object patch` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `object patch add-link` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `object patch append-data` | implemented |  |
| `object patch rm-link` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `object patch set-data` | implemented |  |
| `object put` | implemented |  |
| `object stat` | implemented | yes |
| `p2p` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `p2p close` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `p2p forward` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `p2p listen` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `p2p ls` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `p2p stream` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `p2p stream close` | implemented |  |
| `p2p stream ls` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `pin` | partial: lists subcommands; Kubo's help prose is not carried | yes |
| `pin add` | implemented | yes |
| `pin ls` | implemented | yes |
| `pin remote` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `pin remote add` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `pin remote ls` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `pin remote rm` | implemented |  |
| `pin remote service` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `pin remote service add` | implemented |  |
| `pin remote service ls` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `pin remote service rm` | implemented |  |
| `pin rm` | implemented | yes |
| `pin update` | implemented |  |
| `pin verify` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `ping` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `provide` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `provide clear` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `provide once` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `provide stat` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `pubsub` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `pubsub ls` | implemented |  |
| `pubsub peers` | implemented |  |
| `pubsub pub` | implemented |  |
| `pubsub reset` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `pubsub sub` | implemented |  |
| `refs` | implemented | yes |
| `refs local` | implemented | yes |
| `repo` | partial: lists subcommands; Kubo's help prose is not carried | yes |
| `repo gc` | implemented |  |
| `repo ls` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `repo migrate` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `repo stat` | implemented | yes |
| `repo verify` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `repo version` | implemented | yes |
| `resolve` | implemented | yes |
| `routing` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `routing findpeer` | implemented |  |
| `routing findprovs` | implemented |  |
| `routing get` | implemented |  |
| `routing provide` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `routing put` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `routing reprovide` | implemented |  |
| `shutdown` | implemented |  |
| `stats` | partial: lists subcommands; Kubo's help prose is not carried | yes |
| `stats bitswap` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `stats bw` | implemented | yes |
| `stats dht` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `stats provide` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `stats repo` | implemented | yes |
| `stats reprovide` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `swarm` | partial: lists subcommands; Kubo's help prose is not carried | yes |
| `swarm addrs` | partial: prints the JSON reply; Kubo's text encoder not ported | yes |
| `swarm addrs autonat` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `swarm addrs listen` | implemented |  |
| `swarm addrs local` | implemented | yes |
| `swarm connect` | implemented |  |
| `swarm disconnect` | implemented |  |
| `swarm filters` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `swarm filters add` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `swarm filters rm` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `swarm peering` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `swarm peering add` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `swarm peering ls` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `swarm peering rm` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `swarm peers` | implemented | yes |
| `swarm resources` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
| `update` | partial: lists subcommands; Kubo's help prose is not carried |  |
| `update check` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `update clean` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `update install` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `update revert` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `update versions` | missing: runs inside the ipfs binary on its own repo, not over /api/v0 |  |
| `version` | implemented | yes |
| `version check` | implemented |  |
| `version deps` | partial: prints the JSON reply; Kubo's text encoder not ported |  |
