# TrikeShed fetch stack vs aria2c: gap list (commit 079edba2)

Paths are relative to `src/commonMain/kotlin/borg/trikeshed/` unless they start with `src/`.

## Summary

1. **HTTP (`HtxAria2Engine`):** it does segmented, multi-mirror downloads, but everything is held in memory. Each file must be under 2 GiB, there is no resume or retry, and only the whole file is checked against an sha-1/sha-256 hash. One error in any range throws the whole download away.
2. **BitTorrent (`torrent/*`):** this is the most complete part. It handles v1/v2/hybrid metainfo, magnets (BEP 9), HTTP and UDP trackers, a lookup-only DHT, outbound uTP, BEP 19 web seeds, rarest-first, endgame, a per-piece hash check, and banning of bad peers. Missing: PEX, encryption, a choke policy and seed ratio, resume, `ws=` in magnets, hostname UDP trackers, IPv6, and more than one request in flight per web seed.
3. **IPFS:** it can store data locally as CIDv1 UnixFS (`ipfs add` compatible). Fetching from the network goes through the external Kubo `ipfs` binary, 2 MiB blocks at a time. There is no native bitswap and no trustless-gateway fetch.
4. **SSH:** there is no file-transfer path. It has `exec` (stdout fully buffered) and `direct-tcpip` tunnels only, with no SFTP or SCP. Nothing in the fetch stack uses it.
5. **No scheduler joins the three.** No code takes HTTP mirrors, a btih or torrent, and a CID for one file and races or fails over between them. `ArchiveItem.pieces` (range reads verified against torrent pieces) is only called from a test.

## Table

