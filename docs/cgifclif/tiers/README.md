# Seven tiers, drafted from recall

`seven-tiers.clif` holds 376 doctrine atoms for the seven authority tiers of the
seed manifest, written from memory of the seed works, not from scanned text.
Each atom cites its passage by reference, carries a NARS truth value below the
manifest's scan priors, and marks doubtful items with an `unsure` note.

| Tier | Name | Atoms |
|---|---|---|
| 7 | Eternal and divine law | 57 |
| 6 | Natural law and synderesis | 61 |
| 5 | Canon law, conscience, jus gentium, law merchant | 77 |
| 4 | Fundamental organic compacts and prerogative | 45 |
| 3 | Reified equity, Chancery in personam | 41 |
| 2 | Ministerial and ex officio duties | 51 |
| 1 | Positive municipal law | 44 |

Tier order comes from `../seed-manifest/manifest.json`: 7 is highest,
`(TierAbove 7 6) ... (TierAbove 2 1)`.

## Spec changes that go with this file

The CLIF scan spec (Claude Doc, revisions 755 to 757) was changed to match:

- The tier table and override rule now run 7 (highest) to 1, as in the manifest.
  Tier 7 is strict; tiers 6 to 1 are defeasible; tier 2 acts only within the
  power a higher tier gives the office.
- Persuasive and secondary authority has no tier of its own. A treatise,
  dictum or argument keeps its source's tier and acts only as a defeater until
  a primary or reported source in the same doctrine family states the same
  thing:
  `(forall (d w) (if (and (fromWork d w) (hasRole w router) (not (confirmedByPrimary d))) (defeater d)))`.
  So the tiers stay at seven.

## Review pass, 2026-12-07

- Fixed a malformed axiom: `confirmedByPrimary` had three arguments to `iff`.
  It now reads: confirmed if the atom cites a reported case, or shares a family
  with an atom that does or with one from a primary or reporter work.
- `check.py` now also checks connective arity (`if`, `iff`, `not`, `that`,
  quantifiers) across the whole generated module.
- Tier 2: the five mandamus atoms added on 2026-12-06 (Decatur v Paulding,
  Kentucky v Dennison, Mississippi v Johnson, and two from High) were never put
  in the mandamus family; now they are. A new family ties King's Bench
  superintendence (4 Inst.) to Bagg's Case, prohibition, procedendo and quo
  warranto. Tier 2 atoms acting only as defeaters fell from 21 to 11; what is
  left is Chancery practice (Mitford, Daniell, Madox, Gibson), which no
  primary seed covers.
- The parens patriae family had no primary source; it now has Prerogativa Regis
  (tier 1) and Eyre v Countess of Shaftsbury (tier 3).
- Tennessee: added the 1796 continuity clause (art. X §2) and Vanzant v Waddel
  (the first atom from the Tennessee early reporters, joined to the law of the
  land family), and a family for continuity of received law.
- Locators checked against online copies: Pomeroy § 397 (clean hands),
  Tenn. Const. 1796 art. XI §§ 8 and 17, art. X §2, and Vanzant v Waddel at 270.
  Pomeroy's "regards as done" maxim moved to § 365, where a reported case cites it.

## History pass, 2026-12-08

Done at the user's direction: law rides on its history, so the newest statement
must not stand alone or quietly displace the older one.

- Recency rule narrowed. `later` now decides a same-tier conflict only between
  two entries of the same work (lex posterior), via `sameAuthority`. Across
  works an older authority stands beside a newer one at the same tier, and the
  conflict is left for a human. The spec's axioms block was changed to match.
- New seed 44 (tier 2, supplementary, partial): primary Chancery and Exchequer
  practice. Components: the Tennessee Code of 1858 chancery sections
  (§§ 4085-87, 4279-4311, 4344-83, 4414-24, 4478-89, same HathiTrust volume as
  the code seed), the Registrum Brevium (1687 ed.), the Chancery General Orders
  (1841 and 1860 collections) and the Dialogus de Scaccario (1902 ed.).
  No item ids or files are pinned yet, and it is not in the aria2 list or the
  zst metadata.
