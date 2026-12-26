# Ring 3: application and shell subnets

25 December 2026 · @JimN's brief; revised 26 December 2026
Read-only look at TrikeShed `6008d56ca9f8` and mlir-nix `f58ba1c50800`.
Standard: *TOSCA Simple Profile in YAML Version 1.3*, OASIS Standard, 26 February 2020
(`[TOSCA-Simple-Profile-YAML-v1.3]`).

## 1. What Ring 3 is

Ring 3 is the outermost subnets: the application's topology and the shell. There is no process
to fork and no program to exec. A shell line is a value (`ShellLine`), a pipeline is a plan, and a
topology is a tree of subnets wired by rings. The two anchors are:

- **TOSCA Simple Profile in YAML 1.3** for the topology's nouns: a `topology_template` with
  `node_templates`, node types with capabilities and requirements, relationship templates, and
  the `Standard` lifecycle interface;
- **TrikeShed's non-POSIX shell**: the line is parsed as values (`Shell.kt`) and written as dialect
  IR (`Shell.td`, `ShellIr.kt`). What a command may reach is what the context it runs in holds,
  found by Key; it is not looked up on a `PATH`.

## 2. What exists today (anchors)

### 2.1 The shell dialect (mlir-nix)

`mlir-nix/include/NixDialect/Shell.td`:

- dialects and types: `Shell_Dialect` (`name = "shell"`), `!shell.plan` (`Shell_PlanType`),
  `!shell.word` (`Shell_WordType`);
