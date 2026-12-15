# The laws of preload.nix, checked by mlnix: mlnix instantiate --eval --strict utils/mlnix/preload-test.nix
let
  p = import ./preload.nix;
  s = p.series [10 20 30];
  scanned = p.scan "a { b \" } \" c }";
  nested = p.scan "}";
  paired = p.scan "{ {} }";
  escaped = p.scan "{ \"a\\\"}\" }";
  interp = p.scan "\"pre-\${x}-post\"";
  comment = p.scan "# \" x \" and { y\n1";
  indented = p.scan "''a \" b''";
  letBand = p.scan "let x = 1; in x";
  sorted = p.series [10 20 30];
  cur = p.cursor ["a" "b"] (p.series [{a = 1; b = 2;} {a = 3; b = 4;}]);
in
assert p.size s == 3;
assert p.at s 1 == 20;
assert p.toList (p.slice s 1 2) == [20 30];
assert p.fold (a: b: a + b) 0 s == 60;
assert p.toList (p.alpha s (x: x * 2)) == [20 40 60];
assert p.toList (p.where (x: x > 15) s) == [20 30];
assert p.size p.empty == 0;
# take and drop clamp; reversed, contains, zipnext and sorted agree with the list they view
assert p.toList (p.take 2 s) == [10 20];
assert p.toList (p.take 9 s) == [10 20 30];
assert p.toList (p.drop 1 s) == [20 30];
assert p.toList (p.drop 9 s) == [ ];
assert p.toList (p.reversed s) == [30 20 10];
assert p.contains 20 s;
assert !(p.contains 40 s);
assert p.size (p.zipnext s) == 2;
assert p.fst (p.at (p.zipnext s) 0) == 10;
assert p.snd (p.at (p.zipnext s) 1) == 30;
assert p.toList (p.sorted (a: b: a > b) s) == [30 20 10];
# binary search: the index, or -insertion - 1
assert p.bisect (a: b: a - b) 20 sorted == 1;
assert p.bisect (a: b: a - b) 25 sorted == -3;
assert p.bisect (a: b: a - b) 5 sorted == -1;
# a cursor's columns are alpha over its rows, its facets single cells
assert p.toList (cur.column "a") == [1 3];
assert cur.facet "b" 1 == 4;
# a } inside a string is not a close; the string is a band of its own
assert scanned.depth == 0;
assert p.toList scanned.bands == [(p.join 2 14) (p.join 6 10)];
# each band is a Join of open and close, ordered by open
assert p.toList paired.bands == [(p.join 0 5) (p.join 2 3)];
# a \" inside a string does not close it
assert p.toList escaped.bands == [(p.join 0 9) (p.join 2 7)];
# an interpolation is a band inside its string's band
assert p.toList interp.bands == [(p.join 0 14) (p.join 6 8)];
# a comment is skipped; an indented string is a band, closed at its first closing quote
assert p.toList comment.bands == [ ];
assert p.toList indented.bands == [(p.join 0 7)];
# a let band closes at its in
assert p.toList letBand.bands == [(p.join 0 11)];
assert p.fst (p.join 1 2) == 1;
assert p.snd (p.join 1 2) == 2;
# either reads one side of a sum
assert p.either (x: x + 1) (x: x * 2) (p.left 3) == 4;
assert p.either (x: x + 1) (x: x * 2) (p.right 3) == 6;
assert p.eitherLeft (p.left 1) && !(p.eitherRight (p.left 1));
assert p.eitherRight (p.right 1);
# a close with no open goes negative, as the scanner reports it
assert nested.depth == -1;
assert p.toList nested.bands == [ ];
# balanced says what Confix's scan says: a closer with no opener or a band left open is not
assert !nested.balanced;
assert !(p.scan "let x = 1;").balanced;
assert (p.scan "{ \"a\" }").balanced;
assert (p.scan "").balanced;
"preload: ok"
