# The gap ledger and the shortest sum of gaps

25 December 2026 · @JimN's brief; revised 26 December 2026
Read-only look at TrikeShed `6008d56ca9f85e8d72d46f5bcf79ce21ad913e94` (master) and mlir-nix
`f58ba1c508006846a16999dc1d05dd491b38aa7f` (master).

## 1. How the absence evidence was taken

Every "absent" below is a search over the whole tree at those commits, excluding build output,
git metadata, the Gradle cache and the vendored `utils/hermes-trikeshed-graalpy` tooling. The
commands, run 25 December 2026 from each repository root:

```
# TrikeShed
grep -rEn --exclude-dir=build --exclude-dir=.git --exclude-dir=.gradle \
  --exclude-dir=utils/hermes-trikeshed-graalpy --exclude-dir=oasis \
  --include='*.kt' --include='*.kts' --include='*.md' --include='*.td' --include='*.mlir' \
  --include='*.clif' --include='*.py' --include='*.json' '<PATTERN>' .

# mlir-nix
grep -rEn --exclude-dir=build --exclude-dir=.cache --exclude-dir=.git \
  --include='*.td' --include='*.h' --include='*.cpp' --include='*.mlir' --include='*.md' \
  --include='*.py' --include='*.nix' --include='*.json' '<PATTERN>' .
```

The patterns and the line counts, at those commits. mlir-nix `ce22cc7` added the first eight; on 26 December 2026 the
`deontic` ones were taken out again (02-linear-ods.md §2):

| Pattern | TrikeShed (outside docs/oasis) | mlir-nix | Where the zero matters |
|---|---|---|---|
| `deontic\.cap` | 0 | 0 | G0 |
| `deontic\.outcome` | 0 | 0 | G0 |
| `deontic\.gate` | 0 | 0 | G0, G2 |
| `deontic\.with_layer` | 0 | 0 | G0, G2 |
| `mvs\.borrow` | 0 | 0 | G0, G3 |
| `uring\.lease` | 0 | 0 | G0, G1, G3 |
| `MustConsumeOnce` | 0 | 0 | G0 |
| `Deontic` (mlir-nix only) | n/a | 0 | G0 |
| `XACML` | 0 | 0 | G2 |
| `AMQP` | 0 | 0 | G2 |
| `KMIP` | 0 | 0 | G3 |
| `CMIS` | 0 | 0 | G3 |
| `TOSCA` | 0 | 0 | G4 |
| `OASIS` | 0 | 0 | all |
| `VIRTIO_F_RING_PACKED` | 0 | 0 | G1 |
| `Rainbow-Box` | 0 | 0 | G5 |
| `Rainbow-Tree` | 0 | 0 | G5 |
| `VIRTIO` (case-sensitive) | 0 | 0 | G1 |
| `virtio` (case-insensitive) | 0 | 21 lines in 8 files: `utils/mach/virtio-net.mlir` (8), `utils/mach/aarch64/machine.mlir` (3), `utils/mach/riscv64/machine.mlir` (3), `utils/mach/assembly.nix` (2), `utils/mach/default.nix` (2), `docs/PRELOAD-DIALECTS.md` (1), `docs/SYNAPSE-KERNEL.md` (1), `test/mlir/nos.mlir` (1) | G1 |

Notes on the two nonzero rows: `virtio` in mlir-nix is the existing legacy driver and its machine
wiring (`utils/mach/virtio-net.mlir`, `utils/mach/aarch64/machine.mlir`,
`utils/mach/riscv64/machine.mlir`, `docs/SYNAPSE-KERNEL.md` §7,
`docs/PRELOAD-DIALECTS.md` step 10). In TrikeShed, the only `AMQP`/`VIRTIO` hits in the whole
tree are under the vendored `utils/hermes-trikeshed-graalpy` directory (a `virtiofs` mountinfo
test string and a pydantic docstring naming an AMQP DSN); `src`, `docs`, `PRELOAD.md`,
`README.md` and `build.gradle.kts` have none.

The word "deontic" does exist in TrikeShed, in a different domain:
`src/commonMain/kotlin/borg/trikeshed/narsese/NormClauses.kt` (legal-sentence norms),
`utils/enproof/enproof/deontic.py` (Hohfeld statuses), `docs/cgifclif/tiers/deontic-root.clif`
(ISO/IEC 15414 tokens), and their tests. That is the word's only use here now.

## 2. The ledger

Ids are ordered by dependency, not by size. "Blocks" is the set of gaps that cannot be written
before it.

