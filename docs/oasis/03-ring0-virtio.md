# Ring 0: VIRTIO packed virtqueues ↔ PRELOAD (the Blue track)

25 December 2026 · @JimN's brief
Read-only look at TrikeShed `6008d56ca9f8` and mlir-nix `f58ba1c50800`.
Standard: *Virtual I/O Device (VIRTIO) Version 1.2*, OASIS Committee Specification 01, 01 July
2022 (`[VIRTIO-v1.2]`).

"Blue track" is the brief's name for this Ring 0 device-transport increment; no file in either
repository uses the name. It is used here only as the label of the increment.

## 1. What exists today

### 1.1 The bootable kernel

- `mlir-nix/utils/mach/Makefile` builds one flat image from the module plus three hosted
  companions and one assembly file. `OBJECTS` (line 40) is `start.o kernel.o runtime.o
  machine.o virtio-net.o`; `CC` (line 39) is `clang -ffreestanding -fno-builtin -nostdlib
  -nostdinc -O2 -Wall -Wextra`; the link is `ld.lld -static -T
  utils/mach/aarch64/kernel.ld`; `check` (line 90) boots QEMU with `-d int`, runs the same
  lowered module under `mlir-runner`, compares the output, and greps the interrupt log for
  `IRQ` (aarch64) or `async:1` (riscv64).
- `mlir-nix/utils/mach/runtime.mlir`: `await`, `tick`, `malloc`, `free`. A turn waits for
  one timer tick; `malloc` cuts an arena never given back (the kernel's fills never leave their
  first pages, so nothing calls it).
- `mlir-nix/utils/mach/aarch64/machine.mlir`: PL011 at `0x0900_0000`; GICv2 distributor
  `0x0800_0000`, CPU interface `0x0801_0000`, EL1 physical timer IRQ 30; `virtio_mmio`
  (line 66) returns one of 32 transports of `0x200` bytes from `0x0a00_0000`, and the comment at
  lines 11-13 says the transports' interrupts (48 to 79, SPI 16 + slot) "stay disabled: the driver
  polls, and a tick is the timer's alone".
- `mlir-nix/utils/mach/riscv64/machine.mlir`: 16550 at `0x1000_0000`; 8 virtio-mmio transports of
  `0x1000` bytes from `0x1000_1000` (line 59); `irq(%cause: i64)` counts only the machine timer
  (interrupt 7); `start.S`'s `timer_irq_on` sets only `mie.MTIE` (128).
- `mlir-nix/test/mlir/mach.mlir` is the kernel module: three ports and their subscribers, lowered
  `mach → trikeshed → scf/arith/memref → LLVM`, run hosted and booted.
  `docs/SYNAPSE-KERNEL.md` is the design: §4 "A turn" (the interrupt handler appends one row to
  an edge ring and returns; the outermost subnet fires each edge ring that holds rows; flush at the
  end until a pass fires nothing), §7 "Devices and storage" ("Virtio's queues are rings"), §9
  "How it is compiled" (each core runs its own outermost subnet; a synapse between two cores is
  the only shared memory), §10 order, §11 risks.
- `mlir-nix/docs/PRELOAD-DIALECTS.md` step 10 (line 307 onward) records the `mach` dialect as
  "the first dialect that lowers into trikeshed whole".

### 1.2 The existing VIRTIO network driver

`mlir-nix/utils/mach/virtio-net.mlir` is a virtio-net driver over a **legacy virtio-mmio
transport (Version 1)**, **split virtqueues**, **polled**, with the two virtqueue structures in
static `memref.global`s:

- Its header (lines 1-50) states the contract: first transport with `MagicValue` 0x74726976
  ("virt"), `Version` 1 and `DeviceID` 1; reset then the legacy sequence of VIRTIO 1.2
  3.1.1, 4.2.4, 5.1.5: Status ACKNOWLEDGE, DRIVER; GuestFeatures MAC (bit 5) and ANY_LAYOUT
  (bit 27); `GuestPageSize` 4096; two queues, receive 0 and transmit 1; Status DRIVER_OK.
