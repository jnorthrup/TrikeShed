import java.io.OutputStream
import java.lang.classfile.ClassFile
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget
import org.jetbrains.kotlin.gradle.targets.js.webpack.KotlinWebpack
import org.jetbrains.kotlin.gradle.targets.js.ir.KotlinBrowserJsIr
import org.jetbrains.kotlin.gradle.targets.js.ir.KotlinJsIrTarget
import org.jetbrains.kotlin.gradle.targets.js.ir.WebpackConfigurator

plugins {
    kotlin("multiplatform") version "2.5.0"
    id("com.github.ben-manes.versions") version "0.66.0"
    `maven-publish`
    kotlin("plugin.serialization") version "2.5.0"
    kotlin("plugin.allopen") version "2.5.0"
    id("org.jetbrains.kotlinx.benchmark") version "0.5.0"
}

group = "borg.trikeshed"
version = "0.1.0-SNAPSHOT"
val enableNativeSharedLib = providers.gradleProperty("native.sharedLib").orNull == "true"
val enableBrowserTests = providers.gradleProperty("browserTests").orNull == "true"
// The checked-in yarn.lock holds the default dependency set and none of Karma's packages: with the browser tests on, a lock that differs is reported, not refused.
if (enableBrowserTests) {
    rootProject.plugins.withType<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnPlugin> {
        rootProject.extensions.getByType<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootExtension>().yarnLockMismatchReport =
            org.jetbrains.kotlin.gradle.targets.js.yarn.YarnLockMismatchReport.WARNING
    }
    rootProject.plugins.withType<org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnPlugin> {
        rootProject.extensions.getByType<org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnRootExtension>().yarnLockMismatchReport =
            org.jetbrains.kotlin.gradle.targets.js.yarn.YarnLockMismatchReport.WARNING
    }
}
val kotlinJsBrowserApps = listOf("forge", "documents", "spacegraph", "graal", "harness", "pages")
// Select the browser apps packaged with the daemon: -PkotlinJsApps=documents,spacegraph.
val kotlinJsApps = providers.gradleProperty("kotlinJsApps").orElse(kotlinJsBrowserApps.joinToString(",")).get()
    .split(',').map(String::trim).filter(String::isNotEmpty).toSet()
require(kotlinJsApps.all { it in kotlinJsBrowserApps }) { "kotlinJsApps must name apps in $kotlinJsBrowserApps" }
val linuxHost = System.getProperty("os.name").lowercase().contains("linux")
val arm64Host = System.getProperty("os.arch").lowercase() in setOf("aarch64", "arm64")
val enableLinuxX64Target = (linuxHost && !arm64Host) || providers.gradleProperty("enableLinuxX64").orNull == "true"
val enableLinuxArm64Target = (linuxHost && arm64Host) || providers.gradleProperty("enableLinuxArm64").orNull == "true"

// ── Locked versions ───────────────────────────────────────────────────────
// GraalVM CE 25.6.5.1 is the locked runtime (matches the JDK toolchain's bundled Truffle/JVMCI: Oracle GraalVM 25.6.5.1, JDK 25.0.5.1); JDK 25 toolchain.
val graalVersion = "25.6.5.1"

// Rebuild the retained scalar demonstration with an explicitly selected LLVM/MLIR SDK.
// This standard arithmetic lowering does not assert a Nix-to-LLVM pass exists.
val sulongDemoDir = layout.buildDirectory.dir("sulong").get().asFile
val sulongLlvmBin = providers.gradleProperty("sulongLlvmBin").orNull
fun sulongStage(name: String, tool: String, source: File, output: File, vararg flags: String) =
    tasks.register<Exec>(name) {
        group = "verification"
        val compiler = sulongLlvmBin?.let { File(it, tool) }
        inputs.file(source)
        inputs.property("compiler", compiler?.absolutePath ?: tool)
        compiler?.let { inputs.file(it) }
        outputs.file(output)
        doFirst { output.parentFile.mkdirs() }
        commandLine(compiler?.absolutePath ?: tool, *flags, source.absolutePath, "-o", output.absolutePath)
    }
val lowerSulongDemo = sulongStage("lowerSulongDemoMlir", "mlir-opt", file("docs/sulong-bitcode/add.mlir"),
    File(sulongDemoDir, "add.llvm.mlir"), "--convert-arith-to-llvm", "--convert-func-to-llvm", "--reconcile-unrealized-casts")
val translateSulongDemo = sulongStage("translateSulongDemoLlvm", "mlir-translate", File(sulongDemoDir, "add.llvm.mlir"),
    File(sulongDemoDir, "add.ll"), "--mlir-to-llvmir").also { it.configure { dependsOn(lowerSulongDemo) } }
val buildSulongDemoBitcode = sulongStage("buildSulongDemoBitcode", "llvm-as", File(sulongDemoDir, "add.ll"),
    File(sulongDemoDir, "add.bc")).also { it.configure { dependsOn(translateSulongDemo) } }
tasks.register("verifySulongDemoBitcode") {
    group = "verification"
    dependsOn(buildSulongDemoBitcode)
    val generated = File(sulongDemoDir, "add.bc")
    val retained = file("src/jvmTest/resources/sulong/add-mlir.bc")
    inputs.files(generated, retained)
    doLast { check(generated.readBytes().contentEquals(retained.readBytes())) { "Rebuilt LLVM fixture differs from retained bitcode" } }
}
val confixDir = file("src/jvmMain/llvm/confix")
val compileConfixBridge = tasks.register<Exec>("compileConfixBridge") {
    group = "verification"
    val compiler = sulongLlvmBin?.let { File(it, "clang") }
    inputs.file(File(confixDir, "bridge.c"))
    inputs.property("compiler", compiler?.absolutePath ?: "clang")
    compiler?.let { inputs.file(it) }
    val output = File(sulongDemoDir, "confix-bridge.bc")
    outputs.file(output)
    workingDir(projectDir)
    doFirst { output.parentFile.mkdirs() }
    commandLine(compiler?.absolutePath ?: "clang", "-target", "x86_64-unknown-linux-gnu", "-std=c11", "-O1",
        "-emit-llvm", "-c", "-fno-builtin", "-fno-stack-protector", "-fno-ident",
        "src/jvmMain/llvm/confix/bridge.c", "-o", File(sulongDemoDir, "confix-bridge.bc").absolutePath)
}
val buildConfixBitcode = tasks.register<Exec>("buildConfixBitcode") {
    group = "verification"
    dependsOn(compileConfixBridge)
    val linker = sulongLlvmBin?.let { File(it, "llvm-link") }
    inputs.files(File(confixDir, "confix.ll"), File(sulongDemoDir, "confix-bridge.bc"))
    inputs.property("linker", linker?.absolutePath ?: "llvm-link")
    linker?.let { inputs.file(it) }
    outputs.file(File(sulongDemoDir, "confix.bc"))
    commandLine(linker?.absolutePath ?: "llvm-link", File(sulongDemoDir, "confix-bridge.bc").absolutePath,
        File(confixDir, "confix.ll").absolutePath, "-o", File(sulongDemoDir, "confix.bc").absolutePath)
}
tasks.register("verifyConfixBitcode") {
    group = "verification"
    dependsOn(buildConfixBitcode)
    val generated = File(sulongDemoDir, "confix.bc")
    val retained = file("src/jvmTest/resources/sulong/confix.bc")
    inputs.files(generated, retained)
    doLast { check(generated.readBytes().contentEquals(retained.readBytes())) { "Rebuilt Confix bitcode differs" } }
}
val requestFactoryVersion = "2.13.1"

extra["versions.kotlinx-coroutines-core"] = "1.11.0"
extra["versions.kotlinx-coroutines-test"] = "1.11.0"
extra["versions.kotlinx-datetime"] = "0.8.0-0.6.x-compat"
extra["versions.kotlinx-serialization"] = "1.12.0"

val coroutinesVersion = extra["versions.kotlinx-coroutines-core"] as String
val coroutinesTestVersion = extra["versions.kotlinx-coroutines-test"] as String
val datetimeVersion = extra["versions.kotlinx-datetime"] as String
val serializationVersion = extra["versions.kotlinx-serialization"] as String

// Confix owns formats on every target; reject direct and transitive format runtimes.
allprojects {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "org.jetbrains.kotlinx" && listOf("json", "cbor").any { format ->
                val module = "kotlinx-serialization-$format"
                requested.name == module || requested.name.startsWith("$module-")
            }) {
                throw GradleException("Confix owns formats on every target; forbidden dependency: $requested")
            }
        }
    }
}


repositories {
    maven("https://oss.sonatype.org/content/repositories/snapshots/")
    mavenCentral()
    mavenLocal()
    gradlePluginPortal()
    maven("https://www.jitpack.io")
}

