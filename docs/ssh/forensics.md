# SSH attempts in TrikeShed: forensics

Four SSH attempts exist in this repository's history. Each is named by the ref that
holds it; none of the refs was deleted. Read with `git log --all -- 'src/*ssh*'`.

## Attempt 0 - reactor stand-in (July to October 2026)

- Refs: `845404ae9` (added, 2026-07-21), `4790932e5` (last version), `823e8700b`
  (removed, 2026-10-07).
- Code: `src/commonMain/kotlin/borg/trikeshed/reactor/SshMeshTransport.kt` (a
  `Tunnel` over a `TlsEndpoint`: `write` goes to the TLS upstream, `read()` is
  `emptyFlow()`), `src/nativeMain/kotlin/borg/trikeshed/litebike/SshTunnel.kt`
  (`write` is empty, `read()` is `emptyFlow()`), and a `SshMeshTransportTest`.
- What it was: an SSH-shaped seam, not SSH. No identification, packets, key
  exchange, authentication or channels. The name was the whole protocol claim.
- Why it ended: `823e8700b`, "one ReactorEndpoint, one HTTP listener, one HTTP
  error; protocol stand-ins removed". Nothing of it is left.

## Attempt 1 - concentric reactor (2026-11-05)

- Refs: `effa79b47` "Implement pure PRELOAD and CCEK concentric SSH client",
  branch `origin/concentric-ssh-client-4276788175426846894` (PR #1113, merged),
  integrated by `48803de52`.
- Code: `SshConcentricReactor.kt` (211 lines), `SshCipher.kt` (283 lines: inline
  ChaCha20/Poly1305 over `IntArray` state), `SshTypes.kt`, and
  `SshConcentricReactorTest.kt` (105 lines).
- What it was: a `ReactorEndpoint`/`SessionChannel` with NUID capability and
  subnet gating, a channel pipeline, and RFC 4253 binary-packet framing. It had
  no key exchange, no host key, no authentication and no channels: the verbs it
  knew (`kexinit`, `service_request`, `channel_data`, ...) were turned into framed
  packets and handed back, never onto a wire. Padding was zero, not random.
- Tests: 4, all self-referential - its own ChaCha20 encrypt/decrypt round trip,
  Poly1305 determinism, frame/unframe round trip, and NUID gating plus drain. No
  RFC or OpenSSH vector, no peer, no handshake.
- Why it ended: `b413a015e` (2026-11-29 D3M checkpoint) deleted `SshCipher` and
  `SshConcentricReactor` with its test, and added a real protocol implementation.
  The NUID gating idea survived as `SshClientElement`.

## Attempt 2 - RFC 4253/4251/4252/4254 implementation (2026-11-29)

- Refs: `b413a015e` (D3M checkpoint), recorded in `docs/d3m/2026-11-29.md`.
- Code: `SshTransport` (identification, curve25519/ecdh key exchange, strict
  kex, rekeying), `SshPacket` (chacha20-poly1305@openssh.com, AES-GCM, AES-CTR
  with HMAC-SHA2 plain and encrypt-then-MAC), `SshKeys` (OpenSSH private-key
  parse, ed25519/rsa/ecdsa signature verification), `SshAuth` (password and
  publickey, both roles), `SshConnection` (channels, windows, exec,
  direct-tcpip, server sessions), `SshServerElement`, `SshClientElement`,
  `SshWire`.
- Tests: `SshTest` 11 and `SshOpenSshTest` 1 - the first tests against a real
  peer: the installed OpenSSH client against the Kotlin server over loopback,
  under every cipher/MAC/key-exchange combination.
- Why it superseded attempt 1: it speaks the protocol to OpenSSH rather than
  framing messages for itself.

## Attempt 3 - bounds and shutdown (2026-12-01, 2026-12-02)

- Refs: `b3d20bb4f` (S70), `441e96ffd` (S85, S86), on `master` and the
  `goal/gaps-serve-*` line.
- Changes: a wire that cannot close no longer stops a connection's drain or
  leaves its reader half done; a wire that has not logged in is disconnected at
  the login grace (120 s) and refused past `MaxStartups` (10) before a byte of it
  is read; a tracker's answer is read to a bound, not to `Int.MAX`.
- Tests: `SshServerLoginTest` 4 (virtual time), `SshTest` 12. Each was shown red
  on the unchanged jar and green after.

## Attempt 4 - direct channels and the client half (2026-12-07)

- Refs: `2943ceee9` (D3M checkpoint), recorded in `docs/d3m/2026-12-07.md`.
- Changes: `SshDirect.kt` (`tcpDirect`), `SshClientOpenSshdTest` (the Kotlin
  client against a real OpenSSH sshd), `SshHttpOverSshTest` (`ssh -W` through
  the server to a local HTTP server).
- Tests now: `SshTest` 12, `SshServerLoginTest` 4, `SshOpenSshTest` 1,
  `SshClientOpenSshdTest` 1, `SshHttpOverSshTest` 1 (19).

## What the record says about the attempts

- The first two attempts were shaped like SSH and could not talk to SSH: one had
  no protocol at all, the other had framing but no exchange, auth or channels,
  and its tests could not tell that from outside.
- Every attempt that survived is tested against something it did not write:
  the OpenSSH client, sshd, or a bound measured with virtual time.
- The current implementation is the union of attempts 2 to 4. Its own tests are
  thin for the amount of protocol it carries: there is no unit vector for any
  packet codec, no test of the field reader's malformed inputs, no test of the
  key file's failure modes, and the crypto primitives under it are checked only
  through SSH sessions against OpenSSH.

This branch (`ssh/clean-20261216`) is the clean, better-tested implementation:
the same protocol surface, one responsibility per file, and tests that pin each
layer independently - RFC and NIST vectors for the primitives against the JDK's
own implementations, codec round trips and tamper cases, malformed field and key
inputs, channel-window and concurrency cases, and the existing OpenSSH interop.
