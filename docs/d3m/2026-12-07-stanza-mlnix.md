# D3M 2026-12-07 (stanza-mlnix)

Follow-up to the 2026-12-07 run (`docs/d3m/2026-12-07.md`, all 13 inputs merged and pushed).
One new input since: the `stanza-mlnix` fork (`~/work/stanza-mlnix` @ `55796d5`), a standalone
fork of `utils/stanza` with an mlnix-only build schema and a portable tensor-backend choice.

## Checkpoint and remotes

- `origin` fetched. `master` and `origin/master` were level at `7d0a3e3dc` before this run.
- The branch commit's `git add -A` swept in the known case-insensitive
  `SHA256.json`/`sha256.json` phantom edit (see the main record); it was restored and
  amended out before merging. The merged diff is the 7 stanza paths only.
- No standalone d3m skill exists in the profile to erase (PRELOAD step 1); the general
  `github` skill's multi-branch reference was left intact.

## Merge order

| # | Input | Tip | Merge | Result |
|---:|---|---|---|---|
| 1 | `d3m/stanza-mlnix-20261207` | `66467e5d1` | `54c1cf636` | clean |

The fork was based on the then-current `master` tree, so the merge had no conflicts.
All input tips are ancestors of the result. The fork repo itself has no remote and no
other branches; nothing was deleted, hidden or buried.

## What merged

- `utils/mlnix/stanza.nix`: mlnix schema for the Stanza LSTM processors — device class by
  host (`aarch64-darwin` → `mlx`, answering `nvidia-smi` incl. the WSL path → `cuda`,
  answering `rocm-smi` → `rocm`, else `cpu`), the 10 held `en` model files by sha256,
  an aria2 fetch line for the `stanfordnlp/stanza-en` v1.15.0 zip, and the
  `TRIKESHED_STANZA_RESOURCES` / `TRIKESHED_STANZA_DEVICE` env.
- `utils/stanza/legalframes/backend.py`: pure tensor-backend resolver (auto/cuda/rocm/mps/mlx/cpu).
  Apple silicon is the MLX device class executing via MPS (the checkpoints are PyTorch;
  there is no native-MLX Stanza build); ROCm reports through the CUDA namespace.
- `utils/stanza/legalframes/parse.py`: pipeline construction reads the resolver; the chosen
  backend is recorded in parser metadata. An explicit `--cpu` reaches the resolver as `cpu`.
- `utils/stanza/tests/test_backend.py`: 8 host-class cases (Darwin arm, CUDA, HIP/ROCm,
  CPU-only fallback, explicit requests and their fallbacks).
- `utils/stanza/setup.sh` and `requirements.txt` deleted; the README's setup is the mlnix
  eval + aria2 fetch. No Maven/Gradle/Make build was added.

## Verification

- `mlnix eval --json utils/mlnix/stanza.nix -A model`: host `aarch64-darwin`, device `mlx`,
  torchDevice `mps`. Simulated `--arg hardware` cuda/rocm/cpu resolve to `cuda`/`cuda`,
  `rocm`/`cuda`, `cpu`/null respectively.
- `mlnix eval --json utils/mlnix/stanza.nix -A verify`: `true` (all 10 files held, hashes match).
- Stanza unit suite on the merged tree: 57 tests OK (49 existing + 8 backend).
- Live smoke parse on the Mac over the fork: backend `mlx`/`mps` recorded in metadata,
  2 sentences, UD analysis correct.
- Full Gradle suites were not run: the change is Python/Nix only under `utils/`; no Kotlin
  source changed. Linux/Windows hosts were evaluated through the schema, not executed.

## Limits

- The static `mlnix/stanza.nix` device class does not auto-change when a host's GPU
  appears later; the runtime resolver re-probes on every run and is the authority.
- `mlir-nix` was checked and left alone: `master` equals `origin/master`, 0 unmerged
  branches, clean tree.
