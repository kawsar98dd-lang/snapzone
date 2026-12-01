import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]

class AndroidSdkPreflightTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.sdk = self.root / 'sdk'
        self.bin = self.root / 'bin'
        self.bin.mkdir()
        self.executable(self.bin / 'sdkmanager')
        platform = self.sdk / 'platforms/android-35'
        platform.mkdir(parents=True)
        (platform / 'android.jar').write_bytes(b'fixture')
        tools = self.sdk / 'build-tools/35.0.0'
        tools.mkdir(parents=True)
        for tool in ('aapt', 'apksigner', 'zipalign'):
            self.executable(tools / tool)
        self.env = dict(os.environ, PATH=f'{self.bin}:/usr/bin:/bin', ANDROID_HOME=str(self.sdk), ANDROID_SDK_ROOT=str(self.sdk), GITHUB_ENV=str(self.root/'github-env'))

    def executable(self, path):
        path.write_text('#!/bin/sh\necho fixture\n')
        path.chmod(0o755)

    def run_check(self):
        return subprocess.run(['/bin/bash',str(ROOT/'scripts/verify_android_sdk.sh')],env=self.env,capture_output=True,text=True)

    def test_complete_sdk(self):
        p = self.run_check()
        self.assertEqual(p.returncode,0,p.stderr)
        self.assertIn(f'ANDROID_HOME={self.sdk}',(self.root/'github-env').read_text())

    def test_missing_sdkmanager(self):
        (self.bin/'sdkmanager').unlink()
        p = self.run_check()
        self.assertNotEqual(p.returncode,0)
        self.assertIn('sdkmanager not on PATH',p.stderr)

    def test_missing_platform(self):
        (self.sdk/'platforms/android-35/android.jar').unlink()
        self.assertIn('platforms;android-35 not installed',self.run_check().stderr)

    def test_missing_build_tool(self):
        (self.sdk/'build-tools/35.0.0/apksigner').unlink()
        self.assertIn('missing apksigner',self.run_check().stderr)

    def test_conflicting_sdk_roots(self):
        self.env['ANDROID_SDK_ROOT']=str(self.root)
        self.assertIn('disagree',self.run_check().stderr)

    def test_alternate_root(self):
        del self.env['ANDROID_HOME']
        self.assertEqual(self.run_check().returncode,0)

    def test_all_android_workflows_setup_before_gradle(self):
        for name in ('ci.yml','apk-signing.yml','release-acceptance.yml'):
            source = (ROOT/'.github/workflows'/name).read_text()
            self.assertLess(source.index('android-actions/setup-android@v4'),source.index('scripts/verify_android_sdk.sh'))
            self.assertLess(source.index('scripts/verify_android_sdk.sh'),source.index('gradle/actions/setup-gradle@v4'))
            self.assertIn('platform-tools platforms;android-35 build-tools;35.0.0',source)