| aria2c feature | TrikeShed | where (file:line) | note |
|---|---|---|---|
| `--split` / `--min-split-size` | has | cli/htx/HtxAria2Engine.kt:86-88,145-160 | step = max(minSplit, len/split). Falls back to one request when no mirror answers 206 (87). |
| `--max-connection-per-server` | partial | HtxAria2Engine.kt:150 | One global semaphore of perServer × mirrors, so one mirror can take every permit. Not capped at 16. |
| `--max-concurrent-downloads` | missing | HtxAria2CliArgs.kt:104 (parsed only) | Never read. The CLI runs one engine over all URIs (cli/htx/HtxAria2Cli.kt:19-20). |
| Multiple HTTP mirrors for one file | has | HtxAria2Engine.kt:126-142,155 | Range k starts at mirror k mod n and rotates once through the mirrors. Archive.org data nodes become mirrors: agent/mirrormux/MirrorMux.kt:155,166. |
| URI selector (feedback/adaptive), server stats | missing | HtxAria2Engine.kt:131 | Plain rotation. `SourceTraffic` counts bytes (transfer/Transfer.kt:69) but nothing ranks mirrors by them. |
| `--lowest-speed-limit` | missing | HtxAria2Engine.kt:181-184 | Only a time budget per exchange: max(30 s, bytes ÷ 64 KiB/s), constant `SLOWEST` at :236. A 128 MiB range on a slow mirror waits up to about 34 min before it fails. |
| `--max-tries` / `--retry-wait` / backoff | missing | HtxAria2Engine.kt:130-141 | Each mirror is tried once per range. One range failing on every mirror fails the whole file (:141) and discards the other ranges. No `Retry-After`: it appears only in the server-side modelmux (agent/modelmux/ModelMux.kt:622). |
| `--max-file-not-found` | missing | none | A 404 is just another failed mirror. |
| `--timeout` / `--connect-timeout` | partial | htx/HtxRequest.kt:65,77; HtxAria2Engine.kt:184 | One timeout per exchange, no separate connect or idle timeout, and no CLI switch for it. |
| HTTP keep-alive / pipelining | missing | htx/HtxRequest.kt:151; htx/HtxReactorElement.kt:185-198 | Sends `Connection: close` and opens a new socket (plus TLS handshake) for every range. |
| Streaming body to disk | missing | htx/HtxReactorElement.kt:195,232 | Each response is read fully into a `ResponseAccumulator` before it is parsed. |
| Positional writes / preallocation / `--file-allocation` | missing | HtxAria2Engine.kt:28-30,151,75 | Collects everything in one `ByteArray`, then writes the file once. The torrent `downloadTo` does write sequentially through a FileChannel (torrent/TorrentSession.kt:485-495). |
| Files > 2 GiB over HTTP | missing | HtxAria2Engine.kt:146,164,232 | Refused by `require(length <= MAX_BYTES)`. The torrent path can handle them (see below). |
| `.aria2` control file / resume a partial file | missing | HtxAria2Engine.kt:71-72 | `--continue` only skips a complete file that passes the checksum. The torrent side has no resume either: its piece index is an in-memory map (TorrentSession.kt:64), and `downloadTo` opens with TRUNCATE_EXISTING (:487). |
| `--always-resume` / `--max-resume-failure-tries` | missing | HtxAria2CliArgs.kt:23,47 | Listed only so the parser can reject them. |
| `--check-integrity` of an existing file | missing | HtxAria2CliArgs.kt:106 (parsed only) | Never used. The torrent side does not recheck existing data either. |
| Whole-file checksum | partial | HtxAria2Engine.kt:218-229 | sha-1 and sha-256 only. No md5, sha-224/384/512 or adler32. The pinned length is also checked (:219). |
| Per-piece hashes from a torrent | has (torrent) / partial (HTTP) | torrent/TorrentFile.kt:123-145; MirrorMux.kt:118-138 | `verifyPiece` covers v1 SHA-1 and v2 merkle. `ArchiveItem.pieces` checks HTTP ranges against `_archive.torrent`, but `HtxAria2Engine` never calls it. The only caller is src/commonTest/.../MirrorMuxTest.kt:63-83. |
| Metalink v3/v4 (.meta4), chunk checksums | missing | HtxAria2CliArgs.kt:47-49 | No parser anywhere in the tree. |
| `.torrent` input | has | TorrentFile.kt:158-214; torrent/TorrentElement.kt:82-96 | v1, v2 and hybrid; piece layers (BEP 52); padding files; checks for unsafe paths (:323-327). The per-file `md5sum` is parsed (:231) but never checked. |
| Magnet links | partial | torrent/MagnetUri.kt:39-61 | Supports `xt` (btih hex/base32, btmh), `dn`, `tr`, `x.pe`. Ignores `ws=`, `xs=`, `as=`, `so=`. Needs tr, x.pe or DHT (TorrentEngine.kt:64-66). |
| Web seeds (BEP 19) | partial | torrent/PieceSource.kt:28-60; TorrentSession.kt:88,357-376 | Works from `url-list` and shares the picker with peers (test: TorrentSwarmTest.kt:194). But each source has **one piece in flight** (:358) and a seed that fails a piece is never retried for it. Magnet sessions get none, because the list is built at construction from `file` (:88). No BEP 17 (`httpseeds`). |
| HTTP + BitTorrent for one file at once | partial | TorrentSession.kt:357 | Only as web seeds inside a torrent session. HTTP mirrors in `Aria2Options.uris` and torrent sessions never cooperate. |
| Trackers, HTTP | has | torrent/TrackerClient.kt:55-73 | Compact IPv4 only (:30-36), no `peers6`. Tiers are flattened and the first tracker that answers wins (TorrentSession.kt:134-143,155). Not unit-tested. |
| Trackers, UDP (BEP 15) | partial | torrent/TorrentUdpTracker.kt:14-27,165-174 | **Numeric IPv4 only**: `udp://tracker.example:1337` is rejected, so most public UDP trackers fail. No BEP 41. Not tested. |
| DHT (BEP 5) | partial | torrent/TorrentDht.kt:11-18 | Iterative `get_peers` lookup only. No `announce_peer`, no answering queries, no persistent routing table, IPv4 only. `TorrentElement` builds its engine with **no DHT nodes** (TorrentElement.kt:40). `ROUTERS` are hostnames left for the caller to resolve (:24). Tested on loopback (src/jvmTest/.../TorrentDhtTest.kt:19,32). |
| PEX (ut_pex), LPD | missing | PeerWireHandler.kt:41 | The extension handshake advertises `ut_metadata` only. |
| uTP | partial | torrent/UtpManager.kt:28-30; UtpProtocol.kt:311 | Outbound, numeric IPv4, used only as a fallback when TCP connect fails (TorrentSession.kt:175-180). Has LEDBAT-style window growth. No inbound uTP. Not tested. |
| Encryption (MSE/PE), `--bt-require-crypto` | missing | none | |
| Seeding, choke policy, `--seed-ratio` / `--seed-time` | partial | TorrentSession.kt:204-211,234 | Serves verified pieces to anyone. Unchokes every peer unconditionally. No ratio or time stop. Fast-extension messages are parsed (PeerWireProtocol.kt:6-7), but the handshake does not set the fast bit (TorrentSession.kt:640). |
| `--select-file` | has (API) | TorrentSession.kt:466-475,521-525 | `downloadFile(path)` and `setPiecePriority(i, 0)`. No CLI switch. |
| `--bt-metadata-only` | partial | TorrentEngine.kt:58-73 | `addMagnet` waits for metadata, but there is no option to stop there and save the `.torrent`. |
| Peer/session caps | has (fixed) | TorrentSession.kt:173,197; TorrentEngine.kt:82 | 32 dialled and 64 total peers per session; 64 sessions. 4 blocks in flight per peer (:615). Not configurable. |
| Memory bound, torrent | partial | TorrentElement.kt:31,139; htx/client/ipfs/CidAndStore.kt:24 | The default `MemoryBlockStore` keeps **every verified piece in RAM**, so a 7 GB torrent needs 7 GB of heap. `BtrfsBlockStore` (src/jvmMain/.../BtrfsBlockStore.kt:16-36) persists pieces, but they are not rediscovered after a restart. The in-memory APIs are capped at 64 MiB / Int.MAX. |
| Rate limits (download/upload, per item or overall) | missing | none | Only rate *measurement* (`TransferRate`, transfer/Transfer.kt:82-96). |
| `-i` input file with per-download options | missing | HtxAria2CliArgs.kt:43 | Closest thing: `MirrorCatalog.of` (MirrorMux.kt:35-54) reads Turbofit JSON catalogs. |
| Session save/restore | missing | none | |
| RPC (JSON-RPC/WebSocket) | partial | torrent/TorrentHttpRouter.kt:10-77 | A small REST API for torrents only (status, add, seed, download, remove). HTTP transfers appear only as rows on `/api/transfers` (src/jvmMain/.../OroborosLcncWiring.kt:131-132). No aria2 RPC method compatibility. |
| Conditional GET / If-Modified-Since / ETag | missing | none | |
| Redirects | has | htx/HtxClientReactorElement.kt:34,249-276 | Up to 8 by default, with request headers carried over. |
| Proxy (`--all-proxy` etc.) | missing | none (no "proxy" in htx/) | `ssh` `direct-tcpip` could serve as a tunnel (ssh/SshConnection.kt:202-203), but nothing in the fetch stack uses it. |
| Certificates (`--ca-certificate`, `--check-certificate`) | unclear | reactor/TlsTypes.kt:37-48; HtxReactorElement.kt:48-50 | The config has `trustStore` and `hostnameVerification = true`, but the engine and CLI pass neither. Whether the TLS backend really validates the chain was not checked. |
| Custom headers, user agent, cookies, netrc, HTTP auth | missing | htx/HtxRequest.kt:167-169 | Always sends `User-Agent: TrikeShed` and `Accept-Encoding: identity`. `Aria2Options` has no header field. |
| Event hooks (`--on-download-*`) | missing | HtxAria2CliArgs.kt:51-52 | Callers poll `row()` (HtxAria2Engine.kt:198) or read `TorrentSession.stats`. |
| CLI parsing fidelity | partial | HtxAria2CliArgs.kt:88-111,133-142 | **Bug:** a flag with no value eats the next argument, so `--continue URL` makes the URL the flag's value and drops it (:90-94). Short forms (`-x -s -k -c -d -o -i -Z`) are rejected. `--min-split-size=1.5M` is read as 1M (:140). |
| SSH/SFTP/SCP sources | missing | ssh/SshConnection.kt:206-227 | `exec` buffers all stdout, so a fetch would have to be `exec("cat …")` held entirely in memory. No SFTP subsystem client. |
| IPFS source for a file | partial | cas/KuboContextBlockExchange.kt:14-23,64-75 | Network fetch runs through the external Kubo binary `ipfs`, one block (max 2 MiB) at a time, and the caller must walk the DAG. There is no native bitswap and no HTTP trustless gateway (`?format=raw/car`) in the fetch path. |

