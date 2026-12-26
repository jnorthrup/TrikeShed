# The OASIS-bounded channelized concentric harness — omnibus specification

25 December 2026 · @JimN's brief; revised 26 December 2026
Read-only look at TrikeShed `6008d56ca9f8` (master) and mlir-nix `f58ba1c50800` (master).

This directory is the omnibus of the harness's technical specifications. Of its gaps G0 is built, in
mlir-nix `ce22cc7`; the rest is a specification. Every path
and symbol named here was read from the trees at those commits; every claim of absence was a
search of both trees, and the searches and their counts are in
[08-gap-ledger.md](08-gap-ledger.md).

## What it may ask of TrikeShed

Nothing. TrikeShed is the cross-platform codebase, and it works. The kernel takes its Kotlin as it is written. What the lowering
cannot take yet is a gap of the kernel's, listed in [08-gap-ledger.md](08-gap-ledger.md), and never a reason to refuse, gate or
rewrite code that runs. No check described in this directory belongs in TrikeShed's build: a check of an image is made where the
image is built.

## CCEK is carried, not translated

TrikeShed composes its concurrency with CCEK: the Coroutine, the Context it runs in, the Elements that context holds, and the Key
each is found by. It is Kotlin's own `CoroutineContext` ([PRELOAD.md](../../PRELOAD.md)), no package and no library, and it is the
ground of this design. The first version of these chapters put names of its own in CCEK's place. They are withdrawn:

| Withdrawn | What CCEK already has |
|---|---|
| `!deontic.cap<T>` | the Element, found by its Key in the context the coroutine runs in |
| `deontic.with_layer` | `withContext`, or `launch`, with the Element added |
| `!deontic.outcome`, `escalate_to_pony`, `channel_full` | the completion: a refusal is a negative result |
| `deontic.gate`'s `$credit` | the send into a bounded channel, which waits for room |
| `DeonticFirCheck.kt`, an error in TrikeShed's compile | nothing (above) |

What the kernel has to carry, and how far it is. The numbers are of 26 December 2026, from 13 of TrikeShed's packages imported to
`kir`; the work is G7:

| In the source | In the image | Today |
|---|---|---|
| a suspend function, `launch` | its state machine: where it resumes, and what is live across each suspension | imported. The backend refuses every suspend function that has a body (`KirClasses.kt:933`): 517 of them. `kir-suspend-live` already says what a suspension keeps |
| the context, `+`, `withContext` | the Elements a coroutine runs with | imported as calls; nothing lowers them |
| an Element and its Key | the instance a lookup finds | the Key survives the import (`kir.object "X.Key"` into `CoroutineContext.get`); nothing resolves it |
| `SupervisorJob`, join, drain | a child ends before its parent does | nothing |
| a bounded `Channel` | a ring between two coroutines | the ring is there (`!trikeshed.lane<ring q, ...>`); nothing lowers a `Channel` to it |

A suspend function is not to be rewritten as a step function for the kernel's sake. Its state machine is what the compiler makes
of it, and one written by hand has lost the context its Elements are found in.

## The harness in one paragraph

Four concentric rings of a signal machine with no process, no scheduler and no address space per
task. A device interrupts: the handler appends one row to an edge ring and returns. The outermost
subnet fires that ring; a seat reads the slab, appends to its own outgoing rings, and the fire
spreads until every ring that can fire has fired. Ring 0 is VIRTIO device transport and DMA.
Ring 1 is policy, routing and backpressure. Ring 2 is core-pinned actor reactors
and content-addressed storage. Ring 3 is the application and shell subnets. The build and proof
spine seals the compiler's witnesses into the boot image.

That model is already written down: mlir-nix's `docs/SYNAPSE-KERNEL.md` (18 December 2026)
defines the lane, ring, synapse, fire, drain, seat, subnet and turn, and `utils/mach/` boots them
on QEMU's virt machine. This directory continues it. It adds the standards boundary, the types
that make the linear invariants verifier-checkable, and the mapping of the first three rings onto
the code that exists.

## The standards boundary (summary)

| Plane | OASIS anchor | Status of the document | Specification |
|---|---|---|---|
| Ring 0: transport and device DMA | Virtual I/O Device (VIRTIO) Version 1.2 | Committee Specification 01, 01 July 2022 | [03-ring0-virtio.md](03-ring0-virtio.md) |
| Ring 1: policy, routing, flow control | eXtensible Access Control Markup Language (XACML) Version 3.0 | OASIS Standard, 22 January 2013 | [04-ring1-xacml-gate.md](04-ring1-xacml-gate.md) |
| Ring 1: flow control | Advanced Message Queuing Protocol (AMQP) Version 1.0, Part 2 §2.6.7 | OASIS Standard, 29/30 October 2012 | [04-ring1-xacml-gate.md](04-ring1-xacml-gate.md) |
| Ring 2: key lifecycle | Key Management Interoperability Protocol (KMIP) Specification Version 2.1 | OASIS Standard, 14 December 2020 | [05-ring2-actors-storage.md](05-ring2-actors-storage.md) |
| Ring 2: content objects | Content Management Interoperability Services (CMIS) Version 1.1 | OASIS Standard, 23 May 2013 | [05-ring2-actors-storage.md](05-ring2-actors-storage.md) |
| Ring 3: topology | TOSCA Simple Profile in YAML Version 1.3 | OASIS Standard, 26 February 2020 | [06-ring3-shell-topology.md](06-ring3-shell-topology.md) |
| Build and proof spine | Digital Signature Service (DSS) Core Protocols, Elements and Bindings Version 2.0 | Committee Specification 02, 11 December 2019 | [07-proof-spine.md](07-proof-spine.md) |
| All | clean-room naming against non-OASIS prior art | n/a (L4/seL4, Mach, Plotkin & Pretnar, McCanne & Jacobson, Pony, Perceus, MVS, sea of nodes, Nix CA derivations) | [01-standards-boundary.md](01-standards-boundary.md) |

