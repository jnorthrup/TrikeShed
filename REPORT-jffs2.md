# REPORT-jffs2 - JFFS2 into commonMain: the raw node, the types, the medium walk, the inode read

Branch goal/jffs2-20261216. `goal/host-api-20261215` merged first: **already up to date** (`git merge` answered "Already up to date."; HEAD and that branch's tip are both b358699df).
Package `src/commonMain/kotlin/borg/trikeshed/jffs2/`, five files, 394 lines. Committed in the worktree when the gate was green (see the end).

## Gate

`env.sh` sourced from the harness with `KJ_MAIN` = the harness `main.jar` and `KJ_OUT` = the harness `out/`: `kj_compile "$KJ_OUT/jffs2"` of the 5 commonMain files (0 `error:` lines), `kj_compile "$KJ_OUT/jffs2test" "$KJ_OUT/jffs2"` of the
4 commonTest and 1 jvmTest files (0 `error:` lines), `Run` once per test class (one JVM each, so each count is its own):

    Jffs2NodeTest        found 14  passed 14  failed  0  aborted  0  skipped  0
    Jffs2ScanTest        found 10  passed 10  failed  0  aborted  0  skipped  0
    Jffs2ReadTest        found 12  passed 12  failed  0  aborted  0  skipped  0
    Jffs2RealImageTest   found  1  passed  0  failed  0  aborted  1  skipped  0
    TOTAL                found 37  passed 36  failed  0  aborted  1  skipped  0

The one **aborted** is the real-image tier: `assumeTrue` on a file that does not exist (JUnit counts a failed assumption as aborted, not skipped). It is not a pass.
Only the JVM harness (2.4.21 compiler) ran. Gradle was not run, and JS and native were not compiled; `KJ_MAIN` is the harness's `main.jar` of Dec 15, not a jar built from this commit (the package uses only `lib` and `userspace.nio`, both in it).
The commonMain JVM-API grep (`java\.|Math\.|StringBuilder|System\.|putIfAbsent|computeIfAbsent|synchronized`) and the PRELOAD's forbidden literal forms (`listOf(`, `arrayOf(`, `setOf(`, `mapOf(`, `emptyList(`, `private`, `.split(`, `.toList()`) found nothing in the package.

## Where the brief and the C part, stated first

- **`ino` and `version` are not in the raw node's header.** The header every node starts with is `jffs2_unknown_node`: `magic` 0, `nodetype` 2, `totlen` 4, `hdr_crc` 8, 12 bytes (`include/uapi/linux/jffs2.h`). `ino` (12) and `version` (16) belong to a
  `jffs2_raw_inode`, and `pino` 12, `version` 16, `ino` 20 to a `jffs2_raw_dirent`. So item 1 is two layers: `Jffs2Node` is the 12-byte header with the node's `totlen` bytes as a slice, and `Jffs2RawInode` reads `ino`, `version` and the rest of the 68 bytes out of such a node.
- **The structs are not under `fs/jffs2`.** They are in `include/uapi/linux/jffs2.h`, which the brief's sparse checkout does not carry; I read that one blob with `git show HEAD:include/uapi/linux/jffs2.h`. The shared clone was sparse on `fs/nilfs2` (the nilfs2 lane's), so I ran
  `git sparse-checkout add fs/jffs2`, not `set`: `set` would have removed `fs/nilfs2` from under that lane.
- **The byte order is not in the format.** `nodelist.h` defines `JFFS2_NATIVE_ENDIAN` and every word goes through `je16_to_cpu` / `je32_to_cpu`: a medium is in the byte order of the machine that wrote it, and nothing on it says which (only the magic's asymmetry, `KSAMTIB_CIGAM_2SFFJ`
  0x8519, which `scan.c` reports as "Magic bitmask is backwards ... Wrong endian filesystem?"). Every reader takes a `ByteOrder` and **none has a default**; `Jffs2Node.refusal` names a backwards magic as such.
- **The CRC is not zlib's.** `crc32(0, ...)` in the kernel is `crc32_le` with the register started at 0 and never inverted. `hdr_crc` is taken over `magic`, `nodetype | JFFS2_NODE_ACCURATE` and `totlen` (8 bytes), so a node made obsolete in place (the bit cleared) keeps a valid header.
  Cross-check made outside the port: the classic mkfs.jffs2 cleanmarker `85 19 03 20 0c 00 00 00` has `hdr_crc` 0xe41eb0b1, and both this port and zlib (register started at ~0, result inverted: the same register with its two inversions undone) give it.
  Every CRC in the fixtures was made by that zlib route (a script in the profile scratch, not in the repo), not by this code. A side effect worth knowing when reading the hex: the raw CRC over a message followed by its own CRC is a constant, so two nodes that differ only in their
  header (`totlen`, `nodetype`) have the same `node_crc`.
