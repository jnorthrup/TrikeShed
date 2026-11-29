"""From Stanza operator candidates to NAL source rules, and from a plain fact file to leaf beliefs.

Source rules (one per operator in operators.jsonl; each keeps its quote, offsets and construction):
  IMPLIES  (if)       <A ==> C>
  UNLESS              <(--, X) ==> C>              C holds unless X
  CAUSES / because    <cause ==> effect>           nominal operands stay nominals
  OBLIGATION, COMMITMENT, REQUIREMENT, PROHIBITION
                      <(--, act) ==> breach(party, act)>      a norm is a duty; the rule says what failing it is
  NO-LIABILITY        <effect resulting from cause ==> (--, liable(party))>   only when the same sentence names the cause
Truth of a source rule: f = 1, c = the operator's deterministic weight (base x resolved/required roles). That is
a stated structural weight, not a probability; the proof prints it as such. An operator that no rule above reads is
counted and reported, never dropped silently.

Fact file (one fact per line, `#` comments):
    + event pay user fee            an event holds         (`_` leaves a slot unresolved)
    - event register user _         an event is stated not to hold
    + nom delays in processing transactions
    + event withdraw user bitcoin @0.8        confidence (default 0.9)
    ? event liable coinbase loss    a query
"""
from __future__ import annotations

import json
import os
import re
from typing import Dict, List, Optional, Tuple

from .lex import Aliases, head, nominal, stem
from .nal import Conj, Deon, Event, Imp, Neg, Nom, WILD

NORM_DUTY = {'OBLIGATION', 'COMMITMENT', 'REQUIREMENT', 'PROHIBITION'}
FACT_C = 0.9


def _txt(text, op):
    return text.get(op['source'], '') if isinstance(text, dict) else text


POWER_ACTS_STEMS = {stem(x) for x in ('amend', 'modify', 'terminate', 'suspend', 'refuse', 'remove', 'revoke', 'cancel',
                                       'close', 'waive', 'assign', 'withdraw', 'rescind', 'reform', 'delegate',
                                       'appoint', 'void', 'avoid', 'ratify')}
NO_PERMISSION_ACT = {stem(x) for x in ('have', 'be', 'continue', 'reserve', 'need', 'elect')}


def _party(op, aliases):
    subs = op['operands'][0].get('subjects') or []
    return aliases.canon(head(subs[0], aliases)) if subs else WILD


def _event(p: dict, aliases: Aliases):
    """A clause operand as an Event, negated when the clause is."""
    pred = p.get('predicate')
    if not pred:
        return None
    subs, objs = p.get('subjects') or [], p.get('objects') or []
    s = head(subs[0], aliases) if subs else WILD
    o = head(objs[0], aliases) if objs else WILD
    ev = Event(stem(pred), s, o)
    return Neg(ev) if p.get('negated') else ev


def _term(p: dict, aliases: Aliases, marker: str = ''):
    if p.get('kind') == 'clause':
        return _event(p, aliases)
    if p.get('kind') == 'nominal':
        n = nominal(p['quote'])
        return Nom(tuple(sorted(set(n.words) | ({marker} if marker else set())))) if n.words else None
    return None


def _alternatives(quote: str) -> List[str]:
    """A coordinated nominal ('A, B, or C') is three causes, each sufficient: split it."""
    parts = re.split(r',\s*(?:or\s+)?|\s+or\s+', quote)
    return [p.strip() for p in parts if p.strip()] or [quote]


# A duty whose clause carries a restriction says more than <act> does: the engine cannot test it, so it is not read.
RESTRICTED = re.compile(r'\b(only|solely|except|unless|not|never|without)\b', re.I)


def _unresolved(term) -> bool:
    """An antecedent event with both slots open matches any event of that verb: not a rule, a hole."""
    ante = term.a if isinstance(term, Imp) else None
    if ante is None:
        return False
    parts = ante.ts if isinstance(ante, Conj) else (ante,)
    for p in parts:
        p = p.t if isinstance(p, Neg) else p
        if isinstance(p, Event) and p.subj == WILD and p.obj == WILD:
            return True
    return False


def _operand(op, role):
    for p in op['operands']:
        if p['role'] == role:
            return p
    return None