- ops: `shell.run` (a program and its words → a plan), `shell.lit` (a literal piece of a word),
  `shell.eval` (a command substitution's text), `shell.var` (a variable the session decides),
  `shell.concat` (the pieces of one word), `shell.noop` (an empty line), `shell.redirect`
  (`fd`, `Shell_Kind`: `out`, `append`, `err`, `err_append`, `in`, `heredoc`, `err_to_out`, an
  optional target; chained in source order so `> f 2>&1` and `2>&1 > f` differ as in bash),
  `shell.pipe`, `shell.and`, `shell.or`, `shell.seq`, and `shell.print` (gives a plan to the
  host: "it is what runs");
- header comment: "a pipeline is a plan, not a process, and nothing here makes a syscall.
  Redirections, and the lowering to the nix dialect, come next."

`mlir-nix/lib/Dialect/ShellDialect.cpp` implements the canonicalizers:
`PipeOp::getCanonicalizationPatterns` and `SeqOp::getCanonicalizationPatterns` drop `shell.noop`
(`DropNoop`), and `ConcatOp` flattens nested concats and drops a one-piece concat.
`mlir-nix/lib/Dialect/ShellToNix.cpp` is the `shell-to-nix` pass: each shell op becomes the Nix
expression `NixStd` writes as text, e.g. `shell.run w0, w1` becomes
`nix.apply (nix.builtin "shell.run") { argv = [ w0 w1 ]; }`, and `shell.print p` becomes
`nix.apply (nix.builtin "shell.print") p`. The comment names its contract: the module is
evaluated where the base environment holds the shell prims (`utils/mlnix/shell.nix` in
TrikeShed).

### 2.2 The shell values (TrikeShed)

`TrikeShed/src/commonMain/kotlin/borg/trikeshed/host/Shell.kt`:

- `enum class ShellOp` (line 10): `Pipe`, `And`, `Or`, `Sequence`, `RedirectOut`,
  `RedirectAppend`, `RedirectErr`, `RedirectErrAppend`, `RedirectErrToOut`, `RedirectIn`,
  `Heredoc`;
- `sealed class ShellPart` (line 31): `Literal`, `Variable`, `Substitution`;
- `data class ShellWord`, `ShellRedirect`, `ShellCommand`, `data class ShellLine` (line 62),
  `enum class ShellRefusalKind` (line 71), `data class ShellRefusal`, `sealed class ShellParse`
  (line 99);
- the file's header: "Nothing here is POSIX - no descriptor, no process, no path namespace - so a
  line can be read and checked before any host binding exists."
- `ShellIr.kt` (`class ShellModule`, line 12) writes the same plan as `shell.*` IR text
  (`run`, `lit`, `eval`, `var`, `concat`, `noop`, `pipe`/`and`/`or`/`seq`, `redirect`, `print`,
  `render`); `NixStd.kt` (`object NixStd`, line 14) writes it as a `NixExpr`; `ShellSession.kt`
  (`class ShellSession`, line 13) and `Host.kt` (`class Host`, `fun line`) are the host side.

### 2.3 Kotlin's IR, CCEK and TOSCA

- `TrikeShed/src/kirPlugin/kotlin/borg/trikeshed/mlir/IrToKir.kt`: `IrToKirRegistrar`
  (`CompilerPluginRegistrar`, line 1382, `supportsK2 = true`) registers an `IrGenerationExtension`
  that runs **after Fir2Ir** (lines 32-33), emits `kir` text (`module { ... }`), and clears
  `moduleFragment.files` (line 1394). The plugin is built by the `kirPlugin` Gradle task
  (`build.gradle.kts` line 986: "the importer, a K2 compiler plugin, and its service
  registrations"). `mlir-nix/include/NixDialect/Kir.td` is its IR: `!kir.type<"kotlin.Int">` is
  a `StringAttr` parameter (`Kir_TypeType`, lines 30-34).
- CCEK elements exist as Kotlin types, e.g. `FunctionalUringFacade` (`companion object Key :
  CoroutineContext.Key<FunctionalUringFacade>`) and `BtrfsPegCache` (`: CoroutineContext.Element`).
  The import keeps a lookup's Key: `kir.object "X.Key"` into `CoroutineContext.get`. The importer
  runs only when the build is asked for it (`-PmlnixFrontEnd`); TrikeShed's own compile has no
  plugin of the kernel's.
- TOSCA: 0 hits in either tree. No TOSCA parser, no topology IR.

## 3. TOSCA 1.3 → subnet tree

The mapping is one-way, at build time: a TOSCA `topology_template` is read and becomes nested
subnets and `mach`-style rings. Nothing interprets YAML at run time.

| TOSCA Simple Profile in YAML 1.3 | Harness | Lowering |
|---|---|---|
| `topology_template` | the module: one or more subnets | module entry block |
| `node_templates` entry `web` of `type: tosca.nodes.WebServer` | a subnet function `@web` (an MLIR `func.func`) | `func.func @web(...)` |
| node type's `capabilities` | the ring ends the subnet owns (`!mach.receive` / `!mach.send`-shaped port types, or a `!uring.lease` source) | `mach.port_allocate` / `mach.make_send` or lane allocation in the entry block |
| node type's `requirements` (e.g. `host`, `database_endpoint`) | the operands of `@web`: the rings it was handed | function arguments of the port types |
| relationship template (`DependsOn`, `HostedOn`, connectors) | a synapse: one ring wired to one subscriber | `mach.make_send %port(%bound...)` |
| `Standard` interface `create` | allocate the subnet's rings and lanes | entry block, `trikeshed.lane` / `mach.port_allocate` |
| `Standard` interface `configure` | fill constants into the rings | constant ops |
| `Standard` interface `start` | hand the rings down and call the children | calls of the child subnets |
| `Standard` interface `stop` / `delete` | not in the first cut: a subnet's rings die when its function returns (`trikeshed.lane`'s life rule) | no ops |
| `properties`, `inputs`, `outputs` | static constants at build time; no `get_input` at run time | constants |
| `implementation` artifacts (scripts) | **refused**: an artifact is not a command; the subnet's body is MLIR | verifier diagnostic |
| TOSCA functions at run time (`get_attribute`, `get_operation_output`, ...) | **refused** | verifier diagnostic |

The topology is a tree because a subnet is a call, and a ring's end cannot be returned or stored
(`include/NixDialect/Mach.td`).

## 4. The shell subnet

A shell line is a `ShellLine`: a list of `ShellCommand`s and one `ShellOp` between each pair.
The Ring 3 lowering is a second one, beside the existing `shell-to-nix`:

| Shell construct (existing op) | Ring 3 meaning | Lowering |
|---|---|---|
| `shell.run w0, w1` | one command: the program `w0` names must be a `func.func` of the image; a command that is not there is a diagnostic of the image's build, not a `PATH` lookup | a `func.call @program` with the words as constants, in the context the line runs in |
| `shell.lit`, `shell.concat` | constant words | `arith` constants |
| `shell.var "HOME"`, `shell.eval "date"` | static constants resolved at build time, or refused if the session cannot know them; no run-time environment or subprocess | constant or a diagnostic |
| `shell.pipe a, b` | wire `a`'s output ring to `b`'s input ring | one ring between the two command regions; `b`'s input is `a`'s output |
| `shell.and a, b` / `shell.or a, b` / `shell.seq a, b` | conditional sequencing within the turn; no exceptions | `scf.if` on the result of `a` (an integer), then `b`; `seq` is both in order |
| `shell.redirect` kind `out` / `append` | append to the output ring (the ring's append is RingSeries's: a full ring displaces the oldest and counts it) | the command's output ring; no fd |
| `shell.redirect` kind `err` / `err_append` | append to the error ring | the command's error ring |
| `shell.redirect` kind `in` / `heredoc` | the command's input ring is a constant series (the heredoc's body) or the preceding ring | a `trikeshed.series` operand |
| `shell.redirect` kind `err_to_out` | the error ring is the output ring | alias the ring operand |
| `shell.noop` | an empty plan | nothing (the existing `DropNoop` canonicalizer removes it) |
| `shell.print p` | the plan's result: the output ring end, given to the host of the subnet | the subnet's return |

