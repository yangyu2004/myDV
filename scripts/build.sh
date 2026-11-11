#!/bin/bash
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# 独立共存发布版：默认使用独立 applicationId (com.github.mytv.dv.v2) 与桌面名 (myDV v2)，不覆盖旧版 com.github.mytv.dv
VERSION_CODE=220
VERSION_NAME="2.2"
APP_ID="${MYDV_APP_ID:-com.github.mytv.dv.v2}"
APP_LABEL="${MYDV_APP_LABEL:-myDV v2}"
echo "=== Building ${APP_LABEL} v${VERSION_NAME} (pkg=${APP_ID}, 基于 v1.0.5 经典版二开) ==="
echo "Project root: $DIR"

# 1. 查找 Java 环境
if [ -z "${JAVA_HOME:-}" ]; then
    if [ -d "/opt/homebrew/Cellar/openjdk@17" ]; then
        _jdk_latest=$(find "/opt/homebrew/Cellar/openjdk@17" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -n 1 || true)
        if [ -n "$_jdk_latest" ]; then
            JAVA_HOME="$_jdk_latest/libexec/openjdk.jdk/Contents/Home"
        fi
    elif [ -d "/opt/homebrew/opt/openjdk@17" ]; then
        JAVA_HOME="/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
    fi
fi

if [ -n "${JAVA_HOME:-}" ]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi

if ! command -v java >/dev/null 2>&1; then
    echo "Error: java not found. Please install Java 17+ or set JAVA_HOME."
    exit 1
fi

