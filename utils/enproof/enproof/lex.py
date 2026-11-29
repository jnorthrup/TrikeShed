"""Words, heads and matching: how an English clause becomes a term, and when two terms are the same.

No model, no tagger. A stemmer by suffix rules and a short irregular table, a head-noun rule, and a table of
party aliases. Every approximation is a stated cost in the match quality, and the quality is a factor on the
confidence of whatever is derived through the match: a derivation never looks more certain than its weakest
lexical step.
"""
from __future__ import annotations

import re
from typing import Dict, Optional, Tuple

from .nal import Atom, Conj, Event, Imp, Inh, Neg, Nom, WILD, WILD_COST

IRREGULAR = {'did': 'do', 'does': 'do', 'done': 'do', 'has': 'have', 'had': 'have', 'is': 'be', 'are': 'be',
             'was': 'be', 'were': 'be', 'been': 'be', 'being': 'be', 'am': 'be', 'gave': 'give', 'given': 'give',
             'paid': 'pay', 'sent': 'send', 'took': 'take', 'taken': 'take', 'made': 'make', 'held': 'hold',
             'kept': 'keep', 'lost': 'lose', 'sold': 'sell', 'bought': 'buy', 'told': 'tell', 'got': 'get',
             'gotten': 'get', 'began': 'begin', 'begun': 'begin', 'froze': 'freeze', 'frozen': 'freeze',
             'withdrew': 'withdraw', 'withdrawn': 'withdraw', 'ran': 'run', 'wrote': 'write', 'written': 'write',
             'left': 'leave', 'knew': 'know', 'known': 'know', 'saw': 'see', 'seen': 'see', 'brought': 'bring'}
DETERMINERS = {'the', 'a', 'an', 'any', 'all', 'such', 'your', 'our', 'my', 'its', 'their', 'his', 'her', 'this',
               'that', 'these', 'those', 'some', 'each', 'every', 'other', 'certain', 'no', 'one', 'only', 'sole',
               'exclusive', 'and', 'or', 'whole', 'entire', 'own'}
CUTS = {'of', 'for', 'to', 'in', 'on', 'with', 'by', 'from', 'at', 'under', 'that', 'which', 'who', 'whom', 'or',
        'and', 'including', 'as', 'about', 'into', 'over', 'upon', 'through', 'during', 'between', 'against',
        'without', 'within', 'if', 'when', 'where', 'while', 'because', 'unless', 'although', 'than'}
PREPOSITIONS = {'of', 'for', 'to', 'in', 'on', 'with', 'by', 'from', 'at', 'under', 'into', 'over', 'upon',
                'through', 'about', 'against', 'without', 'within', 'regarding', 'concerning'}
AUXILIARIES = {'do', 'does', 'did', 'has', 'have', 'had', 'will', 'would', 'shall', 'should', 'must', 'may',
               'might', 'can', 'could', 'is', 'are', 'was', 'were', 'be', 'been', 'being', 'am'}
NEGATORS = {'not', 'never', 'no', 'cannot'}

DEFAULT_ALIASES = {
    'user': {'you', 'your', 'yours', 'user', 'users', 'customer', 'i', 'me', 'my', 'jim', 'northrup',
             'plaintiff', 'client'},
    'coinbase': {'we', 'us', 'our', 'coinbase', 'coinbase,', 'defendant'},
}


def tokens(text: str):
    t = text.replace('’', "'").replace('“', '"').replace('”', '"')
    t = re.sub(r"\bcan't\b", 'can not', t, flags=re.I)
    t = re.sub(r"\bwon't\b", 'will not', t, flags=re.I)
    t = re.sub(r"n't\b", ' not', t, flags=re.I)
    return re.findall(r"[A-Za-z0-9][A-Za-z0-9'\-]*", t)


def stem(word: str) -> str:
    """A matching key, not a lemma: 'agreed', 'agrees' and 'agree' share one."""
    w = word.lower().strip("'-")
    w = IRREGULAR.get(w, w)
    if len(w) > 5 and w.endswith('ing'):
        w = w[:-3]
    elif len(w) > 4 and w.endswith('ied'):
        w = w[:-3] + 'y'
    elif len(w) > 4 and w.endswith('ed'):
        w = w[:-2]
    elif len(w) > 4 and w.endswith('ies'):
        w = w[:-3] + 'y'
    elif len(w) > 4 and w.endswith(('sses', 'xes', 'ches', 'shes', 'zes')):
        w = w[:-2]
    elif len(w) > 3 and w.endswith('s') and not w.endswith(('ss', 'us', 'is')):
        w = w[:-1]
    while len(w) > 3 and w.endswith('e'):
        w = w[:-1]
    if len(w) > 3 and len(set(w[-2:])) == 1 and w[-1] not in 'sl':     # stopped -> stopp -> stop
        w = w[:-1]
    return w