| Id | Gap | Absence evidence | Existing anchor | Landing paths (exact) | Blocks |
|---|---|---|---|---|---|
| **G0**, closed 25 December 2026 | The `mvs` and `uring` dialects, the `MustConsumeOnce` trait and their lowering | Built in mlir-nix `ce22cc7`; the result is in [evidence/g0-20261225/verification.json](evidence/g0-20261225/verification.json) | `mach` as the pattern, `trikeshed`'s ring as the ground | [02-linear-ods.md](02-linear-ods.md) §1 | — |
| **G1** | Ring 0 Blue track: VIRTIO 1.2 packed virtqueues over a modern (Version 2) MMIO transport; DMA regions as `Series<Byte>`; device interrupt → edge ring → atomic cursor advance; `!uring.lease` window over the descriptor ring | `VIRTIO_F_RING_PACKED` 0 hits; the existing driver is legacy Version 1 split-ring, polled, IRQs 48-79 disabled (`utils/mach/virtio-net.mlir:1-50`, `utils/mach/aarch64/machine.mlir:11-13`) | `utils/mach/virtio-net.mlir`; `utils/mach/aarch64/machine.mlir:50-104`; `utils/mach/riscv64/machine.mlir:70-79`; `utils/mach/Makefile:40,90`; `test/mlir/mach.mlir:49-52`; `include/Composite/TrikeShedCore.td:221-268` | `mlir-nix/utils/mach/virtio-net.mlir` (modern transport + packed ring); `utils/mach/aarch64/machine.mlir` and `utils/mach/riscv64/machine.mlir` (device IRQ); `utils/mach/Makefile`; a new `test/mlir/virtio-packed.mlir` or an extension of `test/mlir/mach.mlir`; optionally TrikeShed `src/commonMain/kotlin/borg/trikeshed/userspace/nio/` or a DMA region type for the hosted mirror | G6 |
| **G2** | Ring 1: the gate as a function of one submission; the reader that writes one from a policy in the bounded XACML 3.0 subset; its call in the image | `XACML` 0, `AMQP` 0 in both trees | the hosted gate, `userspace/FunctionalUringFacade.kt:716-726` and `userspace/nio/ebpf/UringEbpf.kt`; one gate run natively and as its bytecode (04-ring1-xacml-gate.md §2) | mlir-nix: a tool of the image's build, and G1's driver | G6 |
| **G3** | Ring 2: the KMIP/CMIS object profiles over the existing CAS | `KMIP` 0, `CMIS` 0 | `TrikeShed/cas/TreeCas.kt:47-99`; `TrikeShed/job/ContentId.kt`; `cas/VolumeCasStore.kt:70-119`; `cas/CasManifest.kt`; `collections/RingSeries.kt:27-53`; `cas/CursorTrie.kt:28,273` | property records beside `cas/`, if they are ever wanted; nothing that is there changes | G6 |
| **G4** | Ring 3: the TOSCA 1.3 topology importer, and the shell's lowering to the kernel | `TOSCA` 0 in both trees; no importer; `lib/Dialect/ShellToNix.cpp` is the only shell lowering | `mlir-nix/include/NixDialect/Shell.td`; `lib/Dialect/ShellToNix.cpp`; `TrikeShed/src/commonMain/kotlin/borg/trikeshed/host/Shell.kt` (`ShellLine:62`, `ShellRefusalKind:71`, `ShellParse:99`), `ShellIr.kt:12`, `NixStd.kt:14`, `Host.kt` | mlir-nix: `include/NixDialect/Tosca.td` and `lib/Dialect/ToscaDialect.cpp` (or a tool), and a pass beside `ShellToNix.cpp`, each with its tests | G6 |
| **G5** | Build and proof spine: the witness record and `--emit-witness`, the TreeCas leaf generalization, the Rainbow-Box manifest, the DSS-2.0-shaped signature, sealing into the boot image, the Nix CA derivation output | `Rainbow-Box` 0, `Rainbow-Tree` 0, `OASIS` 0; no witness pass; `TreeCas.leafCid` takes a `LineNode` only | `mlir-nix/docs/SEA-OF-NODES.md`, `include/NixDialect/Son.td:159,195`; `lowered/nixstore/Ed25519.mlir:786,832`; `lib/Store/Hash.cpp`; `include/Nix/Store.h:147`; `TrikeShed/cas/TreeCas.kt:47-99`, `cas/CasManifest.kt`, `cas/ContentId.kt`, `ipns/Ed25519.kt` | `TrikeShed/src/commonMain/kotlin/borg/trikeshed/cas/` (witness/ Rainbow-Box record, `TreeCas` leaf fold); `mlir-nix` witness pass; `utils/mach/Makefile` (seal + boot verify); `utils/mach/aarch64/kernel.ld` | G6 |
| **G6** | Acceptance and evidence: the QEMU/hosted equivalence run with device interrupts, the FileCheck suites, and an evidence record in the style of `docs/airgap/evidence/*/verification.json` | No packed-ring test exists | `utils/mach/Makefile:90` (`check`), `test/mlir/mach.mlir:49-52`, `docs/airgap/README.md` (evidence format) | `mlir-nix/utils/mach/Makefile`, `mlir-nix/test/mlir/*.mlir`, `TrikeShed/docs/oasis/` (this directory) | — |
| **G7** | CCEK carried into the image: suspend functions, the context and its `+`, Elements found by Key, the supervisor's join, bounded channels ([README.md](README.md), "CCEK is carried, not translated") | 13 packages imported to `kir` on 26 December 2026 hold 517 suspend functions with a body, and the backend refuses each (`KirClasses.kt:933`); of 3,622 functions in eight of them `kir-to-std` takes 23 | `include/NixDialect/Kir.td`; `kir-suspend-live` (`lib/Dialect/SonDialect.cpp`); `lib/Dialect/KirToStd.cpp`; `!trikeshed.lane<ring q, ...>` | mlir-nix's `kir` passes, and the opt-in lane that feeds them (`src/kirPlugin`, `-PmlnixFrontEnd`). TrikeShed's sources and its own build do not change | G4, G6 |

