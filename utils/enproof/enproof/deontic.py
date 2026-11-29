"""The deontic feature set: statuses of acts, the axioms that connect them to breach, and conflict detection.

Statuses (Hohfeld's names in brackets), each a belief `(MOD, <act event>)` read from one sentence of the corpus:
  O  obligation   [duty]        from must / shall / will (commitment) / is required
  F  prohibition  [duty not to] from shall not / must not / prohibited
  P  permission   [privilege]   from may / is permitted: the bearer is free to do an act that changes nothing in
                                anyone's legal position
  W  power        [power]       from may + an act that changes legal relations (amend, terminate, suspend, refuse,
                                remove, withdraw, ...): the bearer can alter the other party's position
  I  immunity     [immunity]    from "shall not be liable for ...": the bearer is exempt from the liability
  C  claim-right  [claim]       DERIVED: the counterparty's correlative of a duty, C(q, act, against p): act's
                                subject is the holder q, its object the bearer p of the duty
  L  liability    [liability]   DERIVED: the counterparty's correlative of a power, L(q, act, to p)
In a two-party document the counterparty facts are asserted from the party table (you <-> we).

Axioms (doctrine, declared here, not read from the text; each carries a stated weight and prints as DOCTRINE):
  O(a) and not a         =>  breach(p, a)        a duty not done
  F(a) and a             =>  breach(p, a)        a prohibited act done
  O(a) and F(a)          =>  deontic-conflict    the text both requires and forbids the same act
  P(a) and F(a)          =>  deontic-conflict    the text both permits and forbids it
They are ordinary Rete rules over the deontic beliefs, so they fire for every status in the corpus at once.
`status_table` lists the statuses; `status_of` gives one act's standing with its sources.
"""
from __future__ import annotations

from .lex import stem
from .nal import Conj, Deon, Event, Imp, Neg, WILD

DOCTRINE_C = 0.99
E = Event('?a', '?p', '?o')

EA = Event('?a', '?q', '?p')        # the act as the counterparty q sees it: holder in subject, bearer in object

DOCTRINE = [
    ('ought-implies-may', Imp(Deon('O', E), Deon('P', E), 'doctrine'),
     'what a party is obliged to do it is free to do: O(a) => P(a)'),
    ('prohibition-denies-permission', Imp(Deon('F', E), Neg(Deon('P', E)), 'doctrine'),
     'what is prohibited is not permitted: F(a) => not P(a)'),
    ('duty-has-claim', Imp(Conj((Deon('O', E), Event('counterparty', '?p', '?q'))), Deon('C', EA), 'doctrine'),
     'the correlative of a duty is the counterparty\'s claim-right: O(p, a) and counterparty(p, q) => C(q, a, against p)'),
    ('power-has-liability', Imp(Conj((Deon('W', E), Event('counterparty', '?p', '?q'))), Deon('L', EA), 'doctrine'),
     'the correlative of a power is the counterparty\'s liability to it: W(p, a) and counterparty(p, q) => L(q, a, to p)'),
    ('power-exercised', Imp(Conj((Deon('W', E), E)), Event('effective', '?p', '?a'), 'doctrine'),
     'a power exercised changes the position: W(p, a) and a done => effective(p, a)'),
    ('breach-of-obligation', Imp(Conj((Deon('O', E), Neg(E))), Event('breach', '?p', '?a'), 'doctrine'),
     'a duty (O) that is not done is a breach: O(p, a) and not a  =>  breach(p, a)'),
    ('breach-of-prohibition', Imp(Conj((Deon('F', E), E)), Event('breach', '?p', '?a'), 'doctrine'),
     'a prohibited act (F) that is done is a breach: F(p, a) and a  =>  breach(p, a)'),
    ('conflict-obligation-prohibition', Imp(Conj((Deon('O', E), Deon('F', E))), Event('deontic-conflict', '?p', '?a'),
                                           'doctrine'),
     'the text both requires and forbids the act: O(p, a) and F(p, a)  =>  deontic-conflict'),
    ('conflict-permission-prohibition', Imp(Conj((Deon('P', E), Deon('F', E))), Event('deontic-conflict', '?p', '?a'),
                                           'doctrine'),
     'the text both permits and forbids the act: P(p, a) and F(p, a)  =>  deontic-conflict'),
]