## How the seed manifest fits TrikeShed

- **Pins match `ArchiveItem`.** Every archive.org item in `manifest.json` carries `server`/`d1`/`d2`/`dir` and per-file `size`, `sha1`, `md5`, `crc32`, plus `path`, `destination` and `checksum` ("sha-1=…") in the shape `MirrorFile` uses (agent/mirrormux/MirrorMux.kt). Some items have no top-level `server`; their mirrors come from `d1`/`d2`.
- **Gap: no reader for this schema.** `MirrorCatalog.of` accepts only `turbofit.downloads/v1` and `turbofit.artifact-manifest/v1` (MirrorMux.kt:35-54). A `trikeshed.legal-seed-manifest/v1` branch, or reading `manifest.aria2` once `-i` exists, is needed to feed the engine.
- **The compressed index is TrikeShed-native.** The AAC file `trikeshed_meta__aacid__legal_seed_manifest__….jsonl.seekable.zst` follows the AAC naming and record rules in parse/aac/Aac.kt and the seek table in tilting/zran/SeekTable.kt, so `Aac.table` / `Aac.scan` read it through any range reader. `manifest.index.json` maps each record key to its frame and byte offset, so one record costs one frame read. This is the part aria2c has no counterpart for.
- **Torrents:** each item lists its `_archive.torrent` with btih and a magnet that has `ws=` for the archive.org web seed. TrikeShed ignores `ws=` today (see the table), so pass the `.torrent` file rather than the magnet.
- **IPFS:** no CIDs are published for these items. They are assigned at ingest by `HtxAria2Engine.fetch(store)` / `TorrentSession.downloadFile(path, store)`; `files[].cid` is left null for that.
- **Anna's Archive:** not reachable from where this was built, so no AA md5s were looked up. Each file's archive.org md5 is the key AA's md5 index uses, so the crawler can join on it.

