#!/bin/bash
set -e

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# 发布版本:versionCode 必须大于已发布包的 135,否则无法覆盖安装
VERSION_CODE=210
VERSION_NAME="2.1"
echo "=== Building myDV v${VERSION_NAME} (基于 v1.0.5 经典版二开) ==="
echo "Project root: $DIR"

# 1. 查找 Java 环境
if [ -z "$JAVA_HOME" ]; then
    if [ -d "/opt/homebrew/Cellar/openjdk@17" ]; then
        JAVA_HOME=$(ls -d /opt/homebrew/Cellar/openjdk@17/* | tail -n 1)/libexec/openjdk.jdk/Contents/Home
    elif [ -d "/opt/homebrew/opt/openjdk@17" ]; then
        JAVA_HOME="/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
    fi
fi

if [ -n "$JAVA_HOME" ]; then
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
        _bt=$(ls -d "$_sdk"/build-tools/* 2>/dev/null | sort -V | tail -n 1)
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

# 3. 准备 apktool
APKTOOL_JAR="/tmp/apktool.jar"
if [ ! -f "$APKTOOL_JAR" ]; then
    echo "Downloading apktool 2.10.0..."
    curl -L -s https://github.com/iBotPeaches/Apktool/releases/download/v2.10.0/apktool_2.10.0.jar -o "$APKTOOL_JAR"
fi

BUILD_DIR="$DIR/build"
DIST_DIR="$DIR/dist"
mkdir -p "$BUILD_DIR" "$DIST_DIR"

echo "-> Compiling Smali to DEX..."
java -jar "$APKTOOL_JAR" b "$DIR" -o "$BUILD_DIR/compiled.apk"

echo "-> Extracting compiled classes.dex..."
unzip -q -o "$BUILD_DIR/compiled.apk" "classes.dex" -d "$BUILD_DIR"

echo "-> Patching base APK with new DEX..."
if [ ! -f "$DIR/base/base.apk" ]; then
    echo "Error: base/base.apk 不存在。请从原项目 Release 下载原版 myDV_v1.0.5 APK 并放置到 base/base.apk（该文件不入库）。"
    exit 1
fi
cp "$DIR/base/base.apk" "$BUILD_DIR/unaligned.apk"

# 从 compiled.apk 获取 Manifest,补丁 versionCode/versionName;找不到原值即失败,不静默跳过
python3 -c "
import zipfile, io, struct, sys
with open('$BUILD_DIR/unaligned.apk', 'rb') as f:
    data = f.read()
zf_in = zipfile.ZipFile(io.BytesIO(data), 'r')

zf_compiled = zipfile.ZipFile('$BUILD_DIR/compiled.apk', 'r')
manifest_data = bytearray(zf_compiled.read('AndroidManifest.xml'))
code_pat = b'\x08\x00\x00\x10' + struct.pack('<I', 100)
if manifest_data.count(code_pat) != 1:
    sys.exit('Error: Manifest 中未唯一找到 versionCode=100')
pos = manifest_data.find(code_pat)
manifest_data[pos+4:pos+8] = struct.pack('<I', $VERSION_CODE)
old_name, new_name = '1.0.5-mod2', '$VERSION_NAME'
if len(new_name) > len(old_name):
    sys.exit('Error: versionName 不能超过 %d 个字符' % len(old_name))
name_pat = struct.pack('<H', len(old_name)) + old_name.encode('utf-16-le') + b'\x00\x00'
if manifest_data.count(name_pat) != 1:
    sys.exit('Error: Manifest 中未唯一找到 versionName=' + old_name)
pos = manifest_data.find(name_pat)
manifest_data[pos:pos+len(name_pat)] = (struct.pack('<H', len(new_name)) + new_name.encode('utf-16-le')).ljust(len(name_pat), b'\x00')

buf = io.BytesIO()
with zipfile.ZipFile(buf, 'w') as zf_out:
    for item in zf_in.infolist():
        if item.filename in ['META-INF/MANIFEST.MF', 'META-INF/MYDV.SF', 'META-INF/MYDV.RSA', 'classes.dex', 'AndroidManifest.xml']:
            continue
        zf_out.writestr(item, zf_in.read(item.filename))
    zf_out.writestr('AndroidManifest.xml', bytes(manifest_data))
    with open('$BUILD_DIR/classes.dex', 'rb') as df:
        zf_out.writestr('classes.dex', df.read())

with open('$BUILD_DIR/unaligned.apk', 'wb') as f:
    f.write(buf.getvalue())
"

echo "-> Aligning and signing APK..."
OUTPUT_APK="$DIST_DIR/myDV-v${VERSION_NAME}.apk"

# 签名密钥不入库：优先环境变量 MYDV_KEYSTORE / MYDV_KS_PASS，否则用默认路径
KEYSTORE="${MYDV_KEYSTORE:-$HOME/.mydv-signing/mydv-release-v2.jks}"
if [ ! -f "$KEYSTORE" ]; then
    echo "Error: signing keystore not found: $KEYSTORE"
    echo "  生成方式: keytool -genkeypair -keystore <路径> -alias mydv -keyalg RSA -keysize 4096 -validity 10950 -storetype PKCS12"
    exit 1
fi
if [ -n "$MYDV_KS_PASS" ]; then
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
