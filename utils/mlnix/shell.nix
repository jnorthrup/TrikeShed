# The nix-std shell prims, as pure Nix: the values a lowered bash line names.
# NixStd (TrikeShed, borg.trikeshed.host) renders a line as applications of these.
# Nothing here executes a command: run is a record, and pipe/and/or/seq are plans.
{
  noop = { kind = "noop"; };

  run = spec: {
    kind = "run";
    argv = spec.argv;
    redirects = spec.redirects or [ ];
  };

  eval = text: { kind = "eval"; inherit text; __toString = self: "eval:${text}"; };

  var = name: { kind = "var"; inherit name; __toString = self: name; };

  pipe = left: right: { kind = "pipe"; inherit left right; };
  and = left: right: { kind = "and"; inherit left right; };
  or = left: right: { kind = "or"; inherit left right; };
  seq = left: right: { kind = "seq"; inherit left right; };

  # A word's pieces, each coerced, joined: the pieces come as one list because Nix has no variadic function.
  concat = pieces: builtins.concatStringsSep "" (map toString pieces);

  # What a redirect does to a plan: the stream it moves, and the target word when there is one.
  redirect = plan: stream: target: { kind = "redirect"; inherit plan stream target; };

  # The plan's user: the host takes it, so print is the plan itself.
  print = plan: plan;
}
