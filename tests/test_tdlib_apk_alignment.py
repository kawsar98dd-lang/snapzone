import importlib.util
import pathlib
import struct
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location('tdlib_verify', pathlib.Path(__file__).parents[1] / 'scripts/verify_tdlib_apk.py')
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


def elf(machine=183, align=16384):
    data = bytearray(120)
    data[:6] = b'\x7fELF\x02\x01'
    struct.pack_into('<H', data, 18, machine)
    struct.pack_into('<Q', data, 32, 64)
    struct.pack_into('<HH', data, 54, 56, 1)
    struct.pack_into('<IIQQQQQQ', data, 64, 1, 5, 0, 0, 0, 120, 120, align)
    return bytes(data)


class TdlibAlignmentTests(unittest.TestCase):
    def test_elf_align(self):
        module.verify_elf(elf(), 183)
        with self.assertRaises(ValueError):
            module.verify_elf(elf(align=4096), 183)
        with self.assertRaises(ValueError):
            module.verify_elf(elf(), 62)

    def test_both_abis(self):
        with tempfile.TemporaryDirectory() as d:
            path = pathlib.Path(d) / 'app.apk'
            with zipfile.ZipFile(path, 'w') as z:
                z.writestr('lib/arm64-v8a/libtdjni.so', elf())
            with self.assertRaises(ValueError):
                module.verify_apk(path)
            with zipfile.ZipFile(path, 'a') as z:
                z.writestr('lib/x86_64/libtdjni.so', elf(62))
            module.verify_apk(path)

    def test_compressed_library_rejected(self):
        with tempfile.TemporaryDirectory() as d:
            path = pathlib.Path(d) / 'app.apk'
            with zipfile.ZipFile(path, 'w', compression=zipfile.ZIP_DEFLATED) as z:
                z.writestr('lib/arm64-v8a/libtdjni.so', elf())
                z.writestr('lib/x86_64/libtdjni.so', elf(62))
            with self.assertRaises(ValueError):
                module.verify_apk(path)
