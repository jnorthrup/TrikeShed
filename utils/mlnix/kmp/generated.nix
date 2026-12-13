# The Forge assets, as Kotlin: build.gradle.kts's generateForgeAssets, in Nix, to the byte.  It reads web/index.html,
# web/styles.css and the bundle allowlist from src/commonMain/resources and writes, per file, the Kotlin objects Gradle's
# task writes (package borg.trikeshed.forge.generated): `<Name>_<i>` objects each holding up to 5,000 bytes as
# byteArrayOf(...) literals, `<Name>` assembling them, ForgeAssets, ForgeResourceBundle.  The text of each generated file
# is the task's text, character for character (checked against build/generated/source/forgeAssets, the task's own
# output: cmp finds no difference), so the classes compile to Gradle's.
#
# A file's bytes come from `od -An -v -t u1` (unsigned, one number per byte), made signed as Kotlin's Byte.toString
# prints them: a function of the file's bytes, read by procRun at evaluation.
#
#   import ./generated.nix { resources = <src/commonMain/resources>; }  ->  [ store paths of .kt files ]
{ resources, system ? builtins.currentSystem }:
let
  inherit (builtins) concatLists concatStringsSep elemAt filter genList length pathExists split;
  # a generated file: its name (the class's SourceFile attribute carries it, so it must be Gradle's) and its text
  toFile = name: text: { inherit name; src = builtins.toFile "forge-${name}" text; };
  bundleAllowlist = [
    "confix/job-nexus.schema.json"
    "openapi/htx-general.openapi.yaml"
    "openapi/forge-host.openapi.yaml"
    "openapi/couch-oroboros.openapi.yaml"
    "hermes/wiki-trainer/1A/manifest.json"
    "hermes/wiki-trainer/1A/raw/train-explicit-cause-pass.md"
    "hermes/wiki-trainer/1A/raw/train-cooccurrence-fail.md"
    "hermes/wiki-trainer/1A/raw/validation-if-then-pass.md"
    "hermes/wiki-trainer/1A/raw/validation-reversed-cause-fail.md"
    "hermes/wiki-trainer/1A/nlp/dependencies.jsonl"
    "hermes/wiki-trainer/1A/translation/round-trips.jsonl"
    "hermes/wiki-trainer/1A/nars/causal-decisions.jsonl"
    "hermes/wiki-trainer/1A/analysis/performance-watermark.json"
    "hermes/wiki-trainer/1A/deliverable/oroboros-actual-to-greenfield.json"
    "hermes/wiki-trainer/1A/wiki/index.md"
    "hermes/wiki-trainer/1A/wiki/patterns/grounded-causal-link.md"
    "hermes/wiki-trainer/1A/wiki/logs.md"
    "hermes/wiki-trainer/1A/wiki/skill-impact.md"
    "hermes/wiki-trainer/1A/candidate/grounded-causal-link/SKILL.md"
    "hermes/wiki-trainer/1A/candidate/grounded-causal-link/PURPOSE.md"
    "hermes/wiki-trainer/1A/validation/expected-results.json"
  ];
  header = "package borg.trikeshed.forge.generated\n\n";
  chunkSize = 5000;

  # the file's bytes, signed, as strings of digits (od prints unsigned bytes apart by spaces; its signed form runs
  # negative numbers together)
  bytes = rel:
    let
      out = (builtins.procRun { prog = "/usr/bin/od"; args = [ "-An" "-v" "-t" "u1" (toString (resources + "/${rel}")) ]; }).stdout;
      signed = x: let n = builtins.fromJSON x; in toString (if n > 127 then n - 256 else n);
    in map signed (filter (x: x != "" && builtins.isString x) (split "[ \n]+" out));
  slice = xs: from: n: genList (i: elemAt xs (from + i)) (if from + n > length xs then length xs - from else n);

  # createByteArray(name, bytes): the chunk objects, then the object that assembles them; the files' names and texts
  byteArray = name: rel:
    let
      bs = bytes rel;
      count = length bs;
      nChunks = (count + chunkSize - 1) / chunkSize;
      chunk = i: slice bs (i * chunkSize) chunkSize;
      indices = genList (i: i) nChunks;
    in
    map (i: toFile "${name}_${toString i}.kt"
      "${header}internal object ${name}_${toString i} {\n    val data: ByteArray = byteArrayOf(\n        ${concatStringsSep "," (chunk i)}\n    )\n}\n") indices
    ++ [ (toFile "${name}.kt" (
      "${header}internal object ${name} {\n    val data: ByteArray get() {\n        val size = ${toString count}\n        val arr = ByteArray(size)\n        var offset = 0\n"
      + concatStringsSep "" (map (i: "        ${name}_${toString i}.data.copyInto(arr, offset)\n        offset += ${toString (length (chunk i))}\n") indices)
      + "        return arr\n    }\n}\n")) ];

  present = rel: pathExists (resources + "/${rel}");
  baked = map (e: { inherit (e) key; name = "ForgeResource_${toString e.i}"; })
    (filter (e: present e.key) (genList (i: { inherit i; key = elemAt bundleAllowlist i; }) (length bundleAllowlist)));
  all =
    byteArray "ForgeAssetsHtml" "web/index.html"
    ++ byteArray "ForgeAssetsCss" "web/styles.css"
++ [ (toFile "ForgeAssets.kt" (
  "${header}internal object ForgeAssets {\n    val indexHtml: String by lazy { ForgeAssetsHtml.data.decodeToString() }\n    val stylesCss: String by lazy { ForgeAssetsCss.data.decodeToString() }\n}\n")) ]
++ concatLists (map (b: byteArray b.name b.key) baked)
++ [ (toFile "ForgeResourceBundle.kt" (
  "${header}/** Common resources baked by generateForgeAssets (CommonResources layer 1). */\ninternal object ForgeResourceBundle {\n    val map: Map<String, ByteArray> by lazy { mapOf(\n"
  + concatStringsSep "" (map (b: "        \"${b.key}\" to ${b.name}.data,\n") baked)
  + "    ) }\n}\n")) ]
  ;
  # the files together under their own names: a class records its source file's name, and a toFile's has a hash in it
  tree = derivation {
    name = "forge-assets-kotlin";
    inherit system;
    builder = "/bin/sh";
    args = [ "-c" ("set -e\n/bin/mkdir -p \"$out\"\n" + concatStringsSep "\n" (map (e: "/bin/cp ${e.src} \"$out/${e.name}\"") all)) ];
  };
in
map (e: "${tree}/${e.name}") all
