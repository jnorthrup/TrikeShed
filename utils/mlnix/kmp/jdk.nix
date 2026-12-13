# (copied from nix-trikeshed/nix/jdk.nix)
# Oracle GraalVM 25.6.5.1 (JDK 25.0.5.1+4-LTS-jvmci-25.6-b29) for macOS aarch64: the runtime TrikeShed locks
# (build.gradle.kts: graalVersion = "25.6.5.1"), as a fixed fetch.  The URL is the artifact of Oracle's GraalVM download
# service that SDKMAN's broker gives for java 25.6.5.1-graal darwinarm64: a tarball of 352,858,128 bytes, sha256
# 5c0182f80bff02da9266a9928606e65ea2ac53a8cdb195fb3680972378e4e192, whose Contents/Home is identical, file for file, to
# SDKMAN's install (2026-12-01).  Oracle's /graalvm/25/latest/ serves another build and /graalvm/25/archive/ has no
# 25.0.5.1, so neither can pin it.  Oracle GraalVM is under the GraalVM Free Terms and Conditions.
# The hash is the NAR hash of the tarball's one top-level directory (graalvm-25.6.5.1+4.1), which fetchTarball unpacks
# as the root: the JDK's home is ${jdk}/Contents/Home.
builtins.fetchTarball {
  name = "graalvm-25.6.5.1";
  url = "https://gds.oracle.com/api/20220101/artifacts/41457729E5B44008A91356910F8219E6/content";
  sha256 = "sha256-YkW1KkLoxSqxxLT/5fr5D87+tzUXBNOXWTxPvTT+zbU=";
}
