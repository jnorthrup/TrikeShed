# Ring 2: actor concurrency and storage

25 December 2026 · @JimN's brief
Read-only look at TrikeShed `6008d56ca9f8` and mlir-nix `f58ba1c50800`.
Standards: *Key Management Interoperability Protocol Specification Version 2.1*, OASIS Standard,
14 December 2020 (`[KMIP-2.1]`); *Content Management Interoperability Services (CMIS) Version
1.1*, OASIS Standard, 23 May 2013 (`[CMIS-1.1]`).

## 1. What Ring 2 is

Ring 2 is the core-pinned actor layer: one outermost subnet per core, each draining bounded
windows out of the rings (1-4 KiB of L1-sized rows), handing out immutable `val` slices with
zero copy, and persisting content by hash. `mlir-nix/docs/SYNAPSE-KERNEL.md` §9 states the
multi-core rule: "each core runs its own outermost subnet, and a synapse between two cores is the
only memory they share: one producer writes the count, one consumer writes the head, and no lock
is needed." §5 states the memory rule: every buffer is a lane or a ring in a frame; "there is no
heap in the steady state"; a page past a lane's first page comes from a ring of free pages owned
by the outermost subnet.

The two OASIS anchors are the storage semantics:

- **KMIP 2.1** for a key's identity, attributes and lifecycle state;
- **CMIS 1.1** for a content-addressed object's identity, properties, content stream and
  version series.

Neither is a wire protocol the harness speaks. They supply the nouns and the lifecycle, and the
harness stores objects in its existing CAS.

## 2. What exists today (anchors)

| What | Where | State |
|---|---|---|
| Ring with power-of-two room, head, count, oldest-first index | mlir-nix `include/Composite/TrikeShedCore.td` (`TS_LaneType` line 221; "The ring" line 251), `lib/Composite/CursorLowering.cpp` (`ringOf` line 448, `ringPlace` line 452; `AppendLowering` ring branch line 1354; `DrainLowering` ring branch line 1472) | Built; `test/mlir/lane-ring.mlir`, `lane-ring-invalid.mlir` |
| Kotlin ring | TrikeShed `src/commonMain/kotlin/borg/trikeshed/collections/RingSeries.kt` (`class RingSeries<T>` line 27, `mask` line 37, `head` line 39, `count` line 40, `append` line 53) | Built; `RingAndSeriesTest` recorded in `docs/gaps/core.md` row C43 |
| Mutable series and paged fill | `collections/MutableSeries.kt` (`interface MutableSeries<T> : Series<T>, Snapshotable<T>`, line 22), `collections/ChunkedMutableSeries.kt` (`class ChunkedMutableSeries<T>`, line 37) | Built |
| 16 KiB page arena | `cas/CursorTrie.kt` (`TRIE_PAGE = 16384` line 28; `class LaneTrie` line 273, `perPage = TRIE_PAGE / width` line 278) | Built |
| Synapse ring and field record | `src/jvmMain/kotlin/borg/trikeshed/cursor/SynapseRing.kt` (`class SynapseRing`, capacity power of two, `SlabSubscriber.onSlab(slab, count, epoch, nanoStart, nanoEnd)`), `src/commonMain/kotlin/borg/trikeshed/cursor/FieldSynapse.kt` (24-byte record: opcode, phase, methodIdx, addr, seq, nano, callsiteHash, templateIdx) | Built |
| Userspace uring facade and contract | `userspace/FunctionalUringFacade.kt` (`UserspaceChannelBackend` line 40, `FunctionalUringFacade` line 92, `companion object Key` line 100), `userspace/UringOp.kt`, `userspace/EmulatedRing.kt`, `userspace/MemoryMapping.kt`, `btrfs/BtrfsUringFileVolume.kt` | Built; PRELOAD.md lines 373-389, 437-445 |
| Content identity | `job/ContentId.kt` (`data class ContentId`, `sha256:<64 lowercase hex>`, `of(bytes)` = sha256), `cas/ContentAddress.kt` (`interface ContentAddress { val id: ContentId; val size: Long }`) | Built |
| Merkle tree over CAS | `cas/TreeCas.kt` (`FANOUT = 64` line 47, `treeOf` line 58, `rootOf` line 74, `leafCid` line 80, `foldRow` line 89 joining child hex with `'\n'`, each row hashed by `ContentId.of` = SHA-256) | Built |
| Line CAS spine | `cas/LineCas.kt` (`contentOf` line 60 = `ContentId.of(line.trim())`, `spineCid` line 125), `cas/LineCasSpineIsam.kt` | Built |
| Persistent CAS volume | `cas/VolumeCasStore.kt` (`class VolumeCasStore`, `put` line 70, `get` line 91, `manifest` line 114, `sync` line 119), `cas/CasManifest.kt` (`data class CasManifest`), `cas/FileTreeManifest.kt` | Built |
| Btrfs image / userspace volume / reflink store | `btrfs/UserspaceBtrfs.kt` (`class UserspaceBtrfs` line 26), `btrfs/BtrfsUringFileVolume.kt`, `btrfs/BtrfsReflinkStore.kt` (`class BtrfsReflinkStore` line 52), `btrfs/BtrfsPegCache.kt` (`: CoroutineContext.Element`, line 38) | Built (the `docs/airgap` evidence records the limits) |
| Escape/linearity precedent in the compiler | mlir-nix `docs/SEA-OF-NODES.md`, `include/NixDialect/Son.td` (`son.release` line 195, `arg_forced` line 159) | Built; the frame-release verifier is the model for `MustConsumeOnce` |