- Tier 2 gained 15 atoms. Ten come from the 1858 Code, each with the act it
  derives from (N.C. 1787 ch. 22; Tenn. 1801 ch. 6; 1835-36 ch. 4) and its
  current T.C.A. section; the derivations are in
  `/mnt/project-files/cgifclif/tiers/sources/`. Tier 2 atoms acting only as
  defeaters fell from 11 to 4.
- The other 21 new atoms trace newer statements back: Westminster II c.24 (in consimili
  casu), Bracton, Habeas Corpus Act 1679, Coke on Littleton,
  Fletcher v Ashburner (1779), the 1796 Tennessee Constitution's courts, jury
  and ex post facto clauses, Digest, Institutes, Code and Sext rules, Bartolus,
  Grotius, Hooker and Pufendorf.
- 29 new doctrine families tie each modern atom to its older roots. Atoms
  dated 1700 or later with no family member at least 50 years older fell from
  50 to 9.

### Part 2: the missing sources added

At the user's request the sources listed as missing were looked for and added.

- Bacon's Chancery ordinances (1618) join seed 44. The 1642 printing was read
  online, so eight new tier 2 atoms cite checked ordinance numbers: demurrer
  and plea (Ord. 58), hearing on bill and answer (64), contempt process (9, 77),
  sequestration (27, 29-30), the contemnor not heard (78), suits after judgment
  (33-34), bills of review (1) and references to two Masters (45-51). Beames'
  1815 collection is listed as an alternate.
- Seed 45 holds Coke's Reports (1826 Thomas and Fraser edition). Calvin's Case
  (checked at 7 Co. Rep. 4b, 14b and 18a) roots the 1796 continuity clause and
  natural law as part of English law; Bonham's Case roots fundamental law.
- Scott's Revisal (1821), Haywood and Cobbs (1831) and Caruthers and Nicholson
  (1836) are now sources of the Tennessee statute seed. The North Carolina
  reception act (1778 ch. 5, from 1715 ch. 5) is traced through the history
  note of N.C. Gen. Stat. § 4-1.
- Seed 46 holds Francis' Maxims of Equity (1791 and 1823 printings; the 1728
  first edition was not found online). Its maxims join the clean hands,
  equality and substance families.
- Pro confesso now reaches back to Gilbert's Forum Romanum and Johnson v
  Desmineere (1683), both taken from a Maryland report's citations.
- Four new families: demurrer and plea, pleading admits facts, contempt
  disables, and the form of an English bill.
- Recent-only atoms fell from 9 to 2, both typing atoms. Tier 2 atoms acting
  only as defeaters fell from 4 to 1 (4 Inst. 84).

### History still missing

- Clarendon's Orders (1661) and Beames' full text: not seen in full view.
- The repealed Tenn. 1801 ch. 6 sections on demurrer, plea and answer.
- No HathiTrust item ids are pinned for seeds 44-46, and none of them is in the
  aria2 list or the zst metadata yet.
- Remaining Story and Pomeroy section numbers.

## Printed-scan pass 1, 2026-12-10

`printed-scan-20261210.clif` (checked by `check.py`, prints 0 and []) states each doctrine
twice at once, with NARS truth values, as the user directed: the printed atom (quote
copied from the PDF's text layer, `printedTruth` at the router defaults 0.75/0.5,
`provenance printed`) beside the model supposition it tests (`memoryTruth`, recall band
capped at 0.5), then the relation (`concords`, `contradicts`, `occludes`, `omission`,
`falsifiedBy`). A falsified atom loses `eternal` (tier 7 by construction) and is flagged
`needsResettlement`, never silently kept.

- Source read: Snell's Equity, "The Maxims of Equity", paras 5-001 to 5-010 (text layer).
- 5 doctrines x 2 atoms: maxims are not rules (5-001), wrong-without-remedy is not
  self-executing (5-002), equity is not slavishly subordinate to law (5-005), the
  do-equity maxim does not justify partial relief (5-009, TSB Bank v Camfield), clean
  hands needs immediate and necessary relation (5-010, Loughran v Loughran).
- Not yet scanned: Pomeroy's Equity Jurisprudence and Story's Equity Pleadings have no
  usable text layer in the local PDFs (33 lines extracted each); Gibson's Suits in
  Chancery is image-only and needs OCR. The Bible (tier 7) has a text layer and is next.

