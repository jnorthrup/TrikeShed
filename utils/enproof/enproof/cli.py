"""Proof rendering and the command line.

    python -m enproof OPERATORS.jsonl FACTS.txt [--text TEXT] [--weak] [--naive] [--rules] [--no-deontic] [--stats]

Queries in the fact file:
    ? event|nom ...                holds?              verdict + proof tree
    ? why event|nom ...            caused?             link, precedence, but-for, NESS (causal.py)
    ? liable PARTY event|nom ...   liable for it?      breach + cause + exculpation, assembled from the above
    ? deon PARTY ACT               deontic standing    statuses the corpus gives the party for the act
"""
from __future__ import annotations

import argparse
import json
import sys

from . import causal, deontic, nal
from . import authority
from .corpus import load_rules, parse_facts
from .engine import Belief, Engine
from .lex import Aliases, stem
from .nal import Event
from .rete import ReteEngine


def render(e: Engine, b: Belief, indent: int = 0, seen=None, out=None) -> list:
    out = [] if out is None else out
    seen = set() if seen is None else seen
    pad = '  ' * indent
    head = f'{pad}#{b.id} {b.term} {nal.fmt(b.truth)}'
    if b.rule == 'source':
        s = b.src
        out.append(f'{head}  [SOURCE {s["op"]} {s["operator"]} {s["construction"]}, weight {s["weight"]:.2f}]')
        out.append(f'{pad}    "{" ".join(s["quote"].split())[:200]}"')
        out.append(f'{pad}    sentence {s["begin"]}:{s["end"]} of {s["source"]}'
                   + (f'; unresolved: {", ".join(s["unresolved"])}' if s['unresolved'] else ''))
    elif b.rule == 'authority':
        s = b.src
        out.append(f'{head}  [AUTHORITY {s["operator"]} ({s["construction"]}), weight {s["weight"]:.2f}]')
        out.append(f'{pad}    "{s["quote"][:200]}"')
        out.append(f'{pad}    {s["source"]} chars {s["begin"]}:{s["end"]}; reading: {s["note"]}')
    elif b.rule == 'doctrine':
        out.append(f'{head}  [DOCTRINE {b.src["operator"]}, weight {b.src["weight"]:.2f}]')
        out.append(f'{pad}    {b.src["quote"]}')
    elif b.rule == 'fact':
        kind = 'ALLEGED LINK' if b.src.get('kind') == 'link' else 'FACT'
        out.append(f'{head}  [{kind} line {b.src["line"]}: {b.src["text"]}]')
    else:
        extra = f' match {b.quality:.2f}' if b.quality < 1 else ''
        extra += f' ({b.note})' if b.note else ''
        out.append(f'{head}  [{b.rule.upper()}{extra}{", WEAK" if b.weak else ""}]')
        if b.id in seen:
            out.append(f'{pad}  (shown above)')
            return out
        seen.add(b.id)
        for p in b.premises:
            render(e, e.beliefs[p], indent + 1, seen, out)
    return out


def answer_text(e: Engine, a, texts=None) -> str:
    lines = [f'QUERY {a.query}', f'  verdict: {a.verdict}']
    if a.belief:
        lines.append(f'  truth {nal.fmt(a.belief.truth)}, expectation {nal.expectation(a.belief.truth):.2f}')
        lines.append('  proof:')
        lines += ['    ' + x for x in render(e, a.belief)]
        problems = e.check(a.belief, texts)
        lines.append(f'  audit: {"every step re-derived from its premises" if not problems else "; ".join(problems)}')
    for o in a.others[:2]:
        lines.append(f'  also holds (lower standing): {o.term} {nal.fmt(o.truth)}')
    if a.suggested:
        lines.append('  weak suggestions (not proofs):')
        for w in a.suggested[:3]:
            lines.append(f'    {w.term} {nal.fmt(w.truth)} by {w.rule}')
    if a.verdict == 'NO-PROOF':
        lines.append('  no rule from the corpus concludes this from the facts given.')
        for g in a.gaps[:5]:
            lines.append(f'  a rule that would: #{g["rule"]} {g["term"]}')
            lines.append(f'      "{" ".join(g["quote"].split())[:160]}"')
            lines.append(f'      missing facts: {", ".join(g["missing"]) or "(none; blocked by a conflict)"}')
    return '\n'.join(lines)


