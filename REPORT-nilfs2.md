# REPORT-nilfs2 — NILFS2 into commonMain

Worktree `~/work/TrikeShed-goals/nilfs2-lane`, branch `goal/nilfs2-20261216`. Package `borg.trikeshed.nilfs2`
(6 commonMain files, 872 lines; 5 commonTest classes, 1 jvmTest class).

Merge of `goal/host-api-20261215`: `git merge` answered "Already up to date". That branch's tip is `b358699df`, this
lane's own base, so there was nothing to merge.

Source: `torvalds/linux` at `d74658b96e25` (sparse, blobless: `fs/nilfs2` and `include/uapi/linux`, the second because
the on-disk structs are in `include/uapi/linux/nilfs2_ondisk.h`, not in `fs/nilfs2`). Read: `the_nilfs.c`, `super.c`,
`segment.c`, `segbuf.c`, `bmap.c`, `cpfile.c`, and what they call: `btree.c`, `direct.c`, `alloc.c`, `dat.c`,
`ifile.c`, `mdt.c`, `recovery.c`.

## Gate (from `host-api-harness`, `env.sh` sourced, `KJ_MAIN` = the harness `main.jar`, fresh `KJ_OUT`)

    kj_compile "$KJ_OUT/nilfs2" ""            <6 commonMain files>        0 error: lines, 47 classes
    kj_compile "$KJ_OUT/nilfs2test" "$KJ_OUT/nilfs2" <5 commonTest + 1 jvmTest files>   0 error: lines, 96 classes
    java ... Run <6 test classes>                                          exit 0

    70 tests found, 69 successful, 0 failed, 0 skipped, 1 aborted

The 1 aborted is `Nilfs2RealImageTest`: JUnit counts a failed `assumeTrue` as aborted. Per class:
Bmap 12, Image 16, Mdt 11, Segment 16, Superblock 14, RealImage 1. This is the `direct` harness, not a Gradle run.

## Brief items

| # | item | status |
|---|------|--------|
| 1 | Superblock: primary at byte 1024, secondary at `((dev>>12)-1)<<12`, magic, block size, segment size and count, refusals | done. `NilfsSuperBlock.parse`, `nilfsSecondaryOffset`, `nilfsChooseSuperBlock`. Refuses wrong magic, bad block size (`s_log_block_size` > 6), truncated record, bad checksum, `s_bytes` out of range, revision < 2, inode size, `s_first_ino`, segment size, reserved percentage, incompatible features |
| 1 | "checkpoint and bmap inode numbers" | **premise wrong against the C**: the superblock holds no inode numbers. They are constants (`NILFS_DAT_INO` 3, `NILFS_CPFILE_INO` 4, `NILFS_SUFILE_INO` 5, `NILFS_IFILE_INO` 6, `NILFS_ROOT_INO` 2); the DAT, checkpoint and segment-usage inodes sit in the super root, the ifile's inode in a checkpoint. Exposed as constants and as `NilfsSuperRoot.dat/cpfile/sufile`, `NilfsCheckpoint.ifileInode`. The superblock does hold `s_dat_entry_size`, `s_checkpoint_size`, `s_segment_usage_size`, `s_inode_size`, `s_first_ino` |
| 2 | Segment summary at a segment's start | done. `NilfsSegmentSummary`, read through `Volume.readLog` |
| 2 | Block map of one segment | done. `Volume.segmentLogs(sb, segnum, seq)` walks the logs of a segment; each `NilfsLog.blocks` is the finfo/binfo walk: disk block, inode, checkpoint, and `NilfsBinfo` (`FileData`, `FileNode`, `DatData`, `DatNode`). The super root is `NilfsLog.superRoot` |
| 3 | bmap B-tree | done. `NilfsBmap` (direct map and B-tree), `NilfsBtreeNode`: lookup as `nilfs_btree_do_lookup`, and `entries()` for every (key, pointer) |
| 3 | Checkpoint file | done. `NilfsCpfile` (block and offset of a checkpoint), `NilfsCheckpoint` |
| 3 | Find a file's inode | done. `NilfsPalloc` (the ifile and the DAT are persistent-object-allocator files), `NilfsImage.inode(ino, cno)` |
| 4 | Read path over `Volume`: inode number → data blocks as slices | done. `NilfsImage.open(volume)`, `fileBlocks(ino, cno)` → `Series<NilfsFileBlock>` (block offset, disk block, bytes as a slice of the volume read). The chain is the kernel's: superblock → last log → super root → DAT, checkpoint file → checkpoint → ifile → inode → bmap → DAT translate → block |

## Tests for done

1. A hand-built superblock parses; wrong magic, bad block size (7, and 0xffffffff), truncation (1023, 279, 0 bytes) refused: `Nilfs2SuperblockTest`. **done**
2. A segment summary and a log's block map decode: `Nilfs2SegmentTest` (header fields, 14 payload blocks across 5 files including a DAT data block, a DAT node binfo, records that straddle a summary block). A B-tree leaf decodes its entries: `Nilfs2BmapTest`. **done**
3. An inode's block list from a hand-built bmap tree through a Volume: `Nilfs2ImageTest` (`aDirectFilesBlocksAreReadAsSlices` and `aTreeFilesBlocksAreReadThroughItsBmapAndTheDat`: ino 12, a direct map, 3 blocks; ino 13, a level-2 B-tree, 7 blocks). The image is a 128 KiB `InMemoryVolume` whose block size (4096) differs from the filesystem's (1024), so reads are unaligned slices. **done**
4. Real-image tier: `Nilfs2RealImageTest` is an `assumeTrue` skip: "no real nilfs2 image ... this host has no mkfs.nilfs2 to make one". It compiles, runs and aborts through the assumption; **its body past the skip has never run**. **done as a skip**
5. Gate green with counts: above. **done**

