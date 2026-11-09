import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path


class BuildContractTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        scripts = self.root / 'scripts'
        scripts.mkdir()
        shutil.copyfile(Path(__file__).resolve().parents[1] / 'scripts/build.sh', scripts / 'build.sh')
        self.tools = self.root / 'sdk/build-tools/test'
        self.tools.mkdir(parents=True)
        self.env = {**os.environ, 'ANDROID_SDK_ROOT': str(self.root / 'sdk'),
                    'JAVA_HOME': str(self.root / 'jdk'), 'MYDV_KEYSTORE': str(self.root / 'test.jks'),
                    'MYDV_KS_PASS': 'synthetic-test-password'}
        self.executable(self.root / 'jdk/bin/java', '#!/bin/sh\nexit 98\n')
        self.executable(self.tools / 'zipalign', '#!/bin/sh\ncp "$4" "$5"\n')
        (self.tools / 'apksigner').write_text('not executable')

    def executable(self, path, text):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        path.chmod(0o755)

    def run_build(self):
        return subprocess.run(['/bin/bash', str(self.root / 'scripts/build.sh')],
                              env=self.env, capture_output=True, text=True)

    def test_missing_executable_signer_fails_before_compile(self):
        result = self.run_build()
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn('apksigner not found', result.stdout)
        self.assertNotIn('Compiling', result.stdout)
        self.assertNotIn('Build Complete', result.stdout)
        self.assertFalse((self.root / 'dist').exists())

    def test_signature_verification_failure_keeps_previous_output(self):
        self.executable(self.tools / 'apksigner', '#!/bin/sh\nif [ "$1" = verify ]; then exit 7; fi\nexit 0\n')
        (self.root / 'test.jks').touch()
        (self.root / 'build').mkdir()
        (self.root / 'dist').mkdir()
        (self.root / 'build/unaligned.apk').write_bytes(b'new-unsigned-fixture')
        output = self.root / 'dist/myDV-v1.0.5-mod2.apk'
        output.write_bytes(b'previous-release')
        # Run the actual publication stage; no real signing keys are read.
        source = (self.root / 'scripts/build.sh').read_text()
        stage = source[source.index('SIGNED_APK='):]
        env = {**self.env, 'BUILD_DIR': str(self.root / 'build'), 'OUTPUT_APK': str(output),
               'ZIPALIGN': str(self.tools / 'zipalign'), 'APKSIGNER': str(self.tools / 'apksigner'),
               'KEYSTORE': str(self.root / 'test.jks'), 'KS_PASS': 'synthetic-test-password'}
        result = subprocess.run(['/bin/bash', '-e', '-c', stage], env=env, capture_output=True, text=True)
        self.assertEqual(result.returncode, 7, result.stdout + result.stderr)
        self.assertEqual(output.read_bytes(), b'previous-release')
        self.assertNotIn('Build Complete', result.stdout)
        self.executable(self.tools / 'apksigner', '#!/bin/sh\nexit 0\n')
        result = subprocess.run(['/bin/bash', '-e', '-c', stage], env=env, capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(output.read_bytes(), b'new-unsigned-fixture')
        self.assertIn('Build Complete', result.stdout)


if __name__ == '__main__':
    unittest.main()
