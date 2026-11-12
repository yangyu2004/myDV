import hashlib
import os
import shutil
import struct
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
APKTOOL_SHA256 = 'c0350abbab5314248dfe2ee0c907def4edd14f6faef1f5d372d3d4abd28f0431'


def parse_axml_summary(data: bytes) -> dict:
    """Minimal independent AXML reader for test assertions (no SDK required)."""
    magic, hdr_size, total_size = struct.unpack_from('<HHI', data, 0)
    if magic != 0x0003 or hdr_size != 8 or total_size != len(data):
        raise AssertionError(f'Invalid AXML header: magic={magic:#x}, hdr={hdr_size}, size={total_size}/{len(data)}')

    pos = hdr_size
    strings = []
    res_ids = []
    info = {
        'package': None,
        'versionCode': None,
        'versionName': None,
        'label': None,
        'allowBackup': None,
        'permissions': [],
        'declared_permissions': [],
        'authorities': [],
        'string_pool_aligned': False,
        'strings': strings,
    }

    while pos < len(data):
        ctype, chdr, csize = struct.unpack_from('<HHI', data, pos)
        if csize < chdr or pos + csize > len(data) or csize % 4 != 0:
            raise AssertionError(f'Invalid/unaligned chunk {ctype:#x} at {pos}: size={csize}')
        cbuf = data[pos:pos + csize]
        if ctype == 0x0001:
            info['string_pool_aligned'] = (csize % 4 == 0)
            scount, style_count, flags, strings_start, _ = struct.unpack_from('<IIIII', cbuf, 8)
            assert style_count == 0 and (flags & 0x100) == 0
            offsets = [struct.unpack_from('<I', cbuf, chdr + 4 * i)[0] for i in range(scount)]
            for off in offsets:
                p = strings_start + off
                u16_len = struct.unpack_from('<H', cbuf, p)[0]
                if u16_len & 0x8000:
                    lo = struct.unpack_from('<H', cbuf, p + 2)[0]
                    u16_len = ((u16_len & 0x7FFF) << 16) | lo
                    p += 4
                else:
                    p += 2
                strings.append(cbuf[p:p + u16_len * 2].decode('utf-16-le'))
        elif ctype == 0x0180:
            res_ids = [struct.unpack_from('<I', cbuf, chdr + 4 * i)[0] for i in range((csize - chdr) // 4)]
        elif ctype == 0x0102:
            _, _, _, name_idx, attr_start, attr_size, attr_count = struct.unpack_from('<IIiiHHH', cbuf, 8)
            ename = strings[name_idx] if 0 <= name_idx < len(strings) else ''
            abase = 16 + attr_start
            for a in range(attr_count):
                _, aname, araw, _, _, atype, adata = struct.unpack_from('<iiiHBBI', cbuf, abase + a * attr_size)
                rid = res_ids[aname] if 0 <= aname < len(res_ids) else 0
                aname_str = strings[aname] if 0 <= aname < len(strings) else ''
                if ename == 'manifest' and rid == 0x0101021B:
                    assert atype == 0x10
                    info['versionCode'] = adata
                elif ename == 'manifest' and rid == 0x0101021C:
                    assert atype == 0x03
                    info['versionName'] = strings[adata]
                    if araw >= 0:
                        assert strings[araw] == strings[adata]
                elif ename == 'manifest' and rid == 0 and aname_str == 'package':
                    assert atype == 0x03
                    info['package'] = strings[adata]
                elif ename == 'application' and rid == 0x01010280:
                    assert atype == 0x12
                    info['allowBackup'] = (adata != 0)
                elif ename == 'application' and rid == 0x01010001 and atype == 0x03:
                    info['label'] = strings[adata]
                elif ename == 'uses-permission' and rid == 0x01010003 and atype == 0x03:
                    info['permissions'].append(strings[adata])
                elif ename == 'permission' and rid == 0x01010003 and atype == 0x03:
                    info['declared_permissions'].append(strings[adata])
                elif ename == 'provider' and rid == 0x01010018 and atype == 0x03:
                    info['authorities'].append(strings[adata])
        pos += csize

    return info


def build_legacy_manifest_fixture(base_manifest: bytes) -> bytes:
    """Construct a pre-hardening AXML fixture with versionCode=100, versionName='1.0.5-mod2',
    allowBackup=true, and <uses-permission android:name='android.permission.REQUEST_INSTALL_PACKAGES'/>."""
    buf = bytearray(base_manifest)
    pos = 8
    strings = []
    res_ids = []
    sp_chunk = None
    chunks = []
    while pos < len(buf):
        ctype, chdr, csize = struct.unpack_from('<HHI', buf, pos)
        cbuf = bytearray(buf[pos:pos + csize])
        if ctype == 0x0001:
            sp_chunk = [ctype, chdr, cbuf]
            scount, _, flags, strings_start, _ = struct.unpack_from('<IIIII', cbuf, 8)
            offsets = [struct.unpack_from('<I', cbuf, chdr + 4 * i)[0] for i in range(scount)]
            for off in offsets:
                p = strings_start + off
                u16_len = struct.unpack_from('<H', cbuf, p)[0]
                strings.append(cbuf[p + 2:p + 2 + u16_len * 2].decode('utf-16-le'))
        elif ctype == 0x0180:
            res_ids = [struct.unpack_from('<I', cbuf, chdr + 4 * i)[0] for i in range((csize - chdr) // 4)]
        chunks.append([ctype, chdr, cbuf])
        pos += csize

    name_attr_idx = res_ids.index(0x01010003)
    uses_perm_str_idx = strings.index('uses-permission')
    android_ns_idx = strings.index('http://schemas.android.com/apk/res/android')
    perm_str_idx = len(strings)
    strings.append('android.permission.REQUEST_INSTALL_PACKAGES')
    old_vname_idx = len(strings)
    strings.append('1.0.5-mod2')

    # Rebuild string pool
    sp_hdr = sp_chunk[1]
    encoded = [struct.pack('<H', len(s)) + s.encode('utf-16-le') + b'\x00\x00' for s in strings]
    pool = bytearray(struct.pack('<HHIIIIII', 0x0001, sp_hdr, 0, len(strings), 0, 0, sp_hdr + 4 * len(strings), 0))
    cur = 0
    for ent in encoded:
        pool += struct.pack('<I', cur)
        cur += len(ent)
    for ent in encoded:
        pool += ent
    while len(pool) % 4 != 0:
        pool += b'\x00'
    struct.pack_into('<I', pool, 4, len(pool))
    chunks[0][2] = pool

    # Mutate manifest/application and inject REQUEST_INSTALL_PACKAGES element right after <manifest>
    out_chunks = []
    for ctype, chdr, cbuf in chunks:
        if ctype == 0x0102:
            _, _, _, name_idx, attr_start, attr_size, attr_count = struct.unpack_from('<IIiiHHH', cbuf, 8)
            ename = strings[name_idx]
            abase = 16 + attr_start
            if ename == 'manifest':
                for a in range(attr_count):
                    aoff = abase + a * attr_size
                    ans, aname, _, _, _, _, _ = struct.unpack_from('<iiiHBBI', cbuf, aoff)
                    rid = res_ids[aname] if 0 <= aname < len(res_ids) else 0
                    if rid == 0x0101021B:
                        struct.pack_into('<iiiHBBI', cbuf, aoff, ans, aname, -1, 8, 0, 0x10, 100)
                    elif rid == 0x0101021C:
                        struct.pack_into('<iiiHBBI', cbuf, aoff, ans, aname, old_vname_idx, 8, 0, 0x03, old_vname_idx)
                out_chunks.append([ctype, chdr, cbuf])
                start_perm = struct.pack(
                    '<HHIIIiiHHHHHHiiiHBBI',
                    0x0102, 16, 56, 5, 0xFFFFFFFF, -1, uses_perm_str_idx, 20, 20, 1, 0, 0, 0,
                    android_ns_idx, name_attr_idx, perm_str_idx, 8, 0, 0x03, perm_str_idx,
                )
                end_perm = struct.pack('<HHIIIii', 0x0103, 16, 24, 5, 0xFFFFFFFF, -1, uses_perm_str_idx)
                out_chunks.append([0x0102, 16, bytearray(start_perm)])
                out_chunks.append([0x0103, 16, bytearray(end_perm)])
                continue
            elif ename == 'application':
                for a in range(attr_count):
                    aoff = abase + a * attr_size
                    ans, aname, _, _, _, _, _ = struct.unpack_from('<iiiHBBI', cbuf, aoff)
                    rid = res_ids[aname] if 0 <= aname < len(res_ids) else 0
                    if rid == 0x01010280:
                        struct.pack_into('<iiiHBBI', cbuf, aoff, ans, aname, -1, 8, 0, 0x12, 0xFFFFFFFF)
        out_chunks.append([ctype, chdr, cbuf])

    res = bytearray(struct.pack('<HHI', 0x0003, 8, 8 + sum(len(c[2]) for c in out_chunks)))
    for _, _, cbuf in out_chunks:
        res += cbuf
    return bytes(res)


class BuildContractTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.setup_project_at(self.root)

    def setup_project_at(self, project_root: Path):
        scripts = project_root / 'scripts'
        scripts.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(REPO_ROOT / 'scripts/build.sh', scripts / 'build.sh')
        shutil.copyfile(REPO_ROOT / 'scripts/emulator_test.sh', scripts / 'emulator_test.sh')
        self.tools = project_root / 'sdk/build-tools/test'
        self.tools.mkdir(parents=True, exist_ok=True)
        self.cache_dir = project_root / 'cache'
        self.env = {
            **os.environ,
            'ANDROID_SDK_ROOT': str(project_root / 'sdk'),
            'JAVA_HOME': str(project_root / 'jdk'),
            'MYDV_KEYSTORE': str(project_root / 'test.jks'),
            'MYDV_KS_PASS': 'synthetic-test-password',
            'MYDV_CACHE_DIR': str(self.cache_dir),
        }
        self.executable(project_root / 'jdk/bin/java', '#!/bin/sh\nexit 98\n')
        self.executable(self.tools / 'zipalign', '#!/bin/sh\ncp "$4" "$5"\n')
        (self.tools / 'apksigner').write_text('not executable')

    def executable(self, path: Path, text: str):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        path.chmod(0o755)

    def run_build(self, project_root: Path | None = None, extra_env: dict | None = None):
        target_root = project_root or self.root
        env = {**self.env, **(extra_env or {})}
        return subprocess.run(
            ['/bin/bash', str(target_root / 'scripts/build.sh')],
            env=env,
            capture_output=True,
            text=True,
        )

    def test_repo_root_manifest_is_hardened_and_aligned(self):
        manifest_bytes = (REPO_ROOT / 'AndroidManifest.xml').read_bytes()
        info = parse_axml_summary(manifest_bytes)
        self.assertTrue(info['string_pool_aligned'])
        self.assertEqual(info['package'], 'com.github.mytv.dv.v2')
        self.assertEqual(info['label'], 'myDV v2')
        self.assertEqual(info['versionCode'], 220)
        self.assertEqual(info['versionName'], '2.2')
        self.assertFalse(info['allowBackup'])
        self.assertEqual(info['declared_permissions'], ['com.github.mytv.dv.v2.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'])
        self.assertIn('com.github.mytv.dv.v2.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION', info['permissions'])
        self.assertCountEqual(
            info['authorities'],
            ['com.github.mytv.dv.v2.fileprovider', 'com.github.mytv.dv.v2.androidx-startup'],
        )
        self.assertNotIn('android.permission.REQUEST_INSTALL_PACKAGES', info['permissions'])
        self.assertNotIn(b'REQUEST_INSTALL_PACKAGES', manifest_bytes)
        self.assertNotIn('REQUEST_INSTALL_PACKAGES'.encode('utf-16-le'), manifest_bytes)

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
        output = self.root / 'dist/myDV-v2.1.apk'
        output.write_bytes(b'previous-release')
        # Run the actual publication stage; no real signing keys are read.
        source = (self.root / 'scripts/build.sh').read_text()
        stage = source[source.index('SIGNED_APK='):]
        env = {
            **self.env,
            'BUILD_DIR': str(self.root / 'build'),
            'OUTPUT_APK': str(output),
            'ZIPALIGN': str(self.tools / 'zipalign'),
            'APKSIGNER': str(self.tools / 'apksigner'),
            'KEYSTORE': str(self.root / 'test.jks'),
            'KS_PASS': 'synthetic-test-password',
        }
        result = subprocess.run(['/bin/bash', '-e', '-c', stage], env=env, capture_output=True, text=True)
        self.assertEqual(result.returncode, 7, result.stdout + result.stderr)
        self.assertEqual(output.read_bytes(), b'previous-release')
        self.assertNotIn('Build Complete', result.stdout)
        self.executable(self.tools / 'apksigner', '#!/bin/sh\nexit 0\n')
        result = subprocess.run(['/bin/bash', '-e', '-c', stage], env=env, capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(output.read_bytes(), b'new-unsigned-fixture')
        self.assertIn('Build Complete', result.stdout)

    def test_corrupt_apktool_cache_and_bad_download_fail_closed(self):
        self.executable(self.tools / 'apksigner', '#!/bin/sh\nexit 0\n')
        self.cache_dir.mkdir(parents=True, exist_ok=True)
        (self.cache_dir / 'apktool_2.10.0.jar').write_text('<html>502 Bad Gateway</html>')

        fake_bin = self.root / 'fake_bin'
        # Stub curl returning HTML error page with status 0, and stub shasum rejecting both /tmp and curl output
        self.executable(fake_bin / 'curl', '#!/bin/sh\nfor last; do :; done\nprintf "<html>bad</html>" > "$last"\nexit 0\n')
        self.executable(fake_bin / 'shasum', '#!/bin/sh\nprintf "0000000000000000000000000000000000000000000000000000000000000000  %s\\n" "$3"\n')

        env = {'PATH': f"{fake_bin}:{self.env['PATH']}"}
        result = self.run_build(extra_env=env)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('SHA-256 verification failed', result.stdout + result.stderr)
        self.assertFalse((self.cache_dir / 'apktool_2.10.0.jar').exists())

    def test_end_to_end_patching_long_version_multidex_and_quoted_space_paths(self):
        tricky_root = self.root / "dir with 'single-quote' and $space"
        self.setup_project_at(tricky_root)
        self.executable(self.tools / 'apksigner', '#!/bin/sh\nexit 0\n')
        (tricky_root / 'test.jks').write_bytes(b'synthetic-keystore')

        # Rewrite VERSION_CODE and a >10-char VERSION_NAME in the isolated copy of build.sh
        long_vname = '2.2.0-rc1-longversion-2026'
        self.assertGreater(len(long_vname), 10)
        bsh_path = tricky_root / 'scripts/build.sh'
        bsh_text = bsh_path.read_text()
        bsh_text = bsh_text.replace('VERSION_CODE=220', 'VERSION_CODE=345', 1)
        bsh_text = bsh_text.replace('VERSION_NAME="2.2"', f'VERSION_NAME="{long_vname}"', 1)

        # Pre-populate verified apktool jar in isolated MYDV_CACHE_DIR using synthetic jar + matching hash
        synthetic_jar_bytes = b'synthetic-apktool-2.10.0-jar'
        synthetic_sha = hashlib.sha256(synthetic_jar_bytes).hexdigest()
        bsh_text = bsh_text.replace(APKTOOL_SHA256, synthetic_sha, 1)
        bsh_path.write_text(bsh_text)
        self.cache_dir.mkdir(parents=True, exist_ok=True)
        (self.cache_dir / 'apktool_2.10.0.jar').write_bytes(synthetic_jar_bytes)

        # Prepare legacy unhardened manifest fixture + multi-DEX compiled.apk generator in fake java
        legacy_manifest = build_legacy_manifest_fixture((REPO_ROOT / 'AndroidManifest.xml').read_bytes())
        pre_info = parse_axml_summary(legacy_manifest)
        self.assertEqual(pre_info['versionCode'], 100)
        self.assertEqual(pre_info['versionName'], '1.0.5-mod2')
        self.assertTrue(pre_info['allowBackup'])
        self.assertIn('android.permission.REQUEST_INSTALL_PACKAGES', pre_info['permissions'])

        fixture_compiled = self.root / 'fixture_compiled.apk'
        with zipfile.ZipFile(fixture_compiled, 'w') as zf:
            zf.writestr('AndroidManifest.xml', legacy_manifest)
            zf.writestr('classes.dex', b'NEW_COMPILED_CLASSES_1')
            zf.writestr('classes2.dex', b'NEW_COMPILED_CLASSES_2')

        self.executable(
            tricky_root / 'jdk/bin/java',
            f'#!/bin/sh\n# args: -jar <apktool> b <dir> -o <out>\ncp "{fixture_compiled}" "$6"\n',
        )

        # Prepare base/base.apk containing stale classes.dex, stale classes2.dex, old CERT.SF/RSA, and resources.arsc
        base_dir = tricky_root / 'base'
        base_dir.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(base_dir / 'base.apk', 'w') as zf:
            zf.writestr('AndroidManifest.xml', legacy_manifest)
            zf.writestr('classes.dex', b'STALE_BASE_CLASSES_1')
            zf.writestr('classes2.dex', b'STALE_BASE_CLASSES_2')
            zf.writestr('resources.arsc', b'RAW_ARSC_TABLE', compress_type=zipfile.ZIP_STORED)
            zf.writestr('META-INF/MANIFEST.MF', b'OLD_MANIFEST')
            zf.writestr('META-INF/CERT.SF', b'OLD_CERT_SF')
            zf.writestr('META-INF/CERT.RSA', b'OLD_CERT_RSA')
            zf.writestr('META-INF/androidx.core_core.version', b'1.13.0')

        result = self.run_build(project_root=tricky_root)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

        out_apk = tricky_root / f'dist/myDV-v{long_vname}.apk'
        self.assertTrue(out_apk.exists())

        with zipfile.ZipFile(out_apk, 'r') as zf:
            names = set(zf.namelist())
            self.assertIn('classes.dex', names)
            self.assertIn('classes2.dex', names)
            self.assertEqual(zf.read('classes.dex'), b'NEW_COMPILED_CLASSES_1')
            self.assertEqual(zf.read('classes2.dex'), b'NEW_COMPILED_CLASSES_2')
            self.assertEqual(zf.getinfo('resources.arsc').compress_type, zipfile.ZIP_STORED)
            self.assertNotIn('META-INF/MANIFEST.MF', names)
            self.assertNotIn('META-INF/CERT.SF', names)
            self.assertNotIn('META-INF/CERT.RSA', names)
            self.assertIn('META-INF/androidx.core_core.version', names)

            patched_manifest = zf.read('AndroidManifest.xml')
            post_info = parse_axml_summary(patched_manifest)
            self.assertTrue(post_info['string_pool_aligned'])
            self.assertEqual(post_info['package'], 'com.github.mytv.dv.v2')
            self.assertEqual(post_info['label'], 'myDV v2')
            self.assertEqual(post_info['versionCode'], 345)
            self.assertEqual(post_info['versionName'], long_vname)
            self.assertFalse(post_info['allowBackup'])
            self.assertEqual(post_info['declared_permissions'], ['com.github.mytv.dv.v2.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'])
            self.assertCountEqual(
                post_info['authorities'],
                ['com.github.mytv.dv.v2.fileprovider', 'com.github.mytv.dv.v2.androidx-startup'],
            )
            self.assertNotIn('android.permission.REQUEST_INSTALL_PACKAGES', post_info['permissions'])
            self.assertNotIn(b'REQUEST_INSTALL_PACKAGES', patched_manifest)
            self.assertNotIn('REQUEST_INSTALL_PACKAGES'.encode('utf-16-le'), patched_manifest)


class EmulatorSmokeScriptTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        (self.root / 'scripts').mkdir()
        (self.root / 'dist').mkdir()
        shutil.copyfile(REPO_ROOT / 'scripts/emulator_test.sh', self.root / 'scripts/emulator_test.sh')
        (self.root / 'dist/myDV-v2.2.apk').write_bytes(b'synthetic-apk')
        self.out_dir = self.root / 'emu_out'
        self.out_dir.mkdir()
        (self.out_dir / 'stale_previous.png').write_bytes(b'stale')
        self.state_file = self.root / 'key_count.txt'
        self.state_file.write_text('0')
        self.log_calls = self.root / 'adb_calls.log'
        self.sdk = self.root / 'sdk'

    def write_mock_adb(self, mode: str):
        adb_script = f"""#!/bin/sh
echo "$*" >> "{self.log_calls}"
# Strip "-s <serial>" prefix
if [ "$1" = "-s" ]; then
    shift 2
fi
case "$1 $2" in
    "logcat -c")
        exit 0
        ;;
    "install -r"|"install --no-incremental")
        exit 0
        ;;
    "shell am")
        exit 0
        ;;
    "exec-out screencap")
        printf "\\211PNG\\r\\n\\032\\n"
        exit 0
        ;;
    "shell input")
        c=$(cat "{self.state_file}")
        c=$((c + 1))
        printf "%s" "$c" > "{self.state_file}"
        exit 0
        ;;
    "shell pidof")
        c=$(cat "{self.state_file}")
        if [ "{mode}" = "die_on_right" ] && [ "$c" -ge 3 ]; then
            exit 1
        fi
        if [ "{mode}" = "respawn_on_menu" ] && [ "$c" -ge 1 ]; then
            echo "9999"
            exit 0
        fi
        echo "4242"
        exit 0
        ;;
    "logcat -d")
        if [ "$3" = "-b" ] && [ "$4" = "crash" ]; then
            c=$(cat "{self.state_file}")
            if [ "{mode}" = "crash_buffer_hit" ] && [ "$c" -ge 2 ]; then
                echo "E AndroidRuntime: Process: com.github.mytv.dv.v2, PID: 4242"
                echo "E AndroidRuntime: java.lang.VerifyError: synthetic failure"
            fi
        elif [ "$3" = "-s" ] && [ "$4" = "myDV_CRASH" ]; then
            c=$(cat "{self.state_file}")
            if [ "{mode}" = "mydv_crash_tag_hit" ] && [ "$c" -ge 6 ]; then
                echo "E myDV_CRASH: === 应用崩溃 ==="
                echo "E myDV_CRASH: java.lang.ClassCastException: synthetic arity failure"
            fi
        fi
        exit 0
        ;;
esac
exit 0
"""
        adb_path = self.sdk / 'platform-tools/adb'
        adb_path.parent.mkdir(parents=True, exist_ok=True)
        adb_path.write_text(adb_script)
        adb_path.chmod(0o755)

    def run_smoke(self, mode: str):
        self.state_file.write_text('0')
        self.log_calls.unlink(missing_ok=True)
        (self.out_dir / 'stale_previous.png').write_bytes(b'stale')
        self.write_mock_adb(mode)
        env = {
            **os.environ,
            'ANDROID_SDK_ROOT': str(self.sdk),
            'MYDV_EMU_OUT': str(self.out_dir),
            'MYDV_BOOT_WAIT': '0',
            'MYDV_KEY_WAIT': '0',
        }
        return subprocess.run(
            ['/bin/bash', str(self.root / 'scripts/emulator_test.sh')],
            env=env,
            capture_output=True,
            text=True,
        )

    def test_clean_run_clears_stale_artifacts_and_passes(self):
        res = self.run_smoke('ok')
        self.assertEqual(res.returncode, 0, res.stdout + res.stderr)
        self.assertFalse((self.out_dir / 'stale_previous.png').exists())
        for expected in (
            '01_launch.png',
            '02_menu.png',
            '03_down.png',
            '04_feed_focus.png',
            '05_live_tab.png',
            '06_search_tab.png',
            '07_user_tab.png',
            '08_settings_tab.png',
        ):
            self.assertTrue((self.out_dir / expected).exists(), expected)
        calls = self.log_calls.read_text()
        self.assertIn('logcat -c', calls)
        self.assertIn('shell am start -n com.github.mytv.dv.v2/com.github.mytv.dv.MainActivity', calls)
        self.assertGreaterEqual(calls.count('shell pidof com.github.mytv.dv.v2'), 9)
        self.assertGreaterEqual(calls.count('logcat -d -b crash'), 8)
        self.assertGreaterEqual(calls.count('logcat -d -s myDV_CRASH'), 8)

    def test_fails_when_process_dies_after_navigation_key(self):
        res = self.run_smoke('die_on_right')
        self.assertNotEqual(res.returncode, 0)
        self.assertIn('04_feed_focus', res.stderr)

    def test_fails_when_process_restarts_with_different_pid(self):
        res = self.run_smoke('respawn_on_menu')
        self.assertNotEqual(res.returncode, 0)
        self.assertIn('expected PID=4242, actual PID=9999', res.stderr)

    def test_fails_when_crash_buffer_contains_package_exception(self):
        res = self.run_smoke('crash_buffer_hit')
        self.assertNotEqual(res.returncode, 0)
        self.assertIn('com.github.mytv.dv', res.stderr)

    def test_fails_when_mydv_crash_handler_logs_exception(self):
        res = self.run_smoke('mydv_crash_tag_hit')
        self.assertNotEqual(res.returncode, 0)
        self.assertIn('myDV_CRASH', res.stderr)


if __name__ == '__main__':
    unittest.main()
