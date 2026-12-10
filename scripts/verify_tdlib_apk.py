"""Require both 64-bit JNI ABIs, ELF 16 KiB LOAD alignment, and uncompressed APK entries."""
import struct
import sys
import zipfile
from pathlib import Path


def verify_elf(data, machine):
    if data[:6] != b'\x7fELF\x02\x01' or len(data) < 64:
        raise ValueError('Expected little-endian ELF64')
    if struct.unpack_from('<H', data, 18)[0] != machine:
        raise ValueError('Wrong ABI machine')
    phoff = struct.unpack_from('<Q', data, 32)[0]
    entsize, num = struct.unpack_from('<HH', data, 54)
    if entsize < 56 or phoff + entsize * num > len(data):
        raise ValueError('Invalid program headers')
    count = 0
    for i in range(num):
        typ, _, off, va, _, _, _, align = struct.unpack_from('<IIQQQQQQ', data, phoff + i * entsize)
        if typ == 1:
            count += 1
            if align < 16384 or off % 16384 != va % 16384:
                raise ValueError('ELF LOAD fails 16 KiB alignment')
    if not count:
        raise ValueError('No LOAD segments')


def verify_apk(path):
    with zipfile.ZipFile(path) as apk:
        native = [n for n in apk.namelist() if n.startswith('lib/') and n.endswith('.so')]
        expected = {'lib/arm64-v8a/libtdjni.so', 'lib/x86_64/libtdjni.so'}
        if not expected.issubset(native) or len(native) != len(set(native)):
            raise ValueError('Missing or duplicate JNI libraries')
        for n in native:
            machine = {'arm64-v8a': 183, 'x86_64': 62}.get(n.split('/')[1])
            if machine is None or apk.getinfo(n).compress_type != zipfile.ZIP_STORED:
                raise ValueError('Unexpected ABI or compressed native library')
            verify_elf(apk.read(n), machine)
        print('ELF 16 KiB ABI checks passed; separate zipalign and device load still required.')


if __name__ == '__main__':
    verify_apk(Path(sys.argv[1]))
