# The build's outputs as a Maven repository (the package format Gradle's maven-publish writes, and Maven, Gradle and
# the lock's own resolver read): for each built target a module with its artifact, its sources jar, a POM and Gradle
# Module Metadata, and the root module whose metadata redirects (`available-at`) each variant to its target's module,
# the way a Kotlin Multiplatform library is published.  Every file has its .md5, .sha1, .sha256 and .sha512 beside it.
#
#   import ./publish.nix { k = import ./kotlin.nix { }; n = import ./native.nix { inherit k; }; }
#   -> { repository = $out/borg/trikeshed/TrikeShed{,-jvm,-macos}/0.1.0-SNAPSHOT/...; layout = { path = file; }; }
#
# Names: the root is `TrikeShed`, a target's module `TrikeShed-<target>`, the jvm's artifact `.jar`, a native target's
# `.klib`.  Dependencies are the ones project.nix declares (api -> compile scope, implementation -> runtime scope in the
# POM; the same split between the api and runtime variants in the module metadata).
#
# Not published here, and said so: the shared source sets above one target (nonPosixMain, nativeMain, posixMain) as
# metadata, and the targets project.nix marks `built = false`.  commonMain is published as metadata (`metadataApiElements`,
# the root's own jar); a consumer's jvm and macos compilations resolve their targets' modules.
{ k, n ? null }:
let
  inherit (builtins) attrNames concatLists concatStringsSep elemAt filter foldl' hashFile listToAttrs map mapAttrs
    match readFile replaceStrings toFile toJSON;
  inherit (k) project home system utf8;
  g = project.group;
  v = project.version;
  gdir = replaceStrings [ "." ] [ "/" ] g;
  kv = project.kotlin.version;

  # ---- dependencies a target declares: the leaf's source sets, and what they refine
  setsOf = t: k.closure project.targets.${t}.leaf;
  depsIn = kind: t: concatLists (map (ss: project.sourceSets.${ss}.${kind} or [ ]) (setsOf t));
  parse = id: let m = match "([^:]+):([^:]+):(.*)" id; in { group = elemAt m 0; artifact = elemAt m 1; version = elemAt m 2; };
  stdlib = "org.jetbrains.kotlin:kotlin-stdlib:${kv}";
  apiDeps = t: (if project.targets.${t}.platform == "jvm" then [ stdlib ] else [ ]) ++ depsIn "api" t;
  runtimeDeps = t: depsIn "implementation" t;

  # ---- digests of a file (a build output is built to be read: import from derivation)
  digests = path: {
    size = builtins.seq (hashFile "sha1" path)
      (builtins.fromJSON (head' (builtins.procRun { prog = "/usr/bin/stat"; args = [ "-f" "%z" (builtins.unsafeDiscardStringContext "${path}") ]; }).stdout));
    sha1 = hashFile "sha1" path;
    md5 = hashFile "md5" path;
    sha256 = hashFile "sha256" path;
    sha512 = hashFile "sha512" path;
  };
  head' = s: let m = match "([0-9]+)\n?" s; in elemAt m 0;

  # ---- POM
  depXml = scope: id:
    let d = parse id; in ''
        <dependency>
          <groupId>${d.group}</groupId>
          <artifactId>${d.artifact}</artifactId>
          <version>${d.version}</version>
          <scope>${scope}</scope>
        </dependency>
    '';
  pom = { artifact, compile, runtime ? [ ], packaging ? "jar" }: toFile "${artifact}-${v}.pom" ''
    <?xml version="1.0" encoding="UTF-8"?>
    <!-- This module was also published with a richer model, Gradle metadata,  -->
    <!-- which should be used instead. Do not delete the following line which  -->
    <!-- is to indicate to Gradle or any Gradle module metadata file consumer  -->
    <!-- that they should prefer consuming it instead. -->
    <!-- do_not_remove: published-with-gradle-metadata -->
    <project xmlns="http://maven.apache.org/POM/4.0.0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
      <modelVersion>4.0.0</modelVersion>
      <groupId>${g}</groupId>
      <artifactId>${artifact}</artifactId>
      <version>${v}</version>
      <packaging>${packaging}</packaging>
      <name>${project.name}</name>
      <dependencies>
    ${concatStringsSep "" (map (depXml "compile") compile)}${concatStringsSep "" (map (depXml "runtime") runtime)}  </dependencies>
    </project>
  '';

  # ---- Gradle Module Metadata
  gmmDep = id: let d = parse id; in { group = d.group; module = d.artifact; version.requires = d.version; };
  file = name: path: { inherit name; url = name; } // digests path;
  # Gradle requires `formatVersion` to be the first key of the JSON, and toJSON writes keys sorted: put it first by hand
  module = artifact: variants:
    let body = toJSON {
      component = { group = g; module = artifact; version = v; attributes."org.gradle.status" = "integration"; };
      createdBy.mlnix.version = "kmp";
      inherit variants;
    }; in toFile "${artifact}-${v}.module" ("{\"formatVersion\":\"1.1\"," + builtins.substring 1 (builtins.stringLength body - 1) body);
  jvmAttrs = { "org.gradle.category" = "library"; "org.gradle.jvm.environment" = "standard-jvm";
    "org.gradle.jvm.version" = project.jdk.release; "org.gradle.libraryelements" = "jar"; "org.jetbrains.kotlin.platform.type" = "jvm"; };
  jvmSourcesAttrs = jvmAttrs // { "org.gradle.category" = "documentation"; "org.gradle.dependency.bundling" = "external";
    "org.gradle.docstype" = "sources"; "org.gradle.usage" = "java-runtime"; };
  nativeAttrs = t: { artifactType = "org.jetbrains.kotlin.klib"; "org.gradle.category" = "library"; "org.gradle.jvm.environment" = "non-jvm";
    "org.jetbrains.kotlin.native.target" = project.targets.${t}.konan; "org.jetbrains.kotlin.platform.type" = "native"; };
  nativeSourcesAttrs = t: (nativeAttrs t) // { "org.gradle.category" = "documentation"; "org.gradle.dependency.bundling" = "external";
    "org.gradle.docstype" = "sources"; "org.gradle.usage" = "kotlin-runtime"; } // { artifactType = null; };
  redirect = artifact: { available-at = { url = "../../${artifact}/${v}/${artifact}-${v}.module"; group = g; module = artifact; version = v; }; };

  # ---- the sources jar: each source set's directories under the set's name, as Gradle's sourcesJar lays them
  sourcesJar = t:
    let
      sets = filter (ss: builtins.pathExists (k.srcRoot + "/${ss}")) (setsOf t);
      tree = derivation {
        name = "${project.name}-${t}-sources-tree";
        inherit system;
        builder = "/bin/sh";
        args = [ "-c" ("set -e\n/bin/mkdir -p \"$out\"\n" + concatStringsSep "\n" (concatLists (map (ss:
          map (kind: let dir = k.srcDir ss kind; in
            "/bin/mkdir -p \"$out/${ss}\" && /bin/cp -R ${dir}/. \"$out/${ss}/\" && /bin/chmod -R u+w \"$out/${ss}\"")
            (filter (kind: builtins.pathExists (k.srcRoot + "/${ss}/${kind}")) [ "kotlin" "java" ])) sets))) ];
      };
    in derivation {
      name = "${project.name}-${t}-${v}-sources.jar";
      inherit system;
      inherit (utf8) LC_ALL LANG;
      builder = "${home}/bin/jar";
      args = [ "-J-XX:+UseSerialGC" "-J-XX:TieredStopAtLevel=1" "--create" "--file" (builtins.placeholder "out") "--date" "1980-02-01T00:00:00Z" "-C" "${tree}" "." ];
    };

  # ---- the root's metadata jar: commonMain's klib unpacked under commonMain/, and the project structure that says which source
  # sets each variant is made of (Gradle's: META-INF/kotlin-project-structure-metadata.json).  Only commonMain is published as
  # metadata: the shared sets above one target (nonPosixMain, nativeMain, posixMain) are not.
  # commonMain's own dependencies, not the targets': a metadata consumer has no jvm-only library to resolve
  commonDeps = kind: project.sourceSets.commonMain.${kind} or [ ];
  builtTargets = [ "jvm" ] ++ (if n == null then [ ] else [ "macos" ]);
  structure = toJSON { projectStructure = {
    formatVersion = "0.3.3";
    isPublishedAsRoot = "true";
    variants = concatLists (map (t: map (e: { name = "${t}${e}"; sourceSet = [ "commonMain" ]; })
      (if t == "jvm" then [ "ApiElements" "RuntimeElements" ] else [ "ApiElements" ])) builtTargets);
    sourceSets = [ {
      name = "commonMain"; dependsOn = [ ];
      moduleDependency = map (id: let d = parse id; in "${d.group}:${d.artifact}") ([ stdlib ] ++ commonDeps "api" ++ commonDeps "implementation");
      binaryLayout = "klib";
    } ];
  }; };
  metadataJar =
    let
      tree = derivation {
        name = "${project.name}-metadata-tree";
        inherit system;
        builder = "/bin/sh";
        args = [ "-c" ''
          set -e
          /bin/mkdir -p "$out/commonMain" "$out/META-INF"
          /bin/cp -R ${k.metadataKlib}/. "$out/commonMain/"
          /bin/chmod -R u+w "$out"
          /bin/cp ${toFile "kotlin-project-structure-metadata.json" structure} "$out/META-INF/kotlin-project-structure-metadata.json"
          /bin/cp ${toFile "MANIFEST.MF" "Manifest-Version: 1.0\r\n\r\n"} "$out/META-INF/MANIFEST.MF"
        '' ];
      };
    in derivation {
      name = "${project.name}-${v}-metadata.jar";
      inherit system;
      inherit (utf8) LC_ALL LANG;
      builder = "${home}/bin/jar";
      args = [ "-J-XX:+UseSerialGC" "-J-XX:TieredStopAtLevel=1" "--create" "--file" (builtins.placeholder "out") "--no-manifest"
        "--date" "1980-02-01T00:00:00Z" "-C" "${tree}" "." ];
    };

  # ---- one target's module
  jvmArtifact = "${project.name}-jvm";
  jvmFiles = {
    jar = file "${jvmArtifact}-${v}.jar" k.jar;
    sources = file "${jvmArtifact}-${v}-sources.jar" (sourcesJar "jvm");
  };
  jvmModule = module jvmArtifact [
    ({ name = "jvmApiElements-published"; attributes = jvmAttrs // { "org.gradle.usage" = "java-api"; };
       dependencies = map gmmDep (apiDeps "jvm"); files = [ jvmFiles.jar ]; })
    ({ name = "jvmRuntimeElements-published"; attributes = jvmAttrs // { "org.gradle.usage" = "java-runtime"; };
       dependencies = map gmmDep (apiDeps "jvm" ++ runtimeDeps "jvm"); files = [ jvmFiles.jar ]; })
    ({ name = "jvmSourcesElements-published"; attributes = jvmSourcesAttrs; files = [ jvmFiles.sources ]; })
  ];

  macosArtifact = "${project.name}-macos";
  macosFiles = if n == null then null else {
    klib = file "${macosArtifact}-${v}.klib" "${n.klib}/${project.name}.klib";
    sources = file "${macosArtifact}-${v}-sources.jar" (sourcesJar "macos");
  };
  macosModule = module macosArtifact [
    ({ name = "macosApiElements-published"; attributes = (nativeAttrs "macos") // { "org.gradle.usage" = "kotlin-api"; };
       dependencies = map gmmDep (apiDeps "macos" ++ runtimeDeps "macos"); files = [ macosFiles.klib ]; })
    ({ name = "macosSourcesElements-published"; attributes = removeNull (nativeSourcesAttrs "macos"); files = [ macosFiles.sources ]; })
  ];
  removeNull = a: listToAttrs (map (x: { name = x; value = a.${x}; }) (filter (x: a.${x} != null) (attrNames a)));

  rootModule = module project.name ([
    ({ name = "metadataApiElements";
       attributes = { "org.gradle.category" = "library"; "org.gradle.jvm.environment" = "non-jvm"; "org.gradle.usage" = "kotlin-metadata";
         "org.jetbrains.kotlin.platform.type" = "common"; };
       dependencies = map gmmDep ([ stdlib ] ++ commonDeps "api");
       files = [ ({ name = "${project.name}-metadata-${v}.jar"; url = "${project.name}-${v}.jar"; } // digests metadataJar) ]; })
    ({ name = "jvmApiElements-published"; attributes = jvmAttrs // { "org.gradle.usage" = "java-api"; }; } // redirect jvmArtifact)
    ({ name = "jvmRuntimeElements-published"; attributes = jvmAttrs // { "org.gradle.usage" = "java-runtime"; }; } // redirect jvmArtifact)
    ({ name = "jvmSourcesElements-published"; attributes = jvmSourcesAttrs; } // redirect jvmArtifact)
  ] ++ (if n == null then [ ] else [
    ({ name = "macosApiElements-published"; attributes = (nativeAttrs "macos") // { "org.gradle.usage" = "kotlin-api"; }; } // redirect macosArtifact)
    ({ name = "macosSourcesElements-published"; attributes = removeNull (nativeSourcesAttrs "macos"); } // redirect macosArtifact)
  ]));

  # ---- the repository: path -> file, then a checksum quartet for each
  versionDir = artifact: "${gdir}/${artifact}/${v}";
  metadataXml = artifact: toFile "maven-metadata.xml" ''
    <?xml version="1.0" encoding="UTF-8"?>
    <metadata>
      <groupId>${g}</groupId>
      <artifactId>${artifact}</artifactId>
      <versioning>
        <latest>${v}</latest>
        <release>${v}</release>
        <versions>
          <version>${v}</version>
        </versions>
      </versioning>
    </metadata>
  '';
  payload = {
    "${versionDir jvmArtifact}/${jvmArtifact}-${v}.jar" = k.jar;
    "${versionDir jvmArtifact}/${jvmArtifact}-${v}-sources.jar" = sourcesJar "jvm";
    "${versionDir jvmArtifact}/${jvmArtifact}-${v}.pom" = pom { artifact = jvmArtifact; compile = apiDeps "jvm"; runtime = runtimeDeps "jvm"; };
    "${versionDir jvmArtifact}/${jvmArtifact}-${v}.module" = jvmModule;
    "${gdir}/${jvmArtifact}/maven-metadata.xml" = metadataXml jvmArtifact;
    "${versionDir project.name}/${project.name}-${v}.jar" = metadataJar;
    "${versionDir project.name}/${project.name}-${v}.pom" = pom { artifact = project.name; compile = [ ]; packaging = "pom"; };
    "${versionDir project.name}/${project.name}-${v}.module" = rootModule;
    "${gdir}/${project.name}/maven-metadata.xml" = metadataXml project.name;
  } // (if n == null then { } else {
    "${versionDir macosArtifact}/${macosArtifact}-${v}.klib" = "${n.klib}/${project.name}.klib";
    "${versionDir macosArtifact}/${macosArtifact}-${v}-sources.jar" = sourcesJar "macos";
    "${versionDir macosArtifact}/${macosArtifact}-${v}.pom" = pom { artifact = macosArtifact; compile = apiDeps "macos"; runtime = runtimeDeps "macos"; packaging = "klib"; };
    "${versionDir macosArtifact}/${macosArtifact}-${v}.module" = macosModule;
    "${gdir}/${macosArtifact}/maven-metadata.xml" = metadataXml macosArtifact;
  });
  sums = concatLists (map (rel: let h = digests payload.${rel}; in
    map (a: { name = "${rel}.${a}"; value = toFile "sum" "${h.${a}}\n"; }) [ "sha1" "md5" "sha256" "sha512" ]) (attrNames payload));
  layout = payload // listToAttrs sums;

  repository = derivation {
    name = "${project.name}-${v}-maven-repository";
    inherit system;
    builder = "/bin/sh";
    args = [ "-c" ("set -e\n/bin/mkdir -p \"$out\"\n" + concatStringsSep "\n" (map (rel:
      "/bin/mkdir -p \"$out/${dirOf rel}\" && /bin/cp -c ${layout.${rel}} \"$out/${rel}\"") (attrNames layout))) ];
  };
in
{ inherit repository layout jvmModule rootModule; }
