# The legion on a Mac, built by mlnix: `shell`, the host shell as a bootable aarch64 image (src/), and `host`, the program of
# this Mac's that boots it with a virtio console on the terminal (virtio/).  Both are Kotlin, taken by K2's front end into kir
# (../src/kirPlugin) and from there to machine code by mlir-nix's mlnix-opt and LLVM's tools; Kotlin's library is ../src/kirStd.
# No QEMU, no Kotlin/Native, and no libc in the image.  Each step is a derivation whose builder is the one tool that does it,
# but for two: codesign signs in place, and a builder's standard input is empty.
# With the store named by environment (mlir-nix tools/mlnix.cpp), from any directory:
#   NIX_STORE_DIR=~/.mlnix/store mlnix build <checkout>/legion -A host --no-out-link
#   NIX_STORE_DIR=~/.mlnix/store mlnix build <checkout>/legion -A shell --no-out-link
#   <host> <shell>                 the shell in this terminal, until exit or Ctrl-D
#   NIX_STORE_DIR=~/.mlnix/store mlnix build <checkout>/legion -A check --no-out-link      a session typed at it
# `shell` is compiled against the jvm target's classes (utils/mlnix/kmp -A classes), so a store that lacks them builds them.
{ mlirNix ? toString ../../mlir-nix          # a built mlir-nix checkout
, llvm ? "/opt/homebrew/opt/llvm/bin"        # mlir-opt, mlir-translate, clang
, apple ? "/Library/Developer/CommandLineTools" # the Mac's SDK and its ld
}:
let
  inherit (builtins) attrNames concatStringsSep filter match readDir;
  k = import ../utils/mlnix/kmp/kotlin.nix { };
  system = builtins.currentSystem;
  out = builtins.placeholder "out";
  step = name: builder: args: derivation { inherit name system builder args; };
  common = ../src/commonMain/kotlin/borg/trikeshed;
  kotlinIn = name: dir: let store = k.copyOf name dir; in
    map (n: "${store}/${n}") (filter (n: match ".*\\.kt" n != null) (attrNames (readDir dir)));

  k2 = name: args: step name "${k.home}/bin/java" (k.jvmFlags ++ [
    "-cp" (k.cp "compiler") "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler" "-no-stdlib" "-no-reflect" "-jvm-target" "25"
  ] ++ args);
  importer = k2 "kir-importer" [ "-classpath" (k.cp "compiler") "-d" out "${../src/kirPlugin/kotlin/borg/trikeshed/mlir/IrToKir.kt}" ];
  registrations = builtins.path { name = "kir-importer-registrations"; path = ../src/kirPlugin/resources; };
  # K2's own backend is given a directory and writes no class to it
  kir = name: classpath: sources: k2 "${name}.kir.mlir" ([
    "-classpath" (concatStringsSep ":" classpath) "-Xfriend-paths=${concatStringsSep "," classpath}"
    "-Xallow-kotlin-package" "-Xsuppress-version-warnings" "-Xexpect-actual-classes"
    "-Xplugin=${importer},${registrations}" "-P" "plugin:borg.trikeshed.kir:out=${out}" "-d" "k2"
  ] ++ builtins.concatMap (k.sourcesOf "kirStd") (attrNames (readDir ../src/kirStd)) ++ sources);

  # the module with what it calls and does not hold, spliced in at its head; then down to LLVM IR
  ir = name: runtime: module:
    let
      whole = step "${name}.mlir" "${mlirNix}/build/bin/mlnix" [ "eval" "--readonly-mode" "-E" ''
        let kir = builtins.readFile ${module}; head = "module {\n"; n = builtins.stringLength head; in
        assert builtins.substring 0 n kir == head;
        builtins.fsWrite { path = "${out}"; text = head + builtins.readFile ${runtime} + builtins.substring n (-1) kir; }
      '' ];
      shared = derivation {
        name = "${name}.std.mlir";
        inherit system;
        builder = "${mlirNix}/build/bin/mlnix-opt";
        tool = builtins.hashFile "sha256" "${mlirNix}/build/bin/mlnix-opt"; # another build of it is another derivation
        args = [ "${whole}" "--kir-to-std=drop-kept=true" "-o" out ];
      };
      dialect = step "${name}.llvm.mlir" "${llvm}/mlir-opt"
        [ "${shared}" "--convert-scf-to-cf" "--convert-to-llvm" "--reconcile-unrealized-casts" "-o" out ];
    in step "${name}.ll" "${llvm}/mlir-translate" [ "--mlir-to-llvmir" "${dialect}" "-o" out ];
  runtimeOf = path: "${builtins.path { name = baseNameOf path; path = mlirNix + "/${path}"; }}";

  stdlib = filter (j: match ".*kotlin-stdlib-[0-9.]*\\.jar" "${j}" != null) (k.classpath "compiler");

  # the whole shell but for its evaluator: another command is not found
  hostPackage = k.copyOf "trikeshed-host" (common + "/host");
  shellKir = kir "legion-shell" (map toString stdlib ++ [ "${k.classes}" ]) (map (n: "${hostPackage}/${n}.kt") [
    "BashLine" "Shell" "PosixRegex" "ShellPattern" "Sed" "TextCommands" "ShellSession" "NixExpr" "NixStd" "Commands"
    "Extensions" "Host" "Init" "MultiCall" "History" "LineEditor" "Terminal" "Caps"
  ] ++ kotlinIn "legion-src" ./src);
  shell = import (mlirNix + "/utils/mach") {
    inherit mlirNix llvm;
    kernelIr = ir "legion-shell" (runtimeOf "lowered/kir/MetalRuntime.mlir") shellKir;
  };

  hostKir = kir "legion-host" (map toString stdlib) (kotlinIn "trikeshed-virtio" (common + "/virtio") ++ kotlinIn "legion-virtio" ./virtio);
  unsigned = step "legion-host-unsigned" "${llvm}/clang" [
    "-O2" "-Wno-override-module" "-isysroot" "${apple}/SDKs/MacOSX.sdk" "--ld-path=${apple}/usr/bin/ld" "-framework" "Hypervisor" "-o" out
    "${ir "legion-host" (runtimeOf "utils/mach/darwin/hypervisor.mlir") hostKir}"
  ];
  entitlement = builtins.toFile "hypervisor.entitlements" ''
    <?xml version="1.0" encoding="UTF-8"?>
    <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
    <plist version="1.0"><dict><key>com.apple.security.hypervisor</key><true/></dict></plist>
  '';
  host = step "legion-host" "/bin/sh" [ "-c" ''
    set -e; /bin/cp ${unsigned} "$out"; /bin/chmod 755 "$out"
    /usr/bin/codesign --sign - --identifier legion-host --force --entitlements ${entitlement} "$out"
  '' ];

  session = [
    { typed = "echo hello from the legion"; said = [ "hello from the legion" ]; }
    { typed = "printf 'pear 3\\nfig 2\\napple 10\\n' > f; sort f | head -n 2"; said = [ "apple 10" "fig 2" ]; }
    { typed = "n=$(wc -l < f); echo $n lines"; said = [ "3 lines" ]; }
    { typed = "no-such-command; echo $?"; said = [ "no-such-command: command not found" "127" ]; }
    { typed = "exit"; said = [ ]; }
  ];
  typed = builtins.toFile "legion-typed.txt" (concatStringsSep "" (map (s: s.typed + "\r") session));
  transcript = builtins.toFile "legion-transcript.txt"
    (concatStringsSep "" (map (s: concatStringsSep "" (map (l: l + "\r\n") ([ "$ ${s.typed}" ] ++ s.said))) session));
  boot = step "legion-booted.txt" "/bin/sh" [ "-c" ''${host} ${shell} < ${typed} > "$out"'' ];
  check = step "legion-checked.txt" "${mlirNix}/build/bin/mlnix" [ "eval" "--readonly-mode" "-E" ''
    let booted = builtins.readFile ${boot}; in
    if booted != builtins.readFile ${transcript} then throw "${boot} is not ${transcript}"
    else builtins.fsWrite { path = "${out}"; text = booted; }
  '' ];
in
{ inherit shell host boot check; }
