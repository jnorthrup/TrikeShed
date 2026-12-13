{
  description = "TrikeShed and Oroboros, Kotlin Multiplatform without Gradle: Maven in, Maven out, mlnix only (utils/mlnix/kmp)";

  # No inputs: the compilers, the libraries and the JDK are fetched by hash through utils/mlnix/kmp/maven.lock.json and
  # jdk.nix, and the sources are src/ of this checkout.  Gradle's build (build.gradle.kts, build/) is left alone; this
  # one writes to the store.
  outputs = { self }:
    let
      system = "aarch64-darwin";
      kmp = import ./utils/mlnix/kmp { };
      macos = kmp.macos;
    in
    {
      packages.${system} = {
        default = kmp.jar;
        jar = kmp.jar;                                   # build/libs/TrikeShed-jvm-0.1.0-SNAPSHOT.jar
        classes = kmp.classes;                           # build/classes/kotlin/jvm/main
        repository = kmp.repository;                     # the Maven repository: modules, POMs, Gradle metadata, checksums
        oroboros-runtime = kmp.oroboros.runtime;         # the jlink image Oroboros runs on
        macos-klib = macos.klib;                         # the macos_arm64 klib
      } // builtins.listToAttrs (map (n: { name = "macos-${n}"; value = macos.executables.${n}; }) (builtins.attrNames macos.executables));

      # the daemon's launch is a function, so that showing or evaluating the flake's outputs never starts it:
      #   nix eval --raw --apply 'o: o.launchWith { daemonArgs = [ "--once" ]; }' .#lib.aarch64-darwin.oroboros
      # (the process becomes the JVM: builtins.procExec).  No arguments: `launchWith { }`.
      lib.${system} = { inherit (kmp) project; oroboros = { inherit (kmp.oroboros) runtime argv launchWith; }; };
    };
}