What is **absent**: no file in either repository names Pony or a reference capability (`iso`,
`trn`, `val`, `ref`, `box`, `tag` as a capability system), Perceus, MVS, KMIP or CMIS. The
`mvs` and `uring` dialects are specified in 02-deontic-ods.md; the object profiles below are the
specification.

## 3. The bounded windows: 1-4 KiB

`TRIE_PAGE = 16384` is the paging unit of `LaneTrie` and of the `trikeshed` lane lowering. The
1-4 KiB window is a **slice** of a lane page, not a different page size:

- a lane holds rows of cells; `trikeshed.size` is the published count, `trikeshed.at` row `i` is
  at `(head + i) & (q - 1)`;
- `uring.acquire` claims the rows the lane currently holds, `uring.window` returns one
  `!trikeshed.series<T_i>` per column, and `uring.release` advances the head by the window's
  count in O(1) (`CursorLowering.cpp` lines 1472-1478: `head += count; count = 0`);
- the window's byte size is `count * sizeof(T)`. A ring room `q` of 512 rows of `i16` is
  1 KiB; 2048 rows of `i16` is 4 KiB; `q` is a power of two because `RingSeries` and the
  `trikeshed` lane require it (`RingSeries.kt` lines 32-35; `TrikeShedDialect.cpp` lines 45-48).
- the 16 KiB page holds up to 16 of the smallest window; a window never crosses a page because
  the ring's rows are one lane's and the lane's pages are contiguous runs (`CursorLowering.cpp`,
  `LaneColumn::runs`).

The lease is the enforcement: `!uring.lease<ring q, T...>` (02-deontic-ods.md §5) is consumed
exactly once by `uring.release`, after every `uring.window` view. That is the brief's "drains
bounded 1-4 KiB L1 windows with zero-copy slice fan-out".

## 4. Reference capabilities: the bridge between the brief's names and the IR

The prior art is Pony's reference capabilities (`iso`, `trn`, `val`, `ref`, `box`, `tag`).
The harness uses no Pony identifier in code; the table is the mapping the `mvs`/`uring` types
implement.

| Capability (prior art) | What it allows | Harness representation | First cut? |
|---|---|---|---|
| `iso` — unique, isolated reference that can be sent | the holder is the only one able to read or write; can be sent between actors | `!uring.lease<ring q, T...>`: the unique claim on the ring's rows; the lease is not shared and `MustConsumeOnce` forces its one release | Yes (`uring.acquire`) |
| `trn` — unique with mutable access, may be read | unique mutable plus readable | `!mvs.borrow<T>` inside one seat; crossing a seat boundary is refused and reported as `Fail(EscalateToPony)` | Only within one seat; cross-seat is the escalation |
| `val` — immutable, freely shared | read-only, shareable across actors | the results of `uring.window`: `!trikeshed.series<T_i>`, read-only views valid until release | Yes |
| `ref` — mutable, aliased reference | read/write aliasing inside one actor | `!mvs.borrow<T>` with `mvs.read`/`mvs.write`; its memory effects keep the sea of nodes ordered | Yes (`mvs` dialect) |
| `box` — read-only reference to a reference | read a mutable value without mutating it | not represented; a use needing it is refused at FIR2 and the gate yields `EscalateToPony` | No (gap) |
| `tag` — opaque reference, no access | an identity with no dereference | `index`/`!deontic.cap<...>` tokens; the CCEK key identity | Yes, as types only |

Rule: a `val` window cannot be mutated, a `ref` borrow cannot escape its seat, and a use that
would need a capability the IR does not have is an `escalate_to_pony` outcome, never a
use-after-free or a data race.

## 5. Storage: KMIP and CMIS over the CAS

### 5.1 KMIP 2.1 key lifecycle

A key is a KMIP managed object with a Unique Identifier, an Object Type (Symmetric Key, Public
Key, Private Key, Secret Data, Opaque Object, Certificate), attributes (Cryptographic Algorithm,
Key Length, Key Usage Mask, Activation Date, Deactivation Date, Initial Date, State), and a
lifecycle state: `Pre-Active`, `Active`, `Deactivated`, `Compromised`, `Destroyed` (KMIP 2.1
managed-object state model). The harness's operations and their mapping:

| KMIP operation | Harness action | Anchor |
|---|---|---|
| Create / Register | Hash the wrapped key material into `ContentId`; write the leaf to the CAS; record the object's attribute row with state `Pre-Active` | `cas/VolumeCasStore.kt` `put(bytes)` line 70; `job/ContentId.kt` |
| Locate / Get | Look up by `ContentId` in the CAS manifest; read the leaf; return a read-only `Series<Byte>` window | `cas/VolumeCasStore.kt` `get(cid)` line 91; `cas/CasManifest.kt` |
| Activate / Deactivate / Revoke (Compromise) / Destroy | Advance the lifecycle state in the object's attribute record; Destroy removes the leaf from the CAS and records the tombstone | `cas/VolumeCasStore.kt` `delete(cid)` line 104; `cas/CasManifest.kt` |