def load_rules(operators_path: str, engine, text=None, deontic: bool = True, source_kinds: Optional[dict] = None,
               allow=('agreement', 'statute')) -> dict:
    """Add one source rule per readable operator to `engine`. Returns counts and the list of skipped operators."""
    al = engine.aliases
    paths = operators_path if isinstance(operators_path, (list, tuple)) else [operators_path]
    ops = []
    for pth in paths:
        with open(pth, encoding='utf-8') as fh:
            ops += [json.loads(l) for l in fh if l.strip()]
    by_sentence: Dict[Tuple[str, int], List[dict]] = {}
    for o in ops:
        by_sentence.setdefault((o['source'], o['sentence']), []).append(o)
    source_kinds = source_kinds or {}
    stats = {'operators': len(ops), 'rules': 0, 'byKind': {}, 'skipped': [], 'bySource': {}, 'notAllowed': 0}

    seen_terms = {}

    def add(op, term, kind, note='', suffix=''):
        key = (op['source'], op['sentence'], str(term))
        if key in seen_terms:                      # a second operator over the same sentence is the same evidence
            stats['merged'] = stats.get('merged', 0) + 1
            return
        seen_terms[key] = op['id']
        if _unresolved(term):
            raise ValueError('a clause with neither subject nor object resolved')
        c = op['weights']['deterministic']['value']
        src = {'id': op['id'] + suffix + ':' + op['source'], 'source': op['source'], 'operator': op['id'],
               'op': op['operator'], 'construction': op['construction'], 'begin': op['sentenceBegin'],
               'end': op['sentenceEnd'], 'sentence': (_txt(text, op)[op['sentenceBegin']:op['sentenceEnd']] if text else ''),
               'quote': op['articulation'], 'weight': c, 'unresolved': op.get('unresolved', []), 'kind': kind,
               'note': note}
        engine.assert_(term, (1.0, max(0.05, min(c, 0.99))), 'source', src)
        stats['rules'] += 1
        stats['bySource'][op['source']] = stats['bySource'].get(op['source'], 0) + 1
        stats['byKind'][kind] = stats['byKind'].get(kind, 0) + 1

    for op in ops:
        name, cls = op['operator'], op['class']
        if source_kinds.get(op['source'], 'agreement') not in allow:
            stats['notAllowed'] += 1
            continue
        try:
            if name == 'IMPLIES':
                a, c = _term(_operand(op, 'antecedent'), al), _term(_operand(op, 'consequent'), al)
                if a is None or c is None:
                    raise ValueError('operand not an event or nominal')
                add(op, Imp(a, c, 'implication'), 'implies')
            elif name == 'UNLESS':
                x, c = _term(_operand(op, 'exception'), al), _term(_operand(op, 'consequent'), al)
                if x is None or c is None:
                    raise ValueError('operand not an event or nominal')
                add(op, Imp(Neg(x), c, 'exception'), 'unless')
            elif name == 'CAUSES':
                role = 'cause' if _operand(op, 'cause') else 'reason'
                eff = _operand(op, 'effect')
                excused = any(o['operator'] == 'NO-LIABILITY' for o in by_sentence[(op['source'], op['sentence'])])
                c = _term(eff, al, marker='@res' if excused else '')
                cp = _operand(op, role)
                if c is None or cp is None:
                    raise ValueError('operand not an event or nominal')
                alts = _alternatives(cp['quote']) if cp.get('kind') == 'nominal' else [None]
                for k, alt in enumerate(alts):
                    a = nominal(alt) if alt else _term(cp, al)
                    if a is None or not getattr(a, 'words', True):
                        continue
                    add(op, Imp(a, c, 'cause'), 'causes', note=f'alternative {k + 1} of {len(alts)}' if alt else '',
                        suffix=f'#{k}')
            elif name in NORM_DUTY and cls == 'modal':
                p = op['operands'][0]
                if not p.get('predicate') or p.get('predicate') in ('responsible', 'need', 'require'):
                    raise ValueError('duty without an act the engine can test')
                if name != 'PROHIBITION' and RESTRICTED.search(p['quote']):
                    raise ValueError('duty clause carries a restriction the term cannot hold')
                party = _party(op, al)
                if not al.is_party(party):
                    raise ValueError('bearer is not a party of the document')
                act = Event(stem(p['predicate']), party, head((p.get('objects') or [''])[0], al)
                            if p.get('objects') else WILD)
                if deontic:
                    add(op, Deon('F' if name == 'PROHIBITION' else 'O', act), 'deontic')
                else:
                    breach = Event('breach', party, stem(p['predicate']))
                    add(op, Imp(act if name == 'PROHIBITION' else Neg(act), breach, 'duty'), 'duty')
            elif name == 'PERMISSION' and cls == 'modal' and deontic:
                p = op['operands'][0]
                party = _party(op, al)
                if not p.get('predicate') or not al.is_party(party) or p.get('passive'):
                    raise ValueError('permission without a party bearer and an active act')
                if stem(p['predicate']) in NO_PERMISSION_ACT:
                    raise ValueError('modal complement, not a permitted act')
                act = Event(stem(p['predicate']), party, head((p.get('objects') or [''])[0], al)
                            if p.get('objects') else WILD)
                add(op, Deon('W' if stem(p['predicate']) in POWER_ACTS_STEMS else 'P', act), 'deontic')
            elif name == 'NO-LIABILITY':
                party = _party(op, al)
                causes = [o for o in by_sentence[(op['source'], op['sentence'])] if o['operator'] == 'CAUSES']
                if not causes:
                    raise ValueError('no cause stated in the same sentence')
                for cz in causes[:1]:
                    eff = _term(_operand(cz, 'effect'), al, marker='@res')
                    if eff is None:
                        raise ValueError('effect not a nominal')
                    liable = Event('liable', party, head(' '.join(w for w in eff.words if not w.startswith('@')),
                                                         al) if isinstance(eff, Nom) else WILD)
                    add(op, Imp(eff, Neg(liable), 'exculpation'), 'no-liability', suffix='#x')
                    if deontic:
                        add(op, Deon('I', liable), 'deontic', suffix='#I')
            else:
                stats['skipped'].append({'id': op['id'], 'operator': name, 'why': 'no rule form for this operator'})
        except (ValueError, KeyError, TypeError) as e:
            stats['skipped'].append({'id': op['id'], 'operator': name, 'why': str(e)})
    return stats


