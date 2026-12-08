# Stanza schemas: the build of the Stanza LSTM processors a host runs, by its hardware, with the
# files that hold them and the tensor backend they execute on. mlnix only: procRun is its primop.
#
#   mlnix eval --json mlnix/stanza.nix -A model     this host's device class, files and env
#   mlnix eval --json mlnix/stanza.nix -A verify    every held model file against its sha256
#   mlnix eval --raw  mlnix/stanza.nix -A aria2      fetch the en model zip with aria2c
#   mlnix eval --json mlnix/stanza.nix -A model --arg hardware '{ system = "x86_64-linux"; accelerator = "cuda"; }'
#
# Device classes: aarch64-darwin is "mlx" (Apple silicon; Stanza's PyTorch checkpoints execute
# on MPS there), x86_64 with an answering nvidia-smi (Kali, or Windows through WSL's
# /usr/lib/wsl/lib/nvidia-smi) is "cuda", with an answering rocm-smi is "rocm", and anything
# else (a CPU-only x86_64 host, e.g. a 9800X3D box with no GPU) is "cpu".
{ hardware ? null }:
let
  inherit (builtins) concatStringsSep filter getEnv head isNull pathExists procRun;

  envOr = variable: fallback:
    let value = getEnv variable; in if value == "" then fallback else value;

  nvidia = filter pathExists [ "/usr/lib/wsl/lib/nvidia-smi" "/usr/bin/nvidia-smi" ];
  rocm = filter pathExists [ "/opt/rocm/bin/rocm-smi" "/usr/bin/rocm-smi" ];
  host = rec {
    system = builtins.currentSystem;
    accelerator =
      if system == "aarch64-darwin" then "mlx"
      else if nvidia != [ ] && (procRun { prog = head nvidia; args = [ "-L" ]; }).status == 0 then "cuda"
      else if rocm != [ ] && (procRun { prog = head rocm; args = [ ]; }).status == 0 then "rocm"
      else "cpu";
  };
  hw = if isNull hardware then host else hardware;

  # The en default package's processor files (stanza 1.15.0), sha256 of the held copies.
  file = path: sha256: { inherit path sha256; };
  files = [
    (file "resources.json" "ed01f17735f351e8f08fda331c3208091657d79420a2a10b4f9cfbc685f3d65d")
    (file "en/tokenize/combined_nocharlm.pt" "becae178f59cd8adba655a9dc8b3cac68311e1706da0a331706c7804f0d0c42d")
    (file "en/mwt/combined.pt" "daa12616ba687534ce00cca11835b0fb9c3e15a2d2d48586a50d8de14e02a997")
    (file "en/pos/combined_charlm.pt" "c3ea30c4f46ee88182597630ad14bed8e40876d28cb80fda793b2b914c8bf8ca")
    (file "en/lemma/combined_nocharlm.pt" "02cd531592ff0ebca2d3334d935ae792d4d4ea7d1ba2699b6d2a1ab76ae10279")
    (file "en/depparse/combined_charlm.pt" "e2b22ebadcfd35998f64f2beec01faa6a3854d582ba55d60dc412a1db0010752")
    (file "en/ner/ontonotes-ww-multi_charlm.pt" "d9099d2a9f0133fa8f41a0662b22cf0f0524a43c9972c10ffdadfed06b2c1848")
    (file "en/pretrain/conll17.pt" "edde4c195f91ba45aab3f3a6254202011f284559da8a5ead5e62ce522f819c5e")
    (file "en/forward_charlm/1billion.pt" "8a32ac2226dda8ea5d30f2a15fe3f835639977f299cfda315ce1b8a656596fd2")
    (file "en/backward_charlm/1billion.pt" "5d8cb2306650e4fc2b4f7517cc0fb33b38269e05bbf8d05e712e481471052225")
  ];

  resourcesDir = envOr "TRIKESHED_STANZA_RESOURCES"
    "${envOr "HOME" "/root"}/.local/share/TrikeShed/stanza/resources";
  held = filter pathExists (map (f: "${resourcesDir}/${f.path}") files);
  verify = held != [ ] && builtins.length held == builtins.length files
    && builtins.all (f: builtins.hashFile "sha256" "${resourcesDir}/${f.path}" == f.sha256) files;

  torchDevice =
    if hw.accelerator == "mlx" then "mps"
    else if hw.accelerator == "cuda" || hw.accelerator == "rocm" then "cuda"
    else null;

  model = rec {
    system = hw.system;
    inherit files resourcesDir;
    stanza = "1.15.0";
    python = "3.12";
    packages = { stanza = "1.15.0"; nltk = "3.9.2"; };
    inherit torchDevice;
    device = hw.accelerator;
  };

  aria2 = ''
    https://huggingface.co/stanfordnlp/stanza-en/resolve/v${model.stanza}/models/default.zip
      dir=${resourcesDir}
      out=default.zip
  '';

  env = {
    TRIKESHED_STANZA_RESOURCES = resourcesDir;
    TRIKESHED_STANZA_DEVICE = hw.accelerator;
  };
in
{ hardware = hw; inherit model verify aria2 env; }
