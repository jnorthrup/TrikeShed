# enproof: an English structure proof system (rules from a legal text, facts from a case)

Good old-fashioned AI over the legal text itself. No generative model is involved at any step.

    Stanza dependency parse -> operators (utils/stanza)  -> NAL source rules  \
    plain fact file (your case)                          -> NAL leaf beliefs   > forward chaining -> proof trees
                                                                                  re-derived by `check()`

- `enproof/nal.py` the truth functions of `NalTruthFunctions.kt` (deduction, induction, abduction) and `revise` of `TruthCoord.kt`, plus intersection and negation, which Kotlin has no function for; floats. `fixtures/nal-truth.json` pins both lanes to the closed forms.
- `enproof/lex.py` stemming, head nouns, party aliases (you -> user, we -> coinbase), matching with a stated cost per approximation.
- `enproof/corpus.py` operator candidates -> source rules; fact file -> leaf beliefs.
- `enproof/engine.py` the prover: strong rules always, weak rules (abduction, induction) only suggest. Same evidence is never added twice.
- `enproof/rete.py` a Rete network under the same proof objects: alpha nodes per pattern, join nodes shared by common
  prefixes, variables (`?p`), incremental for new facts and new rules. `--naive` runs the scanning engine instead
  (the tests check both give the same verdicts and truth values).
- `enproof/deontic.py` the deontic feature set: O obligation, F prohibition, P permission, I immunity read from the
  corpus; four doctrine axioms (breach of duty, breach of prohibition, obligation/prohibition conflict,
  permission/prohibition conflict) as ordinary Rete rules, printed as DOCTRINE in a proof, with a stated weight.
- `enproof/causal.py` `? why`: link, support, precedence (`t=`), but-for (a counterfactual re-run without the fact),
  NESS (minimal sufficient set containing the fact; overdetermination shows as CONTRIBUTING). `> A => B` in a case
  file alleges a causal link for testing. `? liable P X` joins harm, breach, cause and the corpus's exculpation.
- `enproof/cli.py` verdict (SUPPORTED / REFUTED / UNDECIDED / NO-PROOF), proof tree with source quotes and offsets, audit.

Run (Mac, no Stanza needed: it reads the operators.jsonl a Stanza run already wrote):

    python3.12 -m enproof OPERATORS.jsonl scenario-coinbase.facts --text USER_AGREEMENT.txt [--weak] [--rules]
    python3.12 -m unittest discover -s tests

Limits, stated: a rule's confidence is the operator's structural weight, not a probability; a source rule is a
candidate reading of a sentence, not legal force; clauses are reduced to (predicate, subject head, object head), so
"only for yourself" and "on behalf of any third party" are lost; of 192 Stanza operators in the Coinbase run, 18 are
read as rules. Everything else is counted and listed as not read.

Causality limits: but-for and NESS are computed over the facts and rules given, so they test the claim's logical
dependence, not proximate cause, foreseeability or scope of the rule. A dependence that runs only through
implication, duty or exculpation rules (no causal rule) is reported as derivational, not causal. Time is whatever
the case file states; an unstated time is reported as unchecked, never assumed. NESS search is capped at sets of 3.

## Authorities (common law, equity, statute): `enproof/authority.py`
`--authority` loads 24 hand-written rules, each anchored to a quotation in a fetched source; the loader finds the
quotation in the text (whitespace-flexible), records its offsets, and refuses the rule if the text lacks it. The audit
re-slices the text at those offsets. A rule is a *reading* of the quotation (stated per entry), not the holding itself.
Sources are in `~/work/enproof-corpus` (`fetch.py`, `manifest.json`, `run.sh` runs Stanza + operators over all of
them): Riggs v. Palmer, Palsgraf (opinion, dissent), MacPherson, Ultramares, Carlill, Wood v. Lucy, Jacob & Youngs,
Allegheny College, Beatty v. Guggenheim, Great-West v. Knudson, Montanile, Liu v. SEC, CIGNA v. Amara, eBay v.
MercExchange, Erie, UCC 1-103/1-304/2-209/2-302/2-615/2-711/2-714/2-715/2-716, Cal. Civ. 2223/2224 and others.
Rules are not read from opinions' own operators (`--opinions` turns that on; it is noisy): a holding is prose, not if/then.
Seven system axioms (breach-to-actionable, trust duty, contract duty, ...) are DOCTRINE, never presented as authority.

## Rete additions
Joins are hash-indexed on shared variables (a new fact meets only entries with the same values, plus unresolved ones);
`Engine.retract(leaf_ids)` removes everything that depended on a leaf and restores the best surviving belief (tests
check it equals a fresh build, on both engines). `--stats` prints hash lookups, full scans and entries skipped.

## Deontic additions
W power (may + an act that changes legal relations: amend, terminate, refuse, ...) separated from P permission. Derived
Hohfeld correlatives for a two-party document: duty => counterparty's claim-right C, power => counterparty's liability L;
O => P; F => not P; a power exercised => effective. Permissions whose act is a modal complement ("may have to") are refused.
