# GraphFS · one file, several ways to name its contents

[GraphFS v2](https://gist.github.com/autonull/0941cdbb5c9d618a6ae7410e757f8bad#graphfs-revised-research--engineering-specification) continued from local TrikeShed master `77cf80afc` and the [CLIF/CGIF plan](plan.md). [GraphFS.kt](GraphFS.kt) is the executable experiment. The changes to commonMain below are proposed.

**A file owns bytes. A parser supplies names within them. An inverse index lets another object name the same places.** Make all three routes end at the same Confix occurrence. Then a graph traversal can return a slice of the file that justified the edge, and a write through that slice has a precise set of indexes to invalidate.

## Start with the failure of one interpretation per inode

I pegged the nine bytes `(p *x ?x)` twice, closing and reopening both `PackCasStore` and `HashTrie`. The two parsers agree on every span, tag and parent. They disagree on what the arguments denote.

| First writer | What `logicIndex` returns for **both** puts | Explicit reading CID, abbreviated |
| --- | --- | --- |
| CLIF | `(<p> <*x> <?x>)` | `62380c661d4a` |
| CGIF | `(exists (?0) (<p> ?0 ?0))` | `7b5ac007c15a` |

[BtrfsLogicPeg](../../src/commonMain/kotlin/borg/trikeshed/btrfs/BtrfsLogicPeg.kt) hashes the frame `LE32(length) ‖ source ‖ (open, close, parent, tag)*`. Both puts yield `ce89ec11e8a6…`. [BtrfsPegCache.put](../../src/commonMain/kotlin/borg/trikeshed/btrfs/BtrfsPegCache.kt) returns early on a pinned digest. The syntax lives in `kind` outside the hash. Whichever parser arrives first owns every subsequent open.

**First patch.** Factor the frame decoder into a single read returning `ConfixDoc = index j src`. Keep the legacy `logicIndex` entry point. Give each interpretation a small canonical CBOR reference with `version`, `syntax`, `source` and `geometry` (the frame CID). Verify the reference and frame, check the extracted source CID, then apply `LogicSyntax.facets(base, src, pool)`. Store a distinct frame when the geometries differ. Reject unknown versions. The experiment recovers both readings in either insertion order using the existing public decoder. It reads the frame twice to do so.

Keep the reference independent of compression, trie fold, disk address and dictionary assignment. A packing change may move the record without changing a name. A parser change that alters meaning needs a new version. Even a missing reference must leave the authorized raw byte read available.

## The directory is a projection

Use the existing [ConfixDoc and ConfixCell](../../src/commonMain/kotlin/borg/trikeshed/parse/confix/ConfixKit.kt). `UnixPath` on master handles path spelling. `Reiser4Vfs.resolve` walks actual directory entries. Select a reading explicitly at a file boundary, then consume typed components in that reading. A shell can render these as paths. No disk directory entry is needed for a token.

| Operation on one open revision | Implementation |
| --- | --- |
| Read the file or a selected child | `doc.src` or `doc.src[open..close]` with inclusive byte offsets |
| Enumerate | `doc.roots`, then `row.kids`. A JSON object contributes alternating key and value rows. |
| Resolve a name | `row.step(key, src)` within that parent. Preserve duplicate occurrences by ordinal even where named lookup selects the last one. |
| Walk a relationship backwards | Resolve a term to incidence ordinals. Each returns a reading, atom row and argument position, hence a child and its exact span. |

Keep the flat row beside the recursive view. `TreeCursor[64]` means root number 64. In the experiment its flat row is 320. `ConfixDoc.reify(tokenIdx)` currently indexes the roots, so passing it flat row 320 is wrong. `KeyToChild` is document-wide and cannot resolve a scoped path either.

The capability is an open revision plus the permitted facet keys and ranges. A CID identifies data. It grants no read authority. Resolve and intersect rights on each hop, including reverse lookups across documents. A userspace server can answer a bounded request with a Cursor over retained bytes. Keep volume access under the existing NIO supervisor, and release the backing range only after the last admitted reader finishes.

## The hyperedge is already there

[LogicReading](../../src/commonMain/kotlin/borg/trikeshed/parse/confix/LogicSyntax.kt) supplies `Atoms`. Retain the atom even at arity zero. Its argument positions supply incidence. Add `Incidence : ConfixIndexK<Cursor>` to [the keys](../../src/commonMain/kotlin/borg/trikeshed/parse/confix/ConfixIndexK.kt) and dispatch in `LogicSyntax.facets` so scan and reopen share it.

For ground applications, [the working projection](GraphFS.kt#L27) keeps one prefix sum of arities. For occurrence `i`, find the last `k` with `start[k] ≤ i`. The columns follow directly.

```text
atom = Atoms[k]                       pos  = i − start[k]
term = DirectChildren(atom)[pos + 1]   code = Symbols[term]
```

The predicate is child zero. Store role metadata by predicate and position when the source supplies it. `(reading, atom, pos)` distinguishes two uses of the same term. `StructuralHash` identifies a normalized sentence. One sentence can contain many atoms, and many occurrences can share one hash.

**Extend the logic walk before accepting arbitrary logic.** In `(forall (x y) (p x y x))`, today's `Binders` returns row 0 for all three uses. Retain the declaration row or the quantifier and variable slot from the environment. The three uses must resolve as `x, y, x`. Keep the enclosing context and span on each atom. `(not (p a b))` contributes searchable syntax and zero positive RDF facts. A CGIF typed concept takes its subject from `node`, including its anonymous case. An equality or a quoted proposition needs its own interpretation.

## One edit, four routes back to the source

The input is 128 copies of `(transfer alice bob alice)` followed by LF. One 3,456-byte Reiser4 file, 640 flat rows, 128 atom occurrences, 384 arguments, one distinct sentence hash. Change byte 1741 from `c` to `n`.

```text
root 64 → atom 320 → argument 0 → term 322 → bytes 1738..1742 → alice → aline
                   → argument 2 → term 324 → bytes 1748..1752 → alice
```

Only incidence 192 moves from Alice to Aline. Incidence 194 stays. This is why an edge set keyed by `(transfer, alice)` cannot support the edit.

The proposed write takes the file ID, expected reading CID, atom, position and replacement. Resolve against that exact revision. A stale caller must reselect. Replace the source span, recompute the enclosing sentence and subtract its old postings before adding the new ones. For this edit the geometry stays identical. A length change moves later spans. A binder edit can change the meaning of an entire scope. Reindex the document until the parser can certify a smaller boundary. Never carry a row number across arbitrary revisions.

| Route exercised | How it answers “where does Alice participate?” |
| --- | --- |
| PostgreSQL surface | `CursorTable("incidence")` in `Catalog`, then `PgSession.run` on `SELECT atom, pos FROM incidence WHERE code = … ORDER BY atom, pos`. Bind the code in the current pool. |
| RDF | `QuadStore` holds `atom → arg → slot` and `slot → term → name`. SPARQL joins on the slot through `QueryK.Graph`. Scope slot IRIs to the reading in a shared store. Direct binary triples can coexist as a set projection. |
| Graph4J | A directed graph with disjoint atom, slot and term ranges. Take predecessors twice, retaining the intermediate slot. Graph4J stays at the JVM boundary. |
| ISAM and peg | Write [geometry](../../src/commonMain/kotlin/borg/trikeshed/couch/isam/ConfixIsamIsomorphism.kt) to `IsamDataFile`, close, open and restore against the same bytes. Independently reopen the uncompressed peg. Both paths rebind logic without scanning. |

All three query paths returned the exact ordered positions after sorting by occurrence. Each gave **256 before and 255 after**, on the scan, the ISAM restore and the reopened peg. Alice's code was 1, 2 and 3 respectively. The edit produced two distinct sentence hashes. Each version used a fresh store. This measures reconstruction, leaving incremental maintenance as the next comparison.

### Two physical orders, one inverse

Keep [`HashTrie` and `LaneTrie`](../../src/commonMain/kotlin/borg/trikeshed/cas/CursorTrie.kt) in their existing roles. A hash fold locates a packed batch. Numeric proximity in the minmax heap says nothing about which arguments share a relationship. For that locality, use a lane per reading and relation, with rows in atom order. The inverse stores ordinals back into that lane. A second file citing the same reading can share those rows while retaining its own provenance and authority.

`Syntax.buildTree` already counts parents, prefix-sums and fills child rows. Transpose the incidence column the same way. The far end must be the **occurrence ordinal**. An atom ID alone loses the position.

```mlir
%index, %ends = trikeshed.adjacency %code, %ordinal over %terms : !s32, !s32 -> !sp, !s32
```

I separately ran the adjacency portion of [mlnix's closure fixture](https://github.com/jnorthrup/mlir-nix/blob/2c4846de7f69f2d42c6faecaf4468871c82ad322/test/mlir/closure.mlir) through `--trikeshed-lower-cursors` and `mlir-runner` with four buckets, `[1,2,1]` repeated 128 times and ends `0..383`. Changing `code[192]` to 3 changed counts from `[0,256,128,0]` to `[0,255,128,1]`. All 384 ends matched in order in both runs. The Kotlin experiment and MLIR run share the layout, with no runtime bridge assumed.

## Reiser4 makes the packing decision measurable

`realVolume()` reconstructs the retained blocks of a 4 KiB large-key mkfs image in memory. The experiment inserts regular-file stat-data and raw `FORMATTING_ID` tails under locality 42, object 100. Each append transaction updates size. It reopens and checks the whole prefix through `MountedReiser4.read`. Counts below cover `Volume.write` and `sync` for the initial 3,456 bytes. They exclude fixture creation, CAS, ISAM and device effects.

| Lines per commit | Maximum lines per tail | Tail items | Bytes submitted | Syncs |
| ---: | ---: | ---: | ---: | ---: |
| 1 | 1 | 128 | 4,816,896 | 640 |
| 16 | 1 | 128 | 344,064 | 40 |
| 16 | 16 | 8 | 286,720 | 40 |
| 128 | 1 | 128 | 65,536 | 5 |
| 128 | 16 | 8 | 57,344 | 5 |
| 128 | 21 | 7 | 57,344 | 5 |
| 128 | 22 | 6 | 32,768 | 5 |
| 128 | 128 | 1 | 32,768 | 5 |

**The seventh header costs a split.** Leaf 24 starts with 3,796 bytes free. The new stat-data consumes 44 + 38. After payload, 258 bytes remain. Six 38-byte headers fit. Seven exceed the leaf by eight bytes, dirtying the allocator, parent and new leaf. At fixed durability the six-tail and one-tail layouts cost the same. Batching changes acknowledgement granularity and must be reported separately.

The one-byte replacement submitted **32,768 bytes in every layout**. For `N` original blocks including the superblock and `W` wander records, this commit writes `2N + W + 3` blocks. One dirty leaf gives two originals, one record, one head, one header and one footer. Packing cannot amortize the five barriers of an individually acknowledged edit.

### What to defer and what must stay atomic

1. **Stage by key range.** `Reiser4Transaction.capture` already keeps the last image per block. `insertAt` still splits immediately and `remove` attempts `shiftEverythingLeft` immediately. Introduce an ordered overlay of replacements and tombstones **before** those calls. A writer consults the overlay first. Readers retain the old immutable source and indexes. A generation number alone cannot protect an in-place block from write-back.
2. **Pack once at flush.** Merge each affected range with its sorted edits. Account for headers before choosing boundaries. Try adjacent free space before allocating. Use `withItems` to form the final nodes, repair parent delimiters and capture the bitmap, root and file length together. Repeatedly insert and delete the seventh tail within one transaction. Compare immediate edits and deferred packing at identical commit boundaries. Count splits, blocks captured, blocks submitted and p95 lookup latency. A cancelled edit should leave no allocated sibling.
3. **Publish one revision.** Keep a stable logical file ID and compare the expected old reading before replacement. Prepare immutable source, geometry and reverse postings, verify full digests and sync them first. Publish the new reading and index references in one Reiser4 transaction. A stale index must fall back to the incidence scan. Treat `HashTrie` folds, `MinMaxHeap` residency and `LaneTrie` pages as rebuildable. `BtrfsPegCache.commit` commits the trie before CAS sync and `PgSession` tracks transaction status only. Neither supplies this cross-store commit.
4. **Recover at the actual boundary.** The experiment stopped after each of `writeRecords → writeHeader → writeBack → writeSuper → writeFooter` and reopened twice with replay. Records alone left the file absent. From the header onward the entire file returned. Repeat on the proposed revision with a stale reader and missing or corrupt packed data. Require the complete old or new answer and reject a committed reference whose bytes fail verification. The file experiment covers stage boundaries only.

For small pegs, put the digest algorithm, logical length, full digest and payload or extent reference in the same versioned record. Check the logical bytes before returning them. `CRYPTO_STAT` contains a key ID. Node41 CRC32C protects a node. Neither verifies a particular semantic object across repacking. Keep the record in an ordinary application-owned tail until an interoperable stat-data extension exists.

**Next decision.** Keep the scan as the oracle. For read-heavy ranges materialize the inverse as `(first, count)` plus occurrence ordinals. For write-heavy ranges merge sorted additions and removals over that base. Compare on the same mutation stream, including rebuild cost and bytes per changed argument. The measured split threshold gives a reason to pack. The isolated edit gives a reason to defer. Neither establishes a speedup over a mounted Btrfs filesystem.

## Reproduce the Kotlin experiment

From the repository root with the staged JVM classes and libraries, Kotlin 2.4 and JDK 25. Extract the two source directories from local master because the SSH checkout predates Reiser4. Graph4J is confined to the temporary classpath.

```bash
d=$(mktemp -d)
r=kotlin/borg/trikeshed/reiser4
git archive 77cf80afc "src/commonMain/$r" "src/commonTest/$r" | tar -x -C "$d"
curl -fsSL https://repo.maven.apache.org/maven2/org/graph4j/graph4j/1.0.8/graph4j-1.0.8.jar -o "$d/graph4j.jar"
echo "0d2a6d37c0174860ff1f4d3d00b2ba64b668c7fa666b32a9efdffdcacdaedcbc  $d/graph4j.jar" | shasum -a 256 -c -
cp="build/classes/kotlin/jvm/main:$d/graph4j.jar:$(echo build/staging/lib/kotlinx-coroutines-core-jvm-*.jar)"
kotlinc -jvm-target 25 -cp "$cp" -d "$d/classes" "$d/src/commonMain/$r"/*.kt \
  "$d/src/commonTest/$r"/Reiser4{,Item}Fixture.kt docs/cgifclif/GraphFS.kt
java --enable-native-access=ALL-UNNAMED -cp "$d/classes:$cp:build/staging/lib/*" GraphFSKt "$d"
```