## Where TrikeShed exceeds aria2c

- **Fetched bytes go into a content-addressed store under the CID Kubo would give them.** `HtxAria2Engine.fetch(store)` (HtxAria2Engine.kt:102-106) and `TorrentSession.downloadFile(path, store)` (TorrentSession.kt:480-484) build CIDv1 UnixFS (cas/UnixFsFile.kt:14-20; cas/IpfsBridge.kt:45-55). A test checks the root matches the one Kubo 0.43.1 gives (src/jvmTest/.../HtxAria2EngineTest.kt:49-52). IPNS publish of that root: IpfsBridge.kt:81-85. Torrent pieces are also stored by sha-256 CID (TorrentSession.kt:267-272).
- **BitTorrent v2 and hybrid support** with BEP 52 piece layers and merkle checks, plus btmh magnets (TorrentFile.kt:59-145; MagnetUri.kt:46-50). aria2 is v1-only.
- **Byte-range reads checked against torrent piece hashes from plain HTTP** (`ArchiveItem.pieces`, MirrorMux.kt:118-138). This gives verified random access into one archive.org file without fetching all of it.
- **Seekable zstd range reads from scratch** (tilting/zran/SeekTable.kt:7-70; Zstd.kt, ZstdDecoder.kt). `Aac.table` / `Aac.scan` read an Anna's Archive `.jsonl.seekable.zst` frame by frame through any range reader, and stop early (parse/aac/Aac.kt:125-149; tests: src/commonTest/.../AacTest.kt:69,85).
- **AAC parsing** of AACIDs, range names and records (Aac.kt:14-119).
- **Compressed ISAM leaves:** each leaf is a zstd frame plus a seek table and min/max fences. Dictionaries are stored by CID in the CAS (isam/IsamLeaves.kt:15-36; isam/CasLeafCodec.kt:10-32). Leaf writes can resume (IsamLeaves.kt:170). btrfs metadata envelopes in zstd or lz4 (btrfs/BtrfsMetadataCompression.kt:20-24). Reflinked CAS block store (src/jvmMain/.../BtrfsBlockStore.kt:8-36).
- **Pinned catalogs** where trust comes from the pin, not the mirror: `MirrorCatalog` (Turbofit), `ArchiveItem` (sha1 + size, private files left out), `WikipediaPage` revision sha1, and Gutenberg length pins. Destination path-escape check at MirrorMux.kt:88-92.
- **Uniform transfer rows** across HTTP, BitTorrent and IPFS, with per-source state (transfer/Transfer.kt:7-96).
- **Its own SSH client and server, uTP, and libp2p TCP/TLS/yamux with an IPNS DHT** (ipns/*), all in Kotlin with no native downloader binary. Only the Kubo path above needs a binary.

## Tests actually exercising the stack

- HTTP engine: **one** happy-path test with a single mirror (src/jvmTest/.../cli/htx/HtxAria2EngineTest.kt:26). Untested: mirror failover, checksum mismatch, the fallback to one request, the >2 GiB refusal, `--continue`, the CLI parser.
- Torrent: src/jvmTest/.../torrent/TorrentSwarmTest.kt (seed→leech, two peers, corrupt seed skipped, magnet metadata, rarest-first, endgame, web seed + peer, landing in the IPFS store) and TorrentDhtTest.kt (loopback lookup). Untested: HTTP/UDP trackers, uTP, `downloadTo`.
- MirrorMux: catalogs, mirror dedupe and cap, `pieces()` verify and reject, ArchiveItem parse (src/commonTest/.../MirrorMuxTest.kt:31-104). AAC/seekable zstd: AacTest.kt:21-85.

## Recommended order of work

For a crawler fetching about 150 archive.org items (10 MB to 7 GB) with sha1 pins, btih torrents and HTTP mirrors:

1. **Positional writes, no whole-file buffer (HTTP).** Preallocate (sparse) the output and write each range at its offset. Stream response bodies instead of accumulating them (HtxReactorElement.kt:195,232). Hash sha1 incrementally in file order, or use step 3. This removes the 2 GiB limit, which today blocks every file above 2 GiB.
2. **Control file and resume.** Persist range state (done ranges and the pins) beside the `.part` file, and pick up from it. Do the same for torrent sessions: persist the piece→CID map, or recheck an existing file against `verifyPiece`, and stop truncating in `downloadTo`.
3. **Use `_archive.torrent` as the per-piece verifier for HTTP.** Wire `ArchiveItem.pieces` / `TorrentFile.verifyPiece` into the range engine: align ranges to pieces, check each piece when it arrives, and retry only bad pieces on another mirror. The whole-file sha1 then becomes a final confirmation, not the only check. Unclear: whether `_archive.torrent` is always current with the item's files. Fall back to sha1 when it is not.
4. **Retries and mirror scoring.** Per-range retry with backoff and `Retry-After`; a max-tries limit; a lowest-speed cutoff that abandons a slow mirror; and a feedback selector built on the existing `SourceTraffic` counters. Fix the `--continue URL` parsing bug and add short options.
5. **One scheduler per file.** Take {HTTP mirrors, btih/torrent, CID} for one file and feed one piece picker (`TorrentSession.dispatch` already merges peers and web seeds). Treat archive.org data nodes as web seeds, allow several pieces in flight per web seed, and add `ws=` to magnets. Write to a disk-backed BlockStore or straight to the file, never `MemoryBlockStore`.
6. **Torrent reach.** Resolve hostnames for UDP trackers and DHT routers; IPv6 peers (BEP 7/32); PEX; turn on DHT in `TorrentElement`; tracker tier semantics.
7. **Keep-alive connection pool and keep-alive for TLS.** This cuts handshake cost when ranges are small.
8. **Lower priority for this crawler:** rate limits, Metalink, the `-i` input file with per-item options, session save, aria2-compatible RPC, encryption, choke and ratio, a native bitswap or trustless-gateway IPFS fetch to replace the Kubo binary, and SFTP.
