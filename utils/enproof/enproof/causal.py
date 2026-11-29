"""Proving causality over the standing proof: association, precedence, but-for, NESS, preemption.

A causal claim "C caused E" is not one inference. Here it is five checks, each stated and each re-runnable:

  1. LINK         a causal rule connects C to E: read from the corpus (a CAUSES sentence) or alleged in the case
                  file (`> ... => ...`). Without a link there is no claim, only a correlation of facts.
  2. SUPPORT      E is derived (SUPPORTED) and C is a fact in its proof.
  3. PRECEDENCE   the time of C is before the time of E (facts carry `t=`). Unknown times are reported as unknown,
                  never assumed.
  4. BUT-FOR      the counterfactual: build a fresh Rete network from the same corpus and the same facts minus C,
                  and ask again. If E is no longer derived, C is a but-for cause. (Exact, since the network has no
                  retraction: a counterfactual is a new run.)
  5. NESS         if E is still derived without C (another sufficient set: overdetermination, preemption), C is
                  tested as a Necessary Element of a Sufficient Set: a minimal subset of the facts that derives E
                  and contains C. A cause that is NESS but not but-for is reported as such, with the competing set.

Verdicts: CAUSE (links, supported, precedes or time unknown, but-for), CONTRIBUTING (NESS only: overdetermined),
NOT-CAUSE (E derived without C and C is in no minimal sufficient set), NO-EFFECT (E not derived),
TEMPORAL-FAIL (the link holds but C is not before E). Nothing here is legal causation: proximate cause,
foreseeability and scope of the rule are not decided.
"""
from __future__ import annotations

import itertools
from dataclasses import dataclass, field
from typing import Callable, Dict, List, Optional, Set

from . import nal
from .lex import match
from .nal import Imp


@dataclass
class CausalResult:
    effect: object
    verdict: str
    effect_belief: object = None
    causes: List[dict] = field(default_factory=list)
    links: List[object] = field(default_factory=list)
    notes: List[str] = field(default_factory=list)
    chain: List[str] = field(default_factory=list)


class Case:
    """The corpus and the case, rebuildable: `build(exclude)` makes a fresh engine without the given fact lines."""

    def __init__(self, make_engine: Callable[[], object], load_corpus: Callable[[object], None], parsed):
        self.make_engine, self.load_corpus, self.parsed = make_engine, load_corpus, parsed

    def build(self, exclude=(), only: Optional[Set[int]] = None):
        from .corpus import load_facts
        e = self.make_engine()
        self.load_corpus(e)
        facts, queries = self.parsed
        keep = [f for f in facts if f['line'] not in exclude and (only is None or f['line'] in only)]
        load_facts('', e, parsed=(keep, queries))
        e.run()
        return e


def _fact_leaves(e, b) -> List[int]:
    """Line numbers of the case facts in the proof of b."""
    out, seen = set(), set()

    def walk(x):
        if x.id in seen:
            return
        seen.add(x.id)
        if x.rule == 'fact' and x.src:
            out.add(x.src['line'])
        for p in x.premises:
            walk(e.beliefs[p])
    walk(b)
    return sorted(out)


def _derives(e, term) -> Optional[object]:
    a = e.ask(term)
    return a.belief if a.verdict == 'SUPPORTED' else None


def _time_of(case: Case, line: int) -> Optional[float]:
    for f in case.parsed[0]:
        if f['line'] == line:
            return f['t']
    return None


def _links_into(e, effect_term) -> list:
    """Causal rules (corpus or alleged) whose consequent matches the effect."""
    out = []
    for i in e.current.values():
        b = e.beliefs[i]
        if isinstance(b.term, Imp) and b.term.kind == 'cause':
            if match(b.term.c, effect_term, e.aliases) is not None or match(effect_term, b.term.c, e.aliases) is not None:
                out.append(b)
    return out


