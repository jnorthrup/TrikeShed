"""A Rete network under the prover.

Working memory elements are standing beliefs (events, nominals, deontic statuses). Rules are the implication
beliefs: a conjunctive antecedent is a list of patterns, a pattern is an Event / Nom / Deon term whose slots may be
variables (`?x`) or constants, and a pattern may be negated. The network is the usual one:

    alpha nodes   one per distinct pattern, indexed by (term type, predicate stem); each holds the working-memory
                  elements that pass its test, with the match quality and the variable bindings
    join nodes    one per distinct pattern prefix (rules that start alike share nodes); each holds the tokens
                  (partial matches) that survive its variable-consistency test
    productions   fire when a token reaches the end of a rule: the same deduction, intersection and negation steps
                  the naive engine takes, so a proof tree is the same object either way

Incremental: a new belief is pushed through the alpha index and joined against the left memories only; a new rule
is compiled and back-filled from the memories already there. Nothing is rescanned. `stats()` reports the sharing.

A belief that is revised leaves its old working-memory entry in place; joins and firings use the standing belief of
the term, so a stale entry never fires with old numbers. There is no retraction: a counterfactual is a fresh
network over the facts that remain (see causal.py), which is exact and cheap at this size.
"""
from __future__ import annotations

import itertools
from collections import defaultdict, deque
from typing import Dict, List, Optional, Tuple

from . import nal
from .engine import Belief, Engine
from .lex import Aliases, match as lex_match, stem
from .nal import Conj, Deon, Event, Imp, Neg, Nom, WILD, WILD_COST

MAX_TOKENS_PER_NODE = 20000


def is_var(x) -> bool:
    return isinstance(x, str) and x.startswith('?')


# ---------------------------------------------------------------- variable-aware matching
def _slot(p: str, t: str, al: Aliases, binds: dict):
    """Quality of slot match, or None. Variables bind to whatever is there (unresolved included)."""
    if is_var(p):
        binds[p] = t
        return 1.0
    if p == WILD:
        return 1.0 if t == WILD else WILD_COST
    if t == WILD:
        return WILD_COST
    return 1.0 if al.canon(p) == al.canon(t) else None


def match_v(pattern, term, al: Aliases):
    """(quality, bindings) or None."""
    if isinstance(pattern, Event):
        if not isinstance(term, Event):
            return None
        binds: dict = {}
        if is_var(pattern.pred):
            binds[pattern.pred] = term.pred
        elif stem(pattern.pred) != stem(term.pred):
            return None
        s = _slot(pattern.subj, term.subj, al, binds)
        o = _slot(pattern.obj, term.obj, al, binds)
        if s is None or o is None:
            return None
        return s * o, binds
    if isinstance(pattern, Deon):
        if not isinstance(term, Deon) or pattern.mod != term.mod:
            return None
        return match_v(pattern.act, term.act, al)
    return lex_match(pattern, term, al)


def instantiate(term, binds: dict):
    if isinstance(term, Event):
        g = lambda x: binds.get(x, WILD) if is_var(x) else x
        return Event(g(term.pred) if is_var(term.pred) else term.pred, g(term.subj), g(term.obj))
    if isinstance(term, Neg):
        return Neg(instantiate(term.t, binds))
    if isinstance(term, Deon):
        return Deon(term.mod, instantiate(term.act, binds))
    return term


def _varify(term, i: int):
    """Wildcard slots of an antecedent pattern become variables, so the token carries what they met."""
    if isinstance(term, Event):
        return Event(term.pred, f'?_s{i}' if term.subj == WILD else term.subj,
                     f'?_o{i}' if term.obj == WILD else term.obj)
    if isinstance(term, Deon):
        return Deon(term.mod, _varify(term.act, i))
    return term


def _fill(term, last_s: Optional[str], last_o: Optional[str]):
    """A wildcard slot of the consequent takes the last antecedent variable for that role (ellipsis)."""
    if isinstance(term, Event):
        return Event(term.pred, last_s if term.subj == WILD and last_s else term.subj,
                     last_o if term.obj == WILD and last_o else term.obj)
    if isinstance(term, Neg):
        return Neg(_fill(term.t, last_s, last_o))
    if isinstance(term, Deon):
        return Deon(term.mod, _fill(term.act, last_s, last_o))
    return term


