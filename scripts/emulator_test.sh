#!/bin/bash
# myDV 模拟器全路径冒烟测试: 装APK → 启动 → 5大顶栏页导航/预加载设置/软键盘退回 + 进程存活/Crash 断言 → 截图存证
# 用法:
#   1) 已有在线模拟器/设备: ANDROID_SERIAL=emulator-5584 bash scripts/emulator_test.sh
#   2) 自动拉起本机无头 Android TV 模拟器测试并自动回收: MYDV_AUTO_AVD=1 bash scripts/emulator_test.sh
set -euo pipefail

AUTO_AVD="${MYDV_AUTO_AVD:-0}"
if [ "${1:-}" = "--auto-avd" ]; then
    AUTO_AVD="1"
    shift
fi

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

AVD_PORT="${MYDV_AVD_PORT:-5584}"
AVD_NAME="${MYDV_AVD_NAME:-mydv_tv_test}"
if [ "$AUTO_AVD" = "1" ] && [ -z "${ANDROID_SERIAL:-}" ]; then
    SERIAL="emulator-${AVD_PORT}"
else
    SERIAL="${ANDROID_SERIAL:-emulator-5554}"
fi

SPAWNED_EMU_PID=""
cleanup_emu() {
    if [ -n "$SPAWNED_EMU_PID" ]; then
        echo "== 自动回收本机测试模拟器 ($SERIAL) =="
        "$ADB" -s "$SERIAL" emu kill >/dev/null 2>&1 || true
        kill "$SPAWNED_EMU_PID" >/dev/null 2>&1 || true
    fi
}
trap cleanup_emu EXIT

if [ "$AUTO_AVD" = "1" ]; then
    if ! "$ADB" devices | awk 'NR>1 && $2=="device"{print $1}' | grep -qxF "$SERIAL"; then
        EMU_BIN="$SDK_ROOT/emulator/emulator"
        if [ ! -x "$EMU_BIN" ]; then
            echo "Error: emulator binary not found at $EMU_BIN" >&2
            exit 1
        fi
        echo "== 自动拉起独立 Android TV 模拟器 ($AVD_NAME -> $SERIAL) =="
        ANDROID_SDK_ROOT="$SDK_ROOT" "$EMU_BIN" -avd "$AVD_NAME" -port "$AVD_PORT" \
            -no-window -no-audio -no-boot-anim -no-snapshot-save >/tmp/mydv_auto_avd.log 2>&1 &
        SPAWNED_EMU_PID="$!"
        "$ADB" -s "$SERIAL" wait-for-device
        for _i in $(seq 1 90); do
            if [ "$("$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r[:space:]')" = "1" ]; then
                break
            fi
            sleep 1
        done
    fi
fi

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
"$ADB" -s "$SERIAL" install --no-incremental -r "$APK_PATH"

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

echo "== 切换顶栏: 直播页 =="
key MENU "$KEY_WAIT"
key DPAD_RIGHT "$KEY_WAIT"
key DPAD_CENTER "$KEY_WAIT"
assert_alive "05_live_tab"
shot 05_live_tab

echo "== 切换顶栏: 搜索页 (含收起TV软键盘) =="
key MENU "$KEY_WAIT"
key DPAD_RIGHT "$KEY_WAIT"
key DPAD_CENTER "$KEY_WAIT"
key BACK "$KEY_WAIT"
assert_alive "06_search_tab"
shot 06_search_tab

echo "== 切换顶栏: 用户页及子标签 =="
key MENU "$KEY_WAIT"
key DPAD_RIGHT "$KEY_WAIT"
key DPAD_CENTER "$KEY_WAIT"
key DPAD_RIGHT "$KEY_WAIT"
key DPAD_CENTER "$KEY_WAIT"
assert_alive "07_user_tab"
shot 07_user_tab

echo "== 切换顶栏: 设置页及预加载档位 =="
key MENU "$KEY_WAIT"
key DPAD_RIGHT "$KEY_WAIT"
key DPAD_CENTER "$KEY_WAIT"
for _step in 1 2 3 4 5; do
    key DPAD_DOWN "$KEY_WAIT"
done
key DPAD_CENTER "$KEY_WAIT"
key DPAD_RIGHT "$KEY_WAIT"
key DPAD_DOWN "$KEY_WAIT"
key DPAD_CENTER "$KEY_WAIT"
assert_alive "08_settings_tab"
shot 08_settings_tab

echo "== 汇总 (PID=$INIT_PID 全程存活零崩溃) =="
ls -la "$OUT"/*.png
