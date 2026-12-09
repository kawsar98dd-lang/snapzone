import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location('check_review_apk', Path(__file__).resolve().parents[1] / 'scripts/check_review_apk.py')
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)

class ReviewApkMetadataTests(unittest.TestCase):
    cert = 'a'*64
    badging = "package: name='com.nativeautoposter.pro.review' versionCode='23' versionName='10.3.1-navigation-dev-review'\nsdkVersion:'26'\ntargetSdkVersion:'35'\napplication-debuggable\n"
    certificates = 'Verified using v2 scheme (APK Signature Scheme v2): true\nSigner #1 certificate SHA-256 digest: ' + cert + '\n'

    def test_review_is_not_production(self):
        report = module.validate(self.badging, self.certificates, self.cert)
        self.assertEqual(report['version_code'], 23)
        self.assertFalse(report['production_acceptance_verified'])

    def test_wrong_signer_or_variant_rejected(self):
        for badging, certificates, cert in [
            (self.badging.replace('.review', '.dev'), self.certificates, self.cert),
            (self.badging.replace("'23'", "'22'"), self.certificates, self.cert),
            (self.badging.replace('application-debuggable',''), self.certificates, self.cert),
            (self.badging, self.certificates.replace('true','false'), self.cert),
            (self.badging, self.certificates, 'b'*64),
            (self.badging, self.certificates+'Signer #2 certificate SHA-256 digest: '+self.cert+'\n', self.cert)
        ]:
            with self.assertRaises(ValueError):
                module.validate(badging, certificates, cert)