## 3. The shortest sum

The three candidate artifacts of the brief are G0, G1 and G2. Their dependency edges:

- G1 uses `!uring.lease` (G0) for the ring window.
- G2 uses nothing of G0's: a gate is a function in `func` and `arith`.
- G7 uses `kir`, which is built, and the ring of `trikeshed`.
- G0 used nothing that did not exist, and changed no existing op, test or behavior.

So the shortest sum is:

1. **G0 first**: done ([02-linear-ods.md](02-linear-ods.md)).
2. **G1 and G2 in parallel** — Ring 0's packed virtqueue mapping ([03-ring0-virtio.md](03-ring0-virtio.md))
   and Ring 1's gate ([04-ring1-xacml-gate.md](04-ring1-xacml-gate.md)). Neither changes the other's
   files. **G7** waits for neither.
3. **G3 and G4** — the Ring 2 storage/refcap profiles and the Ring 3 topology/shell, which read
   the same types ([05-ring2-actors-storage.md](05-ring2-actors-storage.md),
   [06-ring3-shell-topology.md](06-ring3-shell-topology.md)).
4. **G5** — the witness seal ([07-proof-spine.md](07-proof-spine.md)), which attests the
   discharged obligations of G0-G4 and can start its schema while G1/G2 are being written.
5. **G6** — the acceptance runs; every gap's acceptance is stated in its document.

G1 lands in a file that exists (`utils/mach/virtio-net.mlir`) rather than in a new subsystem.

## 4. What is not a gap (anchors that already work)

These were checked and are not to be rebuilt:

| Anchor | Evidence |
|---|---|
| Rings as lanes with head/count and mask placement | `include/Composite/TrikeShedCore.td:221-268`; `lib/Composite/CursorLowering.cpp:445-455,1341-1378,1472-1478`; `lib/Composite/TrikeShedDialect.cpp:45-48`; `collections/RingSeries.kt:27-53`; tests `test/mlir/lane-ring.mlir`, `lane-ring-invalid.mlir` |
| Mach ports, firing on full, lowering whole into `trikeshed` | `include/NixDialect/Mach.td`; `lib/Dialect/MachToTrikeShed.cpp`; `test/mlir/mach.mlir`, `mach-feedback.mlir`, `mach-invalid.mlir` |
| Bootable kernel with timer IRQ and a legacy VIRTIO net device | `utils/mach/Makefile`, `runtime.mlir`, `virtio-net.mlir`, `aarch64/{start.S,machine.mlir}`, `riscv64/{start.S,machine.mlir}`; `docs/SYNAPSE-KERNEL.md` |
| Userspace uring contract and facade | `userspace/FunctionalUringFacade.kt:40,92,100`; `userspace/UringOp.kt`; `userspace/EmulatedRing.kt`; `userspace/MemoryMapping.kt`; `btrfs/BtrfsUringFileVolume.kt`; `PRELOAD.md:373-389,437-445` |
| Content identity and Merkle CAS | `job/ContentId.kt`; `cas/ContentAddress.kt`; `cas/TreeCas.kt:47-99`; `cas/LineCas.kt:60,125`; `cas/CasManifest.kt`; `cas/VolumeCasStore.kt:70-119` |
| Non-POSIX shell values and shell dialect | `host/Shell.kt`; `host/ShellIr.kt`; `host/NixStd.kt`; `mlir-nix/include/NixDialect/Shell.td`; `lib/Dialect/ShellToNix.cpp` |
| K2 plugin after Fir2Ir | `src/kirPlugin/kotlin/borg/trikeshed/mlir/IrToKir.kt:1382,1394`; `build.gradle.kts:986` |
| Ed25519 (both arms) | `mlir-nix/lowered/nixstore/Ed25519.mlir:786,832`; `TrikeShed/src/commonMain/kotlin/borg/trikeshed/ipns/Ed25519.kt` |
| Sea of nodes and `son.release` | `mlir-nix/include/NixDialect/Son.td:183,195`; `docs/SEA-OF-NODES.md`; `lib/Dialect/SonDialect.cpp:343,622` |

## 5. Acceptance of the ledger

The ledger is closed for a gap when its document's acceptance section is run and its result is
recorded in the style of TrikeShed `docs/airgap/evidence/*/verification.json`. G0's was run on 25
December 2026 and is recorded; no other has been. The next artifacts are G1 and G2.