The fixture (`Nilfs2Fixture.kt`) is written by hand from the structs of `nilfs2_ondisk.h` with every offset a literal number,
so a wrong constant in the parser cannot hide in it. Its log is cross-checked against the read path:
`theLogsBlockMapAgreesWithTheDatAndTheBmaps` finds every data block the summary lists at the disk block the DAT and the
bmaps give.

## Mutation check

92 guards and arithmetic points switched off one at a time in a scratch copy, the tests run against each mutant.
First pass: 76 killed, 11 survived, 1 not applicable (the pattern occurs twice), 4 do not compile (a `require(x != null)`
the smart cast depends on; the type system holds that guard).
The 11 survivors: 3 are equivalent mutants (`sb-sr-bytes`: 16 + 3·inode_size can never equal block size + 1;
`node-ncmax`: the 8-byte pad never changes the floor for power-of-two block sizes; `log-big`: `ss_nblocks` >
`s_blocks_per_segment` is always also past the segment's last block), 8 were missing boundary tests, added:
a record that ends exactly on a summary block's last byte, `ss_sumbytes` one short, more summary blocks than log blocks,
a one-block log on a segment's last block, a key below an internal node's first key, a full 63-child leaf,
an allocator entry size that does not divide a group, the DAT's `mapped` pointer being physical, a block outside the device.
The inapplicable one was split into its root and loop forms. Second pass: those 8, the 2 pointer-guard forms, and 2 mutants of
the device-size check I added in the same sitting: all 12 killed.
Total: 88 killed, 3 equivalent, 4 not compilable. The mutation harness lives in the session scratchpad, not the repo.

## Defaults taken

1. The CRC is enforced where the C enforces it: `crc32_le` for the superblock (`nilfs_valid_sb`), the super root
   (`nilfs_read_super_root_block`) and the log's `ss_datasum` (`nilfs_validate_log`). The brief did not list it; a parser that takes a
   record the C rejects is not the C's. Verified against the standard vector (`~crc32_le(~0, "123456789") = 0xcbf43926`).
2. `ss_sumsum` is not verified: the kernel writes it (`segbuf.c`) and nothing reads it.
3. Superblock choice: any copy that fails any check counts as invalid and the other stands. The C picks between copies on
   magic and checksum alone and refuses the mount if the pick then fails the layout checks. Mine mounts from the other copy
   in that case.
4. The checkpoint read is `s_last_cno` by default (`inode(ino, cno = sb.lastCno)`); `checkpoint(cno)` refuses 0, an invalid
   checkpoint and anything past `s_last_cno`.
5. The log walk takes the segment's sequence number from the caller (`readLog(sb, start, seq)`), as `nilfs_search_super_root`
   carries it. `open` takes `s_last_pseg` and `s_last_seq` from the superblock.
6. A hole in a file is an absent block offset in `fileBlocks`, not a zero block.
7. Only inodes that the ifile holds are readable: `ino >= s_first_ino` or the root (`NILFS_VALID_INODE`'s reachable half).
8. `u8`, `u16le`, `field` are nilfs2's own (a few lines each), not imported from `borg.trikeshed.reiser4`, so the two format packages
   do not depend on each other. `u32le` and `u64le` are `borg.trikeshed.media`'s.
9. Constructors are public (PRELOAD); the refusals live in `parse`/`of` factories, which are the entry points the tests use.
10. `s_` has no empty form in Kotlin syntax (`s_[]` does not parse); the empty value is `emptySeriesOf()`.

## Not covered

- **No real image.** Nothing here was read from a filesystem `mkfs.nilfs2` made; every byte above is hand-built from the C.
  The real-image test body is unexecuted.
- Roll-forward recovery of logs newer than `s_last_pseg` (`nilfs_do_roll_forward`), data-sync logs (`NILFS_SS_SYNDT`) beyond
  decoding their summary, the cleaner (`NILFS_SS_GC`) beyond the flag.
- The segment-usage file: its inode is exposed, its entry size is bounded, nothing reads it. The checkpoint file's header
  (`ch_ncheckpoints`, snapshot list), snapshots, and the DAT entry's `de_start`/`de_end` lifetimes.
- Directory entries (`struct nilfs_dir_entry`): the read path stops at an inode's data blocks; there is no name lookup.
- Extended attributes, device-code inodes, anything on the write side.
- `s_dev_size` is decoded but not compared with the device; the kernel does not compare it either (it asks the block device).
- Kotlin/Native and Kotlin/JS compiles: the native compiler needs every dependency's klib for the target, and this repo has built
  only the JVM jar. Blocked on the repo's own nix build (`mlnix build utils/mlnix/kmp -A macos.klib`). The cheap half was run:
  a grep of the six commonMain files for `java\.`, `Math\.`, `StringBuilder`, `System\.`, `putIfAbsent`, `computeIfAbsent`,
  `private`, `listOf`, `arrayOf`, `setOf`, `mapOf`, `emptyList` finds nothing.
- Not run under Gradle (`jvmTest` through `./gradlew`): this is the `direct` harness.

## `git status --short` (before the commit)

     M docs/evidence/2026-11-04/english-reviewed-taxonomy-v70/SHA256.json   (not mine; left alone)
    ?? REPORT-nilfs2.md
    ?? src/commonMain/kotlin/borg/trikeshed/nilfs2/
    ?? src/commonTest/kotlin/borg/trikeshed/nilfs2/
    ?? src/jvmTest/kotlin/borg/trikeshed/nilfs2/