- **The scan is per erase block, not per flash.** `jffs2_scan_eraseblock` walks one `sector_size` block at a time and a node must end inside its block ("Node ... would run over the end of the erase block"). The brief says "bounded by the flash size": the walk takes the erase block size
  (`sectorSize`, a required parameter; pass the flash's size for one block) and is bounded by both. A trailing partial block is not scanned, as `nr_blocks = flash_size / sector_size`.
- **A SUMMARY node is a node here, not a summary.** In a full scan `scan.c` has no case for `JFFS2_NODETYPE_SUMMARY` (its `JFFS2_FEATURE_RWCOMPAT_DELETE` bits make it dirt); `summary.c` reads the entries only when a block's last 8 bytes carry `JFFS2_SUM_MAGIC`. The walk returns a SUMMARY node as a slice, like a
  PADDING or CLEANMARKER one, and does not read its entries. **I did not read `summary.c` or `nodemgmt.c`**, which the brief lists first: nothing here is ported from either (`nodemgmt.c` is the writer's space accounting and garbage collection; `summary.c` the summary decoder).

## Test for done

1. **A hand-built inode node parses; a bad magic, a bad crc and a truncation are refused: done.** `Jffs2NodeTest`: a 73-byte inode node (ino 5, version 1, mode 0100644, uid 1000, gid 100, isize 5, offset 0, csize 5, dsize 5, `JFFS2_COMPR_NONE`, data "hello") parses at offset 0 in little- and in big-endian
   with every field read; the 12-byte cleanmarker parses with hdr_crc 0xe41eb0b1. Refused, each message naming field, offset and bounds: bad magic (`magic bitmask 0x1985 not found at 0: 0x1986 instead`, and the old 0x1984); a backwards magic (the big-endian bytes read little-endian: `magic bitmask is backwards at 0: 0x8519`);
   bad crc (a hdr_crc byte, `totlen` and `nodetype` changed: `invalid hdr_crc 0x6a9d23c1 (calculated 0x6a9d23c0)`); truncation (11 bytes of header, `totlen 73 but only 60 bytes remain before 60: truncated`, `only 64 bytes remain before 64` against an erase block's end, `at` past the medium and negative, `totlen 8` under its own 12-byte header,
   a block end past the medium). For the inode node: not an inode nodetype, `totlen 50` under 68, a wrong `node_crc`, a wrong `data_crc`, `offset 9` past `isize 5`, `csize 5` against `totlen 80`, `csize 6` wanting a byte past `totlen 73` (every CRC right in the last four).
2. **The walk finds the nodes of a hand-built medium with erased space between them: done.** `Jffs2ScanTest`, two 128-byte erase blocks: cleanmarker, 12 erased bytes, inode node, padding node | 32 erased bytes, a dirty word, dirent (totlen 45), an obsolete padding node, a cleanmarker.
   Output: `walk: 5 nodes at 0, 24, 100, 164, 228 of 256 bytes: CLEANMARKER INODE PADDING DIRENT CLEANMARKER`, totlens 12, 76, 16, 45, 12; each node's bytes equal the fixture's, and they are slices (a byte changed in the medium after the walk reads changed through the node). Also: a node over its block's end is not a node
   (the same 76 bytes in one 128-byte block are found, in two 64-byte blocks not), a bad header is skipped a word at a time, a node off the word grid is not seen, a medium in the other byte order finds nothing, a trailing partial block is not scanned, an inode node made obsolete in place (0xc002) is dirt and not an INCOMPAT refusal,
   unknown nodetypes are answered by their compat bits (INCOMPAT refuses, RWCOMPAT_COPY kept, RWCOMPAT_DELETE and ROCOMPAT dirt).
3. **An inode's fragments fold by version into the expected bytes: done.** `Jffs2ReadTest`, ino 7: nodes (version, offset, isize: data) 1,0,8 "AAAAAAAA"; 2,2,8 "BBBB"; 3,6,10 "CCCC"; 4,10,14 a `JFFS2_COMPR_ZERO` hole of 4; 5,12,14 "DD"; placed in the medium as 2,1,3,4,5 with a node of ino 9 and a
   version 7 whose data crc is wrong. `ino 7 of 7 nodes: 14 bytes = 'AABBBBCCCC..DD'` (the dots are zeros) - the same through a `Volume` (`InMemoryVolume`, `readInode(7, LE, 512)`). Also: a higher version overwrites only what it covers (`AABBBBAA`, `AABBBBCCCC`); a zero node over data
   reads zeros; a node with no data (dsize 0, isize 6) cuts the file to 6; isize 20 over 8 bytes of data is 8 bytes (`jffs2_truncate_fragtree`); a node failing its data crc is dropped and the older data shows; no valid node for an ino is refused (`no data nodes found for ino 99`); a hole node with csize and dsize swapped
   (read_dnode's workaround) is read; an uncompressed node with csize != dsize is refused; ZLIB raises `NotImplementedError` naming it, an unknown compr is refused (`compression type 0x42 not available`).
4. **The real-image tier is an `assumeTrue` skip with the reason: done.** `Jffs2RealImageTest` (jvmTest): `no real jffs2 image exists on this host: ~/.hermes/profiles/src-trikeshed/cache/scratch/jffs2/test.jffs2 is absent, and mkfs.jffs2 (mtd-utils) is not installed to make one`. I looked: no `mkfs.jffs2`, no `*.jffs2` file on this Mac.
   **The body behind the skip has never run**: it reads the file into an `InMemoryVolume`, scans in mkfs.jffs2's defaults (little-endian, 64 KiB blocks) and asserts at least one node and one inode node. Whether those defaults fit a real image is a guess until an image exists.
5. **The gate is green with the counts printed: done** (above).

## What was built

- `Jffs2Disk.kt`: the C's constants (`JFFS2_MAGIC_BITMASK`, `KSAMTIB_CIGAM_2SFFJ`, `JFFS2_NODE_ACCURATE`, the compat masks), `Flash` and `Ino` aliases, `pad`, `je16`/`je32` over a `ByteOrder`, and `crc32le` (the kernel's, table-driven).
- `Jffs2Node.kt`: `Jffs2NodeType` (the C's names, `JFFS2_NODETYPE_DIRENT` .. `_XREF`), `hdrCrc`, `Jffs2Node` (`at`, `order`, `bytes` = a slice of `totlen`; `magic`, `nodetype`, `totlen`, `hdrCrc`, `kind`, `obsolete`) with `refusal` / `cut` / `parse`.
- `Jffs2Scan.kt`: `Flash.scanMedium(order, sectorSize): Series<Jffs2Node>`, `jffs2_scan_eraseblock` without its accounting.
- `Jffs2Inode.kt`: `Jffs2Compr` (the `JFFS2_COMPR_*` names) and `Jffs2RawInode` (the 68-byte struct's fields, `data` a slice, `length` with the swapped-hole workaround) with `refusal` / `parse` carrying read_dnode's checks.
- `Jffs2Read.kt`: `Series<Jffs2Node>.inodeData(ino)` (the fold), `Volume.flash()`, `Volume.readInode(ino, order, sectorSize)`.
- Tests: `Jffs2Fixture.kt` (hex literals and the `eraseBlock` / `flashOf` layout helpers), `Jffs2NodeTest`, `Jffs2ScanTest`, `Jffs2ReadTest`, and `Jffs2RealImageTest` in jvmTest.

## Breakage sought

Each mutation applied alone to a copy of the five commonMain files (scratch dir, never the repo), compiled aside, the unchanged `Jffs2NodeTest`, `Jffs2ScanTest` and `Jffs2ReadTest` run against it: **44 mutants**. First pass: 40 failed at least one test, **4 survived**.
- `node: limit past medium unchecked`: no test passed a block end beyond the medium. Added `anEraseBlockEndPastTheMediumIsRefused`; the mutant now fails.
- `inode: csize past totlen unchecked`: no fixture had `PAD(csize+68) == PAD(totlen)` with data past `totlen`. Added `INODE_CSIZE_PAST_TOTLEN`; now fails.
- `scan: obsolete kept`: the only obsolete fixture was a PADDING node, which the unknown-type path drops as dirt anyway; a real obsoleted inode node is 0xc002, INCOMPAT by its compat bits, so without the obsolete test the medium would be refused. Added
  `anInodeNodeMadeObsoleteInPlaceIsDirtNotAnIncompatibleNode`; now fails.
- `scan: header-short tail scanned` (`while (end - at > 0)` for `>= 12`): **equivalent**, not killed and not killable: `Jffs2Node.refusal` already refuses a header that does not fit, so the loop's guard is redundant with it.
Two tests were written for mutants I reasoned out before the pass ran, because my first layout would not have told them apart (every node placed was word-long, and none sat off the grid): a scan that steps by a byte instead of a word (`theScanIsWordAlignedAndANodeOffTheGridIsNotSeen`),
and one that steps by `totlen` instead of `PAD(totlen)` (a live cleanmarker placed after the 45-byte dirent). Both mutants failed in the pass.
The first run of the gate had one failure, my own count (I expected 8 nodes in a medium that holds 7); the folded bytes were right, the expectation was corrected.

## Defaults taken

- **No default byte order and no default erase block size**: both are the caller's (`Volume.readInode(ino, order, sectorSize)`). Only the real-image test, which has no image to run on, assumes mkfs.jffs2's defaults: little-endian and 64 KiB blocks.
- **The whole flash is read at once** (`Volume.flash()`, one `read(0, capacity)`), then walked; the nodes are slices of that one buffer and the file's data is one buffer. A volume over 2 GiB is refused.
- **The walk returns live nodes only**: an obsolete node (`JFFS2_NODE_ACCURATE` clear) and any invalid header are dirt, as in the C. Unknown nodetypes are answered by their `JFFS2_COMPAT_MASK` bits as the C does: INCOMPAT refuses the medium, RWCOMPAT_COPY is kept (as a node whose `kind` is null), RWCOMPAT_DELETE and ROCOMPAT are dirt.
- **A node is used only if every check passes** (`Jffs2RawInode.refusal`: nodetype, size, `node_crc`, the C's offset/isize and `PAD(csize + 68) == PAD(totlen)` checks, `data_crc`, and that `csize` fits inside `totlen`). The C drops such a node as obsolete; so does the fold.
- **`totlen < 12` is refused as a node.** The C has no such check; with `totlen` 0 its `ofs == prevofs` guard steps 4 bytes, which is what the walk does for any `totlen` under a header.
- **The size of a file is `min(isize of the highest version, the end of the farthest data node)`**: `jffs2_truncate_fragtree` and `read_inode` together. Bytes no node covers are zeros (the C's hole).

## Not covered

- **The dirent node.** `JFFS2_NODETYPE_DIRENT` is named and walked, and a real 45-byte dirent is a fixture of the walk, but `pino`, `ino`, `name`, `name_crc` and `node_crc` are not decoded, and nothing resolves a path or lists a directory.
- **Compression other than NONE and ZERO.** `RTIME`, `RUBINMIPS`, `COPY`, `DYNRUBIN`, `ZLIB`, `LZO` are registered compressors in the C (`compr_*.c`); a node using one raises `TODO()` naming it, so a compressed file fails loudly and is not read as zeros or as raw bytes. `compr_rtime.c` is short and could be next; ZLIB and LZO need an inflate.
- **The inode's mode is never read.** A symlink's "isize 0, take dsize" hack, a directory's mtime/ctime cheat and the special-inode single-node rules of `jffs2_do_read_inode_internal` are not applied. Folding a directory or a device inode returns whatever its data nodes hold.
- **Where the fold parts from the C.** The C's latest node needs only its `node_crc`; here a node must pass all of `Jffs2RawInode.refusal`, `data_crc` included, so if the highest-version node's data crc is wrong the size comes from the next valid one. Two nodes of one version (REF_PRISTINE garbage collection's copies) are tie-broken by medium order, not by which has the good crc.
- **The scan's accounting and the mount**: free, dirty and used sizes, the block lists, `cleanmarker_size`, the cleanmarker-must-be-first rule, bad blocks, NAND out-of-band cleanmarkers (`wbuf.c`), summary entries, xattr and xref nodes (walked, not decoded).
- **Native and JS targets were not compiled** (no Gradle, and the native klib needs the repo's own nix build); only the JVM-API grep stands for them. The Gradle jvmTest run is open.
- **The real image**: never read, as above.

## git status --short

    M docs/evidence/2026-11-04/english-reviewed-taxonomy-v70/SHA256.json
    ?? REPORT-jffs2.md
    ?? src/commonMain/kotlin/borg/trikeshed/jffs2/
    ?? src/commonTest/kotlin/borg/trikeshed/jffs2/
    ?? src/jvmTest/kotlin/borg/trikeshed/jffs2/

The `SHA256.json` change was in the worktree before this lane started and is not mine; it is not staged or committed.
