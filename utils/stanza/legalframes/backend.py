"""Tensor backend selection for the Stanza processors.

Stanza's neural processors (tokenize/mwt/pos/lemma/depparse/ner) are PyTorch
checkpoints. The host classes this fork targets:

- Apple silicon (macOS arm64): the MLX device class. The checkpoints still
  execute through PyTorch's MPS backend; there is no native-MLX build of
  Stanza's processors to load.
- Windows/WSL and Kali (x86_64 Linux): CUDA when an NVIDIA GPU answers
  (nvidia-smi), ROCm when an AMD GPU answers (rocm-smi; PyTorch reports
  ROCm through the CUDA namespace).
- A CPU-only x86_64 host (for example a 9800X3D box with no GPU): the
  portable CPU fallback.

Selection is pure: probes are passed in, so every host class is testable
without a GPU. `requested` comes from TRIKESHED_STANZA_DEVICE or the
pipeline's device argument: auto, cpu, cuda, rocm, mps, mlx.
"""
from __future__ import annotations

import os
import platform


def resolve_backend(*, system=None, machine=None, requested=None,
                    cuda_available=False, hip=False, mps_available=False,
                    nvidia_ok=False, rocm_ok=False) -> dict:
    system = (system or platform.system()).lower()
    machine = (machine or platform.machine()).lower()
    req = str(requested or os.environ.get('TRIKESHED_STANZA_DEVICE') or '').strip().lower()
    darwin_arm = system == 'darwin' and machine in ('arm64', 'aarch64')

    def out(backend, torch_device, use_gpu, note):
        return {'backend': backend, 'torchDevice': torch_device, 'useGpu': use_gpu,
                'note': note, 'requested': req or 'auto', 'system': system, 'machine': machine}

    if req == 'cpu':
        return out('cpu', None, False, 'CPU requested')
    if req == 'mlx':
        if darwin_arm or mps_available:
            return out('mlx', 'mps', True,
                       'Apple-silicon device class; PyTorch checkpoints execute on MPS')
        return out('cpu', None, False, 'MLX requested but no Apple-silicon GPU backend; CPU fallback')
    if req == 'mps':
        if mps_available:
            return out('mps', 'mps', True, 'MPS requested')
        return out('cpu', None, False, 'MPS requested but unavailable; CPU fallback')
    if req == 'cuda':
        if cuda_available or nvidia_ok:
            return out('cuda', 'cuda', True, 'CUDA requested')
        return out('cpu', None, False, 'CUDA requested but no CUDA device; CPU fallback')
    if req == 'rocm':
        if (cuda_available and hip) or rocm_ok or cuda_available:
            return out('rocm', 'cuda', True, 'ROCm (PyTorch reports through the CUDA namespace)')
        return out('cpu', None, False, 'ROCm requested but unavailable; CPU fallback')
    # auto
    if darwin_arm or mps_available:
        return out('mlx', 'mps', True,
                   'Apple silicon: MLX device class, MPS execution for PyTorch checkpoints')
    if cuda_available and hip:
        return out('rocm', 'cuda', True, 'AMD ROCm GPU detected')
    if cuda_available or nvidia_ok:
        return out('cuda', 'cuda', True, 'NVIDIA CUDA GPU detected')
    if rocm_ok:
        return out('rocm', 'cuda', True, 'ROCm GPU detected')
    return out('cpu', None, False, 'No supported GPU backend detected; portable CPU fallback')