kotlin {
    @OptIn(ExperimentalKotlinGradlePluginApi::class) compilerOptions {
        apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_5)
        languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_5)
        freeCompilerArgs = listOf(
            "-opt-in=kotlin.RequiresOptIn",
            "-opt-in=kotlin.ExperimentalUnsignedTypes",
            "-opt-in=kotlinx.cinterop.UnsafeNumber",
            "-opt-in=kotlinx.cinterop.ExperimentalForeignApi",
            "-Xsuppress-version-warnings",
            "-Xexpect-actual-classes",
            "-Xallow-kotlin-package",
        )
    }

    jvmToolchain(25)

    jvm {
        @OptIn(ExperimentalKotlinGradlePluginApi::class) compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_25)
            freeCompilerArgs.addAll(
                listOf(
                    "-Xadd-exports=java.base/jdk.internal.classfile=ALL-UNNAMED",
                    "-Xadd-exports=java.base/jdk.internal.classfile.constantpool=ALL-UNNAMED",
                    "-Xadd-exports=java.base/jdk.internal.classfile.instruction=ALL-UNNAMED",
                    "-Xadd-exports=java.base/jdk.internal.classfile.components=ALL-UNNAMED"
                )
            )
        }
    }

    js {
        nodejs {
            // Mocha's default of 2 s fails a test that is only slow (13 of 913 here, 2.0 to 3.4 s); the JVM's ceiling on a hang is 120 s (C17).
            testTask { useMocha { timeout = "120s" } }
        }
        browser {
            testTask {
                enabled = enableBrowserTests
                useKarma {
                    useChromeHeadless()
                }
            }
        }
        val jsMainCompilation = compilations.getByName("main")
        // KGP creates webpack tasks automatically only for main; app compilations use the same configurator.
        val webpack = WebpackConfigurator((this as KotlinJsIrTarget).browser as KotlinBrowserJsIr)
        webpack.configureBuild {
            mainOutputFileName.set("${compilation.name}.js")
        }
        for (app in kotlinJsBrowserApps + "viewserver") {
            val application = compilations.create(app) {
                associateWith(jsMainCompilation)
            }
            binaries.executable(application)
            if (app in kotlinJsBrowserApps) webpack.setupBuild(application)
        }
        // The aria2/IPFS RPC client CLI on node: src/jsAria2 is only the process glue; the CLI is commonMain's runHtxCli.
        // ./gradlew jsAria2Aria2ProductionExecutableCompileSync, npm install in the package dir → node build/js/packages/TrikeShed-aria2/kotlin/TrikeShed-aria2.js
        binaries.executable(compilations.create("aria2") { associateWith(jsMainCompilation) })
        val uringBenchmark = compilations.create("uringBenchmark") {
            associateWith(jsMainCompilation)
            defaultSourceSet.kotlin.srcDir("src/jsBenchmark/kotlin")
        }
        binaries.executable(uringBenchmark)
    }

    // The Node this plugin picks for Wasm (26.2.0) dies with "Fatal process out of memory: Zone" in V8's optimizing Wasm compiler (on a
    // background thread, in its type analysis) after 233 to 352 of the 919 tests: 3 runs of 3 on wasmJs and 2 of 2 on wasmWasi, and 5 more on
    // wasmJs with other V8 flags. Without loop peeling the 919 pass: 2 runs of 2 on wasmJs (42 s) and 1 on wasmWasi (22 s).
    // Only the test tasks take the flag. A Node that does not know it refuses to start, so a Node that drops the flag needs this line gone.
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        nodejs {
            testTask { nodeJsArgs.add("--no-wasm-loop-peeling") }
        }
        browser {
            testTask {
                enabled = enableBrowserTests
                useKarma {
                    useChromeHeadless()
                }
            }
        }
        binaries.executable()
        // The aria2/IPFS RPC client CLI on node (src/wasmJsAria2): fetch() is the wire, commonMain's runHtxCli the CLI.
        val wasmMain = compilations.getByName("main")
        binaries.executable(compilations.create("aria2") { associateWith(wasmMain) })
    }

    // WASI preview 1 (wasmtime, node): files through the preopened directories, no sockets, no JS host.
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmWasi {
        nodejs {
            testTask { nodeJsArgs.add("--no-wasm-loop-peeling") }
        }
        binaries.executable()
        // The aria2/IPFS RPC client CLI under WASI (src/wasmWasiAria2): parses, validates and reports; preview 1 has no sockets for the RPC.
        val wasmMain = compilations.getByName("main")
        binaries.executable(compilations.create("aria2") { associateWith(wasmMain) })
    }

    // ── Host-detected native targets — ACTIVE PLATFORM ONLY ─────────────────
    // No mobile shit: ios/watchos/tvos removed (dead targets that only produced
    // "cannot run on the current host" noise and slowed configuration). The
    // active platform is this host; mingwX64 stays property-gated for CI.
    val hostOs = System.getProperty("os.name").lowercase()
    val isMac = hostOs.contains("mac")
    val isLinux = hostOs.contains("linux")
    val isWindowsHost = hostOs.startsWith("windows")

    // mingwX64: always on a Windows host, and on other hosts with -PenableMingwX64=true (cross-compiled; the .exe runs
    // on Windows with no JVM). No cinterop: posix_spawn.def is POSIX, and src/mingwMain reaches Winsock and Win32
    // through the platform klibs.
    if (isWindowsHost || providers.gradleProperty("enableMingwX64").orNull == "true") {
        mingwX64("mingwX64") {
            // The aria2/IPFS RPC client CLI as a Windows .exe: ./gradlew linkAria2ReleaseExecutableMingwX64 -PenableMingwX64=true.
            binaries.executable("aria2") { entryPoint = "borg.trikeshed.cli.htx.main" }
            // The host shell with keymux and modelmux as commands: ./gradlew linkHostReleaseExecutableMingwX64 -PenableMingwX64=true.
            binaries.executable("host") { entryPoint = "borg.trikeshed.host.hostMain" }
        }
    }

    val mlirNixDir = providers.gradleProperty("mlirNix.dir").orNull ?: "${rootDir}/../mlir-nix"
    val mlirNixLib = file("${mlirNixDir}/build/lib/libmlnix-c.dylib")
    // A goal worktree has no ../mlir-nix beside it; without the library the macos target quietly loses the cinterop, src/mlirMain and the executable.
    if (isMac && !mlirNixLib.exists()) logger.lifecycle("macos: mlnixC cinterop, src/mlirMain and the mlirMain executable are out of this build: $mlirNixLib is absent. Pass -PmlirNix.dir=<mlir-nix checkout> to include them.")

    if (isMac) {
        macosArm64("macos") {
            compilations.getByName("main") {
                cinterops {
                    val posixSpawn = create("posixSpawn") {
                        defFile = project.file("src/posixMain/resources/META-INF/cinterop/posix_spawn.def")
                    }
                    // MLX through mlx-c (Homebrew): the macOS native tensor core, see docs/mlx-tensor-core.md.
                    create("mlx") {
                        defFile = project.file("src/macosMain/resources/META-INF/cinterop/mlx.def")
                    }
                    // The mlnix dialects' C surface (mlir-nix: include/mlnix-c/MlnixC.h, build/lib/libmlnix-c.dylib), present only
                    // where mlir-nix is built beside this checkout (-PmlirNix.dir=... names it elsewhere).
                    if (mlirNixLib.exists()) create("mlnixC") {
                        defFile = project.file("src/macosMain/resources/META-INF/cinterop/mlnixC.def")
                        compilerOpts("-I${mlirNixDir}/include")
                    }
                }
                if (mlirNixLib.exists()) defaultSourceSet.kotlin.srcDir("src/mlirMain/kotlin")
            }
            // The POSIX non-Linux canary (Jim, 2026-09-06): one native executable that runs
            // commonMain end to end with no JVM. Several main()s live on the native classpath,
            // so the entry point is named. Link: ./gradlew linkCanaryReleaseExecutableMacos
            // → build/bin/macos/canaryReleaseExecutable/canary.kexe
            binaries {
                executable("canary") {
                    entryPoint = "borg.trikeshed.canary.main"
                }
                // Ledger head-to-head with the Rust contender (cocaine-rats loom-isam): same events, same files.
                // ./gradlew linkLedgerReleaseExecutableMacos → build/bin/macos/ledgerReleaseExecutable/ledger.kexe
                executable("ledger") {
                    entryPoint = "borg.trikeshed.userspace.benchmark.ledgerBenchmarkMain"
                }
                // ModelMux + Zenith as an MCP server over stdio: McpStdio (commonMain) with posixMain's descriptors under it.
                // ./gradlew linkMcpStdioReleaseExecutableMacos → build/bin/macos/mcpStdioReleaseExecutable/mcpStdio.kexe
                executable("mcpStdio") {
                    entryPoint = "borg.trikeshed.mux.mcpStdioMain"
                }
                // The aria2/IPFS RPC client CLI (commonMain runHtxCli under nativeMain's stdio glue).
                // ./gradlew linkAria2ReleaseExecutableMacos → build/bin/macos/aria2ReleaseExecutable/aria2.kexe
                executable("aria2") {
                    entryPoint = "borg.trikeshed.cli.htx.main"
                }
                executable("jevaWorker") {
                    entryPoint = "borg.trikeshed.narsese.jevaWorkerMain"
                }
                // The host shell (borg.trikeshed.host: Init, MultiCall, Shell) with keymux and modelmux as commands.
                // ./gradlew linkHostReleaseExecutableMacos → build/bin/macos/hostReleaseExecutable/host.kexe
                executable("host") {
                    entryPoint = "borg.trikeshed.host.hostMain"
                }
                // Kotlin/Native host of the mlnix dialects: parses, verifies and prints a module through mlir-nix's C surface.
                // ./gradlew linkMlirMainReleaseExecutableMacos → build/bin/macos/mlirMainReleaseExecutable/mlirMain.kexe
                if (mlirNixLib.exists()) executable("mlirMain") {
                    entryPoint = "borg.trikeshed.mlir.mlirMain"
                    linkerOpts("-L${mlirNixDir}/build/lib", "-lmlnix-c", "-rpath", "${mlirNixDir}/build/lib")
                }
                // K/N 2.4.20/2.4.21 ship macos_arm64 system caches tagged iOS (LC_BUILD_VERSION platform 2,
                // e.g. CoreFoundationBase); Xcode 26 ld refuses to link them into a macOS binary, the test binary too.
                // Carried to 2.5.0 without a Mac to re-check; drop it once a 2.5.x macOS link succeeds with caches.
                configureEach {
                    @OptIn(org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeCacheApi::class)
                    disableNativeCache(
                        org.jetbrains.kotlin.gradle.plugin.mpp.DisableCacheInKotlinVersion.`2_5_0`,
                        "K/N macos_arm64 system caches are tagged iOS; Xcode 26 ld rejects them",
                    )
                }
            }
        }
        // macIntel: nobody cares (Jim, 2026-09-05). The arm64 target above is named
        // "macos", so `macosMain` is ITS default source set and macosX64Main cannot
        // also depend on it ("can't depend on 'macosMain' which is a default source
        // set for compilation"). Kept as a comment, not deleted.
        // macosX64("macosX64") {
        //     compilations.getByName("main") {
        //         cinterops {
        //             create("posixSpawn") {
        //                 defFile = project.file("src/posixMain/resources/META-INF/cinterop/posix_spawn.def")
        //             }
        //         }
        //     }
        // }
    }

    if (enableLinuxX64Target) {
        linuxX64 {
            if (enableNativeSharedLib) {
                binaries.sharedLib { baseName = "trikeshed" }
            }
        }
    }
    if (enableLinuxArm64Target) {
        linuxArm64 {
            if (enableNativeSharedLib) {
                binaries.sharedLib { baseName = "trikeshed" }
            }
        }
    }

    sourceSets {
        val commonMain = getByName("commonMain") {
            dependencies {
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")
                api("org.jetbrains.kotlinx:atomicfu:0.33.0")
                // Core supplies annotations, descriptors and generated serializer contracts.
                // Confix owns formats on every target; no kotlinx JSON/CBOR frontend.
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:$serializationVersion")
                
                implementation("org.jetbrains.kotlinx:kotlinx-datetime:$datetimeVersion")
            }
            // Slab tree restored to the compile path: TODO() is the sanctioned
            // escape hatch (PRELOAD build hygiene); compilation is not bypassed.

        }

        val commonTest = getByName("commonTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:$coroutinesTestVersion")
            }
        }

        val jvmMain = getByName("jvmMain") {
            resources.srcDir("src/jvmMain/resources")
            // Default SUMO resources are Merge + Mid-level only.
            resources.srcDir(layout.buildDirectory.dir("generated/sumo/resources"))
            dependencies {
                implementation("org.openjdk.jmh:jmh-core:1.37")
                implementation("org.openjdk.jmh:jmh-generator-annprocess:1.37")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")
                
                implementation("org.ow2.asm:asm:9.11.1")
                implementation("org.ow2.asm:asm-tree:9.11.1")

                // TruffleRuby 40.0.0 is the latest on Maven; its pom pins Truffle 25.3.4.1 and none is published for graalVersion.
                implementation("org.graalvm.polyglot:polyglot:$graalVersion")
                implementation("org.graalvm.polyglot:js-community:$graalVersion")
                implementation("org.graalvm.polyglot:python-community:$graalVersion")
                implementation("org.graalvm.python:python-bouncycastle-support:$graalVersion")
                // python-bouncycastle-support lists these three as optional from 25.6, so they stop being transitive; JvmLibp2pTls and GraalPy's integration use them.
                implementation("org.bouncycastle:bcprov-jdk18on:1.85")
                implementation("org.bouncycastle:bcpkix-jdk18on:1.85")
                implementation("org.bouncycastle:bcutil-jdk18on:1.85")
                implementation("dev.truffleruby:truffleruby:40.0.0")
                implementation("org.graalvm.polyglot:llvm-community:$graalVersion")
                implementation("org.graalvm.truffle:truffle-api:$graalVersion")
                implementation("org.gwtproject.web.bindery:requestfactory-server:$requestFactoryVersion")
                api("org.gwtproject.web.bindery:requestfactory-client:$requestFactoryVersion")

                // Kotlin scripting host: `language: "kotlin"` design-doc views compile
                // against the daemon's own classpath and evaluate in its classloader.
                implementation(kotlin("scripting-common"))
                implementation(kotlin("scripting-jvm"))
                implementation(kotlin("scripting-jvm-host"))

                // Tika is loaded from the managed utils/subvm/tika module by TikaRuntime.
                implementation("org.xerial:sqlite-jdbc:3.53.4.0")
                implementation("org.slf4j:slf4j-api:2.0.20")
                // Opt-in compression dictionaries; ISAM framing and all file I/O remain commonMain.
                implementation("com.github.luben:zstd-jni:1.5.7-24")

                // Stanford CoreNLP is deliberately NOT here any more. It has no compile-time
                // reference anywhere in src/ — the vm.corenlp/vm.corenlp.extract legos reach it
                // only through Java.type('edu.stanford.nlp…') inside a guest script — so the only
                // reason it sat on this classpath was that InProcessIsolate could resolve guest
                // classes from the host classpath and nowhere else. It is GPL v3 and stages ~472MB
                // into build/staging/lib on every daemon launch, for a library the deploy's own
                // classes never call.
                //
                // It is now a GUEST MODULE: utils/subvm/corenlp (classes/ + lib/, the same shape as
                // a TrikeShed deploy), resolved by the standalone utils/subvm build and mounted
                // into a per-guest URLClassLoader via VmSpec.module. Install with:
                //     ./gradlew -p utils/subvm installCorenlp
                // Same for Camel (utils/subvm/camel), which was never a dependency here at all.
            }
            kotlin.srcDir("src/jmhMain/kotlin")
            resources.srcDir("src/jmhMain/resources")
        }

        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation("org.junit.jupiter:junit-jupiter-api:5.14.4")
                implementation("org.junit.jupiter:junit-jupiter-engine:5.14.4")
                implementation("org.junit.vintage:junit-vintage-engine:5.14.4")
                implementation("org.jetbrains.kotlin:kotlin-test-junit5")
                implementation("junit:junit:4.13.2")
            }
        }

        val nativeMain = maybeCreate("nativeMain").apply { dependsOn(commonMain) }
        val nativeTest = maybeCreate("nativeTest").apply { dependsOn(commonTest) }
        val posixMain = maybeCreate("posixMain").apply { dependsOn(nativeMain) }
        val posixTest = maybeCreate("posixTest").apply { dependsOn(nativeTest) }
        // Native targets are host- and property-gated above, so their source sets are created
        // only when the target they belong to exists — asked of the target list rather than by
        // re-deriving the gate, which cannot drift. Creating them unconditionally left linuxMain,
        // linuxTest, mingwX64Main and mingwX64Test attached to no compilation on every Mac build,
        // which is the "Unused Kotlin Source Sets" warning.
        if (targets.findByName("linuxX64") != null || targets.findByName("linuxArm64") != null) {
            // The default hierarchy template is disabled; connect the shared Linux sources.
            val linuxMain = maybeCreate("linuxMain").apply {
                dependsOn(posixMain)
                // resources/liburing is the liburing source tree buildLiburing compiles, not a klib resource; its man
                // pages hold symlinks to pages the vendored tree omits, which processResources cannot follow.
                resources.exclude("liburing/**")
            }
            val linuxTest = maybeCreate("linuxTest").apply { dependsOn(posixTest) }
            for (target in listOf("linuxX64", "linuxArm64")) {
                findByName("${target}Main")?.dependsOn(linuxMain)
                findByName("${target}Test")?.dependsOn(linuxTest)
            }
        }
        if (targets.findByName("mingwX64") != null) {
            // mingwMain: the Windows actuals (Winsock, WSAPoll, Win32 files) over nativeMain; mingwX64Main is the
            // target's own default source set, so the target wires the compilation.
            val mingwMain = maybeCreate("mingwMain").apply { dependsOn(nativeMain); dependsOn(maybeCreate("nonPosixMain")) }
            maybeCreate("mingwX64Main").apply { dependsOn(mingwMain) }
            maybeCreate("mingwX64Test").apply { dependsOn(nativeTest) }
        }
        val macosMain = maybeCreate("macosMain").apply { dependsOn(posixMain) }
        val macosTest = maybeCreate("macosTest").apply { dependsOn(posixTest) }

        val nonPosixMain = maybeCreate("nonPosixMain").apply { dependsOn(commonMain) }
        findByName("jvmMain")?.dependsOn(nonPosixMain)
        findByName("jsMain")?.dependsOn(nonPosixMain)
        // wasmMain: actuals shared by wasmJs and wasmWasi (no JS interop); each target adds its host bindings.
        val wasmMain = maybeCreate("wasmMain").apply { dependsOn(nonPosixMain) }
        findByName("wasmJsMain")?.dependsOn(wasmMain)
        findByName("wasmWasiMain")?.dependsOn(wasmMain)

        // Source Set Hierarchy Documentation:
        // - posixMain: Code shared across posix platforms (macOS, Linux)
        // - macosMain: macOS-specific code
        // - linuxMain: Linux-specific code
        // - appleMain: Apple-platform-specific code (macOS, iOS, etc.)
        // Note: Default KMP hierarchy handles macosX64Main -> macosMain -> appleMain -> nativeMain.
        // We explicitly connect macosMain and linuxMain to posixMain above.
        
        findByName("macosMain")?.dependsOn(posixMain)
        // findByName("macosX64Main")?.dependsOn(getByName("macosMain"))   // macIntel target commented out above
        findByName("macosTest")?.dependsOn(posixTest)
        // findByName("macosX64Test")?.dependsOn(posixTest)
        // linuxMain/linuxTest are connected where they are created, above.
        // T7 browser storage: IndexedDB test doubles for JS/Wasm storage tests.
        getByName("jsMain") {
            dependencies {
                // Browser libraries the Kotlin/JS pages bind (were hand-vendored copies under web/vendor).
                npm("lucide", "0.468.0")
                npm("d3-force", "3.0.0")
                npm("fflate", "0.8.2")
            }
        }
        getByName("jsTest") {
            dependencies {
                npm("fake-indexeddb", "6.0.0")
            }
        }
        getByName("wasmJsTest") {
            dependencies {
                npm("fake-indexeddb", "6.0.0")
            }
        }

        all {
            languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi")
            languageSettings.optIn("kotlin.RequiresOptIn")
        }
    }

    // NOTE: commonMain srcDir for generated Forge assets is wired after
    // generateForgeAssets is registered (see below) — a forward reference
    // here cannot resolve at configuration time.
}

// The browser bundles are a downstream artifact of commonMain, built on their own schedule: the JVM
// compiles, tests and packages without them (GWT's split between the compiled page and the server that
// hosts it). Only what HOSTS pages consumes them: the daemon and page servers get them as one more jar on
// the staged lib classpath (the AOT classpath is jars only), the Pages publisher reads the staged
// directory, and the manual-browser tests (*_UI=1) add the jar to their own classpath.
// Shared Kotlin -> app compilation -> webpack -> staging -> bundles jar -> hosts.
val stageKotlinJs = tasks.register<Sync>("stageKotlinJs") {
    group = "forge"
    description = "Package the Kotlin/JS browser apps selected by kotlinJsApps."
    for (app in kotlinJsApps) {
        val bundle = tasks.named<KotlinWebpack>("jsBrowser${app.replaceFirstChar(Char::uppercase)}ProductionWebpack")
        from(bundle.flatMap { it.outputDirectory }) { into("web/kotlin/$app") }
    }
    into(layout.buildDirectory.dir("generated/kotlinJs/resources"))
}

val kotlinJsBundlesJar = tasks.register<Jar>("kotlinJsBundlesJar") {
    group = "forge"
    description = "Package the staged browser bundles (web/kotlin/<app>/) as the jar the daemon and page servers serve /kotlin/ from."
    from(stageKotlinJs)
    archiveClassifier.set("web")
}