class Rule:
    def __init__(self, imp_term: Imp, parts, concl):
        self.imp_term = imp_term
        self.parts = parts            # [(pattern, negated)]
        self.concl = concl


def compile_rule(imp_term: Imp) -> Optional[Rule]:
    a = imp_term.a
    raw = list(a.ts) if isinstance(a, Conj) else [a]
    parts, last_s, last_o = [], None, None
    for i, p in enumerate(raw):
        neg = isinstance(p, Neg)
        inner = p.t if neg else p
        if not isinstance(inner, (Event, Nom, Deon)):
            return None
        v = _varify(inner, i)
        ev = v.act if isinstance(v, Deon) else v
        if isinstance(ev, Event):
            if is_var(ev.subj) and ev.subj.startswith('?_s'):
                last_s = ev.subj
            if is_var(ev.obj) and ev.obj.startswith('?_o'):
                last_o = ev.obj
        parts.append((v, neg))
    return Rule(imp_term, parts, _fill(imp_term.c, last_s, last_o))


class Alpha:
    def __init__(self, pattern):
        self.pattern = pattern
        self.items: List[Tuple[int, float, dict]] = []     # (belief id, quality, bindings)
        self.joins: List['Join'] = []


def pattern_vars(pattern) -> set:
    if isinstance(pattern, Event):
        return {x for x in (pattern.pred, pattern.subj, pattern.obj) if is_var(x)}
    if isinstance(pattern, Deon):
        return pattern_vars(pattern.act)
    return set()


class Join:
    """One pattern of a rule, joined to the partial matches (tokens) of the patterns before it. Both sides are
    hash-indexed on the variables the pattern shares with the earlier ones, so a new fact or a new token meets only
    the entries with the same values, plus those with an unresolved value (which match anything)."""

    def __init__(self, parent: Optional['Join'], alpha: Alpha, neg: bool, depth: int, shared: tuple = ()):
        self.parent, self.alpha, self.neg, self.depth = parent, alpha, neg, depth
        self.shared = shared
        self.children: List['Join'] = []
        self.tokens: List[tuple] = []          # (ids, quality, binds, negflags)
        self.rules: List[Rule] = []
        self.seen_tokens = set()
        self.pidx: Dict[tuple, list] = defaultdict(list)     # parent tokens by shared-variable values
        self.ridx: Dict[tuple, list] = defaultdict(list)     # alpha items by shared-variable values
        self.pall: list = []
        self.rall: list = []


EMPTY = ((), 1.0, {}, ())


