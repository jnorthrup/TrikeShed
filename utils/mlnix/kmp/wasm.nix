# The Kotlin/Wasm targets (wasmWasi, wasmJs), built by Nix without Gradle: the K2 JS/Wasm compiler (K2JSCompiler, in the same
# kotlin-compiler-embeddable the JVM target uses) over the fragments wasmWasiMain|wasmJsMain <- wasmMain <- nonPosixMain <- commonMain,
# against the libraries' wasm klibs (the lock's <target>Compile), producing the target's klib.  One JVM process each.
#
#   import ./wasm.nix { k = import ./kotlin.nix { }; }  ->  { wasmWasi = klib dir; wasmJs = klib dir; }
#
# Not here: linking a .wasm module (Gradle's binaries.executable(): the compiler's -Xir-produce-js with -Xinclude of this klib, and
# Binaryen for the optimised form) and the Node/npm half of wasmJs's runtime.
{ k }:
let
  inherit (builtins) attrNames concatLists concatStringsSep filter listToAttrs map match;
  inherit (k) project system home classpath cp kotlinOf closure jvmFlags utf8;
  targets = filter (n: project.targets.${n}.platform == "wasm" && project.targets.${n}.built) (attrNames project.targets);
  refines = sets: concatLists (map (n: map (d: "${n}:${d}") project.sourceSets.${n}.dependsOn) sets);
  pluginJars = concatLists (map (p: classpath "plugin-${p}") (attrNames project.kotlin.plugins));
  pluginOptions = concatLists (map (p: concatLists (map (o: [ "-P" o ]) project.kotlin.plugins.${p}.options)) (attrNames project.kotlin.plugins));

  klib = n:
    let
      t = project.targets.${n};
      sets = closure t.leaf;
      files = concatLists (map (ss: map (f: { inherit ss f; }) (kotlinOf ss)) sets);
      kt = filter (x: match ".*\\.kt" x.f != null) files;
    in derivation {
      name = "${project.name}-${t.leaf}-klib";
      inherit system;
      inherit (utf8) LC_ALL LANG;
      builder = "${home}/bin/java";
      args = jvmFlags ++ [
        "-cp" (cp "compiler") "org.jetbrains.kotlin.cli.js.K2JSCompiler"
        "-Xwasm" "-Xwasm-target=wasm-${t.wasm}"
        "-Xir-produce-klib-file" "-ir-output-dir" (builtins.placeholder "out") "-ir-output-name" project.name
        "-Xir-module-name=${project.name}"
        "-libraries" (cp "${n}Compile")
        "-language-version" project.kotlin.language "-api-version" project.kotlin.language
        "-Xmulti-platform"
        "-Xfragments=${concatStringsSep "," sets}"
        "-Xfragment-refines=${concatStringsSep "," (refines sets)}"
        ("-Xfragment-sources=" + concatStringsSep "," (map (x: "${x.ss}:${x.f}") kt))
        ("-Xplugin=" + concatStringsSep "," pluginJars)
      ] ++ pluginOptions ++ project.kotlin.args ++ map (x: x.f) files;
    };
in
listToAttrs (map (n: { name = n; value = klib n; }) targets)
