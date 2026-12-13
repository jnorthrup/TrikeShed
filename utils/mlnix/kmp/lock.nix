# The lock: every Maven file the build reads, by the sha256 of its bytes, written as data.
#
#   mlnix eval --json utils/mlnix/kmp/lock.nix -A lock > utils/mlnix/kmp/maven.lock.json
#
# It resolves project.nix's dependencies (maven.nix) once per configuration, over the network, and nothing else
# touches the network again: the build fetches the locked files by their hashes.  Rerun it when a dependency in
# project.nix changes; `git diff` of the JSON says what moved.
#
#   configurations   NAME -> { modules = [ "g:a:v" ]; classpath = [ path ]; }   the jars and klibs, in graph order
#   files            path -> { repo; sha256; }                                    every file, POMs and .module included,
#                                                                              so the lock is also a Maven repository
{ project ? import ./project.nix }:
let
  inherit (builtins) attrNames concatLists concatMap filter foldl' listToAttrs map mapAttrs match;
  maven = import ./maven.nix { repositories = builtins.attrValues project.repositories; };
  kv = project.kotlin.version;

  # a source set and everything it refines
  closure = names: let
    go = seen: n: if builtins.elem n seen then seen else foldl' go (seen ++ [ n ]) project.sourceSets.${n}.dependsOn;
  in foldl' go [ ] names;
  depsOf = ss: concatMap (n: (project.sourceSets.${n}.api or [ ]) ++ (project.sourceSets.${n}.implementation or [ ])) (closure [ ss ]);
  loadable = f: match ".*\\.(jar|klib)" f.rel != null;
  stdlib = "org.jetbrains.kotlin:kotlin-stdlib:${kv}";
  repoName = url: head (filter (n: project.repositories.${n} == url) (attrNames project.repositories));
  inherit (builtins) head;

  jvm = project.targets.jvm;
  resolve = consumer: roots: exclude: maven.resolve { inherit roots consumer exclude; };

  configurations = {
    # the compiler, run on a JVM, and its plugins (KGP's :kotlinCompilerClasspath and plugin classpaths)
    compiler = resolve maven.consumers.jvmRuntime [ "org.jetbrains.kotlin:kotlin-compiler-embeddable:${kv}" ] [ ];
  } // listToAttrs (map (p: {
    name = "plugin-${p}";
    value = resolve maven.consumers.jvmRuntime [ "org.jetbrains.kotlin:${project.kotlin.plugins.${p}.artifact}:${kv}" ] [ ];
  }) (attrNames project.kotlin.plugins))
  // {
    jvmCompile = resolve maven.consumers.jvmApi ([ stdlib ] ++ depsOf jvm.leaf) [ ];
    jvmRuntime = resolve maven.consumers.jvmRuntime ([ stdlib ] ++ depsOf jvm.leaf) [ ];
    # what commonMain is compiled against as metadata: each library's own commonMain klibs
    # the tests: main's dependencies and the tests' own, and the console launcher that runs them
    jvmTestCompile = resolve maven.consumers.jvmApi ([ stdlib ] ++ depsOf jvm.leaf ++ depsOf jvm.test.leaf) [ ];
    jvmTestRuntime = resolve maven.consumers.jvmRuntime ([ stdlib ] ++ depsOf jvm.leaf ++ depsOf jvm.test.leaf ++ [ jvm.test.launcher ]) [ ];
    commonMetadata = resolve maven.consumers.metadata ([ stdlib ] ++ depsOf "commonMain") [ ];
  }
  # one klib classpath per built native target: the stdlib is the distribution's own
  // listToAttrs (map (n: {
    name = "${n}Compile";
    value = resolve (maven.consumers.native project.targets.${n}.konan) (depsOf project.targets.${n}.leaf) [ "org.jetbrains.kotlin:kotlin-stdlib" ];
  }) (filter (n: project.targets.${n}.platform == "native" && project.targets.${n}.built) (attrNames project.targets)))
  # one klib classpath per built wasm target: the stdlib's wasm klib comes with the resolution
  // listToAttrs (map (n: {
    name = "${n}Compile";
    value = resolve (maven.consumers.wasm project.targets.${n}.wasm) ([ stdlib ] ++ depsOf project.targets.${n}.leaf) [ ];
  }) (filter (n: project.targets.${n}.platform == "wasm" && project.targets.${n}.built) (attrNames project.targets)));

  # tool distributions that are archives rather than modules (Maven Central serves them too)
  tools = {
    "kotlin-native-prebuilt-macos-aarch64" = "org/jetbrains/kotlin/kotlin-native-prebuilt/${kv}/kotlin-native-prebuilt-${kv}-macos-aarch64.tar.gz";
  };
  toolFiles = mapAttrs (_: rel: { inherit rel; sha256 = builtins.hashFile "sha256" (maven.fetch rel); }) tools;

  allFiles = concatLists (map (mods: concatMap (m: m.files ++ m.meta) mods) (builtins.attrValues configurations))
    ++ builtins.attrValues toolFiles;
  repo = repoName (head (builtins.attrValues project.repositories));
in
{
  lock = {
    repositories = project.repositories;
    kotlin = kv;
    configurations = mapAttrs (_: mods: {
      modules = map (m: m.id) mods;
      classpath = map (f: f.rel) (concatMap (m: filter loadable m.files) mods);
    }) configurations;
    tools = mapAttrs (_: f: f.rel) toolFiles;
    files = listToAttrs (map (f: { name = f.rel; value = { inherit repo; inherit (f) sha256; }; }) allFiles);
  };
}
