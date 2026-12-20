# TrikeShed and Oroboros as a Kotlin Multiplatform project, said once, as data.  This file is the whole of what
# build.gradle.kts and settings.gradle.kts say about the build, minus Gradle's own machinery: coordinates, the
# source-set hierarchy, targets, compiler options and Maven dependencies.  Nothing here is Kotlin, and nothing here
# is Gradle's: the build (kotlin.nix) reads it, the resolver (maven.nix) locks its dependencies, the publication
# (publish.nix) lays it out as a Maven repository.
#
# Nothing under src/ moves.  The build writes to the Nix store only, never to build/ (Gradle's), so the two builds
# stand side by side.
{
  group = "borg.trikeshed";
  name = "TrikeShed";
  version = "0.1.0-SNAPSHOT";

  repositories = { central = "https://repo1.maven.org/maven2"; };

  kotlin = {
    version = "2.5.0";
    language = "2.5";
    # every source set, every target (build.gradle.kts: freeCompilerArgs, languageSettings.optIn)
    args = [
      "-opt-in=kotlin.RequiresOptIn"
      "-opt-in=kotlin.ExperimentalUnsignedTypes"
      "-opt-in=kotlinx.cinterop.UnsafeNumber"
      "-opt-in=kotlinx.cinterop.ExperimentalForeignApi"
      "-Xsuppress-version-warnings"
      "-Xexpect-actual-classes"
      "-Xallow-kotlin-package"
    ];
    # compiler plugins, by artifact (build.gradle.kts: plugin.serialization, plugin.allopen)
    plugins = {
      serialization = { artifact = "kotlin-serialization-compiler-plugin-embeddable"; options = [ ]; };
      allopen = { artifact = "kotlin-allopen-compiler-plugin-embeddable";
        options = [ "plugin:org.jetbrains.kotlin.allopen:annotation=org.openjdk.jmh.annotations.State" ]; };
    };
  };

  # the JDK the JVM target compiles against and runs on (build.gradle.kts: jvmToolchain(25); graalVersion)
  jdk = { release = 25; graal = "25.6.5.1"; };

  # The KMP hierarchy.  dependsOn is the `dependsOn` edge of a Gradle source set; `dirs` are directories under src/ by
  # their kind (kotlin sources, java sources, resources); a dependency is "g:a:v" with its Gradle configuration's
  # visibility (api: on a consumer's compile classpath; implementation: only at run time).
  sourceSets = {
    commonMain = {
      dependsOn = [ ];
      api = [ "org.jetbrains.kotlinx:atomicfu:0.33.0" ];
      implementation = [
        "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0"
        "org.jetbrains.kotlinx:kotlinx-serialization-core:1.12.0"
        "org.jetbrains.kotlinx:kotlinx-datetime:0.8.0-0.6.x-compat"
      ];
      # commonMain's Kotlin is the generated Forge assets too (generated.nix); its resources are baked into the jar
      generated = [ "forgeAssets" ];
    };
    nonPosixMain = { dependsOn = [ "commonMain" ]; };
    jvmMain = {
      dependsOn = [ "nonPosixMain" ];
      java = true;
      api = [ "org.gwtproject.web.bindery:requestfactory-client:2.13.1" ];
      implementation = [
        "org.openjdk.jmh:jmh-core:1.37"
        "org.openjdk.jmh:jmh-generator-annprocess:1.37"
        "org.ow2.asm:asm:9.11.1"
        "org.ow2.asm:asm-tree:9.11.1"
        "org.graalvm.polyglot:polyglot:25.6.5.1"
        "org.graalvm.polyglot:js-community:25.6.5.1"
        "org.graalvm.polyglot:python-community:25.6.5.1"
        "org.graalvm.python:python-bouncycastle-support:25.6.5.1"
        "org.bouncycastle:bcprov-jdk18on:1.85"
        "org.bouncycastle:bcpkix-jdk18on:1.85"
        "org.bouncycastle:bcutil-jdk18on:1.85"
        "dev.truffleruby:truffleruby:40.0.0"
        "org.graalvm.polyglot:llvm-community:25.6.5.1"
        "org.graalvm.truffle:truffle-api:25.6.5.1"
        "org.gwtproject.web.bindery:requestfactory-server:2.13.1"
        "org.jetbrains.kotlin:kotlin-scripting-common:2.5.0"
        "org.jetbrains.kotlin:kotlin-scripting-jvm:2.5.0"
        "org.jetbrains.kotlin:kotlin-scripting-jvm-host:2.5.0"
        "org.xerial:sqlite-jdbc:3.53.4.0"
        "org.slf4j:slf4j-api:2.0.20"
        "com.github.luben:zstd-jni:1.5.7-24"
      ];
    };
    # tests: compiled against the main compilation of the same target (Gradle's `associateWith`), so they see its internals
    commonTest = {
      dependsOn = [ ];
      implementation = [ "org.jetbrains.kotlin:kotlin-test:2.5.0" "org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0" ];
    };
    jvmTest = {
      dependsOn = [ "commonTest" ];
      implementation = [
        "org.junit.jupiter:junit-jupiter-api:5.14.4"
        "org.junit.jupiter:junit-jupiter-engine:5.14.4"
        "org.junit.vintage:junit-vintage-engine:5.14.4"
        "org.jetbrains.kotlin:kotlin-test-junit5:2.5.0"
        "junit:junit:4.13.2"
      ];
    };
    nativeMain = { dependsOn = [ "commonMain" ]; };
    posixMain = { dependsOn = [ "nativeMain" ]; };
    macosMain = { dependsOn = [ "posixMain" ]; };
    linuxMain = { dependsOn = [ "posixMain" ]; };
    mingwMain = { dependsOn = [ "nativeMain" "nonPosixMain" ]; };
    jsMain = { dependsOn = [ "nonPosixMain" ]; };
    wasmMain = { dependsOn = [ "nonPosixMain" ]; };
    wasmJsMain = { dependsOn = [ "wasmMain" ]; };
    wasmWasiMain = { dependsOn = [ "wasmMain" ]; };
  };

  # Targets.  `leaf` is the compilation's own source set; the hierarchy above gives the rest.  `built` says whether this
  # build compiles it: a target left out is still in the hierarchy (a consumer's metadata and a later builder read it).
  targets = {
    jvm = { platform = "jvm"; leaf = "jvmMain"; built = true;
      # data fetched by pin into the jar's resources (fetchSumoCorpus): a pins file, and the directory it lands in
      corpora.sumo = { pins = "utils/sumo/sumo-corpus.pins"; into = "sumo"; };
      # the test compilation: its leaf, and the JUnit Platform launcher that runs it (junit-platform-console, matching Jupiter 5.14.4)
      test = { leaf = "jvmTest"; launcher = "org.junit.platform:junit-platform-console:1.14.4";
        # the test JVM's flags (build.gradle.kts: tasks.withType<Test>)
        jvmArgs = [ "-Xmx3g" "--enable-native-access=ALL-UNNAMED"
          "--add-exports=java.base/jdk.internal.classfile=ALL-UNNAMED"
          "--add-exports=java.base/jdk.internal.classfile.constantpool=ALL-UNNAMED"
          "--add-exports=java.base/jdk.internal.classfile.instruction=ALL-UNNAMED"
          "--add-exports=java.base/jdk.internal.classfile.components=ALL-UNNAMED" ]; }; };
    macos = { platform = "native"; konan = "macos_arm64"; leaf = "macosMain"; built = true;
      # a cinterop is a .def file under src/ and the host inputs it needs (K/N reads the headers of the host's Xcode and
      # of these; no program of theirs runs).  `needs` names an argument of native.nix: a path, null to leave it out.
      cinterops = {
        posixSpawn = { def = "posixMain/resources/META-INF/cinterop/posix_spawn.def"; };
        mlx = { def = "macosMain/resources/META-INF/cinterop/mlx.def"; needs = "homebrew"; };
        mlnixC = { def = "macosMain/resources/META-INF/cinterop/mlnixC.def"; needs = "mlirNix"; extraSources = [ "mlirMain" ]; };
      };
      # the executables the macos target links (build.gradle.kts: binaries { executable("canary") { entryPoint ... } })
      executables = {
        canary = "borg.trikeshed.canary.main";
        ledger = "borg.trikeshed.userspace.benchmark.ledgerBenchmarkMain";
        mcpStdio = "borg.trikeshed.mux.mcpStdioMain";
        aria2 = "borg.trikeshed.cli.htx.main";
        jevaWorker = "borg.trikeshed.narsese.jevaWorkerMain";
        host = "borg.trikeshed.host.hostMain";
      }; };
    linuxX64 = { platform = "native"; konan = "linux_x64"; leaf = "linuxMain"; built = false; };
    linuxArm64 = { platform = "native"; konan = "linux_arm64"; leaf = "linuxMain"; built = false; };
    mingwX64 = { platform = "native"; konan = "mingw_x64"; leaf = "mingwMain"; built = false; };
    js = { platform = "js"; leaf = "jsMain"; built = false; };
    wasmJs = { platform = "wasm"; wasm = "js"; leaf = "wasmJsMain"; built = true; };
    wasmWasi = { platform = "wasm"; wasm = "wasi"; leaf = "wasmWasiMain"; built = true; };
  };

  # Oroboros: the daemon on the JVM target (build.gradle.kts: useOroborosDaemon, utils/oroboros).  It runs on a jlink
  # image of just the JDK modules it needs (jdeps over the jar and its runtime classpath: java.base java.compiler
  # java.desktop java.instrument java.naming java.scripting java.sql jdk.httpserver jdk.jfr jdk.management
  # jdk.unsupported, and the Graal SDK's two), plus what is reached by name rather than by reference: the JVMCI the
  # daemon asks for, the Graal compiler Truffle looks for beside it, TLS curves, charsets, zip file systems, HTTP.
  oroboros = {
    mainClass = "borg.trikeshed.daemon.OroborosDaemon";
    jvmArgs = [ "-Xmx24g" "--add-modules=jdk.internal.vm.ci" "--enable-native-access=ALL-UNNAMED" ];
    modules = [
      "java.base" "java.compiler" "java.desktop" "java.instrument" "java.logging" "java.management" "java.naming"
      "java.net.http" "java.scripting" "java.sql" "java.xml"
      "jdk.charsets" "jdk.crypto.ec" "jdk.graal.compiler" "jdk.httpserver" "jdk.internal.vm.ci" "jdk.jfr" "jdk.management"
      "jdk.unsupported" "jdk.zipfs" "org.graalvm.truffle.compiler"
    ];
  };

  # Kotlin/Native's own downloads for macos_arm64 (konan.properties of the distribution above): the LLVM that
  # cinterop and the linker use, libffi, lldb.  download.jetbrains.com, outside Maven: pinned by the sha256 of the bytes.
  konan.dependencies = {
    "llvm-21-aarch64-macos-essentials-97" = {
      url = "https://download.jetbrains.com/kotlin/native/resources/llvm/21-aarch64-macos/llvm-21-aarch64-macos-essentials-97.tar.gz";
      sha256 = "62fd78f090353aa7b2c6601ad6f95bd7a0b0558b18f86978043cc878321b408a";
    };
    "libffi-3.3-1-macos-arm64" = {
      url = "https://download.jetbrains.com/kotlin/native/libffi-3.3-1-macos-arm64.tar.gz";
      sha256 = "8ca0102ad5b626e8b1699f311ab098354a90154ea3e44951f28ebdd256862ba9";
    };
    "lldb-4-macos" = {
      url = "https://download.jetbrains.com/kotlin/native/lldb-4-macos.tar.gz";
      sha256 = "069193359103d4e4a4653f236e7a963e266a4a366905e858d4a68e701f43866e";
    };
  };
}
