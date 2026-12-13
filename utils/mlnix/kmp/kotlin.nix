# The JVM target, built by Nix without Gradle: Kotlin (K2JVMCompiler, run from the jars the lock holds), Java (javac)
# and the jar (the JDK's own `jar`), each a direct program in a derivation, one JVM process each, no daemon.
#
#   import ./kotlin.nix { }  ->  { classes; javaClasses; jar; ... }     see the end of the file
#
# project.nix says what is compiled and with what; maven.lock.json says what it is compiled against; the sources are
# src/, read in place.  The compilation is the one the Kotlin Gradle plugin makes for the jvm target's main
# compilation: the K2 fragments commonMain <- nonPosixMain <- jvmMain (-Xfragments, -Xfragment-refines,
# -Xfragment-sources), kotlin-stdlib and the compile classpath explicit (-no-stdlib -no-reflect), the plugins as
# -Xplugin jars, jvm-target and JDK home from the project.
{ project ? import ./project.nix
, lock ? builtins.fromJSON (builtins.readFile ./maven.lock.json)
, root ? ../../..
  # the JDK: Oracle GraalVM 25.6.5.1 pinned by hash (jdk.nix); `jdkHome = "/path"` names an installed one instead
, jdkHome ? null
, system ? builtins.currentSystem
}:
let
  inherit (builtins) attrNames concatLists concatStringsSep elem filter foldl' map match readDir;
  fetchurl = import <nix/fetchurl.nix>;
  home = if jdkHome != null then jdkHome else "${import ./jdk.nix}/Contents/Home";
  kv = project.kotlin.version;

  # ---- what is fetched: a locked file, by its hash
  file = rel:
    let f = lock.files.${rel} or (throw "kotlin.nix: ${rel} is not in maven.lock.json (rerun lock.nix)"); in
    fetchurl { url = "${lock.repositories.${f.repo}}/${rel}"; sha256 = f.sha256; name = baseNameOf rel; };
  classpath = conf: map file lock.configurations.${conf}.classpath;
  cp = conf: concatStringsSep ":" (classpath conf);

  # ---- sources: src/<set>/kotlin read in place, copied once each into the store by the filter of its kind
  srcRoot = root + "/src";
  isSource = n: match ".*\\.(kt|java)" n != null;
  listSources = dir: rel:
    if !(builtins.pathExists dir) then [ ] else
    concatLists (map (n:
      let kind = (readDir dir).${n}; p = if rel == "" then n else "${rel}/${n}"; in
      if kind == "directory" then listSources (dir + "/${n}") p
      else if isSource n then [ p ] else [ ]) (attrNames (readDir dir)));
  copyOf = name: path: builtins.path { inherit name path; filter = p: t: t == "directory" || isSource (baseNameOf p); };
  # a source set's files as store paths, for one kind of directory (kotlin, java)
  sourcesOf = ss: kind:
    let dir = srcRoot + "/${ss}/${kind}"; in
    if !(builtins.pathExists dir) then [ ] else
    let store = srcDir ss kind; in map (p: "${store}/${p}") (listSources dir "");
  # the store copy of one source directory (what the compile reads, and what the sources jar packs)
  srcDir = ss: kind: copyOf "trikeshed-${ss}-${kind}" (srcRoot + "/${ss}/${kind}");

  # ---- the hierarchy: a leaf and everything it refines, leaf first
  closure = leaf:
    let go = seen: n: if elem n seen then seen else foldl' go (seen ++ [ n ]) project.sourceSets.${n}.dependsOn; in go [ ] leaf;
  refines = sets: concatLists (map (n: map (d: "${n}:${d}") project.sourceSets.${n}.dependsOn) sets);

  forgeAssets = import ./generated.nix { resources = srcRoot + "/commonMain/resources"; inherit system; };
  generated = { commonMain = forgeAssets; };
  kotlinOf = ss: sourcesOf ss "kotlin" ++ (generated.${ss} or [ ]);

  # ---- the JVM running a compiler: one process, serial collector, C1 only (what a one-shot compile wants)
  jvmFlags = [ "-Xmx6g" "-Xss16m" "-XX:+UseSerialGC" "-XX:TieredStopAtLevel=1" "-XX:-UsePerfData" "-Xshare:auto"
    "-Dfile.encoding=UTF-8" "--enable-native-access=ALL-UNNAMED" ];

  jvm = project.targets.jvm;
  sets = closure jvm.leaf;                      # jvmMain, nonPosixMain, commonMain
  kotlinFiles = concatLists (map (ss: map (f: { inherit ss f; }) (kotlinOf ss)) sets);
  javaFiles = sourcesOf jvm.leaf "java";
  pluginJars = concatLists (map (p: classpath "plugin-${p}") (attrNames project.kotlin.plugins));
  pluginOptions = concatLists (map (p: concatLists (map (o: [ "-P" o ]) project.kotlin.plugins.${p}.options)) (attrNames project.kotlin.plugins));
  exports = map (p: "-Xadd-exports=java.base/jdk.internal.classfile${p}=ALL-UNNAMED") [ "" ".constantpool" ".instruction" ".components" ];

  # file names with non-ASCII letters (the α of `inlined$α$1`) are only written and read right under a UTF-8 locale; a
  # build's environment has none otherwise, and Java takes its file-name encoding from the locale
  utf8 = { LC_ALL = "en_US.UTF-8"; LANG = "en_US.UTF-8"; };

  classes = derivation {
    name = "${project.name}-jvm-classes";
    inherit system;
    inherit (utf8) LC_ALL LANG;
    builder = "${home}/bin/java";
    args = jvmFlags ++ [
      "-cp" (cp "compiler") "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler"
      "-Xallow-no-source-files"
      "-classpath" (cp "jvmCompile")
      "-d" (builtins.placeholder "out")
      "-jdk-home" home
      "-jvm-target" (toString project.jdk.release)
      "-language-version" project.kotlin.language "-api-version" project.kotlin.language
      "-module-name" "${project.group}:${project.name}"
      "-no-reflect" "-no-stdlib"
      "-Xmulti-platform"
      "-Xfragments=${concatStringsSep "," sets}"
      "-Xfragment-refines=${concatStringsSep "," (refines sets)}"
      ("-Xfragment-sources=" + concatStringsSep "," (map (x: "${x.ss}:${x.f}") (filter (x: match ".*\\.kt" x.f != null) kotlinFiles)))
      ("-Xplugin=" + concatStringsSep "," pluginJars)
    ] ++ pluginOptions ++ project.kotlin.args ++ exports
      ++ map (x: x.f) kotlinFiles ++ javaFiles;
  };

  # commonMain alone, compiled as metadata (the compilation Gradle names compileCommonMainKotlinMetadata): a klib of the
  # declarations every target shares, against the other libraries' own commonMain klibs.  It is what a consumer's common code
  # resolves, and what the root module publishes as `metadataApiElements`.
  commonFiles = kotlinOf "commonMain";
  # a library's metadata jar holds its commonMain klib unpacked as commonMain/ (with default/ in it); the compiler reads klib directories
  commonKlib = jar: "${derivation {
    name = "metadata-${jar.name}";
    inherit system;
    builder = "/usr/bin/unzip";
    args = [ "-q" "-d" (builtins.placeholder "out") "${jar}" "commonMain/*" ];
  }}/commonMain";
  metadataKlib = derivation {
    name = "${project.name}-commonMain-metadata";
    inherit system;
    inherit (utf8) LC_ALL LANG;
    builder = "${home}/bin/java";
    args = jvmFlags ++ [
      "-cp" (cp "compiler") "org.jetbrains.kotlin.cli.metadata.KotlinMetadataCompiler"
      "-classpath" (concatStringsSep ":" (map commonKlib (classpath "commonMetadata")))
      "-d" (builtins.placeholder "out")
      "-module-name" "${project.group}:${project.name}"
      "-language-version" project.kotlin.language "-api-version" project.kotlin.language
      "-Xmulti-platform" "-Xmetadata-klib"
      ("-Xplugin=" + concatStringsSep "," pluginJars)
    ] ++ pluginOptions ++ project.kotlin.args ++ commonFiles;
  };

  # the tests (jvmTest <- commonTest): compiled against the main classes, which they see the internals of (-Xfriend-paths; Gradle's
  # associateWith), their own dependencies and JUnit
  testSets = closure jvm.test.leaf;
  testFiles = concatLists (map (ss: map (f: { inherit ss f; }) (kotlinOf ss)) testSets);
  testJava = sourcesOf jvm.test.leaf "java";
  testClasses = derivation {
    name = "${project.name}-jvm-test-classes";
    inherit system;
    inherit (utf8) LC_ALL LANG;
    builder = "${home}/bin/java";
    args = jvmFlags ++ [
      "-cp" (cp "compiler") "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler"
      "-Xallow-no-source-files"
      "-classpath" "${classes}:${javaClasses}:${cp "jvmTestCompile"}"
      "-Xfriend-paths=${classes}"
      "-d" (builtins.placeholder "out")
      "-jdk-home" home
      "-jvm-target" (toString project.jdk.release)
      "-language-version" project.kotlin.language "-api-version" project.kotlin.language
      "-module-name" "${project.group}:${project.name}_test"
      "-no-reflect" "-no-stdlib"
      "-Xmulti-platform"
      "-Xfragments=${concatStringsSep "," testSets}"
      "-Xfragment-refines=${concatStringsSep "," (refines testSets)}"
      ("-Xfragment-sources=" + concatStringsSep "," (map (x: "${x.ss}:${x.f}") (filter (x: match ".*\\.kt" x.f != null) testFiles)))
      ("-Xplugin=" + concatStringsSep "," pluginJars)
    ] ++ pluginOptions ++ project.kotlin.args ++ exports ++ map (x: x.f) testFiles ++ testJava;
  };

  # javac over the Java sources that Gradle compiles (src/jvmMain/java), with the Kotlin classes on its classpath
  javaClasses = derivation {
    name = "${project.name}-jvm-java-classes";
    inherit system;
    inherit (utf8) LC_ALL LANG;
    builder = "${home}/bin/javac";
    # -g: Gradle's javac keeps debug information (local variable tables) unless told not to
    args = [ "-J-XX:+UseSerialGC" "-J-XX:TieredStopAtLevel=1" "-g" "-proc:none" "-encoding" "UTF-8" "-nowarn"
      "-source" (toString project.jdk.release) "-target" (toString project.jdk.release)
      "-cp" "${classes}:${cp "jvmCompile"}" "-d" (builtins.placeholder "out") ]
      ++ concatLists (map (p: [ "--add-exports" "java.base/jdk.internal.classfile${p}=ALL-UNNAMED" ]) [ "" ".constantpool" ".instruction" ".components" ])
      ++ javaFiles;
  };

  # jvmJar: the classes, the Java classes and src/commonMain/resources + src/jvmMain/resources, reproducibly
  # (Gradle's: entries stamped 1980-02-01, no extra attributes)
  resources = map (ss: copyResources ss) (filter (ss: builtins.pathExists (srcRoot + "/${ss}/resources")) sets)
    ++ map (n: import ./sumo.nix { pins = root + "/${jvm.corpora.${n}.pins}"; into = jvm.corpora.${n}.into; inherit system; }) (attrNames jvm.corpora);
  # Gradle's resource copies leave out version-control and editor droppings (its default excludes)
  copyResources = ss: builtins.path {
    name = "trikeshed-${ss}-resources"; path = srcRoot + "/${ss}/resources";
    filter = p: _: match "\\.(git.*|DS_Store|svn|hg.*|bzr)|\\._.*|.*~|#.*#" (baseNameOf p) == null;
  };
  # Gradle's manifest is exactly "Manifest-Version: 1.0"; the jar tool adds a Created-By to any manifest it writes, so it is
  # told to write none, and this one goes in as a file, first
  manifest = derivation {
    name = "manifest";
    inherit system;
    builder = "/bin/sh";
    args = [ "-c" ''/bin/mkdir -p "$out/META-INF" && /bin/cp ${builtins.toFile "MANIFEST.MF" "Manifest-Version: 1.0\r\n\r\n"} "$out/META-INF/MANIFEST.MF"'' ];
  };
  # The manifest first, then each directory's files by their exact names.  Info-ZIP and not the JDK's jar tool: jar
  # rewrites a non-ASCII file name (the α of `inlined$α$1.class`) as `+246`, while zip writes the name the file
  # system holds (measured 2026-12-13; the classes themselves are already right).
  jar = derivation {
    name = "${project.name}-jvm-${project.version}.jar";
    inherit system;
    inherit (utf8) LC_ALL LANG;
    builder = "/bin/sh";
    args = [ "-c" (
      ''set -e; cd ${manifest} && /usr/bin/zip -X -q "$out" META-INF/MANIFEST.MF''
      + concatStringsSep "" (map (d:
        ''; cd ${d} && /usr/bin/find . | /usr/bin/sed 's|^\./||' | /usr/bin/zip -X -q "$out" -@'')
        ([ classes javaClasses ] ++ resources))
    ) ];
  };
in
{ inherit testClasses copyResources utf8 metadataKlib classes javaClasses jar home classpath cp file sourcesOf srcDir closure kotlinOf jvmFlags srcRoot copyOf fetchurl lock project system; }
