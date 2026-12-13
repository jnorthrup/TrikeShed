# The macos (Kotlin/Native macos_arm64) target, built by Nix without Gradle: the K/N distribution (Maven Central's
# kotlin-native-prebuilt tarball, locked), its LLVM/libffi/lldb bundles (download.jetbrains.com, pinned), cinterop
# klibs from the .def files under src/, the target's klib from the same K2 fragments as the JVM (macosMain <- posixMain <-
# nativeMain <- commonMain), and the executables linked from it.  Each step is konanc/cinterop in one JVM process.
#
# Host inputs, said out loud: Xcode (K/N takes the macOS SDK, clang's Apple toolchain and ld from the host's Xcode for
# Apple targets, through /usr/bin/xcrun), the Homebrew headers the mlx cinterop reads (`homebrew`), and mlir-nix for
# the mlnixC cinterop and src/mlirMain (`mlirNix`, a checkout built beside it; null leaves both out, as Gradle does
# when ../mlir-nix/build/lib/libmlnix-c.dylib is absent).
#
#   import ./native.nix { k = import ./kotlin.nix { }; }
#   -> { distribution; cinterops = { NAME = klib dir; }; klib; executables = { NAME = $out/NAME.kexe; }; }
{ k, mlirNix ? null, homebrew ? "/opt/homebrew" }:
let
  inherit (builtins) attrNames concatLists concatStringsSep filter listToAttrs map mapAttrs;
  inherit (k) project lock file classpath home system fetchurl sourcesOf kotlinOf closure srcRoot jvmFlags;
  t = project.targets.macos;
  hostPath = { inherit homebrew mlirNix; };
  want = c: !(c ? needs) || hostPath.${c.needs} != null;
  interops = filter (n: want t.cinterops.${n}) (attrNames t.cinterops);
  extraSets = concatLists (map (n: t.cinterops.${n}.extraSources or [ ]) interops);

  unpack = name: tarball: derivation {
    inherit name system;
    builder = "/bin/sh";
    args = [ "-c" ''/bin/mkdir -p "$out" && /usr/bin/tar -xzf ${tarball} -C "$out" --strip-components=1'' ];
  };
  distribution = unpack "kotlin-native-distribution" (file lock.tools.kotlin-native-prebuilt-macos-aarch64);
  bundles = mapAttrs (name: d: unpack name (fetchurl { inherit (d) url sha256; name = "${name}.tar.gz"; })) project.konan.dependencies;

  # a KONAN_DATA_DIR inside the build, the bundles linked in and marked extracted: K/N writes its locks there, not into
  # the store; HOME and PATH are the build's, with only the system's tools on PATH
  konanData = ''
    D="$TMPDIR/konan-data"
    /bin/mkdir -p "$D/dependencies"
    ${concatStringsSep "\n" (map (n: ''/bin/ln -s ${bundles.${n}} "$D/dependencies/${n}"'') (attrNames bundles))}
    /usr/bin/printf '%s\n' ${concatStringsSep " " (attrNames bundles)} > "$D/dependencies/.extracted"
    export KONAN_DATA_DIR="$D" HOME="$TMPDIR" PATH=/usr/bin:/bin
  '';
  konan = ''${home}/bin/java ${concatStringsSep " " jvmFlags} -Dkonan.home=${distribution} -Duser.home="$TMPDIR" -Djava.io.tmpdir="$TMPDIR" \
    -cp ${distribution}/konan/lib/kotlin-native-compiler-embeddable.jar:${distribution}/konan/lib/trove4j.jar \
    org.jetbrains.kotlin.cli.utilities.MainKt'';
  # the compiler takes -Xname=value, cinterop's argument parser takes the value as the next argument
  airplane = "-Xoverride-konan-properties=airplaneMode=true";
  airplaneCinterop = "-Xoverride-konan-properties airplaneMode=true";
  tool = name: script: derivation { inherit name system; builder = "/bin/sh"; args = [ "-c" "set -e\n/bin/mkdir -p \"$out\"\n${script}" ]; };

  cinterop = name: c:
    let
      def = srcRoot + "/${c.def}";
      defCopy = builtins.path { name = "${name}.def"; path = def; };
      opts = if c.needs or "" == "mlirNix" then "-compiler-option -I${mlirNix}/include" else "";
    in tool "${project.name}-cinterop-${name}" ''
      ${konanData}
      ${konan} cinterop -o "$out/${name}" -target ${t.konan} -def ${defCopy} ${opts} \
        -Xmodule-name ${project.group}:${project.name}-cinterop-${name} -nopack ${airplaneCinterop}
    '';
  cinteropKlibs = listToAttrs (map (n: { name = n; value = cinterop n t.cinterops.${n}; }) interops);
  interopLibs = concatLists (map (n: [ "-library" "${cinteropKlibs.${n}}/${n}" ]) interops);

  sets = closure t.leaf;
  # an extra source directory (mlirMain) is more files of the leaf's own fragment, as Gradle's srcDir on a default source set
  files = concatLists (map (ss: map (f: { inherit ss f; }) (kotlinOf ss)) sets)
    ++ concatLists (map (ss: map (f: { ss = t.leaf; inherit f; }) (kotlinOf ss)) extraSets);
  ktFiles = filter (x: builtins.match ".*\\.kt" x.f != null) files;
  refines = concatLists (map (n: map (d: "${n}:${d}") project.sourceSets.${n}.dependsOn) sets);
  stdlib = "${distribution}/klib/common/stdlib";
  depLibs = concatLists (map (f: [ "-library" "${f}" ]) (classpath "macosCompile"));
  pluginJars = concatLists (map (p: classpath "plugin-${p}") (attrNames project.kotlin.plugins));
  pluginOptions = concatLists (map (p: concatLists (map (o: [ "-P" o ]) project.kotlin.plugins.${p}.options)) (attrNames project.kotlin.plugins));

  quote = s: "'${s}'";
  klib = tool "${project.name}-${t.leaf}-klib" ''
    ${konanData}
    ${konan} konanc -g -enable-assertions -Xexport-kdoc \
      -library ${stdlib} ${concatStringsSep " " (interopLibs ++ depLibs)} -nostdlib \
      -module-name ${project.group}:${project.name} -Xshort-module-name=${project.name} \
      -produce library -target ${t.konan} -output "$out/${project.name}.klib" \
      -language-version ${project.kotlin.language} -api-version ${project.kotlin.language} \
      -Xmulti-platform -Xfragments=${concatStringsSep "," sets} -Xfragment-refines=${concatStringsSep "," refines} \
      -Xfragment-sources=${concatStringsSep "," (map (x: "${x.ss}:${x.f}") ktFiles)} \
      ${concatStringsSep " " (map quote (project.kotlin.args))} -Xplugin=${concatStringsSep "," pluginJars} \
      ${concatStringsSep " " (map quote pluginOptions)} ${airplane} \
      ${concatStringsSep " " (map (x: x.f) files)}
  '';

  executable = name: entry: tool "${project.name}-${name}-kexe" ''
    ${konanData}
    ${konan} konanc -Xinclude=${klib}/${project.name}.klib -library ${stdlib} ${concatStringsSep " " (interopLibs ++ depLibs)} -nostdlib \
      -entry ${entry} -opt -produce program -target ${t.konan} -Xmulti-platform -Xadd-light-debug=disable \
      ${concatStringsSep " " (map quote (project.kotlin.args))} ${airplane} -output "$out/${name}.kexe"
  '';
  executables = mapAttrs executable t.executables;
in
{ inherit distribution bundles klib executables; cinterops = cinteropKlibs; }
