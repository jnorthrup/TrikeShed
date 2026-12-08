import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from legalframes.backend import resolve_backend


def r(**kw):
    base = dict(system='Linux', machine='x86_64')
    base.update(kw)
    return resolve_backend(**base)


class BackendTest(unittest.TestCase):
    def test_apple_silicon_is_mlx_class_on_mps(self):
        got = r(system='Darwin', machine='arm64')
        self.assertEqual((got['backend'], got['torchDevice'], got['useGpu']), ('mlx', 'mps', True))

    def test_nvidia_cuda(self):
        got = r(cuda_available=True)
        self.assertEqual((got['backend'], got['torchDevice']), ('cuda', 'cuda'))

    def test_rocm(self):
        got = r(cuda_available=True, hip=True)
        self.assertEqual((got['backend'], got['torchDevice']), ('rocm', 'cuda'))

    def test_cpu_only_x86_is_portable_fallback(self):
        got = r()
        self.assertEqual((got['backend'], got['torchDevice'], got['useGpu']), ('cpu', None, False))

    def test_explicit_cpu_wins_on_apple_silicon(self):
        got = r(system='Darwin', machine='arm64', requested='cpu')
        self.assertEqual(got['backend'], 'cpu')

    def test_mlx_request_off_apple_silicon_falls_back(self):
        got = r(requested='mlx')
        self.assertEqual(got['backend'], 'cpu')

    def test_cuda_request_without_device_falls_back(self):
        got = r(requested='cuda')
        self.assertEqual(got['backend'], 'cpu')

    def test_nvidia_smi_without_torch_cuda(self):
        got = r(nvidia_ok=True)
        self.assertEqual(got['backend'], 'cuda')


if __name__ == '__main__':
    unittest.main()
