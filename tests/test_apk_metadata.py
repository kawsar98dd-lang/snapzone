import importlib.util, pathlib, unittest
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('check_apk_metadata',ROOT/'scripts/check_apk_metadata.py')
m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
PKG='com.nativeautoposter.pro.staging';FP='ab'*32
BADGING=f"package: name='{PKG}' versionCode='18' versionName='9.0.0-staging'\nsdkVersion:'26'\ntargetSdkVersion:'35'\n"
CERT=f'Verified using v2 scheme (APK Signature Scheme v2): true\nSigner #1 certificate SHA-256 digest: {FP}\n'
class ApkMetadataTests(unittest.TestCase):
 def test_valid(self):
  self.assertEqual(m.validate(BADGING,CERT,PKG,FP)['version_code'],18)
 def test_debuggable(self):
  with self.assertRaises(ValueError): m.validate(BADGING+'application-debuggable\n',CERT,PKG,FP)
 def test_wrong_package(self):
  with self.assertRaises(ValueError): m.validate(BADGING,CERT,'com.nativeautoposter.pro',FP)
 def test_wrong_signer(self):
  with self.assertRaises(ValueError): m.validate(BADGING,CERT,PKG,'cd'*32)
 def test_wrong_sdk(self):
  with self.assertRaises(ValueError): m.validate(BADGING.replace("'35'","'34'"),CERT,PKG,FP)
 def test_multiple_signers(self):
  with self.assertRaises(ValueError): m.validate(BADGING,CERT+f'Signer #2 certificate SHA-256 digest: {FP}\n',PKG,FP)
 def test_no_v2(self):
  with self.assertRaises(ValueError): m.validate(BADGING,CERT.replace(': true',': false'),PKG,FP)
 def test_malformed_fingerprint(self):
  with self.assertRaises(ValueError): m.validate(BADGING,CERT,PKG,'xyz')