"Ratified" is exact for XACML 3.0, AMQP 1.0, KMIP 2.1, CMIS 1.1 and TOSCA 1.3: each is an
OASIS Standard. VIRTIO 1.2 is a Committee Specification (the VIRTIO TC's line has since moved to
1.3 and 1.4 Committee Specifications), and DSS 2.0 is a Committee Specification; DSS 1.0 is the
OASIS Standard. The exact citation, clause and non-claim of each is in
[01-standards-boundary.md](01-standards-boundary.md).

## The five points of the sphere

The five primitives of the brief, and where each one is:

| Point | Where it is | What it is | Defined in |
|---|---|---|---|
| Capability attestation | CCEK: the Element, by its Key | Who may act is who finds the Element in its context | [PRELOAD.md](../../PRELOAD.md) |
| Algebraic failure and credit | The completion, and the bounded channel | A negative result is a refusal; a send waits for room | [04-ring1-xacml-gate.md](04-ring1-xacml-gate.md) |
| Lexical handler injection | CCEK: `withContext` | The scope that adds an Element | [PRELOAD.md](../../PRELOAD.md) |
| Mutable value semantics | `!mvs.borrow<T>` | A non-escaping borrow, verified by `MustConsumeOnce` | [02-linear-ods.md](02-linear-ods.md) |
| Linear ring window | `!uring.lease<ring q, T...>` | A linear lease on a ring's rows; release advances head in O(1) | [02-linear-ods.md](02-linear-ods.md), [03-ring0-virtio.md](03-ring0-virtio.md) |

## What exists today (anchors, not gaps)

| What | Where |
|---|---|
| Ring as a fixed-room lane with head and count, place by mask | mlir-nix `include/Composite/TrikeShedCore.td` (`!trikeshed.lane<ring q, ...>`, line 251) and `lib/Composite/CursorLowering.cpp` (`ringOf` line 448, `ringPlace` line 452, ring branch of `DrainLowering` line 1460) |
| Power-of-two ring room | mlir-nix `lib/Composite/TrikeShedDialect.cpp` lines 45-48; TrikeShed `src/commonMain/kotlin/borg/trikeshed/collections/RingSeries.kt` lines 32-35 |
| Kotlin ring | TrikeShed `src/commonMain/kotlin/borg/trikeshed/collections/RingSeries.kt` (`class RingSeries` line 27; `mask` line 37, `head` line 39, `count` line 40, `append` line 53) |
| 16 KiB arena pages | TrikeShed `src/commonMain/kotlin/borg/trikeshed/cas/CursorTrie.kt` (`TRIE_PAGE = 16384` line 28; `class LaneTrie` line 273) |
| Ports that fire their subscribers | mlir-nix `include/NixDialect/Mach.td`; `lib/Dialect/MachToTrikeShed.cpp`; `test/mlir/mach.mlir` (RUN lines 49-52) |
| A bootable kernel as IR | mlir-nix `utils/mach/Makefile` (`OBJECTS` line 40, `check` line 90), `utils/mach/runtime.mlir`, `utils/mach/aarch64/{start.S,machine.mlir}`, `utils/mach/riscv64/{start.S,machine.mlir}` |
| A VIRTIO network driver | mlir-nix `utils/mach/virtio-net.mlir` (legacy virtio-mmio Version 1, split virtqueues, polled; lines 1-50, 177-362, 364-565) |
| Userspace uring contract | TrikeShed `src/commonMain/kotlin/borg/trikeshed/userspace/FunctionalUringFacade.kt` (`UserspaceChannelBackend` line 40; `FunctionalUringFacade` line 92; `companion object Key` line 100), `UringOp.kt`, `btrfs/BtrfsUringFileVolume.kt`, `PRELOAD.md` lines 373-389 and 437-445 |
| CCEK elements | TrikeShed `PRELOAD.md` lines 225-275; an element is a `CoroutineContext.Element` with a companion object `Key`, e.g. `FunctionalUringFacade` |
| Non-POSIX shell as values | mlir-nix `include/NixDialect/Shell.td`; TrikeShed `src/commonMain/kotlin/borg/trikeshed/host/Shell.kt` (`ShellLine` line 62, `ShellRefusalKind` line 71, `ShellParse` line 99), `ShellIr.kt` (`ShellModule` line 12) |
| Kotlin IR after Fir2Ir | TrikeShed `src/kirPlugin/kotlin/borg/trikeshed/mlir/IrToKir.kt` (`IrToKirRegistrar` line 1382; runs after Fir2Ir, line 32-33) |
| Content-addressed identity | TrikeShed `src/commonMain/kotlin/borg/trikeshed/job/ContentId.kt` (`sha256:<64 lowercase hex>`), `cas/TreeCas.kt` (`FANOUT = 64` line 47, `treeOf` line 58), `cas/LineCas.kt` (`contentOf` line 60, `spineCid` line 125); mlir-nix `include/Nix/Store.h` (`HashAlgo` line 147) |

