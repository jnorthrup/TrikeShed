"""Terms and truth functions of the NAL fragment this prover uses.

Truth values are (frequency, confidence). The functions follow `NalTruthFunctions.kt` (the evidence-domain
definitions, horizon k = 1): deduction f = f1*f2, c = f1*f2*c1*c2; induction and abduction by evidence
weights w+ and w; revision (adding evidence) follows `revise` of `TruthCoord.kt`; intersection and negation have
no Kotlin function. The Kotlin code keeps evidence as fixed-point milli-units. Over 3,136 premise pairs per rule
its confidence and expectation differ from these floats by at most 1e-3, and its frequency by at most 1e-3 only
from one observation of derived evidence (w >= 1): below that the frequency is the milli-unit's, and 0 where the
evidence rounds to nothing (this module gives 0.5). `fixtures/nal-truth.json` is read by both lanes.

Terms are frozen and hashable. `WILD` ('_') in an Event slot is an unresolved role: the parse left it to
inheritance or ellipsis. It matches anything, at a stated cost (`WILD_COST`).
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Optional, Tuple

WILD = '_'
WILD_COST = 0.95          # a wildcard slot matching a concrete one multiplies the match quality by this
MAX_C = 0.9999            # confidence never reaches 1 (as in Nal.MAX_CONFIDENCE)
USER_C = 0.999            # a user-asserted fact: 1000 observations, w/(w+1)  (Nal.USER_UNIT)
K = 1.0                   # evidence horizon


@dataclass(frozen=True)
class Event:
    """A clause read as an event: predicate lemma, subject head, object head. Narsese: <(*, s, o) --> pred>."""
    pred: str
    subj: str = WILD
    obj: str = WILD

    def __str__(self):
        return f'<(*, {self.subj}, {self.obj}) --> {self.pred}>'


@dataclass(frozen=True)
class Nom:
    """A nominal operand (a noun phrase), kept as its content words."""
    words: Tuple[str, ...]

    def __str__(self):
        return '{' + ' '.join(self.words) + '}'


@dataclass(frozen=True)
class Neg:
    t: object

    def __str__(self):
        return f'(--, {self.t})'


@dataclass(frozen=True)
class Conj:
    ts: Tuple[object, ...]

    def __str__(self):
        return '(&&, ' + ', '.join(str(t) for t in self.ts) + ')'


@dataclass(frozen=True)
class Imp:
    """<a ==> c>. `kind` is part of the term: an exception and a cause are different statements."""
    a: object
    c: object
    kind: str = 'implication'

    def __str__(self):
        return f'<{self.a} ==> {self.c}>'


@dataclass(frozen=True)
class Inh:
    """<s --> p>."""
    s: object
    p: object

    def __str__(self):
        return f'<{self.s} --> {self.p}>'


@dataclass(frozen=True)
class Deon:
    """A deontic status of an act: mod is O (obligation), F (prohibition), P (permission), I (immunity from the
    act), and `act` is the Event the status is about; the bearer is act.subj."""
    mod: str
    act: object

    def __str__(self):
        return f'({self.mod}, {self.act})'


@dataclass(frozen=True)
class Atom:
    name: str

    def __str__(self):
        return self.name


Truth = Tuple[float, float]


def expectation(t: Truth) -> float:
    return t[1] * (t[0] - 0.5) + 0.5


def _clip(f, c) -> Truth:
    return (max(0.0, min(1.0, f)), max(0.0, min(MAX_C, c)))


def to_weights(t: Truth):
    """Horizon inversion: w = k c / (1 - c), w+ = f w."""
    c = min(t[1], MAX_C)
    w = K * c / (1 - c)
    return t[0] * w, w


def from_weights(wp: float, w: float) -> Truth:
    if w <= 0:
        return (0.5, 0.0)
    return _clip(wp / w, w / (w + K))


def negation(t: Truth) -> Truth:
    return (1 - t[0], t[1])


def deduction(t1: Truth, t2: Truth) -> Truth:
    f = t1[0] * t2[0]
    return _clip(f, f * t1[1] * t2[1])


def induction(t1: Truth, t2: Truth) -> Truth:
    """M->P t1, M->S t2 |- S->P."""
    return from_weights(t1[0] * t2[0] * t1[1] * t2[1], t2[0] * t1[1] * t2[1])


def abduction(t1: Truth, t2: Truth) -> Truth:
    """P->M t1, S->M t2 |- S->P.  Conditional form: <A ==> C> t1, C t2 |- A."""
    return from_weights(t1[0] * t2[0] * t1[1] * t2[1], t1[0] * t1[1] * t2[1])


def intersection(t1: Truth, t2: Truth) -> Truth:
    return _clip(t1[0] * t2[0], t1[1] * t2[1])


def revision(t1: Truth, t2: Truth) -> Truth:
    a, b = to_weights(t1), to_weights(t2)
    return from_weights(a[0] + b[0], a[1] + b[1])


def scale_c(t: Truth, q: float) -> Truth:
    """Match quality below 1 costs confidence, never frequency."""
    return (t[0], t[1] * q)


RULES = {'deduction': deduction, 'induction': induction, 'abduction': abduction,
         'intersection': intersection, 'revision': revision, 'negation': lambda t1, t2=None: negation(t1)}


def fmt(t: Truth) -> str:
    return '%%%.2f;%.2f%%' % t
