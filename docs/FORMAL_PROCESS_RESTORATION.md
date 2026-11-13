# 正式入口的实际进程恢复

## 修复的问题

从播放详情进入作者页时，BrowserViewModel 先保存来源页，再清除当前详情弹窗。普通返回路径明确关闭详情，但进程重建后的来源页依据保存的 isDetailVisible 再次请求并展示详情；从作者页返回的行为因此不一致，第一次返回键只关闭详情而不返回列表。

现在 openUser 在保存来源页前调用已有 closeVideoDetail，取消详情请求、关闭并清空详情状态，再保存来源播放页。它保留媒体 ID、来源页 ID 和分页控制器。用户原本停在详情页时的进程恢复仍保留详情，未全局禁用详情恢复。

两项 BrowserViewModel 回归分别覆盖“详情→作者→新 ViewModel 恢复→返回播放→一次返回退出”和“在详情页结束后恢复详情”。修复前前者失败，后者通过；修复后两者通过。正式入口的主机验收也复现了额外详情窗口。

## 测试设施与隔离

主机脚本 tools/verify-formal-process-restoration.py 启动真实 Manifest MainActivity，没有 Android instrumentation 驻留，也不持有旧 ViewModel。使用专用模拟器并清除独立开发包 com.github.mytv.dv.rebuild 的测试数据。

仅 src/debug 的 ProcessEntryApplication 继承生产 MyDvApplication。未配置私有文件时调用生产 createServices；主机通过 run-as 写入本次本地服务地址后，HTTP 传输只允许转发到指定 127.0.0.1 端口。原请求构造、浏览器标识补全、签名、DTO、Repository 和 Android Keystore 不替换；响应保留原 URL 供 Cookie 匹配。未知目标失败，不回退到线上服务。媒体为现有合成 H.264 MP4，经 adb reverse 读取。

观察器通过 Application 生命周期回调跟踪 MainActivity；私有文件请求只读取已存在的 BrowserViewModel 和实际 ExoPlayer，不创建/替换业务状态、不注入登录或导航动作。每条观察有请求 ID，结果原子替换，以排除读旧观察。界面操作使用系统按键：登录输入/确认、方向键定位 Video 30、暂停/右跳、菜单/详情/作者、返回及重试；弹窗选项使用 TAB 焦点遍历，不冒充全程只用电视方向键。

只有 debug Manifest 替换 Application；Release 的 Application 仍为 MyDvApplication。Release Manifest/DEX 必须排除 ProcessEntryApplication、端点配置、观察器、两个旧测试 Activity 和 instrumentation Application。脚本结束会停止测试应用、移除自己的配置与端口转发、关闭主机服务。

## 证据采集边界

首次返回失败不能只按播放状态判断输入窗口。进一步定位发现详情返回状态确有缺陷，上述 JVM 回归独立复现。

同时发现 UIAutomator 在原生播放器界面可能返回空根节点，命令退出码仍为 0；旧的固定输出 XML 会保留先前弹窗。脚本改为唯一文件名并核对导出结果，不再把旧 XML 当成当前窗口。播放器返回前使用原生 Activity Window.hasWindowFocus，并保留 dumpsys window 交叉记录；列表焦点仍用新导出的 UI 树验证。没有增加 sleep 来隐藏返回失败，也没有删除卡片焦点断言。

## 复现

```sh
./gradlew :app:assembleDebug
python3 tools/verify-formal-process-restoration.py --adb /path/to/adb \
  --serial emulator-5580 --output /path/to/evidence
```

只允许 emulator-数字序列号；脚本安装已构建的开发 APK 并清空其数据。开始前须确认是专用模拟器，不得用于保存真实账号的开发实例。测试配置仅主机 run-as 可写；没有增加导出的配置 Activity 或生产端点切换。

## 不代表的范围

合成登录、注册、签名字段检查不证明真实远端接受。am kill 是真实进程结束，但不是低内存压力自然触发 LMK；未覆盖设备重启、强制停止、划掉任务、系统未保存状态、品牌电视或持续播放意图。手机浏览器/物理局域网和真实账号/API/CDN 仍需验收。无音轨样本不证明实体音画同步。

## 本轮结果

最终主机验收通过，证据 formal-process-window-focus/result.json。PID 7989 → 8585 → 8723，两次均先确认 STOPPED/mHaveState=true，再确认旧 PID 消失、新 PID 不同且正式 Activity 收到系统状态包。原生窗口焦点观察与 dumpsys window 显示的 MainActivity 表面一致。

正式登录→推荐 Video 30→实际解码→暂停并跳进至 5.222 秒→详情→作者，第一次结束进程后恢复作者页；返回保留来源页 ID、媒体 ID、暂停位置且不重开详情。第二次在播放器上结束进程，注入推荐 HTTP 503；恢复错误可重试，随后再次解码并保持 5.222 秒暂停位置。一键返回后新 UI 树确认 Video 30 卡片获得焦点。资料验证/首页初始化各 3 次，ttwid 注册 1 次、历史写入 1 次；请求契约断言无错误。

完整 JVM 103 项 core + 30 项 app 通过；正式入口 9 项与导航 10 项 Android 回归通过，41.743 秒。Debug、AndroidTest、Unsigned Release 构建通过；Lint 0 错误、23 警告。Release Manifest/DEX 隔离检查通过。没有本轮完整 Android 全套运行；此前全套 110 项仍是旧检查点。主机进程验收不是额外 JUnit 用例，不能累加伪造全套数量。

日志：formal-process-detail-before-tests.log、formal-process-detail-before-results.xml、formal-process-detail-after-build.log、formal-process-final-jvm.log、formal-process-window-build.log、formal-process-navigation-tests.log、formal-process-release-isolation.txt、formal-process-release-manifest.txt。本轮最后确认无 adb reverse 转发，应用 files 只剩 profileInstalled，临时配置/观察文件已移除；专用模拟器随后关闭。