## Printed-scan pass 2, 2026-12-10 (tier 7, the KJV)

`printed-scan-20261210-kjv.clif` (checked by `check.py`, prints 0 and []): the same
simultaneous method over the highest tier. 12 printed atoms for the Mosaic-law verses
(Ex. 20:13-17, 21:23-25, 21:28-29, 22:1, 22:5-6, 22:7-15; Lev. 19:13, 19:15, 19:35,
25:10, 23; Deut. 16:20, 17:18-20, 19:14, 24:15, 25:13), each with `printedTruth`
0.85/0.6 (primary defaults), paired with the model supposition it tests (`mirrors`
names the recalled atom in `seven-tiers.clif` whose own `memoryTruth` is reused) and
`concords` where the printed text states what the supposition says. All 12 concord;
none was falsified, so none lost `eternal` and none needs resettlement yet.

- Source: the KJV PDF's text layer. The extraction is two-column, so a quote was
  joined across the columns and its verse markers removed; the verse citation is the
  locator.
- `kjv-holy-bible` is a new work key: the printed edition is the KJV, not seed 4's
  Talmud edition, though the Pentateuch is that seed's Mosaic-law component.

## Printed-scan pass 3, 2026-12-10 (tier 7, Augustine)

`printed-scan-20261210-augustine.clif` (checked by `check.py`): De Civitate Dei (Dods
translation, fetched from the seed manifest) anchors 5 of the 8 Augustinian atoms with
primary truth (0.85/0.6) and a concord each: IV.4 kingdoms-robberies, XIX.13
peace-tranquillity-of-order, XIX.15 no-natural-dominion, XIX.21 no-justice-no-commonwealth,
XIX.24 people-by-common-love. The three that cite De Libero Arbitrio are recorded
`occluded` (work not held), not guessed.

## Corpus fetch and OCR in flight, 2026-12-10

- The 188 pinned seed scans (`seed-manifest/manifest.aria2`) are being fetched with aria2c
  into `~/.hermes/cache/scratch/legal-seeds/` (background job).
- The four local law books with no text layer (Story Equity Pleadings, Pomeroy Equity
  Jurisprudence, Gibson Suits in Chancery, Bouvier) are being OCR'd with tika/tesseract
  into `~/.hermes/cache/scratch/printed-scan/ocr/` (background job).
- Story: the local PDF is the *Equity Pleadings*, not the *Equity Jurisprudence* the atoms
  cite, so its OCR cannot anchor the story atoms (different work); they stay occluded
  until the right edition is held. Pomeroy and Gibson do match their work keys.

## Printed-scan pass 4, 2026-12-10 (tier 6, Finch)

`printed-scan-20261210-finch.clif`: Finch, Law or a Discourse thereof (1627), Bk I c.6
(Of Lawes Positive): "Lawes positive, which are directly contrarie to the former, loose
their force, and are no lawes at all" and laws "repugnant to the law of reason, are aswell
void, as those that crosse the law of nature". Router truth 0.75/0.5; the mirrored
supposition keeps its 0.7/0.2; concords. Quotes keep the blackletter OCR letters.

## Readable seed scans, 2026-12-10

`~/.hermes/cache/scratch/printed-scan/seeds/index.tsv` records, per fetched seed PDF, its
extracted word count, so a pass knows which works are readable and which need OCR. As of
pass 4: Coke's Second Part 464k words, Malynes 1636/1622 287k/233k, City of God 257k/242k,
Fitzherbert Natura Brevium 216k, Fortescue 203k/162k, a Treatise of Equity 168k/142k,
Finch 119k, the Talmud volumes 90-111k, Mitford 75k, Stanford 56k; St. German and one
Malynes are image-only (0 words).

## Printed-scan passes 5-6, 2026-12-10 (tiers 5 and 3)

- `printed-scan-20261210-malynes.clif` (tier 5, Lex Mercatoria 1636): the customary and
  all-nations passage and the summary-determination passage are anchored as
  `partialConcord` (the exclusion of princely sovereignty, and the contrast with common-law
  technicalities, were not found in the OCR); bills-of-exchange is `occluded` because no
  passage stating that bills bind by merchant custom was located. Quotes keep the
  blackletter OCR letters.
