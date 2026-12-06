import re, sys
sys.path.insert(0,'.')
from atoms4 import A
def parse(s):
    toks = re.findall(r"\(|\)|[^\s()]+", s); pos = 0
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
bad = []
def walk(e, bound, i):
    if isinstance(e, str):
        if re.fullmatch(r"[a-z]", e) and e not in bound: bad.append((i, e))
        return
    if e and e[0] in ("forall","exists") and len(e)!=3: bad.append((i,"ARITY")); return
    if e and e[0] in ("forall","exists"):
        walk(e[2], bound | set(e[1]), i); return
    for x in e: walk(x, bound, i)
for x in A:
    for e in parse(x[7]): walk(e, set(), x[2])
print(len(bad)); print(sorted(set(bad))[:60])
