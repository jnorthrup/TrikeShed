"""The prover: forward chaining over NAL beliefs, with every belief carrying the proof that made it.

A belief is a term, a truth value, a stamp (the set of leaf ids its evidence came from) and a derivation: the
rule and the premise beliefs. Leaves are either a source rule lifted from the corpus (with its quote, offsets
and construction) or a fact the user asserted. Nothing is derived without a rule from `nal.py`, and
`check()` re-derives every truth value from its premises, so a proof can be audited without trusting the engine.

Rules (strong rules always on, weak rules on request):
  conditional deduction   <A ==> C>, A            |- C                      (strong)
  conjunction             A, B                    |- (&&, A, B)             (strong; intersection)
  negation                A %f%                   |- (--, A) %1-f%          (strong; a view of the same evidence)
  syllogistic deduction   <S --> M>, <M --> P>    |- <S --> P>              (strong)
  revision                T %f1% , T %f2%         |- T                      (disjoint stamps only)
  conditional abduction   <A ==> C>, C            |- A                      (weak, `weak=True`)
  induction / abduction   <M --> P>, <M --> S>    |- <S --> P>              (weak)
Overlapping stamps are never added: the same evidence is not counted twice; the more confident one stands.
"""
from __future__ import annotations

import hashlib
import itertools
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Tuple

from . import nal
from .lex import Aliases, has_wild, match, subst
from .nal import Atom, Conj, Event, Imp, Inh, Neg, Nom, Truth

STRONG = {'deduction', 'intersection', 'negation', 'revision', 'syllogism'}


@dataclass
class Belief:
    id: int
    term: object
    truth: Truth
    stamp: frozenset
    rule: str                       # 'source' | 'fact' | 'doctrine' | 'authority' | a rule name
    premises: Tuple[int, ...] = ()
    quality: float = 1.0            # match quality folded into the confidence of this step
    src: Optional[dict] = None      # leaves: where it came from
    weak: bool = False              # derived through a weak rule
    flip: bool = False              # the derivation concluded (--, term); stored as term with f inverted
    note: str = ''

    def cid(self) -> str:
        body = '|'.join([self.rule, str(self.term), '%.6f;%.6f' % self.truth, '%.6f' % self.quality,
                         ','.join(sorted(str(s) for s in self.stamp)) if self.rule in ('source', 'fact', 'doctrine', 'authority') else '',
                         ','.join(str(p) for p in self.premises)])
        return hashlib.sha256(body.encode('utf-8')).hexdigest()


@dataclass
class Answer:
    query: object
    belief: Optional[Belief]
    verdict: str                    # SUPPORTED | REFUTED | UNDECIDED | NO-PROOF
    others: List[Belief] = field(default_factory=list)
    suggested: List[Belief] = field(default_factory=list)      # weak derivations (abduction, induction)
    gaps: List[dict] = field(default_factory=list)             # rules that would conclude it, with what is missing


