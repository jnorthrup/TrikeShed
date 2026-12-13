# The JVM tests, run without Gradle: the test classes (kotlin.nix: testClasses, jvmTest <- commonTest, compiled against the main
# classes) on JUnit's console launcher, in one JVM.  The launch is a thunk: evaluating it replaces the evaluator with the test JVM, in
# the directory it is run from, which must be the checkout's root (Gradle runs tests in the project directory, and some tests read
# files there).  The exit status is the launcher's.
#
#   mlnix eval --raw utils/mlnix/kmp -A tests.run --arg testArgs '[ "--select-package" "borg.trikeshed.isam" ]'
#   mlnix build utils/mlnix/kmp -A tests.classes        compile only
#
# testArgs are the launcher's own options (`--select-package P`, `--select-class C`, `--include-classname RE`, `--details tree`); with
# none, every test class found in the compiled tests runs.
{ k, testArgs ? [ ], extraJvmArgs ? [ ] }:
let
  inherit (builtins) concatStringsSep;
  plain = builtins.unsafeDiscardStringContext;
  jvm = k.project.targets.jvm;
  resources = map k.copyResources (builtins.filter (ss: builtins.pathExists (k.srcRoot + "/${ss}/resources")) (k.closure jvm.test.leaf));
  classpath = concatStringsSep ":" ([ "${k.testClasses}" ] ++ map toString resources ++ [ "${k.jar}" ] ++ k.classpath "jvmTestRuntime");
  argv = jvm.test.jvmArgs ++ extraJvmArgs ++ [ "-cp" classpath "org.junit.platform.console.ConsoleLauncher" "execute" ]
    ++ (if testArgs == [ ] then [ "--scan-classpath" "${k.testClasses}" ] else testArgs)
    ++ [ "--disable-banner" "--details=summary" ];
  needed = [ "${k.home}/bin/java" "${k.testClasses}" "${k.jar}" ] ++ map toString resources ++ k.classpath "jvmTestRuntime";
in
{
  inherit argv;
  classes = k.testClasses;
  run = builtins.seq (builtins.all builtins.pathExists needed) (builtins.procExec {
    prog = plain "${k.home}/bin/java";
    args = map plain argv;
    env = { LC_ALL = "en_US.UTF-8"; LANG = "en_US.UTF-8"; };
  });
}