The Unique Identifier is a `ContentId.value` (`sha256:` + 64 lowercase hex digits). The key
material is never plaintext in the CAS: the leaf is the wrapped bytes (the wrapping algorithm is
not specified here; the harness only stores bytes and their hash). No KMIP TTLV encoding, no TLS,
no KMIP server is implemented, and none is required: the OASIS document is the source of the
object model and lifecycle names.

### 5.2 CMIS 1.1 content-addressed objects

| CMIS 1.1 concept | Harness representation |
|---|---|
| Repository | the CAS root (`cas/VolumeCasStore.kt` / a `LaneTrie` root) |
| Object id | `ContentId.value` (`sha256:<64 hex>`) |
| Object type | a `Cursor` schema (`!trikeshed.cursor<"Object", [...]>`) with the CMIS base properties it carries |
| Properties | a row of the object's property `Cursor`; immutable after creation except the lifecycle state |
| Content stream | the CAS leaf bytes; `ContentAddress { id, size }` (`cas/ContentAddress.kt`) is its identity |
| Version series | the `LineCas`/`TreeCas` spine of the object's successive content ids (`cas/LineCas.kt`, `cas/TreeCas.kt` `treeOf`/`rootOf`) |
| Folder | a `Series<ContentId>` of member objects |
| Query, ACL, change log, renditions, multi-filing, policy | **Refused** in the bounded subset |

The CMIS anchor is the object model only. The delivery bindings (AtomPub, Web Services, browser
JSON) are not used; a CMIS object is read and written through the CAS and the ring.

### 5.3 The Merkle CAS trie

`cas/TreeCas.kt` is the existing Merkle tree over content-addressed rows:

- `leafCid(node: LineNode) = ContentId.of(node.linkedKey.encodeToByteArray())` (line 80);
- `foldRow(row)` hashes each `FANOUT = 64` group: the children's `hex` joined by `'\n'`, then
  `ContentId.of` (SHA-256) (lines 89-99);
- `treeOf(spine)` returns level 0 = leaf CIDs, then branch rows, the last level the root
  (line 58); `rootOf(spine)` is the last row's single CID (line 74);
- `cas/LineCas.kt` `spineCid` (line 125) is the fanout-1 fold over the same operator.

This is the "Rainbow-Tree" of the brief: a Merkle hierarchy over the CAS whose nodes are content
ids. The "Rainbow-Box" is the sealed witness bundle specified in 07-proof-spine.md. Neither name
is in either repository.

## 6. The gap (G3) and where it lands

| Missing piece | Exact place | What closes it |
|---|---|---|
| `mvs` dialect and `!mvs.borrow<T>` | `mlir-nix/include/NixDialect/UringLease.td` (`Mvs_BorrowType`, `Mvs_BorrowOp`, `Mvs_ReadOp`, `Mvs_WriteOp`, `Mvs_EndOp`), `lib/Dialect/UringLeaseDialect.cpp` | G0, 02-deontic-ods.md §5 |
| `uring` dialect and `!uring.lease<ring q, T...>` | `mlir-nix/include/NixDialect/UringLease.td` (`Uring_LeaseType`, `Uring_AcquireOp`, `Uring_WindowOp`, `Uring_ReleaseOp`), `lib/Dialect/UringLeaseDialect.cpp` | G0, 02-deontic-ods.md §5 |
| `MustConsumeOnce` trait and verifier | `mlir-nix/include/NixDialect/LinearTraits.h` (`mlir::linear::MustConsumeOnce`, `verifyMustConsumeOnce`) | G0, 02-deontic-ods.md §5.2 |
| FIR2 check for borrows/leases | `TrikeShed/src/kirPlugin/kotlin/borg/trikeshed/mlir/` (new `DeonticFirCheck.kt`, invoked after Fir2Ir by `IrToKirRegistrar`, line 1382) | G0/G2, 02-deontic-ods.md §6 |
| KMIP object profile | this document §5.1; if it becomes code, a property record and a lifecycle transition over `cas/VolumeCasStore.kt` and `cas/CasManifest.kt` | No code today; no OASIS wire protocol is required |
| CMIS object profile | this document §5.2; properties as a `Cursor` row over the existing `cas` package | No code today |
| Perceus reuse / no-heap steady state | existing `RingSeries` / `trikeshed.lane` ring (append overwrites the oldest, count/head mask), `SYNAPSE-KERNEL.md` §5; no new code specified | No gap: the ring's append/evict is the reuse mechanism already |

Acceptance for the dialect part is in 02-deontic-ods.md §7. For the storage profile: an object's
`ContentId` equals `ContentId.of(leafBytes)` and is the same id after a round trip through
`cas/TreeCas.rootOf`; a KMIP `Destroy` leaves a tombstone and no leaf; a CMIS object's version
series is the `TreeCas`/`LineCas` spine.