def _parse_term(kind: str, rest: List[str], al: Aliases):
    if kind == 'event':
        pred = stem(rest[0])
        s = al.canon(rest[1]) if len(rest) > 1 and rest[1] != WILD else WILD
        o = (al.canon(rest[2]) if rest[2] != WILD else WILD) if len(rest) > 2 else WILD
        if len(rest) > 2 and rest[2] != WILD and not al.is_party(rest[2]):
            o = stem(rest[2])
        return Event(pred, s, o)
    if kind == 'nom':
        return nominal(' '.join(rest))
    raise ValueError(f'unknown term kind {kind!r}')


def _tail(rest: List[str]):
    """Strip `@c` (confidence) and `t=N` (time) from the end of a line's tokens."""
    conf, t = FACT_C, None
    while rest and (rest[-1].startswith('@') or rest[-1].startswith('t=')):
        tok = rest.pop()
        if tok.startswith('@'):
            conf = float(tok[1:])
        else:
            t = float(tok[2:])
    return rest, conf, t


def parse_facts(path: str, al: Aliases):
    """Returns (facts, queries). A fact is a dict: kind fact|link, sign, term (a link's term is an Imp), conf, t, line,
    text. A query is a dict: qkind holds|why|liable|deon, term or party/act, line, text."""
    facts, queries = [], []
    for n, raw in enumerate(open(path, encoding='utf-8'), 1):
        line = raw.split('#', 1)[0].strip()
        if not line:
            continue
        sign, rest = line[0], line[1:].split()
        if sign not in '+-?>' or len(rest) < 2:
            raise SystemExit(f'{path}:{n}: expected "+|-|?|> ..."; got {raw.strip()!r}')
        rest, conf, t = _tail(rest)
        base = {'line': n, 'text': raw.strip()}
        if sign == '>':                                  # an alleged causal link: <cause term> => <effect term>
            if '=>' not in rest:
                raise SystemExit(f'{path}:{n}: a link needs "=>"')
            k = rest.index('=>')
            a, c = rest[:k], rest[k + 1:]
            facts.append({**base, 'kind': 'link', 'sign': '+', 'conf': conf, 't': t,
                          'term': Imp(_parse_term(a[0], a[1:], al), _parse_term(c[0], c[1:], al), 'cause')})
        elif sign == '?':
            if rest[0] == 'why':
                queries.append({**base, 'qkind': 'why', 'term': _parse_term(rest[1], rest[2:], al)})
            elif rest[0] == 'liable':
                phrase = ' '.join(rest[3:])
                queries.append({**base, 'qkind': 'liable', 'party': al.canon(rest[1]),
                                'term': _parse_term(rest[2], rest[3:], al), 'phrase': phrase})
            elif rest[0] == 'deon':
                queries.append({**base, 'qkind': 'deon', 'party': al.canon(rest[1]), 'act': rest[2]})
            else:
                queries.append({**base, 'qkind': 'holds', 'term': _parse_term(rest[0], rest[1:], al)})
        else:
            facts.append({**base, 'kind': 'fact', 'sign': sign, 'conf': conf, 't': t,
                          'term': _parse_term(rest[0], rest[1:], al)})
    return facts, queries


def load_facts(path: str, engine, exclude=frozenset(), parsed=None) -> list:
    """Assert the facts of the file (but not the lines in `exclude`); return the queries."""
    facts, queries = parsed if parsed is not None else parse_facts(path, engine.aliases)
    for f in facts:
        if f['line'] in exclude:
            continue
        src = {'id': f'fact:{f["line"]}', 'line': f['line'], 'text': f['text'], 't': f['t'], 'kind': f['kind']}
        engine.assert_(f['term'], (1.0 if f['sign'] == '+' else 0.0, f['conf']), 'fact', src)
    return queries