class ReteEngine(Engine):
    def __init__(self, *a, **kw):
        super().__init__(*a, **kw)
        self.alphas: Dict[str, Alpha] = {}
        self.alpha_index: Dict[tuple, List[Alpha]] = defaultdict(list)
        self.roots: Dict[tuple, Join] = {}
        self.rules: Dict[Imp, Rule] = {}
        self.agenda = deque()
        self.joins_n = 0
        self.rules_n = 0
        self.fired = 0
        self.tests = 0
        self.hash_hits = 0
        self.scans = 0
        self.skipped = 0

    # ---- feeding the network
    def _store(self, b):
        ok = super()._store(b)
        if ok:
            self.agenda.append(self.current[b.term])
        return ok

    @staticmethod
    def _akey(pattern):
        if isinstance(pattern, Event):
            return ('Event', '*' if is_var(pattern.pred) else stem(pattern.pred))
        if isinstance(pattern, Deon):
            return ('Deon', pattern.mod)
        return (type(pattern).__name__, '*')

    @staticmethod
    def _tkey(term):
        if isinstance(term, Event):
            return [('Event', stem(term.pred)), ('Event', '*')]
        if isinstance(term, Deon):
            return [('Deon', term.mod)]
        return [(type(term).__name__, '*')]

    def _alpha(self, pattern) -> Alpha:
        k = str(pattern)
        al = self.alphas.get(k)
        if al is None:
            al = Alpha(pattern)
            self.alphas[k] = al
            self.alpha_index[self._akey(pattern)].append(al)
            for bid in list(self.current.values()):          # back-fill from working memory
                b = self.beliefs[bid]
                if not isinstance(b.term, Imp):
                    self._alpha_test(al, b)
        return al

    def _alpha_test(self, al: Alpha, b: Belief):
        self.tests += 1
        m = match_v(al.pattern, b.term, self.aliases)
        if m is None:
            return None
        item = (b.id, m[0], m[1])
        al.items.append(item)
        return item

    def _add_rule(self, imp_belief: Belief):
        term = imp_belief.term
        if term in self.rules:
            return
        rule = compile_rule(term)
        if rule is None:
            return
        self.rules[term] = rule
        self.rules_n += 1
        parent, key, earlier = None, (), set()
        for depth, (pat, neg) in enumerate(rule.parts):
            key = key + ((str(pat), neg),)
            table = self.roots if parent is None else parent.__dict__.setdefault('_kids', {})
            node = table.get(key)
            pv = pattern_vars(pat)
            if node is None:
                node = Join(parent, self._alpha(pat), neg, depth, tuple(sorted(pv & earlier)))
                table[key] = node
                self.joins_n += 1
                node.alpha.joins.append(node)
                if parent is not None:
                    parent.children.append(node)
                src_tokens = parent.tokens if parent is not None else [EMPTY]
                for tok in list(src_tokens):                 # back-fill the new node's memory
                    self._index_token(node, tok)
                for item in list(node.alpha.items):
                    self._index_item(node, item)
                for tok in list(node.pall):
                    for item in self._items_for(node, tok):
                        self._extend(node, tok, item, fire=False)
            earlier |= pv
            parent = node
        parent.rules.append(rule)
        for tok in list(parent.tokens):                      # a shared terminal node may already hold tokens
            self._fire(rule, tok)

    def _live(self, bid: int) -> bool:
        b = self.beliefs.get(bid)
        return b is not None and self.current.get(b.term) == bid

    # ---- hash-indexed memories
    def _key(self, vals):
        out = []
        for v in vals:
            out.append(None if (v is None or v == WILD) else self.aliases.canon(str(v)))
        return tuple(out)

    def _index_token(self, node: Join, tok):
        node.pall.append(tok)
        node.pidx[self._key([tok[2].get(v) for v in node.shared])].append(tok)

    def _index_item(self, node: Join, item):
        node.rall.append(item)
        node.ridx[self._key([item[2].get(v) for v in node.shared])].append(item)

    def _lookup(self, idx, full, key):
        """Entries with this key, those with an unresolved position, or everything when the key has one."""
        if not key:
            self.hash_hits += 1
            return list(full)
        if any(k is None for k in key):
            self.scans += 1
            return list(full)
        self.hash_hits += 1
        out = list(idx.get(key, ()))
        for k, v in idx.items():
            if k != key and any(x is None for x in k):
                out.extend(v)
        self.skipped += len(full) - len(out)
        return out

    def _items_for(self, node: Join, tok):
        return self._lookup(node.ridx, node.rall, self._key([tok[2].get(v) for v in node.shared]))

    def _tokens_for(self, node: Join, item):
        return self._lookup(node.pidx, node.pall, self._key([item[2].get(v) for v in node.shared]))

    def _extend(self, node: Join, tok, item, fire=True):
        ids, q, binds, negs = tok
        bid, qi, bi = item
        if not self._live(bid) or len(node.tokens) >= MAX_TOKENS_PER_NODE:
            return
        tkey = ids + (bid,)
        if tkey in node.seen_tokens:
            return
        b = self.beliefs[bid]
        merged = dict(binds)
        for k, v in bi.items():
            if k in merged:
                if merged[k] != v and merged[k] != WILD and v != WILD and \
                        self.aliases.canon(str(merged[k])) != self.aliases.canon(str(v)):
                    return
                if merged[k] == WILD:
                    merged[k] = v
            else:
                merged[k] = v
        for pid in ids:                                      # one piece of evidence fills one pattern
            pb = self.beliefs.get(pid)
            if pb is None or pb.stamp & b.stamp:
                return
        new = (tkey, q * qi, merged, negs + (node.neg,))
        node.seen_tokens.add(tkey)
        node.tokens.append(new)
        for child in node.children:
            self._index_token(child, new)
            for it in self._items_for(child, new):
                self._extend(child, new, it)
        if fire:
            for r in node.rules:
                self._fire(r, new)

    def _activate(self, bid: int):
        b = self.beliefs.get(bid)
        if b is None:
            return
        if isinstance(b.term, Imp):
            self._add_rule(b)
            return
        seen = set()
        for k in self._tkey(b.term):
            for al in self.alpha_index.get(k, ()):
                if id(al) in seen:
                    continue
                seen.add(id(al))
                if any(it[0] == bid for it in al.items):
                    item = next(it for it in al.items if it[0] == bid)
                    fresh = False
                else:
                    item = self._alpha_test(al, b)
                    fresh = True
                if item is None:
                    continue
                for node in list(al.joins):
                    if fresh or not any(it is item for it in node.rall):
                        self._index_item(node, item)
                    src = [EMPTY] if node.parent is None and not node.pall else None
                    if node.parent is None and not node.pall:
                        self._index_token(node, EMPTY)
                    for tok in self._tokens_for(node, item):
                        self._extend(node, tok, item)

    def _fire(self, rule: Rule, tok):
        ids, q, binds, negs = tok
        if not all(self._live(i) for i in ids):
            return
        ci = self.current.get(rule.imp_term)
        if ci is None:
            return
        imp = self.beliefs[ci]
        bs = []
        for bid, neg in zip(ids, negs):
            b = self.beliefs[bid]
            bs.append(self._view(b, None) if neg else b)
        if len(bs) > 1 and any(x.stamp & y.stamp for x, y in itertools.combinations(bs, 2)):
            return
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
                return
            self._seen.add(key)
            ante = self._new(term=conj_term, truth=t, stamp=stamp_a, rule='intersection',
                             premises=tuple(b.id for b in bs), weak=any(b.weak for b in bs))
            truth_a, prem = t, (imp.id, ante.id)
        if imp.stamp & stamp_a:
            return
        concl = instantiate(rule.concl, binds)
        note = ''
        shown = {k: v for k, v in binds.items() if k.startswith('?_') and v != WILD}
        if shown and WILD in str(rule.imp_term.c):
            note = 'ellipsis: ' + ', '.join(f'{k[2:]}={v}' for k, v in sorted(shown.items()))
        self.fired += 1
        self._derive(concl, nal.deduction(imp.truth, truth_a), 'deduction', prem, imp.stamp | stamp_a,
                     quality=q, weak=imp.weak or ante.weak, note=note)

    def _pump(self) -> int:
        n = 0
        while self.agenda and len(self.beliefs) < self.max_beliefs:
            self._activate(self.agenda.popleft())
            n += 1
        return n

    def run(self) -> int:
        for r in range(self.max_rounds * 4):
            n = self._pump() + self._syllogisms()
            if self.weak:
                n += self._abduce()
            n += self._pump()
            self.rounds = r + 1
            if n == 0:
                break
        return len(self.beliefs)

    def _after_retract(self, dead, restored):
        """Drop the memories that name a removed belief, and push the restored beliefs through the network again:
        combinations that were skipped while a belief stood in their place can now be made."""
        for al in self.alphas.values():
            al.items = [it for it in al.items if it[0] not in dead]
        for j in self._all_joins():
            j.tokens = [t for t in j.tokens if not (set(t[0]) & dead)]
            j.seen_tokens = {t[0] for t in j.tokens}
            j.pall, j.rall = [], []
            j.pidx, j.ridx = defaultdict(list), defaultdict(list)
        # a root of the rules and each join re-index from the surviving lists
        for j in self._all_joins():
            for it in j.alpha.items:
                self._index_item(j, it)
        for j in self._all_joins():
            src = j.parent.tokens if j.parent is not None else [EMPTY]
            for t in src:
                self._index_token(j, t)
        self.agenda = deque(i for i in self.agenda if i not in dead)
        for r in restored:
            self.agenda.append(r)
        self._seen_restore = True

    def _conditional(self):          # the naive scan is not used here
        return 0

    def stats(self) -> dict:
        shared = sum(len(j.rules) for j in self._all_joins()) - 0
        return {'alphaNodes': len(self.alphas), 'joinNodes': self.joins_n, 'rules': self.rules_n,
                'alphaTests': self.tests, 'firings': self.fired, 'hashLookups': self.hash_hits,
                'fullScans': self.scans, 'entriesSkippedByIndex': self.skipped,
                'tokens': sum(len(j.tokens) for j in self._all_joins()), 'beliefs': len(self.beliefs),
                'patternsUncompiled': sum(len(r.parts) for r in self.rules.values()),
                'sharedPrefixNodesSaved': sum(len(r.parts) for r in self.rules.values()) - self.joins_n}

    def _all_joins(self):
        out, stack = [], list(self.roots.values())
        while stack:
            j = stack.pop()
            out.append(j)
            stack.extend(j.children)
        return out
