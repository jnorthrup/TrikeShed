# The SUMO corpus the JVM jar carries as resources (build.gradle.kts: fetchSumoCorpus): the files a pins file names,
# fetched from ontologyportal/sumo at the pinned commit by the sha256 of each, laid out under sumo/ with the pins file
# itself as sumo/corpus.pins (Gradle writes that last, once every file is in).  A fixed-output fetch per file: a changed
# upstream is a hash mismatch, not a changed jar.
#
#   import ./sumo.nix { pins = <utils/sumo/sumo-corpus.pins>; }  ->  a directory with sumo/Merge.kif, sumo/corpus.pins, ...
{ pins, into ? "sumo", system ? builtins.currentSystem }:
let
  inherit (builtins) concatStringsSep elemAt filter head isList isString map match split readFile;
  fetchurl = import <nix/fetchurl.nix>;
  lines = filter isString (split "\n" (readFile pins));
  ref = head (concatLists' (map (l: let m = match "#[ \t]*ref[ \t]*=[ \t]*([0-9a-f]{40})[ \t]*" l; in if m == null then [ ] else m) lines));
  concatLists' = builtins.concatLists;
  rows = concatLists' (map (l: let m = match "([0-9a-f]{64})[ \t]+([A-Za-z0-9_./-]+\\.(kif|txt))[ \t]*" l; in
    if m == null then [ ] else [ { sha256 = elemAt m 0; path = elemAt m 1; } ]) lines);
  fetched = map (r: r // {
    file = fetchurl { url = "https://raw.githubusercontent.com/ontologyportal/sumo/${ref}/${r.path}"; inherit (r) sha256; name = baseNameOf r.path; };
  }) rows;
  pinsFile = builtins.path { path = pins; name = "sumo-corpus.pins"; };
in
derivation {
  name = "sumo-corpus-resources";
  inherit system;
  builder = "/bin/sh";
  args = [ "-c" ("set -e\n/bin/mkdir -p \"$out/${into}\"\n"
    + concatStringsSep "\n" (map (r: "/bin/mkdir -p \"$out/${into}/${dirOf r.path}\" && /bin/cp ${r.file} \"$out/${into}/${r.path}\"") fetched)
    + "\n/bin/cp ${pinsFile} \"$out/${into}/corpus.pins\"") ];
}
