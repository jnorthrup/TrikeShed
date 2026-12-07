# Seven tiers, drafted from recall

`seven-tiers.clif` holds 322 doctrine atoms for the seven authority tiers of the
seed manifest, written from memory of the seed works, not from scanned text.
Each atom cites its passage by reference, carries a NARS truth value below the
manifest's scan priors, and marks doubtful items with an `unsure` note.

| Tier | Name | Atoms |
|---|---|---|
| 7 | Eternal and divine law | 56 |
| 6 | Natural law and synderesis | 60 |
| 5 | Canon law, conscience, jus gentium, law merchant | 66 |
| 4 | Fundamental organic compacts and prerogative | 42 |
| 3 | Reified equity, Chancery in personam | 34 |
| 2 | Ministerial and ex officio duties | 28 |
| 1 | Positive municipal law | 36 |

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

## Rebuild

```
cd src
python3 -I gen.py ../../seed-manifest/manifest.json ../seven-tiers.clif
python3 -I check.py ../seven-tiers.clif   # prints 0 and [] when clean
```

## Weakest spots

- Tier 3 section numbers in Story and Pomeroy are approximate.
- Bartolus and Baldus attributions and the Malynes passages are uncertain.
- Year Books, Martens and Cooper's reports have typing atoms only.
- The Code of 1858 reception section is still unplaced (the 1796 clause now anchors it); Twelve Tables numbering is editorial.
- Aquinas II-II q.120 lies outside the seed volume.
- Tier 2's Chancery practice atoms have no primary source to confirm them, so 11 of 28 still act only as defeaters.
