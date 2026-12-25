# Build and proof spine: witnesses, DSS, the sea of nodes, Rainbow-Box and Rainbow-Tree

25 December 2026 · @JimN's brief
Read-only look at TrikeShed `6008d56ca9f8` and mlir-nix `f58ba1c50800`.
Standard: *Digital Signature Service Core Protocols, Elements, and Bindings Version 2.0*,
OASIS Committee Specification 02, 11 December 2019 (`[DSS-2.0]`); DSS 1.0 is the OASIS
Standard (11 April 2007).

## 1. The claim of the spine

The harness's invariants are discharged by the compiler, not by a run-time check or an external
prover:

1. capability scope and static CCEK resolution — the `deontic` dialect's verifier and the FIR2
   check;
2. bounds — a ring's room is a type parameter and a power of two (`trikeshed.lane` verifier);
3. ownership and linearity — the `MustConsumeOnce` trait on `!mvs.borrow` and `!uring.lease`;
4. bounded policy — XACML 3.0 in the closed subset of 04-ring1-xacml-gate.md, evaluated when the
   IR is built (no loop, no call);
5. the transport's ordering — the VIRTIO release/acquire of the ring's index is in the IR.

Each discharged obligation becomes a **witness**: a small record naming the op, the law, the
standard clause and the verifier that checked it. The witnesses are hashed into a Merkle CAS
trie (the "Rainbow-Tree"), sealed with the boot image in a signed manifest (the "Rainbow-Box"),
and stored as a Nix content-addressed derivation output. The image carries the sealed bundle
and can recompute any leaf's hash and the root in O(log n) (the refinement ladder in
`cas/TreeCas.kt`'s comment, lines 28-31).

**Names.** Neither repository contains the strings "Rainbow-Box" or "Rainbow-Tree" (grep over
both trees: 0 lines). They are the brief's names. This document defines them:

- **Rainbow-Box**: the sealed, signed manifest of a build: the witness leaves, their root
  digest, the standards citations, the policy documents' digests, and the image digest. It is a
  content-addressed object: its address is the SHA-256 of its canonical bytes.