def doctrine_src(name: str, text: str) -> dict:
    return {'id': f'doctrine:{name}', 'source': 'doctrine', 'op': 'DOCTRINE', 'operator': name,
            'construction': 'deontic axiom', 'begin': 0, 'end': 0, 'sentence': '', 'quote': text,
            'weight': DOCTRINE_C, 'unresolved': [], 'kind': 'doctrine', 'note': ''}


POWER_ACTS = {'amend', 'modify', 'terminate', 'suspend', 'refuse', 'remove', 'revoke', 'cancel', 'close', 'waive',
              'assign', 'withdraw', 'rescind', 'reform', 'delegate', 'appoint', 'void', 'avoid', 'ratify'}


def counterparty_pairs(aliases) -> list:
    """In a document with exactly two parties, each party's counterparty."""
    names = sorted(aliases.table)
    return [(names[0], names[1]), (names[1], names[0])] if len(names) == 2 else []


def load_doctrine(engine) -> int:
    for name, imp, text in DOCTRINE:
        engine.assert_(imp, (1.0, DOCTRINE_C), 'doctrine', doctrine_src(name, text))
    for p, q in counterparty_pairs(engine.aliases):
        engine.assert_(Event('counterparty', p, q), (1.0, 0.99), 'doctrine',
                       doctrine_src(f'counterparty-{p}', f'in this two-party document {q} is the counterparty of {p}'))
    return len(DOCTRINE)


MOD_NAMES = {'O': 'obligation', 'F': 'prohibition', 'P': 'permission', 'W': 'power', 'I': 'immunity',
             'C': 'claim-right', 'L': 'liability'}


def statuses(engine) -> list:
    out = []
    for i in engine.current.values():
        b = engine.beliefs[i]
        if isinstance(b.term, Deon) and b.rule in ('source', 'authority'):
            out.append(b)
    out.sort(key=lambda b: (b.src['begin'], b.id))
    return out


def status_table(engine) -> str:
    rows = ['DEONTIC STATUSES read from the corpus (status, bearer, act; source sentence)']
    for b in statuses(engine):
        a = b.term.act
        obj = '' if a.obj == WILD else f' {a.obj}'
        rows.append(f'  {b.term.mod} {MOD_NAMES[b.term.mod]:<11} {a.subj} {a.pred}{obj}  weight {b.src["weight"]:.2f}'
                    f'  [{b.src["operator"]} @{b.src["begin"]}]')
        rows.append(f'       "{" ".join(b.src["quote"].split())[:120]}"')
    return '\n'.join(rows)


def derived_statuses(engine) -> list:
    return sorted((engine.beliefs[i] for i in engine.current.values()
                   if isinstance(engine.beliefs[i].term, Deon) and engine.beliefs[i].rule not in ('source', 'authority')
                   and engine.beliefs[i].truth[0] >= 0.5 and engine.beliefs[i].term.mod in ('C', 'L')),
                  key=lambda b: b.id)


def status_of(engine, party: str, pred: str) -> list:
    p, k = engine.aliases.canon(party), stem(pred)
    rows = [b for b in statuses(engine)
            if engine.aliases.canon(b.term.act.subj) == p and stem(b.term.act.pred) == k]
    for i in engine.current.values():                     # and what the doctrine derived for this party and act
        b = engine.beliefs[i]
        if isinstance(b.term, Deon) and b.rule not in ('source', 'authority') and b.truth[0] >= 0.5 \
                and engine.aliases.canon(b.term.act.subj) == p and stem(b.term.act.pred) == k:
            rows.append(b)
    return rows


def conflicts(engine) -> list:
    return [engine.beliefs[i] for i in engine.current.values()
            if isinstance(engine.beliefs[i].term, Event) and engine.beliefs[i].term.pred == 'deontic-conflict'
            and engine.beliefs[i].truth[0] >= 0.5]