class Aliases:
    def __init__(self, table: Optional[Dict[str, set]] = None):
        self.table = {k: {x.lower() for x in v} for k, v in (table or DEFAULT_ALIASES).items()}

    def canon(self, word: str) -> str:
        w = word.lower()
        for name, words in self.table.items():
            if w in words:
                return name
        return w

    def is_party(self, word: str) -> bool:
        return self.canon(word) in self.table


def head(phrase, aliases: Optional[Aliases] = None) -> str:
    """The head noun of a noun phrase, as a matching key: strip determiners, cut at the first preposition, take
    the last word, stem it. A party word anywhere in a possessive chain is not the head ('your account')."""
    aliases = aliases or Aliases()
    ts = tokens(phrase or '')
    out = []
    for t in ts:
        lw = t.lower()
        if lw in CUTS and out:
            break
        if lw in DETERMINERS or lw in CUTS:
            continue
        out.append(t)
    if not out:
        return WILD
    w = out[-1]
    if aliases.is_party(w):
        return aliases.canon(w)
    return stem(w)


def nominal(phrase: str) -> Nom:
    ws = [stem(t) for t in tokens(phrase) if t.lower() not in DETERMINERS and t.lower() not in CUTS]
    return Nom(tuple(sorted(set(ws))))


def jaccard(a, b) -> float:
    a, b = set(a), set(b)
    return len(a & b) / len(a | b) if a | b else 0.0


NOM_THRESHOLD = 0.75


def _slot(p: str, t: str, aliases: Aliases):
    """None: no match. Otherwise (quality, bound value or None)."""
    if p == WILD and t == WILD:
        return 1.0, None
    if p == WILD:
        return WILD_COST, t
    if t == WILD:
        return WILD_COST, None
    return (1.0, None) if aliases.canon(p) == aliases.canon(t) else None


def match(pattern, term, aliases: Optional[Aliases] = None):
    """(quality, bindings) when `term` is an instance of `pattern`, else None. Bindings carry the concrete
    subject/object that a wildcard slot of the pattern met, for use by the conclusion (ellipsis)."""
    aliases = aliases or Aliases()
    if type(pattern) is not type(term):
        return None
    if isinstance(pattern, Event):
        if stem(pattern.pred) != stem(term.pred):
            return None
        s = _slot(pattern.subj, term.subj, aliases)
        o = _slot(pattern.obj, term.obj, aliases)
        if s is None or o is None:
            return None
        b = {}
        if s[1]:
            b['s'] = s[1]
        if o[1]:
            b['o'] = o[1]
        return s[0] * o[0], b
    if isinstance(pattern, Nom):
        pm, tm = {w for w in pattern.words if w.startswith('@')}, {w for w in term.words if w.startswith('@')}
        if not pm <= tm:                 # a rule that needs a marker ('@res': resulting from the cause) needs it
            return None
        j = jaccard([w for w in pattern.words if w not in pm], [w for w in term.words if w not in tm])
        return (j, {}) if j >= NOM_THRESHOLD else None
    if isinstance(pattern, Neg):
        return match(pattern.t, term.t, aliases)
    if isinstance(pattern, Atom):
        return (1.0, {}) if pattern.name.lower() == term.name.lower() else None
    if isinstance(pattern, Inh):
        a, b = match(pattern.s, term.s, aliases), match(pattern.p, term.p, aliases)
        if a is None or b is None:
            return None
        return a[0] * b[0], {**a[1], **b[1]}
    if isinstance(pattern, Conj):
        if len(pattern.ts) != len(term.ts):
            return None
        q, bind = 1.0, {}
        for x, y in zip(pattern.ts, term.ts):
            m = match(x, y, aliases)
            if m is None:
                return None
            q *= m[0]
            bind.update(m[1])
        return q, bind
    return (1.0, {}) if pattern == term else None


def subst(term, bind: Dict[str, str]):
    """Fill a pattern's wildcard slots from bindings met in the antecedent."""
    if not bind:
        return term
    if isinstance(term, Event):
        return Event(term.pred, bind.get('s', term.subj) if term.subj == WILD else term.subj,
                     bind.get('o', term.obj) if term.obj == WILD else term.obj)
    if isinstance(term, Neg):
        return Neg(subst(term.t, bind))
    if isinstance(term, Conj):
        return Conj(tuple(subst(t, bind) for t in term.ts))
    if isinstance(term, Imp):
        return Imp(subst(term.a, bind), subst(term.c, bind), term.kind)
    if isinstance(term, Inh):
        return Inh(subst(term.s, bind), term.p)
    return term


def has_wild(term) -> bool:
    if isinstance(term, Event):
        return WILD in (term.subj, term.obj)
    if isinstance(term, Neg):
        return has_wild(term.t)
    if isinstance(term, Conj):
        return any(has_wild(t) for t in term.ts)
    if isinstance(term, (Imp,)):
        return has_wild(term.a) or has_wild(term.c)
    if isinstance(term, Inh):
        return has_wild(term.s)
    return False