- `printed-scan-20261210-pomeroy.clif` (tier 3, Equity Jurisprudence 1905 OCR): 10 of 10
  atoms anchored. Nine maxims (§§ 364-365, 378, 385, 397, 405, 413, 418, 423, 425) with the
  section headings and the OCR text; first-in-time is `partialConcord` (the passage defines
  the "equities", not the formula). The constructive-trust definition is at § 156, not the
  supposition's approximate §§ 1044-1058: `locatorDiffers` records it. No falsification.

The OCR job finished all four books: Story 491k words, Pomeroy 422k, Gibson 863k,
Bouvier 1.28M (the intermediate sizes seen while the job ran were partial files).

## Printed-scan pass 7, 2026-12-10 (tier 2, Gibson)

`printed-scan-20261210-gibson.clif`: Suits in Chancery § 1153 (p.918) - the Clerk is
clerical, the Master is "a judicial officer [...] clothed with many of the powers of the
Chancellor himself". The supposition calls the whole office ministerial: `partialConcord`
with that part named.

## Printed-scan pass 8, 2026-12-10 (tier 7, Aquinas)

`printed-scan-20261210-aquinas.clif`: Summa I-II, Treatise on Law (English Dominican
translation, seed manifest scan). Six of the 22 Aquinas suppositions anchored with
primary truth 0.85/0.6: q.90 a.1 (law is a rule and measure), a.3 (lawmaking belongs to
the whole people or their public person), a.4 (the definition of law), q.91 a.2 (natural
law is a participation in the eternal law), q.93 a.1 (eternal law is the type of Divine
Wisdom), q.93 a.3 (all laws derive from eternal law - `partialConcord`, the "not law but
violence" half was not read in this article). The rest are neither concorded nor
occluded yet.

## Printed-scan pass 9, 2026-12-10 (tier 7, Aquinas, second batch)

`printed-scan-20261210-aquinas-2.clif`: six more Aquinas suppositions anchored - q.94 a.2
(first precept, concord; order of inclinations, `partialConcord` since only the ordering
principle was read), q.94 a.4 (deposit exception), q.94 a.6 (not blotted out), q.95 a.2
(conclusion and determination; human law from natural law, which is printed at q.95 a.2
though the supposition cites q.91 a.3 - `locatorDiffers`).

## Printed-scan pass 10, 2026-12-10 (tier 7, Aquinas, third batch)

`printed-scan-20261210-aquinas-3.clif`: q.96 a.2 (human law represses only the graver
vices, chiefly those hurting others), q.96 a.4 (unjust laws are "acts of violence rather
than laws" and do not bind in conscience, except to avoid scandal; against the Divine
good they must not be observed), q.97 a.3 (custom has the force of law, abolishes and
interprets it). All three concord.

## Rebuild

```
cd src
python3 -I gen.py ../../seed-manifest/manifest.json ../seven-tiers.clif
python3 -I check.py ../seven-tiers.clif   # prints 0 and [] when clean
```

## Settled, 2026-12-17

`PrintedScan.adjudicate` reads the printed-scan modules through the CLIF reader and tests every recorded pair with
`SourceAuthority`; `PrintedScanCorpusTest` fails where the corpus disagrees with it.

- The gate falsifies four suppositions, all from Snell: `s.maxim-is-rule`, `s.equity-subordinate-to-law`,
  `s.clean-hands-any-misconduct` and `s.do-equity-justifies-partial-relief`. Each is now recorded `falsifiedBy`,
  so the axioms apply (`not eternal`, `needsResettlement`).
- `settled.clif` holds `revisedTruth d f c` for the 46 tier atoms a `concords` (40) or `partialConcord` (6) revises.
  A partial concord settles as a concord does. `revisedTruth` is a new predicate: the `memoryTruth` axiom caps
  confidence below 0.5, and a revised atom carries the merged evidence of the recalled and the printed atom.
- One `occludes` (source covered) and one `omission` (work item) change no truth and are not written back.

## Chased, 2026-12-24

`LegalTiers` reads the manifest, the tiers, the printed scans and `settled.clif` as one body and runs the axioms they
state (`LogicChase`): an implication is a rule, `not` in a corpus axiom is absence, and every derivation is kept.
`LegalTiersWireTest` holds the counts, which were recomputed from the module text apart from the chase.

- 389 of the 418 atoms establish what they assert, 25 are defeaters, and 4 are overridden: Parliament sovereign
  (tier 1), *princeps legibus solutus*, *quod principi placuit* and Baldus (tier 5).
- Before this pass nothing was ever overridden: `conflicts` was stated between families and no axiom carried it to their
  atoms. A family now prevails by its highest atom, here Deut. 17:18-20.
- Before this pass nothing concluded `establishes`, only its denial.
- A printed atom is a defeater by the role of its work, as a recalled one is (19 of 51), not for being printed.
- A supposition is no `Doctrine`: it has no work, tier or locator of its own.
- The axioms the ten printed-scan modules repeated stand once, in `seven-tiers.clif`.

### The lexicon

`lexicon.clif` carries what a document says to the predicates the doctrines are written in. `StatedClauses` writes a
parse as atoms in the parser's own terms (`(head e 'fail') (xcomp e f) (obj f decree)`), and the lexicon's axioms conclude
`(failsToPerformDecree defendant decree)` from them. It states no law. A clause counts by how its own verb
stands and not by the words of its other phrases: a question, a condition, a modal, a supposition, a rule in the present and a
citation state nothing, and what someone alleges or testifies is passed on as his word. "Did not", "never", "at no time", "no
answer was filed" and "failed to" are read as omissions; "not until June 2" is June 2. After, when, because and "by filing"
take the thing for done.

A doctrine's own rule is open: it reads a denial only where the record states one. "Served and never appeared" comes to
default; "served" alone comes to nothing, and so does "did not respond" alone. Until 2026-12-24 a silence with no object was
taken for the want of an answer: over 126 opinions that made
two defaults, both false: a man read his rights by an officer, and one asleep at the wheel. What is so "according to" someone is his word and not the record's; it had been read as the record's.

**The lexicon is the limit now, not the parser.** Of the 322 doctrines that make a rule, 112 are within its
reach, counted from the parser's atoms up, and 83 have been concluded from a parsed sentence: tier 7, 6 of 47; 6, 6 of 39; 5, 12
of 55; 4, 10 of 31; 3, 12 of 36; 2, 13 of 42; 1, 24 of 72. The 150 opinions and papers read so far come to 51 of them. The
counts given here before, 54 and then 83 within reach, went by the names of predicates alone and were too high. The reference to
a master, counted since the first lexicon, could never fire: nothing said what a master is. A test now holds the lexicon to
reading nothing that nothing concludes.

What one does to another. The lexicon reads who killed, hurt, robbed, defrauded or bore false witness against whom, by the
word for it, by a conviction or by whose neglect an injury came; who promised or agreed to what, and did not; who hired and did
not pay; who sold and hid a defect; who asks for what equity gives, and is barred. "The defendant killed the victim" comes to the
measure of Exodus and the Talmud's money for it (7), harm no one (5), the open courts of Tennessee (4) and *Marbury*'s right to a
remedy (1). An attempt is not the crime, a promise on a condition is not read as owing, and a man
hired for one task is no labourer. The two parsers must agree on who did it, or no one is charged: "the State alleged that ...
killed John Neely" had come out as the State killing him. Of whom he did it to and what it was, what one of them finds is enough.

How well, sealed (2026-12-25, commit 5e664f100, scored once): 288 sentences of 121 opinions nobody had read for this, the program's
own mixed unmarked with 200 drawn at random from those with a word of the kind, labelled blind by two readers who agreed on 123
acts, 87 percent of all that either named. The program named 101 acts: 80 right, 13 wrong, and 8 on which the readers split. Of the
34 acts in the sentences drawn at random it found 6, 18 percent (6 to 28 by drawing the opinions again). So what it says was done
mostly was, and most of what was done it did not hear. Nine of the thirteen were a man hired to defend a suit or to survey land.

The misses were counted by the stage they were lost at and not read. A quarter were lost because the parsers called one phrase by
two names (Appellant Keith King, plaintiff Appellant Keith King): a phrase that both read at one place now has one name. As many more
were facts no rule made an act of: the parties entered into an agreement, a contract signed by Howell, a car sold to no one named. On
the same sheet it now names 102, 87 of them right and 6 wrong, and finds 11 of the 34; the sheet having served once, that is a
measure of the change and not a sealed one. Over the 150 texts a promise made or broken is found in 40, where it was 15. What is
left is said in other ways, by a pronoun, by a noun, between A and B, and is not to be chased from a list of misses.

What is forbidden to everyone, "do not steal", used to be no rule at all, for it names no one. It is now read of whoever the
record tells to have done it, or not to have. `deontic-root.clif` is the root of the spec's Part 3, with Hohfeld's four pairs: what x owes y, y
may claim; what one may do, the other has no right to stop; over whom one has power, he is liable to it; and against whom one is
immune, that one is disabled. `(breach x y p)`: x did what was forbidden him or what y was immune from, or is told not to have
done what he owed. `(p)` says, as in IKL, that the
proposition p holds.

Writings, remedies and duties. A provision that is unambiguous comes to Vattel's rule that it is not to be interpreted and the
Digest's that no question of intention is admitted; a contract made or broken, to Pothier's common intention of the parties; an oral
contract for land, to the Statute of Frauds, though in conscience the word is still owed. Where the law gives no adequate remedy,
Chancery relieves (Selden) and a broken contract is performed specifically (Story). A ministerial duty of an officer, refused to
the one whose paper it is, with no other remedy, comes to mandamus (High) and to a breach by the officer; the clerk and master is
one officer and not two. A jury or a speedy trial withheld, a man jailed without a hearing and a judge who takes a bribe are breaches of
what tiers 4 and 7 say.

What the opinion itself holds, as we, is found: "we conclude that Dayco breached the contract". It had been passed over, for the
sentence names no court, and so had whatever a court finds to be so now. With both, the clauses the trier finds in the 150 texts
went from 788 to 1,367. What we *held* is another case's.

Another case. A sentence is of another case where it opens with that case (In *State v. Smith*; In *Smith*, once the text has
cited it; In that case) and so are those after it in the paragraph, until the text comes back to its own; where a text has lost
its paragraphs, five sentences, the median of those that have theirs. Over 150 opinions this took away 14 conclusions, from 11
sentences, and every one of them was of another case.

What is wrongfully got: "Bentley embezzled some $58,000 from Haskel" (*Haskel Engineering v. Hartford*, 78 Cal. App. 3d 371)
comes to a constructive trust (tier 3, Pomeroy), a duty to restore (tier 5, Digest 12.6.14) and Cicero's rule against gain
from another's loss (tier 6). That court too took Bentley for a constructive trustee, of the land he bought with
the money; what a thing taken is turned into is not followed here. `equity.clif` has Pomeroy §§ 1044 and 1053 in his own words. The
recalled constructive-trust atom had never fired: its condition did not say from whom the thing was got, so its conclusion
named a party the condition left open. It does now. Over 126 opinions two
takings are stated as fact, this and a victim's car keys stolen, which come to the duty to restore and to no trust;
embezzlement and fraud are mostly alleged, and an allegation comes to nothing.

What a court or jury finds is read as the record's own word; what a witness says, and what a court held in a case that is
cited by name, are not. Nor is what is told of another case.

### Asking it

`POST /api/documents/english/legal-tiers`, or the LCNC node `document.english.tiers`, with exactly `receiptCids` (an array),
`mode`, `cause` and `question`. The panel `preset-legal-deadlines` asks a record for its steps, deadlines and late steps.

- The record of a cause is up to 32 retained English inspections of its papers, read together: a judgment in one bears on
  the notice of appeal in another. A place in a paper is one observation, however often it is inspected.
- With a record and no question: the clauses it states at their source offsets, and one belief for each statement
  the law bears on. Each finding names its doctrine, tier, locator and clauses. The proof has a row for every premise,
  down to a sentence of the record or a module of this corpus.
- Where the Stanza venv and models are held (`~/.local/share/TrikeShed/stanza`), Stanza reads the inspection's tokens again,
  offline, and a clause counts if either parser states it. Each clause lists its `readers`; one the parsers read differently
  is two clauses, and one sentence is never two observations. `readers` names the parsers and the models by digest. The
  second reading is kept in memory for the next question and is not retained.
- With a `question` (one CLIF or CGIF sentence): every binding under which it holds, each with its proof, and only the
  clauses those proofs rest on. Without a record the corpus itself is asked: `(exists (d) (overrides d "t1.bl.parliament-sovereign"))`.
- Truth is NAL deduction from the doctrine's truth and one input judgment for each clause. Findings that share a sentence
  or a doctrine are not revised together. Where findings conflict the highest tier decides; at one tier both count and
  the belief is marked unsettled.
- Nothing is admitted to the belief bag, and the results are unreviewed.

The doctrines are also on the Rete plane: `/api/rete/facts?partition=legal-tiers&field=standing&value=OVERRIDDEN`.

## Weakest spots

- Tier 3 section numbers in Story and Pomeroy are approximate.
- Bartolus and Baldus attributions and the Malynes passages are uncertain.
- Year Books, Martens and Cooper's reports have typing atoms only.
- The Code of 1858 reception section is still unplaced (the 1796 clause now anchors it); Twelve Tables numbering is editorial.
- Aquinas II-II q.120 lies outside the seed volume.
- Tier 2: only 4 Inst. 84 still acts only as a defeater (1 of 51).
- Seed 44's Registrum and Dialogus atoms, Bonham's Case, the Francis maxims and the two pro confesso roots rest on recall or on a later citation; each is marked unsure.

## Procedure, 2026-12-24: dated steps and the time the rules allow

`rules-of-procedure.clif` (40 atoms, tier 1, each gloss the rule's own words): how the Tennessee civil and appellate rules
count time (Civ. P. 6.01, App. P. 21(a)), the legal holidays (Tenn. Code Ann. § 15-1-101; Juneteenth from 2023), and the
time 35 rules allow for a step: answer, discovery, summary judgment, the master's report, motions after judgment, appeal.
It is written by hand from here on.

- `LegalPeriods` does the calendar arithmetic and nothing else; the numbers and the holidays are facts of the module, and
  a last day is a derived fact whose premises are the counting rule and any holiday that moved it. Checked against a
  separate Python calendar on 6,000 random periods, 1985 to 2045: no difference.
- `lexicon.clif` reads the steps: `(step a x c d)`, `(sits q c d)`, `(setFor p c d)`, and then `(inTime a x c d)` or
  `(late a x c d)`. Late needs a time that had begun; a motion in time after judgment suspends the time to appeal until its
  ruling (App. P. 4(b)), so without that ruling no appeal is called late; so with an answer
  while a motion to dismiss is pending (Civ. P. 12.01). A time that is another's makes no one late: the denial of a motion
  begins the time of the one whose motion it was, and an amended complaint (15.01) only adds time, for one it first brings into
  the cause has thirty days from his own summons. Read as everyone's, those two made five answers late that no opinion calls so.
- Ask a record: `(exists (a x d) (late a x CAUSE d))`, or the last day the rules leave for each step, with the proof down to
  the sentences: `(exists (a y t) (deadline a y CAUSE t))`. While a motion after judgment suspends the time to appeal there
  is none for the appeal, and once it is ruled on the last day counts from the ruling.
- An order takes the place of the rule (Civ. P. 6.02) where the record tells it: `(ordered a x c t)`, x ordered to file the paper a
  by t, given until then, or the time for it extended. The next such paper x files is in time or late by the order. A paper that
  goes by a name many bear, a motion, a request, is passed over.

- Not read: a day that follows the object of a verb in the present, "appeals the dismissal of his petition on May 5", which is taken
  for the appeal's; the three days for service by mail (6.05), a day the clerk's office is closed, days the governor appoints, and
  whether an order that grants summary judgment left a claim undecided. A last day is what the record and the rules give.

Measured as dated court steps that two readers, who did not see each other's labels or the program's, labelled alike:

| Opinions | Steps | CoreNLP | Stanza | Either | Wrong |
| --- | --- | --- | --- | --- | --- |
| 15 the rules were written on | 60 | 40 | 45 | 47 | 0 |
| 19 not seen, first look | 35 | 5 | 7 | 7 | 0 |
| 40 not seen, Tennessee, after the widening below (commit f8a628126, scored once) | 117 | 58 | 65 | 69 | 4 |
| 40 more not seen, Tennessee, after a second widening (commit 3a4011592, scored once) | 104 | 51 | 59 | 60 | 4 |
| 40 more not seen, Tennessee, after what is told below (commit ad51fd62e, scored once) | 102 | 78 | 81 | 83 | 4 |

The first look at opinions not seen found one step in five. The reader and the lexicon were then widened on those 19 (dates
written `August 7,1989`, a phrase with a day of its own such as our August 5, 1998 opinion, judges by name, `moved for`,
`sued`, `commenced`), which came to 25 of 35, no longer a test.

The third row, sealed: 59% of the steps found, and 71 of the 75 given were right. Its 48 misses were read and the lexicon widened
by them, and the fourth row, sealed, is no better: 58% found, 60 of the 64 given right. The code before that widening finds 58 of
the same 104, so reading 48 misses bought 25 steps on the opinions they came from and 2 on opinions they did not.

The fifth row, sealed: 81% found, 85 of the 89 given right. Its sheet is the easier one, for the code of the fourth row finds 74
of the same 102, so 58% and 81% are not to be set side by side. On the fourth and fifth sheets together, 206 steps, that code
finds 134 and the code of the fifth row 160: 13 points more, and by drawing the opinions again 8 to 18. By kind on the fifth:
filed 35 of 39, entered 36 of 41, heard 10 of 14, set for a day 2 of 6, served 0 of 2. Of the four wrong, two name a right act of
a right day otherwise than the key, and two were errors, since mended: a cited case's own opinion, and a ruling given the day of
the notice it struck.

What did carry over, checked on that fourth set, whose misses have been counted by stage and never read, and on one half of 287
steps from 82 opinions labelled by one reader, whose other half was read:

| Change | Fourth set, of 104 | Half not read, of 145 | Half read, of 142 |
| --- | --- | --- | --- |
| before | 60 | | |
| a clause stands by its own verb, not by a word anywhere in it | 65 | 88 | 103 |
| open classes: whatever a party files is a paper, whatever a court does of a day rules unless it only sits or remarks, a noun with its day (the denial, the answer, the hearing of May 5) is an act | 72 | 106 | 119 |
| what 42 opinions without labels left untold, every dated sentence of them read | 77 | 109 | 121 |
| one name for a party in all the papers of its cause | 77 | 108 | 121 |
| the two errors of the fifth sheet mended | 78 | 109 | 122 |

These are checks and no sealed score; of the 87 given on the fourth set 79 are right, and 4 of the other 8 the key calls filed
where the program says entered, on the same day. Of 60 steps drawn at random from the 42 opinions 58 are right.

Over 134 opinions 7 steps come out in time and 3 late. Two of the late ones the opinions tell themselves: a notice of appeal of
March 28, 2008 from a judgment of February 25 (300 S.W.3d 710, "untimely filed"), and a reply of July 6, 2015 ordered by July 2
(519 S.W.3d 586). A motion to alter of January 20, 2004 from a judgment of December 19, 2003 (195 S.W.3d 48) is in time
only because the thirtieth day was a Sunday and the Monday after it Martin Luther King Day. The third late one, an answer of
January 14, 2003 where motions to dismiss were denied on September 10, 2002 (the same opinion), is late by the rule; the opinion
tells of no more time given and does not say that it was late.

A noun goes by one name in all readings and in all the papers of a record (`NounNames`). The two parsers' lemmas for AllStates
differ, and one of them takes it for a company in one sentence and for a plural in the next; that made two parties of it, one
ordered to reply and one that replied, and no late reply.

A step is of its own kind, or a deadline goes wrong: an amended answer is not the answer to the summons, an agency's order is
no court's (`agencyOrder`), a charge filed with a commission is no filing in the cause, and "on or before" a day bounds it.
