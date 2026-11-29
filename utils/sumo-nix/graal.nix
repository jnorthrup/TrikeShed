# The standing program of the sumo-nix isolate: nix-truffle --serve, the Graal arm of mlir-nix. The parent instance evaluates it
# once and calls `reconcile`; the isolate stays warm between calls.
#
#   import ./graal.nix { sumoNix = /pinned/sumo-nix; kifs = [ /path/Merge.kif /path/Mid-level-ontology.kif ]; }
#
# SUMO's classes come from the pinned sumo-nix tables (upstream.pins) over the KIF text. Three pointcuts reach into the parent
# instance, each by the name that the parent answers to:
#   ontology/nodes   what curation and ingest hold: [ { term, classes, options, role, context } ]; `classes` is empty where a term is unmapped,
#                    `options` are the classes that the parent offers for it (the senses of the term), `role` is { relation, position }
#                    where the term stood as an argument of a relation, or null
#   ontology/mint    one unmapped node, with the options that class reasoning kept: the oracle's choice among them, a list of class names,
#                    or null where no oracle is available. The oracle chooses from a closed set; it does not write class names.
#   ontology/retain  a mapping that class reasoning kept: { term, classes, via }; the parent retains it and answers its identity
# A proposal is a claim, not a fact: a class stands only where it is a class of the tables and fits the domain that the node's role
# asks of it. A node that nothing proposes for stays unmapped: absence is not refutation.
{ sumoNix, kifs }:
let
  inherit (builtins) all attrNames attrValues concatMap elem filter hashFile hostCall isNull length listToAttrs map readFile toString;

  pinned = file: hash:
    assert hashFile "sha256" (sumoNix + "/${file}") == hash;
    sumoNix + "/${file}";
  kif = import (pinned "kif.nix" "49f00592b7f33bd029975c29af0dbf58a448b4af8e770dc7327765ccac370ac6");
  sumo = import (pinned "sumo.nix" "63fe9b816ec598af9a5d4240cb99e5a46714b84b45f3dc726c77c3c9ef4cfbbb") {
    forms = concatMap (file: kif.parse (readFile file)) kifs;
  };

  unique = xs: attrNames (listToAttrs (map (name: { inherit name; value = null; }) xs));

  # Every class of the tables: one that has a parent, and one that is only a parent (a root).
  class = listToAttrs (map (name: { inherit name; value = true; }) (attrNames sumo.parents ++ concatMap (ps: ps) (attrValues sumo.parents)));
  known = c: class ? ${c};

  # The class that a role asks of its argument: (domain relation position class); null where the tables ask none.
  domain = role: if isNull role then null else (sumo.domains.${role.relation} or { }).${toString role.position} or null;
  fits = n: c: let d = domain (n.role or null); in isNull d || sumo.isSubclass c d || sumo.isSubclass d c;

  closure = cs: unique (concatMap (c: [ c ] ++ (sumo.ancestors.${c} or [ ])) cs);

  mint = n:
    let
      # The closed set that the oracle chooses from: the candidates that the parent offers (the senses of the term), less those that
      # class reasoning drops, a class that is not in the tables or that does not fit the domain of the node's role.
      offered = n.options or [ ];
      options = filter (c: known c && fits n c) offered;
      proposed = if options == [ ] then null
        else hostCall "ontology/mint" { inherit (n) term options; context = n.context or ""; role = n.role or null; };
      claims = if isNull proposed then [ ] else proposed;
      kept = filter (c: elem c options) claims;
    in
    {
      status = if kept == [ ] then "unmapped" else "minted";
      classes = kept;
      inherit options claims;
      outside = filter (c: !(elem c options)) claims;
      unknown = filter (c: !(known c)) offered;
      misfit = filter (c: known c && !(fits n c)) offered;
    } // (if kept == [ ] then { } else { retained = hostCall "ontology/retain" { inherit (n) term; classes = kept; via = "sumo-nix"; }; });

  resolve = n:
    let
      cs = n.classes or [ ];
      unknown = filter (c: !(known c)) cs;
      misfit = filter (c: known c && !(fits n c)) cs;
    in
    if cs == [ ] then mint n
    else if unknown != [ ] then { status = "unknown-class"; classes = cs; inherit unknown; }
    else if misfit != [ ] then { status = "misfit"; classes = cs; inherit misfit; domain = domain (n.role or null); }
    else { status = "resolved"; classes = cs; closure = closure cs; };
in
{
  inherit sumo;

  # One pass over what the parent holds: each node by the verdict of class reasoning, in the parent's order.
  reconcile = q: map (n: { inherit (n) term; } // resolve n) (hostCall "ontology/nodes" q);

  # Reads the tables once so that the first pass is not the one that pays; the count of classes.
  warm = _: length (attrNames class);

  # What the tables were read from.
  identity = _: { kifs = map (file: { path = toString file; sha256 = hashFile "sha256" file; }) kifs; };
}
