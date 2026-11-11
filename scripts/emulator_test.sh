#!/bin/bash
# myDV 模拟器冒烟测试: 装APK → 启动 → 按键导航 + 进程存活/Crash 断言 → 截图存证
# 用法: bash scripts/emulator_test.sh
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}"
ADB="$SDK_ROOT/platform-tools/adb"
if [ ! -x "$ADB" ]; then
    for _cand in "$HOME/Android/Sdk/platform-tools/adb" "$HOME/android-sdk/platform-tools/adb" "$(command -v adb || true)"; do
        if [ -n "$_cand" ] && [ -x "$_cand" ]; then
            ADB="$_cand"
            break
        fi
    done
fi
if [ ! -x "$ADB" ]; then
    echo "Error: executable adb not found. Set ANDROID_SDK_ROOT or ANDROID_HOME." >&2
    exit 1
fi

SERIAL="${ANDROID_SERIAL:-emulator-5554}"
PKG="${MYDV_APP_ID:-com.github.mytv.dv.v2}"
MAIN_ACTIVITY="com.github.mytv.dv.MainActivity"
APK_PATH="${MYDV_TEST_APK:-$DIR/dist/myDV-v2.2.apk}"
OUT="${MYDV_EMU_OUT:-/tmp/mydv_emu}"
BOOT_WAIT="${MYDV_BOOT_WAIT:-12}"
KEY_WAIT="${MYDV_KEY_WAIT:-1.5}"

mkdir -p "$OUT"
rm -f "$OUT"/*.png
"$ADB" -s "$SERIAL" logcat -c

shot() {
    local name="$1"
    "$ADB" -s "$SERIAL" exec-out screencap -p > "$OUT/$name.png"
    if [ ! -s "$OUT/$name.png" ]; then
        echo "!! 截图失败或为空: $name" >&2
        exit 1
    fi
    echo "shot $name"
}

assert_alive() {
    local stage="$1"
    local cur_pid
    cur_pid=$("$ADB" -s "$SERIAL" shell pidof "$PKG" | tr -d '\r[:space:]' || true)
    if [ -z "$cur_pid" ] || [ "$cur_pid" != "$INIT_PID" ]; then
        echo "!! [$stage] 进程失活或发生重启 (expected PID=$INIT_PID, actual PID=${cur_pid:-<empty>})" >&2
        "$ADB" -s "$SERIAL" logcat -d | grep -iE 'FATAL|VerifyError|AndroidRuntime' | tail -n 30 >&2 || true
        exit 1
    fi
    local crash_log
    crash_log=$("$ADB" -s "$SERIAL" logcat -d -b crash || true)
    if printf '%s\n' "$crash_log" | grep -qF "$PKG"; then
        echo "!! [$stage] 检测到 $PKG 崩溃栈 (logcat -b crash):" >&2
        printf '%s\n' "$crash_log" | tail -n 30 >&2
        exit 1
    fi
    local app_crash_log
    app_crash_log=$("$ADB" -s "$SERIAL" logcat -d -s myDV_CRASH || true)
    if printf '%s\n' "$app_crash_log" | grep -qE "=== 应用崩溃 ===|Exception|Error"; then
        echo "!! [$stage] 检测到 myDV_CRASH 捕获崩溃:" >&2
        printf '%s\n' "$app_crash_log" | tail -n 30 >&2
        exit 1
    fi
}

key() {
    local code="$1"
    local wait_sec="${2:-$KEY_WAIT}"
    "$ADB" -s "$SERIAL" shell input keyevent "$code"
    sleep "$wait_sec"
}

echo "== 安装 APK =="
"$ADB" -s "$SERIAL" install -r "$APK_PATH"

echo "== 启动 =="
"$ADB" -s "$SERIAL" shell am start -n "$PKG/$MAIN_ACTIVITY"
sleep "$BOOT_WAIT"
INIT_PID=$("$ADB" -s "$SERIAL" shell pidof "$PKG" | tr -d '\r[:space:]' || true)
if [ -z "$INIT_PID" ]; then
    echo "!! [01_launch] 冷启动进程未存活" >&2
    "$ADB" -s "$SERIAL" logcat -d | grep -iE 'FATAL|VerifyError|AndroidRuntime' | tail -n 30 >&2 || true
    exit 1
fi
assert_alive "01_launch"
shot 01_launch

echo "== MENU 出顶栏 =="
key MENU "$KEY_WAIT"
assert_alive "02_menu"
shot 02_menu

echo "== DOWN 到内容区 =="
key DPAD_DOWN "$KEY_WAIT"
assert_alive "03_down"
shot 03_down

echo "== FEED 卡片聚焦(RIGHT) =="
key DPAD_RIGHT "$KEY_WAIT"
assert_alive "04_feed_focus"
shot 04_feed_focus

echo "== 汇总 (PID=$INIT_PID 全程存活零崩溃) =="
ls -la "$OUT"/*.png
