# Checks the atoms' formulas for unbound one-letter variables and quantifier arity,
# and, given a generated .clif file, checks connective arity across the whole module.
# Usage: python3 -I check.py [seven-tiers.clif]
import re, sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from atoms5 import A
TOK = re.compile(r"'(?:\\.|[^'\\])*'|\"(?:\\.|[^\"\\])*\"|\(|\)|[^\s()'\"]+")
def parse(s):
    toks = TOK.findall(s); pos = 0
    def rd():
        nonlocal pos
        t = toks[pos]; pos += 1
        if t == '(':
            L = []
            while toks[pos] != ')': L.append(rd())
            pos += 1; return L
        return t
    out = []
    while pos < len(toks): out.append(rd())
    return out
ARITY = {'forall': 2, 'exists': 2, 'if': 2, 'iff': 2, 'not': 1, 'that': 1}
bad = []
def arity(e, where):
    if isinstance(e, str): return
    if e and isinstance(e[0], str) and e[0] in ARITY and len(e) - 1 != ARITY[e[0]]:
        bad.append((where, e[0] + ' takes ' + str(ARITY[e[0]]) + ', got ' + str(len(e) - 1)))
    for x in e: arity(x, where)
def walk(e, bound, i):
    if isinstance(e, str):
        if re.fullmatch(r"[a-z]", e) and e not in bound: bad.append((i, 'unbound ' + e))
        return
    if e and e[0] in ("forall", "exists"):
        if len(e) != 3: bad.append((i, "ARITY")); return
        walk(e[2], bound | set(e[1]), i); return
    for x in e: walk(x, bound, i)
for x in A:
    for e in parse(x[7]):
        walk(e, set(), x[2]); arity(e, x[2])
if len(sys.argv) > 1:
    for n, e in enumerate(parse(open(sys.argv[1]).read())):
        arity(e, 'module form ' + str(n))
print(len(bad)); print(sorted(set(bad))[:60])