The refused forms are the existing `ShellRefusalKind` cases in TrikeShed `Shell.kt` (line 71):
`EmptyCommand`, `BackgroundJob`, `Subshell`, `Arithmetic`, `Backtick`, `UnclosedSingleQuote`,
`UnclosedDoubleQuote`, `UnclosedQuoteInSubstitution`, `UnclosedParameter`, `UnclosedSubstitution`,
`TrailingBackslash`, `MissingRedirectTarget`, `ForeignDescriptor`, `HereString`, `HeredocStrip`,
`CaseTerminator`, `AmpersandRedirect`, `PipeAnd`, `OperatorInCommand`. The parser already
returns them as values (`ShellParse.Refused(ShellRefusal(kind, at))`), never exceptions.

A pipeline is therefore a bounded subnet: every command is a `func.func` called with rings, never a
process; the only "file descriptors" are the rings named by `out`, `err`, `in`; the only
"environment" is the context it runs in.

## 5. The gap (G4) and where it lands

| Missing piece | Exact place | What closes it |
|---|---|---|
| TOSCA topology importer | new file in mlir-nix, e.g. `include/NixDialect/Tosca.td` + `lib/Dialect/ToscaDialect.cpp`, or a tool `tools/mlnix-tosca.cpp` that emits `mach` IR; parsed with TrikeShed's Confix YAML scanner (`parse/confix/Confix.kt`, `Syntax.YAML`) | This document §3; a bounded YAML reader to subnets and `mach` ops, no orchestration, no artifacts |
| The shell's lowering to the kernel | a new pass in mlir-nix, registered in `ShellDialect.cpp` beside `ShellToNix.cpp`; input the existing `shell` dialect (`include/NixDialect/Shell.td`), output `mach` and `trikeshed` | This document §4; a command's name resolves to a function of the image when the image is built |
| Tests | in mlir-nix's `test/mlir`: a pipeline, an unknown command, a returned ring end | FileCheck + `mlnix-opt --verify-diagnostics` |

Acceptance (not yet run): the lowering of `test/mlir/shell.mlir` leaves no `shell.*` op, and each
command is a call with rings; a shell line with a `ForeignDescriptor` refusal stays a
`ShellParse.Refused` value and is never lowered.
