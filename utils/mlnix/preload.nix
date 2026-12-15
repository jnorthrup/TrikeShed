# TrikeShed's algebra in Nix: a Series is a size and an index function, and what PRELOAD builds
# from it. This is the outer-nix side of a benchmark against the inner-mlir parser - a faithful
# model of the shape, not a port of any C++ or Kotlin line.
rec {
  series = xs: {
    size = builtins.length xs;
    at = i: builtins.elemAt xs i;
  };

  empty = {
    size = 0;
    at = i: throw "empty series has no element ${toString i}";
  };

  # Join, the one binary composition: a pair with two projections.
  join = a: b: {
    fst = a;
    snd = b;
  };
  fst = j: j.fst;
  snd = j: j.snd;

  # Either, the other sum: one of two things, read by the matching function.
  left = x: {tag = "left"; value = x;};
  right = x: {tag = "right"; value = x;};
  eitherLeft = e: e.tag == "left";
  eitherRight = e: e.tag == "right";
  either = onLeft: onRight: e: if e.tag == "left" then onLeft e.value else onRight e.value;
  eitherFold = either;

  size = s: s.size;
  at = s: i: s.at i;

  # No copy: a slice is the same elements under a narrower index.
  slice = s: from: len: {
    size = len;
    at = i:
      if i < 0 || i >= len then throw "slice: index ${toString i} outside ${toString len}"
      else s.at (from + i);
  };

  # alpha: the same shape, each element read through f.
  alpha = s: f: {
    size = s.size;
    at = i: f (s.at i);
  };

  toList = s: builtins.genList s.at s.size;

  # One primop loop, not one Nix call per element: foldl' keeps a long series off the call stack.
  fold = f: init: s: builtins.foldl' f init (toList s);

  where = pred: s: series (builtins.filter pred (toList s));

  # take and drop clamp their count to the series, as TrikeShed's do.
  take = k: s: slice s 0 (if k < 0 then 0 else if k > s.size then s.size else k);
  drop = k: s: let
    n = if k < 0 then 0 else if k > s.size then s.size else k;
  in slice s n (s.size - n);

  reversed = s: {
    size = s.size;
    at = i: s.at (s.size - 1 - i);
  };

  contains = x: s: fold (acc: y: acc || y == x) false s;

  # zipnext: each element with the one after it; one shorter.
  zipnext = s: {
    size = if s.size == 0 then 0 else s.size - 1;
    at = i: join (s.at i) (s.at (i + 1));
  };

  sorted = cmp: s: series (builtins.sort cmp (toList s));

  # Binary search over a series sorted by cmp: the index of x, or -insertion - 1.
  bisect = cmp: x: s: let
    go = lo: hi:
      if lo >= hi then -lo - 1
      else let
        mid = (lo + hi) / 2;
        c = cmp x (s.at mid);
      in
      if c == 0 then mid
      else if c < 0 then go lo mid
      else go (mid + 1) hi;
  in go 0 s.size;

  # A cursor: named columns over a series of rows. A column is alpha over the
  # rows, so it copies nothing; a facet is one cell by row and column.
  cursor = columns: rows: {
    inherit columns;
    size = rows.size;
    column = name: alpha rows (r: r.${name});
    facet = name: i: (rows.at i).${name};
  };

  # The confix band scan: the delimiters of a text, as mlnix's Confix defines them
  # (include/Nix/Confix.h): { [ ( ... } ] ), a string, an indented string, a ${...}
  # interpolation and a let ... in each open a band. Comments are skipped, a \ escapes inside
  # a string, and ''${ ''' ''\ are literal inside an indented string. Each band is a Join of
  # its open and close index, ordered by open; balanced is false when a band never closed or a
  # closer matched nothing, which is when Confix's own scan fails.
  # A let is found as a whole word in code, so a set attribute named let would hide one in;
  # that is the degree of faithfulness this model has.
  # The text is walked by builtins.foldl' over its indices, not by Nix recursion, so its length
  # is not limited by the evaluator's call depth.
  scan = text: let
    n = builtins.stringLength text;
    ch = i: builtins.substring i 1 text;
    idChar = c: builtins.match "[A-Za-z0-9_'-]" c != null;
    wordAt = i: w:
      builtins.substring i (builtins.stringLength w) text == w
      && (i == 0 || !(idChar (ch (i - 1))))
      && (i + builtins.stringLength w >= n || !(idChar (ch (i + builtins.stringLength w))));
    closeBand = state: i: state // {
      bands = [(join ((builtins.head state.stack).open) i)] ++ state.bands;
      stack = builtins.tail state.stack;
    };
    step = state: i:
      let
        c = ch i;
        c1 = if i + 1 < n then ch (i + 1) else "";
        c2 = if i + 2 < n then ch (i + 2) else "";
      in
      if state.skip > 0 then state // {skip = state.skip - 1;}
      else if state.escape then state // {escape = false;}
      else if state.mode == "line" then
        (if c == "\n" then state // {mode = "code";} else state)
      else if state.mode == "block" then
        (if c == "*" && c1 == "/" then state // {mode = "code"; skip = 1;} else state)
      else if state.mode == "string" then
        (if c == "\\" then state // {escape = true;}
         else if c == "\"" then (closeBand state i) // {mode = "code";}
         else if c == "$" && c1 == "{" then state // {
           mode = "code";
           stack = [{kind = "interp"; open = i + 1; back = "string";}] ++ state.stack;
           skip = 1; # the { of ${ is the band's opening delimiter, not a bracket
         }
         else state)
      else if state.mode == "ind" then
        (if c == "'" && c1 == "'" then
           (if c2 == "$" || c2 == "'" || c2 == "\\" then state // {skip = 2;} # a literal, not a close
            else (closeBand state i) // {mode = "code"; skip = 1;})
         else if c == "$" && c1 == "{" then state // {
           mode = "code";
           stack = [{kind = "interp"; open = i + 1; back = "ind";}] ++ state.stack;
           skip = 1;
         }
         else state)
      else if c == "#" then state // {mode = "line";}
      else if c == "/" && c1 == "*" then state // {mode = "block"; skip = 1;}
      else if c == "l" && wordAt i "let" then state // {
        lets = [i] ++ state.lets;
        skip = 2;
      }
      else if c == "i" && wordAt i "in" && state.lets != [] then state // {
        lets = builtins.tail state.lets;
        bands = [(join (builtins.head state.lets) i)] ++ state.bands;
        skip = 1;
      }
      else if c == "'" && c1 == "'" then state // {
        mode = "ind";
        stack = [{kind = "ind"; open = i;}] ++ state.stack;
        skip = 1;
      }
      else if c == "\"" then state // {
        mode = "string";
        stack = [{kind = "string"; open = i;}] ++ state.stack;
      }
      else if c == "{" || c == "[" || c == "(" then state // {
        depth = state.depth + 1;
        stack = [{kind = "bracket"; open = i;}] ++ state.stack;
      }
      else if c == "}" || c == "]" || c == ")" then
        (if state.stack == []
         then state // {
           depth = state.depth - 1;
           unmatched = state.unmatched + 1;
         }
         else let top = builtins.head state.stack; in
           if top.kind == "bracket"
           then (closeBand state i) // {depth = state.depth - 1;}
           else if top.kind == "interp"
           then (closeBand state i) // {mode = top.back;}
           else (closeBand state i) // {mode = "code";})
      else state;
    initial = {
      mode = "code";
      escape = false;
      skip = 0;
      lets = [];
      depth = 0;
      unmatched = 0;
      stack = [];
      bands = [];
    };
    final = builtins.foldl' step initial (builtins.genList (i: i) n);
  in {
    inherit (final) depth;
    balanced = final.stack == [] && final.unmatched == 0 && final.lets == [];
    bands = series (builtins.sort (a: b: a.fst < b.fst) final.bands);
  };
}