- Register offsets (lines 23-25): `0x000 MagicValue`, `0x004 Version`, `0x008 DeviceID`,
  `0x010 HostFeatures`, `0x014 HostFeaturesSel`, `0x020 GuestFeatures`, `0x024 GuestFeaturesSel`,
  `0x028 GuestPageSize`, `0x030 QueueSel`, `0x034 QueueNumMax`, `0x038 QueueNum`, `0x03c QueueAlign`,
  `0x040 QueuePFN`, `0x050 QueueNotify`, `0x070 Status`; configuration space from `0x100` (the
  first six bytes are the MAC).
- Queue memory (lines 28-31, 52-53): two `memref<12288xi8>`, 4096-byte aligned, each one block of
  three pages for 256 descriptors:
  - descriptor table at 0: 256 × `{ i64 address, i32 length, i16 flags, i16 next }`;
  - available ring at 4096: `{ i16 flags, i16 index, i16 ring[256] }`;
  - used ring at 8192: `{ i16 flags, i16 index, { i32 descriptor, i32 length } ring[256] }`.
  `QueuePFN` is the first page of the block; this is the legacy split layout of VIRTIO 1.2 §2.7.2.
- Ordering: `@acquire16` (line 133) is `llvm.load volatile ... atomic acquire {alignment = 2 : i64}`
  and `@release16` (line 140) is `llvm.store volatile ... atomic release {alignment = 2 : i64}`,
  the driver's release of the available index and acquire of the used index (VIRTIO 1.2
  §2.7.13.3.1, cited at line 39). The code is in `@start` (line 232), `@queue` (line 202),
  `@legacy_net` (line 177), and the five edge functions `@nic_mac` (line 364), `@nic_poll`
  (line 385), `@nic_byte` (line 474), `@nic_put` (line 502), `@nic_commit` (line 522).
- `docs/SYNAPSE-KERNEL.md` §7 already says the intended shape: "Virtio's queues are rings, so
  virtio fits without being required." What the driver does today is the pre-synapse shape.

### 1.3 The Kotlin side

- `TrikeShed/src/commonMain/kotlin/borg/trikeshed/collections/RingSeries.kt`: `class RingSeries<T>`
  (line 27) is a `MutableSeries` with `mask` (line 37), `head` (line 39), `count` (line 40), and
  `append` (line 53) that overwrites the oldest element when full and calls the eviction listener.
- `TrikeShed/src/commonMain/kotlin/borg/trikeshed/collections/MutableSeries.kt` (`interface
  MutableSeries<T> : Series<T>, Snapshotable<T>`, line 22, with `fun append`), and
  `chunkedMutableSeries` / `ChunkedMutableSeries` for paged fills.
- `TrikeShed/src/commonMain/kotlin/borg/trikeshed/cas/CursorTrie.kt`: `TRIE_PAGE = 16384`
  (line 28) and `class LaneTrie` (line 273); this is the 16 KiB page size the `trikeshed` dialect
  mirrors (`TrikeShedCore.td` line 251, "A page holds at most 16 KiB (LaneTrie's TRIE_PAGE)").
- `TrikeShed/src/commonMain/kotlin/borg/trikeshed/userspace/FunctionalUringFacade.kt`:
  `public interface UserspaceChannelBackend` (line 40) with `capabilities`, `nativeCapabilities`,
  `availability`, `submitBatch`, `submitDeferredBatch`, `reapCompletions`, `batchEnqueue`,
  `registerBuffers`, `unregisterBuffers`, `close`; `public class FunctionalUringFacade` (line 92),
  a `CoroutineContext.Element` with `companion object Key : CoroutineContext.Key<FunctionalUringFacade>`
  (line 100). `userspace/UringOp.kt` is the portable opcode enum and submission/completion shapes;
  `userspace/MemoryMapping.kt` is the owned mmap region; `btrfs/BtrfsUringFileVolume.kt` routes a
  file-backed volume through the same facade.
- `TrikeShed/PRELOAD.md` "Userspace I/O and structured completion" (lines 373-389) and "uring
  gating — all targets" (lines 437-445): the commonMain uring facade's contract is identical on a
  real ring and on emulation; `nativeCapabilities` alone marks which is executing.

## 2. What VIRTIO 1.2 says about packed virtqueues

All citations are to `[VIRTIO-v1.2]`.

