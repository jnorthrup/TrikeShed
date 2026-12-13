# A Maven resolver in Nix: POMs (Maven's model) and Gradle Module Metadata (the JSON a Kotlin Multiplatform library
# publishes beside its POM), read straight from a Maven repository.  No Gradle, no Maven, no JVM: Nix fetches the
# metadata and reads it.
#
# Resolving is a LOCK-time act.  It fetches without a hash (builtins.fetchurl: impure, `mlnix eval` allows it) and
# its answer is data, `maven.lock.json` (lock.nix).  The build never resolves: it fetches the locked files by their
# sha256 (fixed-output), as a package-lock does.
#
#   r = import ./maven.nix { repositories = [ "https://repo1.maven.org/maven2" ]; }
#   r.resolve { roots = [ "g:a:v" ]; consumer = r.consumers.jvmApi; exclude = [ "g:a" ]; }
#   -> [ { id = "g:a:v"; group; artifact; version; files = [ { rel; sha256; } ]; meta = [ { rel; sha256; } ]; } ]
#
# What it reads, and how it chooses (Gradle's resolution, which a Kotlin Multiplatform library is published for):
#   - a POM that carries Gradle's marker comment ("published-with-gradle-metadata") has a `.module` beside it, and the
#     module's variants are chosen by the consumer's attributes (usage, category, platform type, native target, JVM
#     version); a variant's `available-at` is a redirect to the target's own module (kotlinx-coroutines-core ->
#     kotlinx-coroutines-core-jvm), and its `dependencies` and `dependencyConstraints` are the graph's edges;
#   - any other POM is Maven's: the parent chain, properties, dependencyManagement with BOM imports, scopes (compile
#     in both usages, runtime only at run time; provided, test and optional never), exclusions, `pom` packaging;
#   - versions mediate by the highest requested (Gradle's rule; Maven's nearest-wins differs only where a library
#     depends on a lower version of what the build also asks for), in rounds until no version changes;
#   - versions compare in Maven's order (version.nix).
{ repositories ? [ "https://repo1.maven.org/maven2" ] }:
let
  inherit (builtins) all any attrNames concatLists concatStringsSep elem elemAt filter foldl' fromJSON genericClosure
    hashFile head isList isString length listToAttrs map match readFile replaceStrings sort split stringLength substring tail;
  mv = import ./version.nix;

  # which repository holds a file: the first that answers a HEAD for it.  One repository needs no probe.
  holds = rel: url:
    (builtins.procRun { prog = "/usr/bin/curl"; args = [ "-s" "-I" "-L" "-o" "/dev/null" "-w" "%{http_code}" "-f" "${url}/${rel}" ]; }).status == 0;
  repoOf = rel: if length repositories == 1 then head repositories
    else let found = filter (holds rel) repositories; in
      if found == [ ] then throw "maven.nix: no repository holds ${rel}" else head found;
  fetch = rel: builtins.fetchurl "${repoOf rel}/${rel}";
  sha256Of = rel: hashFile "sha256" (fetch rel);

  # ---- coordinates
  path = g: a: v: "${replaceStrings [ "." ] [ "/" ] g}/${a}/${v}";
  fileOf = g: a: v: ext: "${path g a v}/${a}-${v}.${ext}";
  parseId = id:
    let p = match "([^:]+):([^:]+):([^:]+)" id; in
    if p == null then throw "maven.nix: ${id} is not group:artifact:version" else
    { group = elemAt p 0; artifact = elemAt p 1; version = elemAt p 2; };
  newer = a: b: if a == null then b else if b == null then a else if mv.compare a b >= 0 then a else b;

  # ---- a little XML: the tags a POM is read by, in documents that nest none of the tags below inside themselves
  strs = xs: filter isString xs;
  trim = s: let m = match "[ \n\r\t]*([^ \n\r\t]|[^ \n\r\t].*[^ \n\r\t])[ \n\r\t]*" s; in if m == null then "" else head m;
  inner = tag: s:
    let p = split "<${tag}>" s; in
    if length p < 3 then null else head (strs (split "</${tag}>" (elemAt p 2)));
  blocks = tag: s: map (x: head (strs (split "</${tag}>" x))) (tail (strs (split "<${tag}>" s)));
  without = tag: s:
    let p = strs (split "<${tag}>" s); in
    head p + concatStringsSep "" (map (x: concatStringsSep "</${tag}>" (tail (strs (split "</${tag}>" x)))) (tail p));
  stripComments = s:
    let p = strs (split "<!--" s); in
    head p + concatStringsSep "" (map (x: concatStringsSep "-->" (tail (strs (split "-->" x)))) (tail p));
  properties = s: listToAttrs (map (m: { name = trim (head m); value = trim (elemAt m 1); })
    (filter isList (split "<([A-Za-z0-9_.-]+)>([^<]*)</[A-Za-z0-9_.-]+>" s)));
  interpolate = ps: s:
    let
      names = attrNames ps;
      pass = replaceStrings (map (k: "\${${k}}") names) (map (k: ps.${k}) names);
    in pass (pass (pass (pass s)));
  # a version range's lower bound: [1.0,2.0) and [1.0,) ask for 1.0, [1.0] for 1.0, (,1.0] for nothing
  rangeLow = v:
    if v == null then null
    else if match "[\\[(].*" v == null then v
    else let low = trim (head (strs (split "," (replaceStrings [ "[" "(" "]" ")" ] [ "" "" "" "" ] v)))); in
      if low == "" then null else low;

  # ---- Maven's model of one POM, parents and BOM imports folded in
  depOf = I: blk:
    let f = tag: let x = inner tag blk; in if x == null then null else I (trim x); in
    { group = f "groupId"; artifact = f "artifactId"; version = f "version"; scope = f "scope"; type = f "type";
      classifier = f "classifier"; optional = f "optional" == "true";
      exclusions = map (e: { group = I (trim (inner "groupId" e)); artifact = I (trim (inner "artifactId" e)); }) (blocks "exclusion" blk); };
  dmKey = d: "${d.group}:${d.artifact}${if d.classifier == null then "" else ":" + d.classifier}";

  effective = g: a: v:
    let
      top = without "build" (without "profiles" (without "reporting" (without "distributionManagement"
        (stripComments (readFile (fetch (fileOf g a v "pom")))))));
      noDm = without "dependencyManagement" top;
      own = without "parent" (without "dependencies" (without "properties" noDm));
      parentBlk = inner "parent" top;
      parentGav = if parentBlk == null then null else
        { g = trim (inner "groupId" parentBlk); a = trim (inner "artifactId" parentBlk); v = trim (inner "version" parentBlk); };
      parent = if parentGav == null then null else effective parentGav.g parentGav.a parentGav.v;
      pick = tag: fallback: let x = inner tag own; in if x == null then fallback else trim x;
      pg = pick "groupId" (if parent == null then g else parent.group);
      pv = pick "version" (if parent == null then v else parent.version);
      ps = (if parent == null then { } else parent.props)
        // properties (let x = inner "properties" noDm; in if x == null then "" else x)
        // { "project.groupId" = pg; "project.artifactId" = a; "project.version" = pv; "pom.groupId" = pg; "pom.version" = pv;
             "groupId" = pg; "version" = pv; }
        // (if parentGav == null then { } else { "project.parent.version" = parentGav.v; "project.parent.groupId" = parentGav.g; "parent.version" = parentGav.v; });
      I = interpolate ps;
      depsOf = blk: if blk == null then [ ] else map (depOf I) (blocks "dependency" (let x = inner "dependencies" blk; in if x == null then "" else x));
      importedDm = foldl' (acc: i: acc // i) { } (map (d: (effective d.group d.artifact d.version).dmSet)
        (filter (d: d.scope == "import" && d.type == "pom") (depsOf (inner "dependencyManagement" top))));
      ownDm = listToAttrs (map (d: { name = dmKey d; value = d; }) (filter (d: d.scope != "import") (depsOf (inner "dependencyManagement" top))));
      dmSet = importedDm // (if parent == null then { } else parent.dmSet) // ownDm;
      managed = d: let m = dmSet.${dmKey d} or dmSet."${d.group}:${d.artifact}" or null; in
        if m == null then d else d // {
          version = if d.version == null then m.version else d.version;
          scope = if d.scope == null then m.scope else d.scope;
          exclusions = if d.exclusions == [ ] then m.exclusions else d.exclusions;
        };
    in {
      group = pg; artifact = a; version = pv; props = ps; inherit dmSet;
      packaging = let x = inner "packaging" own; in if x == null then "jar" else trim x;
      deps = map managed (depsOf top);
    };

  # ---- consumers: what a compilation asks of a module's variants (Gradle's attributes)
  usage = "org.gradle.usage";
  consumers = {
    # a JVM compile classpath: java-api (java-runtime where a module offers nothing else)
    jvmApi = { scope = "api"; usage = [ "java-api" "java-runtime" ]; jvm = 25;
      eq = { "org.gradle.category" = "library"; "org.jetbrains.kotlin.platform.type" = "jvm"; "org.gradle.libraryelements" = "jar"; }; };
    jvmRuntime = { scope = "runtime"; usage = [ "java-runtime" ]; jvm = 25;
      eq = { "org.gradle.category" = "library"; "org.jetbrains.kotlin.platform.type" = "jvm"; "org.gradle.libraryelements" = "jar"; }; };
    # the common source set's compilation: each library's metadata jar (a klib of commonMain per shared source set)
    metadata = { scope = "api"; usage = [ "kotlin-metadata" ]; jvm = null;
      eq = { "org.gradle.category" = "library"; "org.jetbrains.kotlin.platform.type" = "common"; }; };
    # a Kotlin/Wasm compilation for one target (js or wasi): klibs
    wasm = target: { scope = "api"; usage = [ "kotlin-api" ]; jvm = null;
      eq = { "org.gradle.category" = "library"; "org.jetbrains.kotlin.platform.type" = "wasm"; "org.jetbrains.kotlin.wasm.target" = target; }; };
    # a Kotlin/Native compilation for one target (konan name, e.g. macos_arm64): klibs
    native = target: { scope = "api"; usage = [ "kotlin-api" ]; jvm = null;
      eq = { "org.gradle.category" = "library"; "org.jetbrains.kotlin.platform.type" = "native"; "org.jetbrains.kotlin.native.target" = target; }; };
  };

  attrOf = v: v.attributes or { };
  compatible = c: v:
    let at = attrOf v; in
    all (k: !(at ? ${k}) || at.${k} == c.eq.${k}) (attrNames c.eq)
    && (!(at ? ${usage}) || elem at.${usage} c.usage)
    && (c.jvm == null || !(at ? "org.gradle.jvm.version") || at."org.gradle.jvm.version" <= c.jvm);
  rank = c: v:
    let
      at = attrOf v;
      u = if at ? ${usage} then (foldl' (acc: i: if acc != null then acc else if elemAt c.usage i == at.${usage} then i else null) null (builtins.genList (i: i) (length c.usage))) else length c.usage;
      extra = length (filter (k: !(c.eq ? ${k}) && k != usage && k != "org.gradle.jvm.version") (attrNames at));
    in [ u extra ];
  pickVariant = c: id: m:
    let
      ok = filter (compatible c) m.variants;
      ranked = sort (x: y: (rank c x) < (rank c y)) ok;
    in if ok == [ ] then throw "maven.nix: ${id}: no variant fits the consumer (${concatStringsSep ", " (map (v: v.name) m.variants)})"
      else head ranked;

  # ---- nodes: a module at a version, its files and its edges
  hasGmm = raw: length (split "published-with-gradle-metadata" raw) > 1;
  verOf = d: let v = d.version.strictly or d.version.requires or d.version.prefer or null; in if v == "" then null else v;
  isPlatform = d: elem (d.attributes."org.gradle.category" or "") [ "platform" "enforced-platform" ];
  edgeOf = d: { group = d.group; artifact = d.module; version = verOf d; platform = isPlatform d;
    excludes = map (e: "${e.group or "*"}:${e.module or "*"}") (d.excludes or [ ]); };
  meta = rels: map (rel: { inherit rel; sha256 = sha256Of rel; }) rels;

  # a platform (a BOM): no files and no edges, only versions it constrains
  platformNode = g: a: v:
    let
      id = "${g}:${a}:${v}";
      pomRel = fileOf g a v "pom";
      modRel = fileOf g a v "module";
    in
    if hasGmm (readFile (fetch pomRel)) then
      let
        m = fromJSON (readFile (fetch modRel));
        picked = filter (x: elem ((attrOf x).${"org.gradle.category"} or "") [ "platform" "enforced-platform" ]) m.variants;
        variant = if picked == [ ] then throw "maven.nix: ${id} has no platform variant" else head picked;
      in { inherit id; files = [ ]; meta = meta [ pomRel modRel ]; edges = [ ];
        constraints = map edgeOf ((variant.dependencyConstraints or [ ]) ++ (variant.dependencies or [ ])); }
    else
      { inherit id; files = [ ]; meta = meta [ pomRel ]; edges = [ ];
        constraints = map (d: { group = d.group; artifact = d.artifact; version = rangeLow d.version; excludes = [ ]; platform = false; })
          (filter (d: d.version != null) (builtins.attrValues (effective g a v).dmSet)); };

  node = c: g: a: v:
    let
      id = "${g}:${a}:${v}";
      pomRel = fileOf g a v "pom";
      raw = readFile (fetch pomRel);
      modRel = fileOf g a v "module";
    in
    if hasGmm raw then
      let
        m = fromJSON (readFile (fetch modRel));
        variant = pickVariant c id m;
        at = variant."available-at" or null;
      in
      if at != null then
        { inherit id; files = [ ]; meta = meta [ pomRel modRel ]; constraints = [ ];
          edges = [ { group = at.group; artifact = at.module; version = at.version; excludes = [ ]; } ]; }
      else
        { inherit id; meta = meta [ pomRel modRel ];
          files = map (f: { rel = "${path g a v}/${f.url}"; sha256 = f.sha256; }) (variant.files or [ ]);
          edges = map edgeOf (variant.dependencies or [ ]);
          constraints = map edgeOf (variant.dependencyConstraints or [ ]); }
    else
      let
        e = effective g a v;
        keep = d: !d.optional && d.version != null
          && (d.scope == null || d.scope == "compile" || (c.scope == "runtime" && d.scope == "runtime"))
          && (d.type == null || d.type == "jar" || d.type == "pom");
      in
      { inherit id; meta = meta [ pomRel ]; constraints = [ ];
        files = if e.packaging == "pom" then [ ] else [ { rel = fileOf g a v "jar"; sha256 = sha256Of (fileOf g a v "jar"); } ];
        edges = map (d: { group = d.group; artifact = d.artifact; version = rangeLow d.version;
          excludes = map (x: "${x.group}:${x.artifact}") d.exclusions; }) (filter keep e.deps); };

  excluded = patterns: g: a: any (p: p == "${g}:${a}" || p == "${g}:*" || p == "*:*" || p == "*:${a}") patterns;

  # ---- one round of resolution at the versions chosen so far; the versions the round asks for
  round = { c, roots, exclude, sel }:
    let
      keyOf = e: "${e.group}:${e.artifact}";
      resolved = e: newer e.version (sel.${keyOf e} or null);
      item = excl: e:
        let ver = resolved e; in
        { key = keyOf e; inherit excl; group = e.group; artifact = e.artifact; version = ver; asked = e.version;
          node = if e.platform or false then platformNode e.group e.artifact ver else node c e.group e.artifact ver; };
      visible = it: filter (e: !(excluded (it.excl ++ exclude) e.group e.artifact)) it.node.edges;
      # an edge that names no version waits for one: another edge's, or a platform's constraint
      step = it: map (e: item (it.excl ++ e.excludes) e) (filter (e: resolved e != null) (visible it));
      closure = genericClosure {
        startSet = map (r: item [ ] { inherit (r) group artifact version; excludes = [ ]; }) roots;
        operator = step;
      };
      keys = map (it: it.key) closure;
      pending = builtins.concatMap (it: map keyOf (filter (e: resolved e == null) (visible it))) closure;
      # everything the edges and constraints of the nodes in the closure ask of a module
      asked = foldl' (acc: it:
        foldl' (acc2: e:
          let k = keyOf e; in
          if e.version == null || !(elem k (keys ++ pending)) then acc2 else acc2 // { ${k} = newer (acc2.${k} or null) e.version; })
          acc (it.node.edges ++ it.node.constraints)) { } closure;
      next = listToAttrs (map (it: { name = it.key; value = newer (newer (asked.${it.key} or null) (sel.${it.key} or null)) it.version; }) closure)
        // listToAttrs (map (k: { name = k; value = asked.${k}; }) (filter (k: asked ? ${k}) pending));
      unresolved = filter (k: !(next ? ${k})) pending;
    in { inherit closure next unresolved; };

  resolve = { roots, consumer, exclude ? [ ] }:
    let
      parsed = map parseId roots;
      go = n: sel:
        let r = round { c = consumer; roots = parsed; inherit exclude sel; }; in
        if r.next == sel then
          (if r.unresolved != [ ] then throw "maven.nix: no version for ${toString r.unresolved}" else r.closure)
        else if n == 0 then throw "maven.nix: versions did not settle in 12 rounds"
        else go (n - 1) r.next;
    in map (it: { inherit (it.node) id files meta; inherit (it) group artifact version; }) (go 12 { });
in
{ inherit resolve consumers effective fetch parseId; }