def prove_cause(case: Case, effect_term, max_set: int = 3, max_facts: int = 14) -> CausalResult:
    probe = case.build()
    # facts that merely observe the effect are the thing to explain, not candidate causes: leave them out
    obs = frozenset(f['line'] for f in case.parsed[0]
                    if f['kind'] == 'fact' and f['sign'] == '+' and match(effect_term, f['term'], probe.aliases) is not None)
    case.observed = obs
    e = case.build(exclude=obs)
    eb = _derives(e, effect_term)
    res = CausalResult(effect_term, 'NO-EFFECT', eb)
    res.links = _links_into(e, effect_term)
    if eb is None:
        res.notes.append('the effect is not derived from the corpus and the facts other than its own observation; '
                         'there is nothing to attribute')
        return res
    leaves = _fact_leaves(e, eb)
    facts_by_line = {f['line']: f for f in case.parsed[0]}
    # the effect's own observed time, if the case file states the effect as a fact
    t_eff = None
    for ln in obs:
        if facts_by_line[ln]['t'] is not None:
            t_eff = facts_by_line[ln]['t']
    all_lines = sorted(ln for ln, f in facts_by_line.items()
                       if f['kind'] in ('fact', 'link') and f['sign'] == '+' and ln not in obs)
    relevant = [ln for ln in all_lines if ln in leaves or len(all_lines) <= max_facts]
    verdicts = []
    for ln in leaves:
        f = facts_by_line[ln]
        if f['sign'] != '+' and f['kind'] != 'link':
            continue
        entry = {'line': ln, 'text': f['text'], 'kind': f['kind']}
        if f['kind'] == 'link':
            entry['role'] = 'alleged link (the claim itself)'
            res.causes.append(entry)
            continue
        e2 = case.build(exclude=set(obs) | {ln})
        alt = _derives(e2, effect_term)
        entry['but_for'] = alt is None
        t = f['t']
        entry['time'] = t
        if t is not None and t_eff is not None:
            entry['precedes'] = t < t_eff
        else:
            entry['precedes'] = None
        if alt is not None:
            entry['without_it'] = f'still derived: {alt.term} {nal.fmt(alt.truth)}; leaves {_fact_leaves(e2, alt)}'
            ness = None
            pool = [x for x in relevant if x != ln][:max_facts - 1]
            for r in range(0, max_set):
                for sub in itertools.combinations(pool, r):
                    S = set(sub) | {ln}
                    if _derives(case.build(exclude=obs, only=_with_links(S, facts_by_line)), effect_term) is None:
                        continue
                    if any(_derives(case.build(exclude=obs, only=_with_links(S - {x}, facts_by_line)), effect_term) for x in S):
                        continue                                  # not minimal
                    ness = sorted(S)
                    break
                if ness:
                    break
            entry['ness_set'] = ness
        res.causes.append(entry)
    cs = [c for c in res.causes if c['kind'] == 'fact']
    if not cs:
        res.verdict, res.notes = 'NOT-CAUSE', ['no case fact is in the proof of the effect']
        return res
    if any(c.get('precedes') is False and c.get('but_for') for c in cs):
        res.verdict = 'TEMPORAL-FAIL'
    elif any(c.get('but_for') for c in cs):
        res.verdict = 'CAUSE'
    elif any(c.get('ness_set') for c in cs):
        res.verdict = 'CONTRIBUTING'
    else:
        res.verdict = 'NOT-CAUSE'
    if not res.links:
        res.notes.append('no causal rule connects these to the effect: the dependence is through non-causal rules '
                         '(implication, duty, exculpation), so this is derivational, not causal, dependence')
    res.chain = _chain(e, eb)
    for c in cs:
        if c.get('precedes') is None:
            res.notes.append(f'time unknown for case line {c["line"]} or for the effect: precedence is not checked')
            break
    return res


def _with_links(lines: Set[int], facts_by_line) -> Set[int]:
    """A subset of facts always keeps the alleged links (they are the claim, not evidence)."""
    return set(lines) | {ln for ln, f in facts_by_line.items() if f['kind'] == 'link'}


def _chain(e, b) -> List[str]:
    """The causal rules used, in order from the facts to the effect."""
    out, seen = [], set()

    def walk(x):
        if x.id in seen:
            return
        seen.add(x.id)
        for p in x.premises:
            walk(e.beliefs[p])
        if x.rule in ('source', 'fact') and isinstance(x.term, Imp) and x.term.kind == 'cause':
            out.append(f'{x.term} ({"alleged, line " + str(x.src["line"]) if x.rule == "fact" else "corpus " + x.src["operator"]})')
    walk(b)
    return out


def render(res: CausalResult) -> str:
    L = [f'CAUSAL QUERY why {res.effect}', f'  verdict: {res.verdict}']
    if res.effect_belief is not None:
        L.append(f'  effect derived: {res.effect_belief.term} {nal.fmt(res.effect_belief.truth)}')
    for n, l in enumerate(res.links, 1):
        src = l.src or {}
        where = f'alleged, case line {src["line"]}' if l.rule == 'fact' else f'corpus {src.get("operator")}'
        L.append(f'  link {n}: {l.term}  [{where}]')
    if res.chain:
        L.append('  causal chain used: ' + '  ->  '.join(res.chain))
    for c in res.causes:
        if c['kind'] == 'link':
            L.append(f'  line {c["line"]}: {c["text"]}  ({c["role"]})')
            continue
        bits = ['but-for: ' + ('YES, without it the effect is not derived' if c['but_for'] else 'NO')]
        if c.get('precedes') is not None:
            bits.append('precedes the effect' if c['precedes'] else 'DOES NOT precede the effect')
        L.append(f'  line {c["line"]}: {c["text"]}')
        L.append('      ' + '; '.join(bits))
        if not c['but_for']:
            L.append(f'      {c["without_it"]}')
            L.append('      NESS: ' + (f'necessary element of the minimal sufficient set of lines {c["ness_set"]}'
                                      if c.get('ness_set') else 'in no minimal sufficient set found (size <= 3)'))
    for n in res.notes:
        L.append('  note: ' + n)
    return '\n'.join(L)
