# The gap ledger and the shortest sum of gaps

25 December 2026 · @JimN's brief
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

The patterns and the line counts:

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
(ISO/IEC 15414 tokens), and their tests. None of them defines a type, an op, a cap or a ring.

## 2. The ledger

Ids are ordered by dependency, not by size. "Blocks" is the set of gaps that cannot be written
before it.

| Id | Gap | Absence evidence | Existing anchor | Landing paths (exact) | Blocks |
|---|---|---|---|---|---|
| **G0** | The deontic, mvs and uring dialects and the `MustConsumeOnce` trait: `!deontic.cap<T>`, `!deontic.failure`, `!deontic.outcome<Ok, Fail>`, `deontic.policy`, `deontic.gate`, `deontic.outcomeFold`, `deontic.failure_kind`, `deontic.with_layer`, `deontic.yield`, `!mvs.borrow<T>`, `mvs.borrow`/`read`/`write`/`end`, `!uring.lease<ring q, T...>`, `uring.acquire`/`window`/`release` | 0 hits for every name in both trees (table above); no `include/NixDialect/*Deontic*` or `*Lease*` file | `mach` dialect as the pattern: `include/NixDialect/Mach.td`, `lib/Dialect/MachDialect.cpp`, `lib/Dialect/MachToTrikeShed.cpp`, `include/NixDialect/ToolDialects.h:26-28`, `lib/CMakeLists.txt:17-20`, `include/NixDialect/CMakeLists.txt:86-93`; ring semantics `include/Composite/TrikeShedCore.td:251` and `lib/Composite/CursorLowering.cpp:445-455,1341-1378,1472-1478`; `MustConsumeOnce`'s precedent `include/NixDialect/Son.td:195`, `lib/Dialect/SonDialect.cpp:343` | `mlir-nix/include/NixDialect/DeonticOps.td`, `Deontic.h`, `UringLease.td`, `UringLease.h`, `LinearTraits.h`; `mlir-nix/lib/Dialect/DeonticDialect.cpp`, `UringLeaseDialect.cpp`; `mlir-nix/include/NixDialect/CMakeLists.txt`; `mlir-nix/lib/CMakeLists.txt`; `mlir-nix/include/NixDialect/ToolDialects.h`; `mlir-nix/test/mlir/{deontic,deontic-invalid,uring-lease,uring-lease-invalid}.mlir` | G1, G2, G3 |
| **G1** | Ring 0 Blue track: VIRTIO 1.2 packed virtqueues over a modern (Version 2) MMIO transport; DMA regions as `Series<Byte>`; device interrupt → edge ring → atomic cursor advance; `!uring.lease` window over the descriptor ring | `VIRTIO_F_RING_PACKED` 0 hits; the existing driver is legacy Version 1 split-ring, polled, IRQs 48-79 disabled (`utils/mach/virtio-net.mlir:1-50`, `utils/mach/aarch64/machine.mlir:11-13`) | `utils/mach/virtio-net.mlir`; `utils/mach/aarch64/machine.mlir:50-104`; `utils/mach/riscv64/machine.mlir:70-79`; `utils/mach/Makefile:40,90`; `test/mlir/mach.mlir:49-52`; `include/Composite/TrikeShedCore.td:221-268` | `mlir-nix/utils/mach/virtio-net.mlir` (modern transport + packed ring); `utils/mach/aarch64/machine.mlir` and `utils/mach/riscv64/machine.mlir` (device IRQ); `utils/mach/Makefile`; a new `test/mlir/virtio-packed.mlir` or an extension of `test/mlir/mach.mlir`; optionally TrikeShed `src/commonMain/kotlin/borg/trikeshed/userspace/nio/` or a DMA region type for the hosted mirror | G6 |
| **G2** | Ring 1: the XACML 3.0 bounded subset reader and verifier for `deontic.policy`; the `deontic-to-trikeshed` lowering of `deontic.gate`; AMQP 1.0 link-credit accounting; the FIR2 static CCEK check and emission | `XACML` 0, `AMQP` 0 in both trees; no FIR2 checker (only the post-Fir2Ir `IrToKir.kt`) | `include/NixDialect/DeonticOps.td` (G0); `src/kirPlugin/kotlin/borg/trikeshed/mlir/IrToKir.kt:1382` (the K2 plugin point); `src/commonMain/kotlin/borg/trikeshed/ccek/CCEK.kt` and `PRELOAD.md:225-275` (CCEK elements); `userspace/FunctionalUringFacade.kt:100` (an example key) | `mlir-nix/lib/Dialect/DeonticDialect.cpp` (`PolicyOp::verify`, `deontic-to-trikeshed`); `TrikeShed/src/kirPlugin/kotlin/borg/trikeshed/mlir/DeonticFirCheck.kt` (new); `mlir-nix/test/mlir/deontic.mlir`, `deontic-invalid.mlir` | G3, G4 |
| **G3** | Ring 2: `mvs`/`uring` lowerings (`uring-lease-to-trikeshed`, `mvs-borrow-to-trikeshed`), the Pony refcap bridge (`val` window, `iso` lease, `EscalateToPony`), and the KMIP/CMIS object profiles over the existing CAS | `mvs\.borrow` 0, `uring\.lease` 0, `KMIP` 0, `CMIS` 0; no Pony/refcap code | `mlir-nix/lib/Dialect/UringLeaseDialect.cpp` (new, G0); `Trikeshed/cas/TreeCas.kt:47-99`; `TrikeShed/job/ContentId.kt`; `cas/VolumeCasStore.kt:70-119`; `cas/CasManifest.kt`; `collections/RingSeries.kt:27-53`; `cas/CursorTrie.kt:28,273` | `mlir-nix/lib/Dialect/UringLeaseDialect.cpp`; `mlir-nix/test/mlir/{uring-lease,uring-lease-invalid,lane-ring-lease}.mlir`; TrikeShed `cas/` (KMIP/CMIS property records, if implemented); `TrikeShed/src/kirPlugin/.../DeonticFirCheck.kt` | G6 |
| **G4** | Ring 3: the TOSCA 1.3 topology importer and the `shell-to-deontic` lowering; the command table for `shell.run`; FIR2 cap scoping | `TOSCA` 0 in both trees; no importer; no `shell-to-deontic` pass (`lib/Dialect/ShellToNix.cpp` is the only shell lowering) | `mlir-nix/include/NixDialect/Shell.td`; `lib/Dialect/ShellToNix.cpp`; `TrikeShed/src/commonMain/kotlin/borg/trikeshed/host/Shell.kt` (`ShellLine:62`, `ShellRefusalKind:71`, `ShellParse:99`), `ShellIr.kt:12`, `NixStd.kt:14`, `Host.kt`; `include/NixDialect/Kir.td`, `src/kirPlugin/.../IrToKir.kt` | new `mlir-nix/include/NixDialect/Tosca.td` + `lib/Dialect/ToscaDialect.cpp` (or a `tools/mlnix-tosca.cpp`), new `lib/Dialect/ShellToDeontic.cpp`, tests `test/mlir/shell-to-deontic.mlir`; `src/kirPlugin/.../DeonticFirCheck.kt` | G6 |
| **G5** | Build and proof spine: the witness record and `--emit-witness`, the TreeCas leaf generalization, the Rainbow-Box manifest, the DSS-2.0-shaped signature, sealing into the boot image, the Nix CA derivation output | `Rainbow-Box` 0, `Rainbow-Tree` 0, `OASIS` 0; no witness pass; `TreeCas.leafCid` takes a `LineNode` only | `mlir-nix/docs/SEA-OF-NODES.md`, `include/NixDialect/Son.td:159,195`; `lowered/nixstore/Ed25519.mlir:786,832`; `lib/Store/Hash.cpp`; `include/Nix/Store.h:147`; `TrikeShed/cas/TreeCas.kt:47-99`, `cas/CasManifest.kt`, `cas/ContentId.kt`, `ipns/Ed25519.kt` | `TrikeShed/src/commonMain/kotlin/borg/trikeshed/cas/` (witness/ Rainbow-Box record, `TreeCas` leaf fold); `mlir-nix` witness pass; `utils/mach/Makefile` (seal + boot verify); `utils/mach/aarch64/kernel.ld` | G6 |
| **G6** | Acceptance and evidence: the QEMU/hosted equivalence run with device interrupts, the FileCheck suites, and an evidence record in the style of `docs/airgap/evidence/*/verification.json` | No packed-ring or deontic tests exist | `utils/mach/Makefile:90` (`check`), `test/mlir/mach.mlir:49-52`, `docs/airgap/README.md` (evidence format) | `mlir-nix/utils/mach/Makefile`, `mlir-nix/test/mlir/*.mlir`, `TrikeShed/docs/oasis/` (this directory) | — |