def liable_text(case, e, q, texts) -> str:
    """Liability = harm derived + a breach by the party + a causal route to the harm + no exculpation firing.
    Each part is its own query, so each prints its own proof."""
    party, harm = q['party'], q['term']
    L = [f'LIABILITY QUERY {party} for {harm}']
    h = e.ask(harm)
    L.append(f'  1 harm: {h.verdict}' + (f' {nal.fmt(h.belief.truth)}' if h.belief else ''))
    breaches = [e.beliefs[i] for i in e.current.values()
                if isinstance(e.beliefs[i].term, Event) and e.beliefs[i].term.pred == 'breach'
                and e.aliases.canon(e.beliefs[i].term.subj) == party and e.beliefs[i].truth[0] >= 0.5]
    L.append(f'  2 breach by {party}: ' + ('; '.join(f'{b.term} {nal.fmt(b.truth)}' for b in breaches) or 'none derived'))
    ex = e.ask(Event('liable', party, stem(q['phrase'].split()[-1]) if q['phrase'] else nal.WILD))
    excused = ex.belief is not None and ex.verdict == 'REFUTED'
    if excused:
        L.append(f'  3 exculpation: the corpus says not liable ({nal.fmt(ex.belief.truth)}):')
        L += ['      ' + x for x in render(e, ex.belief)]
    else:
        L.append('  3 exculpation: none fires from these facts')
    cr = causal.prove_cause(case, harm)
    L.append(f'  4 cause of the harm: {cr.verdict}')
    verdict = ('EXCULPATED' if excused
               else 'LIABILITY-SUPPORTED' if h.verdict == 'SUPPORTED' and breaches and cr.verdict in ('CAUSE', 'CONTRIBUTING')
               else 'NOT-SHOWN')
    L.insert(1, f'  verdict: {verdict}  (a structural reading of the text, not a legal conclusion)')
    L.append('  ' + causal.render(cr).replace('\n', '\n  '))
    return '\n'.join(L)