| Item | Clause | Exact content |
|---|---|---|
| Negotiation | §2.8, §2.8 intro | Use of packed virtqueues is negotiated by `VIRTIO_F_RING_PACKED` (feature bit 34). Packed virtqueues support up to 2^15 entries each. |
| Three parts | §2.8, §2.8.10.1 | Descriptor Ring (Descriptor Area): alignment 16, size 16 × Queue Size. Driver Event Suppression (Driver Area): alignment 4, size 4. Device Event Suppression (Device Area): alignment 4, size 4. "The Queue Size value does not have to be a power of 2." |
| Descriptor | §2.8.13 | `struct pvirtq_desc { le64 addr; le32 len; le16 id; le16 flags; };` — note the order is addr, len, **id, flags** (the split ring's struct is addr, len, flags, next). The descriptor ring is zero-initialized. |
| Flags | §2.8.1, §2.8.3, §2.8.6, §2.8.7 | `VIRTQ_DESC_F_NEXT = 1`, `VIRTQ_DESC_F_WRITE = 2`, `VIRTQ_DESC_F_INDIRECT = 4`, `VIRTQ_DESC_F_AVAIL = (1 << 7)`, `VIRTQ_DESC_F_USED = (1 << 15)`. |
| Wrap counters | §2.8.1 | Driver Ring Wrap Counter and Device Ring Wrap Counter are one bit each, initialized to 1. Driver toggles after making the last descriptor in the ring available; device toggles after marking the last descriptor used. Available descriptor: AVAIL bit = driver wrap, USED bit = its inverse. Used descriptor: both bits = device wrap. AVAIL and USED differ for an available descriptor and are equal for a used one. |
| Polling | §2.8.2 | Each side only has to poll one location: the next descriptor after the one it processed, in circular order. For a used descriptor, the driver sees `flags & AVAIL == used_wrap_count` and `flags & USED == used_wrap_count`. |
| Event suppression | §2.8.10, §2.8.14 | `struct pvirtq_event_suppress { le16 desc; le16 flags; }` where `desc` is `desc_event_off : 15; desc_event_wrap : 1;` and `flags` is `desc_event_flags : 2; reserved : 14;`. Flags: `RING_EVENT_FLAGS_ENABLE = 0x0`, `RING_EVENT_FLAGS_DISABLE = 0x1`, `RING_EVENT_FLAGS_DESC = 0x2` (only if `VIRTIO_F_EVENT_IDX` negotiated), 0x3 reserved. Driver Event Suppression is read-only by the device and controls used-buffer notifications sent by the device to the driver. Device Event Suppression is read-only by the driver and controls available-buffer notifications sent by the driver to the device. |
| Supplying buffers | §2.8.21, §2.8.21.1, §2.8.21.1.1 | The driver places the buffer into free descriptors, performs a suitable memory barrier, checks notification suppression, notifies. It sets AVAIL to the driver wrap and USED to its inverse, **and performs a memory barrier before the flags update** (the driver MUST do so). For a chain, the first descriptor's flags are written last, after the rest of the list is written (§2.8.6). |
| Notification | §2.8.21.2, §2.8.21.3.1 | The driver MUST perform a suitable memory barrier before reading the Device Event Suppression structure. `VIRTIO_F_NOTIFICATION_DATA` (bit 38) makes the notify value `le32 { vqn : 16; next_off : 15; next_wrap : 1; }` (§2.9). |
| Receiving used buffers | §2.8.22 | On a descriptor that is not used: enable events in Driver Event Suppression, memory barrier, re-test; then `read_memory_barrier`, read `d->id`, skip `sgs[id]` descriptors, process. |
| Device rules | §2.8.12, §2.8.15, §2.8.16 | The device starts processing descriptors in ring order and writes used descriptors in the order they complete. It MUST NOT use a descriptor unless it observes `VIRTQ_DESC_F_AVAIL` changed (e.g. from the initial zero); it MUST NOT change a descriptor after changing its USED bit. The driver MUST NOT change a descriptor unless it observes the USED bit changed, and MUST NOT change a descriptor after changing AVAIL. |

### 2.1 Modern MMIO transport

Packed virtqueues need a transport that can negotiate feature bit 34 and `VIRTIO_F_VERSION_1`
(bit 32). The legacy MMIO Version 1 interface of the existing driver uses `QueueAlign` and
`QueuePFN` and has no `QueueReady`; the modern MMIO interface (Version 2) is VIRTIO 1.2 §4.2.2,
Table 4.1:

| Register | Offset | Direction | Use in the harness |
|---|---|---|---|
| `MagicValue` | `0x000` | R | `0x74726976` |
| `Version` | `0x004` | R | `0x2` (modern); the existing driver requires `1` |
| `DeviceID` | `0x008` | R | `1` network, `2` block, `3` console (the harness's three devices) |
| `VendorID` | `0x00c` | R | read, not checked |
| `DeviceFeatures` / `DeviceFeaturesSel` | `0x010` / `0x014` | R / W | word 0 for bits 0-31, word 1 for bits 32-63 |
| `DriverFeatures` / `DriverFeaturesSel` | `0x020` / `0x024` | W / W | word 0, word 1 |
| `QueueSel` | `0x030` | W | queue index |
| `QueueNumMax` | `0x034` | R | maximum queue size |
| `QueueNum` | `0x038` | W | Queue Size; must be a power of two in the harness (§2.8.10.1 allows any size; the harness restricts to a power of two because the lane/ring uses a mask) |
| `QueueReady` | `0x044` | RW | 1 to enable |
| `QueueNotify` | `0x050` | W | queue index, or `le32 { vqn:16, next_off:15, next_wrap:1 }` with `VIRTIO_F_NOTIFICATION_DATA` |
| `InterruptStatus` | `0x060` | R | bit 0 Used Buffer Notification, bit 1 Configuration Change Notification |
| `InterruptACK` | `0x064` | W | same bits |
| `Status` | `0x070` | RW | `ACKNOWLEDGE = 1`, `DRIVER = 2`, `DRIVER_OK = 4`, `FEATURES_OK = 8`, `DEVICE_NEEDS_RESET = 64`, `FAILED = 128`; writing 0 resets |
| `QueueDescLow` / `High` | `0x080` / `0x084` | W | 64-bit physical address of the descriptor ring |
| `QueueDriverLow` / `High` | `0x090` / `0x094` | W | 64-bit physical address of the driver area (Driver Event Suppression) |
| `QueueDeviceLow` / `High` | `0x0a0` / `0x0a4` | W | 64-bit physical address of the device area (Device Event Suppression) |
| `ConfigGeneration` | `0x0fc` | R | 8-bit config change counter |
| device config | `0x100`+ | R/W | network: MAC at `0x100`; block: capacity etc. (§5.2.4) |

The driver initialization sequence is §3.1.1: reset (Status = 0, wait for read 0), set
ACKNOWLEDGE, set DRIVER, read DeviceFeatures (Sel 0 and 1), write DriverFeatures (accept the
subset), set FEATURES_OK, read back FEATURES_OK (if clear, fail), then configure each queue
(QueueSel; QueueNum; QueueDesc/Low/High; QueueDriver/Low/High; QueueDevice/Low/High; QueueReady = 1),
then set DRIVER_OK. Feature bits in the negotiation: `VIRTIO_F_VERSION_1` (32),
`VIRTIO_F_ACCESS_PLATFORM` (33), `VIRTIO_F_RING_PACKED` (34), `VIRTIO_F_IN_ORDER` (35),
`VIRTIO_F_ORDER_PLATFORM` (36), `VIRTIO_F_NOTIFICATION_DATA` (38), `VIRTIO_F_RING_RESET` (40),
`VIRTIO_F_EVENT_IDX` (29), `VIRTIO_F_INDIRECT_DESC` (28).

## 3. The mapping: VIRTIO 1.2 ↔ PRELOAD / TrikeShed / `!trikeshed.lane`

| VIRTIO 1.2 item (clause) | PRELOAD / TrikeShed value | MLIR IR | Where it lands |
|---|---|---|---|
| A page-aligned physical DMA region (descriptor ring, driver area, device area, buffers) | `Series<Byte>` (`ByteSeries`) over the region; the base address is a witness, not a value the device deduces | `!trikeshed.series<i8>` | New DMA descriptor type in the Ring 0 module; the existing `memref.global ... {alignment = 4096}` + `memref.extract_aligned_pointer_as_index` pattern (`virtio-net.mlir` lines 52-53, 148-162) is its first implementation |
| Descriptor Ring, 16 × q bytes, 16-byte aligned (§2.8.10.1, §2.8.13) | `Series<Byte>` of length `16 * q`; the ring's byte head and tail are the cursor | `!trikeshed.series<i8>` plus `!uring.lease<ring (16*q), i8>` | New `virtio` helper module beside `utils/mach/virtio-net.mlir`; `q` is a power of two, so `16 * q` is too |
| `pvirtq_desc` (§2.8.13) | a 16-byte view of the byte series: `addr: i64 @ 0`, `len: i32 @ 8`, `id: i16 @ 12`, `flags: i16 @ 14`, little-endian | `!trikeshed.join<!trikeshed.join<i64, i32>, !trikeshed.join<i16, i16>>` is the typed view; the memory is the byte series | `@descriptor(%ring, %slot)` helpers |
| `flags` (`AVAIL` bit 7, `USED` bit 15) | an atomic 16-bit read/write at byte offset `16 * slot + 14`: release before exposing AVAIL, acquire before reading USED | `llvm.load volatile ... atomic acquire` / `llvm.store volatile ... atomic release` on `!llvm.ptr` to `i16` | Same instructions as `@acquire16`/`@release16` (`virtio-net.mlir` lines 133-146); the offsets are the packed ones |
| Driver wrap counter and Device wrap counter (§2.8.1) | `Join<Int, Int>` = `(slot, wrap)` (a `Twin<Int>`); initial `(0, 1)`; toggled when `slot` wraps to 0 | `!trikeshed.twin<i32>` | New per-queue registers in the module's frame (not global; the queue lives as long as the subnet that allocated it) |
| Queue Size (§2.8, §2.8.10.1) | the lane/ring room `q`, a power of two; the harness accepts the spec's maximum 2^15 and uses 256 first | `!trikeshed.lane<ring q, ...>` for bookkeeping, `!uring.lease<ring (16*q), i8>` for the window | `q` is a type parameter, so it is checked at compile time |
| Driver Event Suppression (Driver Area, 4 bytes; read by device) (§2.8.10, §2.8.14) | 4-byte `Series<Byte>` view: `desc: {off:15, wrap:1}`, `flags: {flags:2, reserved:14}`; `ENABLE=0`, `DISABLE=1`, `DESC=2` | `!trikeshed.join<!trikeshed.twin<i16>, !trikeshed.twin<i16>>` view | Written by the driver before notifying, per §2.8.21.2 |
| Device Event Suppression (Device Area, 4 bytes; read by driver) (§2.8.10, §2.8.14) | the same 4-byte view | the same | Read before notifying, after a memory barrier (§2.8.21.3.1) |
| Available-buffer notification (§2.9) | a row on the device's notify synapse; with `VIRTIO_F_NOTIFICATION_DATA` the value is `le32 {vqn:16, next_off:15, next_wrap:1}` | `!trikeshed.join<i32, i32>` or `i32` | A `mach`-style `msg_send` into the device's control port, or a store to `QueueNotify` in the first cut |
| Used-buffer interrupt (§2.8.22, §4.2.2 `InterruptStatus` bit 0) | the handler appends one row to an edge ring of `i64` and returns; the outermost subnet fires it and reads `used_wrap_count` from the ring's state, i.e. an atomic cursor advance | `!trikeshed.lane<ring 1, i64>` (one row per interrupt) with the device's slot and InterruptStatus as the cell | `utils/mach/aarch64/machine.mlir`'s `irq` (line 80) extended; see §4 |
| Configured status bits (§3.1.1) | `Join<Int, Int>`? no: an integer bitmask is an enum-like value; the harness uses a closed set of constants | `i32` constants in the module | `@start` |

### 3.1 Kotlin-side value classes for the same fields

The Kotlin mirror (TrikeShed `commonMain`, if the hosted arm mirrors the booted one):

```kotlin
// One descriptor is a view, never a copy: the bytes stay in the DMA region.
@JvmInline value class DmaByte(val offset: Int)
@JvmInline value class DescSlot(val value: Int)        // 0 until q
typealias Wrap = Int                                  // 0 or 1
typealias RingCursor = Join<DescSlot, Wrap>           // slot j wrap
typealias DmaWindow = Series<Byte>                    // the whole descriptor ring
// pvirtq_desc §2.8.13, little endian at offsets 0, 8, 12, 14
typealias PackedDesc = Join<Join<Long, Int>, Join<Short, Short>>
typealias EventSuppress = Join<Twin<Short>, Twin<Short>>
```

The types are zero-cost: `@JvmInline value class` for the indices (`DescSlot`, `DmaByte`) and
`typealias` for the composite shapes, as PRELOAD.md's "Taxonomical self-doc" and "Naming /
taxonomy" require (lines 332-341, 396-399). The ring itself is the existing
`RingSeries<T>` / `!trikeshed.lane<ring q, ...>`, not a second ring class.

## 4. Interrupts into atomic cursor advances

The brief's Ring 0 requirement is that a device interrupt becomes an atomic cursor advance.
Today the booted machine has only the timer interrupt:

- aarch64 (`utils/mach/aarch64/machine.mlir` lines 50-64, 79-104): `machine_start` sets
  GICD_CTLR at `0x0800_0000` to 1, writes bit 30 to `0x0800_0100` (GICD_ISENABLER0 at
  `0x0800_0000 + 0x100`; the constant is 134217984), writes 255 to the CPU interface's priority
  mask at `0x0801_0004`, sets GICC_CTLR at `0x0801_0000` to 1 and arms the timer; `irq` reads the
  acknowledge register at `0x0801_000c`, masks with 1023, tests id 30 (the timer), ticks, and
  writes the end register at `0x0801_0010`. IRQs 48-79 are SPIs 16-79: they are enabled in
  GICD_ISENABLER1 (`0x0800_0104`, IRQs 32-63) and GICD_ISENABLER2 (`0x0800_0108`, IRQs 64-95).
- riscv64 (`utils/mach/riscv64/machine.mlir` lines 70-79): `irq(%cause: i64)` tests only
  `-9223372036854775801` = `0x8000_0000_0000_0007` (machine timer interrupt); `start.S`'s
  `timer_irq_on` sets `mie.MTIE`.

The specified change:

1. Enable the device's interrupt in the machine's controller: aarch64 GIC SPI 16 + slot
   (IRQs 48-79) in the distributor's enable register for that IRQ, priority in GICD_IPRIORITYR,
   and the CPU interface's priority mask already open (255). riscv64: QEMU's virt PLIC enables
   the corresponding source for the S-mode/M-mode context; if the PLIC path is not written in
   the first cut, riscv64 keeps polling and the aarch64 boot is the acceptance arm. (The
   `virtio_mmio` slots stay the same: aarch64 0x0a00_0000 + slot*0x200, 32 slots; riscv64
   0x1000_1000 + slot*0x1000, 8 slots.)
2. The interrupt handler does only what `SYNAPSE-KERNEL.md` §4 allows: read the device's
   `InterruptStatus` (0x060), write the same bits to `InterruptACK` (0x064), append one row
   (the slot and status) to the edge ring (`!trikeshed.lane<ring 1, i64>` or wider), and return.
3. The outermost subnet fires the edge ring. The device's subscriber treats the completion as
   a cursor advance: it reads the used descriptor's flags with acquire semantics, takes the
   window (`uring.acquire` on the descriptor ring's byte lane), reads the belonging buffers as
   `val` views (`uring.window`), hands them to the next seat, and releases the window
   (`uring.release`), which sets the lane's head to `head + count` and count to 0. That is the
   O(1) advance of `!uring.lease` and the "atomic cursor advance" of the brief: one release store
   to the head, after the last read of the window.

The existing aarch64 code's `irq` already has the "acknowledge, handle, end" shape; the
extension adds the device id range and the edge-ring append. The ordering rule is the VIRTIO
one (§2.7.13.3.1 / §2.8.1 / §2.8.21.1.1): the driver releases the avail index/flags only after
the descriptor is written, and reads the used flags/idx with acquire before reading the buffer.
The existing `@acquire16`/`@release16` are the exact instruction shape (`virtio-net.mlir` lines
133-146).

## 5. The delta from today (G1)

| Piece today | Piece specified | Exact place to change |
|---|---|---|
| Legacy virtio-mmio Version 1 register sequence, `GuestPageSize` 4096, `QueueAlign`, `QueuePFN` (`virtio-net.mlir` line 23-25, `@queue` line 202, `@start` line 232) | Modern MMIO Version 2: `QueueDescLow/High`, `QueueDriverLow/High`, `QueueDeviceLow/High`, `QueueReady`, `DeviceFeaturesSel`/`DriverFeaturesSel`, Status FEATURES_OK protocol (§3.1.1, §4.2.2 Table 4.1) | `utils/mach/virtio-net.mlir` (or a new `utils/mach/virtio-ring.mlir` it includes), `@legacy_net` line 177, `@queue` line 202, `@start` line 232 |
| Split virtqueues, 3 pages per queue, 256 entries (`memref<12288xi8>` globals at lines 52-53, layout comment lines 28-31) | Packed virtqueues: Descriptor Ring 16 × q, Driver Event Suppression 4 bytes, Device Event Suppression 4 bytes; `pvirtq_desc` field order addr/len/id/flags; AVAIL/USED wrap bits; event suppression structs (§2.8) | New ring helpers; `@receive_queue`, `@transmit_queue` become `Series<Byte>` (or `memref<sizeof>` with byte views) plus the two 4-byte areas |
| `VIRTIO_F_ANY_LAYOUT` (bit 27) and MAC (bit 5) only; no packed feature | `VIRTIO_F_VERSION_1` (32), `VIRTIO_F_RING_PACKED` (34); optional `VIRTIO_F_IN_ORDER` (35), `VIRTIO_F_NOTIFICATION_DATA` (38), `VIRTIO_F_EVENT_IDX` (29), `VIRTIO_F_RING_RESET` (40) | `@start` line 232 feature negotiation; read DeviceFeatures word 1 via `DeviceFeaturesSel = 1` |
| Polled queues, interrupts disabled for virtio (machine.mlir lines 11-13) | Device IRQ enabled; handler appends to an edge ring; outermost subnet fires it; used-descriptor processing as a lease/window/release over the descriptor ring's byte series | `utils/mach/aarch64/machine.mlir` `irq` (line 79), `machine_start` (line 50); `utils/mach/riscv64/machine.mlir` `irq` (line 72) and `start.S`; `test/mlir/mach.mlir` or a new `test/mlir/virtio-packed.mlir` |
| Queue memory as `memref.global` static arrays | DMA region as `Series<Byte>` with a physical base and page alignment; the lease `!uring.lease<ring (16*q), i8>` on its byte window | `utils/mach/virtio-net.mlir`; `TrikeShed` hosted mirror if it is written |
| No check of the packed layout against the device | A FileCheck + QEMU check: the packed ring's descriptor bytes and event suppression bytes are read back, the device answers a frame, and `make check` holds booted = hosted (the existing `Makefile` `check` target, line 90) | `utils/mach/Makefile` (`OBJECTS` line 40, `check` line 90) |

## 6. Acceptance (not yet run; this is the test plan)

1. `mlnix-opt --uring-lease-to-trikeshed` on a module with `uring.acquire`/`uring.window`/`uring.release` over a
   `!trikeshed.lane<ring (16*q), i8>` verifies and lowers; `--trikeshed-lower-cursors` lowers the
   ring to count/head/rows.
2. `make -C utils/mach check ARCH=aarch64` passes with the packed driver: booted output equals
   hosted output, and the interrupt log shows the device interrupt (SPI 16 + slot) as well as
   the timer's.
3. A hostile layout test: a descriptor whose AVAIL bit is wrong is never consumed; a
   window whose lease is not released is a verifier error (`MustConsumeOnce`), not a leak.
4. The existing `test/mlir/mach.mlir` and `test/mlir/mach-feedback.mlir` still pass unchanged:
   the packed driver is a new module, not a change to the mach dialect's laws.

## 7. What this specification does not claim

- No device-side conformance (a VIRTIO *device* is the QEMU device; the harness is a driver).
- No completion of the Ring 0 physical hardware work beyond the two QEMU machines
  (aarch64/riscv64 `virt`) that `utils/mach` already targets.
- No `IOMMU` / `VIRTIO_F_ACCESS_PLATFORM` translation in the first cut: the booted image
  identity-maps its memory (`utils/mach/aarch64/start.S` builds one level-1 table of 1 GiB
  blocks, devices `[0, 1G)`, RAM `[1G, 2G)`), so the physical address is the address it writes.
  If the platform needs translation, `VIRTIO_F_ACCESS_PLATFORM` (bit 33) is the feature to
  negotiate first.
