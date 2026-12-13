# Maven's version order in Nix (copied from nix-trikeshed/nix/maven-version.nix, where tests/maven-version.nix checks it
# against Maven's own jar): maven-artifact 3.9.16's ComparableVersion, step for step (ComparableVersion.java in
# maven-artifact-3.9.16-sources.jar).  OSV's Maven ranges and Maven's own version ranges are ordered this way;
# builtins.compareVersions is not (it puts 2.0.0-RC1 after 2.0.0).  tests/maven-version.nix checks it against Maven.
#
#   mv = import ./nix/maven-version.nix
#   mv.compare "1.0-RC1" "1.0"           -1, 0 or 1
#   mv.parse v                           the item tree: { t = 0; bucket; v; } a number, { t = 1; q; } a qualifier,
#                                        { t = 2; xs; } a list
#   mv.cmp a b                           two parsed versions (b may be null, as in Java's compareTo(null))
#   mv.inSpan v { kind; from; to; }      kind "before": from <= v < to; "through": from <= v <= to; "onward": from <= v;
#                                        from "0" is no lower bound (OSV's convention)
#   mv.osvAffected v affected            an OSV affected[] entry: its versions list by exact string, or one of its
#                                        ranges by the OSV schema's evaluation (sorted events, limits)
#
# Known differences from Java, outside real version strings: only ASCII digits are digits (Java's Character.isDigit
# takes every Unicode digit) and only ASCII letters are lower-cased (Java lower-cases all of Unicode); unknown
# qualifiers compare by UTF-8 bytes where Java compares UTF-16 units (they differ only past U+FFFF).
let
  inherit (builtins) any elemAt foldl' genList head length listToAttrs match replaceStrings sort stringLength substring;

  upper = [ "A" "B" "C" "D" "E" "F" "G" "H" "I" "J" "K" "L" "M" "N" "O" "P" "Q" "R" "S" "T" "U" "V" "W" "X" "Y" "Z" ];
  lower = [ "a" "b" "c" "d" "e" "f" "g" "h" "i" "j" "k" "l" "m" "n" "o" "p" "q" "r" "s" "t" "u" "v" "w" "x" "y" "z" ];
  lowerCase = replaceStrings upper lower;
  digit = listToAttrs (map (d: { name = d; value = true; }) [ "0" "1" "2" "3" "4" "5" "6" "7" "8" "9" ]);

  sgn = a: b: if a < b then -1 else if a == b then 0 else 1;

  # IntItem, LongItem, BigIntegerItem: the type by the length of stripLeadingZeroes(digits), which leaves a run of zeros
  # as it is ("0000000000" is a LongItem and compares above every IntItem); within a type, the value
  number = s:
    let
      significant = match "0*([1-9][0-9]*)" s;
      kept = if s == "" then "0" else if significant == null then s else head significant;
      n = stringLength kept;
    in { t = 0; bucket = if n <= 9 then 0 else if n <= 18 then 1 else 2; v = if significant == null then "0" else head significant; };
  zero = { t = 0; bucket = 0; v = "0"; };
  sameTypeNumbers = a: b: let la = stringLength a.v; lb = stringLength b.v; in if la != lb then sgn la lb else sgn a.v b.v;

  # StringItem: a, b, m right before a digit are alpha, beta, milestone; the aliases; comparableQualifier ("0".."6" for
  # the known qualifiers, "" is "5", every other one "7-" and itself)
  known = { alpha = "0"; beta = "1"; milestone = "2"; rc = "3"; snapshot = "4"; sp = "6"; };
  alias = { ga = ""; final = ""; release = ""; cr = "rc"; };
  qualifier = s: followedByDigit:
    let
      short = if followedByDigit && stringLength s == 1 then { a = "alpha"; b = "beta"; m = "milestone"; }.${s} or s else s;
      v = alias.${short} or short;
    in { t = 1; q = if v == "" then "5" else known.${v} or ("7-" + v); };

  isNull = x: if x.t == 0 then x.v == "0" else if x.t == 1 then x.q == "5" else x.xs == [ ];

  # ListItem.normalize: from the end, drop every null item, stepping over a non-null list, up to the first other item
  normalize = xs:
    let
      go = i: kept:
        if i < 0 then kept
        else let x = elemAt xs i; in
          if isNull x then go (i - 1) kept
          else if x.t == 2 then go (i - 1) ([ x ] ++ kept)
          else genList (j: elemAt xs j) (i + 1) ++ kept;
    in go (length xs - 1) [ ];

  firstNonZero = foldl' (acc: c: if acc != 0 then acc else c) 0;

  # Item.compareTo, every case of the four classes
  cmp = a: b:
    if b == null then
      (if a.t == 0 then (if a.v == "0" then 0 else 1)
       else if a.t == 1 then sgn a.q "5"
       else firstNonZero (map (x: cmp x null) a.xs))
    else if a.t == 0 then
      (if b.t == 0 then (if a.bucket != b.bucket then sgn a.bucket b.bucket else sameTypeNumbers a b) else 1)
    else if a.t == 1 then (if b.t == 1 then sgn a.q b.q else -1)
    else if b.t == 0 then -1
    else if b.t == 1 then 1
    else cmpLists a.xs b.xs;

  cmpLists = xs: ys:
    let
      nx = length xs;
      ny = length ys;
      step = acc: i:
        if acc != 0 then acc
        else if i >= nx then (if i >= ny then 0 else 0 - cmp (elemAt ys i) null)
        else cmp (elemAt xs i) (if i < ny then elemAt ys i else null);
    in foldl' step 0 (genList (i: i) (if nx > ny then nx else ny));

  # ComparableVersion.parseVersion.  An item goes into the current list; '-', and a change between digits and other
  # characters, open a new list as the current list's last item.  Every list but the newest is closed by the one it
  # opened, so the tree is a spine: levels, each the last item of the one before, normalized from the deepest up.
  parse = version:
    let
      s = lowerCase version;
      n = stringLength s;
      sub = i: j: substring i (j - i) s;
      item = isDigit: buf: if isDigit then number buf else qualifier buf false;
      open = st: st // { done = st.done ++ [ st.cur ]; cur = [ ]; };
      add = st: x: st // { cur = st.cur ++ [ x ]; };
      segment = st: i: if i == st.start then zero else item st.isDigit (sub st.start i);
      step = st: i:
        let c = substring i 1 s; in
        if c == "." then (add st (segment st i)) // { start = i + 1; }
        else if c == "-" then open ((add st (segment st i)) // { start = i + 1; })
        else if digit ? ${c} then
          (if !st.isDigit && i > st.start then
            let
              opened = if st.cur != [ ] then open st else st;
              named = (add opened (qualifier (sub st.start i) true)) // { start = i; };
            in (open named) // { isDigit = true; }
          else st // { isDigit = true; })
        else if st.isDigit && i > st.start then (open ((add st (number (sub st.start i))) // { start = i; })) // { isDigit = false; }
        else st // { isDigit = false; };
      end = foldl' step { done = [ ]; cur = [ ]; start = 0; isDigit = false; } (genList (i: i) n);
      final = if n > end.start
        then let st = if !end.isDigit && end.cur != [ ] then open end else end; in add st (item st.isDigit (sub st.start n))
        else end;
      levels = final.done ++ [ final.cur ];
      k = length levels;
      node = j: { t = 2; xs = normalize (elemAt levels j ++ (if j + 1 < k then [ (node (j + 1)) ] else [ ])); };
    in node 0;

  compare = a: b: cmp (parse a) (parse b);

  # A bound of "0" is below every version (OSV's introduced "0"); Maven itself orders "0.0.0-alpha" before "0".
  atLeast = pv: from: from == "0" || cmp pv (parse from) >= 0;
  inSpan = v: span:
    let pv = parse v; in
    atLeast pv span.from && (
      if span.kind == "before" then cmp pv (parse span.to) < 0
      else if span.kind == "through" then cmp pv (parse span.to) <= 0
      else true);

  # The OSV schema's IncludedInVersions || IncludedInRanges for one affected[] entry.  The ...With forms take the
  # function that parses a version, so a caller with many versions can pass a memoized one.
  eventVersion = e: e.introduced or e.fixed or e.last_affected or e.limit;
  rangeAffectedWith = parseV: pv: range:
    let
      events = range.events or [ ];
      eventLess = a: b:
        let x = eventVersion a; y = eventVersion b; in
        if x == "0" then y != "0" else if y == "0" then false else cmp (parseV x) (parseV y) < 0;
      from = v: v == "0" || cmp pv (parseV v) >= 0;
      limits = builtins.filter (e: e ? limit) events;
      beforeLimits = limits == [ ] || any (e: cmp pv (parseV e.limit) < 0) limits;
      walk = vulnerable: e:
        if e ? introduced then (if from e.introduced then true else vulnerable)
        else if e ? fixed then (if cmp pv (parseV e.fixed) >= 0 then false else vulnerable)
        else if e ? last_affected then (if cmp pv (parseV e.last_affected) > 0 then false else vulnerable)
        else vulnerable;
    in (range.type or "ECOSYSTEM") == "ECOSYSTEM" && beforeLimits && foldl' walk false (sort eventLess events);
  rangeAffected = rangeAffectedWith parse;
  osvAffectedWith = parseV: v: affected:
    builtins.elem v (affected.versions or [ ]) || (let pv = parseV v; in any (rangeAffectedWith parseV pv) (affected.ranges or [ ]));
  osvAffected = osvAffectedWith parse;
in
{
  inherit parse cmp compare inSpan osvAffected osvAffectedWith rangeAffected rangeAffectedWith;
}