// Bounded PDF -> native Confix -> Panels demonstration. Only this bootstrap is
// taken from test output; JUnit and other test classes are not runtime dependencies.
val airgapDocumentEntry = tasks.register<Jar>("airgapDocumentEntryJar") {
    group = "distribution"
    dependsOn("jvmTestClasses")
    from(kotlin.jvm().compilations.getByName("test").output.classesDirs) {
        include("borg/trikeshed/lcnc/AirgapDocumentMainKt*.class")
    }
    archiveClassifier.set("airgap-document-entry")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val airgapDocumentPages = tasks.register<Jar>("airgapDocumentPagesJar") {
    group = "distribution"
    val spacegraph = tasks.named<KotlinWebpack>("jsBrowserSpacegraphProductionWebpack")
    from(spacegraph.flatMap { it.outputDirectory }) { into("web/kotlin/spacegraph") }
    archiveClassifier.set("airgap-document-web")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val airgapDocumentLibraries = configurations.create("airgapDocumentLibraries") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    add(airgapDocumentLibraries.name, "org.jetbrains.kotlin:kotlin-stdlib:2.5.0")
    add(airgapDocumentLibraries.name, "org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:$coroutinesVersion")
    add(airgapDocumentLibraries.name, "org.jetbrains.kotlinx:atomicfu-jvm:0.33.0")
    add(airgapDocumentLibraries.name, "org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:$serializationVersion")
    add(airgapDocumentLibraries.name, "org.jetbrains.kotlinx:kotlinx-datetime-jvm:$datetimeVersion")
    add(airgapDocumentLibraries.name, "org.graalvm.polyglot:polyglot:$graalVersion")
    add(airgapDocumentLibraries.name, "org.graalvm.polyglot:llvm-community:$graalVersion")
}
val airgapDocumentRuntime = files(tasks.named("jvmJar"), airgapDocumentEntry, airgapDocumentPages,
    airgapDocumentLibraries.filter { it.extension == "jar" })
val airgapDocumentScripts = tasks.register<org.gradle.jvm.application.tasks.CreateStartScripts>("airgapDocumentStartScripts") {
    group = "distribution"
    applicationName = "airgap-document"
    mainClass.set("borg.trikeshed.lcnc.AirgapDocumentMainKt")
    classpath = airgapDocumentRuntime
    outputDir = layout.buildDirectory.dir("generated/airgap-document/bin").get().asFile
    defaultJvmOpts = listOf("--enable-native-access=ALL-UNNAMED", "-Xmx768m", "-XX:ActiveProcessorCount=2",
        "-Dpolyglot.engine.WarnInterpreterOnly=false", "-Dtrikeshed.airgap=true")
}

val airgapDocumentInstall = tasks.register<Sync>("airgapDocumentInstall") {
    group = "distribution"
    description = "Stage the bounded document demonstration; JDK, OS libraries and network isolation are separate release inputs."
    duplicatesStrategy = DuplicatesStrategy.FAIL
    into(layout.buildDirectory.dir("install/airgap-document"))
    from(airgapDocumentScripts) {
        include("airgap-document")
        into("bin")
        filePermissions { unix("rwxr-xr-x") }
    }
    from(airgapDocumentRuntime) { into("lib") }
    from("src/jvmTest/resources/sulong") { include("add-mlir.bc", "confix.bc"); into("modules") }
    from("src/jvmTest/resources/documents/coinbase-suski") { into("assets") }
    from("LICENSE", "NOTICE.md")
    from("release/airgap-document/README.md")
}

tasks.register<Zip>("airgapDocumentZip") {
    group = "distribution"
    description = "Archive the relocatable application layer; this task alone does not establish a sealed offline runtime."
    from(airgapDocumentInstall) { into("airgap-document") }
    archiveBaseName.set("airgap-document")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// Standalone Pi: the host still uses the project JVM jar, but the guest needs only
// the JS language and the common runtime, not the daemon's Python/Ruby/LLVM stack.
// This closure must be exercised by a real packaged-process smoke test before release.
val graalPiRuntime = configurations.create("graalPiRuntime") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    add(graalPiRuntime.name, "org.jetbrains.kotlin:kotlin-stdlib:2.5.0")
    add(graalPiRuntime.name, "org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:$coroutinesVersion")
    add(graalPiRuntime.name, "org.jetbrains.kotlinx:atomicfu-jvm:0.33.0")
    add(graalPiRuntime.name, "org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:$serializationVersion")
    add(graalPiRuntime.name, "org.jetbrains.kotlinx:kotlinx-datetime-jvm:$datetimeVersion")
    add(graalPiRuntime.name, "org.graalvm.polyglot:polyglot:$graalVersion")
    add(graalPiRuntime.name, "org.graalvm.polyglot:js-community:$graalVersion")
}

val graalPiPages = tasks.register<Jar>("graalPiPagesJar") {
    group = "distribution"
    description = "Package only the production Pages browser bundle for Graal Pi."
    val pages = tasks.named<KotlinWebpack>("jsBrowserPagesProductionWebpack")
    from(pages.flatMap { it.outputDirectory }) { into("web/kotlin/pages") }
    archiveClassifier.set("pi-pages")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val graalPiScripts = tasks.register<org.gradle.jvm.application.tasks.CreateStartScripts>("graalPiStartScripts") {
    group = "distribution"
    description = "Generate relocatable launchers for the standalone Graal Pi host."
    applicationName = "graal-pi"
    mainClass.set("borg.trikeshed.pi.GraalPiMain")
    classpath = files(tasks.named("jvmJar"), graalPiPages, graalPiRuntime)
    outputDir = layout.buildDirectory.dir("generated/graal-pi/bin").get().asFile
    defaultJvmOpts = listOf("--add-modules=jdk.httpserver", "--enable-native-access=ALL-UNNAMED")
}

val graalPiInstall = tasks.register<Sync>("graalPiInstall") {
    group = "distribution"
    description = "Stage the standalone Graal Pi distribution under build/install/graal-pi."
    dependsOn(graalPiScripts)
    duplicatesStrategy = DuplicatesStrategy.FAIL
    into(layout.buildDirectory.dir("install/graal-pi"))
    from(graalPiScripts) {
        include("graal-pi")
        into("bin")
        filePermissions { unix("rwxr-xr-x") }
    }
    from(graalPiScripts) {
        include("graal-pi.bat")
        into("bin")
        filePermissions { unix("rw-r--r--") }
    }
    from(files(tasks.named("jvmJar"), graalPiPages, graalPiRuntime)) { into("lib") }
    from("LICENSE", "NOTICE.md")
    from("release/graal-pi/README.md")
    from("src/jvmMain/resources/pi-core") { into("source/pi-core") }
    from("tools/pi-core") { into("source/tools/pi-core") }
    from("src/jvmMain/kotlin/borg/trikeshed/pi") { into("source/host/pi") }
    from("src/jvmMain/kotlin/borg/trikeshed/forge/server/PiWire.kt") { into("source/host/forge/server") }
    from("src/commonMain/resources/web/pi.html") { into("source/web") }
    from("src/jsPages/kotlin/borg/trikeshed/web/pages/PiPage.kt") { into("source/web") }
}

val graalPiZip = tasks.register<Zip>("graalPiZip") {
    group = "distribution"
    description = "Build a relocatable Graal Pi zip; validate it before publishing."
    from(graalPiInstall) { into("graal-pi"); exclude("bin/graal-pi") }
    from(graalPiInstall) {
        into("graal-pi")
        include("bin/graal-pi")
        filePermissions { unix("rwxr-xr-x") }
    }
    archiveBaseName.set("graal-pi")
    archiveVersion.set(providers.gradleProperty("graalPiVersion").orElse(project.version.toString()))
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val graalPiTar = tasks.register<Tar>("graalPiTar") {
    group = "distribution"
    description = "Build a relocatable Graal Pi tar.gz; validate it before publishing."
    from(graalPiInstall) { into("graal-pi"); exclude("bin/graal-pi") }
    from(graalPiInstall) {
        into("graal-pi")
        include("bin/graal-pi")
        filePermissions { unix("rwxr-xr-x") }
    }
    archiveBaseName.set("graal-pi")
    archiveVersion.set(providers.gradleProperty("graalPiVersion").orElse(project.version.toString()))
    archiveExtension.set("tar.gz")
    compression = Compression.GZIP
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

tasks.register("graalPiDist") {
    group = "distribution"
    description = "Build both Graal Pi archives."
    dependsOn(graalPiZip, graalPiTar)
}

tasks.named<org.gradle.language.jvm.tasks.ProcessResources>("jvmProcessResources") {
    // Purge what an earlier layout staged here: processedResources must not shadow the bundles jar.
    doFirst { destinationDir.resolve("web/kotlin").deleteRecursively() }
}

// ─────────────────────────────────────────────────────────────────
// Gradle Configuration Cache / Deprecation Suppression Hooks
// ─────────────────────────────────────────────────────────────────

tasks.named("checkKotlinGradlePluginConfigurationErrors") {
    enabled = false
}

// ─────────────────────────────────────────────────────────────────
// CInterop - Linux production actuals import this binding directly.
// ─────────────────────────────────────────────────────────────────

val liburingSource = layout.projectDirectory.dir("src/linuxMain/resources/liburing")
val prebuiltLiburing = providers.gradleProperty("uringLiburingBuildDir")
val liburingBuild = layout.dir(prebuiltLiburing.map { project.file(it) })
    .orElse(layout.buildDirectory.dir("native/liburing"))
val validatePrebuiltLiburing = tasks.register("validatePrebuiltLiburing") {
    val prebuilt = prebuiltLiburing.isPresent
    onlyIf { prebuilt }
    val build = liburingBuild
    doLast {
        val required = listOf("src/liburing.a", "src/include/liburing/compat.h", "src/include/liburing/io_uring_version.h")
        val missing = required.filter { !build.get().file(it).asFile.isFile }
        check(missing.isEmpty()) {
            "uringLiburingBuildDir=${build.get().asFile} lacks required Linux build artifacts: ${missing.joinToString()}"
        }
    }
}
val configureLiburing = tasks.register<Exec>("configureLiburing") {
    dependsOn(validatePrebuiltLiburing)
    val prebuilt = prebuiltLiburing.isPresent
    onlyIf { !prebuilt }
    inputs.file(liburingSource.file("configure"))
    inputs.file(liburingSource.file("Makefile.common"))
    outputs.files(liburingBuild.map { it.file("config-host.mak") }, liburingBuild.map { it.file("config-host.h") },
        liburingBuild.map { it.file("src/include/liburing/compat.h") },
        liburingBuild.map { it.file("src/include/liburing/io_uring_version.h") })
    workingDir(liburingBuild)
    environment("CFLAGS", "-O3 -fPIC")
    commandLine("sh", liburingSource.file("configure").asFile.absolutePath, "--use-libc")
    val linux = linuxHost
    val buildDir = liburingBuild.get().asFile
    doFirst {
        check(linux) { "The liburing build requires a Linux host" }
        buildDir.mkdirs()
    }
}
val buildLiburing = tasks.register<Exec>("buildLiburing") {
    dependsOn(configureLiburing)
    val prebuilt = prebuiltLiburing.isPresent
    onlyIf { !prebuilt }
    inputs.dir(liburingSource.dir("src"))
    inputs.file(liburingSource.file("Makefile"))
    inputs.file(liburingSource.file("Makefile.common"))
    outputs.files(liburingBuild.map { it.file("src/liburing.a") }, liburingBuild.map { it.file("src/liburing-ffi.a") })
    commandLine("make", "-C", liburingBuild.get().asFile.absolutePath, "library", "ENABLE_SHARED=0", "-j2")
}

kotlin.targets.withType<KotlinNativeTarget>().configureEach {
    if (name == "linuxX64" || name == "linuxArm64") {
        compilations.getByName("main").cinterops.create("posixSpawn") {
            defFile = project.file("src/posixMain/resources/META-INF/cinterop/posix_spawn.def")
        }
        binaries.executable("uringBenchmark") {
            entryPoint = "borg.trikeshed.userspace.benchmark.main"
        }
        // The canary and the ledger head-to-head, as on macOS: build/bin/<target>/{canary,ledger}ReleaseExecutable/.
        binaries.executable("canary") {
            entryPoint = "borg.trikeshed.canary.main"
        }
        binaries.executable("ledger") {
            entryPoint = "borg.trikeshed.userspace.benchmark.ledgerBenchmarkMain"
        }
        // ModelMux + Zenith over stdio, as on macOS. ./gradlew linkMcpStdioReleaseExecutableLinuxX64
        // → build/bin/linuxX64/mcpStdioReleaseExecutable/mcpStdio.kexe (linkMcpStdioDebugExecutableLinuxX64 links faster).
        binaries.executable("mcpStdio") {
            entryPoint = "borg.trikeshed.mux.mcpStdioMain"
        }
        // The aria2/IPFS RPC client CLI, as on macOS: ./gradlew linkAria2ReleaseExecutableLinuxX64.
        binaries.executable("aria2") {
            entryPoint = "borg.trikeshed.cli.htx.main"
        }
        // The host shell, as on macOS, and a machine's init when it is process 1: ./gradlew linkHostReleaseExecutableLinuxX64
        // → build/bin/linuxX64/hostReleaseExecutable/host.kexe (linuxArm64: linkHostReleaseExecutableLinuxArm64).
        binaries.executable("host") {
            entryPoint = "borg.trikeshed.host.initMain"
        }
        compilations.getByName("main").cinterops.create("zlinux_uring") {
            defFile = project.file("src/linuxMain/resources/META-INF/cinterop/liburing.def")
            packageName("zlinux_uring")
            compilerOpts(
                "-I${liburingBuild.get().dir("src/include").asFile.absolutePath}",
                "-I${liburingSource.dir("src/include").asFile.absolutePath}",
                "-I${project.rootDir}/src/linuxMain/resources/io_uring_interop",
            )
            extraOpts("-libraryPath", liburingBuild.get().dir("src").asFile.absolutePath)
            tasks.named(interopProcessingTaskName).configure { dependsOn(buildLiburing) }
        }
    }
}

val configureNodeUring = tasks.register<Exec>("configureNodeUring") {
    dependsOn(buildLiburing)
    inputs.dir("src/jsMain/c")
    outputs.file(layout.buildDirectory.file("native/node/CMakeCache.txt"))
    commandLine("cmake", "-S", project.file("src/jsMain/c").absolutePath,
        "-B", layout.buildDirectory.dir("native/node").get().asFile.absolutePath,
        "-DURING_INCLUDE_DIR=${liburingBuild.get().dir("src/include").asFile.absolutePath};${liburingSource.dir("src/include").asFile.absolutePath}",
        "-DURING_LIBRARY=${liburingBuild.get().file("src/liburing.a").asFile.absolutePath}")
}
tasks.register<Exec>("buildNodeUring") {
    dependsOn(configureNodeUring)
    inputs.dir("src/jsMain/c")
    inputs.file(liburingBuild.map { it.file("src/liburing.a") })
    outputs.file(layout.buildDirectory.file("native/node/trikeshed_uring.node"))
    commandLine("cmake", "--build", layout.buildDirectory.dir("native/node").get().asFile.absolutePath, "--parallel", "2")
}

// ─────────────────────────────────────────────────────────────────
// Explicit Task Graph Hooks
// ─────────────────────────────────────────────────────────────────

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        // "started" is what makes a wedged run diagnosable: the last STARTED line
        // with no matching result names the test that is hanging, live, instead of
        // leaving the run a wall of daemon chatter with no test attached to it.
        // Per-test budgets live in src/jvmTest/resources/junit-platform.properties.
        events("started", "passed", "skipped", "failed")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    jvmArgs(
        "-Xmx6g",
        "--enable-native-access=ALL-UNNAMED",
        "--add-exports", "java.base/jdk.internal.classfile=ALL-UNNAMED",
        "--add-exports", "java.base/jdk.internal.classfile.constantpool=ALL-UNNAMED",
        "--add-exports", "java.base/jdk.internal.classfile.instruction=ALL-UNNAMED",
        "--add-exports", "java.base/jdk.internal.classfile.components=ALL-UNNAMED"
    )
    dependsOn("hotswapAgentJar")
}

tasks.named<Test>("jvmTest") {
    // A POM-only dependency (the GraalVM python, js and llvm meta-packages) resolves to its .pom, which is no class path entry:
    // the test JVM ignores it, and a test that hands its class path to a child process (CamelCorpusProcess) refuses it.
    classpath = classpath.filter { it.isDirectory || it.name.endsWith(".jar") }
    // Native integration is explicit; SDK paths and content pins are test inputs, never credentials.
    val nativeTest = listOf("mlnix", "mlnix.sha256", "adapter", "datalog").associateWith { field ->
        val name = "trikeshed.native.$field"
        providers.gradleProperty(name).orElse(providers.systemProperty(name)).orNull
    }
    nativeTest.forEach { (field, value) -> if (value != null) systemProperty("trikeshed.native.$field", value) }
    for (field in listOf("mlnix", "adapter")) nativeTest[field]?.let { path ->
        inputs.file(path).withPropertyName("native.$field").withPathSensitivity(PathSensitivity.NONE)
    }
    nativeTest["datalog"]?.let { path ->
        inputs.file("$path/datalog.nix").withPropertyName("native.datalog").withPathSensitivity(PathSensitivity.NONE)
    }
    // The manual-browser tests (any *_UI=1 gate) serve the compiled bundles from the classpath; no other test
    // reads one, so only an opted-in run depends on the JS build. -PkotlinJsBundles forces it.
    val serveBundles = System.getenv().any { (name, value) -> name.endsWith("_UI") && value == "1" } ||
        providers.gradleProperty("kotlinJsBundles").isPresent
    inputs.property("serveKotlinJsBundles", serveBundles)
    if (serveBundles) {
        dependsOn(kotlinJsBundlesJar)
        classpath += files(kotlinJsBundlesJar)
    }
    // The same canonical-curation contract can explicitly exercise the operator's provider.
    // Keep fixture/live runs distinct in Gradle's up-to-date checks; none of these inputs is a credential.
    listOf("TRIKESHED_CURATION_PROFILE", "TRIKESHED_CURATION_BASE", "TRIKESHED_CURATION_MODEL").forEach { name ->
        inputs.property(name, providers.environmentVariable(name).orElse(""))
    }
    val liveCuration = providers.environmentVariable("TRIKESHED_CURATION_PROFILE")
    outputs.upToDateWhen { !liveCuration.isPresent }
    outputs.doNotCacheIf("Live curation requires a new provider response") { liveCuration.isPresent }
    // Boundary tests read sources and build declarations outside the JVM compilation inputs.
    inputs.files(fileTree(projectDir) {
        include("**/*.gradle.kts", "**/*.gradle", "**/*.versions.toml")
        include("**/src/**/kotlin/**/*.kt", "**/src/**/java/**/*.java")
        exclude("**/build/**", "**/node_modules/**", "**/.*/**")
    }).withPropertyName("confixBoundarySources")
}

// The mlnix front end, opt in: -PmlnixFrontEnd=<package> (borg.trikeshed.lib first). The Kotlin compiler's IR of that package
// is imported to kir (src/kirPlugin), K2's own backend lowers none of it, mlnix-opt schedules it through Son (--kir-defer), and
// the kir JVM backend writes its classes; jvmTest then runs against those in place of K2's. Without the property nothing changes.
// -PmlnixTs: the TypeScript front end. src/tsMain's module goes through tsgo (TypeScript 7's sync API, src/tsKir) to kir,
// Son and the same JVM backend; jvmTest's src/mlnixTsTest then calls it from Kotlin and runs it against Node.
val mlnixFrontEnd = providers.gradleProperty("mlnixFrontEnd").orNull
val mlnixTs = providers.gradleProperty("mlnixTs").isPresent
if (mlnixFrontEnd != null || mlnixTs) {
    val mlirNixDir = providers.gradleProperty("mlirNix.dir").orNull ?: "${rootDir}/../mlir-nix"
    val root = projectDir
    val kirCompiler = configurations.create("kirCompiler")
    dependencies {
        kirCompiler("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.5.0")
        kirCompiler("org.jetbrains.kotlin:kotlin-script-runtime:2.5.0")
    }
    val kirCp = files(kirCompiler)
    val jvmCompileClasspath = files(configurations.getByName("jvmCompileClasspath"))
    val stdlib = jvmCompileClasspath.filter { it.name.startsWith("kotlin-stdlib-") }
    val kotlinc = "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler"
    val toolchainJava = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) }
    val backendDir = layout.buildDirectory.dir("mlnix/backend")
    // the kir to JVM class backend, one for every front end
    val kirBackend = tasks.register<JavaExec>("kirBackend") {
        group = "mlnix"; description = "Compile the kir JVM class backend."
        val src = files("src/kirPlugin/kotlin/borg/trikeshed/mlir/KirToClass.kt", "src/kirPlugin/kotlin/borg/trikeshed/mlir/KirClasses.kt")
        inputs.files(src); outputs.dir(backendDir)
        javaLauncher.set(toolchainJava); mainClass.set(kotlinc); classpath(kirCp)
        argumentProviders.add(CommandLineArgumentProvider { listOf("-no-stdlib", "-no-reflect", "-jvm-target", "25",
            "-classpath", stdlib.asPath, "-d", backendDir.get().asFile.path) + src.files.map { it.path } })
    }

mlnixFrontEnd?.let { pkg ->
    val pkgPath = pkg.replace('.', '/')
    val mlnixDir = layout.buildDirectory.dir("mlnix/$pkg")
    val jvmMainClasses = kotlin.jvm().compilations.getByName("main").output.classesDirs
    val mainDirs = jvmMainClasses.files
    val pluginDir = mlnixDir.map { it.dir("plugin") }
    val sansDir = mlnixDir.map { it.dir("main-sans") }
    val sansFiles = files(sansDir)

    // the importer, a K2 compiler plugin, and its service registrations
    val kirPlugin = tasks.register<JavaExec>("kirPlugin") {
        group = "mlnix"; description = "Compile the Kotlin IR to kir importer plugin."
        val src = file("src/kirPlugin/kotlin/borg/trikeshed/mlir/IrToKir.kt")
        inputs.file(src); outputs.dir(pluginDir)
        javaLauncher.set(toolchainJava); mainClass.set(kotlinc); classpath(kirCp)
        argumentProviders.add(CommandLineArgumentProvider { listOf("-no-stdlib", "-no-reflect", "-jvm-target", "25",
            "-classpath", (kirCp + stdlib).asPath, "-d", pluginDir.get().asFile.path, src.path) })
    }
    val kirPluginResources = tasks.register<Copy>("kirPluginResources") {
        group = "mlnix"; description = "The importer plugin's service registrations."
        mustRunAfter(kirPlugin)
        from("src/kirPlugin/resources"); into(mlnixDir.map { it.dir("plugin-resources") })
    }
    // the rest of the JVM main classes, without K2's build of the package
    val sansPkg = tasks.register<Sync>("kirJvmMainSansPackage") {
        group = "mlnix"; description = "JVM main classes without K2's $pkg."
        dependsOn("compileKotlinJvm")
        from(jvmMainClasses) { exclude("$pkgPath/**") }
        into(sansDir)
    }
    // the package's sources through K2's front end into the importer; K2's backend lowers none of it
    val kirImport = tasks.register<JavaExec>("kirImport") {
        group = "mlnix"; description = "Import $pkg's Kotlin IR to kir."
        dependsOn(kirPlugin, kirPluginResources, sansPkg)
        val frags = listOf("commonMain", "nonPosixMain", "jvmMain")
        val srcs = frags.associateWith { f -> fileTree("src/$f/kotlin/$pkgPath") { include("**/*.kt") } }
        val out = mlnixDir.map { it.file("kir.mlir") }; val k2Dir = mlnixDir.map { it.dir("k2") }
        srcs.values.forEach { inputs.files(it) }; outputs.file(out)
        javaLauncher.set(toolchainJava); mainClass.set(kotlinc); classpath(kirCp)
        jvmArgs("-Xmx6g", "-Xss16m", "--enable-native-access=ALL-UNNAMED")
        argumentProviders.add(CommandLineArgumentProvider {
            val rel = { f: File -> f.relativeTo(root).path }
            // the rest of TrikeShed as K2 built it, but not this package: its declarations come from its sources alone
            listOf("-no-stdlib", "-no-reflect", "-classpath", (sansFiles + jvmCompileClasspath).asPath,
                "-d", k2Dir.get().asFile.path,
                "-jvm-target", "25", "-language-version", "2.5", "-api-version", "2.5", "-module-name", "borg.trikeshed:$pkg",
                "-Xmulti-platform", "-Xfragments=${frags.joinToString(",")}",
                "-Xfragment-refines=nonPosixMain:commonMain,jvmMain:nonPosixMain",
                "-Xfragment-sources=" + frags.flatMap { f -> srcs.getValue(f).files.sorted().map { "$f:${rel(it)}" } }.joinToString(","),
                "-opt-in=kotlin.RequiresOptIn", "-opt-in=kotlin.ExperimentalUnsignedTypes", "-Xsuppress-version-warnings",
                "-Xexpect-actual-classes", "-Xallow-kotlin-package",
                "-Xplugin=${pluginDir.get().asFile.path},${mlnixDir.get().dir("plugin-resources").asFile.path}",
                "-P", "plugin:borg.trikeshed.kir:out=${out.get().asFile.path}") +
                frags.flatMap { f -> srcs.getValue(f).files.sorted().map(rel) }
        })
        doFirst { k2Dir.get().asFile.deleteRecursively() }
        doLast {
            val k2 = k2Dir.get().asFile.walk().count { it.name.endsWith(".class") }
            check(k2 == 0) { "K2 lowered $k2 classes of $pkg: its backend must lower none" }
        }
    }
    // Son as an ordered ladder: stage n is its mlnix-opt pipeline, and each stage is taken only through kirSonGate (the classes
    // it yields, byte for byte, are those of the unscheduled kir). Stage 0 is the identity schedule.
    // stage 1, lifecycle and async: a coroutine keeps across a suspension point only what it reads after it (kir-suspend-live)
    // stage 2, escape analysis: a var's cell is a JVM local unless it escapes its frame (kir-cell-escape); a Ref otherwise
    val sonLadder = arrayOf(arrayOf("--kir-defer"), arrayOf("--kir-defer", "--kir-suspend-live"),
        arrayOf("--kir-defer", "--kir-suspend-live", "--kir-cell-escape"),
        // stage 3, peepholes: a cell read right after its write takes the written value; identity conversions go (kir-peephole)
        arrayOf("--kir-defer", "--kir-suspend-live", "--kir-cell-escape", "--kir-peephole"),
        // stage 4, SSA register coloring: the same schedule; the backend gives values never live at once one JVM local
        arrayOf("--kir-defer", "--kir-suspend-live", "--kir-cell-escape", "--kir-peephole"),
        // stage 5, JIT counters: the same, each method counting its calls; jvmTest writes the profile (jit-counters.txt)
        arrayOf("--kir-defer", "--kir-suspend-live", "--kir-cell-escape", "--kir-peephole"))
    val sonStage = providers.gradleProperty("mlnixSonStage").orNull?.toInt() ?: 0
    check(sonStage in sonLadder.indices) { "mlnixSonStage $sonStage: the ladder has stages 0..${sonLadder.size - 1}" }
    val sonPasses = sonLadder[sonStage].toList()
    val sonColor = sonStage >= 4
    val sonCounters = sonStage >= 5
    fun schedule(name: String, passes: List<String>, outName: String) = tasks.register<Exec>(name) {
        group = "mlnix"; description = "$pkg's kir through mlnix-opt ${passes.joinToString(" ").ifEmpty { "(no pass)" }}."
        dependsOn(kirImport)
        val inp = mlnixDir.map { it.file("kir.mlir") }; val out = mlnixDir.map { it.file(outName) }
        inputs.file(inp); inputs.property("passes", passes); outputs.file(out)
        executable("$mlirNixDir/build/bin/mlnix-opt")
        argumentProviders.add(CommandLineArgumentProvider { listOf(inp.get().asFile.path) + passes })
        doFirst { standardOutput = out.get().asFile.outputStream() }
    }
    val kirSon = schedule("kirSon", sonPasses, "son.mlir")
    val kirCanon = schedule("kirCanon", emptyList(), "canon.mlir")
    // the JVM backend: Son's schedule to class files. It reads the class path for what lies outside the package; the rest of
    // TrikeShed links to this package, so it runs again against its own previous pass (never K2's build of the package)
    // until two passes write the same classes.
    fun pass(n: Int) = tasks.register<JavaExec>(if (n == 2) "kirJvm" else "kirJvmPass$n") {
        group = "mlnix"; description = "Write $pkg's classes from its Son schedule (pass $n)."
        dependsOn(kirSon, kirBackend, sansPkg)
        if (n > 1) dependsOn(if (n == 2) "kirJvmPass1" else "kirJvm")
        val inp = mlnixDir.map { it.file("son.mlir") }; val out = mlnixDir.map { it.dir("classes-$n") }
        val prev = mlnixDir.map { it.dir("classes-${n - 1}") }
        inputs.file(inp); outputs.dir(out)
        javaLauncher.set(toolchainJava); mainClass.set("borg.trikeshed.mlir.KirClassesKt")
        classpath(files(backendDir), if (n > 1) files(prev) else files(), files(sansDir), jvmCompileClasspath)
        if (sonColor) jvmArgs("-Dkir.color=true")
        if (sonCounters) jvmArgs("-Dkir.counters=$pkgPath/KirCounters")
        argumentProviders.add(CommandLineArgumentProvider { listOf(inp.get().asFile.path, out.get().asFile.path) })
        doFirst { out.get().asFile.deleteRecursively() }
    }
    pass(1); val kirJvm = pass(2); val pass3 = pass(3)
    // the LLVM edge of the Kotlin module, opt in (-PmlnixFrontEnd.clang=<clang>): the functions kir-to-std writes in the shared
    // dialects (the rest stays kir and is dropped here), lowered by the mlir-opt beside clang, built as a shared library, and
    // the top-level ones called through the JVM's FFM against K2's methods of the same names (src/mlnixStdTest)
    providers.gradleProperty("mlnixFrontEnd.clang").orNull?.let { clang ->
        val stdDir = mlnixDir.map { it.dir("std") }
        val kirStd = tasks.register<Exec>("kirStd") {
            group = "mlnix"; description = "$pkg's functions in the shared dialects (kir-to-std)."
            // the import itself: Son's schedule takes the lambdas out of the functions, as the JVM's classes want them
            dependsOn(kirImport)
            val inp = mlnixDir.map { it.file("kir.mlir") }; val out = stdDir.map { it.file("std.mlir") }
            inputs.file(inp); outputs.file(out)
            inputs.file("$mlirNixDir/build/bin/mlnix-opt") // the pass itself
            executable("$mlirNixDir/build/bin/mlnix-opt")
            argumentProviders.add(CommandLineArgumentProvider { listOf(inp.get().asFile.path, "--kir-to-std=drop-kept=true", "-o", out.get().asFile.path) })
            doFirst { stdDir.get().asFile.mkdirs(); errorOutput = OutputStream.nullOutputStream() } // a remark per function kept as kir
        }
        val mlirBin = File(clang).parentFile
        val kirStdLib = tasks.register<Exec>("kirStdLib") {
            group = "mlnix"; description = "mlir-opt, mlir-translate and clang: what kir-to-std writes of $pkg as a shared library."
            dependsOn(kirStd)
            val inp = stdDir.map { it.file("std.mlir") }; val out = stdDir.map { it.file("libkirstd.dylib") }
            val thrown = file("src/mlnixStdTest/thrown.mlir") // what the harness asks of the exceptions, in the module's last place
            inputs.file(inp); inputs.file(thrown); outputs.file(out)
            executable("sh")
            argumentProviders.add(CommandLineArgumentProvider { listOf("-c", "{ sed '/^}$/,\$d' \"$2\"; cat \"$5\"; echo '}'; } | " +
                "\"$1/mlir-opt\" --convert-scf-to-cf --convert-to-llvm --reconcile-unrealized-casts | \"$1/mlir-translate\" --mlir-to-llvmir -o \"$3.ll\" && " +
                "\"$4\" -O2 -shared -Wno-override-module \"$3.ll\" -o \"$3\"", "lib", mlirBin.path, inp.get().asFile.path, out.get().asFile.path, clang, thrown.path) })
        }
        val stdDiffCp = files(jvmMainClasses) + jvmCompileClasspath
        tasks.register<Exec>("kirStdDiff") {
            group = "mlnix"; description = "$pkg's native functions against K2's methods, call for call."
            dependsOn(kirStdLib, "jvmMainClasses")
            val src = file("src/mlnixStdTest/StdDiff.java"); val std = stdDir.map { it.file("std.mlir") }; val lib = stdDir.map { it.file("libkirstd.dylib") }
            inputs.file(src); inputs.file(std); inputs.file(lib)
            executable(toolchainJava.get().executablePath.asFile.path)
            argumentProviders.add(CommandLineArgumentProvider { listOf("--enable-native-access=ALL-UNNAMED", "-cp", stdDiffCp.asPath, src.path,
                std.get().asFile.path, lib.get().asFile.path) })
        }
    }
    val kirJvmFixedPoint = tasks.register("kirJvmFixedPoint") {
        group = "mlnix"; description = "Check that $pkg's classes are a fixed point of the backend's passes."
        dependsOn(pass3)
        val a = mlnixDir.map { it.dir("classes-2") }; val b = mlnixDir.map { it.dir("classes-3") }
        inputs.dir(a); inputs.dir(b)
        doLast {
            fun tree(d: File) = d.walk().filter { it.isFile }.associate { it.relativeTo(d).path to it.readBytes() }
            val x = tree(a.get().asFile); val y = tree(b.get().asFile)
            val differ = (x.keys + y.keys).filter { k -> !(x[k] contentEquals y[k]) }
            check(differ.isEmpty()) { "passes 2 and 3 differ in ${differ.size} files: ${differ.take(5)}" }
            println("$pkg: ${x.keys.count { it.endsWith(".class") }} classes, a fixed point of the backend")
        }
    }
    // the gate: the unscheduled kir through the same backend (against the scheduled build's own classes, never K2's)
    val kirJvmCanon = tasks.register<JavaExec>("kirJvmCanon") {
        group = "mlnix"; description = "Write $pkg's classes from its unscheduled kir."
        dependsOn(kirCanon, kirBackend, sansPkg, kirJvm)
        val inp = mlnixDir.map { it.file("canon.mlir") }; val out = mlnixDir.map { it.dir("classes-canon") }
        inputs.file(inp); outputs.dir(out)
        javaLauncher.set(toolchainJava); mainClass.set("borg.trikeshed.mlir.KirClassesKt")
        classpath(files(backendDir), files(mlnixDir.map { it.dir("classes-1") }), files(sansDir), jvmCompileClasspath)
        argumentProviders.add(CommandLineArgumentProvider { listOf(inp.get().asFile.path, out.get().asFile.path) })
        doFirst { out.get().asFile.deleteRecursively() }
    }
    val kirSonGate = tasks.register("kirSonGate") {
        group = "mlnix"; description = "Son stage $sonStage's classes against the unscheduled kir's, byte for byte."
        dependsOn(kirJvmCanon, kirJvm)
        val a = mlnixDir.map { it.dir("classes-canon") }; val b = mlnixDir.map { it.dir("classes-2") }
        inputs.dir(a); inputs.dir(b)
        doLast {
            fun tree(d: File) = d.walk().filter { it.isFile }.associate { it.relativeTo(d).path to it.readBytes() }
            val x = tree(a.get().asFile); val y = tree(b.get().asFile)
            // a coroutine's frame class (its superclass a SuspendLambda) is what stage 1 reshapes: its fields, A/B; every other class byte for byte
            fun frame(bytes: ByteArray?) = bytes != null && String(bytes, Charsets.ISO_8859_1).contains("kotlin/coroutines/jvm/internal/") && String(bytes, Charsets.ISO_8859_1).contains("SuspendLambda")
            fun fields(bytes: ByteArray) = ClassFile.of().parse(bytes).fields().size
            val differ = (x.keys + y.keys).filter { k -> !(x[k] contentEquals y[k]) }
            val frames = differ.filter { sonStage > 0 && frame(x[it]) && frame(y[it]) }
            // stage 2 (escape analysis) rewrites bodies: its classes are measured by their Ref allocations, never more than before;
            // their behaviour is jvmTest's (and the differential's), run on them after this gate
            fun refs(bytes: ByteArray) = ClassFile.of().parse(bytes).methods().sumOf { m -> m.code().map { c -> c.elementList()
                .count { it is java.lang.classfile.instruction.NewObjectInstruction && it.className().asInternalName().startsWith("kotlin/jvm/internal/Ref$") } }.orElse(0) }
            if (sonStage >= 2) {
                val ra = x.values.sumOf(::refs); val rb = y.values.sumOf(::refs)
                println("Son stage $sonStage A/B: $ra Ref cells allocated unscheduled, $rb scheduled, in ${differ.size} changed classes")
                check(rb <= ra) { "Son stage $sonStage allocates more Ref cells: $rb > $ra" }
                fun code(bytes: ByteArray): Int = ClassFile.of().parse(bytes).methods().sumOf { m -> m.code().map { (it as java.lang.classfile.attribute.CodeAttribute).codeLength() }.orElse(0) }
                val ca = x.values.sumOf(::code); val cb = y.values.sumOf(::code)
                println("Son stage $sonStage A/B: $ca bytes of bytecode unscheduled, $cb scheduled")
                if (sonStage in 3..4) check(cb <= ca) { "Son stage $sonStage grows the bytecode: $cb > $ca" }
                fun locals(bytes: ByteArray): Int = ClassFile.of().parse(bytes).methods().sumOf { m -> m.code().map { (it as java.lang.classfile.attribute.CodeAttribute).maxLocals() }.orElse(0) }
                val la = x.values.sumOf(::locals); val lb = y.values.sumOf(::locals)
                println("Son stage $sonStage A/B: $la JVM local slots unscheduled, $lb scheduled")
                if (sonStage >= 4) check(lb < la) { "Son stage $sonStage colors no locals away: $lb >= $la" }
                println("Son stage $sonStage (${sonPasses.joinToString(" ")}): ${y.keys.count { it.endsWith(".class") }} classes")
                return@doLast
            }
            check((differ - frames.toSet()).isEmpty()) { "Son stage $sonStage changes ${(differ - frames.toSet()).size} files of $pkg: ${(differ - frames.toSet()).take(5)}" }
            for (f in frames) println("Son stage $sonStage A/B $f: ${fields(x.getValue(f))} fields unscheduled, ${fields(y.getValue(f))} scheduled")
            println("Son stage $sonStage (${sonPasses.joinToString(" ")}): ${y.keys.count { it.endsWith(".class") }} classes, ${y.size - frames.size - (y.keys - x.keys).size} identical to the unscheduled kir's, ${frames.size} coroutine frames reshaped")
        }
    }
    tasks.named<Test>("jvmTest") {
        dependsOn(kirJvmFixedPoint, kirSonGate, sansPkg)
        // stage 5: the run's profile, every method kir wrote that the suite called, by its count
        if (sonCounters) {
            val profile = mlnixDir.map { it.file("jit-counters.txt") }
            outputs.file(profile)
            doFirst { profile.get().asFile.delete(); systemProperty("kir.counters.out", profile.get().asFile.path) }
            doLast {
                val lines = profile.get().asFile.takeIf { it.exists() }?.readLines().orEmpty()
                check(lines.isNotEmpty()) { "Son stage $sonStage: jvmTest wrote no JIT counters to ${profile.get().asFile}" }
                val total = lines.sumOf { it.substringBefore(' ').toLong() }
                println("Son stage $sonStage JIT counters: ${lines.size} methods called, $total calls; hottest:")
                lines.sortedByDescending { it.substringBefore(' ').toLong() }.take(5).forEach { println("  $it") }
            }
        }
        classpath = files(mlnixDir.map { it.dir("classes-2") }, sansDir) + classpath.filter { it !in mainDirs }
        // the package's classes come from kir alone: no other class path directory holds any
        doFirst {
            val k2 = (classpath.files - testClassesDirs.files).filter { it.isDirectory && File(it, pkgPath).walk().any { f -> f.name.endsWith(".class") } && !it.endsWith("classes-2") }
            check(k2.isEmpty()) { "$pkg classes on jvmTest's class path besides kir's: $k2" }
            println("jvmTest: $pkg from ${classpath.files.first { it.endsWith("classes-2") }}")
        }
    }
}

if (mlnixTs) {
    val tsDir = layout.buildDirectory.dir("mlnix/ts")
    val toolDir = tsDir.get().dir("tool").asFile
    val node = providers.gradleProperty("mlnixTs.node").orNull ?: "node"
    val facade = "borg/trikeshed/ts/KernelsTs"
    val source = file("src/tsMain/ts/borg/trikeshed/ts/kernels.ts")
    val tsKir = tasks.register<Sync>("tsKirTool") {
        group = "mlnix"; description = "The TypeScript to kir importer."
        from("src/tsKir"); into(toolDir); preserve { include("node_modules/**", "package-lock.json") }
    }
    // tsgo, as the typescript@7 package the importer's package.json pins
    val tsKirInstall = tasks.register<Exec>("tsKirInstall") {
        group = "mlnix"; description = "Install tsgo beside the importer."
        dependsOn(tsKir)
        inputs.file("src/tsKir/package.json"); outputs.dir(File(toolDir, "node_modules"))
        workingDir = toolDir
        commandLine(File(node).parentFile?.let { File(it, "npm").path } ?: "npm", "install", "--no-audit", "--no-fund")
    }
    val tsImport = tasks.register<Exec>("tsImport") {
        group = "mlnix"; description = "Import src/tsMain to kir through tsgo."
        dependsOn(tsKirInstall)
        val out = tsDir.map { it.file("kir.mlir") }
        inputs.dir("src/tsMain"); inputs.file("src/tsKir/tsToKir.mjs"); outputs.file(out)
        workingDir = toolDir
        argumentProviders.add(CommandLineArgumentProvider { listOf(File(toolDir, "tsToKir.mjs").path, File(root, "src/tsMain/tsconfig.json").path, facade, out.get().asFile.path) })
        executable(node)
    }
    val tsSon = tasks.register<Exec>("tsSon") {
        group = "mlnix"; description = "Schedule the TypeScript module's kir through Son (mlnix-opt --kir-defer)."
        dependsOn(tsImport)
        val inp = tsDir.map { it.file("kir.mlir") }; val out = tsDir.map { it.file("son.mlir") }
        inputs.file(inp); outputs.file(out)
        executable("$mlirNixDir/build/bin/mlnix-opt")
        argumentProviders.add(CommandLineArgumentProvider { listOf(inp.get().asFile.path, "--kir-defer") })
        doFirst { standardOutput = out.get().asFile.outputStream() }
    }
    val tsClasses = tsDir.map { it.dir("classes") }
    val tsJvm = tasks.register<JavaExec>("tsJvm") {
        group = "mlnix"; description = "Write the TypeScript module's classes from its Son schedule."
        dependsOn(tsSon, kirBackend)
        val inp = tsDir.map { it.file("son.mlir") }
        inputs.file(inp); outputs.dir(tsClasses)
        javaLauncher.set(toolchainJava); mainClass.set("borg.trikeshed.mlir.KirClassesKt")
        classpath(files(backendDir), stdlib)
        argumentProviders.add(CommandLineArgumentProvider { listOf(inp.get().asFile.path, tsClasses.get().asFile.path) })
        doFirst { tsClasses.get().asFile.deleteRecursively() }
    }
    // the LLVM edge target, opt in beside it (-PmlnixTs.clang=<clang>): Son's schedule in MLIR's shared dialects (mlnix-opt
    // --kir-to-std: func, cf, arith, memref), lowered by the mlir-opt beside clang to the llvm dialect, written as LLVM IR, built by clang,
    // run on the cases src/mlnixTsTest/llvm/llvm-cases.mjs writes and compared with Node's results bit for bit
    providers.gradleProperty("mlnixTs.clang").orNull?.let { clang ->
        val llDir = tsDir.map { it.dir("llvm") }
        val tsLlvm = tasks.register<Exec>("tsLlvm") {
            group = "mlnix"; description = "The TypeScript module's Son schedule in func, cf, arith and memref (kir-to-std)."
            dependsOn(tsSon)
            val inp = tsDir.map { it.file("son.mlir") }; val out = llDir.map { it.file("kernels.mlir") }
            inputs.file(inp); outputs.file(out)
            inputs.file("$mlirNixDir/build/bin/mlnix-opt") // the pass itself
            executable("$mlirNixDir/build/bin/mlnix-opt")
            argumentProviders.add(CommandLineArgumentProvider { listOf(inp.get().asFile.path, "--kir-to-std", "-o", out.get().asFile.path) })
            doFirst { llDir.get().asFile.mkdirs() }
        }
        val mlirBin = File(clang).parentFile
        val tsLlvmLower = tasks.register<Exec>("tsLlvmLower") {
            group = "mlnix"; description = "mlir-opt and mlir-translate: the shared dialects to LLVM IR."
            dependsOn(tsLlvm)
            val inp = llDir.map { it.file("kernels.mlir") }; val out = llDir.map { it.file("kernels.ll") }
            inputs.file(inp); outputs.file(out)
            executable("sh")
            argumentProviders.add(CommandLineArgumentProvider { listOf("-c", "\"$1/mlir-opt\" \"$2\" --convert-scf-to-cf --convert-to-llvm " +
                "--reconcile-unrealized-casts | \"$1/mlir-translate\" --mlir-to-llvmir -o \"$3\"",
                "lower", mlirBin.path, inp.get().asFile.path, out.get().asFile.path) })
        }
        val tsLlvmRun = tasks.register<Exec>("tsLlvmRun") {
            group = "mlnix"; description = "clang: the LLVM IR and its case runner."
            dependsOn(tsLlvmLower)
            val ll = llDir.map { it.file("kernels.ll") }; val run = file("src/mlnixTsTest/llvm/llvm-run.c"); val exe = llDir.map { it.file("llvm-run") }
            inputs.file(ll); inputs.file(run); outputs.file(exe)
            executable(clang)
            argumentProviders.add(CommandLineArgumentProvider { listOf("-O2", "-Wno-override-module", run.path, ll.get().asFile.path, "-o", exe.get().asFile.path) })
        }
        tasks.register("tsLlvmDiff") {
            group = "mlnix"; description = "The LLVM edge build of the TypeScript module against Node, bit for bit."
            dependsOn(tsLlvmRun)
            val cases = file("src/mlnixTsTest/llvm/llvm-cases.mjs"); val exe = llDir.map { it.file("llvm-run") }
            inputs.file(cases); inputs.file(source); inputs.file(exe)
            doLast {
                // each process reads and writes files, so no pipe fills while another waits on it
                val dir = llDir.get().asFile
                fun run(cmd: List<String>, out: String, stdin: File? = null): List<String> {
                    val o = File(dir, out); val pb = ProcessBuilder(cmd).redirectOutput(o).redirectError(File(dir, "$out.err"))
                    stdin?.let { pb.redirectInput(it) }
                    check(pb.start().waitFor() == 0) { "${cmd.first()} failed: ${File(dir, "$out.err").readText()}" }
                    return o.readLines()
                }
                run(listOf(node, cases.path), "cases.txt")
                val want = run(listOf(node, "--experimental-strip-types", "--no-warnings", cases.path, source.path), "node.txt")
                val got = run(listOf(exe.get().asFile.path), "llvm.txt", File(dir, "cases.txt"))
                check(want.size == got.size && want.isNotEmpty()) { "cases: Node ${want.size}, LLVM ${got.size}" }
                val wrong = want.indices.filter { want[it] != got[it] }
                wrong.take(3).forEach { println("DIFF Node: ${want[it]} | LLVM: ${got[it]}") }
                check(wrong.isEmpty()) { "the LLVM edge differs from Node on ${wrong.size} of ${want.size} cases" }
                println("LLVM edge vs Node: ${want.size} same, 0 wrong")
            }
        }
    }
    // the Graal edge target, opt in beside it (-PmlnixTs.graal=<native-image>): the kir-built classes compiled ahead of time by
    // GraalVM native-image with a case runner (src/mlnixTsTest/graal), run on llvm-cases.mjs's cases against Node, bit for bit
    providers.gradleProperty("mlnixTs.graal").orNull?.let { nativeImage ->
        val gDir = tsDir.map { it.dir("graal") }
        val runner = file("src/mlnixTsTest/graal/GraalRun.java")
        val tsGraalImage = tasks.register<Exec>("tsGraalImage") {
            group = "mlnix"; description = "native-image: the TypeScript module's kir-built classes and their case runner."
            dependsOn(tsJvm)
            val exe = gDir.map { it.file("graal-run") }
            inputs.dir(tsClasses); inputs.file(runner); outputs.file(exe)
            executable(nativeImage)
            doFirst {
                val d = gDir.get().asFile; d.mkdirs()
                val javac = File(File(nativeImage).parentFile, "javac").path
                check(ProcessBuilder(javac, "-cp", tsClasses.get().asFile.path, "-d", d.path, runner.path).inheritIO().start().waitFor() == 0) { "javac GraalRun failed" }
            }
            // the C compiler native-image runs needs the macOS SDK named (xcrun), as clang finds it by itself
            val sdk = providers.exec { commandLine("xcrun", "--show-sdk-path"); isIgnoreExitValue = true }.standardOutput.asText.map { it.trim() }
            val imageCp = files(gDir, tsClasses) + stdlib
            argumentProviders.add(CommandLineArgumentProvider { listOf("-cp", imageCp.asPath, "-O2", "--no-fallback") +
                (sdk.orNull?.takeIf { it.isNotEmpty() }?.let { listOf("--native-compiler-options=-isysroot$it") } ?: emptyList()) +
                listOf("-o", exe.get().asFile.path, "GraalRun") })
        }
        tasks.register("tsGraalDiff") {
            group = "mlnix"; description = "The Graal edge build of the TypeScript module against Node, bit for bit."
            dependsOn(tsGraalImage)
            val cases = file("src/mlnixTsTest/llvm/llvm-cases.mjs"); val exe = gDir.map { it.file("graal-run") }
            inputs.file(cases); inputs.file(source); inputs.file(exe)
            doLast {
                val dir = gDir.get().asFile
                fun run(cmd: List<String>, out: String, stdin: File? = null): List<String> {
                    val o = File(dir, out); val pb = ProcessBuilder(cmd).redirectOutput(o).redirectError(File(dir, "$out.err"))
                    stdin?.let { pb.redirectInput(it) }
                    check(pb.start().waitFor() == 0) { "${cmd.first()} failed: ${File(dir, "$out.err").readText()}" }
                    return o.readLines()
                }
                run(listOf(node, cases.path), "cases.txt")
                val want = run(listOf(node, "--experimental-strip-types", "--no-warnings", cases.path, source.path), "node.txt")
                val got = run(listOf(exe.get().asFile.path), "graal.txt", File(dir, "cases.txt"))
                check(want.size == got.size && want.isNotEmpty()) { "cases: Node ${want.size}, Graal ${got.size}" }
                val wrong = want.indices.filter { want[it] != got[it] }
                wrong.take(3).forEach { println("DIFF Node: ${want[it]} | Graal: ${got[it]}") }
                check(wrong.isEmpty()) { "the Graal edge differs from Node on ${wrong.size} of ${want.size} cases" }
                println("Graal edge vs Node: ${want.size} same, 0 wrong")
            }
        }
    }
    kotlin.sourceSets.getByName("jvmTest").kotlin.srcDir("src/mlnixTsTest/kotlin")
    dependencies { "jvmTestImplementation"(files(tsClasses).builtBy(tsJvm)) }
    tasks.named<Test>("jvmTest") {
        systemProperty("trikeshed.ts.node", node)
        systemProperty("trikeshed.ts.source", source.path)
        inputs.file(source)
    }
}
}

// The aria2/IPFS RPC client CLI on the JVM: ./gradlew aria2 --args="ipfs id" (or --args="rpc getVersion", --args="URI...").
tasks.register<JavaExec>("aria2") {
    group = "application"
    description = "aria2c command line over aria2 RPC, aria2 rpc calls, and the ipfs command line over Kubo's /api/v0."
    dependsOn("jvmMainClasses")
    mainClass.set("borg.trikeshed.cli.htx.HtxAria2CliJvmKt")
    classpath(kotlin.jvm().compilations.getByName("main").output.classesDirs, layout.buildDirectory.dir("processedResources/jvm/main"), configurations.getByName("jvmRuntimeClasspath"))
    standardInput = System.`in`
}

tasks.register<JavaExec>("btrfs") {
    group = "application"
    description = "Userspace Btrfs: create, file operations, add, balance, compression, native export, and macFUSE mount."
    dependsOn("jvmMainClasses")
    mainClass.set("borg.trikeshed.btrfs.BtrfsCli")
    classpath(kotlin.jvm().compilations.getByName("main").output.classesDirs, layout.buildDirectory.dir("processedResources/jvm/main"), configurations.getByName("jvmRuntimeClasspath"))
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    standardInput = System.`in`
}

tasks.register<Test>("btrfsStorageCheck") {
    group = "verification"
    description = "Run the userspace Btrfs reader against an image mkfs.btrfs made, the durable todo queue, the ISAM round trip and metadata codec, the Graal VFS channels and the JVM channel backend; it needs no live volume."
    val jvmTests = tasks.named<Test>("jvmTest")
    dependsOn("jvmTestClasses")
    testClassesDirs = jvmTests.get().testClassesDirs
    classpath = jvmTests.get().classpath
    filter {
        includeTestsMatching("borg.trikeshed.btrfs.*")
        includeTestsMatching("borg.trikeshed.graal.subvm.TrikeShedGraalVfs*Test")
        includeTestsMatching("borg.trikeshed.isam.*")
        includeTestsMatching("borg.trikeshed.userspace.JvmUserspaceChannelBackendTest")
    }
    timeout.set(Duration.ofSeconds(120))
    outputs.upToDateWhen { false }
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.addAll(
        listOf(
            "--add-exports", "java.base/jdk.internal.classfile=ALL-UNNAMED",
            "--add-exports", "java.base/jdk.internal.classfile.constantpool=ALL-UNNAMED",
            "--add-exports", "java.base/jdk.internal.classfile.instruction=ALL-UNNAMED",
            "--add-exports", "java.base/jdk.internal.classfile.components=ALL-UNNAMED"
        )
    )
    options.compilerArgs.addAll(
        listOf(
            "--add-exports", "java.base/jdk.internal.classfile=ALL-UNNAMED",
            "--add-exports", "java.base/jdk.internal.classfile.constantpool=ALL-UNNAMED",
            "--add-exports", "java.base/jdk.internal.classfile.instruction=ALL-UNNAMED",
            "--add-exports", "java.base/jdk.internal.classfile.components=ALL-UNNAMED"
        )
    )
}

// Include the configured browser tests for both Kotlin browser targets.
tasks.named("jsTest") {
    dependsOn("jsBrowserTest")
}
tasks.named("wasmJsTest") {
    dependsOn("wasmJsBrowserTest")
}

// Forge widget gallery — print the catalog + blackboard to stdout for JVM sanity checks
tasks.register<JavaExec>("printForgeGallery") {
    group = "forge"
    description = "Print the Forge widget gallery catalog and blackboard view to stdout."
    dependsOn("compileKotlinJvm")
    mainClass.set("borg.trikeshed.forge.gallery.ForgeGalleryPrinterKt")
    classpath(tasks.named("jvmJar"), configurations.getByName("jvmRuntimeClasspath"))
}

// The route gate and export writer: RouteManifest, the wires' matched paths and the openapi/ specs must agree
// (borg.trikeshed.export.ExportGate), and the documents the daemon serves are written from the same pass.
val exportDocuments = layout.buildDirectory.dir("generated/exports")
val exportGate = tasks.register<JavaExec>("exportGate") {
    group = "verification"
    description = "Fail when RouteManifest, the wires and the openapi/ specs disagree; write build/generated/exports."
    dependsOn("jvmJar")
    mainClass.set("borg.trikeshed.export.ExportGateKt")
    classpath(tasks.named("jvmJar"), configurations.getByName("jvmRuntimeClasspath"))
    inputs.dir("src/jvmMain/kotlin")
    inputs.dir("src/commonMain/kotlin")
    inputs.dir("src/commonMain/resources/openapi")
    outputs.dir(exportDocuments)
    args("--root", projectDir.absolutePath, "--output", exportDocuments.get().asFile.absolutePath, "--version", project.version.toString(), "--check")
}
tasks.named("check") { dependsOn(exportGate) }

// Frozen SUMO: full taxonomy + WordNet noun lexicon as one binary resource, built once.
val sumoFrozenDir = layout.buildDirectory.dir("generated/sumo-frozen")
val freezeSumo = tasks.register<JavaExec>("freezeSumo") {
    group = "data"
    description = "Parse the full SUMO corpus and WordNet noun mapping once into sumo/frozen.bin."
    dependsOn("jvmJar", "sumoFullCorpusJar")
    mainClass.set("borg.trikeshed.ontology.SumoFrozen")
    classpath(tasks.named("jvmJar"), tasks.named("sumoFullCorpusJar"), configurations.getByName("jvmRuntimeClasspath"))
    val out = sumoFrozenDir.map { it.file("sumo/frozen.bin") }
    inputs.file("utils/sumo/sumo-full-corpus.pins")
    inputs.file("utils/sumo/sumo-corpus.pins")
    // The image's format is the code's: re-freeze when the writer or the lexicon parse changes.
    inputs.file("src/jvmMain/kotlin/borg/trikeshed/ontology/SumoFrozen.kt")
    inputs.file("src/jvmMain/kotlin/borg/trikeshed/ontology/SumoCorpus.kt")
    outputs.file(out)
    argumentProviders.add(CommandLineArgumentProvider { listOf(out.get().asFile.absolutePath) })
}

// ── Staged lib/ + naked classes for debug-friendly launchers ────────────────
// `build/staging/lib/` is populated by the runtime classpath jars so the
// `bin/*` launchers can build a classpath from a wildcard (`lib/*`) instead of
// fat-jar blobs or glob-walks of `~/.gradle/caches/modules-2`. TrikeShed's own
// classes stay un-jar'd at `build/classes/kotlin/jvm/main` so HotSwapAgent can
// watch `.class` files by mtime. The whole `build/` tree is gitignored.
val stagingLibDir = layout.buildDirectory.dir("staging/lib")

// The frozen SUMO image (full taxonomy + WordNet lexicon + axiom relation) as a jar: the daemon's
// classpath is jars only (AOT rejects directories), and without it SumoCorpus falls back to the
// pinned middle ontology, where e.g. Automobile is not a class.
val sumoFrozenJar = tasks.register<Jar>("sumoFrozenJar") {
    group = "data"
    description = "Package build/generated/sumo-frozen (sumo/frozen.bin) for the daemon classpath."
    dependsOn(freezeSumo)
    from(sumoFrozenDir)
    archiveClassifier.set("sumo-frozen")
}

// The frozen image on the jvmTest class path. SumoHyperarchyTest (11 tests), StoreClassesTest and TransferSceneTest skip without it
// ("the frozen SUMO image is not on the test classpath"), so an ordinary run never checked the hyperarchy. An ordinary test run
// downloads nothing (see sumoFullTest), so the image is built only when every pinned file of the full corpus is already in the cache.
val sumoFullCached = file("utils/sumo/sumo-full-corpus.pins").readLines()
    .map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
    .map { it.split(Regex("""\s+"""), limit = 2) }
    .all { (sha, path) -> File(gradle.gradleUserHomeDir, "trikeshed/sumo/$sha/${path.substringAfterLast('/')}").isFile }
tasks.named<Test>("jvmTest") {
    if (sumoFullCached) {
        dependsOn(freezeSumo)
        classpath += files(sumoFrozenDir)
    }
}

val stageDaemonLib = tasks.register<Sync>("stageDaemonLib") {
    group = "oroboros"
    description = "Copy the JVM runtime classpath jars into build/staging/lib/ for debug-friendly launchers."
    dependsOn("jvmJar")
    from(configurations.named("jvmRuntimeClasspath"))
    from(sumoFrozenJar)
    from(kotlinJsBundlesJar)
    into(stagingLibDir)
}

// The runtime classpath for scripts/mux and scripts/mcp-stdio, which run the JVM entry points without a Gradle round-trip per call.
// Build it once, offline: ./gradlew --offline muxClasspath -PkotlinJsApps=   → build/mux/classpath.txt
// The build simplification removed this as dead; those two launchers (and test_mux_launcher / test_mcp_launcher) are its callers.
tasks.register("muxClasspath") {
    group = "oroboros"
    description = "Write the JVM runtime classpath to build/mux/classpath.txt for scripts/mux and scripts/mcp-stdio."
    dependsOn("jvmJar")
    val outFile = layout.buildDirectory.file("mux/classpath.txt")
    val cp = files(tasks.named("jvmJar"), configurations.getByName("jvmRuntimeClasspath"))
    outputs.file(outFile)
    doLast {
        val f = outFile.get().asFile
        f.parentFile.mkdirs()
        f.writeText(cp.joinToString(":") { it.absolutePath })
    }
}

// `-Pjdwp=5005` attaches a JDWP listener (suspend=n); `-Pjdwp=5005,suspend` waits for the debugger
// before main runs. Replaces the --debug/--suspend flags the old bin/* wrappers parsed.
val jdwpSpec: String? = providers.gradleProperty("jdwp").orNull

fun org.gradle.api.tasks.JavaExec.useStagedJvmClasspath() {
    dependsOn("stageDaemonLib", "compileKotlinJvm", "jvmProcessResources")
    jdwpSpec?.let { spec ->
        val port = spec.substringBefore(',').trim()
        val suspend = if (spec.substringAfter(',', "").trim() == "suspend") "y" else "n"
        jvmArgs("-agentlib:jdwp=transport=dt_socket,server=y,suspend=$suspend,address=*:$port")
    }
    // Naked classes and processed resources (web/graal.html, futon.html, META-INF/services, openapi/*:
    // without them the server answers /graal and /futon with 404) plus the staged runtime jars.
    classpath = files("build/classes/kotlin/jvm/main", "build/processedResources/jvm/main") + fileTree(stagingLibDir) { include("*.jar") }
}

// The daemon on the classpath utils/oroboros uses: jvmJar plus the staged runtime jars (which carry the
// browser bundles and the frozen SUMO image), on a 24 GB heap. --args passes daemon arguments; -Pjdwp attaches a debugger.
fun org.gradle.api.tasks.JavaExec.useOroborosDaemon() {
    group = "oroboros"
    dependsOn(stageDaemonLib)
    mainClass.set("borg.trikeshed.daemon.OroborosDaemon")
    classpath(tasks.named("jvmJar"), fileTree(stagingLibDir) { include("*.jar") })
    jvmArgs("-Xmx24g", "--add-modules=jdk.internal.vm.ci", "--enable-native-access=ALL-UNNAMED")
    jdwpSpec?.let { spec ->
        val port = spec.substringBefore(',').trim()
        val suspend = if (spec.substringAfter(',', "").trim() == "suspend") "y" else "n"
        jvmArgs("-agentlib:jdwp=transport=dt_socket,server=y,suspend=$suspend,address=*:$port")
    }
    standardInput = System.`in`
    // The daemon ends by signal (Ctrl-C, SIGTERM), and a JVM that a signal ended exits with 128 + the signal: 130 and 143 are a stop, not a failed build.
    isIgnoreExitValue = true
    doLast {
        val status = (this as JavaExec).executionResult.get().exitValue
        logger.lifecycle("OroborosDaemon stopped, exit status $status")
        if (status != 0 && status != 130 && status != 143) throw GradleException("OroborosDaemon exited with status $status")
    }
}

tasks.register<JavaExec>("runOroborosDaemon") {
    description = "Launch OroborosDaemon (24 GB heap) on jvmJar + build/staging/lib, as utils/oroboros does."
    useOroborosDaemon()
}

// The same launch on the HotSpot AOT cache build/staging/oroboros.aot (JEP 483/514). With no cache, or one older
// than a classpath jar, the run trains, and the JVM writes the cache when the daemon exits (Ctrl-C or SIGTERM: a few
// seconds of assembly) or at once on `jcmd <pid> AOT.end_recording`, which leaves the daemon serving. The next run
// starts from the cache. The cache is tied to the jars it was trained on: a rebuilt jar, or a restage (stageDaemonLib
// stamps every staged jar anew whenever one input changes), makes it stale and the run trains again.
tasks.register<JavaExec>("runOroborosDaemonAot") {
    description = "runOroborosDaemon on the AOT cache build/staging/oroboros.aot; a missing or stale cache is trained by the run."
    useOroborosDaemon()
    val cache = layout.buildDirectory.file("staging/oroboros.aot")
    doFirst {
        val run = this as JavaExec
        val aot = cache.get().asFile
        if (aot.isFile && run.classpath.all { it.lastModified() < aot.lastModified() }) {
            run.logger.lifecycle("oroboros AOT: starting from $aot")
            run.jvmArgs("-XX:AOTCache=$aot")
        } else {
            aot.delete()
            run.logger.lifecycle("oroboros AOT: no fresh cache, training; stop the daemon, or jcmd <pid> AOT.end_recording, to write $aot")
            run.jvmArgs("-XX:AOTCacheOutput=$aot")
        }
    }
}

// Kanban HTTP server for the modelmux CLI.
tasks.register<JavaExec>("runKanbanHttpServerJvm") {
    group = "forge"
    description = "Launch KanbanHttpServerJvm from naked classes + staged lib/. -Pjdwp=5007[,suspend] attaches a debugger."
    mainClass.set("borg.trikeshed.forge.server.KanbanServerMain")
    useStagedJvmClasspath()
    standardInput = System.`in`
}

// Forge pages — publish the static PWA to docs/ (GitHub Pages root, branch master + /docs).
//
//   ./gradlew generateForgePages                        # stage jvm: JVM-baked index.html + sw/manifest/icons/css/js
//   ./gradlew generateForgePages -PforgePagesStages=jvm,js,wasm   # + Kotlin/JS and wasmJs bundles under docs/js, docs/wasm
//   Deploy = generate, commit docs/, push. Pages = branch master, folder /docs; no Actions workflows.
//

val forgePagesStages: Set<String> = providers.gradleProperty("forgePagesStages").orElse("jvm").get()
    .split(',').map(String::trim).filter(String::isNotEmpty).toSet()
require(forgePagesStages.all { it in setOf("jvm", "js", "wasm") }) { "forgePagesStages must be a subset of jvm,js,wasm; got $forgePagesStages" }
require("jvm" in forgePagesStages) { "forgePagesStages must include jvm (the baker)" }

val forgeBundleScripts: List<String> = buildList {
    if ("js" in forgePagesStages) add("./kotlin/forge/forge.js")
    if ("wasm" in forgePagesStages) add("./wasm/TrikeShed.js")
}

tasks.register<JavaExec>("bakeForgePages") {
    group = "documentation"
    description = "Render ForgeApp.renderHtml() with the real seed into docs/index.html (donor: /tmp/hi if present)."
    mainClass.set("borg.trikeshed.forge.ForgeBakePages")
    useStagedJvmClasspath()
    args(
        project.layout.projectDirectory.file("docs/index.html").asFile.path,
        providers.gradleProperty("forgeDonor").orElse("/tmp/hi").get(),
        // jnorthrup.json is the intact persisted plan; jim.json was clobbered by a non-kanban /tmp/hi on 2026-08-21.
        providers.gradleProperty("forgeUser").orElse("jnorthrup").get(),
        forgeBundleScripts.joinToString(","),
    )
}

tasks.register<Sync>("generateForgePages") {
    group = "documentation"
    description = "Publishes the Forge PWA to docs/ for the stages in forgePagesStages (currently: ${forgePagesStages.sorted()})."
    dependsOn("bakeForgePages")

    from(project.layout.projectDirectory.dir("src/commonMain/resources/web")) {
        exclude("index.html")
    }
    from(stageKotlinJs.map { it.destinationDir.resolve("web") })
    // Only the compiled bundle files: the distribution also carries every processed resource
    // (web/, confix/, openapi/, …) and, if a webpack SW plugin were present, its own sw.js.
    val bundleFiles = listOf("*.js", "*.mjs", "*.wasm", "*.LICENSE.txt")
    if ("js" in forgePagesStages) {
        require("forge" in kotlinJsApps) { "forgePagesStages=js requires forge in kotlinJsApps" }
    }
    if ("wasm" in forgePagesStages) {
        dependsOn("wasmJsBrowserDistribution")
        from(project.layout.buildDirectory.dir("dist/wasmJs/productionExecutable")) { into("wasm"); include(bundleFiles); exclude("sw.js", "workbox-*.js") }
    }
    into(project.layout.projectDirectory.dir("docs"))

    // docs/ is also the markdown doc root and holds the baked index.html: never sweep those.
    // `*.md` is TOP LEVEL ONLY — a Sync deletes whatever the spec does not produce, so every
    // hand-written subtree has to be named. docs/subvm/ was swept by this task on 2026-09-07
    // (capability-matrix.md and its capabilities json) because nothing here claimed it.
    // A Sync DELETES whatever its spec does not produce, so every hand-written thing in docs/ has to
    // be named here or publishing destroys it. This has already happened twice: docs/subvm/ on
    // 2026-09-07, and before this list was widened the task would also have swept docs/demo/ (96
    // files of guides), the rete/graph pages, the graph .mjs scripts, connections.json and the PNGs.
    // Rule for adding to docs/: if this task does not produce it, add it here in the same commit.
    preserve {
        include("index.html")           // the ForgeApp bake
        include("forge-app.html")       // …kept under its own name too, so index.html can be the shell
        include("surfaces.html")        // the operator-surface index the bake writes
        include(".nojekyll")
        include("*.md")                 // top level only; subtrees below are named explicitly
        include("*.png")                // the rendered graphs
        include("connections.json")
        include("graph-template.html")
        include("rete-*.html")
        include("demo/**")
        include("dispatch/**")
        include("subvm/**")
    }

    val stageStamp = forgePagesStages.sorted().joinToString("-")
    inputs.property("forgePagesStages", forgePagesStages.sorted())

    val noJekyllFile = layout.projectDirectory.file("docs/.nojekyll").asFile
    doLast {
        val noJekyll = noJekyllFile
        if (!noJekyll.exists()) noJekyll.writeText("\n")
        println("Forge PWA published to docs/ (stages: $stageStamp). Live: utils/oroboros  |  Pages: https://jnorthrup.github.io/TrikeShed/  |  Now: git add docs && git commit && git push")
    }
}

tasks.configureEach {
    if (name == "kmpPartiallyResolvedDependenciesChecker") {
        enabled = false
    }
}


tasks.register<Jar>("hotswapAgentJar") {
    group = "build"
    description = "Package HotSwapAgent as a javaagent"
    dependsOn("compileKotlinJvm")
    
    archiveFileName.set("hotswap-agent.jar")
    destinationDirectory.set(layout.buildDirectory.dir("libs"))
    
    from(layout.buildDirectory.dir("classes/kotlin/jvm/main")) {
        include("borg/trikeshed/daemon/HotSwapAgent*.class")
        include("borg/trikeshed/daemon/GuruMeditation*.class")
    }
    
    manifest {
        attributes(
            "Premain-Class" to "borg.trikeshed.daemon.HotSwapAgent",
            "Can-Retransform-Classes" to "true",
            "Can-Redefine-Classes" to "true"
        )
    }
}

val generateForgeAssets = tasks.register("generateForgeAssets") {
    group = "build"
    description = "Generates Kotlin strings for Forge web assets"

    val webDir = file("src/commonMain/resources/web")
    val htmlFile = File(webDir, "index.html")
    val cssFile = File(webDir, "styles.css")

    val outputDir = layout.buildDirectory.dir("generated/source/forgeAssets/kotlin/borg/trikeshed/forge/generated")

    // Common resources baked for every target (CommonResources layer 1). Keys are bundle paths under
    // src/commonMain/resources; missing files are skipped so the allowlist can name future assets.
    val bundleAllowlist = listOf(
        "confix/job-nexus.schema.json",
        "openapi/htx-general.openapi.yaml",
        "openapi/forge-host.openapi.yaml",
        "openapi/couch-oroboros.openapi.yaml",
        // Immutable WikiSkill trainer 1A. Keep every asset in the common bundle so
        // JVM, browser, Worker, and native evaluate the same bytes.
        "hermes/wiki-trainer/1A/manifest.json",
        "hermes/wiki-trainer/1A/raw/train-explicit-cause-pass.md",
        "hermes/wiki-trainer/1A/raw/train-cooccurrence-fail.md",
        "hermes/wiki-trainer/1A/raw/validation-if-then-pass.md",
        "hermes/wiki-trainer/1A/raw/validation-reversed-cause-fail.md",
        "hermes/wiki-trainer/1A/nlp/dependencies.jsonl",
        "hermes/wiki-trainer/1A/translation/round-trips.jsonl",
        "hermes/wiki-trainer/1A/nars/causal-decisions.jsonl",
        "hermes/wiki-trainer/1A/analysis/performance-watermark.json",
        "hermes/wiki-trainer/1A/deliverable/oroboros-actual-to-greenfield.json",
        "hermes/wiki-trainer/1A/wiki/index.md",
        "hermes/wiki-trainer/1A/wiki/patterns/grounded-causal-link.md",
        "hermes/wiki-trainer/1A/wiki/logs.md",
        "hermes/wiki-trainer/1A/wiki/skill-impact.md",
        "hermes/wiki-trainer/1A/candidate/grounded-causal-link/SKILL.md",
        "hermes/wiki-trainer/1A/candidate/grounded-causal-link/PURPOSE.md",
        "hermes/wiki-trainer/1A/validation/expected-results.json",
    )
    val resourcesDir = file("src/commonMain/resources")
    inputs.file(htmlFile)
    inputs.file(cssFile)
    inputs.files(bundleAllowlist.map { File(resourcesDir, it) }.filter { it.isFile })
    inputs.property("bundleAllowlist", bundleAllowlist)
    outputs.dir(outputDir)

    doLast {
        val outDirFile = outputDir.get().asFile
        outDirFile.deleteRecursively()
        outDirFile.mkdirs()

        fun createByteArray(name: String, bytes: ByteArray): String {
            val chunks = bytes.toList().chunked(5000)
            for ((i, chunk) in chunks.withIndex()) {
                val code = "package borg.trikeshed.forge.generated\n\ninternal object ${name}_$i {\n" +
                           "    val data: ByteArray = byteArrayOf(\n" +
                           "        " + chunk.joinToString(",") { it.toString() } + "\n" +
                           "    )\n}\n"
                File(outDirFile, "${name}_$i.kt").writeText(code)
            }

            var code = "package borg.trikeshed.forge.generated\n\ninternal object ${name} {\n"
            code += "    val data: ByteArray get() {\n"
            code += "        val size = " + bytes.size + "\n"
            code += "        val arr = ByteArray(size)\n"
            code += "        var offset = 0\n"
            for (i in chunks.indices) {
                code += "        ${name}_$i.data.copyInto(arr, offset)\n"
                code += "        offset += ${chunks[i].size}\n"
            }
            code += "        return arr\n"
            code += "    }\n}\n"
            File(outDirFile, "${name}.kt").writeText(code)
            return name
        }

        createByteArray("ForgeAssetsHtml", htmlFile.readBytes())
        createByteArray("ForgeAssetsCss", cssFile.readBytes())

        File(outDirFile, "ForgeAssets.kt").writeText(
            "package borg.trikeshed.forge.generated\n\ninternal object ForgeAssets {\n" +
            "    val indexHtml: String by lazy { ForgeAssetsHtml.data.decodeToString() }\n" +
            "    val stylesCss: String by lazy { ForgeAssetsCss.data.decodeToString() }\n" +
            "}\n"
        )

        val baked = bundleAllowlist.mapIndexedNotNull { i, key ->
            val f = File(resourcesDir, key)
            if (!f.isFile) null else key to createByteArray("ForgeResource_$i", f.readBytes())
        }
        File(outDirFile, "ForgeResourceBundle.kt").writeText(
            "package borg.trikeshed.forge.generated\n\n" +
            "/** Common resources baked by generateForgeAssets (CommonResources layer 1). */\n" +
            "internal object ForgeResourceBundle {\n" +
            "    val map: Map<String, ByteArray> by lazy { mapOf(\n" +
            baked.joinToString("") { (k, obj) -> "        \"$k\" to $obj.data,\n" } +
            "    ) }\n}\n"
        )
    }
}

// Keep the JS/wasm distributions to what the browser needs: the dictionary (6.6 MB), the dead
// bin/run.cmd and the vestigial shell/ are not web assets (CommonResources bakes what they need).
listOf("jsProcessResources", "wasmJsProcessResources").forEach { name ->
    tasks.matching { it.name == name }.configureEach { (this as org.gradle.language.jvm.tasks.ProcessResources).exclude("nlp/**", "bin/**", "shell/**") }
}

// Wire the generated Forge assets into commonMain. Must come AFTER
// generateForgeAssets is registered above — the kotlin { sourceSets { } }
// block near the top of this file cannot forward-reference it.
kotlin.sourceSets.getByName("commonMain") {
    kotlin.srcDir(generateForgeAssets.map { it.outputs.files })
}


// ─────────────────────────────────────────────────────────────────
// commonMain Purity Check — detect JVM-specific patterns
// ─────────────────────────────────────────────────────────────────

tasks.register("commonMainPurity") {
    group = "verification"
    description = "Check commonMain for JVM-specific imports and patterns"
    // Scope to the Kotlin source dir: resources/ carries vendored data (subvm, tspy,
    // ingest) whose own jvmMain is legitimately JVM code, not commonMain sources.
    val sources = fileTree("src/commonMain/kotlin") { include("**/*.kt") }
    val root = projectDir
    inputs.files(sources)
    doLast {
        val forbidden = Regex("^\\s*import\\s+(java\\.|javax\\.|sun\\.|com\\.sun\\.)")
        val violations = sources.files.sorted().flatMap { source ->
            source.readLines().mapIndexedNotNull { index, line ->
                if (forbidden.containsMatchIn(line)) "${source.relativeTo(root)}:${index + 1}: $line" else null
            }
        }
        if (violations.isNotEmpty()) throw GradleException(violations.joinToString("\n"))
    }
}

tasks.named("check") {
    dependsOn("commonMainPurity", "scriptPolicy")
}


tasks.register("hotswapFeed") {
    group = "build"
    description = "Publish compiled JVM files atomically, prune stale files, then advance the live generation."
    dependsOn("jvmMainClasses", "stageDaemonLib", "hotswapAgentJar")

    val buildDir = project.layout.buildDirectory.get().asFile
    val srcDir = File(buildDir, "classes/kotlin/jvm/main")
    val javaDir = File(buildDir, "classes/java/jvmMain")
    val liveDir = File(buildDir, "live")
    val destDir = File(liveDir, "classes")

    doLast {
        check(srcDir.isDirectory) { "Missing compiled Kotlin classes: $srcDir" }
        destDir.mkdirs()
        val retained = mutableSetOf<String>()
        // Publish complete files before advancing the generation watched by HotSwapAgent.
        listOf(srcDir, javaDir).filter { it.isDirectory }.forEach { root ->
            root.walkTopDown().filter { it.isFile }.forEach { source ->
                val relative = source.relativeTo(root).invariantSeparatorsPath
                retained.add(relative)
                val target = destDir.resolve(relative)
                target.parentFile.mkdirs()
                if (!target.isFile || Files.mismatch(source.toPath(), target.toPath()) != -1L) {
                    val temporary = Files.createTempFile(target.parentFile.toPath(), ".feed-", ".tmp")
                    try {
                        Files.copy(source.toPath(), temporary, StandardCopyOption.REPLACE_EXISTING)
                        Files.move(temporary, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } finally {
                        Files.deleteIfExists(temporary)
                    }
                }
            }
        }
        destDir.walkBottomUp().forEach { target ->
            if (target.isFile && target.relativeTo(destDir).invariantSeparatorsPath !in retained) Files.delete(target.toPath())
            else if (target.isDirectory && target != destDir && target.list()?.isEmpty() == true) target.delete()
        }
        val genFile = File(liveDir, ".generation")
        val currentGen = if (genFile.exists()) {
            genFile.readText().trim().toLongOrNull() ?: 0L
        } else {
            0L
        }
        val next = Files.createTempFile(liveDir.toPath(), ".generation-", ".tmp")
        try {
            Files.writeString(next, (currentGen + 1).toString() + "\n")
            Files.move(next, genFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(next)
        }
    }
}

tasks.register("scriptPolicy") {
    group = "verification"
    description = "Report remaining non-Gradle operator scripts as policy violations."
    val root = projectDir
    doLast {
        // `scripts` at the root is the owner's marker file that keeps a scripts/ directory from existing.
        val scriptsDir = File(root, "scripts")
        val violations = (if (scriptsDir.isDirectory) scriptsDir.walkTopDown().filter { it.isFile }.toList() else emptyList()) +
            File(root, "bin").listFiles().orEmpty().filter { f ->
                f.name.endsWith(".sh") || f.name.startsWith("oroboros-") || f.name in setOf("mux", "modelmux-cli", "trikeshed-btrfs")
            }
        val shells = File(root, "build.gradle.kts").readLines().mapIndexedNotNull { index, line ->
            // The vendored liburing `configure` is third-party build plumbing, not an operator script.
            if (Regex("commandLine\\(\"(bash|sh|zsh)\"").containsMatchIn(line) && "liburingSource.file(\"configure\")" !in line)
                "build.gradle.kts:${index + 1}: ${line.trim()}" else null
        }
        val remaining = violations.sorted().map { it.relativeTo(root).path } + shells
        if (remaining.isNotEmpty()) throw GradleException("Remaining script entrypoints:\n" + remaining.joinToString("\n"))
    }
}


// ── SUMO corpus: inert data dependency ────────────────────────────────────
// Middle retains its two pins and resource paths. Full has a separate manifest
// and preserves repository-relative paths under sumo/full. Both share the
// content-addressed Gradle cache; clean never deletes downloaded payloads.
// The middle fetch keeps its optional offline fallback (-PsumoStrict disables
// it). Full is deferred/experimental and only fetched or packaged by explicit
// tasks below. Its fetch always requires every pin. See doc/todo.md.
val sumoPinFile = file("utils/sumo/sumo-corpus.pins")

fun sumoCorpusTask(taskName: String, pinFile: File, resourceDir: String, full: Boolean = false) = tasks.register(taskName) {
    group = "data"
    description = "Fetch + checksum-verify the pinned SUMO SUO-KIF corpus (ontologyportal/sumo)."

    val outDir = layout.buildDirectory.dir(resourceDir)
    val cacheRoot = File(gradle.gradleUserHomeDir, "trikeshed/sumo")
    val strict = full || providers.gradleProperty("sumoStrict").isPresent
    // Read at configuration time: the action must not reach back into the build script (configuration cache).
    val offline = gradle.startParameter.isOffline
    val root = rootDir

    inputs.file(pinFile)
    // Strictness participates in up-to-date checking: flipping it must re-run the
    // verification, otherwise a cached success masks a strict-mode failure.
    inputs.property("sumoStrict", strict)
    outputs.dir(outDir)

    doLast {
        val dest = outDir.get().asFile
        dest.mkdirs()
        val manifest = File(dest, "corpus.pins")
        // Invalidate the completion marker before any validation or copying.
        // A failed rerun cannot leave a stale manifest claiming completeness.
        if (manifest.exists()) check(manifest.delete()) { "Cannot invalidate $manifest" }

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }

        val lines = pinFile.readLines()
        val ref = lines.firstNotNullOfOrNull { line ->
            Regex("""^#\s*ref\s*=\s*([0-9a-f]{40})\s*$""").find(line.trim())?.groupValues?.get(1)
        } ?: error("$pinFile: no `# ref = <40-hex commit sha>` line")

        val pins = lines
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .map { row ->
                val parts = row.split(Regex("""\s+"""), limit = 2)
                require(parts.size == 2 && parts[0].matches(Regex("[0-9a-f]{64}"))) { "$pinFile: malformed row `$row`" }
                require(parts[1].matches(Regex("[A-Za-z0-9_./-]+\\.(kif|txt)")) &&
                    parts[1].split('/').none { it.isEmpty() || it == "." || it == ".." }) {
                    "$pinFile: invalid repository path `${parts[1]}`"
                }
                parts[0] to parts[1]
            }
        require(pins.isNotEmpty() && pins.map { it.second }.distinct().size == pins.size) { "$pinFile: empty or duplicate pins" }
        if (full) {
            val count = lines.firstNotNullOfOrNull { Regex("""^#\s*files\s*=\s*(\d+)\s*$""").find(it)?.groupValues?.get(1)?.toInt() }
            require(count == pins.size) { "$pinFile: expected $count files, found ${pins.size}" }
        }
        val paths = pins.map { it.second }.toSet()
        dest.walkTopDown().filter { it.isFile && it.relativeTo(dest).invariantSeparatorsPath !in paths }
            .forEach { check(it.delete()) { "Cannot remove stale SUMO resource $it" } }

        var fetched = 0
        var cached = 0
        val missing = mutableListOf<String>()

        for ((expected, repoPath) in pins) {
            val name = repoPath.substringAfterLast('/')
            val cacheFile = File(cacheRoot, "$expected/$name")
            val target = File(dest, repoPath)

            if (!cacheFile.isFile) {
                val url = "https://raw.githubusercontent.com/ontologyportal/sumo/$ref/$repoPath"
                val body = if (offline) null else runCatching { URI(url).toURL().readBytes() }.getOrNull()
                if (body == null) {
                    missing += "$repoPath (download failed, cold cache)"
                    continue
                }
                val actual = sha256(body)
                if (actual != expected) {
                    error(
                        "SUMO pin mismatch for $repoPath at ref $ref\n" +
                            "  expected $expected\n" +
                            "  actual   $actual\n" +
                            "Upstream moved or the pin is stale. Update $pinFile deliberately."
                    )
                }
                cacheFile.parentFile.mkdirs()
                cacheFile.writeBytes(body)
                fetched++
            } else {
                require(sha256(cacheFile.readBytes()) == expected) { "SUMO cache checksum mismatch: $cacheFile" }
                cached++
            }

            if (target.exists() && sha256(target.readBytes()) == expected) continue
            target.parentFile.mkdirs()
            cacheFile.copyTo(target, overwrite = true)
        }

        if (missing.isNotEmpty()) {
            val what = "SUMO corpus unavailable: ${missing.joinToString("; ")}."
            if (strict) {
                error("$what The requested corpus must be complete.")
            }
            logger.warn("w: $what The middle classifier has only the available declarations.")
        }
        // A full loader never mistakes a partial or stale directory for a complete corpus.
        if (missing.isEmpty()) pinFile.copyTo(manifest, overwrite = true)
        logger.lifecycle(
            "SUMO corpus @ $ref -> ${dest.relativeTo(root)} " +
                "(${pins.size - missing.size}/${pins.size} files; $fetched fetched, $cached cached)"
        )
    }
}

val fetchSumoCorpus = sumoCorpusTask("fetchSumoCorpus", sumoPinFile, "generated/sumo/resources/sumo")
val fetchSumoFullCorpus = sumoCorpusTask("fetchSumoFullCorpus", file("utils/sumo/sumo-full-corpus.pins"), "generated/sumo-full/resources/sumo/full", full = true)

tasks.matching { it.name == "jvmProcessResources" }.configureEach {
    dependsOn(fetchSumoCorpus)
}

// Optional data artifact: never attached to assemble, jvmJar, or a publication.
val sumoFullResources = layout.buildDirectory.dir("generated/sumo-full/resources")
tasks.register<Jar>("sumoFullCorpusJar") {
    group = "data"
    description = "Package the deferred full SUMO data for explicit experimental use."
    dependsOn(fetchSumoFullCorpus)
    from(sumoFullResources)
    archiveClassifier.set("sumo-full")
}

// A separate opt-in corpus suite; ordinary tests neither download nor package full.
val sumoJvm = kotlin.targets.getByName("jvm") as KotlinJvmTarget
val sumoFullCompilation = sumoJvm.compilations.create("sumoFullTest") {
    associateWith(sumoJvm.compilations.getByName("main"))
    defaultSourceSet.dependencies {
        implementation("org.jetbrains.kotlin:kotlin-test-junit5")
        implementation("org.junit.jupiter:junit-jupiter-engine:5.14.4")
    }
}
tasks.register<Test>("sumoFullTest") {
    group = "verification"
    description = "Explicitly verify the deferred full SUMO corpus and its resource boundary."
    dependsOn(fetchSumoFullCorpus)
    testClassesDirs = sumoFullCompilation.output.classesDirs
    classpath = files(sumoFullCompilation.output.allOutputs, sumoFullCompilation.runtimeDependencyFiles, sumoFullResources)
}

tasks.register<Exec>("buildJvmUring") {
    dependsOn(buildLiburing)
    inputs.file("src/jvmMain/c/uring_jni.c")
    inputs.file(liburingBuild.map { it.file("src/liburing.a") })
    outputs.file(layout.buildDirectory.file("native/jvm/libtrikeshed_uring.so"))
    val jdk = System.getProperty("java.home")
    commandLine("cc", "-O3", "-shared", "-fPIC", "-pthread",
        "-I$jdk/include", "-I$jdk/include/linux",
        "-I${liburingBuild.get().dir("src/include").asFile.absolutePath}",
        "-I${liburingSource.dir("src/include").asFile.absolutePath}",
        project.file("src/jvmMain/c/uring_jni.c").absolutePath,
        liburingBuild.get().file("src/liburing.a").asFile.absolutePath,
        "-o", layout.buildDirectory.file("native/jvm/libtrikeshed_uring.so").get().asFile.absolutePath)
    val nativeDir = layout.buildDirectory.dir("native/jvm").get().asFile
    doFirst { nativeDir.mkdirs() }
}

// The column-kernel library behind JvmColumnOperations (ColumnOperations.jvm.kt): the loops of lib/<primitive>p in C, built
// with -O3 so the compiler vectorizes the selection and arithmetic loops, and -ffp-contract=off so sums stay bit-identical
// to the Kotlin kernels. Built where a C compiler exists; elsewhere KotlinColumnOperations answers.
val kernelsLibrary = layout.buildDirectory.file("native/jvm/libtrikeshed_kernels.so")
val hasCCompiler = (System.getenv("PATH") ?: "").split(File.pathSeparator).any { File(it, "cc").canExecute() }
// macOS: /usr/bin/cc is the xcode-select shim, which supplies the SDK. A bare Command Line Tools or Homebrew cc earlier on
// PATH has no sysroot, cannot find <math.h>, and its failure stopped jvmTest, which depends on this task.
val kernelCompiler = File("/usr/bin/cc").takeIf { it.canExecute() && System.getProperty("os.name").lowercase().contains("mac") }?.path ?: "cc"
val buildJvmKernels = tasks.register<Exec>("buildJvmKernels") {
    inputs.files("src/nativeInterop/c/trikeshed_kernels.c", "src/nativeInterop/c/trikeshed_kernels.h")
    outputs.file(kernelsLibrary)
    val library = kernelsLibrary.get().asFile
    commandLine(kernelCompiler, "-O3", "-ffp-contract=off", "-shared", "-fPIC", "-Wall", "-Wextra",
        project.file("src/nativeInterop/c/trikeshed_kernels.c").absolutePath, "-o", library.absolutePath, "-lm")
    doFirst { library.parentFile.mkdirs() }
}
if (hasCCompiler) {
    tasks.named<Test>("jvmTest") {
        dependsOn(buildJvmKernels)
        inputs.file(kernelsLibrary)
        systemProperty("trikeshed.libkernels", kernelsLibrary.get().asFile.absolutePath)
    }
    tasks.matching { it.name.startsWith("jvmBench") && it is JavaExec }.configureEach {
        this as JavaExec
        dependsOn(buildJvmKernels)
        jvmArgs("-Dtrikeshed.libkernels=" + kernelsLibrary.get().asFile.absolutePath)
    }
}

// ── Uring benchmarks through kotlinx-benchmark (JMH on the JVM) ──────────────────────────────────────────────────────
// src/commonBench/kotlin holds the workload; each target compiles it in its own "bench" compilation, associated with
// main. Configuration "main" runs the emulated rings everywhere; "native" runs the kernel ring where one exists
// (linuxX64 kexe, JVM through libtrikeshed_uring.so): `./gradlew <target>BenchBenchmark`, `<target>BenchNativeBenchmark`.
val benchTargetNames = setOf("jvm", "js", "wasmJs", "wasmWasi", "macos", "linuxX64", "linuxArm64")
kotlin {
    targets.matching { it.name in benchTargetNames }.all {
        val main = compilations.getByName("main")
        compilations.create("bench") {
            associateWith(main)
            defaultSourceSet {
                kotlin.srcDir("src/commonBench/kotlin")
                dependencies { implementation("org.jetbrains.kotlinx:kotlinx-benchmark-runtime:0.5.0") }
            }
        }
    }
}

allOpen { annotation("org.openjdk.jmh.annotations.State") }

// One benchmark run at a time. org.gradle.parallel=true started jvm and both linuxX64 suites together: each @Setup
// opens the one fixture file with O_TRUNC, so a suite read back another's truncation (READ completed with 0), and
// concurrent runs skew each other's timings. Compiles and links stay parallel; only the run tasks share this slot.
abstract class SerialBenchmarkRuns : org.gradle.api.services.BuildService<org.gradle.api.services.BuildServiceParameters.None>
val serialBenchmarkRuns = gradle.sharedServices.registerIfAbsent("serialBenchmarkRuns", SerialBenchmarkRuns::class) {
    maxParallelUsages.set(1)
}
val benchmarkRunTask = Regex("^(${benchTargetNames.joinToString("|")})Bench([A-Z][A-Za-z]*)?Benchmark$")
tasks.configureEach { if (benchmarkRunTask.matches(name)) usesService(serialBenchmarkRuns) }

benchmark {
    configurations {
        named("main") {
            warmups = 5; iterations = 10; iterationTime = 1; iterationTimeUnit = "s"
            param("mode", "emulated")
            exclude("TpchShapeBench")
            exclude("LexicalShapeBench")
            exclude("GraphShapeBench")
        }
        register("native") {
            warmups = 5; iterations = 10; iterationTime = 1; iterationTimeUnit = "s"
            param("mode", "native")
            exclude("TpchShapeBench")
            exclude("LexicalShapeBench")
            exclude("GraphShapeBench")
        }
        // The DuckDB-parity run: TPC-H Q1 and Q6 from SQL text over 1,000,000 generated lineitem rows, on each execution
        // path (closure / generated class on boxed rows; Kotlin / native kernels on a column-major source).
        // `./gradlew jvmBenchTpchBenchmark`
        register("tpch") {
            warmups = 3; iterations = 5; iterationTime = 2; iterationTimeUnit = "s"
            include("TpchShapeBench")
            param("rows", "1000000")
            param("path", "rows", "jit", "dense", "ffi")
        }
        register("lexical") {
            warmups = 3; iterations = 5; iterationTime = 2; iterationTimeUnit = "s"
            include("LexicalShapeBench")
            param("docs", "2557")
            param("k", "1000")
        }
        // The graph shape of S7: a three-pattern basic graph pattern over 100,000 quads, routed and closure paths, and the load.
        // `./gradlew jvmBenchGraphBenchmark`
        register("graph") {
            warmups = 3; iterations = 5; iterationTime = 2; iterationTimeUnit = "s"
            include("GraphShapeBench")
            param("quads", "100000")
        }
    }
    targets { kotlin.targets.matching { it.name in benchTargetNames }.all { register("${this.name}Bench") } }
}

// JMH forks inherit the host VM's options: native access, and the JNI ring module where Linux builds it.
tasks.matching { it.name.startsWith("jvmBench") && it is JavaExec }.configureEach {
    this as JavaExec
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-Djava.library.path=" + layout.buildDirectory.dir("native/jvm").get().asFile.absolutePath)
}