class Engine:
    def __init__(self, aliases: Optional[Aliases] = None, weak: bool = False, min_c: float = 0.02,
                 max_beliefs: int = 20000, max_rounds: int = 12):
        self.aliases = aliases or Aliases()
        self.weak = weak
        self.min_c = min_c
        self.max_beliefs = max_beliefs
        self.max_rounds = max_rounds
        self.beliefs: Dict[int, Belief] = {}
        self.current: Dict[object, int] = {}        # term -> id of the standing belief
        self.views: Dict[object, int] = {}          # (--, E) views of standing beliefs
        self._seen = set()
        self._next = 1
        self.rounds = 0

    # ---- leaves ----
    def _new(self, **kw) -> Belief:
        b = Belief(id=self._next, **kw)
        self._next += 1
        self.beliefs[b.id] = b
        return b

    def assert_(self, term, truth: Truth, rule: str, src: dict) -> Belief:
        """A leaf: a source rule or a fact. A top-level negation is stored as its positive term, f inverted."""
        while isinstance(term, Neg):
            term, truth = term.t, nal.negation(truth)
        leaf_id = src.get('id') or f'{rule}:{self._next}'
        b = self._new(term=term, truth=truth, stamp=frozenset([leaf_id]), rule=rule, src=src)
        self._store(b)
        return b

    # ---- the belief table ----
    def _store(self, b: Belief) -> bool:
        """Install b as the standing belief for its term, revising when the stamps are disjoint."""
        old = self.beliefs.get(self.current.get(b.term, -1))
        if old is None:
            self.current[b.term] = b.id
            return True
        if old.stamp & b.stamp:
            if b.truth[1] > old.truth[1] + 1e-9 and b.stamp >= old.stamp:
                self.current[b.term] = b.id
                return True
            return False
        t = nal.revision(old.truth, b.truth)
        r = self._new(term=b.term, truth=t, stamp=old.stamp | b.stamp, rule='revision', premises=(old.id, b.id),
                      weak=old.weak or b.weak)
        self.current[b.term] = r.id
        return True

    def _derive(self, term, truth, rule, premises, stamp, quality=1.0, weak=False, note='') -> Optional[Belief]:
        truth = nal.scale_c(truth, quality)
        if truth[1] < self.min_c or len(self.beliefs) >= self.max_beliefs:
            return None
        flip = False
        while isinstance(term, Neg):
            term, truth, flip = term.t, nal.negation(truth), not flip
        key = (rule, term, tuple(premises))
        if key in self._seen:
            return None
        self._seen.add(key)
        b = self._new(term=term, truth=truth, stamp=stamp, rule=rule, premises=tuple(premises), quality=quality,
                      weak=weak, note=note, flip=flip)
        return b if self._store(b) else None

    # ---- matching ----
    def _facts(self):
        """Standing beliefs that are not implications (events, nominals, inheritance)."""
        return [self.beliefs[i] for i in self.current.values() if not isinstance(self.beliefs[i].term, Imp)]

    def _view(self, b: Belief, neg_pattern: Neg) -> Belief:
        """The belief (--, E) for the concrete E of belief b, with its own node so the proof shows the step."""
        key = (b.id, 'neg')
        if key in self.views:
            return self.beliefs[self.views[key]]
        v = self._new(term=Neg(b.term), truth=nal.negation(b.truth), stamp=b.stamp, rule='negation',
                      premises=(b.id,), weak=b.weak)
        self.views[key] = v.id
        return v

    def _candidates(self, pattern, facts):
        out = []
        if isinstance(pattern, Neg):
            for b in facts:
                m = match(pattern.t, b.term, self.aliases)
                if m is not None and isinstance(b.term, type(pattern.t)):
                    out.append((self._view(b, pattern), m[0], m[1]))
        else:
            for b in facts:
                m = match(pattern, b.term, self.aliases)
                if m is not None:
                    out.append((b, m[0], m[1]))
        out.sort(key=lambda x: (-x[1] * x[0].truth[1], x[0].id))
        return out[:6]

    # ---- the rules ----
    def _conditional(self):
        facts = self._facts()
        imps = [self.beliefs[i] for i in self.current.values() if isinstance(self.beliefs[i].term, Imp)]
        n = 0
        for imp in imps:
            a = imp.term.a
            parts = list(a.ts) if isinstance(a, Conj) else [a]
            cands = [self._candidates(p, facts) for p in parts]
            if any(not c for c in cands):
                continue
            for combo in itertools.islice(itertools.product(*cands), 12):
                bs = [x[0] for x in combo]
                q = 1.0
                bind = {}
                for _, qi, bi in combo:
                    q *= qi
                    bind.update(bi)
                if len({b.stamp for b in bs}) < len(bs) and any(x.stamp & y.stamp for x, y in
                                                                itertools.combinations(bs, 2)):
                    continue                          # one piece of evidence cannot fill two conjuncts
                if len(bs) == 1:
                    ante, truth_a, stamp_a = bs[0], bs[0].truth, bs[0].stamp
                    prem = (imp.id, ante.id)
                else:
                    t = bs[0].truth
                    for b in bs[1:]:
                        t = nal.intersection(t, b.truth)
                    stamp_a = frozenset().union(*[b.stamp for b in bs])
                    conj_term = Conj(tuple(b.term for b in bs))
                    key = ('intersection', conj_term, tuple(b.id for b in bs))
                    if key in self._seen:
                        continue
                    self._seen.add(key)
                    cb = self._new(term=conj_term, truth=t, stamp=stamp_a, rule='intersection',
                                   premises=tuple(b.id for b in bs), weak=any(b.weak for b in bs))
                    truth_a = t
                    prem = (imp.id, cb.id)
                    ante = cb
                if imp.stamp & stamp_a:
                    continue
                concl = subst(imp.term.c, bind)
                note = ''
                if bind and has_wild(imp.term.c):
                    note = 'ellipsis: ' + ', '.join(f'{k}={v}' for k, v in sorted(bind.items()))
                nb = self._derive(concl, nal.deduction(imp.truth, truth_a), 'deduction', prem,
                                  imp.stamp | stamp_a, quality=q, weak=imp.weak or ante.weak, note=note)
                n += nb is not None
        return n

    def _syllogisms(self):
        inhs = [self.beliefs[i] for i in self.current.values() if isinstance(self.beliefs[i].term, Inh)]
        n = 0
        for b1 in inhs:
            for b2 in inhs:
                if b1.id == b2.id or (b1.stamp & b2.stamp):
                    continue
                s1, p1, s2, p2 = b1.term.s, b1.term.p, b2.term.s, b2.term.p
                if p2 == s1 and s2 != p1:                                   # S->M, M->P  (b2: S->M, b1: M->P)
                    nb = self._derive(Inh(s2, p1), nal.deduction(b1.truth, b2.truth), 'syllogism',
                                      (b1.id, b2.id), b1.stamp | b2.stamp, weak=b1.weak or b2.weak)
                    n += nb is not None
                if self.weak:
                    if s1 == s2 and p1 != p2:                               # M->P, M->S |- S->P
                        nb = self._derive(Inh(p2, p1), nal.induction(b1.truth, b2.truth), 'induction',
                                          (b1.id, b2.id), b1.stamp | b2.stamp, weak=True)
                        n += nb is not None
                    if p1 == p2 and s1 != s2:                               # P->M, S->M |- S->P
                        nb = self._derive(Inh(s2, s1), nal.abduction(b1.truth, b2.truth), 'abduction',
                                          (b1.id, b2.id), b1.stamp | b2.stamp, weak=True)
                        n += nb is not None
        return n

    def _abduce(self):
        """<A ==> C> and a belief matching C |- A, only for a simple A (an event or a nominal)."""
        facts = self._facts()
        imps = [self.beliefs[i] for i in self.current.values() if isinstance(self.beliefs[i].term, Imp)]
        n = 0
        for imp in imps:
            a, c = imp.term.a, imp.term.c
            if isinstance(a, (Conj, Neg)) or isinstance(c, Neg):
                continue
            for cb, q, bind in self._candidates(c, facts):
                if imp.stamp & cb.stamp:
                    continue
                nb = self._derive(a, nal.abduction(imp.truth, cb.truth), 'abduction', (imp.id, cb.id),
                                  imp.stamp | cb.stamp, quality=q, weak=True)
                n += nb is not None
        return n

    def run(self) -> int:
        for r in range(self.max_rounds):
            n = self._conditional() + self._syllogisms()
            if self.weak:
                n += self._abduce()
            self.rounds = r + 1
            if n == 0:
                break
        return len(self.beliefs)

    # ---- retraction (a truth-maintenance step) ----
    def retract(self, leaf_ids) -> int:
        """Remove every belief whose evidence includes one of the leaves, then restore, for each term that lost its
        standing belief, the best belief that remains. The same result as building again without those leaves
        (the tests check it), without re-deriving what does not depend on them. Returns the beliefs removed."""
        leaf_ids = set(leaf_ids)
        dead = {i for i, b in self.beliefs.items() if b.stamp & leaf_ids}
        if not dead:
            return 0
        lost_terms = {self.beliefs[i].term for i in dead}
        for i in dead:
            del self.beliefs[i]
        self._seen = {k for k in self._seen if not (set(k[2]) & dead)}
        self.views = {k: v for k, v in self.views.items() if k[0] not in dead and v not in dead}
        restored = []
        for t in lost_terms:
            if self.current.get(t) in dead or self.current.get(t) is None:
                cands = [b for b in self.beliefs.values() if b.term == t]
                if cands:
                    best = max(cands, key=lambda b: (len(b.stamp), b.truth[1], -b.id))
                    self.current[t] = best.id
                    restored.append(best.id)
                else:
                    self.current.pop(t, None)
        self._after_retract(dead, restored)
        return len(dead)

    def _after_retract(self, dead, restored):
        pass

    # ---- asking ----
    def ask(self, query) -> Answer:
        self.run()
        hits = []
        for i in self.current.values():
            b = self.beliefs[i]
            if isinstance(b.term, Imp):
                continue
            m = match(query, b.term, self.aliases)
            if m is not None:
                hits.append((b, m[0]))
        hits.sort(key=lambda x: (x[0].weak, -(x[0].truth[1] * x[1]), x[0].id))
        strong = [b for b, _ in hits if not b.weak]
        weak = [b for b, _ in hits if b.weak]
        gaps = self._gaps(query)
        if not strong:
            return Answer(query, None, 'NO-PROOF', suggested=weak, gaps=gaps)
        best = strong[0]
        f, c = best.truth
        verdict = 'SUPPORTED' if f >= 0.8 and c >= 0.3 else 'REFUTED' if f <= 0.2 and c >= 0.3 else 'UNDECIDED'
        return Answer(query, best, verdict, others=strong[1:], suggested=weak, gaps=gaps)

    def _gaps(self, query):
        """Source rules whose consequent is an instance of the query, with the antecedent parts nothing matches."""
        facts = self._facts()
        out = []
        for i in self.current.values():
            imp = self.beliefs[i]
            if not isinstance(imp.term, Imp):
                continue
            c = imp.term.c
            cpos = c.t if isinstance(c, Neg) else c
            if match(query, cpos, self.aliases) is None and match(cpos, query, self.aliases) is None:
                continue
            a = imp.term.a
            parts = list(a.ts) if isinstance(a, Conj) else [a]
            missing = [str(p) for p in parts if not self._candidates(p, facts)]
            out.append({'rule': imp.id, 'term': str(imp.term), 'missing': missing,
                        'quote': (imp.src or {}).get('quote', '')})
        return out

    # ---- audit ----
    def check(self, belief: Belief, texts: Optional[Dict[str, str]] = None) -> List[str]:
        """Re-derive every truth value in the proof of `belief` from its premises. Returns the problems."""
        problems, seen = [], set()

        def walk(b: Belief):
            if b.id in seen:
                return
            seen.add(b.id)
            for p in b.premises:
                walk(self.beliefs[p])
            ps = [self.beliefs[p] for p in b.premises]
            want = None
            if b.rule == 'deduction':
                want = nal.scale_c(nal.deduction(ps[0].truth, ps[1].truth), b.quality)
            elif b.rule == 'intersection':
                want = ps[0].truth
                for p in ps[1:]:
                    want = nal.intersection(want, p.truth)
            elif b.rule == 'negation':
                want = nal.negation(ps[0].truth)
            elif b.rule == 'revision':
                want = nal.revision(ps[0].truth, ps[1].truth)
                if ps[0].stamp & ps[1].stamp:
                    problems.append(f'#{b.id} revision of overlapping evidence')
            elif b.rule == 'syllogism':
                want = nal.scale_c(nal.deduction(ps[0].truth, ps[1].truth), b.quality)
            elif b.rule in ('induction', 'abduction'):
                fn = nal.induction if b.rule == 'induction' else nal.abduction
                want = nal.scale_c(fn(ps[0].truth, ps[1].truth), b.quality)
            elif b.rule in ('source', 'fact', 'doctrine', 'authority'):
                src = b.src or {}
                if texts and src.get('source') in texts and 'begin' in src:
                    got = texts[src['source']][src['begin']:src['end']]
                    want_txt = src.get('sentence') if b.rule == 'source' else src.get('cite_text')
                    if want_txt is not None and got != want_txt:
                        problems.append(f'#{b.id} quote does not match source offsets {src["begin"]}:{src["end"]}')
            if want is not None:
                if b.flip:
                    want = nal.negation(want)
                want = (max(0.0, min(1.0, want[0])), max(0.0, min(nal.MAX_C, want[1])))
                if abs(want[0] - b.truth[0]) > 1e-9 or abs(want[1] - b.truth[1]) > 1e-9:
                    problems.append(f'#{b.id} {b.rule}: truth {b.truth} but premises give {want}')
        walk(belief)
        return problems
