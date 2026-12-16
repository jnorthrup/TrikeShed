# REPORT-ubifs - UBIFS into commonMain: the UBI headers, the superblock and master node, the LPT, the log, the index, the read path

Branch goal/ubifs-20261216. `goal/host-api-20261215` merged first: **already up to date** (HEAD and that branch's tip are both b3da0d32f; `git merge-base --is-ancestor` says HEAD contains it). I also ran one `git fetch --quiet` while checking that; it printed nothing and moves no local branch.
Package `src/commonMain/kotlin/borg/trikeshed/ubifs/`, nine files, 1529 lines. Committed in the worktree when the gate was green (see the end). The `on-disk-format-port` skill is not in this session's skill list; I read its `SKILL.md` from the profile and followed it (C first, two test tiers, refusals that name field and bounds, mutation).

## Gate

`env.sh` sourced from the harness with `KJ_MAIN` = the harness `main.jar` and `KJ_OUT` = a private `out-ubifs/` (the runner copied in): `kj_compile "$KJ_OUT/ubifs"` of the 9 commonMain files (0 `error:` lines), `kj_compile "$KJ_OUT/ubifstest" "$KJ_OUT/ubifs"` of the
9 commonTest and 1 jvmTest files (0 `error:` lines), `Run` once per test class (one JVM each, so each count is its own) and once over all nine:

    UbiMediaTest         found  9  passed  9  failed  0  aborted  0  skipped  0
    UbifsNodeTest        found 10  passed 10  failed  0  aborted  0  skipped  0
    UbifsSuperblockTest  found  6  passed  6  failed  0  aborted  0  skipped  0
    UbifsMasterTest      found  9  passed  9  failed  0  aborted  0  skipped  0
    UbifsLptTest         found 13  passed 13  failed  0  aborted  0  skipped  0
    UbifsLogTest         found  8  passed  8  failed  0  aborted  0  skipped  0
    UbifsIndexTest       found  7  passed  7  failed  0  aborted  0  skipped  0
    UbifsReadTest        found 17  passed 17  failed  0  aborted  0  skipped  0
    UbifsRealImageTest   found  1  passed  0  failed  0  aborted  1  skipped  0
    TOTAL                found 80  passed 79  failed  0  aborted  1  skipped  0     (one JVM over all nine: the same 80 / 79 / 0 / 1 / 0)

The one **aborted** is the real-image tier: `assumeTrue` on a file that does not exist (JUnit counts a failed assumption as aborted, not skipped). It is not a pass.
Only the JVM harness (2.4.21 compiler) ran. Gradle was not run, JS and native were not compiled; `KJ_MAIN` is the harness's `main.jar` of Dec 15, not a jar built from this commit (the package uses only `lib`, `collections.SeriesBuffer` and `userspace.nio`, all in it).
The commonMain JVM-API grep (`java\.|Math\.|StringBuilder|System\.|putIfAbsent|computeIfAbsent|synchronized|String\.format`) and the PRELOAD's forbidden forms (`listOf(`, `arrayOf(`, `byteArrayOf(`, `setOf(`, `mapOf(`, `emptyList(`, `private`, `.split(`, `expect`/`actual`)
found nothing in the package, tests included (the one `java.io.File` is the jvmTest real-image test, as in the sibling lanes).
The gate's first run had 4 failures, **all mine in the tests, none in the package**: three test setups that laid a node over a LEB without erasing the node's leftover bytes (the scan correctly called the rest garbage), and an expectation of `error 9` where the C checks the LEB count first
(a bigger `jhead_cnt` also raises `min_leb_cnt`). A fifth expectation was wrong about the scan: a flipped first magic byte is `garbage`, not `bad magic`, because `ubifs_scan_a_node` hands any non-matching magic to `scan_padding_bytes`.

## Where the brief and the C part, stated first

- **The brief mixes up UBI's three records.** `ec`, `vid_hdr_offset`, `data_offset` and `image_seq` are in `struct ubi_ec_hdr` (magic "UBI#"), not in the VID header (magic "UBI!"), which carries `vol_type`, `copy_flag`, `compat`, `vol_id`, `lnum`, `data_size`, `used_ebs`, `data_pad`, `data_crc`, `sqnum`.
  The volume table record has **no magic and no version**: `reserved_pebs`, `alignment`, `data_pad`, `vol_type`, `upd_marker`, `name_len`, `name[128]`, `flags`, `crc`. Three classes: `UbiEcHdr`, `UbiVidHdr`, `UbiVtblRecord`.
- **"A bad version" is the EC header's.** `validate_ec_hdr` (io.c) and attach.c:998 check `version != UBI_VERSION`; `validate_vid_hdr` has no version check at all, so a VID header with version 9 and a good CRC parses (a test says so). I did not invent a refusal the C does not make.
- **The UBI CRC is not zlib's.** `crc32(UBI_CRC32_INIT, ...)` / `crc32(UBIFS_CRC32_INIT, ...)` is `crc32_le` with the register started at 0xFFFFFFFF and never inverted. UBI's words are big-endian (`__be32`), UBIFS's little-endian; the order is per struct and no reader defaults.
- **The device's numbers are not on the medium.** `validate_vid_hdr` and `vtbl_check` compare against `ubi->leb_size`, `min_io_size`, `good_peb_count`; `validate_ec_hdr` against `ubi->vid_hdr_offset` and `leb_start`. They are required parameters of the VID and vtbl parses; the EC header's two are optional (`null` compares nothing).
- **The superblock has no max I/O and no separate magic.** `max_write_size` is `c->di.max_write_size`, UBI device info, not a field; the magic of a superblock is the common header's `UBIFS_NODE_MAGIC`. The "index and journal lpt numbers" are the master node's: `root_lnum/offs/len` (index root), `log_lnum`, `lpt_lnum/offs`, `ihead_*`;
  the superblock has `log_lebs`, `lpt_lebs`, `orph_lebs`, `jhead_cnt`, `fanout`, `lsave_cnt`.
- **There is no "journal head" record.** There are three journal heads (`UBIFS_GC_HEAD`, `UBIFS_BASE_HEAD`, `UBIFS_DATA_HEAD`), each writing one bud LEB, and the **log** (a commit start node and reference nodes `lnum, offs, jhead`) that names the buds. I ported the log pass of `ubifs_replay_journal`: commit start, refs, and where the log ends (`UbifsJournal`). Replaying the buds is not ported.
- **"used" is not stored.** An lprops holds `free`, `dirty` and the index flag; used is `leb_size - free - dirty` (lprops.c). `UbifsLprops.used(lebSize)` says so.
- **"The data node key: inum, block number, size".** `size` is not in the key. The key is `(inum, DATA, block)` (two `__le32`: the inode number, then block in the low 29 bits under the key type in the top 3); `size` is the data node's field, the block's length after decompression.
- **Directory entries are not "enough to find a file's inode".** A name goes through a DENT key hashed with `key_r5_hash` and settled by `ubifs_tnc_lookup_nm`; the inode is found **by inode number** (`UbifsKey.ino(inum)`). A hashed key passed to `lookup` is refused.
- **The sources.** `git sparse-checkout add fs/ubifs drivers/mtd/ubi` in the shared clone (`add`, not `set`: `set` would take `fs/f2fs`, `fs/jffs2`, `fs/nilfs2` from under those lanes). Read: `ubifs-media.h`, `key.h`, `sb.c`, `master.c`, `scan.c`, `io.c` (`ubifs_check_node`, `ubifs_read_node`), `tnc.c`/`tnc_misc.c`
  (`read_znode`, `ubifs_search_zbranch`, `ubifs_lookup_level0`, `ubifs_tnc_read_node`), `lpt.c` (geometry, bit packing, nnode/pnode, `ubifs_pnode_lookup`), `replay.c` (`replay_log_leb`, `validate_ref`), `file.c` (`read_block`), `compress.c`, `super.c` (`ubifs_iget`, `validate_inode`, `init_constants_*`);
  `ubi-media.h`, `io.c` (`validate_*_hdr`, `ubi_io_read_*_hdr`), `vtbl.c` (`vtbl_check`), `attach.c` for the version check. **Not read or not ported: `journal.c`** (the writer), `eba.c` and the rest of `attach.c` (the LEB-to-PEB map).

## Test for done

1. **A hand-built UBI header and volume table record parse; wrong magic / version / truncation refused: done.** `UbiMediaTest`: EC header (ec 7, vid_hdr_offset 64, data_offset 128, image_seq 0x1234), a dynamic and a static VID header, a volume table record (`rootfs`, 100 PEBs) and an empty one parse with every field read. Refused, each naming field and bounds:
   EC: bad magic (`0x56424923 instead of 0x55424923`), an erased PEB (`only 0xFF bytes: an empty PEB`), version 2, 63 bytes of 64, bad CRC, a vid_hdr_offset and a data_offset that are not the device's, ec 0x80000000. VID: bad magic, erased, 40 of 64 bytes, bad CRC and each of `validate_vid_hdr`'s checks
   (copy_flag, negative values, vol_id 200, compat on a user volume and an internal one, vol_type 3, data_pad, data_size, non-zero data_crc/size/used_ebs on a dynamic volume, zero used_ebs/data_size and a too high lnum on a static one). vtbl: 171 of 172 bytes, bad CRC, and `vtbl_check`'s errors 2 to 12 each by its C number.
2. **A superblock and master node decode the geometry; a bad magic is refused: done.** `UbifsSuperblockTest`, `UbifsMasterTest`: `leb_size 15360, 18 of 20 LEBs, log 3..4 lpt 5..6 orph 7..7 main 8..17`, fanout 8, `jhead_cnt` 3, format 5 with `UBIFS_FLG_DOUBLE_HASH`; master: cmt_no 1, index root 8:0 length 68, log LEB 3, LPT root 5:0, totals (free 151872, dirty 1000, used 728 = the main area).
   Refused: bad magic, bad CRC, a master node where the superblock should be, 4000 of 4096 bytes, a length of 4088; the format version (`w6/r1`, `2`), an unknown key format, an unknown flag, an authenticated volume; `validate_sb` errors 2, 4, 9, 10, 11, 13 to 17 and its LEB-count, journal-size and LEB-size mismatches;
   `validate_master`'s 23 numbered checks each once (13 on a big-LPT superblock); the two master LEBs differing, at different offsets, or with different node counts; a CS node where a master should be; a master `leb_cnt` above the superblock's. The LPT: `unpackBits`, `crc16` (the published CRC-16/MODBUS check value `0x4b37`), geometry (height 1, 2 and 3), nnode and pnode, and the walk from the master's root to `lprops` of LEBs 8, 9, 10, 11, 13, 16, 17 (free/dirty/used, the index flag, a never-written pnode), in a one-level and a two-level tree and in the big model's node numbers.
3. **An inode's data nodes are found by key in a hand-built index and their bytes read as slices: done.** `UbifsReadTest`: a root (level 1) over two leaves (level 0); `lookup` finds `(70, ino)`, `(70, data 0)`, `(70, data 2)`, `(71, ino)`, `(71, data 0)` at their LEB:offset and length and answers null for `(70, data 1)`, `(69, ino)`, `(72, ino)`. `blocks(70)` is 3 blocks of 4096, 4096, 1808 (size 10000):
   `inode 70: 3 blocks of [4096, 4096, 1808]`, block 0 `hello, ubifs` then zeros, block 1 (no node) zeros, block 2 `tail` then zeros; `blocks(71)` is `world`. "Slice": a data node's `data` is `node.bytes[48 until len]`, a view of the buffer read for that node; `bytes()` returns it, and `blocks` returns it as is when it fills the block and a view over it with a zero tail when it does not (the C zeroes the rest of a short block).
4. **The real-image tier is an `assumeTrue` skip with the reason: done.** `UbifsRealImageTest` (jvmTest): `no real UBIFS image exists on this host: ~/.hermes/profiles/src-trikeshed/cache/scratch/ubifs/test.ubifs is absent, and mkfs.ubifs (mtd-utils) is not installed to make one`. I looked: no `mkfs.ubifs`, no `*.ubifs` or `*.ubi` file under the home directory.
   **The body behind the skip has never run**: it reads the file into an `InMemoryVolume` as the LEBs of one volume end to end (an assumption about `mkfs.ubifs`'s output that I could not check: its source is not in this tree), takes the LEB size from the superblock's `leb_size`, opens it, looks up inode 1 and walks the journal.
5. **The gate is green with the counts printed: done** (above).

## What was built

- `UbifsDisk.kt`: `Lnum`, `Offs`, `Inum`, `Sqnum`; `u8`, `le16`, `le32`, `le32int` (a `__le32` the C keeps in an `int`), `le64`, `be16/32/64`; `crc32le(init, ...)` and `crc16`; `fls`, `ceilDiv`, `align8`; `Volume.readBytes`.
- `UbiMedia.kt`: the UBI constants, `UbiVolType`, `UbiCompat`, `UbiEcHdr`, `UbiVidHdr`, `UbiVtblRecord`, each with `refusal` / `parse`.
- `UbifsNode.kt`: `UbifsNodeType` (the C's names, with `lengths(lebSize, fanout)` = `c->ranges`), `UbifsNode` (`refusal` = `ubifs_check_node`, `cut`, `read` = `ubifs_read_node`), `scanLeb` = `ubifs_scan` returning `UbifsScan(nodes, endpt)`.
- `UbifsSuperblock.kt`: the geometry constants, `UbifsKeyHash`, `UbifsCompr`, `UbifsSuperblock` (`parse` = `ubifs_read_superblock` + `validate_sb`, the area boundaries derived as the C derives them).
- `UbifsMaster.kt`: `UbifsMaster` (`read` = `scan_for_master` + the resize rule of `ubifs_read_master`, `parse` = `validate_master`).
- `UbifsLpt.kt`: `UbifsLptGeometry` (`do_calc_lpt_geom`, `unpackPnode`, `unpackNnode`, `childNum`), `unpackBits`, `UbifsLprops`.
- `UbifsLog.kt`: `UbifsJhead`, `UbifsCs`, `UbifsRef`, `UbifsJournal`, `UbifsMaster.journal` (the log pass of `ubifs_replay_journal`).
- `UbifsIndex.kt`: `UbifsKeyType`, `UbifsKey` (a data class; `ino`, `data`, `read`, unsigned `keys_cmp`), `UbifsBranch`, `UbifsIdxNode` (`read_znode`'s checks, `search` = `ubifs_search_zbranch`).
- `UbifsRead.kt`: `UbifsIno`, `UbifsDataNode`, `UbifsImage` (`open`, `leb`, `window`, `journal`, `idxNode`, `lookup`, `node`, `inode`, `dataNode`, `blocks`, `lprops`).
- Tests: `UbifsFixture.kt` (the hex literals and the layout builders), `UbiMediaTest`, `UbifsNodeTest`, `UbifsSuperblockTest`, `UbifsMasterTest`, `UbifsLptTest`, `UbifsLogTest`, `UbifsIndexTest`, `UbifsReadTest`, and `UbifsRealImageTest` in jvmTest.
- **Where the fixtures come from.** Every literal was packed outside this port by a Python script in the session scratch (not in the repo): `struct` in the C's field order, the CRC by zlib's `crc32` with its two inversions undone, the LPT's by a bit-at-a-time CRC-16/MODBUS. One test checks all 14 UBIFS node literals against `ubifs_check_node`, so the port's
  `crc32le` is tested against zlib's. The refusal tests change a field and re-seal the checksum with the port's own `crc32le`/`crc16`; those variants test the checks, the literals test the checksums.

## Breakage sought

Each guard removed alone from a copy of the nine commonMain files (scratch dir, never the repo), compiled aside, the nine unchanged test classes run against it. A guard is each `require(cond)` (cond replaced by `true`) and each `if (cond)` that leads to `failed(`, `return "`, `throw` or `return null` (cond replaced by `false`).
Not mutated: arithmetic and field offsets (the decode tests hold those to bytes made outside the port), `when` branches, loop bounds.
- **First pass: 151 mutants, 127 killed, 24 survived.** (One killed mutant never terminated: with the padding-bytes guard of `scanLeb` off, a run of 0 padding bytes advances by 0 forever; my harness had no timeout and I killed the JVM after 22 minutes.) The 24:
  - **2 dead code, removed**: `Series<Byte>.field` (my first draft, never called) and `require(beyond <= Int.MAX_VALUE)` in `blocks` (unreachable: `UbifsIno.parse` caps the size at 2^41, so at most 2^29 blocks).
  - **2 tests too loose, tightened to exact messages**: `data_len 5000` and a data node's `size 5000` / `size 0` also matched the message of the next check down, so the mutant that removed the first check still passed. Added the negative `data_len` and `size -1` that only the removed guards stop.
  - **20 untested boundaries, tests added**: `Volume.readBytes` (outside the volume, a short read), `UbifsRef.parse` of a node that is not a reference node, a log LEB whose first node is not at offset 0, the big LPT model's stored pnode and nnode numbers (new generated fixtures `BIG_PNODE_1`, `BIG_NNODE`), an nnode at level 0, an unwritten branch with an offset,
    `UbifsMaster.parse` of a non-master node, `UbifsNode.read` out of its LEB, `scanLeb` of a short buffer and of a node magic with no room for its header, `UbifsIno.parse` of a non-inode node / another inode's key / a regular file with `data_len`, `leb`/`window`/`pieces` outside the volume, an index level that does not descend, `lsave_cnt` (error 11).
- **Second pass, over the final source: 149 mutants, 149 killed, 0 survived**, each run under a 60 s timeout (a run that did not finish counts as killed, as above). No survivor is called equivalent: the two that were were deleted.
- The sweep found no wrong behaviour in the package; it found two dead lines, two loose assertions and twenty guards nothing had pressed on. One of the new tests was first written with a setup the scan never reaches (it stops at the first empty space, so a node magic at the tail of a LEB is reached only through a padding node that carries the scan there); I caught that before running it.

## Defaults taken

- **The LEB size is the caller's** (`UbifsImage.open(volume, lebSize)`, UBI's `usable_leb_size`); the volume's LEB count is its bytes divided by it, rounded down. LEB n is the bytes at `n * lebSize`; the UBI attach that would find them in a raw flash dump is not ported.
- **`min_io_size` comes from the superblock itself** (the device's is not on a `Volume`), so the C's "min. I/O unit mismatch" is not made; it must be a power of two and at least 1.
- **Read-only rules**: a format version above 5 reads iff `ro_compat_version` is 0 (the C's read-only mount); an authenticated volume is refused (no key, as the C refuses); an encrypted one is parsed (`encrypted` is a flag) and `blocks` refuses its inodes.
- **The superblock's `leb_cnt` is taken as declared**; the in-memory auto-resize to the volume's size is not applied (nothing on flash changes). The master's growth rule is applied (`empty_lebs`, `total_free`, `total_dark` grow with the superblock's `leb_cnt`).
- **Stricter than the C in four named places, each from the skill's "never short-read"**: an index node too short for its `child_cnt` branches is refused (the C reads a larger buffer); `lookup` refuses an index node with no branches and one whose level is not under its parent's (the C asserts both); an inode node whose `data_len` runs past the node is refused;
  `lookup` refuses a hashed key.
- **`blocks` is eager**: one `Series` of every block of the file, because each block read suspends. A sparse file of the 2^41-byte limit is 2^29 block objects, which is not a `Series` to build; for such a file read one block with `dataNode(inum, block)`. I did not try it.
- **`UbifsImage.window`** reads one node and presents it as a `Series` indexed by LEB offset, so the node readers read the LEB they would have read whole; LEBs are read whole only for the superblock, the master area and the log.
- **A key is a `data class`** (`inum`, `word`, both unsigned in a `Long`); equality and ordering are the C's `keys_eq` / `keys_cmp`.

## Not covered

- **The UBI attach.** The PEB scan, the EC and VID headers of every PEB, the LEB-to-PEB map (`eba.c`), the choice between two PEBs of one LEB by `sqnum` and `copy_flag`, fastmap, the wear-leveling state. The VID header's `data_crc` is exposed, not checked against a static volume's LEB.
  The volume table as a table (its slots, the name-uniqueness check, the two copies in the layout volume) is not read: one record is.
- **Directory entries and extended attributes.** DENT and XENT nodes are not decoded, `key_r5_hash` and `key_test_hash` are not ported, nothing resolves a path or lists a directory, `ubifs_tnc_lookup_nm` and the `tnc_next` / `tnc_prev` walks over colliding hashes are not ported.
- **Compression and crypto.** A data node under LZO, zlib or zstd raises `TODO()` naming it (the C's registered compressors, `compress.c`); an unknown type is refused; an encrypted inode is refused; the HMAC and hash of an authenticated volume are not read, and an index branch is taken as 20 bytes (no hash).
- **Replay and recovery.** The buds the log names are not read: an image with a journal in use reads as its last commit. The orphan area, truncation nodes, the "bud already referred" check of `validate_ref`, `ubifs_recover_master_node`, `ubifs_recover_log_leb` and the rest of `recovery.c`: a master area or log that needs recovery is refused (the C's `-EUCLEAN`), not repaired.
- **The LPT beyond a lookup.** The category index (`ubifs_categorize_lprops`), `ltab` and `lsave` (their sizes are computed for the master's checks, their contents are not decoded), the LPT's own sufficiency check (`ubifs_calc_lpt_geom`'s "too few LPT LEBs"), `lpt_sz`, scanning the whole tree. The big model's node numbers are checked on single nodes
  (`BIG_PNODE_1`, `BIG_NNODE`), not through a whole big-model image; a tree of height 3 is checked for its geometry, a walk is made through heights 1 and 2.
- **`validate_sb`'s error 3** (a key format other than simple is refused earlier, with the C's own message) **and 12** (the areas sum to `leb_cnt`: true by construction here, `main_lebs` being the remainder).
- **`no_chk_data_crc`**: the data CRC of a data node is always checked.
- **Native and JS targets were not compiled** (no Gradle, and the native klib needs the repo's own nix build); only the JVM-API grep stands for them. The Gradle jvmTest run is open.
- **The real image**: never read, as above. Everything the tests establish is about hand-built bytes made from my reading of the C; where my reading and a real `mkfs.ubifs` image part is unknown until an image exists.

## git status --short

    M docs/evidence/2026-11-04/english-reviewed-taxonomy-v70/SHA256.json
    ?? REPORT-ubifs.md
    ?? src/commonMain/kotlin/borg/trikeshed/ubifs/
    ?? src/commonTest/kotlin/borg/trikeshed/ubifs/
    ?? src/jvmTest/kotlin/borg/trikeshed/ubifs/

The `SHA256.json` change was in the worktree before this lane started and is not mine; it is not staged or committed. After the commit the only line left is that one.