## 3. The shortest sum

The three candidate artifacts of the brief are G0, G1 and G2. Their dependency edges:

- G1 uses `!uring.lease` (G0) for the ring window.
- G2 uses `!deontic.gate`, `!deontic.outcome`, `!deontic.cap` (G0).
- G0 uses nothing that does not exist: it adds two TableGen files, two C++ dialect files, three registration lines and lit tests. It changes no existing op, no existing test and no existing behavior.

So the shortest sum is:

1. **G0 first** — `include/NixDialect/DeonticOps.td` and `include/NixDialect/UringLease.td`
   (plus `LinearTraits.h` and the two dialect `.cpp` files). This is **the concrete artifact to
   produce next**: the clean-room MLIR ODS specification of `!deontic.cap<T>`,
   `!deontic.outcome<Ok, Fail>`, `!mvs.borrow<T>` and `!uring.lease<ring q, T...>`, with
   `deontic.gate` and `deontic.with_layer`. The full TableGen is in
   [02-deontic-ods.md](02-deontic-ods.md), ready to be copied into the two files.
2. **G1 and G2 in parallel** — Ring 0's packed virtqueue mapping ([03-ring0-virtio.md](03-ring0-virtio.md))
   and Ring 1's XACML gate lowering ([04-ring1-xacml-gate.md](04-ring1-xacml-gate.md)). Neither
   can be written as type-checked IR before G0, and neither changes the other's files.
3. **G3 and G4** — the Ring 2 storage/refcap profiles and the Ring 3 topology/shell, which read
   the same types ([05-ring2-actors-storage.md](05-ring2-actors-storage.md),
   [06-ring3-shell-topology.md](06-ring3-shell-topology.md)).
4. **G5** — the witness seal ([07-proof-spine.md](07-proof-spine.md)), which attests the
   discharged obligations of G0-G4 and can start its schema while G1/G2 are being written.
5. **G6** — the acceptance runs; every gap's acceptance is stated in its document.

The count of missing pieces in the first cut is therefore five new files in mlir-nix for G0
(`DeonticOps.td`, `Deontic.h`, `UringLease.td`, `UringLease.h`, `LinearTraits.h`) plus two
`.cpp` dialect files, two CMake edits, one ToolDialects edit and four lit test files. G1 and G2
then land in the files that already exist (`utils/mach/virtio-net.mlir`,
`lib/Dialect/DeonticDialect.cpp`) rather than in new subsystems.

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
recorded in the style of TrikeShed `docs/airgap/evidence/*/verification.json`. No acceptance run
has been made yet: this directory is a specification, not a completion claim. The next artifact is
G0, whose exact files and TableGen content are in
[02-deontic-ods.md](02-deontic-ods.md).
