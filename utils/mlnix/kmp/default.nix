# TrikeShed and Oroboros without Gradle: the one entry point.
#
# Run from the checkout root, with the store named by environment (NIX_STORE_DIR / MLNIX_STORE_ROOT, tools/mlnix.cpp):
#   NIX_STORE_DIR=~/.mlnix/store mlnix build utils/mlnix/kmp -A macos.executables.host --no-out-link
# Not `nix build` or `mlnix build .` at the root: the flake fetches `self` with an unfiltered builtins.path (mlir-nix
# lib/Corepkgs/flake.nix), a copy of the whole checkout; this file copies only the source directories it compiles.
# Each line below takes the same NIX_STORE_DIR, and each build --no-out-link: without the first, mlnix uses a store under
# ~/.local/share/mlnix/root (tools/mlnix.cpp:219-225) that lacks what ~/.mlnix/store holds; without the second, the
# build leaves ./result in the checkout.
#   mlnix build utils/mlnix/kmp -A jar                   the jvm target's jar (Gradle's: build/libs/TrikeShed-jvm-0.1.0-SNAPSHOT.jar)
#   mlnix build utils/mlnix/kmp -A repository            the Maven repository: every module, POMs, Gradle metadata, checksums
#   mlnix build utils/mlnix/kmp -A macos.klib            the macos_arm64 klib
#   mlnix build utils/mlnix/kmp -A macos.executables.canary
#   mlnix build utils/mlnix/kmp -A wasm.wasmWasi         the wasmWasi klib (also wasm.wasmJs)
#   mlnix build utils/mlnix/kmp -A tests.classes         the jvm tests, compiled
#   mlnix eval --raw utils/mlnix/kmp -A tests.run --arg testArgs '[ "--select-package" "P" ]'   run them (from the checkout's root)
#   mlnix build utils/mlnix/kmp -A oroboros.runtime      the jlink image Oroboros runs on
#   mlnix eval --raw utils/mlnix/kmp -A oroboros.launch  start Oroboros (--arg daemonArgs '[ "--once" ]')
#   mlnix eval --json utils/mlnix/kmp/lock.nix -A lock > utils/mlnix/kmp/maven.lock.json    relock the dependencies
#
# `mlnix build` of the repository reads build outputs while evaluating (their digests go into the module metadata),
# so pass --read-write-mode to `mlnix eval` if you evaluate it rather than build it.
{ root ? ../../..         # the checkout to build (src/, utils/sumo/); this one by default
, jdkHome ? null           # an installed JDK to use instead of the pinned Oracle GraalVM (jdk.nix)
, mlirNix ? null           # a built mlir-nix checkout: adds the mlnixC cinterop and src/mlirMain to the macos target
, homebrew ? "/opt/homebrew"
, native ? true            # false leaves the macos target out (no Xcode, no K/N download)
, daemonArgs ? [ ]          # Oroboros's own arguments
, extraJvmArgs ? [ ]        # after project.nix's oroboros.jvmArgs, so a later -Xmx wins
, env ? { }                # Oroboros's environment, over LC_ALL/LANG
, testArgs ? [ ]           # the JUnit console launcher's options for `tests.run`
}:
let
  k = import ./kotlin.nix { inherit jdkHome root; };
  n = if native then import ./native.nix { inherit k mlirNix homebrew; } else null;
in
{
  inherit (k) classes javaClasses jar;
  macos = n;
  wasm = import ./wasm.nix { inherit k; };
  oroboros = import ./oroboros.nix { inherit k daemonArgs extraJvmArgs env; };
  tests = import ./tests.nix { inherit k testArgs; };
  repository = (import ./publish.nix { inherit k n; }).repository;
  project = k.project;
}
