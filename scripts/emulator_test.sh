#!/bin/bash
# myDV 模拟器冒烟测试:装APK→启动→按键导航→截图存证
# 用法: bash scripts/emulator_test.sh
set -u
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ADB="$HOME/Library/Android/sdk/platform-tools/adb"
EMU="$HOME/Library/Android/sdk/emulator/emulator"
AVD="mydv_tv"
OUT=/tmp/mydv_emu; mkdir -p $OUT

shot() { $ADB -s emulator-5554 exec-out screencap -p > "$OUT/$1.png" 2>/dev/null && echo "shot $1"; }
key() { $ADB -s emulator-5554 shell input keyevent "$1"; sleep "${2:-1.2}"; }

echo "== 安装 APK =="
$ADB -s emulator-5554 install -r "$DIR/dist/myDV-v1.0.5-mod2.apk" || exit 1

echo "== 启动 =="
$ADB -s emulator-5554 shell am start -n com.github.mytv.dv/.MainActivity
sleep 12
shot 01_launch
$ADB -s emulator-5554 shell pidof com.github.mytv.dv || { echo "!! 进程死了"; $ADB -s emulator-5554 logcat -d | grep -iE 'FATAL|VerifyError' | head -20; exit 1; }

echo "== MENU 出顶栏 =="
key MENU 1.5
shot 02_menu

echo "== DOWN 到内容区 =="
key DPAD_DOWN 1.5
shot 03_down

echo "== FEED 卡片聚焦(RIGHT) =="
key DPAD_RIGHT 1.5
shot 04_feed_focus

echo "== 汇总 =="
ls -la $OUT/*.png
