# 实际后台进程结束与任务恢复

## 方法和范围

在专用 Android TV 34 模拟器上，Python 主机进程提供合成 HTTP 服务和媒体，通过 adb reverse 仅转发到应用回环地址。应用退到后台后，从 dumpsys activity 确认目标 Activity 为 STOPPED 且 mHaveState=true，再执行 am kill。记录旧 PID 消失，重新打开原任务后确认新 PID 不同、onCreate 收到非空系统状态包。应用内没有运行 Android instrumentation，也没有由测试持有旧 ViewModel 或内存对象。

debug 专用 ProcessRestorationActivity 复用生产 BrowserViewModel、BrowserContent、Media3、Android Keystore 存储及 SavedStateHandle。与 MainActivity 一样，在认证完成后才挂载账号页面。合成 Cookie 经生产登录保存与恢复路径处理，资料接口每次新进程重新请求。浏览器标识补全、真实签名及正式 MainActivity 的登录/配对弹窗不在本次覆盖范围。

测试入口仅存在于 src/debug，允许 adb 显式启动；端点只能为 HTTP 127.0.0.1。它提供测试观察及操作命令，不是正式产品功能，不应把 debug 包当作发布包。脚本会清除指定模拟器上 com.github.mytv.dv.rebuild 的数据，仅用于专用测试模拟器。正式包必须不包含该 Activity、命令或测试类。

## 已验证链路

1. 用方向键滚动到搜索结果 Video 30，确认键播放，暂停并定位到 4 秒，打开作者页。
2. 第一次结束后台进程：恢复已登录账号、作者页和原 pageEntryId；按返回键后重取来源搜索数据，恢复同一视频的 4 秒暂停状态，实际解码帧数大于零。
3. 在恢复后的播放器上再次结束后台进程，同时让合成搜索接口返回 HTTP 503。重新进入原任务显示恢复错误；解除错误后明确重试，仍是原视频、原页面 ID、4 秒暂停位置。
4. 返回搜索结果，系统 UIAutomator 树确认 Video 30 卡片可见且获得输入焦点。资料验证请求共 3 次，观看历史写入仅 1 次；恢复不会再次记为用户选择新视频。

验收记录 process-restore-remote/result.json：PID 4511 → 4974 → 5105；两次中间均确认进程不存在。实际启动后的视频解码计数、暂停位置、网络请求次数、STOPPED 控制面记录、进入前与恢复后的卡片焦点 XML 均保存。此链路为单独的主机集成验收，不把内部检查点数计入 JUnit 测试数量。

## 测试过程中排除的误判

最初的宿主地址 10.0.2.2 被 debug 网络策略拒绝，改为 adb 回环转发，没有放宽 HTTP 白名单。随后 STOPPED 检测误匹配 mLastPausedActivity 引用，修正为目标 Hist ActivityRecord，并同时要求 mHaveState=true。

第一条实际杀进程链路恢复了导航和播放，但焦点断言失败。该脚本用触摸滑动/点击选卡，系统 dumpsys input/window 确认 TouchMode=1/mInTouchMode=true。改为真实方向键滚动与确认键激活后，输入模式为 false，两次进程恢复后卡片焦点通过。没有改动生产焦点逻辑或删除焦点断言；本次不将触摸模式下未显示输入焦点称为已修复的产品缺陷。

## 复现

先构建 debug APK，准备专用模拟器，再从工程根目录执行：

```sh
./gradlew :app:assembleDebug
python3 tools/verify-process-restoration.py --adb /path/to/adb \
  --serial emulator-5580 --output /path/to/evidence
```

脚本有明确超时，结果写入 result.json，失败保留阶段信息；结束后停止测试应用、移除自己的端口转发并关闭主机 HTTP 服务。它不启动或关闭模拟器，不连接物理设备。`--serial` 只接受 emulator-数字，开始时会安装当前 debug APK 并清除该开发包的数据。

## 未覆盖

本次通过 Android am kill 验证真实进程结束和系统保存状态的恢复，不是实际低内存压力触发的 LMK。没有覆盖设备重启、强制停止后重启、划掉任务、系统未保存状态、品牌电视特性、多次账号切换、持续播放意图或线上数据变化。恢复依赖系统保留任务状态；没有状态包时仍按冷启动处理。真实账号、真实手机配对和线上服务仍待验收。

## 最终构建与回归

93 项 core、28 项 app、91 项 Android 测试通过，共 212 项；另有上述主机进程恢复集成验收通过。Debug、AndroidTest 和 unsigned Release 均构建成功，Lint 0 错误、22 警告。检查 release APK 的 Manifest 与 DEX，均不包含 ProcessRestorationActivity 或 RestorationTestActivity。证据：process-restore-final-build.log、process-restore-release-manifest.txt、process-restore-final-all-tests.log（Android 193.759 秒）。

## 后续正式入口验收

以上为早期独立 debug 宿主的历史检查点。后续使用真正 MainActivity、生产登录初始化和签名完成同类真实进程结束链路，见 FORMAL_PROCESS_RESTORATION.md。两个验收范围不同，不把历史数字视为当前全套运行。