# 2. 查找 Android 构建工具 (zipalign, apksigner)：优先 ANDROID_SDK_ROOT / ANDROID_HOME，再试常见路径
ZIPALIGN=""
APKSIGNER=""
SDK_CANDIDATES=("${ANDROID_SDK_ROOT:-}" "${ANDROID_HOME:-}" "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" "$HOME/android-sdk")
for _sdk in "${SDK_CANDIDATES[@]}"; do
    if [ -n "$_sdk" ] && [ -d "$_sdk/build-tools" ]; then
        _bt=$(find "$_sdk/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -n 1 || true)
        if [ -n "$_bt" ] && [ -f "$_bt/zipalign" ]; then
            ZIPALIGN="$_bt/zipalign"
            APKSIGNER="$_bt/apksigner"
            break
        fi
    fi
done

if [ -z "$ZIPALIGN" ] || [ ! -f "$ZIPALIGN" ]; then
    ZIPALIGN=$(command -v zipalign || true)
fi
if [ -z "$APKSIGNER" ] || [ ! -f "$APKSIGNER" ]; then
    APKSIGNER=$(command -v apksigner || true)
fi

if [ -z "$APKSIGNER" ] || [ ! -x "$APKSIGNER" ]; then
    echo "Error: executable apksigner not found. Install Android SDK Build-Tools or set ANDROID_SDK_ROOT."
    exit 1
fi
if [ -z "$ZIPALIGN" ] || [ ! -x "$ZIPALIGN" ]; then
    echo "Error: executable zipalign not found. Install Android SDK Build-Tools or set ANDROID_SDK_ROOT."
    exit 1
fi

# 3. 准备 apktool（迁离全局可写 /tmp，带官方 SHA-256 强制校验）
APKTOOL_VERSION="2.10.0"
APKTOOL_SHA256="c0350abbab5314248dfe2ee0c907def4edd14f6faef1f5d372d3d4abd28f0431"
APKTOOL_CACHE_DIR="${MYDV_CACHE_DIR:-${XDG_CACHE_HOME:-$HOME/.cache}/mydv}"
APKTOOL_JAR="$APKTOOL_CACHE_DIR/apktool_${APKTOOL_VERSION}.jar"

verify_apktool_sha256() {
    local target="$1"
    [ -f "$target" ] || return 1
    local actual
    actual=$(shasum -a 256 "$target" | awk '{print $1}')
    [ "$actual" = "$APKTOOL_SHA256" ]
}

if ! verify_apktool_sha256 "$APKTOOL_JAR"; then
    mkdir -p "$APKTOOL_CACHE_DIR"
    chmod 0700 "$APKTOOL_CACHE_DIR" 2>/dev/null || true
    rm -f "$APKTOOL_JAR"
    _tmp_jar=$(mktemp "$APKTOOL_CACHE_DIR/apktool.XXXXXX")
    if [ -f "/tmp/apktool.jar" ]; then
        cp -f "/tmp/apktool.jar" "$_tmp_jar" 2>/dev/null || true
    fi
    if verify_apktool_sha256 "$_tmp_jar"; then
        echo "Migrated verified apktool ${APKTOOL_VERSION} into $APKTOOL_JAR"
        mv -f "$_tmp_jar" "$APKTOOL_JAR"
    else
        rm -f "$_tmp_jar"
        echo "Downloading apktool ${APKTOOL_VERSION}..."
        curl -fSL --retry 2 "https://github.com/iBotPeaches/Apktool/releases/download/v${APKTOOL_VERSION}/apktool_${APKTOOL_VERSION}.jar" -o "$_tmp_jar" || {
            rm -f "$_tmp_jar"
            echo "Error: failed to download apktool ${APKTOOL_VERSION}."
            exit 1
        }
        if ! verify_apktool_sha256 "$_tmp_jar"; then
            rm -f "$_tmp_jar"
            echo "Error: apktool_${APKTOOL_VERSION}.jar SHA-256 verification failed."
            exit 1
        fi
        mv -f "$_tmp_jar" "$APKTOOL_JAR"
    fi
fi

BUILD_DIR="$DIR/build"
DIST_DIR="$DIR/dist"
mkdir -p "$BUILD_DIR" "$DIST_DIR"

echo "-> Compiling Smali to DEX..."
java -jar "$APKTOOL_JAR" b "$DIR" -o "$BUILD_DIR/compiled.apk"

echo "-> Patching base APK with compiled classes*.dex and hardened Manifest..."
if [ ! -f "$DIR/base/base.apk" ]; then
    echo "Error: base/base.apk 不存在。请从原项目 Release 下载原版 myDV_v1.0.5 APK 并放置到 base/base.apk（该文件不入库）。"
    exit 1
fi
rm -f "$BUILD_DIR"/classes*.dex
cp "$DIR/base/base.apk" "$BUILD_DIR/unaligned.apk"

# 从 compiled.apk 提取全部 classes*.dex 与二进制 AndroidManifest.xml，安全重写 StringPool / 独立包名 / Provider / 权限后回填
python3 - "$BUILD_DIR" "$VERSION_CODE" "$VERSION_NAME" "$APP_ID" "$APP_LABEL" <<'PY'
import io
import os
import re
import struct
import sys
import zipfile

build_dir = sys.argv[1]
version_code = int(sys.argv[2])
version_name = sys.argv[3]
target_pkg = sys.argv[4]
target_label = sys.argv[5]

ORIG_PKG = "com.github.mytv.dv"
RES_LABEL = 0x01010001
RES_NAME = 0x01010003
RES_AUTHORITIES = 0x01010018
RES_VERSION_CODE = 0x0101021B
RES_VERSION_NAME = 0x0101021C
RES_ALLOW_BACKUP = 0x01010280
DROP_PERMISSION = "android.permission.REQUEST_INSTALL_PACKAGES"


def encode_utf16_entry(text: str) -> bytes:
    raw = text.encode("utf-16-le")
    u16_len = len(raw) // 2
    if u16_len < 0x8000:
        header = struct.pack("<H", u16_len)
    else:
        header = struct.pack("<HH", 0x8000 | (u16_len >> 16), u16_len & 0xFFFF)
    return header + raw + b"\x00\x00"


def patch_axml(data: bytes, target_code: int, target_name: str, pkg_name: str, app_label: str) -> bytes:
    if len(data) < 8:
        sys.exit("Error: AndroidManifest.xml 长度异常")
    magic, hdr_size, _ = struct.unpack_from("<HHI", data, 0)
    if magic != 0x0003 or hdr_size != 8:
        sys.exit("Error: AndroidManifest.xml 非合法二进制 AXML")

    chunks = []
    pos = hdr_size
    while pos < len(data):
        if pos + 8 > len(data):
            sys.exit("Error: AXML chunk 头截断")
        ctype, chdr, csize = struct.unpack_from("<HHI", data, pos)
        if csize < chdr or pos + csize > len(data):
            sys.exit("Error: AXML chunk 长度越界")
        chunks.append([ctype, chdr, bytearray(data[pos:pos + csize])])
        pos += csize

    sp_idx = next((i for i, c in enumerate(chunks) if c[0] == 0x0001), None)
    rm_idx = next((i for i, c in enumerate(chunks) if c[0] == 0x0180), None)
    if sp_idx is None or rm_idx is None:
        sys.exit("Error: AXML 缺少 StringPool 或 ResourceMap")

    sp_buf = chunks[sp_idx][2]
    sp_hdr = chunks[sp_idx][1]
    scount, style_count, flags, strings_start, _ = struct.unpack_from("<IIIII", sp_buf, 8)
    if style_count != 0 or (flags & 0x100) != 0:
        sys.exit("Error: 不支持带样式或 UTF-8 模式的 AXML StringPool")

    offsets = [struct.unpack_from("<I", sp_buf, sp_hdr + 4 * i)[0] for i in range(scount)]
    strings = []
    for off in offsets:
        p = strings_start + off
        u16_len = struct.unpack_from("<H", sp_buf, p)[0]
        if u16_len & 0x8000:
            lo = struct.unpack_from("<H", sp_buf, p + 2)[0]
            u16_len = ((u16_len & 0x7FFF) << 16) | lo
            p += 4
        else:
            p += 2
        strings.append(sp_buf[p:p + u16_len * 2].decode("utf-16-le"))

    rm_buf = chunks[rm_idx][2]
    rm_hdr = chunks[rm_idx][1]
    res_ids = [
        struct.unpack_from("<I", rm_buf, rm_hdr + 4 * i)[0]
        for i in range((len(rm_buf) - rm_hdr) // 4)
    ]

    def res_id_of(idx: int) -> int:
        return res_ids[idx] if 0 <= idx < len(res_ids) else 0

    def intern_str(text: str) -> int:
        for idx in range(len(res_ids), len(strings)):
            if strings[idx] == text:
                return idx
        idx = len(strings)
        strings.append(text)
        return idx

    def set_str_attr(cbuf: bytearray, aoff: int, ans: int, aname: int, text: str) -> None:
        sidx = intern_str(text)
        struct.pack_into("<iiiHBBI", cbuf, aoff, ans, aname, sidx, 8, 0, 0x03, sidx)

    def remap_namespaced(val: str) -> str:
        # 优先按固定后缀幂等重写，避免二次构建出现 .v2.v2
        m = re.match(r"^com\.github\.mytv\.dv(?:\.[A-Za-z0-9_]+)*\.(DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION|fileprovider|androidx-startup)$", val)
        if m:
            return f"{pkg_name}.{m.group(1)}"
        if val == ORIG_PKG:
            return pkg_name
        return val

    patched_code = False
    patched_name = False
    patched_pkg = False
    patched_backup = False
    patched_label = False
    filtered_chunks = []
    i = 0

    while i < len(chunks):
        ctype, chdr, cbuf = chunks[i]
        if ctype == 0x0102:
            _, _, _, name_idx, attr_start, attr_size, attr_count = struct.unpack_from("<IIiiHHH", cbuf, 8)
            elem_name = strings[name_idx] if 0 <= name_idx < len(strings) else ""
            attr_base = 16 + attr_start

            if elem_name == "uses-permission":
                should_drop = False
                for a in range(attr_count):
                    _, aname, _, _, _, atype, adata = struct.unpack_from("<iiiHBBI", cbuf, attr_base + a * attr_size)
                    if res_id_of(aname) == RES_NAME and atype == 0x03 and 0 <= adata < len(strings):
                        if strings[adata] == DROP_PERMISSION:
                            should_drop = True
                            break
                if should_drop:
                    if i + 1 >= len(chunks) or chunks[i + 1][0] != 0x0103:
                        sys.exit("Error: uses-permission 节点闭合结构异常")
                    i += 2
                    continue

            if elem_name == "manifest":
                for a in range(attr_count):
                    aoff = attr_base + a * attr_size
                    ans, aname, _, _, _, _, _ = struct.unpack_from("<iiiHBBI", cbuf, aoff)
                    rid = res_id_of(aname)
                    aname_str = strings[aname] if 0 <= aname < len(strings) else ""
                    if rid == RES_VERSION_CODE:
                        struct.pack_into("<iiiHBBI", cbuf, aoff, ans, aname, -1, 8, 0, 0x10, target_code)
                        patched_code = True
                    elif rid == RES_VERSION_NAME:
                        set_str_attr(cbuf, aoff, ans, aname, target_name)
                        patched_name = True
                    elif ans == -1 and aname_str == "package":
                        set_str_attr(cbuf, aoff, ans, aname, pkg_name)
                        patched_pkg = True

            elif elem_name in ("permission", "uses-permission"):
                for a in range(attr_count):
                    aoff = attr_base + a * attr_size
                    ans, aname, _, _, _, atype, adata = struct.unpack_from("<iiiHBBI", cbuf, aoff)
                    if res_id_of(aname) == RES_NAME and atype == 0x03 and 0 <= adata < len(strings):
                        cur = strings[adata]
                        if "DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" in cur:
                            set_str_attr(cbuf, aoff, ans, aname, remap_namespaced(cur))

            elif elem_name == "application":
                for a in range(attr_count):
                    aoff = attr_base + a * attr_size
                    ans, aname, _, _, _, atype, adata = struct.unpack_from("<iiiHBBI", cbuf, aoff)
                    rid = res_id_of(aname)
                    if rid == RES_ALLOW_BACKUP:
                        struct.pack_into("<iiiHBBI", cbuf, aoff, ans, aname, -1, 8, 0, 0x12, 0)
                        patched_backup = True
                    elif rid == RES_LABEL:
                        set_str_attr(cbuf, aoff, ans, aname, app_label)
                        patched_label = True
                    elif rid == RES_NAME and atype == 0x03 and 0 <= adata < len(strings):
                        cur = strings[adata]
                        if cur.startswith("."):
                            set_str_attr(cbuf, aoff, ans, aname, ORIG_PKG + cur)

            elif elem_name in ("activity", "service", "receiver", "provider"):
                for a in range(attr_count):
                    aoff = attr_base + a * attr_size
                    ans, aname, _, _, _, atype, adata = struct.unpack_from("<iiiHBBI", cbuf, aoff)
                    rid = res_id_of(aname)
                    if rid == RES_NAME and atype == 0x03 and 0 <= adata < len(strings):
                        cur = strings[adata]
                        if cur.startswith("."):
                            set_str_attr(cbuf, aoff, ans, aname, ORIG_PKG + cur)
                    elif elem_name == "provider" and rid == RES_AUTHORITIES and atype == 0x03 and 0 <= adata < len(strings):
                        cur = strings[adata]
                        set_str_attr(cbuf, aoff, ans, aname, remap_namespaced(cur))

        filtered_chunks.append([ctype, chdr, cbuf])
        i += 1

    if not (patched_code and patched_name and patched_pkg and patched_backup and patched_label):
        sys.exit(
            f"Error: Manifest 缺少必需属性 (versionCode={patched_code}, versionName={patched_name}, package={patched_pkg}, allowBackup={patched_backup}, label={patched_label})"
        )

    other_refs = set(range(len(res_ids)))
    for ctype, _, cbuf in filtered_chunks:
        if ctype in (0x0100, 0x0101):
            _, comment, prefix, uri = struct.unpack_from("<IIii", cbuf, 8)
            other_refs.update((comment, prefix, uri))
        elif ctype == 0x0102:
            _, comment, ns, name_idx, attr_start, attr_size, attr_count = struct.unpack_from("<IIiiHHH", cbuf, 8)
            other_refs.update((comment, ns, name_idx))
            attr_base = 16 + attr_start
            for a in range(attr_count):
                ans, aname, araw, _, _, atype, adata = struct.unpack_from("<iiiHBBI", cbuf, attr_base + a * attr_size)
                other_refs.update((ans, aname, araw))
                if atype == 0x03:
                    other_refs.add(adata)
        elif ctype == 0x0103:
            _, comment, ns, name_idx = struct.unpack_from("<IIii", cbuf, 8)
            other_refs.update((comment, ns, name_idx))

    for idx in range(len(res_ids), len(strings)):
        if idx not in other_refs:
            strings[idx] = ""

    encoded = [encode_utf16_entry(s) for s in strings]
    new_scount = len(strings)
    new_strings_start = sp_hdr + 4 * new_scount
    new_offsets = []
    cursor = 0
    for ent in encoded:
        new_offsets.append(cursor)
        cursor += len(ent)

    pool_blob = bytearray()
    pool_blob += struct.pack("<HHI", 0x0001, sp_hdr, 0)
    pool_blob += struct.pack("<IIIII", new_scount, 0, flags, new_strings_start, 0)
    if sp_hdr > 28:
        pool_blob += sp_buf[28:sp_hdr]
    for off in new_offsets:
        pool_blob += struct.pack("<I", off)
    for ent in encoded:
        pool_blob += ent
    while len(pool_blob) % 4 != 0:
        pool_blob += b"\x00"
    struct.pack_into("<I", pool_blob, 4, len(pool_blob))

    for chunk in filtered_chunks:
        if chunk[0] == 0x0001:
            chunk[2] = pool_blob
            break

    total_len = 8 + sum(len(c[2]) for c in filtered_chunks)
    out = bytearray(struct.pack("<HHI", 0x0003, 8, total_len))
    for _, _, cbuf in filtered_chunks:
        out += cbuf
    return bytes(out)


def dex_sort_key(name: str) -> int:
    suffix = name[len("classes"):-len(".dex")]
    return 1 if suffix == "" else int(suffix)


compiled_path = os.path.join(build_dir, "compiled.apk")
unaligned_path = os.path.join(build_dir, "unaligned.apk")

with zipfile.ZipFile(compiled_path, "r") as zf_compiled:
    dex_names = sorted(
        (n for n in zf_compiled.namelist() if re.fullmatch(r"classes\d*\.dex", n)),
        key=dex_sort_key,
    )
    if "classes.dex" not in dex_names:
        sys.exit("Error: compiled.apk 中未找到 classes.dex")
    dex_payloads = {}
    for dex_name in dex_names:
        payload = zf_compiled.read(dex_name)
        dex_payloads[dex_name] = payload
        with open(os.path.join(build_dir, dex_name), "wb") as df:
            df.write(payload)
    manifest_patched = patch_axml(zf_compiled.read("AndroidManifest.xml"), version_code, version_name, target_pkg, target_label)

print(f"   Extracted & injecting DEX files: {', '.join(dex_names)}")

with open(unaligned_path, "rb") as f:
    base_bytes = f.read()

buf = io.BytesIO()
with zipfile.ZipFile(io.BytesIO(base_bytes), "r") as zf_in, zipfile.ZipFile(buf, "w") as zf_out:
    for item in zf_in.infolist():
        fname = item.filename
        if fname == "AndroidManifest.xml" or re.fullmatch(r"classes\d*\.dex", fname):
            continue
        if fname == "META-INF/MANIFEST.MF" or (
            fname.startswith("META-INF/")
            and "/" not in fname[len("META-INF/"):]
            and fname.upper().endswith((".SF", ".RSA", ".DSA", ".EC"))
        ):
            continue
        zf_out.writestr(item, zf_in.read(fname))
    zf_out.writestr("AndroidManifest.xml", manifest_patched, compress_type=zipfile.ZIP_DEFLATED)
    for dex_name in dex_names:
        zf_out.writestr(dex_name, dex_payloads[dex_name], compress_type=zipfile.ZIP_DEFLATED)

with open(unaligned_path, "wb") as f:
    f.write(buf.getvalue())
PY

echo "-> Aligning and signing APK..."
OUTPUT_APK="$DIST_DIR/myDV-v${VERSION_NAME}.apk"

# 签名密钥不入库：优先环境变量 MYDV_KEYSTORE / MYDV_KS_PASS，否则用默认路径
KEYSTORE="${MYDV_KEYSTORE:-$HOME/.mydv-signing/mydv-release-v2.jks}"
if [ ! -f "$KEYSTORE" ]; then
    echo "Error: signing keystore not found: $KEYSTORE"
    echo "  生成方式: keytool -genkeypair -keystore <路径> -alias mydv -keyalg RSA -keysize 4096 -validity 10950 -storetype PKCS12"
    exit 1
fi
if [ -n "${MYDV_KS_PASS:-}" ]; then
    KS_PASS="$MYDV_KS_PASS"
elif [ -f "$HOME/.mydv-signing/mydv.pass" ]; then
    KS_PASS=$(cat "$HOME/.mydv-signing/mydv.pass")
else
    echo "Error: 未提供签名密码。请设置 MYDV_KS_PASS 或创建 $HOME/.mydv-signing/mydv.pass (0600)。"
    exit 1
fi

SIGNED_APK="$BUILD_DIR/signed.apk"
"$ZIPALIGN" -f -p 4 "$BUILD_DIR/unaligned.apk" "$SIGNED_APK"
MYDV_SIGNING_PASSWORD="$KS_PASS" "$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass env:MYDV_SIGNING_PASSWORD --ks-key-alias mydv "$SIGNED_APK"
"$APKSIGNER" verify -v "$SIGNED_APK"
mv -f "$SIGNED_APK" "$OUTPUT_APK"

echo "=== Build Complete! Output: $OUTPUT_APK ==="