def main(argv=None):
    ap = argparse.ArgumentParser(prog='enproof')
    ap.add_argument('operators')
    ap.add_argument('facts')
    ap.add_argument('--text')
    ap.add_argument('--manifest', help='comma list of Stanza manifests: texts for the audit, kinds of the sources')
    ap.add_argument('--authority', action='store_true', help='load the cited common-law and equity authorities')
    ap.add_argument('--opinions', action='store_true', help='also read rules from the operators of opinions (noisy)')
    ap.add_argument('--weak', action='store_true')
    ap.add_argument('--naive', action='store_true', help='use the scanning engine instead of Rete')
    ap.add_argument('--no-deontic', action='store_true', help='read duties as breach rules, not deontic statuses')
    ap.add_argument('--rules', action='store_true')
    ap.add_argument('--stats', action='store_true')
    ap.add_argument('--json')
    a = ap.parse_args(argv)
    text, kinds, texts_by_src = None, {}, {}
    if a.text:
        text = open(a.text, encoding='utf-8').read()
    for mf in filter(None, (a.manifest or '').split(',')):
        for src in json.load(open(mf, encoding='utf-8'))['sources']:
            texts_by_src[src['id']] = open(src['text'], encoding='utf-8').read()
            kinds[src['id']] = 'statute' if src.get('kind') == 'statute' else \
                'opinion' if src.get('kind') == 'opinion' else 'agreement'
    if texts_by_src:
        text = texts_by_src
    operators = a.operators.split(',')
    deon = not a.no_deontic and not a.naive      # the naive engine has no variables, so no doctrine
    Eng = Engine if a.naive else ReteEngine
    stats_box = {}

    def make():
        return Eng(weak=a.weak)

    def corpus(e):
        allow = ('agreement', 'statute', 'opinion') if a.opinions else ('agreement', 'statute')
        stats_box['st'] = load_rules(operators, e, text, deontic=deon, source_kinds=kinds, allow=allow)
        if deon:
            deontic.load_doctrine(e)
        if a.authority:
            stats_box['auth'] = authority.load_authorities(e, texts_by_src)

    parsed = parse_facts(a.facts, Aliases())
    case = causal.Case(make, corpus, parsed)
    e = case.build()
    st = stats_box['st']
    print(f'corpus: {st["operators"]} operators, {st["rules"]} source rules {st["byKind"]}, '
          f'{len(st["skipped"])} not read as rules, {st.get("merged", 0)} duplicate readings merged')
    print(f'engine: {"naive scan" if a.naive else "Rete"}; deontic doctrine: {"on" if deon else "off"}')
    if st.get('notAllowed'):
        print(f'  {st["notAllowed"]} operators of sources outside the allowed kinds were not read')
    if st.get('bySource'):
        print('  rules by source: ' + ', '.join(f'{k} {v}' for k, v in sorted(st['bySource'].items())))
    if 'auth' in stats_box:
        au = stats_box['auth']
        print(f'authorities: {au["loaded"]} loaded {au["byBranch"]}, {au["axioms"]} system axioms, {len(au["refused"])} refused')
        for r in au['refused']:
            print(f'  REFUSED {r["id"]}: {r["why"]}')
    if a.rules:
        for b in e.beliefs.values():
            if b.rule == 'source':
                print(f'  #{b.id} {b.term} {nal.fmt(b.truth)}  [{b.src["kind"]}] {" ".join(b.src["quote"].split())[:110]}')
    if deon:
        print(deontic.status_table(e))
        cf = deontic.conflicts(e)
        print(f'deontic conflicts within the corpus: {len(cf)}')
        for c in cf:
            print('  ' + '\n  '.join(render(e, c)))
    texts = texts_by_src or ({b.src['source']: text for b in e.beliefs.values() if b.rule == 'source' and b.src} if text else None)
    out = []
    for q in parsed[1]:
        print()
        qk = q['qkind']
        if qk == 'holds':
            ans = e.ask(q['term'])
            print(answer_text(e, ans, texts))
            out.append({'query': q['text'], 'verdict': ans.verdict,
                        'truth': ans.belief.truth if ans.belief else None})
        elif qk == 'why':
            r = causal.prove_cause(case, q['term'])
            print(causal.render(r))
            out.append({'query': q['text'], 'verdict': r.verdict})
        elif qk == 'liable':
            print(liable_text(case, e, q, texts))
            out.append({'query': q['text']})
        elif qk == 'deon':
            rows = deontic.status_of(e, q['party'], q['act'])
            print(f'DEONTIC QUERY {q["party"]} {q["act"]}: {len(rows)} status(es) in the corpus')
            for b in rows:
                if b.rule in ('source', 'authority'):
                    print(f'  {b.term.mod} {deontic.MOD_NAMES[b.term.mod]}: "{" ".join(b.src["quote"].split())[:140]}"  '
                          f'weight {b.src["weight"]:.2f} @{b.src["begin"]}')
                else:
                    print(f'  {b.term.mod} {deontic.MOD_NAMES[b.term.mod]} (derived {nal.fmt(b.truth)}):')
                    print('      ' + '\n      '.join(render(e, b)))
            out.append({'query': q['text'], 'statuses': len(rows)})
    if a.stats and hasattr(e, 'stats'):
        print('\nrete:', json.dumps(e.stats()))
    if a.json:
        json.dump({'rules': st, 'answers': out}, open(a.json, 'w'), indent=1, default=str)
    return 0


if __name__ == '__main__':
    sys.exit(main())
