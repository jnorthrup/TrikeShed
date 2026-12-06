# Seven tiers, drafted from recall

`seven-tiers.clif` holds 318 doctrine atoms for the seven authority tiers of the
seed manifest, written from memory of the seed works, not from scanned text.
Each atom cites its passage by reference, carries a NARS truth value below the
manifest's scan priors, and marks doubtful items with an `unsure` note.

| Tier | Name | Atoms |
|---|---|---|
| 7 | Eternal and divine law | 56 |
| 6 | Natural law and synderesis | 60 |
| 5 | Canon law, conscience, jus gentium, law merchant | 66 |
| 4 | Fundamental organic compacts and prerogative | 41 |
| 3 | Reified equity, Chancery in personam | 33 |
| 2 | Ministerial and ex officio duties | 28 |
| 1 | Positive municipal law | 34 |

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

## Rebuild

```
cd src
python3 -I gen.py ../../seed-manifest/manifest.json ../seven-tiers.clif
python3 -I check.py ../seven-tiers.clif
```

## Weakest spots

- Tier 3 section numbers in Story and Pomeroy are approximate.
- Bartolus and Baldus attributions and the Malynes passages are uncertain.
- Year Books, Martens and Cooper's reports have typing atoms only.
- Tennessee reception is unplaced; Twelve Tables numbering is editorial.
- Aquinas II-II q.120 lies outside the seed volume.
- Tier 2 is still mostly treatise-only (4 sure, 14 likely, 10 unsure).