- **Rainbow-Tree**: the Merkle trie over witness leaves, with the existing `TreeCas` fold
  (fanout 64, SHA-256, children's hex joined by `'\n'`). Its root is the attestation digest in
  the Rainbow-Box.
- **Witness**: one discharged compiler obligation, one leaf.

## 2. What exists today (anchors)

| What | Where | State |
|---|---|---|
| The sea of nodes and its must-force/release analysis | mlir-nix `docs/SEA-OF-NODES.md`; `include/NixDialect/Son.td` (`son.defer` line 183, `son.release` line 195, `arg_forced` line 159); `lib/Eval/Eval.cpp` (`frameReads` comments around line 680); `lib/Dialect/SonDialect.cpp` (`ReleaseOp::verify` line 343, `SonReleasePass` line 622) | Built; the existing precedent for a compiler-proven linearity property |
| Nix store hashing and paths | mlir-nix `include/Nix/Store.h` (`enum class HashAlgo { MD5, SHA1, SHA256, SHA512 }` line 147; `Hash`, `HashSink`, `hashString` line 175, `hashFile` line 177, `parseHash` line 180); `lib/Store/Hash.cpp` (`algoName` line 36, `hashString` line 47); `lib/Store/StorePaths.cpp`, `LocalStore.cpp` | Built |
| Ed25519 sign/verify in MLIR | mlir-nix `lowered/nixstore/Ed25519.mlir` (RFC 8032; `mlnix_ed25519_verify_b64` line 786, `mlnix_ed25519_sign` line 832, `mlnix_ed25519_pk` line 808) called from `lib/Eval/StoreBuiltins.cpp` lines 13-14, 752-761 (`cryptoVerify`, `cryptoSign`) | Built |
| Ed25519 in Kotlin | TrikeShed `src/commonMain/kotlin/borg/trikeshed/ipns/Ed25519.kt` (`Ed25519.sign`, `Ed25519.verify`, `Ed25519.publicKey`), used by `ssh/SshKeys.kt` | Built |
| Content identity | TrikeShed `src/commonMain/kotlin/borg/trikeshed/job/ContentId.kt` (`sha256:` + 64 lowercase hex; `ContentId.of(bytes)` = SHA-256 of canonical CBOR for a ConfixDoc) | Built |
| Merkle tree over CAS | TrikeShed `cas/TreeCas.kt` (`FANOUT = 64` line 47; `treeOf` line 58; `rootOf` line 74; `leafCid` line 80 = `ContentId.of(node.linkedKey.encodeToByteArray())`; `foldRow` lines 89-99 joins each group's `hex` with `'\n'` and hashes with `ContentId.of`) | Built; leaves are `LineNode`s today |
| Line CAS and CAS manifest | TrikeShed `cas/LineCas.kt` (`contentOf` line 60, `spineCid` line 125), `cas/CasManifest.kt` (`data class CasManifest(cids, metadata)`, `contentId()` = `MANIFEST1\n` + sorted cids + `META\n` + size + metadata, hashed by `ContentId.of`), `cas/VolumeCasStore.kt` | Built |
| Nix CLI and binary caches | mlir-nix `docs/NIX-CLI.md` (the `nix` command, flakes, binary caches whose narinfo signatures are checked with ed25519) | Built |
| DSS | — | **Absent**: 0 hits for "DSS" / "OASIS" in both trees |

## 3. The witness record

A witness is one `Series<Byte>` record in a canonical text form. The first cut:

```
witness/v1
dialect: deontic | mvs | uring | mach | trikeshed
op:      <op name, e.g. deontic.gate>
subject: <symbol or SSA name path, deterministic>
law:     <the verifier's law, one sentence>
standard: <OASIS id and clause, or "none">
verifier: <source file and function>
result:  checked
```

The leaf CID is `ContentId.of(bytes)` (`sha256:` + 64 lowercase hex), the same hash as every
other content id in TrikeShed. A witness is produced only by a verifier or a lowering that ran:
a pass that did not run produces no witness.

The witness kinds of the first cut:

| Witness | Produced by | Law | Standard |
|---|---|---|---|
| `cap-in-scope` | `deontic.gate` verifier | the cap is an argument of the gate's function or of an enclosing `deontic.with_layer`'s region | XACML 3.0 §3.1 (PEP), §7.2 |
| `policy-bounded` | `deontic.policy` verifier | the PolicySet parses and every element is in the closed subset | XACML 3.0 §3.3, §5.1, §5.14, §5.21 |
| `credit-first` | `deontic-to-trikeshed` lowering | `credit <= 0` yields `channel_full` without reading the policy | AMQP 1.0 Part 2 §2.6.7 |
| `outcome-total` | `deontic-to-trikeshed` lowering | every `deontic.outcomeFold` has both regions and each yields the op's result types | none (IR law) |
| `lease-linear` | `MustConsumeOnce` verifier | every lease/borrow has exactly one `uring.release` / `mvs.end`, after every read of it and of what a view gave; a leased ring is only read | none (IR law) |
| `ring-room` | `uring.acquire` verifier and `trikeshed.lane` verifier | the ring's room is a power of two, and the lease's | none (IR law; RingSeries) |
| `packed-order` | `virtio` ring helpers (G1) | the descriptor's flags are stored release before notify, and read acquire before the buffer | VIRTIO 1.2 §2.8.1, §2.8.21.1.1, §2.8.22 |

## 4. The sea of nodes: where the witnesses are minted

mlir-nix's `son` dialect is the sea of nodes (`include/NixDialect/Son.td`, `docs/SEA-OF-NODES.md`).
It already carries a compiler-proven linearity property: `son.release` says what a call's frame
keeps when it returns and is derived by `son-release` from the must-force set; `ReleaseOp::verify`
(`lib/Dialect/SonDialect.cpp` line 343) refuses a release that a cell passed on can still read, and
refuses a second release in one frame. `MustConsumeOnce` is the same kind of rule for ring
windows and borrows:

- it is checked by the op verifier before any lowering (`LinearTraits.h`,
  02-deontic-ods.md §5.2);
- the check is on the IR, not on a run: it is the witness;
- lowering keeps the invariant (the release is the last read of the window), and the lowered
  `trikeshed.drain` ring branch is the same two stores (`CursorLowering.cpp` lines 1472-1478).

The sea of nodes' role in the spine is the inlining of `deontic.with_layer`: after it, there is
no handler op left in the IR, so the witness "cap-in-scope" is a property of the SSA graph that
was checked before the inline.

## 5. The Rainbow-Tree: the Merkle CAS trie

The existing `cas/TreeCas.kt` is the tree:

- `leafCid(node) = ContentId.of(node.linkedKey.encodeToByteArray())` (line 80);
- `foldRow(row)`: groups of `FANOUT = 64`, for each group the children's `hex` joined with
  `'\n'`, `ContentId.of` of the UTF-8 bytes (lines 89-99);
- `treeOf(spine)` returns level 0 = leaves, level 1..k = branch rows, last level = root
  (line 58); `rootOf(spine)` is the root (line 74).

For the witness tree, the leaves are the witness records, not `LineNode`s. The gap is small and
explicit: `leafCid` takes a `LineNode`; the witness tree needs the same fold over
`Series<ContentId>` of witness CIDs (a `treeOfLeaves(Series<ContentId>)` beside `treeOf`, or
a generalization of `treeOf` to `Series<Byte>` leaves). The root of the witness tree is the
attestation digest.

Why a trie and not one hash: the refinement ladder already described in `TreeCas.kt`'s comment
(lines 28-31) gives an O(1) whole-document equality, an O(log N) subtree probe, and a leaf
probe; a verifier can prove one witness without reading every leaf, and a changed witness
changes only its path to the root. The `cas/TreeCas.kt` tree is a `Series<Series<ContentId>>`
in memory; the persisted form is the CAS leaf store (`cas/VolumeCasStore.kt`) plus the manifest
(`cas/CasManifest.kt`).

## 6. The Rainbow-Box: the sealed manifest and the DSS signing/verifying shape

The manifest is a canonical text (or CBOR) record of:

- the format version (`rainbow-box/v1`);
- the image's ContentId (SHA-256 of the flat image bytes);
- the witness tree's root CID and the leaf count;
- the sorted list of standards citations: for each, the OASIS document's id, version,
  publication date and status (the table of 01-standards-boundary.md);
- the ContentIds of the policy documents (`deontic.policy`'s `$document` canonical XML);
- the ContentIds of the inputs: the source tree commit ids (TrikeShed `6008d56ca9f8`,
  mlir-nix `f58ba1c50800` at the time of writing).

Its address is `ContentId.of(canonicalBytes)`. Signing follows the DSS 2.0 shape without its
wire bindings:

| DSS 2.0 protocol element | Harness |
|---|---|
| Signing protocol: client sends documents or document hashes, receives a signature | `mlnix_ed25519_sign` (`lowered/nixstore/Ed25519.mlir` line 832) over the Rainbow-Box's canonical bytes; the key is the build's Ed25519 secret key |
| Verifying protocol: client sends documents and a signature, receives valid or not | `mlnix_ed25519_verify_b64` (`lowered/nixstore/Ed25519.mlir` line 786) or TrikeShed's `Ed25519.verify` (`ipns/Ed25519.kt`); the public key is the root of trust |
| Signature property / signature elements | the Rainbow-Box record itself: the image CID, the root CID, the witness count, the standards list |
| DSS XML/JSON request/response bindings | **not used**; no DSS wire protocol is implemented |

The manifest is a Nix content-addressed derivation output: the build is a derivation (the
existing Nix machinery, `docs/NIX-CLI.md`), and the manifest's path is keyed by the hash of its
content, so the same witnesses and image always address the same object. The "box" is sealed
because the manifest names the image's digest: changing the image changes the box's address.

## 7. The gap (G5) and where it lands

| Missing piece | Exact place | What closes it |
|---|---|---|
| Witness record type and canonical bytes | TrikeShed `src/commonMain/kotlin/borg/trikeshed/cas/` (e.g. `Witness.kt`) or mlir-nix's build tool; the hash is `job/ContentId.kt`'s `ContentId.of` | §3's record; one `ContentId` per witness |
| Witness collection pass | mlir-nix `lib/Dialect/DeonticDialect.cpp` / `UringLeaseDialect.cpp` (the verifiers) plus a pass that walks the module and writes the witness list (e.g. `--emit-witness`) | §3's table; only verifiers that ran emit a witness |
| Tree over witness leaves | TrikeShed `cas/TreeCas.kt`: add `treeOfLeaves(Series<ContentId>)` or generalize `treeOf`; `FANOUT = 64` stays | Root = attestation digest |
| Rainbow-Box manifest | A new record type (e.g. TrikeShed `cas/RainbowBox.kt`) with `contentId()` like `CasManifest.contentId()` (`cas/CasManifest.kt` lines 8-18) | Canonical bytes; signed by Ed25519 |
| DSS-2.0-shaped signature envelope | The same file: manifest bytes, signature, public key, key id; verified by `Ed25519.verify` (`ipns/Ed25519.kt`) or `mlnix_ed25519_verify_b64` (`lowered/nixstore/Ed25519.mlir`) | No DSS XML binding; only the signing/verifying shape |
| Sealing into the boot image | mlir-nix `utils/mach/Makefile` (`OBJECTS` line 40) and `utils/mach/aarch64/kernel.ld`; a read-only data section holding the sealed manifest, and a boot-time verify that recomputes the root | The image's bytes are the input; the manifest names the image's ContentId |
| Nix CA derivation output | Nix derivation for the image; `include/Nix/Store.h` `HashAlgo::SHA256` (line 147), `docs/NIX-CLI.md` | Output path keyed by content hash |

Acceptance (not yet run): a build of `test/mlir/mach.mlir` with the witnesses emits a
Rainbow-Box whose root equals `TreeCas.rootOf` over the leaves; flipping one witness byte
changes the root and the box's ContentId; `mlnix_ed25519_verify_b64` accepts the signature over
the canonical bytes and rejects a mutated byte; the image's embedded manifest's image CID equals
`ContentId.of(imageBytes)`.

## 8. What this does not claim

- No external theorem prover is run. The hardware's weak-memory implementation and the OSPF
  convergence are the two items the brief reserves for one-time external proofs; they are not
  part of the compiler's witness set.
- No DSS wire protocol; no X509/TSP/time-stamping; the signature is a raw Ed25519 signature over
  canonical manifest bytes.
- "Rainbow-Box" and "Rainbow-Tree" are definitions of this specification; the existing repo
  names are `CasManifest`, `TreeCas`, `LineCas` and `ContentId`.