## The shortest sum of gaps

The three candidate artifacts of the brief, ranked by the shortest sum of missing pieces rather
than by size:

1. **G0 — the linear dialects**, built in mlir-nix `ce22cc7` (`UringLease.td` and the linear trait):
   the types `!mvs.borrow<T>` and `!uring.lease<ring q, T...>`, the ops `uring.acquire`,
   `uring.window`, `uring.release`, `mvs.borrow`, `mvs.read`, `mvs.write`, `mvs.end`, and the
   `MustConsumeOnce` verifier trait.
2. **G1 — the VIRTIO packed virtqueue ↔ PRELOAD mapping** for Ring 0:
   `utils/mach/virtio-net.mlir` today is a legacy virtio-mmio Version 1 driver with split
   virtqueues, polled, interrupts disabled. Packed virtqueues need `VIRTIO_F_RING_PACKED` (bit 34)
   and therefore a modern (Version 2) transport, plus a DMA ring typed as `Series<Byte>` and an
   interrupt edge ring.
3. **G2 — the gate**: a function of one submission that gives 0 or a negative result, the reader
   that writes one from a policy in the bounded XACML 3.0 subset, and its call in the image.

The study of 26 December added a fourth, **G7 — CCEK carried into the image**: the table above.

**G0 came first and is built. G1 and G2 are next, and neither waits for the other.** G7 is what lets
any of TrikeShed's own Kotlin into the image, so what Rings 2 and 3 take from TrikeShed waits for it.
The whole ledger is G0 to G7 in [08-gap-ledger.md](08-gap-ledger.md).

## Document map

| File | What it specifies |
|---|---|
| [01-standards-boundary.md](01-standards-boundary.md) | The exact OASIS citations, their status and clauses, the non-OASIS prior art, and the clean-room naming rule |
| [02-linear-ods.md](02-linear-ods.md) | The linear dialects as built: `UringLease.td`, the `MustConsumeOnce` trait, the lowering, what building them corrected, and what was taken out |
| [03-ring0-virtio.md](03-ring0-virtio.md) | VIRTIO 1.2 packed virtqueue ↔ `PRELOAD.md` / `!trikeshed.lane` mapping for the Ring 0 Blue track, and the delta from the existing driver |
| [04-ring1-xacml-gate.md](04-ring1-xacml-gate.md) | The gate as a function of one submission; the bounded XACML 3.0 subset; AMQP 1.0's link credit as the bounded channel |
| [05-ring2-actors-storage.md](05-ring2-actors-storage.md) | Ring 2: Pony refcap bridge, Perceus/MVS, KMIP key lifecycle, CMIS content objects, and the existing lane/ring/cas anchors |
| [06-ring3-shell-topology.md](06-ring3-shell-topology.md) | Ring 3: TOSCA topology and the non-POSIX shell |
| [07-proof-spine.md](07-proof-spine.md) | Build and proof spine: DSS witnesses, the sea of nodes, Nix content-addressed derivations, Rainbow-Box and Rainbow-Tree CAS |
| [08-gap-ledger.md](08-gap-ledger.md) | The gap ledger: ids, exact absence evidence, landing paths, dependencies, acceptance, and the shortest sum |

## Honest limits

- The `uring` and `mvs` dialects run. No policy's XACML is read yet, and no gate is in the image; the
  hosted one is TrikeShed's.
- None of TrikeShed's Kotlin runs in the image yet (G7).
- None of the XACML/KMIP/CMIS/TOSCA/DSS mappings, the packed virtqueue, or the Rainbow-Box /
  Rainbow-Tree CAS exists in either repository. They are specified here as gaps, each with a landing
  path.
- The base this builds on does exist: the `mach` dialect lowers whole into `trikeshed`, its
  ring is a `!trikeshed.lane<ring q, ...>`, and `utils/mach` boots a kernel with a virtio-net
  device on QEMU's virt machine for aarch64 and riscv64. That is what the specifications extend,
  not replace.
- "Blue track" is the brief's name for the Ring 0 device-transport increment. No file in either
  repository uses that name; this directory uses it only as the label for that increment.
