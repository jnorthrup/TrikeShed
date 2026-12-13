# Oroboros, the daemon, run without Gradle and with as little Java as it needs:
#   runtime   a jlink image of the JDK modules the daemon uses (project.nix: oroboros.modules), not the whole JDK
#   launch    a thunk: evaluating it replaces the evaluator with the JVM (builtins.procExec), so the daemon is the process
#             that was started, with the signals that were sent to it; no wrapper shell, no second process to forward them
#
#   mlnix eval --raw utils/mlnix/kmp -A oroboros.launch                          starts the daemon
#   mlnix eval --raw utils/mlnix/kmp -A oroboros.launch --arg daemonArgs '[ "--once" ]'
#   mlnix build utils/mlnix/kmp -A oroboros.runtime                              the image alone
#
# The daemon's arguments are the daemon's own (utils/oroboros-launch lists them): --once, --airgap, --kanban-port N ...
# Not carried over from utils/oroboros: the hotswap agent (build/libs/hotswap-agent.jar, a Gradle task's output) and
# the per-run snapshot of the jars, which guarded against Gradle rewriting them in place; store paths are never
# rewritten.
{ k, daemonArgs ? [ ], extraJvmArgs ? [ ], env ? { } }:
let
  inherit (builtins) concatStringsSep;
  plain = builtins.unsafeDiscardStringContext;
  inherit (k) project home system classpath jar utf8;
  o = project.oroboros;

  runtime = derivation {
    name = "${project.name}-oroboros-runtime";
    inherit system;
    builder = "${home}/bin/jlink";
    args = [ "-J-XX:+UseSerialGC" "-J-XX:TieredStopAtLevel=1"
      "--module-path" "${home}/jmods" "--add-modules" (concatStringsSep "," o.modules)
      "--output" (builtins.placeholder "out")
      "--strip-debug" "--no-header-files" "--no-man-pages" "--compress=zip-6" "--generate-cds-archive" ];
  };

  appClasspath = concatStringsSep ":" ([ "${jar}" ] ++ classpath "jvmRuntime");
  argv = o.jvmArgs ++ extraJvmArgs ++ [ "-cp" appClasspath o.mainClass ] ++ daemonArgs;
  # a thunk's strings do not build what they name: ask the store for each file the JVM will read before replacing ourselves
  needed = [ "${runtime}/bin/java" "${jar}" ] ++ classpath "jvmRuntime";
in
{
  inherit runtime appClasspath argv;
  launch = builtins.seq (builtins.all builtins.pathExists needed) (builtins.procExec {
    # built above; exec takes plain strings, not ones that name derivations
    prog = plain "${runtime}/bin/java";
    args = map plain argv;
    env = { LC_ALL = "en_US.UTF-8"; LANG = "en_US.UTF-8"; } // env;
  });
  # for a flake output, where there is no --arg: nix eval --raw --apply 'o: o.launchWith { daemonArgs = [ "--once" ]; }' .#oroboros
  launchWith = args: (import ./oroboros.nix ({ inherit k; } // args)).launch;
}
