import importlib.util
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

spec=importlib.util.spec_from_file_location('owner_setup_code',Path(__file__).resolve().parents[1]/'scripts/owner_setup_code.py')
module=importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)

class OwnerSetupCodeTests(unittest.TestCase):
    def test_code_and_private_non_overwriting_file(self):
        import hashlib
        pem='-----BEGIN CERTIFICATE-----\nZml4dHVyZQ==\n-----END CERTIFICATE-----'
        invite='A'*43
        code=module.build_code('https://example.test:8443/',pem,invite)
        self.assertEqual(code,'AP1|https://example.test:8443|'+hashlib.sha256(b'fixture').hexdigest()+'|'+invite)
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)/'setup.txt'
            module.write_private(p,code)
            self.assertEqual(p.stat().st_mode & 0o777,0o600)
            self.assertEqual(p.read_text(),code+'\n')
            with self.assertRaises(FileExistsError):module.write_private(p,'replacement')
    def test_invalid_origin_and_invite_rejected(self):
        for url in ('http://example.test','https://user@example.test','https://example.test/path','https://example.test?x=1','https://example.test:99999','https://example.test|evil'):
            with self.assertRaises(ValueError):module.build_code(url,'','A'*43)
        with self.assertRaises(ValueError):module.build_code('https://example.test','','short')
