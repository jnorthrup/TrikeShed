"""Authorities: common-law and equitable doctrine, each rule tied to a sentence of a fetched source.

The Stanza operators read a text's own sentences; an opinion states a doctrine in prose that the operator pass does
not reduce to rules (holdings are "we think", "it is true", not "if/then"). So the rules here are written by hand,
in a small notation, and each one is *anchored*: it names a source file and a quotation, the loader finds that
quotation in the text (whitespace-flexible) and records its offsets, and refuses the rule if the text does not
contain it. The audit re-slices the text at those offsets. What is checked is that the quotation is real and where
it is; that the rule is a fair reading of the quotation is a human judgment, and each entry states its reading.

Notation (one rule per entry):  ANTECEDENT & ANTECEDENT ... => CONSEQUENT
  an atom is  pred subject object  with ?x variables and _ for unresolved;  ~atom is its negation;
  O:atom F:atom P:atom W:atom are deontic statuses of the act `atom` (bearer = its subject).
Weights are the stated confidence of the reading, not a probability of the law (see `weight` per entry).

branch: commonlaw | equity | statute
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from typing import List, Optional, Tuple

from .lex import stem
from .nal import Conj, Deon, Event, Imp, Neg, WILD


def parse_atom(s: str):
    s = s.strip()
    neg = s.startswith('~')
    if neg:
        s = s[1:].strip()
    mod = None
    if len(s) > 2 and s[1] == ':' and s[0] in 'OFPWLID':
        mod, s = s[0], s[2:]
    parts = s.split()
    if not 1 <= len(parts) <= 3:
        raise ValueError(f'bad atom {s!r}')
    pred = parts[0]
    subj = parts[1] if len(parts) > 1 else WILD
    obj = parts[2] if len(parts) > 2 else WILD
    if obj != WILD and not obj.startswith('?'):
        obj = stem(obj)
    ev = Event(pred if pred.startswith('?') else stem(pred), subj, obj)
    t = Deon(mod, ev) if mod else ev
    return Neg(t) if neg else t


def parse_rule(s: str) -> Imp:
    ante, concl = s.split('=>')
    parts = [parse_atom(x) for x in ante.split('&')]
    a = parts[0] if len(parts) == 1 else Conj(tuple(parts))
    return Imp(a, parse_atom(concl), 'authority')


@dataclass
class Authority:
    id: str
    source: str
    branch: str
    quote: str
    rule: str
    reading: str
    weight: float = 0.85


A = Authority
AUTHORITIES: List[Authority] = [
    # ---------------------------------------------------------------- common law
    A('riggs-own-wrong', 'riggs-v-palmer', 'equity',
      'be permitted to profit by his own fraud, or to take advantage of his own wrong',
      'wrong ?p ?x & claim ?p ?x => barred ?p ?x',
      'a claim founded on the claimant\'s own wrong in respect of the thing claimed is barred'),
    A('palsgraf-duty-by-foresight', 'palsgraf-opinion', 'commonlaw',
      'The risk reasonably to be perceived defines the duty to be obeyed',
      'foreseeable-risk ?d ?p => O:care ?d ?p',
      'a duty of care is owed to the person within the risk the actor could reasonably perceive'),
    A('palsgraf-no-duty-unforeseen', 'palsgraf-opinion', 'commonlaw',
      'Relatively to her it was not negligence at all',
      'careless ?d ?x & ~foreseeable-risk ?d ?p => ~negligent ?d ?p',
      'carelessness is not negligence toward a plaintiff outside the foreseeable risk'),
    A('palsgraf-protected-interest', 'palsgraf-opinion', 'commonlaw',
      'Negligence is not actionable unless it involves the invasion of a legally protected interest',
      'negligent ?d ?p & ~invasion ?d ?p => ~actionable ?d ?p',
      'no invasion of a protected interest, no action'),
    A('macpherson-manufacturer', 'macpherson', 'commonlaw',
      'irrespective of contract, the manufacturer of this thing of danger is under a duty to make it carefully',
      'make ?m ?x & dangerous ?x _ & known-use-by-others ?m ?x => O:make-carefully ?m ?x',
      'a maker of a thing dangerous if defective, knowing others will use it, owes care without privity of contract'),
    A('ultramares-indeterminate', 'ultramares', 'commonlaw',
      'liability in an indeterminate amount for an indeterminate time to an indeterminate class',
      'negligent-statement ?d ?p & ~privity ?d ?p & ~known-reliance ?d ?p => ~O:care ?d ?p',
      'no duty of care in a negligent statement to a stranger of unknown reliance (the indeterminate-class limit)'),
    A('carlill-performance-accepts', 'carlill', 'commonlaw',
      'the performance of the conditions is the acceptance of the offer',
      'offer-to-all ?o ?x & performs ?p ?x => contract ?o ?p',
      'performing the stated conditions of an offer made to all forms the contract with the performer'),
    A('jacob-trivial-omission', 'jacob-youngs', 'commonlaw',
      'an omission, both trivial and innocent, will sometimes be atoned for by allowance of the resulting damage',
      'trivial-omission ?p ?c & innocent ?p ?c => damages-only ?p ?c',
      'a trivial and innocent deviation is met with damages, not forfeiture of the contract', 0.8),
    A('allegheny-consideration', 'allegheny', 'commonlaw',
      'is unenforcible like any other if made without consideration',
      'promise ?p ?x & ~consideration ?p ?x => ~enforceable ?p ?x',
      'a promise without consideration is not enforceable'),
    A('wood-implied-efforts', 'wood-v-lucy', 'commonlaw',
      'such a promise is fairly to be implied',
      'exclusive-agency ?p ?q => O:reasonable-efforts ?p ?q',
      'an exclusive grant for a share of profits carries an implied promise of reasonable efforts'),
    # ---------------------------------------------------------------- UCC (statute at the line between the two)
    A('ucc-2-715-consequential', 'ucc-2-715', 'statute',
      'had reason to know and which could not reasonably be prevented by cover or otherwise',
      'loss ?q ?l & reason-to-know ?p ?l & ~preventable ?q ?l => recoverable ?q ?l',
      'a loss the seller had reason to know of, which the buyer could not reasonably prevent, is recoverable as '
      'consequential damages (the Hadley limit)'),
    A('ucc-2-615-excuse', 'ucc-2-615', 'statute',
      'the non-occurrence of which was a basic assumption on which the',
      'impracticable ?p ?a & basic-assumption ?a _ => ~breach ?p ?a',
      'performance made impracticable by a contingency whose absence was a basic assumption is not a breach'),
    A('ucc-2-209-modification', 'ucc-2-209', 'statute',
      'needs no consideration to be binding',
      'modification ?a ?b & goods-contract ?a ?b => binding ?a ?b',
      'an agreement modifying a sale-of-goods contract binds without new consideration'),
    A('ucc-2-302-unconscionable', 'ucc-2-302', 'equity',
      'the court may refuse to enforce the contract',
      'unconscionable ?c _ => refuse-enforcement ?c _',
      'a contract or clause unconscionable when made may be refused enforcement (a power of the court, not a duty)', 0.7),
    A('ucc-2-716-specific', 'ucc-2-716', 'equity',
      'Specific performance may be decreed where the',
      'unique ?g _ & breach ?p deliver => specific-performance ?p ?g',
      'specific performance is available where the goods are unique and delivery is breached', 0.75),
    # ---------------------------------------------------------------- equity
    A('ebay-four-factor', 'ebay-mercexchange', 'equity',
      'that it has suffered an irreparable injury; (2) that remedies available at law are inadequate to compensate for '
      'that injury; (3) that considering the balance of hardships between the plaintiff and defendant, a remedy in '
      'equity is warranted; and (4) that the public interest would not be disserved by a permanent injunction',
      'irreparable-injury ?q ?p & inadequate-at-law ?q ?p & hardship-balance-favors ?q ?p & public-interest-ok ?q ?p '
      '=> injunction-available ?q ?p',
      'all four factors shown make a permanent injunction available (a matter of equitable discretion, so '
      '"available", not "granted")'),
    A('great-west-particular-funds', 'great-west-v-knudson', 'equity',
      "to restore to the plaintiff particular funds or property in the defendant's possession",
      'particular-fund ?q ?p & in-possession ?p ?q => equitable-relief ?q ?p',
      'restitution in equity reaches particular funds or property in the defendant\'s possession'),
    A('great-west-no-personal-liability', 'great-west-v-knudson', 'equity',
      "but to restore to the plaintiff particular funds or property",
      'claim-money ?q ?p & ~particular-fund ?q ?p => ~equitable-relief ?q ?p',
      'a claim for money from the defendant generally, with no particular fund, is legal, not equitable', 0.8),
    A('montanile-dissipation', 'montanile', 'equity',
      'wholly dissipates a third-party settlement on nontraceable items',
      'dissipated ?p ?f & nontraceable ?p ?f => ~lien-enforceable ?q ?f',
      'an equitable lien on a fund cannot be enforced against general assets once the fund is wholly dissipated on '
      'nontraceable items (stated for an ERISA plan; read here as the general equitable rule)', 0.75),
    A('liu-net-profits', 'liu-v-sec', 'equity',
      "a disgorgement award that does not exceed a wrongdoer’s net profits and is awarded for victims is equitable relief",
      'disgorge-net-profits ?p ?q & for-victims ?p ?q => equitable-relief ?q ?p',
      'disgorgement limited to net profits and awarded for victims is equitable relief'),
    A('amara-surcharge', 'cigna-amara', 'equity',
      "That surcharge remedy extended to a breach of trust committed by a fiduciary encompassing any violation of duty "
      "imposed on that fiduciary",
      'fiduciary ?f ?b & breach ?f _ => surcharge ?f ?b',
      'a fiduciary\'s violation of a duty owed to the beneficiary is met with surcharge (make whole)', 0.8),
    A('beatty-constructive-trust', 'beatty-guggenheim', 'equity',
      'When property has been acquired in such circumstances that the holder of the legal title may not in good '
      'conscience retain the beneficial interest, equity converts him into a trustee',
      'acquired ?h ?x & unconscionable-retention ?h ?x => constructive-trust ?h ?x',
      'property acquired so that the holder cannot in good conscience keep the benefit is held on constructive trust'),
    A('cal-civ-2224-involuntary-trustee', 'cal-civ-2224', 'statute',
      'One who gains a thing by fraud, accident, mistake, undue influence, the violation of a trust, or other wrongful act',
      'gained-by-wrong ?p ?x => constructive-trust ?p ?x',
      'a thing gained by wrongful act is held as involuntary trustee for the one who would otherwise have had it'),
    A('cal-civ-2223-detention', 'cal-civ-2223', 'statute',
      'One who wrongfully detains a thing is an involuntary trustee thereof, for the benefit of the owner',
      'wrongful-detention ?p ?x => constructive-trust ?p ?x',
      'a wrongful detainer holds the thing as involuntary trustee for the owner'),
]

# Rules that carry a consequence the quotation does not state, written by this system and shown as DOCTRINE (an axiom
# of the system, not an authority): they join the cited rules into chains a proof can follow.
AXIOMS: List[Tuple[str, str, str]] = [
    ('negligence-from-breach', 'breach ?d care & foreseeable-risk ?d ?p & invasion ?d ?p => actionable ?d ?p',
     'a breach of the duty of care that invades a foreseeable plaintiff\'s interest is actionable'),
    ('manufacturer-breach', 'breach ?m make-carefully & injured ?p ?x => actionable ?m ?p',
     'a maker who did not make carefully is actionable by the injured user'),
    ('contract-duty', 'contract ?o ?p => O:perform-promise ?o ?p',
     'a formed contract binds the offeror to the promised performance'),
    ('trust-duty', 'constructive-trust ?h ?x => O:hold-for-beneficiary ?h ?x',
     'the holder on constructive trust is bound to hold for the beneficiary'),
    ('trust-breach-fiduciary', 'constructive-trust ?h ?x => fiduciary ?h ?x',
     'a constructive trustee is a fiduciary as to the thing held'),
    ('surcharge-duty', 'surcharge ?f ?b => O:make-whole ?f ?b',
     'surcharge is a duty to make the beneficiary whole'),
    ('bar-no-claim', 'barred ?p ?x => ~entitled ?p ?x',
     'a barred claim is no entitlement'),
]


def _flex(quote: str) -> re.Pattern:
    words = quote.split()
    return re.compile(r'\s+'.join(re.escape(w) for w in words), re.I)


def locate(text: str, quote: str) -> Optional[Tuple[int, int]]:
    m = _flex(quote).search(text)
    return (m.start(), m.end()) if m else None


def load_authorities(engine, texts: dict, branches=None, weight_scale: float = 1.0) -> dict:
    """Assert each authority whose quotation is found in its source text. Returns {'loaded': n, 'refused': [...]}."""
    stats = {'loaded': 0, 'refused': [], 'axioms': 0, 'byBranch': {}}
    for a in AUTHORITIES:
        if branches and a.branch not in branches:
            continue
        text = texts.get(a.source)
        if text is None:
            stats['refused'].append({'id': a.id, 'why': f'source {a.source} not loaded'})
            continue
        loc = locate(text, a.quote)
        if loc is None:
            stats['refused'].append({'id': a.id, 'why': 'quotation not found in the source text'})
            continue
        imp = parse_rule(a.rule)
        src = {'id': f'authority:{a.id}', 'source': a.source, 'op': 'AUTHORITY', 'operator': a.id,
               'construction': a.branch, 'begin': loc[0], 'end': loc[1], 'cite_text': text[loc[0]:loc[1]],
               'sentence': text[loc[0]:loc[1]], 'quote': ' '.join(text[loc[0]:loc[1]].split()),
               'weight': a.weight, 'unresolved': [], 'kind': a.branch, 'note': a.reading, 'rule': a.rule}
        engine.assert_(imp, (1.0, min(0.99, a.weight * weight_scale)), 'authority', src)
        stats['loaded'] += 1
        stats['byBranch'][a.branch] = stats['byBranch'].get(a.branch, 0) + 1
    for name, rule, text in AXIOMS:
        src = {'id': f'doctrine:{name}', 'source': 'doctrine', 'op': 'DOCTRINE', 'operator': name,
               'construction': 'system axiom', 'begin': 0, 'end': 0, 'sentence': '', 'quote': text,
               'weight': 0.9, 'unresolved': [], 'kind': 'doctrine', 'note': ''}
        engine.assert_(parse_rule(rule), (1.0, 0.9), 'doctrine', src)
        stats['axioms'] += 1
    return stats
